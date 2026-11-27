package com.capstone.snapspot.notify

import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.MIN_ALERT_GAP_MS
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.minGapMs
import com.capstone.snapspot.core.place
import com.capstone.snapspot.core.regionLimitMs
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.data.WindowBranch
import com.capstone.snapspot.data.WindowState
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.HistoryEvent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Daily cap, minimum gap, region limit and the one-alert-per-region digest, through [AlertService]. */
class AlertLimitsServiceTest {
    @TempDir
    lateinit var dir: File

    private val h = 60 * 60 * 1000L
    private var now = NOW
    private val sb = brandKey("스타벅스")
    private val ed = brandKey("이디야")

    private fun service(repo: Repository, notifier: Notifier = AlertServiceTest.FakeNotifier(), log: AlertLogStore? = AlertLogStore(File(dir, "log"))) =
        AlertService(repo, notifier, log = log) { now }

    /** Places `km` kilometers north of 어니언 성수, far enough apart to be different regions. */
    private fun spot(id: String, km: Double) = place(id = id, latitude = 37.5447 + km / 111.32, longitude = 127.0582)

    private suspend fun window(repo: Repository, vararg branches: Triple<String, String, Pair<Double, Double>>) {
        val map = branches.associate { (region, brand, at) -> region to WindowBranch("$brand 지점", brandKey(brand), at.first, at.second, false) }
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), map, 0))
    }

    @Test
    fun `the same region stays quiet after an alert, even once the place cooldown has passed`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(spot("p1", 0.0))
        repo.upsertPlace(spot("p2", 0.4))
        assertTrue(svc.onPlaceEnter("p1")) // p1 and p2 are one region: this is one digest of both
        assertEquals(1, notifier.shown.size)
        now += 7 * h
        assertFalse(svc.onPlaceEnter("p2"))
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `another region waits for the 3 hour gap`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(spot("a", 0.0))
        repo.upsertPlace(spot("b", 8.0))
        assertTrue(svc.onPlaceEnter("a"))
        now += 1 * h
        assertFalse(svc.onPlaceEnter("b"))
        now += 2 * h
        assertTrue(svc.onPlaceEnter("b"))
        assertEquals(2, notifier.shown.size)
    }

    @Test
    fun `a fourth alert within a day is dropped`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        listOf("a" to 0.0, "b" to 8.0, "c" to 16.0, "d" to 24.0).forEach { (id, km) -> repo.upsertPlace(spot(id, km)) }
        for (id in listOf("a", "b", "c")) {
            assertTrue(svc.onPlaceEnter(id))
            now += 3 * h
        }
        assertFalse(svc.onPlaceEnter("d"))
        assertEquals(3, notifier.shown.size)
        now += 15 * h // the first alert is more than a day old now
        assertTrue(svc.onPlaceEnter("d"))
    }

    @Test
    fun `a coupon ending within 3 days passes the cap and the gap`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        listOf("a" to 0.0, "b" to 8.0, "c" to 16.0).forEach { (id, km) -> repo.upsertPlace(spot(id, km)) }
        for (id in listOf("a", "b", "c")) {
            assertTrue(svc.onPlaceEnter(id))
            now += 3 * h
        }
        now -= 3 * h // the third alert was just now
        repo.upsertCoupon(coupon(id = "urgent", brand = "스타벅스", expiresAt = "2026-10-11"))
        window(repo, Triple("b|$sb|1", "스타벅스", 38.0 to 127.2))
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals("snapspot://coupon/urgent", notifier.shown.last().third)
    }

    /** Three normal alerts a, b and c, so that the daily cap is used up and the gap has not passed. */
    private suspend fun useUpNormalLimits(repo: Repository, svc: AlertService) {
        listOf("a" to 0.0, "b" to 8.0, "c" to 16.0).forEach { (id, km) -> repo.upsertPlace(spot(id, km)) }
        for (id in listOf("a", "b", "c")) {
            assertTrue(svc.onPlaceEnter(id))
            now += 3 * h
        }
        now -= 3 * h // the third alert was just now
    }

    private fun soon(id: String, km: Double) = spot(id, km).copy(endDate = "2026-10-13") // 3 days left

    @Test
    fun `urgent alerts go out on an extra allowance of 3 a day once the normal limits stop everything`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        useUpNormalLimits(repo, svc)
        listOf("u1" to 24.0, "u2" to 32.0, "u3" to 40.0, "u4" to 48.0).forEach { (id, km) -> repo.upsertPlace(soon(id, km)) }
        repo.upsertPlace(spot("calm", 56.0)) // not urgent: the normal limits still hold it back
        assertFalse(svc.onPlaceEnter("calm"))
        assertTrue(svc.onPlaceEnter("u1"))
        assertTrue(svc.onPlaceEnter("u2"))
        assertTrue(svc.onPlaceEnter("u3"))
        assertFalse(svc.onPlaceEnter("u4")) // the fourth extra within a day
        assertEquals(6, notifier.shown.size)
        assertTrue(notifier.shown.takeLast(3).all { it.first.startsWith("⏰ 마감 임박 · ") })
        now += 24 * h
        assertTrue(svc.onPlaceEnter("u4")) // a day later
    }

    @Test
    fun `an extra alert uses up the extra allowance, not the normal one`() = runTest {
        val repo = Repository(dir)
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, log = log)
        useUpNormalLimits(repo, svc)
        repo.upsertPlace(soon("u1", 24.0))
        assertTrue(svc.onPlaceEnter("u1"))
        val records = log.all()
        assertEquals(3, records.count { !it.urgent })
        assertEquals(1, records.count { it.urgent })
    }

    @Test
    fun `an urgent alert that the normal limits allow does not spend the extra allowance`() = runTest {
        val repo = Repository(dir)
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, log = log)
        repo.upsertPlace(soon("u1", 0.0))
        assertTrue(svc.onPlaceEnter("u1"))
        assertEquals(false, log.all().single().urgent)
    }

    @Test
    fun `the alert for a place ending soon says so in the title and shows the days left`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(soon("u1", 0.0))
        repo.upsertPlace(spot("calm", 20.0))
        assertTrue(svc.onPlaceEnter("u1"))
        assertEquals("⏰ 마감 임박 · 저장해 둔 카페 근처예요", notifier.shown.last().first)
        assertTrue(notifier.shown.last().second.endsWith("· D-3"))
        now += 4 * h
        assertTrue(svc.onPlaceEnter("calm"))
        assertEquals("📍 저장해 둔 카페 근처예요", notifier.shown.last().first)
    }

    /** Three saved places 700m apart in a chain: one neighborhood of places. */
    private suspend fun seongsu(repo: Repository) {
        repo.upsertPlace(place(id = "a", name = "어니언 성수", latitude = 37.5446, longitude = 127.0560))
        repo.upsertPlace(place(id = "b", name = "로우키", latitude = 37.5450, longitude = 127.0565))
        repo.upsertPlace(place(id = "c", name = "무비랜드", latitude = 37.5455, longitude = 127.0570))
    }

    @Test
    fun `a neighborhood alert no longer holds back the coupon alert of a branch nearby`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsu(repo)
        repo.upsertCoupon(coupon(id = "c1", brand = "스타벅스", expiresAt = "2026-12-31"))
        window(repo, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565))
        assertTrue(svc.onPlaceEnter("a"))
        assertTrue(notifier.shown.single().third.startsWith("snapspot://bundle/")) // the neighborhood alert
        now += 20 * 60_000L // minutes later, inside the old 3 hour gap and the 1km region
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals(2, notifier.shown.size)
        assertEquals("snapspot://coupon/c1", notifier.shown.last().third)
    }

    @Test
    fun `when the coupon side goes first, the digest takes the neighborhood too and nothing doubles`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsu(repo)
        repo.upsertCoupon(coupon(id = "c1", brand = "스타벅스", expiresAt = "2026-12-31"))
        window(repo, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565))
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals(1, notifier.shown.size)
        assertFalse(svc.onPlaceEnter("a")) // the places were told about already
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `using up the place limits does not stop coupon alerts, and using up the coupon limits does not stop place alerts`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        useUpNormalLimits(repo, svc) // three place alerts, the place cap is reached
        repo.upsertPlace(spot("again", 40.0))
        assertFalse(svc.onPlaceEnter("again")) // the place side is still stopped
        repo.upsertCoupon(coupon(id = "k1", brand = "스타벅스", expiresAt = "2026-12-31"))
        window(repo, Triple("b|$sb|1", "스타벅스", 38.2 to 127.3))
        assertTrue(svc.onBranchEnter("b|$sb|1")) // the coupon side is not
        // the other way round, with a fresh log
        val repo2 = Repository(File(dir, "second"))
        val svc2 = service(repo2, notifier, log = AlertLogStore(File(dir, "log2")))
        val brands = listOf("스타벅스" to 38.0, "이디야" to 38.2, "메가커피" to 38.4, "투썸플레이스" to 38.6)
        brands.forEachIndexed { i, (brand, _) ->
            repo2.upsertCoupon(coupon(id = "q$i", brand = brand, expiresAt = "2026-12-31"))
        }
        repo2.saveWindow(WindowState(NOW, null, 90, emptyMap(), brands.mapIndexed { i, (brand, lat) ->
            "b|${brandKey(brand)}|$i" to WindowBranch("$brand 지점", brandKey(brand), lat, 127.3, false)
        }.toMap(), 0))
        for (i in 0..2) {
            assertTrue(svc2.onBranchEnter("b|${brandKey(brands[i].first)}|$i"))
            now += 3 * h
        }
        now -= 3 * h
        assertFalse(svc2.onBranchEnter("b|${brandKey(brands[3].first)}|3")) // the coupon cap is reached
        repo2.upsertPlace(spot("free", 0.0))
        assertTrue(svc2.onPlaceEnter("free")) // a place alert still goes out
    }

    @Test
    fun `each kind of alert is recorded under its own kind`() = runTest {
        suspend fun kindOf(sub: String, setup: suspend (Repository) -> Unit, enter: suspend (AlertService) -> Boolean): Boolean {
            val repo = Repository(File(dir, "repo-$sub"))
            val store = AlertLogStore(File(dir, "log-$sub"))
            setup(repo)
            assertTrue(enter(service(repo, log = store)))
            return store.all().single().place
        }
        // a place, a neighborhood of places and a digest of places only: place alerts
        assertTrue(kindOf("place", { it.upsertPlace(spot("p", 0.0)) }, { it.onPlaceEnter("p") }))
        assertTrue(kindOf("bundle", { seongsu(it) }, { it.onPlaceEnter("a") }))
        assertTrue(kindOf("places", { it.upsertPlace(spot("p1", 0.0)); it.upsertPlace(spot("p2", 0.4)) }, { it.onPlaceEnter("p1") }))
        // a coupon, and a digest with a coupon in it: coupon alerts
        suspend fun addCoupon(r: Repository) = r.upsertCoupon(coupon(id = "k", brand = "스타벅스", expiresAt = "2026-12-31"))
        assertEquals(false, kindOf("coupon", { addCoupon(it); window(it, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565)) }, { it.onBranchEnter("b|$sb|1") }))
        assertEquals(false, kindOf("mixed", {
            addCoupon(it); it.upsertPlace(spot("near", 0.3)); window(it, Triple("b|$sb|1", "스타벅스", 37.5447 to 127.0582))
        }, { it.onBranchEnter("b|$sb|1") }))
    }

    /** A service whose diagnostic events are collected, to see what the limits report. */
    private fun watched(repo: Repository, events: MutableList<HistoryEvent>, log: AlertLogStore? = AlertLogStore(File(dir, "log"))) =
        AlertService(repo, AlertServiceTest.FakeNotifier(), history = EventHistory(EventSink { events += it }), log = log) { now }

    /** A service whose region time is read from `hours` at every decision, like the user's setting. */
    private fun withRegionHours(repo: Repository, hours: () -> Int) =
        AlertService(repo, AlertServiceTest.FakeNotifier(), log = AlertLogStore(File(dir, "log")), regionLimitMs = { regionLimitMs(hours()) }) { now }

    @Test
    fun `a shorter region time lets the same region speak again sooner`() = runTest {
        val repo = Repository(dir)
        var hours = 18
        val svc = withRegionHours(repo) { hours }
        repo.upsertPlace(spot("p1", 0.0))
        repo.upsertPlace(spot("p2", 0.4))
        assertTrue(svc.onPlaceEnter("p1"))
        now += 7 * h // past the place cooldown and the gap, inside the default 18 hours
        assertFalse(svc.onPlaceEnter("p2"))
        hours = 6 // the user shortens it: the next decision uses the new time
        assertTrue(svc.onPlaceEnter("p2"))
    }

    /** A service whose daily cap and gap are read from `cap` and `gap` at every decision, like the user's settings. */
    private fun withLimits(repo: Repository, cap: () -> Int, gap: () -> Long, log: AlertLogStore = AlertLogStore(File(dir, "log"))) =
        AlertService(repo, AlertServiceTest.FakeNotifier(), log = log, dailyCap = cap, minGapMs = gap) { now }

    @Test
    fun `a changed daily cap counts from the next decision on`() = runTest {
        val repo = Repository(dir)
        var cap = 3
        val svc = withLimits(repo, { cap }, { MIN_ALERT_GAP_MS })
        listOf("a" to 0.0, "b" to 8.0, "c" to 16.0).forEach { (id, km) -> repo.upsertPlace(spot(id, km)) }
        assertTrue(svc.onPlaceEnter("a"))
        now += 3 * h
        assertTrue(svc.onPlaceEnter("b"))
        now += 3 * h
        cap = 2 // the user lowers it: two alerts are already out, so the next one is held back
        assertFalse(svc.onPlaceEnter("c"))
        cap = 3 // and raises it again
        assertTrue(svc.onPlaceEnter("c"))
    }

    @Test
    fun `a changed gap counts from the next decision on`() = runTest {
        val repo = Repository(dir)
        var gap = MIN_ALERT_GAP_MS
        val svc = withLimits(repo, { DAILY_ALERT_CAP }, { gap })
        repo.upsertPlace(spot("a", 0.0))
        repo.upsertPlace(spot("b", 8.0))
        repo.upsertPlace(spot("c", 16.0))
        assertTrue(svc.onPlaceEnter("a"))
        now += 90 * 60_000L
        assertFalse(svc.onPlaceEnter("b")) // 3 hours not over
        gap = minGapMs(1)
        assertTrue(svc.onPlaceEnter("b")) // 1 hour is
        now += 4 * h
        gap = minGapMs(6)
        assertFalse(svc.onPlaceEnter("c")) // 4 hours since the last one, 6 wanted
        now += 2 * h
        assertTrue(svc.onPlaceEnter("c"))
    }

    @Test
    fun `the default cap and gap behave as before`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = AlertService(repo, notifier, log = AlertLogStore(File(dir, "log")), dailyCap = { DAILY_ALERT_CAP }, minGapMs = { MIN_ALERT_GAP_MS }) { now }
        listOf("a" to 0.0, "b" to 8.0, "c" to 16.0, "d" to 24.0).forEach { (id, km) -> repo.upsertPlace(spot(id, km)) }
        assertTrue(svc.onPlaceEnter("a"))
        now += MIN_ALERT_GAP_MS - 1
        assertFalse(svc.onPlaceEnter("b")) // a millisecond short of 3 hours
        now += 1
        assertTrue(svc.onPlaceEnter("b"))
        now += 3 * h
        assertTrue(svc.onPlaceEnter("c"))
        now += 3 * h
        assertFalse(svc.onPlaceEnter("d")) // the fourth within a day
        assertEquals(3, notifier.shown.size)
    }

    @Test
    fun `a lowered daily cap is applied to place alerts and coupon alerts each on their own`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = AlertService(repo, notifier, log = AlertLogStore(File(dir, "log")), dailyCap = { 1 }, minGapMs = { MIN_ALERT_GAP_MS }) { now }
        repo.upsertPlace(spot("a", 0.0))
        repo.upsertPlace(spot("b", 8.0))
        repo.upsertCoupon(coupon(id = "k1", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.upsertCoupon(coupon(id = "k2", brand = "이디야", expiresAt = "2026-12-31"))
        window(repo, Triple("b|$sb|1", "스타벅스", 38.2 to 127.3), Triple("b|$ed|2", "이디야", 38.6 to 127.3))
        assertTrue(svc.onPlaceEnter("a"))
        assertTrue(svc.onBranchEnter("b|$sb|1")) // the place alert does not use up the coupon side
        now += 3 * h
        assertFalse(svc.onPlaceEnter("b")) // one place alert is the cap
        assertFalse(svc.onBranchEnter("b|$ed|2")) // one coupon alert is the cap
        assertEquals(2, notifier.shown.size)
    }

    @Test
    fun `an urgent alert still goes out on the extra allowance when the cap is lowered to 1`() = runTest {
        val repo = Repository(dir)
        val log = AlertLogStore(File(dir, "log"))
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = AlertService(repo, notifier, log = log, dailyCap = { 1 }, minGapMs = { MIN_ALERT_GAP_MS }) { now }
        repo.upsertPlace(spot("a", 0.0))
        assertTrue(svc.onPlaceEnter("a")) // the one normal alert
        now += 3 * h // past the gap, so only the cap of 1 holds the normal alerts back from here on
        listOf("u1" to 8.0, "u2" to 16.0, "u3" to 24.0, "u4" to 32.0).forEach { (id, km) -> repo.upsertPlace(soon(id, km)) }
        repo.upsertPlace(spot("calm", 40.0))
        assertFalse(svc.onPlaceEnter("calm")) // not urgent: the cap holds it
        assertTrue(svc.onPlaceEnter("u1"))
        assertTrue(svc.onPlaceEnter("u2"))
        assertTrue(svc.onPlaceEnter("u3"))
        assertFalse(svc.onPlaceEnter("u4")) // the allowance of 3 is not changed by the cap
        assertEquals(1, log.all().count { !it.urgent })
        assertEquals(3, log.all().count { it.urgent })
    }

    @Test
    fun `the evidence names the cap and the gap the service applied`() = runTest {
        val repo = Repository(dir)
        val events = mutableListOf<HistoryEvent>()
        val svc = AlertService(
            repo, AlertServiceTest.FakeNotifier(), history = EventHistory(EventSink { events += it }),
            log = AlertLogStore(File(dir, "log")), dailyCap = { 2 }, minGapMs = { 2 * h },
        ) { now }
        repo.upsertPlace(spot("a", 0.0))
        repo.upsertPlace(spot("b", 8.0))
        repo.upsertPlace(spot("c", 16.0))
        assertTrue(svc.onPlaceEnter("a"))
        now += 2 * h + h / 2
        assertTrue(svc.onPlaceEnter("b")) // past the gap of 2 hours, which the default of 3 would still hold
        val sent = events.last { it.type == "notification_request" }.limit!!
        assertEquals(2, sent.dailyCap)
        assertEquals(2, sent.minGapHours)
        now += 3 * h
        assertFalse(svc.onPlaceEnter("c")) // two alerts of this kind in 24 hours is the cap
        val held = events.single { it.type == "notification_suppressed" }
        assertEquals("daily_cap", held.outcome)
        assertEquals(2, held.limit!!.dailyCap)
    }

    @Test
    fun `the default region time holds the region for 18 hours`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier) // no setting given: the default
        repo.upsertPlace(spot("p1", 0.0))
        repo.upsertPlace(spot("p2", 0.4))
        assertTrue(svc.onPlaceEnter("p1"))
        now += 17 * h
        assertFalse(svc.onPlaceEnter("p2"))
        now += 1 * h
        assertTrue(svc.onPlaceEnter("p2"))
    }

    @Test
    fun `an alert held back by a limit reports why and what the limits saw`() = runTest {
        val repo = Repository(dir)
        val events = mutableListOf<HistoryEvent>()
        val svc = watched(repo, events)
        repo.upsertPlace(spot("a", 0.0))
        repo.upsertPlace(spot("b", 8.0))
        assertTrue(svc.onPlaceEnter("a"))
        now += 1 * h
        assertFalse(svc.onPlaceEnter("b"))
        val held = events.single { it.type == "notification_suppressed" }
        assertEquals("min_gap", held.outcome)
        val e = held.limit!!
        assertEquals("place", e.kind)
        assertEquals(1, e.normalToday)
        assertEquals(60, e.sinceLastMin)
        assertTrue(e.nearestM!! > 1000) // another region, so only the gap held it back
        assertEquals(false, e.urgent)
        assertEquals(1, e.places)
    }

    @Test
    fun `a sent alert reports the same evidence, and one on the urgent allowance says so`() = runTest {
        val repo = Repository(dir)
        val events = mutableListOf<HistoryEvent>()
        val svc = watched(repo, events)
        useUpNormalLimits(repo, svc)
        val first = events.first { it.type == "notification_request" }.limit!!
        assertEquals(0, first.normalToday)
        assertEquals(false, first.urgentQuota)
        repo.upsertPlace(soon("u1", 24.0))
        assertTrue(svc.onPlaceEnter("u1"))
        val extra = events.last { it.type == "notification_request" }.limit!!
        assertEquals(true, extra.urgent)
        assertEquals(true, extra.urgentQuota)
        assertEquals(3, extra.normalToday)
    }

    @Test
    fun `a preview and a service without limits leave no evidence`() = runTest {
        val repo = Repository(dir)
        val events = mutableListOf<HistoryEvent>()
        repo.upsertPlace(spot("a", 0.0))
        assertTrue(watched(repo, events).onPlaceEnter("a", force = true))
        assertTrue(watched(repo, events, log = null).onPlaceEnter("a"))
        assertTrue(events.filter { it.type == "notification_request" }.all { it.limit == null })
    }

    @Test
    fun `a place ending within 3 days passes the region limit, one ending later does not`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo)
        repo.upsertPlace(spot("p1", 0.0))
        assertTrue(svc.onPlaceEnter("p1"))
        now += 7 * h // past the place cooldown, still inside the 18h region limit
        repo.upsertPlace(spot("later", 0.4).copy(endDate = "2026-10-14")) // 4 days left
        assertFalse(svc.onPlaceEnter("later"))
        repo.upsertPlace(spot("soon", 0.4).copy(endDate = "2026-10-13")) // 3 days left
        assertTrue(svc.onPlaceEnter("soon"))
    }

    @Test
    fun `a place ending within 3 days passes the daily cap and the gap, one ending later does not`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        listOf("a" to 0.0, "b" to 8.0, "c" to 16.0).forEach { (id, km) -> repo.upsertPlace(spot(id, km)) }
        for (id in listOf("a", "b", "c")) {
            assertTrue(svc.onPlaceEnter(id))
            now += 3 * h
        }
        now -= 3 * h // the third alert was just now: cap reached and gap not over
        repo.upsertPlace(spot("later", 24.0).copy(endDate = "2026-10-14"))
        assertFalse(svc.onPlaceEnter("later"))
        repo.upsertPlace(spot("soon", 32.0).copy(endDate = "2026-10-13"))
        assertTrue(svc.onPlaceEnter("soon"))
        assertEquals(4, notifier.shown.size)
    }

    @Test
    fun `a neighborhood alert goes out when just one of its places ends within 3 days`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo)
        repo.upsertPlace(spot("far", 8.0))
        assertTrue(svc.onPlaceEnter("far")) // starts the 3 hour gap
        now += 1 * h
        repo.upsertPlace(place(id = "a", name = "어니언 성수", latitude = 37.5446, longitude = 127.0560))
        repo.upsertPlace(place(id = "b", name = "로우키", latitude = 37.5450, longitude = 127.0565))
        repo.upsertPlace(place(id = "c", name = "무비랜드", latitude = 37.5455, longitude = 127.0570))
        assertFalse(svc.onPlaceEnter("a")) // three places 700m apart make a bundle; the gap holds it back
        repo.upsertPlace(place(id = "b", name = "로우키", latitude = 37.5450, longitude = 127.0565, endDate = "2026-10-12"))
        assertTrue(svc.onPlaceEnter("a"))
    }

    @Test
    fun `a place ending soon is still held back by its own 6 hour cooldown`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo)
        repo.upsertPlace(spot("u", 0.0).copy(endDate = "2026-10-13"))
        assertTrue(svc.onPlaceEnter("u"))
        now += 4 * h // the gap and the region limit would not stop it, the place cooldown does
        assertFalse(svc.onPlaceEnter("u"))
        now += 3 * h
        assertTrue(svc.onPlaceEnter("u"))
    }

    @Test
    fun `an item saved after the last alert of the region passes the region limit`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo)
        repo.upsertPlace(spot("p1", 0.0))
        assertTrue(svc.onPlaceEnter("p1"))
        now += 7 * h
        repo.upsertPlace(spot("p2", 0.4).copy(createdAt = now - 1 * h))
        assertTrue(svc.onPlaceEnter("p2"))
    }

    @Test
    fun `coupons of two brands near each other come as one alert`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "c1", brand = "스타벅스", benefit = "아메리카노", expiresAt = "2026-12-31"))
        repo.upsertCoupon(coupon(id = "c2", brand = "이디야", benefit = "라떼", expiresAt = "2026-11-30"))
        window(repo, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565), Triple("b|$ed|2", "이디야", 37.5450 to 127.0570))
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals(1, notifier.shown.size)
        assertEquals("📍 근처예요: 기프티콘 2장", notifier.shown.single().first)
        assertEquals("snapspot://coupon/c2", notifier.shown.single().third) // the one ending first
        assertTrue(repo.coupons.value.all { it.lastNotifiedAt == now })
        assertFalse(svc.onBranchEnter("b|$ed|2")) // already told: brand cooldown, no second alert
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `a coupon and a saved place nearby come as one alert`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "c1", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.upsertPlace(place(id = "p1", latitude = 37.5450, longitude = 127.0570))
        window(repo, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565))
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals("📍 근처예요: 기프티콘 1장, 저장한 곳 1곳", notifier.shown.single().first)
        assertEquals(now, repo.places.value.single().lastNotifiedAt)
    }

    @Test
    fun `without a log nothing is limited, as before`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier, log = null)
        listOf("a" to 0.0, "b" to 8.0, "c" to 16.0, "d" to 24.0).forEach { (id, km) -> repo.upsertPlace(spot(id, km)) }
        for (id in listOf("a", "b", "c", "d")) assertTrue(svc.onPlaceEnter(id))
        assertEquals(4, notifier.shown.size)
    }

    @Test
    fun `a preview ignores the limits and leaves no record`() = runTest {
        val repo = Repository(dir)
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, log = log)
        repo.upsertPlace(spot("a", 0.0))
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals(1, log.all().size)
        assertTrue(svc.onPlaceEnter("a", force = true))
        assertEquals(1, log.all().size)
    }

    @Test
    fun `a post that was blocked uses up no limit`() = runTest {
        val repo = Repository(dir)
        val log = AlertLogStore(File(dir, "log"))
        var result = PostResult.PERMISSION_BLOCKED
        val notifier = object : Notifier {
            override fun show(id: Int, title: String, body: String, deepLink: String) = result
        }
        val svc = service(repo, notifier, log)
        repo.upsertPlace(spot("a", 0.0))
        assertFalse(svc.onPlaceEnter("a"))
        assertEquals(0, log.all().size)
        result = PostResult.REQUEST_ACCEPTED
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals(1, log.all().size)
    }
}

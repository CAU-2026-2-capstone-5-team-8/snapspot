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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Daily cap, minimum gap, region limit and the one-alert-per-region digest, through [AlertService]. They hold
 * gifticon alerts; a saved place's alert is held only by its own cooldown (AlertService.onPlaceEnter).
 */
class AlertLimitsServiceTest {
    @TempDir
    lateinit var dir: File

    private val h = 60 * 60 * 1000L
    private var now = NOW
    private val sb = brandKey("스타벅스")

    private fun service(repo: Repository, notifier: Notifier = AlertServiceTest.FakeNotifier(), log: AlertLogStore? = AlertLogStore(File(dir, "log"))) =
        AlertService(repo, notifier, log = log) { now }

    /** Places `km` kilometers north of 어니언 성수, far enough apart to be different regions. */
    private fun spot(id: String, km: Double) = place(id = id, latitude = 37.5447 + km / 111.32, longitude = 127.0582)

    private suspend fun window(repo: Repository, vararg branches: Triple<String, String, Pair<Double, Double>>) {
        val map = branches.associate { (region, brand, at) -> region to WindowBranch("$brand 지점", brandKey(brand), at.first, at.second, false) }
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), map, 0))
    }

    /** One brand per alert, so that a brand's own 3 hour cooldown never gets in the way of the limits under test. */
    private val brands = listOf("스타벅스", "이디야", "메가커피", "투썸플레이스", "빽다방", "할리스")

    /**
     * A gifticon for each brand and its branch `km` kilometers north of 어니언 성수, all in one window. Returns each
     * brand's branch region id. `soon`: brands whose gifticon ends within 3 days. `withCoupon`: brands that get one now.
     */
    private suspend fun gifticons(
        repo: Repository, vararg at: Pair<String, Double>, soon: Set<String> = emptySet(), withCoupon: Set<String>? = null,
    ): Map<String, String> {
        val regions = at.mapIndexed { i, (brand, _) -> brand to "b|${brandKey(brand)}|$i" }.toMap()
        at.forEachIndexed { i, (brand, _) ->
            if (withCoupon == null || brand in withCoupon) {
                repo.upsertCoupon(coupon(id = "k$i", brand = brand, expiresAt = if (brand in soon) "2026-10-13" else "2026-12-31"))
            }
        }
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), at.mapIndexed { i, (brand, km) ->
            regions.getValue(brand) to WindowBranch("$brand 지점", brandKey(brand), 37.5447 + km / 111.32, 127.0582, false)
        }.toMap(), 0))
        return regions
    }

    @Test
    fun `the same region stays quiet after an alert, even once the brand cooldown has passed`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 0.4)
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스"))) // both brands are one region: one digest of both
        assertEquals(1, notifier.shown.size)
        now += 7 * h
        assertFalse(svc.onBranchEnter(b.getValue("이디야")))
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `another region waits for the 3 hour gap`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 8.0)
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        now += 1 * h
        assertFalse(svc.onBranchEnter(b.getValue("이디야")))
        now += 2 * h
        assertTrue(svc.onBranchEnter(b.getValue("이디야")))
        assertEquals(2, notifier.shown.size)
    }

    @Test
    fun `a fourth alert within a day is dropped`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val b = gifticons(repo, *brands.take(4).mapIndexed { i, brand -> brand to i * 8.0 }.toTypedArray())
        for (brand in brands.take(3)) {
            assertTrue(svc.onBranchEnter(b.getValue(brand)))
            now += 3 * h
        }
        assertFalse(svc.onBranchEnter(b.getValue(brands[3])))
        assertEquals(3, notifier.shown.size)
        now += 15 * h // the first alert is more than a day old now
        assertTrue(svc.onBranchEnter(b.getValue(brands[3])))
    }

    /** Three gifticon alerts of the first three brands, so that the daily cap is used up and the gap has not passed. */
    private suspend fun useUpNormalLimits(svc: AlertService, b: Map<String, String>) {
        for (brand in brands.take(3)) {
            assertTrue(svc.onBranchEnter(b.getValue(brand)))
            now += 3 * h
        }
        now -= 3 * h // the third alert was just now
    }

    @Test
    fun `an alert that ends soon is held by the limits like any other, and says so when it goes out`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val b = gifticons(repo, *brands.take(4).mapIndexed { i, brand -> brand to i * 8.0 }.toTypedArray(), soon = setOf(brands[3]))
        useUpNormalLimits(svc, b)
        assertFalse(svc.onBranchEnter(b.getValue(brands[3]))) // the gap
        now += 3 * h
        assertFalse(svc.onBranchEnter(b.getValue(brands[3]))) // the daily cap
        now += 21 * h
        assertTrue(svc.onBranchEnter(b.getValue(brands[3]))) // a day after the first
        assertTrue(notifier.shown.last().first.startsWith("⏰ 마감 임박 · "))
    }

    @Test
    fun `the alert for a place ending soon says so in the title and shows the days left`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(spot("u1", 0.0).copy(endDate = "2026-10-13"))
        repo.upsertPlace(spot("calm", 20.0))
        assertTrue(svc.onPlaceEnter("u1"))
        assertEquals("⏰ 마감 임박 · 저장해 둔 카페 근처예요", notifier.shown.last().first)
        assertTrue(notifier.shown.last().second.endsWith("· D-3"))
        now += 4 * h
        assertTrue(svc.onPlaceEnter("calm"))
        assertEquals("📍 저장해 둔 카페 근처예요", notifier.shown.last().first)
    }

    /** Three saved places side by side near 어니언 성수. */
    private suspend fun seongsu(repo: Repository) {
        repo.upsertPlace(place(id = "a", name = "어니언 성수", latitude = 37.5446, longitude = 127.0560))
        repo.upsertPlace(place(id = "b", name = "로우키", latitude = 37.5450, longitude = 127.0565))
        repo.upsertPlace(place(id = "c", name = "무비랜드", latitude = 37.5455, longitude = 127.0570))
    }

    @Test
    fun `a place alert does not hold back the gifticon alert of a branch nearby`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsu(repo)
        repo.upsertCoupon(coupon(id = "c1", brand = "스타벅스", expiresAt = "2026-12-31"))
        window(repo, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565))
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals("snapspot://place/a", notifier.shown.single().third)
        now += 20 * 60_000L // minutes later, inside the 3 hour gap and the 1km region
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals(2, notifier.shown.size)
        assertEquals("snapspot://coupon/c1", notifier.shown.last().third)
    }

    @Test
    fun `a gifticon alert leaves the saved places nearby to their own alerts`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsu(repo)
        repo.upsertCoupon(coupon(id = "c1", brand = "스타벅스", expiresAt = "2026-12-31"))
        window(repo, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565))
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals("🎟️ 스타벅스 지점 근처예요", notifier.shown.single().first)
        assertTrue(repo.places.value.all { it.lastNotifiedAt == null })
        assertTrue(svc.onPlaceEnter("a")) // the places still speak for themselves
        assertEquals(2, notifier.shown.size)
    }

    @Test
    fun `place alerts are not held by the limits, and using up the gifticon limits does not stop them`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, notifier, log)
        // Five places in five regions, five minutes apart: inside every limit of the default.
        for (i in 0..4) repo.upsertPlace(spot("p$i", i * 8.0))
        for (i in 0..4) {
            assertTrue(svc.onPlaceEnter("p$i"))
            now += 5 * 60_000L
        }
        // Recorded for the widget's 오늘 받은 알림, as place records: the gifticon limits below do not count them.
        assertEquals(List(5) { true }, log.all().map { it.place })
        // The gifticon side has its limits: three, then the cap.
        val b = gifticons(repo, *brands.take(4).mapIndexed { i, brand -> brand to 80.0 + i * 8.0 }.toTypedArray())
        useUpNormalLimits(svc, b)
        assertFalse(svc.onBranchEnter(b.getValue(brands[3])))
        repo.upsertPlace(spot("free", 120.0))
        now += 5 * 60_000L
        assertTrue(svc.onPlaceEnter("free")) // a place alert still goes out
    }

    @Test
    fun `place alerts are recorded as places, gifticon alerts as gifticons`() = runTest {
        suspend fun records(sub: String, setup: suspend (Repository) -> Unit, enter: suspend (AlertService) -> Boolean): List<Boolean> {
            val repo = Repository(File(dir, "repo-$sub"))
            val store = AlertLogStore(File(dir, "log-$sub"))
            setup(repo)
            assertTrue(enter(service(repo, log = store)))
            return store.all().map { it.place }
        }
        // place alerts: one place record per alert, places side by side included
        assertEquals(listOf(true), records("place", { it.upsertPlace(spot("p", 0.0)) }, { it.onPlaceEnter("p") }))
        assertEquals(listOf(true), records("side by side", { seongsu(it) }, { it.onPlaceEnter("a") }))
        // a gifticon, also with a saved place nearby: one gifticon alert
        suspend fun addCoupon(r: Repository) = r.upsertCoupon(coupon(id = "k", brand = "스타벅스", expiresAt = "2026-12-31"))
        assertEquals(listOf(false), records("coupon", { addCoupon(it); window(it, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565)) }, { it.onBranchEnter("b|$sb|1") }))
        assertEquals(listOf(false), records("mixed", {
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
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 0.4)
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        now += 7 * h // past the brand cooldown and the gap, inside the default 18 hours
        assertFalse(svc.onBranchEnter(b.getValue("이디야")))
        hours = 6 // the user shortens it: the next decision uses the new time
        assertTrue(svc.onBranchEnter(b.getValue("이디야")))
    }

    /** A service whose daily cap and gap are read from `cap` and `gap` at every decision, like the user's settings. */
    private fun withLimits(repo: Repository, cap: () -> Int, gap: () -> Long, log: AlertLogStore = AlertLogStore(File(dir, "log"))) =
        AlertService(repo, AlertServiceTest.FakeNotifier(), log = log, dailyCap = cap, minGapMs = gap) { now }

    @Test
    fun `a changed daily cap counts from the next decision on`() = runTest {
        val repo = Repository(dir)
        var cap = 3
        val svc = withLimits(repo, { cap }, { MIN_ALERT_GAP_MS })
        val b = gifticons(repo, *brands.take(3).mapIndexed { i, brand -> brand to i * 8.0 }.toTypedArray())
        assertTrue(svc.onBranchEnter(b.getValue(brands[0])))
        now += 3 * h
        assertTrue(svc.onBranchEnter(b.getValue(brands[1])))
        now += 3 * h
        cap = 2 // the user lowers it: two alerts are already out, so the next one is held back
        assertFalse(svc.onBranchEnter(b.getValue(brands[2])))
        cap = 3 // and raises it again
        assertTrue(svc.onBranchEnter(b.getValue(brands[2])))
    }

    @Test
    fun `a changed gap counts from the next decision on`() = runTest {
        val repo = Repository(dir)
        var gap = MIN_ALERT_GAP_MS
        val svc = withLimits(repo, { DAILY_ALERT_CAP }, { gap })
        val b = gifticons(repo, *brands.take(3).mapIndexed { i, brand -> brand to i * 8.0 }.toTypedArray())
        assertTrue(svc.onBranchEnter(b.getValue(brands[0])))
        now += 90 * 60_000L
        assertFalse(svc.onBranchEnter(b.getValue(brands[1]))) // 3 hours not over
        gap = minGapMs(1)
        assertTrue(svc.onBranchEnter(b.getValue(brands[1]))) // 1 hour is
        now += 4 * h
        gap = minGapMs(6)
        assertFalse(svc.onBranchEnter(b.getValue(brands[2]))) // 4 hours since the last one, 6 wanted
        now += 2 * h
        assertTrue(svc.onBranchEnter(b.getValue(brands[2])))
    }

    @Test
    fun `the default cap and gap behave as before`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = AlertService(repo, notifier, log = AlertLogStore(File(dir, "log")), dailyCap = { DAILY_ALERT_CAP }, minGapMs = { MIN_ALERT_GAP_MS }) { now }
        val b = gifticons(repo, *brands.take(4).mapIndexed { i, brand -> brand to i * 8.0 }.toTypedArray())
        assertTrue(svc.onBranchEnter(b.getValue(brands[0])))
        now += MIN_ALERT_GAP_MS - 1
        assertFalse(svc.onBranchEnter(b.getValue(brands[1]))) // a millisecond short of 3 hours
        now += 1
        assertTrue(svc.onBranchEnter(b.getValue(brands[1])))
        now += 3 * h
        assertTrue(svc.onBranchEnter(b.getValue(brands[2])))
        now += 3 * h
        assertFalse(svc.onBranchEnter(b.getValue(brands[3]))) // the fourth within a day
        assertEquals(3, notifier.shown.size)
    }

    @Test
    fun `a lowered daily cap holds gifticon alerts, not place alerts`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = AlertService(repo, notifier, log = AlertLogStore(File(dir, "log")), dailyCap = { 1 }, minGapMs = { MIN_ALERT_GAP_MS }) { now }
        repo.upsertPlace(spot("a", 0.0))
        repo.upsertPlace(spot("b", 8.0))
        val g = gifticons(repo, "스타벅스" to 80.0, "이디야" to 88.0)
        assertTrue(svc.onPlaceEnter("a"))
        assertTrue(svc.onBranchEnter(g.getValue("스타벅스")))
        now += 3 * h
        assertTrue(svc.onPlaceEnter("b")) // places are not capped
        assertFalse(svc.onBranchEnter(g.getValue("이디야"))) // one gifticon alert is the cap
        assertEquals(3, notifier.shown.size)
    }

    @Test
    fun `the evidence names the cap and the gap the service applied`() = runTest {
        val repo = Repository(dir)
        val events = mutableListOf<HistoryEvent>()
        val svc = AlertService(
            repo, AlertServiceTest.FakeNotifier(), history = EventHistory(EventSink { events += it }),
            log = AlertLogStore(File(dir, "log")), dailyCap = { 2 }, minGapMs = { 2 * h },
        ) { now }
        val b = gifticons(repo, *brands.take(3).mapIndexed { i, brand -> brand to i * 8.0 }.toTypedArray())
        assertTrue(svc.onBranchEnter(b.getValue(brands[0])))
        now += 2 * h + h / 2
        assertTrue(svc.onBranchEnter(b.getValue(brands[1]))) // past the gap of 2 hours, which the default of 3 would still hold
        val sent = events.last { it.type == "notification_request" }.limit!!
        assertEquals(2, sent.dailyCap)
        assertEquals(2, sent.minGapHours)
        now += 3 * h
        assertFalse(svc.onBranchEnter(b.getValue(brands[2]))) // two alerts of this kind in 24 hours is the cap
        val held = events.single { it.type == "notification_suppressed" }
        assertEquals("daily_cap", held.outcome)
        assertEquals(2, held.limit!!.dailyCap)
    }

    @Test
    fun `the default region time holds the region for 18 hours`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo) // no setting given: the default
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 0.4)
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        now += 17 * h
        assertFalse(svc.onBranchEnter(b.getValue("이디야")))
        now += 1 * h
        assertTrue(svc.onBranchEnter(b.getValue("이디야")))
    }

    @Test
    fun `an alert held back by a limit reports why and what the limits saw`() = runTest {
        val repo = Repository(dir)
        val events = mutableListOf<HistoryEvent>()
        val svc = watched(repo, events)
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 8.0)
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        now += 1 * h
        assertFalse(svc.onBranchEnter(b.getValue("이디야")))
        val held = events.single { it.type == "notification_suppressed" }
        assertEquals("min_gap", held.outcome)
        val e = held.limit!!
        assertEquals("coupon", e.kind)
        assertEquals(1, e.normalToday)
        assertEquals(60, e.sinceLastMin)
        assertTrue(e.nearestM!! > 1000) // another region, so only the gap held it back
        assertEquals(false, e.urgent)
        assertEquals(1, e.coupons)
        assertEquals(0, e.places)
    }

    @Test
    fun `a sent alert reports the same evidence, and whether it holds something that ends soon`() = runTest {
        val repo = Repository(dir)
        val events = mutableListOf<HistoryEvent>()
        val svc = watched(repo, events)
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 24.0, soon = setOf("이디야"))
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        now += 3 * h
        assertTrue(svc.onBranchEnter(b.getValue("이디야")))
        val (first, second) = events.filter { it.type == "notification_request" }.map { it.limit!! }
        assertEquals(0, first.normalToday)
        assertEquals(false, first.urgent)
        assertEquals(1, second.normalToday)
        assertEquals(true, second.urgent)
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
    fun `a gifticon ending within 3 days waits for the region limit, unless it was saved after the last alert there`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo)
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 0.4, soon = setOf("이디야"), withCoupon = setOf("스타벅스"))
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        now += 7 * h // past the brand cooldown, still inside the 18h region limit
        repo.upsertCoupon(coupon(id = "soon", brand = "이디야", expiresAt = "2026-10-13"))
        assertFalse(svc.onBranchEnter(b.getValue("이디야")))
        repo.upsertCoupon(coupon(id = "soon", brand = "이디야", expiresAt = "2026-10-13").copy(createdAt = now))
        assertTrue(svc.onBranchEnter(b.getValue("이디야")))
    }

    @Test
    fun `a place ending soon is still held back by its own 6 hour cooldown`() = runTest {
        val repo = Repository(dir)
        val svc = AlertService(repo, AlertServiceTest.FakeNotifier(), log = AlertLogStore(File(dir, "log")), regionLimitMs = { regionLimitMs(3) }) { now }
        repo.upsertPlace(spot("u", 0.0).copy(endDate = "2026-10-13"))
        assertTrue(svc.onPlaceEnter("u"))
        now += 4 * h
        assertFalse(svc.onPlaceEnter("u"))
        now += 3 * h
        assertTrue(svc.onPlaceEnter("u"))
    }

    @Test
    fun `an item saved after the last alert of the region passes the region limit`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo)
        val b = gifticons(repo, "스타벅스" to 0.0, "이디야" to 0.4, withCoupon = setOf("스타벅스"))
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        now += 7 * h
        repo.upsertCoupon(coupon(id = "new", brand = "이디야", expiresAt = "2026-12-31").copy(createdAt = now - 1 * h))
        assertTrue(svc.onBranchEnter(b.getValue("이디야")))
    }

    @Test
    fun `coupons of two brands near each other come as one alert`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val ed = brandKey("이디야")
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
    fun `a gifticon alert does not fold in a saved place nearby`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "c1", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.upsertPlace(place(id = "p1", latitude = 37.5450, longitude = 127.0570))
        window(repo, Triple("b|$sb|1", "스타벅스", 37.5446 to 127.0565))
        assertTrue(svc.onBranchEnter("b|$sb|1"))
        assertEquals("🎟️ 스타벅스 지점 근처예요", notifier.shown.single().first)
        assertNull(repo.places.value.single().lastNotifiedAt)
    }

    @Test
    fun `without a log nothing is limited, as before`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier, log = null)
        val b = gifticons(repo, *brands.take(4).mapIndexed { i, brand -> brand to i * 8.0 }.toTypedArray())
        for (brand in brands.take(4)) assertTrue(svc.onBranchEnter(b.getValue(brand)))
        assertEquals(4, notifier.shown.size)
    }

    @Test
    fun `a preview ignores the limits and leaves no record`() = runTest {
        val repo = Repository(dir)
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, log = log)
        val b = gifticons(repo, "스타벅스" to 0.0)
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        assertEquals(1, log.all().size)
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스"), force = true))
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
        val b = gifticons(repo, "스타벅스" to 0.0)
        assertFalse(svc.onBranchEnter(b.getValue("스타벅스")))
        assertEquals(0, log.all().size)
        result = PostResult.REQUEST_ACCEPTED
        assertTrue(svc.onBranchEnter(b.getValue("스타벅스")))
        assertEquals(1, log.all().size)
    }
}

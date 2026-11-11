package com.capstone.snapspot.notify

import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.place
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.data.WindowBranch
import com.capstone.snapspot.data.WindowState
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
        assertEquals("📍 근처예요: 쿠폰 2장", notifier.shown.single().first)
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
        assertEquals("📍 근처예요: 쿠폰 1장, 저장한 곳 1곳", notifier.shown.single().first)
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

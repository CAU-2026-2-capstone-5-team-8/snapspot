package com.capstone.snapspot.notify

import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.place
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.data.WindowBranch
import com.capstone.snapspot.data.WindowState
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** A walk past saved places (core/WalkAlerts.kt), through [AlertService] with its limits on. */
class WalkAlertServiceTest {
    @TempDir
    lateinit var dir: File

    private val min = 60_000L
    private var now = NOW
    private val suppressed = mutableListOf<String?>()
    private val history = EventHistory(EventSink { if (it.type == "notification_suppressed") suppressed += it.outcome })

    /** Five places 150 m apart along one street, `p1` at the south end. */
    private suspend fun street(repo: Repository) {
        for (i in 1..5) repo.upsertPlace(place(id = "p$i", name = "가게$i", latitude = 37.5447 + (i - 1) * 150 / 111_320.0, longitude = 127.0582))
    }

    private fun service(repo: Repository, notifier: Notifier, log: AlertLogStore = AlertLogStore(File(dir, "log")), dailyCap: Int = 3) =
        AlertService(repo, notifier, bundleName = { "성수동" }, history = history, log = log, dailyCap = { dailyCap }) { now }

    @Test
    fun `walking the street gives the neighborhood alert, then a place alert every 4 minutes or more`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo)
        // About a minute and a half per place, as on foot.
        val walk = listOf("p1" to 0L, "p2" to 2 * min, "p3" to 4 * min, "p4" to 6 * min, "p5" to 8 * min)
        val sent = walk.map { (id, at) -> now = NOW + at; svc.onPlaceEnter(id) }
        assertEquals(listOf(true, false, true, false, true), sent)
        assertEquals("📍 성수동에 가 볼 곳이 4곳 있어요", notifier.shown[0].first)
        assertEquals(listOf("snapspot://place/p3", "snapspot://place/p5"), notifier.shown.drop(1).map { it.third })
        assertEquals(listOf<String?>("follow_gap", "follow_gap"), suppressed)
    }

    @Test
    fun `the places the neighborhood alert told of still get their own alert later on the walk`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo)
        assertTrue(svc.onPlaceEnter("p1"))
        now = NOW + 5 * min
        assertTrue(svc.onPlaceEnter("p2"))
        now = NOW + 10 * min
        assertTrue(svc.onPlaceEnter("p3"))
        assertEquals(listOf("snapspot://bundle/p1", "snapspot://place/p2", "snapspot://place/p3"), notifier.shown.map { it.third })
        // The same place does not speak twice on the walk.
        now = NOW + 20 * min
        assertFalse(svc.onPlaceEnter("p2"))
        assertEquals("place_ended_or_cooldown", suppressed.last())
    }

    @Test
    fun `a walk's own place alerts do not use up the daily cap`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, notifier, log, dailyCap = 1)
        street(repo)
        assertTrue(svc.onPlaceEnter("p1"))
        now = NOW + 5 * min
        assertTrue(svc.onPlaceEnter("p3"))
        now = NOW + 10 * min
        assertTrue(svc.onPlaceEnter("p5"))
        assertEquals(3, notifier.shown.size)
        // Only the first alert of the area is counted against the limits.
        assertEquals(1, log.all().size)
    }

    @Test
    fun `once the walk is over the area is held by the limits again`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo)
        assertTrue(svc.onPlaceEnter("p1"))
        // Back 40 minutes later: no walk any more, and the region has had its alert.
        now = NOW + 40 * min
        assertFalse(svc.onPlaceEnter("p3"))
        assertEquals(1, notifier.shown.size)
        assertEquals("min_gap", suppressed.last())
    }

    @Test
    fun `asking before a step check says the same as the real entry would`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo)
        assertTrue(svc.onPlaceEnter("p1"))
        now = NOW + 2 * min
        assertEquals("follow_gap", svc.blockedReason("p2"))
        now = NOW + 6 * min
        assertNull(svc.blockedReason("p2"))
        // Asking did not stamp anything.
        assertNull(repo.places.value.single { it.id == "p2" }.lastNotifiedAt)
    }

    @Test
    fun `a coupon alert on the walk leaves the places to their own alerts`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo)
        val region = "b|${brandKey("스타벅스")}|1"
        repo.upsertCoupon(coupon(id = "c", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), mapOf(region to WindowBranch("스타벅스 성수점", brandKey("스타벅스"), 37.5450, 127.0582, false)), 0))
        assertTrue(svc.onPlaceEnter("p1"))
        now = NOW + 2 * min
        assertTrue(svc.onBranchEnter(region))
        // The plain coupon alert, not a digest that names the street's places again.
        assertEquals("snapspot://coupon/c", notifier.shown.last().third)
        assertTrue(repo.places.value.filter { it.id != "p1" }.all { it.lastNotifiedAt == null })
    }
}

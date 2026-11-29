package com.capstone.snapspot.notify

import com.capstone.snapspot.core.BLOCKED_ON_SCREEN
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
import com.capstone.snapspot.diagnostics.HistoryEvent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * [AlertService.blockedReason]: asked before an alert is held for a step check. It must give the reason the real
 * entry would record, and leave no trace of having asked.
 */
class AlertDryRunTest {
    @TempDir
    lateinit var dir: File

    private val key = brandKey("스타벅스")
    private val region = "b|$key|42"
    private val events = mutableListOf<HistoryEvent>()
    private val notifier = AlertServiceTest.FakeNotifier()
    private var now = NOW

    private fun service(repo: Repository, onScreen: () -> Boolean = { false }, pausedUntil: () -> Long? = { null }, dailyCap: () -> Int = { 3 }) =
        AlertService(repo, notifier, onScreen = onScreen, history = EventHistory(EventSink { events += it }),
            log = AlertLogStore(File(dir, "log")), pausedUntil = pausedUntil, dailyCap = dailyCap) { now }

    @Test
    fun `an alert that could go out is not blocked, and asking neither posts nor records nor starts a cooldown`() = runTest {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c", expiresAt = "2026-12-31"))
        val svc = service(repo)
        assertNull(svc.blockedReason(region))
        assertTrue(notifier.shown.isEmpty())
        assertTrue(events.isEmpty())
        assertNull(repo.coupons.value.single().lastNotifiedAt)
        // The real entry afterwards still goes out: asking used up nothing.
        assertTrue(svc.onBranchEnter(region))
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `a brand that just alerted is blocked by its cooldown, as the real entry would record`() = runTest {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c", expiresAt = "2026-12-31"))
        val svc = service(repo)
        assertTrue(svc.onBranchEnter(region))
        events.clear()
        assertEquals("brand_cooldown", svc.blockedReason("b|$key|43"))
        assertTrue(events.isEmpty())
        svc.onBranchEnter("b|$key|43")
        assertEquals("brand_cooldown", events.single { it.type == "notification_suppressed" }.outcome)
    }

    @Test
    fun `a brand without a usable coupon, paused alerts and the open app each give their own reason`() = runTest {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c", usedAt = 1))
        assertEquals("no_usable_coupon", service(repo).blockedReason(region))
        assertEquals("paused", service(repo, pausedUntil = { NOW + 60_000 }).blockedReason(region))
        assertEquals(BLOCKED_ON_SCREEN, service(repo, onScreen = { true }).blockedReason(region))
        assertTrue(events.isEmpty())
    }

    @Test
    fun `a used up daily cap blocks, and the day's count is not touched by asking`() = runTest {
        val repo = Repository(dir)
        // Two brands far apart, one gifticon alert a day: the first uses the day up.
        val ed = brandKey("이디야")
        val far = "b|$ed|7"
        repo.upsertCoupon(coupon(id = "c", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.upsertCoupon(coupon(id = "e", brand = "이디야", expiresAt = "2026-12-31"))
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), mapOf(
            region to WindowBranch("스타벅스 성수점", key, 37.5447, 127.0582, false),
            far to WindowBranch("이디야 뚝섬점", ed, 37.5447 + 5 / 111.32, 127.0582, false),
        ), 0))
        val svc = service(repo, dailyCap = { 1 })
        assertNull(svc.blockedReason(region))
        assertNull(svc.blockedReason(region)) // asking twice changes nothing
        assertTrue(svc.onBranchEnter(region))
        now += 4 * 60 * 60 * 1000L // past the minimum gap, so only the cap is left to block
        assertEquals("daily_cap", svc.blockedReason(far))
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `a place right after another place alert is blocked by the place gap, and free again 4 minutes on`() = runTest {
        val repo = Repository(dir)
        repo.upsertPlace(place(id = "p1", latitude = 37.5447, longitude = 127.0582))
        repo.upsertPlace(place(id = "p2", latitude = 37.5447 + 1 / 111.32, longitude = 127.0582))
        val svc = service(repo, dailyCap = { 1 })
        assertTrue(svc.onPlaceEnter("p1"))
        now += 60_000L
        assertEquals("place_gap", svc.blockedReason("p2"))
        now += 3 * 60_000L
        assertNull(svc.blockedReason("p2")) // the daily cap is for gifticons only
        assertNull(repo.places.value.single { it.id == "p2" }.lastNotifiedAt)
    }

    @Test
    fun `a place that is gone is blocked as unknown`() = runTest {
        assertEquals("unknown_place", service(Repository(dir)).blockedReason("nowhere"))
    }
}

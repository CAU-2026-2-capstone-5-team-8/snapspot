package com.capstone.snapspot.notify

import com.capstone.snapspot.core.ALERTS_OFF
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.place
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.MorningStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.HistoryEvent
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

class MorningAlertServiceTest {
    @TempDir
    lateinit var dir: File

    // Deadlines are read in the machine's own zone (core/Coupons.kt), so the morning is too.
    private val zone = ZoneId.systemDefault()
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 10, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
    private var now = at(10, 9)
    private val notifier = AlertServiceTest.FakeNotifier()
    private val events = mutableListOf<HistoryEvent>()
    private val last get() = events.last().outcome
    private var on = true
    private var paused: Long? = null

    private fun service(repo: Repository, show: Notifier = notifier) = MorningAlertService(
        repo, show, MorningStore(dir), EventHistory(EventSink { events += it }),
        enabled = { on }, pausedUntil = { paused }, zone = { zone }, clock = { now },
    )

    private suspend fun repo() = Repository(dir).apply {
        upsertPlace(place(id = "p", name = "향수 팝업", endDate = "2026-10-12"))
        upsertCoupon(coupon(id = "c", brand = "스타벅스", benefit = "라떼", expiresAt = "2026-10-11"))
    }

    @Test
    fun `once a morning, with the soonest one to open`() = runTest {
        val svc = service(repo())
        assertTrue(svc.send())
        assertEquals(Triple("⏰ 마감 임박 · 기프티콘 1장, 저장한 곳 1곳", "스타벅스 라떼(D-1), 향수 팝업(D-2)", "snapspot://coupon/c"), notifier.shown.single())
        now = at(10, 9, 30)
        assertFalse(svc.send())
        assertEquals("already_posted", last)
        assertFalse(service(repo()).send(), "also after a restart")
        now = at(11, 9)
        assertTrue(svc.send(), "the next morning")
        assertEquals(2, notifier.shown.size)
    }

    @Test
    fun `two runs at once post one`() = runTest {
        val svc = service(repo())
        assertEquals(1, listOf(async { svc.send() }, async { svc.send() }).awaitAll().count { it })
    }

    @Test
    fun `switched off, at rest or outside the morning it is dropped`() = runTest {
        val svc = service(repo())
        on = false
        assertFalse(svc.send())
        assertEquals("off", last)
        on = true
        for (until in listOf(now + 1, ALERTS_OFF)) {
            paused = until
            assertFalse(svc.send())
            assertEquals("paused", last)
        }
        paused = now - 1 // a rest that has run out
        now = at(10, 15)
        assertFalse(svc.send())
        assertEquals("not_morning", last)
        assertTrue(notifier.shown.isEmpty())
        now = at(11, 9)
        assertTrue(svc.send(), "the next morning is not affected")
    }

    @Test
    fun `nothing that ends soon is no alert, and something saved later that morning still is`() = runTest {
        val repo = Repository(dir)
        val svc = service(repo)
        assertFalse(svc.send())
        assertEquals("nothing_ends", last)
        repo.upsertPlace(place(id = "p", endDate = "2026-10-10"))
        assertTrue(svc.send())
    }

    @Test
    fun `an alert the phone did not take is not counted as the day's`() = runTest {
        var result = PostResult.PERMISSION_BLOCKED
        val svc = service(repo(), object : Notifier {
            override fun show(id: Int, title: String, body: String, deepLink: String) = result
        })
        assertFalse(svc.send())
        assertEquals("permission_blocked", last)
        result = PostResult.REQUEST_ACCEPTED
        assertTrue(svc.send())
    }

    @Test
    fun `the nearby alerts of the day are the same after it`() = runTest {
        val repo = repo()
        val log = AlertLogStore(File(dir, "log"))
        assertTrue(service(repo).send())
        assertTrue(log.all().isEmpty())
        assertNull(repo.places.value.single().lastNotifiedAt)
        assertNull(repo.coupons.value.single().lastNotifiedAt)
        assertTrue(AlertService(repo, notifier, log = log) { now }.onPlaceEnter("p"))
    }
}

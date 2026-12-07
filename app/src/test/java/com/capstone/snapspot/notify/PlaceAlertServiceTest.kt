package com.capstone.snapspot.notify

import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.place
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Walking past saved places through [AlertService], with the gifticon limits at their defaults: each place speaks. */
class PlaceAlertServiceTest {
    @TempDir
    lateinit var dir: File

    private val min = 60_000L
    private val h = 60 * min
    private var now = NOW
    private val suppressed = mutableListOf<String?>()
    private val history = EventHistory(EventSink { if (it.type == "notification_suppressed") suppressed += it.outcome })

    /** `n` places `gap` metres apart along one street, `p1` at the south end. */
    private suspend fun street(repo: Repository, n: Int = 5, gap: Double = 160.0) {
        for (i in 1..n) repo.upsertPlace(place(id = "p$i", name = "가게$i", latitude = 37.5447 + (i - 1) * gap / 111_320.0, longitude = 127.0582))
    }

    private fun service(repo: Repository, notifier: Notifier, log: AlertLogStore = AlertLogStore(File(dir, "log"))) =
        AlertService(repo, notifier, history = history, log = log) { now }

    @Test
    fun `walking the street, every saved place speaks`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo)
        val sent = (1..5).map { i -> now = NOW + (i - 1) * 2 * min; svc.onPlaceEnter("p$i") }
        assertEquals(List(5) { true }, sent)
        assertEquals((1..5).map { "snapspot://place/p$it" }, notifier.shown.map { it.third })
        assertTrue(suppressed.isEmpty())
    }

    @Test
    fun `ten places on a walk are ten alerts, even next door to each other and a minute apart`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, notifier, log)
        street(repo, n = 10, gap = 40.0)
        for (i in 1..10) {
            now = NOW + (i - 1) * min
            assertTrue(svc.onPlaceEnter("p$i"), "p$i")
        }
        assertEquals(10, notifier.shown.size)
        // Kept as place records (for 오늘 받은 알림), never counted against the gifticon limits.
        assertEquals(List(10) { true }, log.all().map { it.place })
    }

    @Test
    fun `two shops in one building come as one alert, and neither rings again`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo, n = 2, gap = 15.0)
        repo.upsertPlace(place(id = "far", name = "먼 가게", latitude = 37.5447 + 40 / 111_320.0, longitude = 127.0582))
        assertTrue(svc.onPlaceEnter("p1"))
        assertEquals(Triple("📍 저장해 둔 곳 2곳 근처예요", "가게1, 가게2", "snapspot://place/p1"), notifier.shown.single())
        assertTrue(repo.places.value.filter { it.id in setOf("p1", "p2") }.all { it.lastNotifiedAt == NOW })
        assertFalse(svc.onPlaceEnter("p2"))
        assertEquals("place_ended_or_cooldown", suppressed.last())
        // 40 m on is another spot: its own alert.
        assertTrue(svc.onPlaceEnter("far"))
        assertEquals("snapspot://place/far", notifier.shown.last().third)
        assertEquals("📍 저장해 둔 카페 근처예요", notifier.shown.last().first)
    }

    @Test
    fun `a neighbour alerted earlier today is left out of the alert, not stamped again`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo, n = 1)
        val earlier = NOW - 60 * min
        repo.upsertPlace(place(id = "next", name = "옆 가게", latitude = 37.5447 + 10 / 111_320.0, longitude = 127.0582, lastNotifiedAt = earlier))
        assertTrue(svc.onPlaceEnter("p1"))
        assertEquals("가게1", notifier.shown.single().second)
        assertEquals(earlier, repo.places.value.single { it.id == "next" }.lastNotifiedAt)
    }

    @Test
    fun `the same place does not speak twice within its cooldown, and does after it`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo, n = 1)
        assertTrue(svc.onPlaceEnter("p1"))
        now += 30 * min
        assertFalse(svc.onPlaceEnter("p1"))
        assertEquals("place_ended_or_cooldown", suppressed.last())
        now += 6 * h
        assertTrue(svc.onPlaceEnter("p1"))
    }

    @Test
    fun `coming back the same way within six hours, the places already told of stay quiet`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo, n = 3)
        for (i in 1..3) assertTrue(svc.onPlaceEnter("p$i"))
        now += 60 * min
        for (i in 3 downTo 1) assertFalse(svc.onPlaceEnter("p$i"))
        assertEquals(3, notifier.shown.size)
    }
}

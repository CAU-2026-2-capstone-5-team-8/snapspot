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

/** Walking past saved places (core/PlaceAlerts.kt), through [AlertService] with the gifticon limits at their defaults. */
class PlaceAlertServiceTest {
    @TempDir
    lateinit var dir: File

    private val min = 60_000L
    private val h = 60 * min
    private var now = NOW
    private val suppressed = mutableListOf<String?>()
    private val history = EventHistory(EventSink { if (it.type == "notification_suppressed") suppressed += it.outcome })

    /** `n` places 160 m apart along one street (each its own spot), `p1` at the south end. */
    private suspend fun street(repo: Repository, n: Int = 5) {
        for (i in 1..n) repo.upsertPlace(place(id = "p$i", name = "가게$i", latitude = 37.5447 + (i - 1) * 160 / 111_320.0, longitude = 127.0582))
    }

    private fun service(repo: Repository, notifier: Notifier, log: AlertLogStore = AlertLogStore(File(dir, "log"))) =
        AlertService(repo, notifier, bundleName = { "성수동" }, history = history, log = log) { now }

    @Test
    fun `walking the street, a place speaks whenever 4 minutes have passed since the last place alert`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo)
        // About two minutes per place, as on foot.
        val sent = (1..5).map { i -> now = NOW + (i - 1) * 2 * min; svc.onPlaceEnter("p$i") }
        assertEquals(listOf(true, false, true, false, true), sent)
        assertEquals(listOf("snapspot://place/p1", "snapspot://place/p3", "snapspot://place/p5"), notifier.shown.map { it.third })
        assertEquals(listOf<String?>("place_gap", "place_gap"), suppressed)
    }

    @Test
    fun `a long walk is not cut short by the gifticon limits`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val log = AlertLogStore(File(dir, "log"))
        val svc = service(repo, notifier, log)
        street(repo, n = 12)
        // Twelve places, five minutes apart: more than the 3 a day, inside the 3 hour gap and the 1 km region.
        for (i in 1..12) {
            now = NOW + (i - 1) * 5 * min
            assertTrue(svc.onPlaceEnter("p$i"), "p$i")
        }
        assertEquals(12, notifier.shown.size)
        assertEquals(0, log.all().size)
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
    fun `coming back the same way an hour later, the places not yet told of still speak`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        street(repo, n = 3)
        assertTrue(svc.onPlaceEnter("p1"))
        now += 2 * min
        assertFalse(svc.onPlaceEnter("p2")) // the gap
        now += 60 * min
        assertTrue(svc.onPlaceEnter("p2"))
        now += 2 * min
        assertFalse(svc.onPlaceEnter("p1")) // its own cooldown
        assertEquals(2, notifier.shown.size)
    }
}

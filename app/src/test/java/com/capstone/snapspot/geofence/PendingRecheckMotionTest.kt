package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.*
import com.capstone.snapspot.core.motion.ActivityPolicy
import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.core.motion.MotionState
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.HistoryEvent
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.notify.AlertService
import com.capstone.snapspot.notify.AlertServiceTest.FakeNotifier
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** A held alert rechecked under the activity policy: the PendingRecheck wiring, the record, and the GPS-free wait. */
class PendingRecheckMotionTest {
    @TempDir lateinit var dir: File
    private val key = brandKey("스타벅스")
    private val heldId = "b|$key|42"
    private val nearFix = Fix(Coords(37.5, 127.0), 1f)
    private fun held() = PendingAlert(heldId, key, 37.5, 127.0, NOW - 1000,
        Trace(attemptId = "attempt", eventId = "event", regionId = heldId, variant = "activity", motion = "activity=vehicle;age=1s"))

    private val events = mutableListOf<HistoryEvent>()
    private suspend fun setup(): Triple<PendingStore, FakeNotifier, PendingRecheck> {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c", expiresAt = "2026-12-31"))
        val pending = PendingStore(dir)
        pending.add(held())
        val notifier = FakeNotifier()
        val alerts = AlertService(repo, notifier) { NOW }
        val history = EventHistory(EventSink { events += it })
        return Triple(pending, notifier, PendingRecheck(pending, alerts, history, policy = ActivityPolicy, variantId = "activity") { NOW })
    }

    private fun reading(s: MotionState) = MotionReading(activity = s, activityAgeMs = 3_000, sinceChangeMs = 3_000)

    @Test fun `a vehicle state keeps the hold and needs no position`() = runTest {
        val (pending, notifier, recheck) = setup()
        recheck.check(null, Trace(), motion = reading(MotionState.VEHICLE))
        assertTrue(notifier.shown.isEmpty())
        assertEquals(1, pending.all().size)
    }

    @Test fun `a walking state with a fix near the place alerts and settles the hold`() = runTest {
        val (pending, notifier, recheck) = setup()
        recheck.check(nearFix, Trace(), motion = reading(MotionState.WALKING))
        assertEquals(1, notifier.shown.size)
        assertTrue(pending.all().isEmpty())
    }

    @Test fun `the recheck record carries the variant and what was read`() = runTest {
        val (_, _, recheck) = setup()
        recheck.check(nearFix, Trace(), motion = reading(MotionState.WALKING))
        val e = events.first { it.type == "vehicle_recheck" }
        assertEquals("activity", e.trace.variant)
        assertEquals("activity=walking;age=3s;since=3s", e.trace.motion)
        assertEquals("event", e.trace.eventId) // joins to the entry record, so alert delay can be measured
    }
}

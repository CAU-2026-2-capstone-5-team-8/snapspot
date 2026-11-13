package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PENDING_MAX_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Every row of the PDF table (page 3) for the activity policy, the step policy's unchanged rules, and the hybrid choice. */
class MotionPoliciesTest {
    private val now = 10_000_000L
    private val place = Coords(37.5, 127.0)
    private val held = PendingAlert("p", "p", place.latitude, place.longitude, since = now - 60_000)
    private val nearFix = Fix(place, 1f)
    private val fast = 5f // 18 km/h
    private val slow = 1.2f

    private fun act(state: MotionState, ageS: Long = 5, prev: MotionState? = null, sinceS: Long = 600) =
        MotionReading(activity = state, activityAgeMs = ageS * 1000, previousActivity = prev, sinceChangeMs = sinceS * 1000)

    // ---- activity: entry, the PDF table ----

    @Test fun `fast and on foot is a runner and alerts at once`() =
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(fast, null, act(MotionState.WALKING)).action)

    @Test fun `fast and in a vehicle is held`() {
        val d = ActivityPolicy.entry(fast, null, act(MotionState.VEHICLE))
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("activity_vehicle", d.reason)
    }

    @Test fun `slow and on foot alerts at once, not after a minute`() =
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(slow, null, act(MotionState.WALKING)).action)

    @Test fun `slow but the OS says vehicle is a jam and is held`() =
        assertEquals(EntryAction.HOLD, ActivityPolicy.entry(slow, null, act(MotionState.VEHICLE)).action)

    @Test fun `still right after a vehicle is a bus at a stop and is held`() {
        val d = ActivityPolicy.entry(slow, null, act(MotionState.STILL, prev = MotionState.VEHICLE, sinceS = 120))
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("activity_still_after_vehicle", d.reason)
    }

    @Test fun `still after a fast trail speed is held too`() =
        assertEquals(EntryAction.HOLD, ActivityPolicy.entry(slow, trailSpeed = fast, m = act(MotionState.STILL)).action)

    @Test fun `still and slow before is a person standing there and alerts`() =
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(slow, 1f, act(MotionState.STILL, prev = MotionState.WALKING)).action)

    @Test fun `a vehicle that ended long ago does not make a standing person a bus`() =
        assertEquals(EntryAction.ALERT_NOW,
            ActivityPolicy.entry(slow, null, act(MotionState.STILL, prev = MotionState.VEHICLE, sinceS = 3 * 3600)).action)

    @Test fun `no fresh state falls back to speed alone`() {
        val none = MotionReading()
        val stale = act(MotionState.WALKING, ageS = 20 * 60)
        val unknown = act(MotionState.UNKNOWN)
        for (m in listOf(none, stale, unknown)) {
            assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(slow, null, m).action)
            assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(null, null, m).action)
            assertEquals(EntryAction.HOLD, ActivityPolicy.entry(fast, null, m).action)
        }
    }

    // ---- activity: recheck ----

    @Test fun `a vehicle or still state keeps waiting without needing a position`() {
        for (s in listOf(MotionState.VEHICLE, MotionState.STILL)) {
            val m = act(s)
            assertFalse(ActivityPolicy.needsPosition(held, now, m))
            assertEquals(PendingDecision.RECHECK, ActivityPolicy.recheck(held, nearFix, now, false, m))
        }
    }

    @Test fun `walking near the held place alerts, far drops, a missing fix waits`() {
        val m = act(MotionState.WALKING)
        assertTrue(ActivityPolicy.needsPosition(held, now, m))
        assertEquals(PendingDecision.ALERT, ActivityPolicy.recheck(held, nearFix, now, false, m))
        assertEquals(PendingDecision.DROP, ActivityPolicy.recheck(held, Fix(Coords(37.52, 127.0), 1f), now, false, m))
        assertEquals(PendingDecision.RECHECK, ActivityPolicy.recheck(held, null, now, false, m))
        assertEquals(PendingDecision.RECHECK, ActivityPolicy.recheck(held, nearFix, now, true, m))
    }

    @Test fun `walking on a fast fix is not a vehicle`() =
        assertEquals(PendingDecision.ALERT, ActivityPolicy.recheck(held, Fix(place, fast), now, false, act(MotionState.WALKING)))

    @Test fun `without a fresh state the position decides, and a fast fix still waits`() {
        val m = MotionReading()
        assertEquals(PendingDecision.ALERT, ActivityPolicy.recheck(held, nearFix, now, false, m))
        assertEquals(PendingDecision.RECHECK, ActivityPolicy.recheck(held, Fix(place, fast), now, false, m))
    }

    @Test fun `a hold past its lifetime is dropped whatever the state says`() =
        assertEquals(PendingDecision.DROP,
            ActivityPolicy.recheck(held.copy(since = now - PENDING_MAX_MS - 1), nearFix, now, false, act(MotionState.WALKING)))

    // ---- steps: the method as first built ----

    @Test fun `steps policy - fast holds, slow with a counter checks steps, no counter alerts`() {
        assertEquals(EntryAction.HOLD, StepsPolicy.entry(fast, null, MotionReading(steps = 100)).action)
        assertEquals(EntryAction.HOLD_AND_CHECK_STEPS, StepsPolicy.entry(slow, null, MotionReading(steps = 100)).action)
        assertEquals(EntryAction.HOLD_AND_CHECK_STEPS, StepsPolicy.entry(null, null, MotionReading(steps = 100)).action)
        assertEquals(EntryAction.ALERT_NOW, StepsPolicy.entry(slow, null, MotionReading()).action)
        assertEquals("step_check", StepsPolicy.entry(slow, null, MotionReading(steps = 1)).reason)
        assertEquals("speed_above_threshold", StepsPolicy.entry(fast, null, MotionReading(steps = 1)).reason)
        assertTrue(STEP_CHECK_DELAY_MS > 0)
    }

    @Test fun `steps policy ignores the OS state`() =
        assertEquals(EntryAction.ALERT_NOW, StepsPolicy.entry(slow, null, act(MotionState.VEHICLE)).action)

    @Test fun `steps policy moves the window forward only with a reading`() {
        assertEquals(500L, StepsPolicy.afterRecheck(held, now, MotionReading(steps = 500)).stepBase)
        assertEquals(now, StepsPolicy.afterRecheck(held, now, MotionReading(steps = 500)).stepAt)
        assertEquals(held, StepsPolicy.afterRecheck(held, now, MotionReading()))
        assertEquals(held, ActivityPolicy.afterRecheck(held, now, act(MotionState.WALKING)))
    }

    // ---- hybrid ----

    @Test fun `hybrid uses the OS state when fresh and steps when not`() {
        // Fresh vehicle state: hold at once (steps would have waited a minute for a slow arrival).
        assertEquals(EntryAction.HOLD, HybridPolicy.entry(slow, null, act(MotionState.VEHICLE).copy(steps = 5)).action)
        // Stale state: the step method decides.
        assertEquals(EntryAction.HOLD_AND_CHECK_STEPS,
            HybridPolicy.entry(slow, null, act(MotionState.WALKING, ageS = 3600).copy(steps = 5)).action)
        // No OS state and no steps: speed alone.
        assertEquals(EntryAction.ALERT_NOW, HybridPolicy.entry(slow, null, MotionReading()).action)
    }

    @Test fun `hybrid keeps the step window moving even when the OS state decided`() {
        val m = act(MotionState.STILL).copy(steps = 900)
        assertEquals(900L, HybridPolicy.afterRecheck(held, now, m).stepBase)
    }

    // ---- the reading itself ----

    @Test fun `a reading describes itself with names and numbers only`() {
        assertEquals("none", MotionReading().describe())
        assertEquals("steps=48213", MotionReading(steps = 48213).describe())
        assertEquals("activity=walking;age=5s;prev=vehicle;since=120s",
            act(MotionState.WALKING, prev = MotionState.VEHICLE, sinceS = 120).describe())
    }

    @Test fun `only a known and recent state counts as fresh`() {
        assertNull(MotionReading().freshActivity())
        assertNull(act(MotionState.UNKNOWN).freshActivity())
        assertNull(act(MotionState.STILL, ageS = ACTIVITY_MAX_AGE_MS / 1000 + 1).freshActivity())
        assertEquals(MotionState.STILL, act(MotionState.STILL, ageS = ACTIVITY_MAX_AGE_MS / 1000).freshActivity())
    }
}

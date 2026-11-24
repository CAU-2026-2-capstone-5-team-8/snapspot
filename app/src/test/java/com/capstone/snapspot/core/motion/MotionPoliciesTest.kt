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

/**
 * The activity policy's rules, the step policy's unchanged ones, and the hybrid choice. The activity policy follows the
 * PDF table (page 3) in all but its runner row: whoever is fast in that moment is held, even when the OS says walking.
 * `speed` is that moment's speed alone (null when there is none) and `trailSpeed` the average since the previous event;
 * each policy says itself where the average may stand in for a missing speed.
 */
class MotionPoliciesTest {
    private val now = 10_000_000L
    private val place = Coords(37.5, 127.0)
    private val held = PendingAlert("p", "p", place.latitude, place.longitude, since = now - 60_000)
    private val nearFix = Fix(place, 1f)
    private val fast = 5f // 18 km/h
    private val slow = 1.2f

    private fun act(state: MotionState, ageS: Long = 5, prev: MotionState? = null, sinceS: Long = 600) =
        MotionReading(activity = state, activityAgeMs = ageS * 1000, previousActivity = prev, sinceChangeMs = sinceS * 1000)

    // ---- activity: entry (the PDF table, but for its runner row: fast in that moment is held) ----

    @Test fun `fast in that moment is held even when the OS says walking`() {
        val d = ActivityPolicy.entry(fast, null, act(MotionState.WALKING))
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("speed_above_threshold", d.reason)
    }

    @Test fun `fast and in a vehicle is held`() {
        val d = ActivityPolicy.entry(fast, null, act(MotionState.VEHICLE))
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("activity_vehicle", d.reason)
    }

    @Test fun `slow and on foot alerts at once, not after a minute`() =
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(slow, null, act(MotionState.WALKING)).action)

    @Test fun `walking without a speed alerts at once`() =
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(null, null, act(MotionState.WALKING)).action)

    @Test fun `walking with no speed but a fast trail speed is someone who just got off and alerts at once`() {
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(null, trailSpeed = fast, m = act(MotionState.WALKING)).action)
        val gotOff = act(MotionState.WALKING, prev = MotionState.VEHICLE, sinceS = 30)
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(null, trailSpeed = fast, m = gotOff).action)
    }

    @Test fun `walking slowly in that moment alerts at once however fast the trail speed was`() =
        assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(slow, trailSpeed = fast, m = act(MotionState.WALKING)).action)

    @Test fun `slow but the OS says vehicle is a jam and is held`() =
        assertEquals(EntryAction.HOLD, ActivityPolicy.entry(slow, null, act(MotionState.VEHICLE)).action)

    @Test fun `still right after a vehicle is a bus at a stop and is held`() {
        val d = ActivityPolicy.entry(slow, null, act(MotionState.STILL, prev = MotionState.VEHICLE, sinceS = 120))
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("activity_still_after_vehicle", d.reason)
    }

    @Test fun `still after a fast trail speed is held too`() =
        assertEquals(EntryAction.HOLD, ActivityPolicy.entry(slow, trailSpeed = fast, m = act(MotionState.STILL)).action)

    @Test fun `still at a fast speed in that moment is held, under the same reason`() {
        val d = ActivityPolicy.entry(fast, null, act(MotionState.STILL, prev = MotionState.WALKING))
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("activity_still_after_vehicle", d.reason)
    }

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

    @Test fun `no fresh state takes the trail speed only when that moment has no speed`() {
        val none = MotionReading()
        val stale = act(MotionState.WALKING, ageS = 20 * 60)
        val unknown = act(MotionState.UNKNOWN)
        for (m in listOf(none, stale, unknown)) {
            val d = ActivityPolicy.entry(null, trailSpeed = fast, m = m)
            assertEquals(EntryAction.HOLD, d.action)
            assertEquals("speed_above_threshold", d.reason)
            // A speed measured in that moment decides alone: the average is not looked at.
            assertEquals(EntryAction.ALERT_NOW, ActivityPolicy.entry(slow, trailSpeed = fast, m = m).action)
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

    @Test fun `walking on a fast fix keeps waiting`() =
        assertEquals(PendingDecision.RECHECK, ActivityPolicy.recheck(held, Fix(place, fast), now, false, act(MotionState.WALKING)))

    @Test fun `walking on a fix without a speed alerts near the held place`() =
        assertEquals(PendingDecision.ALERT, ActivityPolicy.recheck(held, Fix(place, null), now, false, act(MotionState.WALKING)))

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

    @Test fun `steps policy takes the trail speed only when that moment has no speed`() {
        val d = StepsPolicy.entry(null, trailSpeed = fast, m = MotionReading(steps = 100))
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("speed_above_threshold", d.reason)
        assertEquals(EntryAction.HOLD, StepsPolicy.entry(null, trailSpeed = fast, m = MotionReading()).action)
        assertEquals(EntryAction.HOLD_AND_CHECK_STEPS, StepsPolicy.entry(slow, trailSpeed = fast, m = MotionReading(steps = 100)).action)
        assertEquals(EntryAction.ALERT_NOW, StepsPolicy.entry(slow, trailSpeed = fast, m = MotionReading()).action)
    }

    @Test fun `steps policy ignores the OS state`() =
        assertEquals(EntryAction.ALERT_NOW, StepsPolicy.entry(slow, null, act(MotionState.VEHICLE)).action)

    @Test fun `steps policy moves the window forward only with a reading`() {
        assertEquals(500L, StepsPolicy.afterRecheck(held, now, MotionReading(steps = 500)).stepBase)
        assertEquals(now, StepsPolicy.afterRecheck(held, now, MotionReading(steps = 500)).stepAt)
        assertEquals(held, StepsPolicy.afterRecheck(held, now, MotionReading()))
        assertEquals(held, ActivityPolicy.afterRecheck(held, now, act(MotionState.WALKING)))
    }

    @Test fun `steps policy takes no steps for sitting only when the counter was kept on for a short window`() {
        val h = held.copy(stepBase = 1000, stepAt = now - 60_000)
        val sitting = MotionReading(steps = 1002, stepsSinceMs = now - 61_000) // 2 steps in a minute, counted all along
        assertFalse(StepsPolicy.needsPosition(h, now, sitting))
        assertEquals(PendingDecision.RECHECK, StepsPolicy.recheck(h, nearFix, now, false, sitting))
        // The same "no steps" from a counter nobody kept on says nothing: the position decides, as before steps existed.
        val notKept = MotionReading(steps = 1000, stepsSinceMs = now - 2_000)
        assertTrue(StepsPolicy.needsPosition(h, now, notKept))
        assertEquals(PendingDecision.ALERT, StepsPolicy.recheck(h, nearFix, now, false, notKept))
        assertEquals(PendingDecision.ALERT, StepsPolicy.recheck(h, nearFix, now, false, MotionReading(steps = 1000)))
        // A three-minute window is too long to take "no steps" for sitting in the background.
        val long = held.copy(stepBase = 1000, stepAt = now - 180_000)
        assertEquals(PendingDecision.ALERT,
            StepsPolicy.recheck(long, nearFix, now, false, MotionReading(steps = 1000, stepsSinceMs = now - 200_000)))
    }

    @Test fun `steps policy takes walking steps as real however they were counted`() {
        val h = held.copy(stepBase = 1000, stepAt = now - 60_000)
        val walking = MotionReading(steps = 1080) // nothing says the counter was kept on, yet it counted 80 steps
        assertTrue(StepsPolicy.needsPosition(h, now, walking))
        assertEquals(PendingDecision.ALERT, StepsPolicy.recheck(h, nearFix, now, false, walking))
        // Clearly stepping on a fast fix is a runner, also over a three-minute window.
        val long = held.copy(stepBase = 1000, stepAt = now - 180_000)
        assertEquals(PendingDecision.ALERT, StepsPolicy.recheck(long, Fix(place, fast), now, false, MotionReading(steps = 1450)))
        // Walking steps on a fast fix are still a shaking vehicle.
        assertEquals(PendingDecision.RECHECK, StepsPolicy.recheck(h, Fix(place, fast), now, false, walking))
    }

    // ---- hybrid ----

    @Test fun `hybrid falls back to the step rule with the same trust in the count`() {
        val h = held.copy(stepBase = 1000, stepAt = now - 60_000)
        assertEquals(PendingDecision.RECHECK,
            HybridPolicy.recheck(h, nearFix, now, false, MotionReading(steps = 1002, stepsSinceMs = now - 61_000)))
        assertEquals(PendingDecision.ALERT,
            HybridPolicy.recheck(h, nearFix, now, false, MotionReading(steps = 1002, stepsSinceMs = now - 2_000)))
    }

    @Test fun `hybrid uses the OS state when fresh and steps when not`() {
        // Fresh vehicle state: hold at once (steps would have waited a minute for a slow arrival).
        assertEquals(EntryAction.HOLD, HybridPolicy.entry(slow, null, act(MotionState.VEHICLE).copy(steps = 5)).action)
        // Stale state: the step method decides.
        assertEquals(EntryAction.HOLD_AND_CHECK_STEPS,
            HybridPolicy.entry(slow, null, act(MotionState.WALKING, ageS = 3600).copy(steps = 5)).action)
        // No OS state and no steps: speed alone.
        assertEquals(EntryAction.ALERT_NOW, HybridPolicy.entry(slow, null, MotionReading()).action)
    }

    @Test fun `hybrid holds a fresh walking state at a fast speed in that moment`() {
        val walking = act(MotionState.WALKING).copy(steps = 5)
        val d = HybridPolicy.entry(fast, null, walking)
        assertEquals(EntryAction.HOLD, d.action)
        assertEquals("speed_above_threshold", d.reason)
        // Slow in that moment, the OS state alerts at once: no step check, and the trail speed is not looked at.
        assertEquals(EntryAction.ALERT_NOW, HybridPolicy.entry(slow, trailSpeed = fast, m = walking).action)
    }

    @Test fun `hybrid keeps the step window moving even when the OS state decided`() {
        val m = act(MotionState.STILL).copy(steps = 900)
        assertEquals(900L, HybridPolicy.afterRecheck(held, now, m).stepBase)
    }

    // ---- entry: every cell of the table ----

    @Test fun `the whole entry table holds, and only walking at a fast speed in that moment differs from before`() {
        // What the table calls fast: 2.8 m/s (10 km/h) or more. Written out here, not taken from the code under test.
        fun quick(v: Float?) = v != null && v >= 2.8f

        // A state the table is walked with. `fresh`: what the OS says when that is fresh, null when there is none.
        // `afterVehicle`: the OS said vehicle two minutes before.
        class Os(val name: String, val fresh: MotionState?, val afterVehicle: Boolean, val m: MotionReading)

        // The rules, row by row. `o`: that moment's speed. `t`: the trail's average. `counter`: steps can be read.
        fun activityRule(os: Os, o: Float?, t: Float?) = when (os.fresh) {
            MotionState.VEHICLE -> EntryAction.HOLD
            MotionState.WALKING -> if (quick(o)) EntryAction.HOLD else EntryAction.ALERT_NOW // the average is not looked at
            MotionState.STILL -> if (os.afterVehicle || quick(t) || quick(o)) EntryAction.HOLD else EntryAction.ALERT_NOW
            else -> if (quick(o ?: t)) EntryAction.HOLD else EntryAction.ALERT_NOW
        }
        fun stepsRule(o: Float?, t: Float?, counter: Boolean) = when {
            quick(o ?: t) -> EntryAction.HOLD
            counter -> EntryAction.HOLD_AND_CHECK_STEPS
            else -> EntryAction.ALERT_NOW
        }
        fun hybridRule(os: Os, o: Float?, t: Float?, counter: Boolean) =
            if (os.fresh != null) activityRule(os, o, t) else stepsRule(o, t, counter)

        // The activity rule before: the caller put the average in for a missing speed, and walking always alerted at once.
        fun activityRuleBefore(os: Os, o: Float?, t: Float?): EntryAction {
            val speed = o ?: t
            return when (os.fresh) {
                MotionState.VEHICLE -> EntryAction.HOLD
                MotionState.WALKING -> EntryAction.ALERT_NOW
                MotionState.STILL -> if (os.afterVehicle || quick(t) || quick(speed)) EntryAction.HOLD else EntryAction.ALERT_NOW
                else -> if (quick(speed)) EntryAction.HOLD else EntryAction.ALERT_NOW
            }
        }
        // The step rule before: the same rule, on the speed the caller had filled in.
        fun stepsRuleBefore(o: Float?, t: Float?, counter: Boolean): EntryAction {
            val speed = o ?: t
            return when {
                quick(speed) -> EntryAction.HOLD
                counter -> EntryAction.HOLD_AND_CHECK_STEPS
                else -> EntryAction.ALERT_NOW
            }
        }
        fun hybridRuleBefore(os: Os, o: Float?, t: Float?, counter: Boolean) =
            if (os.fresh != null) activityRuleBefore(os, o, t) else stepsRuleBefore(o, t, counter)

        val states = listOf(
            Os("vehicle", MotionState.VEHICLE, false, act(MotionState.VEHICLE)),
            Os("walking", MotionState.WALKING, false, act(MotionState.WALKING)),
            Os("still after a vehicle", MotionState.STILL, true, act(MotionState.STILL, prev = MotionState.VEHICLE, sinceS = 120)),
            Os("still, no vehicle before", MotionState.STILL, false, act(MotionState.STILL, prev = MotionState.WALKING)),
            Os("no fresh state", null, false, MotionReading()),
        )
        val speeds = listOf("none" to null, "slow" to slow, "fast" to fast)
        val wrong = mutableListOf<String>()
        val changed = mutableListOf<String>()
        val stepsChanged = mutableListOf<String>()
        val hybridChanged = mutableListOf<String>()
        val walkingFast = mutableListOf<String>()
        var cells = 0
        for (os in states) for ((oName, o) in speeds) for ((tName, t) in speeds) for (counter in listOf(true, false)) {
            val cell = "${os.name}, speed $oName, trail speed $tName, ${if (counter) "a step counter" else "no step counter"}"
            val m = if (counter) os.m.copy(steps = 5) else os.m
            fun check(policy: String, want: EntryAction, got: EntryAction) {
                if (got != want) wrong += "$policy [$cell]: expected $want but was $got"
            }
            val activity = ActivityPolicy.entry(o, t, m).action
            val steps = StepsPolicy.entry(o, t, m).action
            val hybrid = HybridPolicy.entry(o, t, m).action
            check("activity", activityRule(os, o, t), activity)
            check("steps", stepsRule(o, t, counter), steps)
            check("hybrid", hybridRule(os, o, t, counter), hybrid)
            if (activity != activityRuleBefore(os, o, t)) changed += cell
            if (steps != stepsRuleBefore(o, t, counter)) stepsChanged += cell
            if (hybrid != hybridRuleBefore(os, o, t, counter)) hybridChanged += cell
            if (os.fresh == MotionState.WALKING && quick(o)) walkingFast += cell
            cells++
        }
        assertEquals(5 * 3 * 3 * 2, cells)
        assertTrue(wrong.isEmpty()) { "${wrong.size} decisions differ from the table:\n" + wrong.joinToString("\n") }
        // The one cell that changed is walking at a fast speed in that moment, whatever the trail speed and with a step
        // counter or without: 3 x 2 cases, and no other. The step method decides every cell as before, and the hybrid
        // changes where the activity rule does.
        assertEquals(walkingFast, changed, "cells the activity policy decides differently from before")
        assertEquals(6, changed.size)
        assertEquals(emptyList<String>(), stepsChanged, "cells the step policy decides differently from before")
        assertEquals(walkingFast, hybridChanged, "cells the hybrid policy decides differently from before")
    }

    // ---- the reading itself ----

    @Test fun `a reading describes itself with names and numbers only`() {
        assertEquals("none", MotionReading().describe())
        assertEquals("steps=48213", MotionReading(steps = 48213).describe())
        assertEquals("activity=walking;age=5s;prev=vehicle;since=120s",
            act(MotionState.WALKING, prev = MotionState.VEHICLE, sinceS = 120).describe())
    }

    @Test fun `a step count says for how long the counter had been kept on`() {
        val kept = MotionReading(steps = 48213, stepsSinceMs = now - 61_000)
        assertEquals("steps=48213;counting=61s", kept.describe(now))
        assertEquals("steps=48213", kept.describe()) // without a clock only the count
        assertEquals("steps=48213", MotionReading(steps = 48213).describe(now))
        assertEquals("none", MotionReading(stepsSinceMs = now).describe(now)) // no count, nothing to say
        assertEquals("steps=5;counting=3s;activity=still;age=5s;since=600s",
            act(MotionState.STILL).copy(steps = 5, stepsSinceMs = now - 3_000).describe(now))
    }

    @Test fun `only a known and recent state counts as fresh`() {
        assertNull(MotionReading().freshActivity())
        assertNull(act(MotionState.UNKNOWN).freshActivity())
        assertNull(act(MotionState.STILL, ageS = ACTIVITY_MAX_AGE_MS / 1000 + 1).freshActivity())
        assertEquals(MotionState.STILL, act(MotionState.STILL, ageS = ACTIVITY_MAX_AGE_MS / 1000).freshActivity())
    }
}

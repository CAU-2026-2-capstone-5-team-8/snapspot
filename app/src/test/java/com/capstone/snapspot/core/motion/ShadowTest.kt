package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.STEP_MAX_WINDOW_MS
import com.capstone.snapspot.core.STEP_MIN_WINDOW_MS
import com.capstone.snapspot.core.STEP_WALK_PER_MIN
import com.capstone.snapspot.core.VEHICLE_SPEED_MPS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.Locale

/**
 * What every variant would have decided at one entry, recorded side by side: what each variant is given out of the
 * one set of inputs, which rules decide for it, the lines that go into the record, and the line about the steps
 * counted in the minute after the entry.
 */
class ShadowTest {
    private val now = 10_000_000L
    private val fast = 6.0f // 21.6 km/h
    private val slow = 1.2f

    private fun act(state: MotionState, ageS: Long = 5, prev: MotionState? = null, sinceS: Long = 600) =
        MotionReading(activity = state, activityAgeMs = ageS * 1000, previousActivity = prev, sinceChangeMs = sinceS * 1000)

    /** The transition reports say vehicle and the one-minute reports say walking, both fresh; the counter was read. */
    private val transitions = act(MotionState.VEHICLE, ageS = 30, prev = MotionState.WALKING, sinceS = 90)
    private val poll = act(MotionState.WALKING, ageS = 12, prev = MotionState.STILL, sinceS = 200)
    private val inputs = MotionInputs(readAtMs = now, steps = 4321, stepsSinceMs = now - 61_000, transitions = transitions, poll = poll)

    /** The steps alone, as the step-counter method reads them. */
    private val stepsOnly = MotionReading(steps = 4321, stepsSinceMs = now - 61_000)

    private fun decided(speed: Float?, trailSpeed: Float?, i: MotionInputs) =
        shadowEntries(speed, trailSpeed, i).map { it.variant to it.outcome }

    // ---- what each variant is given ----

    @Test fun `the step-counter method is given the steps and no OS state`() {
        val r = inputs.readingFor("steps60")
        assertEquals(stepsOnly, r)
        assertNull(r.activity)
        assertNull(r.activityAgeMs)
        assertNull(r.previousActivity)
        assertNull(r.sinceChangeMs)
    }

    @Test fun `the transition method is given the transition state and no steps, though steps were read`() {
        val r = inputs.readingFor("activity")
        assertEquals(transitions, r)
        assertNull(r.steps)
        assertNull(r.stepsSinceMs)
    }

    @Test fun `the one-minute method is given the one-minute state and no steps`() {
        val r = inputs.readingFor("activity-poll")
        assertEquals(poll, r)
        assertNull(r.steps)
        assertNull(r.stepsSinceMs)
    }

    @Test fun `the hybrid method is given the transition state and the steps`() {
        val r = inputs.readingFor("hybrid")
        assertEquals(transitions.copy(steps = 4321, stepsSinceMs = now - 61_000), r)
        assertEquals(MotionState.VEHICLE, r.activity) // the transition state, not the one-minute one
    }

    @Test fun `an id that is not on the list is given what the default is given`() {
        assertEquals(stepsOnly, inputs.readingFor("removed-variant"))
        assertEquals(inputs.readingFor(MOTION_VARIANT_DEFAULT), inputs.readingFor("removed-variant"))
        assertEquals(stepsOnly, inputs.readingFor(""))
    }

    @Test fun `the two OS states are never mixed`() {
        val swapped = inputs.copy(transitions = poll, poll = transitions)
        assertEquals(poll, swapped.readingFor("activity"))
        assertEquals(transitions, swapped.readingFor("activity-poll"))
        assertEquals(poll.copy(steps = 4321, stepsSinceMs = now - 61_000), swapped.readingFor("hybrid"))
        assertEquals(stepsOnly, swapped.readingFor("steps60"))
        // One kind reported and the other not: the method of the other kind is given nothing.
        assertEquals(MotionReading(), inputs.copy(poll = MotionReading()).readingFor("activity-poll"))
        assertEquals(MotionReading(), inputs.copy(transitions = MotionReading()).readingFor("activity"))
        assertEquals(stepsOnly, inputs.copy(transitions = MotionReading()).readingFor("hybrid"))
    }

    @Test fun `steps that came inside an OS state are taken off the activity methods as well`() {
        val i = inputs.copy(transitions = transitions.copy(steps = 9, stepsSinceMs = 1), poll = poll.copy(steps = 9, stepsSinceMs = 1))
        assertEquals(transitions, i.readingFor("activity"))
        assertEquals(poll, i.readingFor("activity-poll"))
        assertEquals(transitions.copy(steps = 4321, stepsSinceMs = now - 61_000), i.readingFor("hybrid"))
    }

    @Test fun `a counter that could not be read leaves the step methods without steps`() {
        val i = inputs.copy(steps = null, stepsSinceMs = null)
        assertEquals(MotionReading(), i.readingFor("steps60"))
        assertEquals(transitions, i.readingFor("hybrid"))
        assertEquals(transitions, i.readingFor("activity"))
        assertEquals(poll, i.readingFor("activity-poll"))
    }

    // ---- which rules decide for a variant ----

    @Test fun `each variant decides by its own rules, and an id that is not on the list by the step rules`() {
        assertSame(StepsPolicy, motionPolicyOf("steps60"))
        assertSame(ActivityPolicy, motionPolicyOf("activity"))
        assertSame(ActivityPolicy, motionPolicyOf("activity-poll"))
        assertSame(HybridPolicy, motionPolicyOf("hybrid"))
        assertSame(StepsPolicy, motionPolicyOf("removed-variant"))
        assertSame(StepsPolicy, motionPolicyOf(""))
        assertSame(StepsPolicy, motionPolicyOf(MOTION_VARIANT_DEFAULT))
    }

    // ---- the outcome as it is written ----

    @Test fun `a decision is written as alert_now, check_steps or hold with its reason`() {
        assertEquals("alert_now", EntryDecision(EntryAction.ALERT_NOW).shadowOutcome())
        assertEquals("check_steps", EntryDecision(EntryAction.HOLD_AND_CHECK_STEPS, "step_check").shadowOutcome())
        assertEquals("check_steps", EntryDecision(EntryAction.HOLD_AND_CHECK_STEPS).shadowOutcome())
        assertEquals("hold:activity_vehicle", EntryDecision(EntryAction.HOLD, "activity_vehicle").shadowOutcome())
        assertEquals("hold:speed_above_threshold", EntryDecision(EntryAction.HOLD, "speed_above_threshold").shadowOutcome())
    }

    @Test fun `a hold without a reason is written as hold hold`() =
        assertEquals("hold:hold", EntryDecision(EntryAction.HOLD).shadowOutcome())

    // ---- one line per variant ----

    @Test fun `an entry gives one line per variant, in the order of the list`() {
        val lines = shadowEntries(null, null, inputs)
        assertEquals(MOTION_VARIANTS.size, lines.size)
        assertEquals(MOTION_VARIANTS.map { it.id }, lines.map { it.variant })
        assertEquals(listOf("steps60", "activity", "activity-poll", "hybrid"), lines.map { it.variant })
        // With nothing read at all there are as many lines.
        assertEquals(MOTION_VARIANTS.map { it.id }, shadowEntries(null, null, MotionInputs(now)).map { it.variant })
    }

    @Test fun `a ride only the transition reports know of is decided four ways`() {
        assertEquals(
            listOf(
                "steps60" to "check_steps",
                "activity" to "hold:activity_vehicle",
                "activity-poll" to "alert_now",
                "hybrid" to "hold:activity_vehicle",
            ),
            decided(null, null, inputs),
        )
    }

    @Test fun `a fast speed in that moment holds under every variant, each with its own reason`() {
        assertEquals(
            listOf(
                "steps60" to "hold:speed_above_threshold",
                "activity" to "hold:activity_vehicle",
                "activity-poll" to "hold:speed_above_threshold", // the OS still says walking
                "hybrid" to "hold:activity_vehicle",
            ),
            decided(fast, null, inputs),
        )
        // With nothing from the OS the speed is the only reason there is.
        val noState = MotionInputs(now, steps = 4321, stepsSinceMs = now - 61_000)
        assertEquals(MOTION_VARIANTS.map { it.id to "hold:speed_above_threshold" }, decided(fast, null, noState))
    }

    @Test fun `a slow arrival the OS said nothing about waits for steps only where steps are read`() {
        val noState = MotionInputs(now, steps = 4321, stepsSinceMs = now - 61_000)
        val expected = listOf("steps60" to "check_steps", "activity" to "alert_now", "activity-poll" to "alert_now", "hybrid" to "check_steps")
        assertEquals(expected, decided(slow, null, noState))
        assertEquals(expected, decided(null, null, noState))
    }

    @Test fun `someone who just got off, with only a fast trail speed, is held where the average counts`() {
        val gotOff = inputs.copy(transitions = act(MotionState.WALKING, ageS = 20, prev = MotionState.VEHICLE, sinceS = 20), poll = MotionReading())
        assertEquals(
            listOf(
                "steps60" to "hold:speed_above_threshold",       // the average stands in for the missing speed
                "activity" to "alert_now",                       // walking: the average does not count
                "activity-poll" to "hold:speed_above_threshold", // no OS state: speed alone, the average included
                "hybrid" to "alert_now",
            ),
            decided(null, fast, gotOff),
        )
    }

    @Test fun `a transition state gone stale is passed over while a one-minute state stays fresh`() {
        val limitS = ACTIVITY_MAX_AGE_MS / 1000
        val stale = inputs.copy(transitions = act(MotionState.VEHICLE, ageS = limitS + 1), poll = act(MotionState.VEHICLE, ageS = 40))
        assertEquals(
            listOf("steps60" to "check_steps", "activity" to "alert_now", "activity-poll" to "hold:activity_vehicle", "hybrid" to "check_steps"),
            decided(null, null, stale),
        )
        // Exactly at the limit it still counts.
        val atLimit = stale.copy(transitions = act(MotionState.VEHICLE, ageS = limitS))
        assertEquals(
            listOf(
                "steps60" to "check_steps",
                "activity" to "hold:activity_vehicle",
                "activity-poll" to "hold:activity_vehicle",
                "hybrid" to "hold:activity_vehicle",
            ),
            decided(null, null, atLimit),
        )
    }

    @Test fun `a bus at a stop that only the one-minute reports saw, on a phone without a step counter`() {
        val atStop = MotionInputs(now, poll = act(MotionState.STILL, ageS = 10, prev = MotionState.VEHICLE, sinceS = 60))
        assertEquals(
            listOf(
                "steps60" to "alert_now",
                "activity" to "alert_now",
                "activity-poll" to "hold:activity_still_after_vehicle",
                "hybrid" to "alert_now",
            ),
            decided(slow, null, atStop),
        )
    }

    @Test fun `the vehicle line itself holds and a speed just under it does not`() {
        val nothing = MotionInputs(now)
        assertEquals(MOTION_VARIANTS.map { it.id to "hold:speed_above_threshold" }, decided(VEHICLE_SPEED_MPS, null, nothing))
        assertEquals(MOTION_VARIANTS.map { it.id to "alert_now" }, decided(VEHICLE_SPEED_MPS - 0.1f, null, nothing))
        assertEquals(MOTION_VARIANTS.map { it.id to "alert_now" }, decided(null, null, nothing))
    }

    @Test fun `every line is what the rules of its variant decide on what that variant is given`() {
        val speeds = listOf(null, 0f, slow, VEHICLE_SPEED_MPS, fast)
        val cases = listOf(
            inputs,
            inputs.copy(steps = null, stepsSinceMs = null),
            inputs.copy(transitions = poll, poll = transitions),
            inputs.copy(transitions = act(MotionState.VEHICLE, ageS = ACTIVITY_MAX_AGE_MS / 1000 + 1)),
            inputs.copy(transitions = act(MotionState.STILL, prev = MotionState.VEHICLE, sinceS = 60), poll = act(MotionState.STILL)),
            inputs.copy(transitions = act(MotionState.UNKNOWN), poll = MotionReading()),
            MotionInputs(now, steps = 4321, stepsSinceMs = now - 61_000),
            MotionInputs(now),
        )
        for (i in cases) for (speed in speeds) for (trail in speeds) {
            val lines = shadowEntries(speed, trail, i)
            assertEquals(MOTION_VARIANTS.map { it.id }, lines.map { it.variant })
            for (line in lines) {
                val reading = i.readingFor(line.variant)
                val what = "${line.variant} speed=$speed trail=$trail $i"
                assertEquals(motionPolicyOf(line.variant).entry(speed, trail, reading).shadowOutcome(), line.outcome, what)
                assertEquals(shadowInputLine(reading, i.readAtMs, speed, trail), line.motion, what)
            }
        }
    }

    @Test fun `each line says what its variant was given and the speeds it was decided on`() {
        val read = listOf(
            "steps=4321;counting=61s",
            "activity=vehicle;age=30s;prev=walking;since=90s",
            "activity=walking;age=12s;prev=still;since=200s",
            "steps=4321;counting=61s;activity=vehicle;age=30s;prev=walking;since=90s",
        )
        assertEquals(read, shadowEntries(null, null, inputs).map { it.motion })
        assertEquals(read.map { "$it;speed=6.00;trail=1.20" }, shadowEntries(fast, slow, inputs).map { it.motion })
        assertEquals(read.map { "$it;trail=6.00" }, shadowEntries(null, fast, inputs).map { it.motion })
        // Nothing read: the speeds alone, and none when there are no speeds either.
        assertEquals(MOTION_VARIANTS.map { "speed=1.20" }, shadowEntries(slow, null, MotionInputs(now)).map { it.motion })
        assertEquals(MOTION_VARIANTS.map { "none" }, shadowEntries(null, null, MotionInputs(now)).map { it.motion })
    }

    // ---- the line of what a variant was given ----

    @Test fun `the input line is the reading as it is always written, then the speed, then the trail speed`() {
        val reading = transitions.copy(steps = 4321, stepsSinceMs = now - 61_000)
        assertEquals(
            "steps=4321;counting=61s;activity=vehicle;age=30s;prev=walking;since=90s;speed=6.14;trail=2.03",
            shadowInputLine(reading, now, 6.14f, 2.03f),
        )
        assertEquals(reading.describe(now) + ";speed=6.14;trail=2.03", shadowInputLine(reading, now, 6.14f, 2.03f))
        assertEquals(reading.describe(now), shadowInputLine(reading, now, null, null))
        assertEquals("steps=4321;counting=61s;speed=6.14", shadowInputLine(stepsOnly, now, 6.14f, null))
        assertEquals("steps=4321;counting=61s;trail=2.03", shadowInputLine(stepsOnly, now, null, 2.03f))
    }

    @Test fun `with nothing read the input line is the speeds alone, with no none in front`() {
        assertEquals("speed=6.14;trail=2.03", shadowInputLine(MotionReading(), now, 6.14f, 2.03f))
        assertEquals("speed=6.14", shadowInputLine(MotionReading(), now, 6.14f, null))
        assertEquals("trail=2.03", shadowInputLine(MotionReading(), now, null, 2.03f))
    }

    @Test fun `with nothing read and no speed the input line is none`() =
        assertEquals("none", shadowInputLine(MotionReading(), now, null, null))

    @Test fun `speeds are written with two decimals`() {
        assertEquals("speed=6.00;trail=0.00", shadowInputLine(MotionReading(), now, 6f, 0f))
        assertEquals("speed=2.80;trail=12.35", shadowInputLine(MotionReading(), now, 2.8f, 12.3456f))
        assertEquals("speed=0.13", shadowInputLine(MotionReading(), now, 0.126f, null))
    }

    @Test fun `decimals keep their point on a phone whose language writes a comma`() {
        val savedDefault = Locale.getDefault()
        val savedDisplay = Locale.getDefault(Locale.Category.DISPLAY)
        val savedFormat = Locale.getDefault(Locale.Category.FORMAT)
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("6,14", String.format("%.2f", 6.14f)) // German does write a comma, so the lines below prove something
            assertEquals("speed=6.14;trail=2.03", shadowInputLine(MotionReading(), now, 6.14f, 2.03f))
            assertEquals("steps=4321;counting=61s;speed=6.14;trail=2.03", shadowEntries(6.14f, 2.03f, inputs).first().motion)
            assertEquals("counted=7;window=45s;counting=46s;rate=9.3", shadowStepCheck(100, t0, 107, t0 - 1_000, t0 + 45_000).motion)
        } finally {
            Locale.setDefault(savedDefault)
            Locale.setDefault(Locale.Category.DISPLAY, savedDisplay)
            Locale.setDefault(Locale.Category.FORMAT, savedFormat)
        }
    }

    @Test fun `a speed that is not a number or is without end is left out`() {
        assertEquals("none", shadowInputLine(MotionReading(), now, Float.NaN, Float.POSITIVE_INFINITY))
        assertEquals("none", shadowInputLine(MotionReading(), now, Float.NEGATIVE_INFINITY, Float.NaN))
        assertEquals("trail=2.03", shadowInputLine(MotionReading(), now, Float.NaN, 2.03f))
        assertEquals("speed=6.14", shadowInputLine(MotionReading(), now, 6.14f, Float.POSITIVE_INFINITY))
        assertEquals("steps=4321;counting=61s", shadowInputLine(stepsOnly, now, Float.NaN, Float.NaN))
    }

    // ---- the steps counted in the minute after an entry ----

    /** When the first reading was taken. */
    private val t0 = 5_000_000L
    private val minute = 60_000L

    /** The fewest steps in one minute that count as walking. */
    private val walkSteps = STEP_WALK_PER_MIN.toLong()

    /** Two readings `windowMs` apart; by default 12 steps in a minute from a counter that was on a second before the first. */
    private fun stepCheck(first: Long? = 100, second: Long? = 112, countingSince: Long? = t0 - 1_000, windowMs: Long = minute) =
        shadowStepCheck(first, t0, second, countingSince, t0 + windowMs)

    @Test fun `ten steps a minute or more is walking, the line itself included`() {
        assertEquals(ShadowStepCheck("walking", "counted=12;window=60s;counting=61s;rate=12.0"), stepCheck())
        assertEquals(
            ShadowStepCheck("walking", "counted=$walkSteps;window=60s;counting=61s;rate=${walkSteps}.0"),
            stepCheck(second = 100 + walkSteps),
        )
        assertEquals(
            ShadowStepCheck("few", "counted=${walkSteps - 1};window=60s;counting=61s;rate=${walkSteps - 1}.0"),
            stepCheck(second = 100 + walkSteps - 1),
        )
    }

    @Test fun `walking is told whatever the counter was doing, for it never invents steps`() {
        assertEquals(ShadowStepCheck("walking", "counted=12;window=60s;rate=12.0"), stepCheck(countingSince = null))
        // Switched on forty seconds after the first reading.
        assertEquals(ShadowStepCheck("walking", "counted=12;window=60s;counting=20s;rate=12.0"), stepCheck(countingSince = t0 + 40_000))
        // Over a window longer than the longest one that "few" is trusted over.
        val longer = STEP_MAX_WINDOW_MS + minute
        assertEquals("walking", stepCheck(second = 100 + walkSteps * longer / minute, windowMs = longer).outcome)
        assertEquals(ShadowStepCheck("walking", "counted=40;window=180s;counting=181s;rate=13.3"), stepCheck(second = 140, windowMs = 180_000))
    }

    @Test fun `fewer steps is few when the counter was on from before the first reading`() {
        assertEquals(ShadowStepCheck("few", "counted=3;window=60s;counting=61s;rate=3.0"), stepCheck(second = 103))
        assertEquals(ShadowStepCheck("few", "counted=0;window=60s;counting=61s;rate=0.0"), stepCheck(second = 100))
        // On from the very moment of the first reading is still the whole window.
        assertEquals(ShadowStepCheck("few", "counted=3;window=60s;counting=60s;rate=3.0"), stepCheck(second = 103, countingSince = t0))
    }

    @Test fun `few is told from the shortest window that says anything up to the longest that is trusted`() {
        assertEquals("few", stepCheck(second = 101, windowMs = STEP_MIN_WINDOW_MS).outcome)
        assertEquals("unknown", stepCheck(second = 101, windowMs = STEP_MIN_WINDOW_MS - 1).outcome)
        assertEquals("few", stepCheck(second = 101, windowMs = STEP_MAX_WINDOW_MS).outcome)
        assertEquals("unknown", stepCheck(second = 101, windowMs = STEP_MAX_WINDOW_MS + 1).outcome)
    }

    @Test fun `a missing first reading is unknown`() {
        assertEquals(ShadowStepCheck("unknown", "window=60s;counting=61s"), stepCheck(first = null))
        assertEquals(ShadowStepCheck("unknown", "window=60s"), stepCheck(first = null, countingSince = null))
    }

    @Test fun `a missing second reading is unknown`() {
        assertEquals(ShadowStepCheck("unknown", "window=60s"), stepCheck(second = null, countingSince = null))
        assertEquals(ShadowStepCheck("unknown", "window=60s"), stepCheck(first = null, second = null, countingSince = null))
    }

    @Test fun `a window under thirty seconds is unknown however many steps it holds`() {
        val tooShort = STEP_MIN_WINDOW_MS - 1
        assertEquals(
            ShadowStepCheck("unknown", "counted=50;window=${tooShort / 1000}s;counting=${(tooShort + 1_000) / 1000}s"),
            stepCheck(second = 150, windowMs = tooShort),
        )
        assertEquals("walking", stepCheck(second = 150, windowMs = STEP_MIN_WINDOW_MS).outcome)
    }

    @Test fun `a counter that went down is unknown, and no count is written`() {
        assertEquals(ShadowStepCheck("unknown", "window=60s;counting=61s"), stepCheck(first = 500, second = 20))
        assertEquals(ShadowStepCheck("unknown", "window=60s;counting=61s"), stepCheck(first = 100, second = 99))
    }

    @Test fun `few steps from a counter that came on after the first reading is unknown`() {
        assertEquals(ShadowStepCheck("unknown", "counted=3;window=60s;counting=59s"), stepCheck(second = 103, countingSince = t0 + 1))
        assertEquals(ShadowStepCheck("unknown", "counted=3;window=60s;counting=30s"), stepCheck(second = 103, countingSince = t0 + 30_000))
        // Since when it has been on is not known at all.
        assertEquals(ShadowStepCheck("unknown", "counted=3;window=60s"), stepCheck(second = 103, countingSince = null))
    }

    @Test fun `few steps over more than two minutes is unknown`() {
        val tooLong = STEP_MAX_WINDOW_MS + 1
        assertEquals(
            ShadowStepCheck("unknown", "counted=3;window=${tooLong / 1000}s;counting=${(tooLong + 1_000) / 1000}s"),
            stepCheck(second = 103, windowMs = tooLong),
        )
        assertEquals(ShadowStepCheck("unknown", "counted=3;window=180s;counting=181s"), stepCheck(second = 103, windowMs = 180_000))
    }

    @Test fun `the step line always has the window, and the rate with one decimal when there is one`() {
        assertEquals("counted=7;window=45s;counting=46s;rate=9.3", stepCheck(second = 107, windowMs = 45_000).motion)
        assertEquals("counted=11;window=45s;counting=46s;rate=14.7", stepCheck(second = 111, windowMs = 45_000).motion)
        assertEquals("counted=19;window=120s;counting=121s;rate=9.5", stepCheck(second = 119, windowMs = 120_000).motion)
        assertEquals("window=60s", stepCheck(first = null, second = null, countingSince = null).motion)
        assertEquals("window=0s", shadowStepCheck(null, t0, null, null, t0).motion)
    }

    @Test fun `a clock that went back writes zero seconds, never a time below zero`() =
        assertEquals(ShadowStepCheck("unknown", "counted=12;window=0s;counting=0s"), shadowStepCheck(100, t0, 112, t0 + 5_000, t0 - 3_000))

    // ---- the names the analysis tool reads ----

    @Test fun `the event names and the interrupted outcome are the ones the analysis tool reads`() {
        assertEquals("shadow_entry", SHADOW_ENTRY_EVENT)
        assertEquals("shadow_step_check", SHADOW_STEP_CHECK_EVENT)
        assertEquals("interrupted", SHADOW_STEP_INTERRUPTED)
    }
}

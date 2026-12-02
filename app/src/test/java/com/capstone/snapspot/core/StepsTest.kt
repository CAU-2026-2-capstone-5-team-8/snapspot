package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StepsTest {
    private val target = Coords(37.5446, 127.0565)
    private fun north(meters: Double) = Coords(target.latitude + meters / 111_320.0, target.longitude)
    private val min = 60_000L

    /** Held at NOW with 1000 steps on the counter. */
    private val held = PendingAlert("p1", "p1", target.latitude, target.longitude, since = NOW, stepBase = 1000, stepAt = NOW)

    @Test
    fun `step rate is steps per minute over the window`() {
        assertEquals(30f, stepRate(1000, NOW, 1060, NOW + 2 * min, NOW)!!, 0.01f)
        assertEquals(0f, stepRate(1000, NOW, 1000, NOW + min, NOW)!!, 0.01f)
    }

    @Test
    fun `step rate is unknown without a reading, in a too short window or after a restart`() {
        assertNull(stepRate(null, null, 1100, NOW + min, NOW))
        assertNull(stepRate(1000, NOW, null, NOW + min, NOW))
        assertNull(stepRate(1000, NOW, 1100, NOW + STEP_MIN_WINDOW_MS - 1, NOW))
        assertNull(stepRate(1000, NOW, 12, NOW + min, NOW)) // counter went down: the phone restarted
    }

    @Test
    fun `few steps are unknown when the counter was not kept on for the whole window`() {
        assertNull(stepRate(1000, NOW, 1000, NOW + min, null))    // nobody kept it on: "no steps" says nothing
        assertNull(stepRate(1000, NOW, 1000, NOW + min, NOW + 1)) // switched on only after the window began
        assertNull(stepRate(1000, NOW, 1009, NOW + min, null))    // 9 a minute: still under the walking line
        assertEquals(0f, stepRate(1000, NOW, 1000, NOW + min, NOW - 5_000)!!, 0.01f) // on since before: really no steps
    }

    @Test
    fun `few steps are unknown over a window longer than two minutes`() {
        assertNull(stepRate(1000, NOW, 1005, NOW + 3 * min, NOW)) // the three-minute recheck
        assertNull(stepRate(1000, NOW, 1005, NOW + STEP_MAX_WINDOW_MS + 1, NOW))
        assertEquals(2.5f, stepRate(1000, NOW, 1005, NOW + STEP_MAX_WINDOW_MS, NOW)!!, 0.01f)
    }

    @Test
    fun `walking steps are real however they were counted, since the counter never invents steps`() {
        assertEquals(60f, stepRate(1000, NOW, 1060, NOW + min, null)!!, 0.01f)        // nobody kept it on, yet it counted
        assertEquals(60f, stepRate(1000, NOW, 1060, NOW + min, NOW + 1)!!, 0.01f)
        assertEquals(30f, stepRate(1000, NOW, 1090, NOW + 3 * min, NOW)!!, 0.01f)     // a long window
        assertEquals(STEP_WALK_PER_MIN, stepRate(1000, NOW, 1010, NOW + min, null)!!, 0.01f) // exactly the walking line
    }

    @Test
    fun `the step sensor test tells counted steps from an unreadable or interrupted counter`() {
        assertEquals(StepProbe("counted", 42, 30_000, 31_000), stepProbe(100, NOW, 142, NOW - 1_000, NOW + 30_000))
        assertEquals(StepProbe("counted", 0, 30_000, 30_000), stepProbe(0, NOW, 0, NOW, NOW + 30_000))
        assertEquals("unreadable", stepProbe(null, NOW, null, null, NOW).outcome)
        assertEquals("unreadable", stepProbe(100, NOW, null, null, NOW + 30_000).outcome)
        assertEquals("interrupted", stepProbe(100, NOW, 100, NOW + 5_000, NOW + 30_000).outcome)
        assertEquals("interrupted", stepProbe(100, NOW, 3, NOW, NOW + 30_000).outcome)
    }

    @Test
    fun `fast is held, slow waits for a step check, and without steps speed alone decides`() {
        assertEquals(EntryAction.HOLD, entryAction(8f, stepsReadable = true))
        assertEquals(EntryAction.HOLD, entryAction(8f, stepsReadable = false))
        assertEquals(EntryAction.HOLD_AND_CHECK_STEPS, entryAction(1.2f, stepsReadable = true))
        assertEquals(EntryAction.HOLD_AND_CHECK_STEPS, entryAction(null, stepsReadable = true))
        assertEquals(EntryAction.ALERT_NOW, entryAction(1.2f, stepsReadable = false))
        assertEquals(EntryAction.ALERT_NOW, entryAction(null, stepsReadable = false))
    }

    @Test
    fun `while walk tracking runs an arrival is only kept for it, whatever the speed and steps say`() {
        for (speed in listOf(8f, 1.2f, 0f, null)) for (steps in listOf(true, false)) {
            assertEquals(EntryAction.HOLD_FOR_TRACKER, entryAction(speed, stepsReadable = steps, tracking = true))
        }
    }

    @Test
    fun `no steps means still sitting, so it waits without needing a position`() {
        assertEquals(PendingDecision.RECHECK, decidePending(held, null, NOW + min, stepsPerMin = 3f))
        // even a slow fix next to the place does not alert while the steps say sitting
        assertEquals(PendingDecision.RECHECK, decidePending(held, Fix(north(50.0), 0.5f), NOW + min, stepsPerMin = 3f))
    }

    @Test
    fun `walking steps then a slow fix near the place alert`() {
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(300.0), 1.2f), NOW + min, stepsPerMin = 60f))
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(300.0), null), NOW + min, stepsPerMin = 60f))
        assertEquals(PendingDecision.DROP, decidePending(held, Fix(north(1500.0), 1.2f), NOW + min, stepsPerMin = 60f))
    }

    @Test
    fun `walking steps on a fast fix are a shaking vehicle, but running steps are a runner`() {
        assertEquals(PendingDecision.RECHECK, decidePending(held, Fix(north(300.0), 8f), NOW + min, stepsPerMin = 40f))
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(300.0), 3f), NOW + min, stepsPerMin = 140f))
    }

    @Test
    fun `without a step reading the position decides alone, as before`() {
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(300.0), 1.2f), NOW + min, stepsPerMin = null))
        assertEquals(PendingDecision.RECHECK, decidePending(held, Fix(north(300.0), 8f), NOW + min, stepsPerMin = null))
        assertEquals(PendingDecision.RECHECK, decidePending(held, null, NOW + min, stepsPerMin = null))
    }

    @Test
    fun `thirty minutes still ends a hold whatever the steps say`() {
        assertEquals(PendingDecision.DROP, decidePending(held, null, NOW + PENDING_MAX_MS + 1, stepsPerMin = 3f))
    }

    @Test
    fun `a second hold of the same group keeps the step window already running`() {
        val again = PendingAlert("p1", "p1", target.latitude, target.longitude, since = NOW + 2 * min, stepBase = 1400, stepAt = NOW + 2 * min)
        val merged = mergePending(listOf(held), again).single()
        assertEquals(NOW, merged.since)
        assertEquals(1000L, merged.stepBase)
        assertEquals(NOW, merged.stepAt)
    }

    /** A slow arrival at `at`: its step window starts there and its first check is due a minute later. */
    private fun slowArrival(at: Long, steps: Long) = PendingAlert("p1", "p1", target.latitude, target.longitude,
        since = at, stepBase = steps, stepAt = at, stepCheckAt = at + STEP_CHECK_DELAY_MS)

    @Test
    fun `a second slow arrival while the first check is still waiting keeps that check`() {
        val merged = mergePending(listOf(slowArrival(NOW, 1000)), slowArrival(NOW + 40_000, 1040)).single()
        assertEquals(NOW, merged.since)
        assertEquals(1000L, merged.stepBase)
        assertEquals(NOW, merged.stepAt)
        assertEquals(NOW + STEP_CHECK_DELAY_MS, merged.stepCheckAt)
    }

    @Test
    fun `a slow arrival into a hold whose first check is over starts its own minute`() {
        // Checked a minute in ("sitting"), so the window moved forward and nothing is waiting any more.
        val checked = slowArrival(NOW, 1000).copy(stepBase = 1002, stepAt = NOW + min, stepCheckAt = null)
        val merged = mergePending(listOf(checked), slowArrival(NOW + 5 * min, 1400)).single()
        assertEquals(NOW, merged.since) // still the same hold: its 30 minutes run from the first arrival
        assertEquals(1400L, merged.stepBase)
        assertEquals(NOW + 5 * min, merged.stepAt)
        assertEquals(NOW + 6 * min, merged.stepCheckAt)
    }

    @Test
    fun `a fast arrival into a hold waiting for its first check leaves that check waiting`() {
        val fast = PendingAlert("p1", "p1", target.latitude, target.longitude, since = NOW + 20_000, stepBase = 1001, stepAt = NOW + 20_000)
        val merged = mergePending(listOf(slowArrival(NOW, 1000)), fast).single()
        assertEquals(1000L, merged.stepBase)
        assertEquals(NOW + STEP_CHECK_DELAY_MS, merged.stepCheckAt)
    }

    @Test
    fun `a first step check waits for its own minute`() {
        val p = slowArrival(NOW, 1000)
        assertFalse(readyForRecheck(p, NOW + 20_000))
        assertFalse(readyForRecheck(p, NOW + STEP_CHECK_DELAY_MS - 1))
        assertTrue(readyForRecheck(p, NOW + STEP_CHECK_DELAY_MS))
    }

    @Test
    fun `after its first check a hold is not looked at again before its step window says something`() {
        val checked = slowArrival(NOW, 1000).copy(stepBase = 1002, stepAt = NOW + min, stepCheckAt = null)
        assertFalse(readyForRecheck(checked, NOW + min + 1_000))
        assertTrue(readyForRecheck(checked, NOW + min + STEP_MIN_WINDOW_MS))
    }

    @Test
    fun `a hold without a step window, or past its 30 minutes, is always looked at`() {
        assertTrue(readyForRecheck(PendingAlert("p1", "p1", target.latitude, target.longitude, since = NOW), NOW + 1))
        // Its minute is not over, but its 30 minutes are (left behind while the phone was off): it must be dropped.
        val stale = slowArrival(NOW, 1000).copy(stepCheckAt = NOW + PENDING_MAX_MS + 2 * min)
        assertTrue(readyForRecheck(stale, NOW + PENDING_MAX_MS + 1))
    }

    @Test
    fun `the next look is at the earliest waiting first check, else in three minutes`() {
        assertNull(nextRecheckDelayMs(emptyList(), NOW))
        val cycle = PendingAlert("p2", "p2", target.latitude, target.longitude, since = NOW)
        assertEquals(RECHECK_DELAY_MS, nextRecheckDelayMs(listOf(cycle), NOW + 10_000))
        assertEquals(50_000L, nextRecheckDelayMs(listOf(cycle, slowArrival(NOW, 1000)), NOW + 10_000))
        assertEquals(0L, nextRecheckDelayMs(listOf(slowArrival(NOW, 1000)), NOW + 5 * min)) // overdue: at once
        assertEquals(RECHECK_DELAY_MS, nextRecheckDelayMs(listOf(slowArrival(NOW + 10 * min, 1000)), NOW)) // never longer
    }

    @Test
    fun `a step check that cannot end in an alert is skipped, unless every arrival is measured`() {
        assertEquals(StepCheckPlan.HOLD_AWAKE, stepCheckPlan(null, evenIfBlocked = false))
        assertEquals(StepCheckPlan.SKIP, stepCheckPlan("brand_cooldown", evenIfBlocked = false))
        assertEquals(StepCheckPlan.SKIP, stepCheckPlan("daily_cap", evenIfBlocked = false))
        assertEquals(StepCheckPlan.HOLD_AWAKE, stepCheckPlan("daily_cap", evenIfBlocked = true))
    }

    @Test
    fun `while the app is open the alert is held for after it closes, and nothing has to keep the app awake`() {
        assertEquals(StepCheckPlan.HOLD, stepCheckPlan(BLOCKED_ON_SCREEN, evenIfBlocked = false))
        assertEquals(StepCheckPlan.HOLD, stepCheckPlan(BLOCKED_ON_SCREEN, evenIfBlocked = true))
    }

    @Test
    fun `a stale hold is replaced with its new step window`() {
        val fresh = PendingAlert("p1", "p1", target.latitude, target.longitude, since = NOW + PENDING_MAX_MS + 1, stepBase = 5000, stepAt = NOW + PENDING_MAX_MS + 1)
        assertEquals(fresh, mergePending(listOf(held), fresh).single())
    }
}

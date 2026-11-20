package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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

    @Test
    fun `a stale hold is replaced with its new step window`() {
        val fresh = PendingAlert("p1", "p1", target.latitude, target.longitude, since = NOW + PENDING_MAX_MS + 1, stepBase = 5000, stepAt = NOW + PENDING_MAX_MS + 1)
        assertEquals(fresh, mergePending(listOf(held), fresh).single())
    }
}

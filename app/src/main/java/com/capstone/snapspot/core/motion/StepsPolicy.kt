package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.decidePending
import com.capstone.snapspot.core.entryAction
import com.capstone.snapspot.core.needsPosition as stepsNeedPosition
import com.capstone.snapspot.core.stepRateOf

/**
 * `steps60`, the step-counter method as first built: speed first, and a slow or unknown arrival waits for a step
 * check (the counter is read at the hold and a minute later). Moved here unchanged; the rules stay in `core/Pending.kt`.
 * The speed is this moment's, or the trail speed (the average since the previous geofence event) when there is none.
 */
object StepsPolicy : MotionPolicy {
    override fun entry(speed: Float?, trailSpeed: Float?, m: MotionReading): EntryDecision {
        val action = entryAction(speed ?: trailSpeed, stepsReadable = m.steps != null)
        val reason = when (action) {
            EntryAction.HOLD -> "speed_above_threshold"
            EntryAction.HOLD_AND_CHECK_STEPS -> "step_check"
            EntryAction.ALERT_NOW -> null
        }
        return EntryDecision(action, reason)
    }

    // "Few steps" from a counter that was not kept on, or over a long window, reads as unknown: the position decides.
    override fun recheck(p: PendingAlert, fix: Fix?, now: Long, onScreen: Boolean, m: MotionReading): PendingDecision =
        decidePending(p, fix, now, onScreen, stepsPerMin = stepRateOf(p, m.steps, now, m.stepsSinceMs))

    override fun needsPosition(p: PendingAlert, now: Long, m: MotionReading): Boolean =
        stepsNeedPosition(stepRateOf(p, m.steps, now, m.stepsSinceMs))

    /** Still held: the next step check starts from this reading. */
    override fun afterRecheck(p: PendingAlert, now: Long, m: MotionReading): PendingAlert =
        if (m.steps != null) p.copy(stepBase = m.steps, stepAt = now) else p
}

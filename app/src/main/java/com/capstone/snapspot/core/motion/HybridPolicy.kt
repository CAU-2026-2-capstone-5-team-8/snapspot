package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision

/**
 * `hybrid`: the OS state when it is fresh, the step-counter method when it is not. The step window is stored with
 * every hold, so a hold made without an OS state can still be rechecked by steps.
 */
object HybridPolicy : MotionPolicy {
    private fun pick(m: MotionReading): MotionPolicy = if (m.freshActivity() != null) ActivityPolicy else StepsPolicy

    override fun entry(speed: Float?, trailSpeed: Float?, m: MotionReading) = pick(m).entry(speed, trailSpeed, m)

    override fun recheck(p: PendingAlert, fix: Fix?, now: Long, onScreen: Boolean, m: MotionReading): PendingDecision =
        pick(m).recheck(p, fix, now, onScreen, m)

    override fun needsPosition(p: PendingAlert, now: Long, m: MotionReading): Boolean = pick(m).needsPosition(p, now, m)

    // The step window keeps moving forward whichever policy decided, so a later fallback has a fresh base.
    override fun afterRecheck(p: PendingAlert, now: Long, m: MotionReading): PendingAlert = StepsPolicy.afterRecheck(p, now, m)
}

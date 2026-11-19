package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PENDING_MAX_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.decideByPosition
import com.capstone.snapspot.core.isVehicleSpeed

/**
 * `activity` and `activity-poll`: the OS says walking, vehicle or still, so the decision is made the moment a
 * geofence is entered (the table in docs/feedback/수정사항.pdf page 3). They differ only in how the source gets the state.
 *
 * - On foot → alert now (a runner at over 10 km/h is on foot).
 * - In a vehicle → hold.
 * - Still: a stop right after a vehicle (the OS said vehicle just before, or the trail speed was fast) is a bus
 *   at a stop or in a jam → hold; a user who was already slow is standing there → alert.
 * - No fresh state (none, unknown, or too old) → speed alone, as before steps existed.
 */
object ActivityPolicy : MotionPolicy {
    override fun entry(speed: Float?, trailSpeed: Float?, m: MotionReading): EntryDecision {
        return when (m.freshActivity()) {
            MotionState.WALKING -> EntryDecision(EntryAction.ALERT_NOW)
            MotionState.VEHICLE -> EntryDecision(EntryAction.HOLD, "activity_vehicle")
            MotionState.STILL ->
                if (m.recentPrevious() == MotionState.VEHICLE || isVehicleSpeed(trailSpeed) || isVehicleSpeed(speed))
                    EntryDecision(EntryAction.HOLD, "activity_still_after_vehicle")
                else EntryDecision(EntryAction.ALERT_NOW)
            else -> speedOnly(speed)
        }
    }

    private fun speedOnly(speed: Float?): EntryDecision =
        if (isVehicleSpeed(speed)) EntryDecision(EntryAction.HOLD, "speed_above_threshold") else EntryDecision(EntryAction.ALERT_NOW)

    override fun recheck(p: PendingAlert, fix: Fix?, now: Long, onScreen: Boolean, m: MotionReading): PendingDecision {
        if (now - p.since > PENDING_MAX_MS) return PendingDecision.DROP
        return when (m.freshActivity()) {
            // Still riding, or still standing at the stop: no position needed.
            MotionState.VEHICLE, MotionState.STILL -> PendingDecision.RECHECK
            MotionState.WALKING -> decideByPosition(p, fix, onScreen, onFoot = true)
            else -> decideByPosition(p, fix, onScreen, onFoot = false)
        }
    }

    override fun needsPosition(p: PendingAlert, now: Long, m: MotionReading): Boolean =
        m.freshActivity().let { it != MotionState.VEHICLE && it != MotionState.STILL }
}

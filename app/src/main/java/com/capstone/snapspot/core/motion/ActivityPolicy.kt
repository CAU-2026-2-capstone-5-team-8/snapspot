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
 * geofence is entered (the table in docs/feedback/수정사항.pdf page 3, except for a runner). They differ only in how the
 * source gets the state.
 *
 * - On foot → alert now, unless this moment's speed is fast (10 km/h or more) → hold. The OS reports a ride a
 *   minute or two after it began, and for that long it still says walking: a fast speed then is the vehicle's.
 *   So a runner is held too, and gets the alert at a recheck, once the fix there is no longer fast (the table
 *   alerts a runner at once). Without a speed for the moment, walking alerts now. The trail speed does not stand
 *   in for it: it is the average of the last few minutes, still fast for someone who just got off a bus.
 * - In a vehicle → hold.
 * - Still: a stop right after a vehicle (the OS said vehicle just before, or the trail speed or this moment's
 *   speed was fast) is a bus at a stop or in a jam → hold; a user who was already slow is standing there → alert.
 * - No fresh state (none, unknown, or too old) → speed alone, as before steps existed: this moment's speed, or the
 *   trail speed when there is none.
 */
object ActivityPolicy : MotionPolicy {
    override fun entry(speed: Float?, trailSpeed: Float?, m: MotionReading): EntryDecision {
        return when (m.freshActivity()) {
            MotionState.WALKING -> speedOnly(speed)
            MotionState.VEHICLE -> EntryDecision(EntryAction.HOLD, "activity_vehicle")
            MotionState.STILL ->
                if (m.recentPrevious() == MotionState.VEHICLE || isVehicleSpeed(trailSpeed) || isVehicleSpeed(speed))
                    EntryDecision(EntryAction.HOLD, "activity_still_after_vehicle")
                else EntryDecision(EntryAction.ALERT_NOW)
            else -> speedOnly(speed ?: trailSpeed)
        }
    }

    private fun speedOnly(speed: Float?): EntryDecision =
        if (isVehicleSpeed(speed)) EntryDecision(EntryAction.HOLD, "speed_above_threshold") else EntryDecision(EntryAction.ALERT_NOW)

    override fun recheck(p: PendingAlert, fix: Fix?, now: Long, onScreen: Boolean, m: MotionReading): PendingDecision {
        if (now - p.since > PENDING_MAX_MS) return PendingDecision.DROP
        return when (m.freshActivity()) {
            // Still riding, or still standing at the stop: no position needed.
            MotionState.VEHICLE, MotionState.STILL -> PendingDecision.RECHECK
            // Walking included: a fast fix keeps waiting (the OS still says walking a minute or two into a ride).
            else -> decideByPosition(p, fix, onScreen, onFoot = false)
        }
    }

    override fun needsPosition(p: PendingAlert, now: Long, m: MotionReading): Boolean =
        m.freshActivity().let { it != MotionState.VEHICLE && it != MotionState.STILL }
}

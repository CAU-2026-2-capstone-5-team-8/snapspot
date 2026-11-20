package com.capstone.snapspot.geofence

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import com.capstone.snapspot.core.TimedPos
import com.capstone.snapspot.core.averageSpeed
import com.capstone.snapspot.core.brandKeyOfRegion
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.motion.MotionPolicy
import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.currentFix
import com.capstone.snapspot.location.evidence
import kotlinx.coroutines.CancellationException
import com.capstone.snapspot.diagnostics.decodeLocationEvidence
import com.capstone.snapspot.notify.CHANNEL_ID
import com.capstone.snapspot.notify.ensureChannel
import com.google.android.gms.location.Geofence

/** Enter → alert, or hold it while in a vehicle. Leaving the refresh region → re-plan the window there. */
class GeofenceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        var trace = Trace(attemptId = inputData.getString(ATTEMPT_ID), eventId = inputData.getString(EVENT_ID),
            reason = "geofence", retry = runAttemptCount, workerId = id.toString(),
            attribution = inputData.getString(ATTRIBUTION),
            location = decodeLocationEvidence(inputData.getString(LOCATION)))
        c.history.record("worker_start", trace, "geofence")
        try {
            c.repo.reload()
            val ids = inputData.getStringArray(IDS).orEmpty()
            val transition = inputData.getInt(TRANSITION, -1)
            // Wi-Fi and cell fixes carry no speed: use the average since the previous event instead.
            val trailSpeed = speedFromTrail(c, trace)
            val speed = inputData.getFloat(SPEED, -1f).takeIf { it >= 0f } ?: trailSpeed
            // What the current motion variant reads (steps since boot, the OS's walking/vehicle/still state, or both),
            // once per entering event. The variant and what it read go into the diagnostic record for comparing variants.
            val variant = c.motion.current()
            val entering = transition == Geofence.GEOFENCE_TRANSITION_ENTER
            val motion = if (entering) variant.source.read() else MotionReading()
            if (entering) trace = trace.copy(variant = variant.id, motion = motion.describe(System.currentTimeMillis()))
            var outcome = WorkOutcome.SUCCESS
            var failureReason: String? = null
            for (regionId in ids) {
                val t = trace.copy(regionId = regionId)
                when {
                    regionId == REFRESH_ID -> if (transition == Geofence.GEOFENCE_TRANSITION_EXIT) {
                        val fix = currentFix(applicationContext)
                        if (fix == null) {
                            outcome = registrationWorkOutcome(false, true, runAttemptCount)
                            c.history.record("refresh_no_fix", t, "location_unavailable")
                            failureReason = "location_unavailable"
                        } else {
                            val result = c.geofenceSync.sync(fix.at, t.copy(reason = "refresh_exit", location = fix.evidence()))
                            trace = trace.copy(attemptId = result.attemptId)
                            outcome = registrationWorkOutcome(result.registered, result.retryable, runAttemptCount)
                            failureReason = result.error
                        }
                    }
                    transition != Geofence.GEOFENCE_TRANSITION_ENTER -> Unit
                    else -> enter(c, regionId, t, speed, trailSpeed, motion, variant.policy)
                }
            }
            return workResult(c.history, trace, outcome, failureReason)
        } catch (e: CancellationException) {
            c.history.record("worker_result", trace, "cancelled")
            throw e
        } catch (_: Exception) {
            return workResult(c.history, trace, registrationWorkOutcome(false, true, runAttemptCount), "worker_exception")
        }
    }

    /**
     * The variant's policy decides: alert now, hold for the usual recheck, or (step-counter method) hold and check
     * steps in a minute.
     */
    private suspend fun enter(
        c: AppContainer, id: String, trace: Trace, speed: Float?, trailSpeed: Float?, motion: MotionReading, policy: MotionPolicy,
    ) {
        val decision = policy.entry(speed, trailSpeed, motion)
        if (decision.action != EntryAction.ALERT_NOW) {
            val delay = if (decision.action == EntryAction.HOLD_AND_CHECK_STEPS) STEP_CHECK_DELAY_MS else RECHECK_DELAY_MS
            if (hold(c, id, trace, motion.steps, delay, decision.reason ?: "hold")) return
        }
        if (isBranchRegion(id)) c.alerts.onBranchEnter(id, trace = trace) else c.alerts.onPlaceEnter(id, trace = trace)
    }

    /**
     * Remembers this event's position and returns the average speed since the previous one, if it says anything.
     * The position and time come from the event's own location evidence, so the receiver passes nothing new.
     */
    private suspend fun speedFromTrail(c: AppContainer, trace: Trace): Float? {
        val loc = trace.location ?: return null
        val at = loc.timeMs ?: return null
        val here = TimedPos(Coords(loc.latitude, loc.longitude), at)
        val before = runCatching { c.lastFix.swap(here) }.getOrNull() ?: return null
        return averageSpeed(before, here)
    }

    /**
     * Passing by in a vehicle (or arriving slowly, to check steps): keep the alert for when the user gets off
     * nearby. `steps` starts the step window the recheck compares against. False if the target is unknown.
     */
    private suspend fun hold(c: AppContainer, id: String, trace: Trace, steps: Long?, delayMs: Long, reason: String): Boolean {
        val now = System.currentTimeMillis()
        val stepAt = if (steps != null) now else null
        val p = if (isBranchRegion(id)) {
            val b = listOfNotNull(c.registration.state.value.latest, c.registration.state.value.previous)
                .firstOrNull { it.id == trace.attemptId }?.window?.branches?.get(id)
                ?: c.repo.window.value?.branches?.get(id) ?: return false
            PendingAlert(id, brandKeyOfRegion(id), b.latitude, b.longitude, now, stepBase = steps, stepAt = stepAt)
        } else {
            val place = c.repo.places.value.firstOrNull { it.id == id } ?: return false
            PendingAlert(id, id, place.latitude, place.longitude, now, stepBase = steps, stepAt = stepAt)
        }
        c.pending.add(p.copy(trace = trace.copy(location = null)))
        c.history.record("vehicle_hold", trace, reason)
        // KEEP: a check that is already scheduled stays, so a second hold may be looked at a little later than `delayMs`.
        RecheckWorker.schedule(applicationContext, ExistingWorkPolicy.KEEP, delayMs)
        return true
    }

    /** Only used when an expedited job runs as a foreground service (Android 11 and below). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle("근처 장소 확인 중")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return ForegroundInfo(4242, n)
    }

    companion object {
        const val ATTRIBUTION = "attribution"
        const val LOCATION = "location_evidence"
        const val EVENT_ID = "event_id"
        const val ATTEMPT_ID = "attempt_id"
        const val IDS = "ids"
        const val TRANSITION = "transition"
        const val SPEED = "speed"
    }
}

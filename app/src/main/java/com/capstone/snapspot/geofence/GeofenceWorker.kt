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
import com.capstone.snapspot.core.BRANCH_RADIUS_M
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import com.capstone.snapspot.core.StepCheckPlan
import com.capstone.snapspot.core.TimedPos
import com.capstone.snapspot.core.averageSpeed
import com.capstone.snapspot.core.entryAction
import com.capstone.snapspot.core.heldAlert
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.outsideAlertRadius
import com.capstone.snapspot.core.stepCheckPlan
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.diagnostics.describeSteps
import com.capstone.snapspot.location.StepReading
import com.capstone.snapspot.location.currentFix
import com.capstone.snapspot.location.evidence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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
            // Steps since boot, read once per event; null when the sensor or its permission is missing. Reading also
            // keeps the counter on for the minute until the step check (location/Steps.kt).
            val steps = if (transition == Geofence.GEOFENCE_TRANSITION_ENTER) c.steps.read() else null
            if (steps != null) trace = trace.copy(motion = describeSteps(steps.count, steps.countingSinceMs, System.currentTimeMillis()))
            var outcome = WorkOutcome.SUCCESS
            var failureReason: String? = null
            val tracking = transition == Geofence.GEOFENCE_TRANSITION_ENTER && trackerRunning(c)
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
                    else -> enter(c, regionId, t, speed, steps, tracking)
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
     * The walk tracker is running: the user switched it on, or the receiver woke it for this event. Started a moment
     * ago, it may not be up yet; if it does not come up (Android refused the foreground service) the entry is decided
     * here after all.
     */
    private suspend fun trackerRunning(c: AppContainer): Boolean {
        if (c.walkTrackingUntil.value != null) return true
        if (!inputData.getBoolean(TRACKER, false)) return false
        return withTimeoutOrNull(TRACKER_WAIT_MS) { c.walkTrackingUntil.first { it != null } } != null
    }

    /**
     * Fast → hold; slow with a step reading → hold and check steps in a minute; otherwise alert now. While the walk
     * tracker runs (`tracking`) it decides instead: nothing is alerted or held here, the entry is only recorded.
     *
     * The region is registered wider than the alert radius, to wake the tracker in time (core/Window.kt
     * WAKE_MARGIN_M). Without the tracker, a walker's entry whose position is clearly outside the alert radius, or
     * unknown, is not alerted there: it is held to be looked at again until the user comes inside
     * ([outsideAlertRadius]). A vehicle's hold is left as it was: it alerts when the user gets off anywhere near.
     */
    private suspend fun enter(c: AppContainer, id: String, trace: Trace, speed: Float?, steps: StepReading?, tracking: Boolean) {
        val held = when (entryAction(speed, stepsReadable = steps != null, tracking = tracking)) {
            EntryAction.LEAVE_TO_TRACKER -> {
                c.history.record("entry_left", trace, "walk_tracking")
                return
            }
            EntryAction.ALERT_NOW -> {
                val outside = outsideOf(c, id, trace)
                // Nothing to hold for when no alert could go out anyway: the alert below records why at once.
                outside != null && c.alerts.blockedReason(id) == null &&
                    hold(c, id, trace, null, STEP_CHECK_DELAY_MS, notInsideReason(trace), stepCheck = true, alertWithinM = outside)
            }
            EntryAction.HOLD -> hold(c, id, trace, steps?.count, RECHECK_DELAY_MS, "speed_above_threshold", stepCheck = false)
            EntryAction.HOLD_AND_CHECK_STEPS -> holdForStepCheck(c, id, trace, steps?.count, outsideOf(c, id, trace))
        }
        if (held) return
        if (isBranchRegion(id)) c.alerts.onBranchEnter(id, trace = trace) else c.alerts.onPlaceEnter(id, trace = trace)
    }

    /**
     * [outsideAlertRadius] of this entry: the event's own position against the place's or branch's alert radius. An
     * event without a position counts as not inside yet. Null also when the place or branch is not known: then nothing
     * can be held, and the entry goes on as before.
     */
    private fun outsideOf(c: AppContainer, id: String, trace: Trace): Double? {
        val at = targetOf(c, id, trace.attemptId) ?: return null
        val radius = if (isBranchRegion(id)) BRANCH_RADIUS_M
            else c.repo.places.value.firstOrNull { it.id == id }?.radius?.toDouble() ?: return null
        val loc = trace.location
        return outsideAlertRadius(loc?.let { Coords(it.latitude, it.longitude) }, loc?.accuracyM, at, radius)
    }

    /** Why an entry held by [outsideOf] is not alerted yet, for the event history. */
    private fun notInsideReason(trace: Trace): String =
        if (trace.location == null) "entry_position_unknown" else "outside_alert_radius"

    /**
     * A slow arrival waits a minute for its step check, with [StepCheckService] keeping the app awake so that the
     * check runs on time and the counter keeps counting. Not when no alert could go out anyway (a limit, a cooldown):
     * then nothing is held and the entry is recorded as suppressed at once, like any other. False when it was not held.
     * `alertWithinM`: the arrival is still outside the alert radius, or where it was is unknown ([outsideAlertRadius]);
     * it alerts only inside.
     */
    private suspend fun holdForStepCheck(c: AppContainer, id: String, trace: Trace, steps: Long?, alertWithinM: Double?): Boolean {
        val blocked = c.alerts.blockedReason(id)
        val plan = stepCheckPlan(blocked, evenIfBlocked = false)
        if (plan == StepCheckPlan.SKIP) {
            c.history.record("hold_skipped", trace, blocked)
            return false
        }
        val reason = if (alertWithinM != null) "step_check_${notInsideReason(trace)}" else "step_check"
        if (!hold(c, id, trace, steps, STEP_CHECK_DELAY_MS, reason, stepCheck = true, alertWithinM = alertWithinM)) return false
        // Refused by Android: the recheck that `hold` scheduled does the check, late or not, as before the service existed.
        if (plan == StepCheckPlan.HOLD_AWAKE) StepCheckService.start(applicationContext, c.history, trace.eventId)
        return true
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

    /** Where a region's branch or place is, or null when it is not known. */
    private fun targetOf(c: AppContainer, id: String, attemptId: String?): Coords? =
        if (isBranchRegion(id)) {
            val b = listOfNotNull(c.registration.state.value.latest, c.registration.state.value.previous)
                .firstOrNull { it.id == attemptId }?.window?.branches?.get(id)
                ?: c.repo.window.value?.branches?.get(id)
            b?.let { Coords(it.latitude, it.longitude) }
        } else {
            c.repo.places.value.firstOrNull { it.id == id }?.let { Coords(it.latitude, it.longitude) }
        }

    /**
     * Passing by in a vehicle (or arriving slowly, to check steps): keep the alert for when the user gets off
     * nearby. `steps` starts the step window the recheck compares against; `stepCheck`: that window's first check is
     * due in `delayMs`, and not before. `alertWithinM`: [PendingAlert.alertWithinM]. False if the target is unknown.
     */
    private suspend fun hold(
        c: AppContainer, id: String, trace: Trace, steps: Long?, delayMs: Long, reason: String, stepCheck: Boolean,
        alertWithinM: Double? = null,
    ): Boolean {
        val now = System.currentTimeMillis()
        val at = targetOf(c, id, trace.attemptId) ?: return false
        c.pending.add(heldAlert(id, at.latitude, at.longitude, now, steps, if (stepCheck) delayMs else null,
            trace.copy(location = null), alertWithinM))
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

        /** The receiver woke the walk tracker for this event (boolean). */
        const val TRACKER = "tracker"

        /** How long the worker waits for a tracker the receiver has just started to come up. */
        private const val TRACKER_WAIT_MS = 3_000L
    }
}

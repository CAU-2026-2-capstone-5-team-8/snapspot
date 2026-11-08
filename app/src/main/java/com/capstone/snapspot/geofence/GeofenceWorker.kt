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
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.brandKeyOfRegion
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.isVehicleSpeed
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
            val speed = inputData.getFloat(SPEED, -1f).takeIf { it >= 0f }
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
                    isVehicleSpeed(speed) && hold(c, regionId, t) -> Unit
                    isBranchRegion(regionId) -> c.alerts.onBranchEnter(regionId, trace = t)
                    else -> c.alerts.onPlaceEnter(regionId, trace = t)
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

    /** Passing by in a vehicle: keep the alert for when the user gets off nearby. False if the target is unknown. */
    private suspend fun hold(c: AppContainer, id: String, trace: Trace): Boolean {
        val now = System.currentTimeMillis()
        val p = if (isBranchRegion(id)) {
            val b = listOfNotNull(c.registration.state.value.latest, c.registration.state.value.previous)
                .firstOrNull { it.id == trace.attemptId }?.window?.branches?.get(id)
                ?: c.repo.window.value?.branches?.get(id) ?: return false
            PendingAlert(id, brandKeyOfRegion(id), b.latitude, b.longitude, now)
        } else {
            val place = c.repo.places.value.firstOrNull { it.id == id } ?: return false
            PendingAlert(id, id, place.latitude, place.longitude, now)
        }
        c.pending.add(p.copy(trace = trace.copy(location = null)))
        c.history.record("vehicle_hold", trace, "speed_above_threshold")
        RecheckWorker.schedule(applicationContext, ExistingWorkPolicy.KEEP)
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

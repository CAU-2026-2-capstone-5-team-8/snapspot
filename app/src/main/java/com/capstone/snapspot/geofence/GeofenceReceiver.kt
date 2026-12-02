package com.capstone.snapspot.geofence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.wakesTracker
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.WalkTrackingService
import com.capstone.snapspot.location.currentTrackTargets
import com.capstone.snapspot.location.evidence
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import java.util.UUID
import com.capstone.snapspot.diagnostics.encodeLocationEvidence

/** Receipt time is not the time the user physically entered/exited the radius. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as SnapSpotApp).container
        val eventId = UUID.randomUUID().toString()
        val event = GeofencingEvent.fromIntent(intent)
        if (event == null) {
            c.history.record("geofence_error", Trace(eventId = eventId), "unreadable_event")
            return
        }
        if (event.hasError()) {
            c.registration.invalidate("geofence_error")
            c.history.record("geofence_error", Trace(eventId = eventId, attemptId = c.registration.state.value.latest?.id), code = event.errorCode)
            return
        }
        val targets = event.triggeringGeofences?.map { receivedRegion(it.requestId) }.orEmpty()
        val ids = targets.map { it.regionId }
        if (ids.isEmpty()) return
        val transition = event.geofenceTransition
        val attempts = targets.map { it.attemptId ?: c.registration.resolve(it.regionId)?.id }
        val attributions = targets.map { if (it.attemptId == null) "legacy_best_effort" else "request_id" }
        val loc = event.triggeringLocation
        ids.forEachIndexed { index, id ->
            c.history.record("geofence_received", Trace(attemptId = attempts[index], eventId = eventId, regionId = id,
                reason = "os_event", location = loc?.evidence(), attribution = attributions[index]),
                when (transition) { 1 -> "enter"; 2 -> "exit"; else -> "other" })
        }
        // Coming inside a saved place's or a branch's radius wakes the walk tracker, which then measures and decides
        // by itself. Here, in the broadcast: a geofence event is what lets a background app start a foreground service
        // (Android 12+), and the worker below runs later as a job. False when it cannot start; the worker then
        // decides from this one event, as before the tracker existed.
        val now = System.currentTimeMillis()
        val woke = wakesTracker(
            transition == Geofence.GEOFENCE_TRANSITION_ENTER, ids, c.settings.state.value.alertsPausedUntil, now,
            targets = currentTrackTargets(c, now),
        ) && WalkTrackingService.start(context, c.history, manual = false)
        // One work item per attempt keeps attribution without inflating WorkManager's 10 KB payload.
        ids.indices.groupBy { attempts[it] to attributions[it] }.forEach { (identity, indices) ->
            val work = OneTimeWorkRequestBuilder<GeofenceWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(workDataOf(
                    GeofenceWorker.IDS to indices.map { ids[it] }.toTypedArray(),
                    GeofenceWorker.TRANSITION to transition,
                    GeofenceWorker.SPEED to (loc?.takeIf { it.hasSpeed() }?.speed ?: -1f),
                    GeofenceWorker.EVENT_ID to eventId,
                    GeofenceWorker.ATTEMPT_ID to identity.first,
                    GeofenceWorker.ATTRIBUTION to identity.second,
                    GeofenceWorker.LOCATION to encodeLocationEvidence(loc?.evidence()),
                    GeofenceWorker.TRACKER to woke,
                )).build()
            WorkManager.getInstance(context).enqueue(work)
        }
    }
    companion object { const val ACTION = "com.capstone.snapspot.GEOFENCE" }
}

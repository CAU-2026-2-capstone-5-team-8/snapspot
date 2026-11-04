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
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.TimedPos
import com.capstone.snapspot.core.averageSpeed
import com.capstone.snapspot.core.brandKeyOfRegion
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.entryAction
import com.capstone.snapspot.location.currentFix
import com.capstone.snapspot.notify.CHANNEL_ID
import com.capstone.snapspot.notify.ensureChannel
import com.google.android.gms.location.Geofence

/** Enter → alert, or hold it while in a vehicle. Leaving the refresh region → re-plan the window there. */
class GeofenceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        c.repo.reload()
        val ids = inputData.getStringArray(IDS).orEmpty()
        val transition = inputData.getInt(TRANSITION, -1)
        // Wi-Fi and cell fixes carry no speed: use the average since the previous event instead.
        val trailSpeed = speedFromTrail(c)
        val speed = inputData.getFloat(SPEED, -1f).takeIf { it >= 0f } ?: trailSpeed
        // Steps since boot, read once per event; null when the sensor or its permission is missing.
        val steps = if (transition == Geofence.GEOFENCE_TRANSITION_ENTER) c.steps.counter() else null
        for (id in ids) {
            when {
                id == REFRESH_ID -> if (transition == Geofence.GEOFENCE_TRANSITION_EXIT) {
                    val here = currentFix(applicationContext)?.at ?: return if (runAttemptCount < 3) Result.retry() else Result.failure()
                    c.geofenceSync.sync(here)
                }
                transition != Geofence.GEOFENCE_TRANSITION_ENTER -> Unit
                else -> enter(c, id, speed, steps)
            }
        }
        return Result.success()
    }

    /** Fast → hold; slow with a step reading → hold and check steps in a minute; otherwise alert now. */
    private suspend fun enter(c: AppContainer, id: String, speed: Float?, steps: Long?) {
        val action = entryAction(speed, stepsReadable = steps != null)
        if (action != EntryAction.ALERT_NOW) {
            val delay = if (action == EntryAction.HOLD_AND_CHECK_STEPS) STEP_CHECK_DELAY_MS else RECHECK_DELAY_MS
            if (hold(c, id, steps, delay)) return
        }
        if (isBranchRegion(id)) c.alerts.onBranchEnter(id) else c.alerts.onPlaceEnter(id)
    }

    /** Remembers this event's position and returns the average speed since the previous one, if it says anything. */
    private suspend fun speedFromTrail(c: AppContainer): Float? {
        val at = inputData.getLong(AT, -1L)
        if (at < 0) return null
        val here = TimedPos(Coords(inputData.getDouble(LAT, 0.0), inputData.getDouble(LNG, 0.0)), at)
        val before = runCatching { c.lastFix.swap(here) }.getOrNull() ?: return null
        return averageSpeed(before, here)
    }

    /**
     * Passing by in a vehicle (or arriving slowly, to check steps): keep the alert for when the user
     * gets off nearby. `steps` starts the step window the recheck compares against. False if the target is unknown.
     */
    private suspend fun hold(c: AppContainer, id: String, steps: Long?, delayMs: Long): Boolean {
        val now = System.currentTimeMillis()
        val stepAt = if (steps != null) now else null
        val p = if (isBranchRegion(id)) {
            val b = c.repo.window.value?.branches?.get(id) ?: return false
            PendingAlert(id, brandKeyOfRegion(id), b.latitude, b.longitude, now, steps, stepAt)
        } else {
            val place = c.repo.places.value.firstOrNull { it.id == id } ?: return false
            PendingAlert(id, id, place.latitude, place.longitude, now, steps, stepAt)
        }
        c.pending.add(p)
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
        const val IDS = "ids"
        const val TRANSITION = "transition"
        const val SPEED = "speed"
        const val LAT = "lat"
        const val LNG = "lng"
        const val AT = "at"
    }
}

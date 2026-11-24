package com.capstone.snapspot.location.motion

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity

/**
 * How the app asks the OS for activity reports. `BOTH`: transitions and the one-minute reports at once, for recording
 * what every variant would have decided (core/motion/Shadow.kt); each kind is kept in a file of its own.
 */
enum class ActivityMode { NONE, TRANSITIONS, POLL, BOTH }

/** Periodic reports every minute: short enough to be fresh, long enough to be gentle on the battery. Tuned by measuring. */
const val ACTIVITY_POLL_MS = 60_000L

/**
 * Registers for exactly the reports the mode asks for and removes a kind it does not ask for. Registering again with
 * the same PendingIntent replaces the earlier request, so it is safe to call at every start, after a reboot, and when
 * a variant is picked. The two kinds have a PendingIntent each (different request codes), so asking for both keeps
 * both. Does nothing without the activity recognition permission (Android 10+).
 */
class ActivityRegistrar(private val ctx: Context, private val history: EventHistory) {
    private val client get() = ActivityRecognition.getClient(ctx)

    private fun intent(code: Int): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, code, Intent(ctx, ActivityReceiver::class.java), flags)
    }

    private fun allowed() = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    fun apply(mode: ActivityMode) {
        try {
            if (mode == ActivityMode.NONE) {
                if (allowed()) {
                    client.removeActivityTransitionUpdates(intent(TRANSITIONS_CODE))
                    client.removeActivityUpdates(intent(POLL_CODE))
                }
                return
            }
            if (!allowed()) {
                history.record("motion_register", Trace(reason = mode.name.lowercase()), "permission_missing")
                return
            }
            val wantsTransitions = mode == ActivityMode.TRANSITIONS || mode == ActivityMode.BOTH
            val wantsPoll = mode == ActivityMode.POLL || mode == ActivityMode.BOTH
            if (wantsTransitions) {
                val transitions = listOf(
                    DetectedActivity.IN_VEHICLE, DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.STILL,
                ).map {
                    ActivityTransition.Builder().setActivityType(it)
                        .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
                }
                client.requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), intent(TRANSITIONS_CODE))
                    .addOnSuccessListener { history.record("motion_register", Trace(reason = "transitions"), "registered") }
                    .addOnFailureListener { history.record("motion_register", Trace(reason = "transitions"), "failed") }
            } else {
                client.removeActivityTransitionUpdates(intent(TRANSITIONS_CODE))
            }
            if (wantsPoll) {
                client.requestActivityUpdates(ACTIVITY_POLL_MS, intent(POLL_CODE))
                    .addOnSuccessListener { history.record("motion_register", Trace(reason = "poll"), "registered") }
                    .addOnFailureListener { history.record("motion_register", Trace(reason = "poll"), "failed") }
            } else {
                client.removeActivityUpdates(intent(POLL_CODE))
            }
        } catch (_: Exception) {
            history.record("motion_register", Trace(reason = mode.name.lowercase()), "exception")
        }
    }

    private companion object {
        const val TRANSITIONS_CODE = 7101
        const val POLL_CODE = 7102
    }
}

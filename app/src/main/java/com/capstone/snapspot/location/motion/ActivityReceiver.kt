package com.capstone.snapspot.location.motion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.motion.activityStateOf
import com.capstone.snapspot.diagnostics.Trace
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives the OS's activity reports (both the transition and the periodic kind) and keeps the latest state of each
 * kind in a file of its own: which file is told by what the broadcast carries, not by what was asked for. Both kinds
 * can be registered at once (`ActivityMode.BOTH`), and a broadcast that carried both would be taken for both.
 * Only entering an activity counts for a transition; a poll counts its most probable activity when it is confident.
 */
class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as SnapSpotApp).container
        val pending = goAsync()
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                if (ActivityTransitionResult.hasResult(intent)) {
                    ActivityTransitionResult.extractResult(intent)?.transitionEvents.orEmpty()
                        .filter { it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER }
                        .forEach { e ->
                            val state = activityStateOf(e.activityType) ?: return@forEach
                            val at = now - (SystemClock.elapsedRealtimeNanos() - e.elapsedRealTimeNanos) / 1_000_000
                            c.activityState.record(state, at.coerceAtMost(now))
                            c.history.record("motion_report", Trace(reason = "transition"), state.name.lowercase())
                        }
                }
                if (ActivityRecognitionResult.hasResult(intent)) {
                    val best = ActivityRecognitionResult.extractResult(intent)?.mostProbableActivity
                    val state = best?.let { activityStateOf(it.type, it.confidence) }
                    if (state != null) {
                        c.activityPollState.record(state, now)
                        c.history.record("motion_report", Trace(reason = "poll"), state.name.lowercase())
                    }
                }
            } catch (_: Exception) {
                // A lost report only makes the next reading older; it must never crash the app.
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

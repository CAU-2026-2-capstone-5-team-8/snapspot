package com.capstone.snapspot.location

import com.capstone.snapspot.core.BLOCKED_ON_SCREEN
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.TrackSession
import com.capstone.snapspot.core.TrackTarget
import com.capstone.snapspot.core.TrackTick
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.LocationEvidence
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.notify.AlertService
import java.util.Locale

/**
 * What the walk tracker does with one position (core/Tracking.kt decides, this acts): records the boundary being
 * crossed, and sends the alert of every target the walking user is inside of. JVM-testable; the service
 * (WalkTrackingService) only feeds it positions and step readings.
 *
 * An alert that cannot go out right now because the app is open or alerts are resting is tried again at the next
 * position, so it goes out the moment that ends while the user is still there. One that is blocked for longer (a
 * cooldown, a limit, a muted place) is settled for the session with one line in the record.
 */
class WalkTrack(
    private val session: TrackSession,
    private val alerts: AlertService,
    private val history: EventHistory = EventHistory(),
) {
    suspend fun onFix(fix: Fix, stepCount: Long?, countingSinceMs: Long?, targets: List<TrackTarget>, now: Long): TrackTick {
        val tick = session.onFix(fix, stepCount, countingSinceMs, targets, now)
        // `moved`: the speed worked out from the positions (m/s); the fix's own is in the location beside it.
        val moved = tick.movedMps?.let { String.format(Locale.US, "%.1f", it) } ?: "?"
        val motion = "track=${tick.motion.name.lowercase()};spm=${tick.stepsPerMin?.toInt() ?: "?"};moved=$moved"
        fun trace(t: TrackTarget) = Trace(regionId = t.id, reason = "track", motion = motion,
            location = LocationEvidence(fix.at.latitude, fix.at.longitude, fix.timeMs, fix.elapsedMs, fix.accuracyM, fix.speed))
        // The first position inside a radius is the nearest the record gets to "the boundary was crossed now".
        for (t in tick.entered) history.record("track_enter", trace(t), tick.motion.name.lowercase())
        for (t in tick.vehicle) history.record("track_skip", trace(t), "vehicle")
        for (t in tick.alert) {
            val blocked = alerts.blockedReason(t.id)
            when (blocked) {
                null -> {
                    // The app may have opened, or alerts been rested, since the question above: then it stays open and
                    // is tried again. Sent, or refused by the phone (permission, channel): not again in this session.
                    val entered = alerts.enter(t.id, trace(t))
                    if (entered.suppressedBy !in WAITS) session.settle(t.id)
                }
                in WAITS -> Unit
                else -> {
                    history.record("track_skip", trace(t), blocked)
                    session.settle(t.id)
                }
            }
        }
        return tick
    }

    private companion object {
        /** Reasons that pass while the user may still be there: the open app, resting alerts. */
        val WAITS = setOf(BLOCKED_ON_SCREEN, "paused")
    }
}

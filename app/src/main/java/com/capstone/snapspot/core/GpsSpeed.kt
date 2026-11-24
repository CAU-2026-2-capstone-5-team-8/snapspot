/**
 * A GPS speed on its way from the speed probe (debug builds, `geofence/SpeedProbeService.kt`) to the decision made on
 * entering a geofence (`geofence/GeofenceWorker.kt`). The fix Android hands over with an entry rarely carries a speed,
 * and the GPS only gives one a few seconds later, so the decision waits that long for it. Plain Kotlin: tests cover
 * the waiting and the rules around it.
 */
package com.capstone.snapspot.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** The diagnostic record's type for a wait. */
const val SPEED_WAIT_EVENT = "speed_wait"

/** How long after the app received an entry its decision waits for a GPS speed. A first guess, to be tuned by measuring. */
const val ENTRY_SPEED_WAIT_MS = 10_000L

/** A speed measured up to this long before the entry was received still counts as that moment's. A first guess as well. */
const val ENTRY_SPEED_FRESH_MS = 2_000L

/**
 * A speed the GPS measured (m/s). `atMs`: when, on the clock that counts from the phone's start (`elapsedRealtime`),
 * the clock an entry's time is on too. `accuracy`: the error the GPS itself gives for the speed (m/s), null when it
 * gives none.
 */
data class GpsSpeed(val atMs: Long, val mps: Float, val accuracy: Float? = null)

/**
 * The speed the phone was moving at for sure: the measured one less the error the GPS gives for it, never below zero.
 * This is what the decision is given. A fix taken right after the GPS came on can be far off, and a walker must not
 * be held as a vehicle for it. Without an error (or with one that is not a number) the speed counts as it is.
 */
fun GpsSpeed.atLeast(): Float {
    val error = accuracy?.takeIf { it.isFinite() && it > 0f } ?: 0f
    return (mps - error).coerceAtLeast(0f)
}

/**
 * Whether an entry's decision waits for a GPS speed: only on entering a place or a branch (`hasTarget`: not the
 * refresh region alone) whose own fix carried no speed (`fixSpeed`), when the probe was started for this entry
 * (`probing`) and the debug switch asks for it (`enabled`).
 */
fun waitsForGpsSpeed(entering: Boolean, hasTarget: Boolean, fixSpeed: Float?, probing: Boolean, enabled: Boolean): Boolean =
    entering && hasTarget && fixSpeed == null && probing && enabled

/**
 * The latest GPS speed, from the one who measures to the one who waits. In memory only: it is gone with the process,
 * and a new process finds nothing here and does not wait long (see [forEntry]).
 */
class SpeedFeed {
    private val latest = MutableStateFlow<GpsSpeed?>(null)

    fun offer(speed: GpsSpeed) {
        latest.value = speed
    }

    /**
     * The first speed measured between `notBeforeMs` and `deadlineMs`, waited for until `deadlineMs` and never longer
     * than [ENTRY_SPEED_WAIT_MS]; `nowMs` is the same clock now. Past the deadline nothing is waited for: the latest
     * speed is given if it was measured in that span, else null. A speed from after the deadline is never given: a
     * worker that starts minutes late must not take a speed from then for the entry's. A cancelled caller is
     * cancelled here as well.
     */
    suspend fun await(notBeforeMs: Long, deadlineMs: Long, nowMs: Long): GpsSpeed? {
        fun ofThatMoment(s: GpsSpeed) = s.atMs >= notBeforeMs && s.atMs <= deadlineMs
        latest.value?.takeIf(::ofThatMoment)?.let { return it }
        val left = (deadlineMs - nowMs).coerceAtMost(ENTRY_SPEED_WAIT_MS)
        if (left <= 0) return null
        return withTimeoutOrNull(left) { latest.filterNotNull().first(::ofThatMoment) }
    }
}

/**
 * The speed for an entry the app received at `receivedMs` (`elapsedRealtime`; negative when the work carries no such
 * time, then the wait counts from `nowMs`). Speeds from [ENTRY_SPEED_FRESH_MS] before the entry on count, and the wait
 * ends [ENTRY_SPEED_WAIT_MS] after it: a worker that starts late, or runs again, has little or nothing left to wait.
 * An entry from before the phone was restarted (its time lies ahead of now) is not waited for at all.
 */
suspend fun SpeedFeed.forEntry(receivedMs: Long, nowMs: Long): GpsSpeed? {
    if (receivedMs > nowMs) return null
    val from = if (receivedMs >= 0) receivedMs else nowMs
    return await(notBeforeMs = from - ENTRY_SPEED_FRESH_MS, deadlineMs = from + ENTRY_SPEED_WAIT_MS, nowMs = nowMs)
}

/** The record's outcome for a wait: a speed came, or none did in time. */
fun speedWaitOutcome(got: GpsSpeed?): String = if (got != null) "got" else "timeout"

/**
 * A wait as one line for the diagnostic record: the speed as measured and its error (two decimals, so that
 * [atLeast] can be worked out again from the record), and how long after the entry it came or was given up
 * (`waited`, one decimal). Numbers only; a point for the decimals whatever the phone's language.
 */
fun speedWaitLine(got: GpsSpeed?, waitedMs: Long): String = buildList {
    if (got != null) {
        add("speed=" + String.format(Locale.US, "%.2f", got.mps))
        got.accuracy?.let { add("sacc=" + String.format(Locale.US, "%.2f", it)) }
    }
    add("waited=" + String.format(Locale.US, "%.1f", waitedMs.coerceAtLeast(0L) / 1000f) + "s")
}.joinToString(";")

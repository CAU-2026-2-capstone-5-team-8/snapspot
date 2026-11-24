/**
 * What the GPS gave in the minute after a geofence entry (debug builds, `geofence/SpeedProbeService.kt`), summed up
 * for the diagnostic record. The summary itself decides nothing; the speed an entry's decision may wait for goes
 * another way (`core/GpsSpeed.kt`). Pure, so tests cover the numbers and the record line.
 */
package com.capstone.snapspot.core

import java.util.Locale
import kotlin.math.roundToInt

/** The diagnostic record's type for a probe. */
const val SPEED_PROBE_EVENT = "speed_probe"

/** How long a probe watches the GPS after an entry. */
const val SPEED_PROBE_WINDOW_MS = 60_000L

/**
 * One fix seen during a probe. `atMs`: the fix's own time, in ms since the probe's window began when it is summed
 * up here (the service keeps its fixes on the `elapsedRealtime` clock and shifts them to a window's start first).
 * `speed` (m/s) and the accuracies are null when the fix carried none (a Wi-Fi or cell fix has no speed).
 */
data class SpeedSample(
    val atMs: Long,
    val at: Coords,
    val speed: Float? = null,
    val accuracyM: Float? = null,
    val speedAccuracy: Float? = null,
)

/** One probe window in numbers. Times are ms from the window's start, speeds m/s, medians over the window's fixes. */
data class SpeedProbeSummary(
    val fixes: Int,
    /** Until the first fix, and until the first fix that carried a speed. */
    val firstMs: Long?,
    val firstSpeedMs: Long?,
    /** Fixes that carried a speed. */
    val speedN: Int,
    val median: Float?,
    val max: Float?,
    /** Seconds of [perSecond] at or above [VEHICLE_SPEED_MPS]. */
    val fastS: Int,
    val accuracyM: Float?,
    val speedAccuracy: Float?,
    /**
     * The straight line from the first fix to the last (m) and the time between them: a speed worked out from
     * positions, to hold the reported speeds against. Null with fewer than two fixes.
     */
    val distM: Int?,
    val spanMs: Long?,
    /** One entry per second the window covered: the speed of that second's last fix that carried one, else null. */
    val perSecond: List<Float?>,
)

/**
 * Sums up a probe window. `coveredMs`: how much of the window ran (all of it, unless the probe was cut short).
 * Fixes from before the window began or after `coveredMs` are left out, so overlapping windows can share one stream.
 */
fun summarizeSpeedProbe(samples: List<SpeedSample>, coveredMs: Long = SPEED_PROBE_WINDOW_MS): SpeedProbeSummary {
    val covered = coveredMs.coerceIn(0L, SPEED_PROBE_WINDOW_MS)
    val seen = samples.filter { it.atMs >= 0 && it.atMs < covered }.sortedBy { it.atMs }
    val speeds = seen.mapNotNull { it.speed }
    val perSecond = List(((covered + 999) / 1000).toInt()) { second ->
        seen.lastOrNull { it.speed != null && it.atMs / 1000 == second.toLong() }?.speed
    }
    val first = seen.firstOrNull()
    val last = seen.lastOrNull()
    val spanMs = if (first != null && last != null && last.atMs > first.atMs) last.atMs - first.atMs else null
    // A position that is not a number gives no distance; rounding it would throw.
    val distM = if (first != null && last != null && spanMs != null)
        distanceMeters(first.at, last.at).takeIf { it.isFinite() }?.roundToInt() else null
    return SpeedProbeSummary(
        fixes = seen.size,
        firstMs = first?.atMs,
        firstSpeedMs = seen.firstOrNull { it.speed != null }?.atMs,
        speedN = speeds.size,
        median = medianOf(speeds),
        max = speeds.maxOrNull(),
        fastS = perSecond.count { it != null && it >= VEHICLE_SPEED_MPS },
        accuracyM = medianOf(seen.mapNotNull { it.accuracyM }),
        speedAccuracy = medianOf(seen.mapNotNull { it.speedAccuracy }),
        distM = distM,
        spanMs = spanMs,
        perSecond = perSecond,
    )
}

/** The record's outcome for a window: one that ran to its end (`complete`) with or without a fix, or one cut short. */
fun speedProbeOutcome(summary: SpeedProbeSummary, complete: Boolean): String = when {
    !complete -> "interrupted"
    summary.fixes == 0 -> "no_fix"
    else -> "finished"
}

/**
 * The window as one line for the diagnostic record: numbers only, no positions. A key without a value is left out;
 * decimals have one digit and a point, whatever the phone's language; a unit follows its value (`first=1.2s`).
 * `speeds` is [SpeedProbeSummary.perSecond] with `-` for a second without a speed. `fast` is counted on the speeds as
 * they were, before rounding, like the app's own vehicle rule: a second at 2.79 prints as `2.8` here and is not fast.
 */
fun SpeedProbeSummary.describe(): String = buildList {
    add("fixes=$fixes")
    firstMs?.let { add("first=${oneDigit(it / 1000f)}s") }
    firstSpeedMs?.let { add("first_speed=${oneDigit(it / 1000f)}s") }
    add("speed_n=$speedN")
    median?.let { add("median=${oneDigit(it)}") }
    max?.let { add("max=${oneDigit(it)}") }
    add("fast=${fastS}s")
    accuracyM?.let { add("acc=${oneDigit(it)}") }
    speedAccuracy?.let { add("sacc=${oneDigit(it)}") }
    distM?.let { add("dist=$it") }
    spanMs?.let { add("span=${(it + 500) / 1000}s") }
    add("speeds=" + perSecond.joinToString(",") { if (it == null) "-" else oneDigit(it) })
}.joinToString(";")

private fun oneDigit(x: Float): String = String.format(Locale.US, "%.1f", x)

private fun medianOf(values: List<Float>): Float? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
}

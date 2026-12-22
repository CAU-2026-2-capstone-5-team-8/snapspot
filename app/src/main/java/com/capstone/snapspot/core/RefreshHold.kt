package com.capstone.snapspot.core

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs

/**
 * Leaving the refresh region at least this fast (10 km/h) holds the re-plan: in a vehicle the new window would be
 * left behind within minutes, and every re-plan searches Kakao once or more per brand. Its own value on purpose, not
 * the alert side's [VEHICLE_SPEED_MPS]: alerts must not change when this is tuned.
 */
const val REFRESH_HOLD_SPEED_MPS = 10f / 3.6f

/** A held re-plan is looked at again after this long. */
const val REFRESH_HOLD_CHECK_MS = 60_000L

/** A hold this old ends with a re-plan however fast the user still moves, so a long drive is re-planned now and then. */
const val REFRESH_HOLD_MAX_MS = 60 * 60_000L

/** Two positions closer in time than this say nothing about speed: the same stale fix, or a check that woke early. */
const val REFRESH_HOLD_MIN_SPAN_MS = 30_000L

/** A position without an accuracy is taken to be this far off, so that it cannot make a speed look higher. */
const val REFRESH_HOLD_ASSUMED_ACCURACY_M = 50f

/** Time since boot and wall time between two fixes that differ by more than this: a reboot (or a clock jump) lies between. */
const val REFRESH_HOLD_CLOCK_AGREE_MS = 10_000L

/**
 * A re-plan waiting for the network this long goes ahead without it, as it did before the wait existed. Doze opens the
 * network at least this often while the phone is in its light sleep (5 minutes at first, then up to 15, on the 12-05
 * phone), so a block that lasts longer is another kind: the app's background data turned off, say. Waiting on would
 * then leave the old window in place, saved places near here included, until the app is opened.
 */
const val REFRESH_HOLD_REPLAN_WAIT_MAX_MS = 15 * 60_000L

/** A position kept with a hold: the stored form of a [Fix], which is not serializable. */
@Serializable
data class HoldFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float? = null,
    /** Wall time of the fix (ms). */
    val timeMs: Long? = null,
    /** Time since boot of the fix (ms); not comparable across a reboot. */
    val elapsedMs: Long? = null,
)

val HoldFix.at: Coords get() = Coords(latitude, longitude)

fun Fix.toHoldFix() = HoldFix(at.latitude, at.longitude, accuracyM, timeMs, elapsedMs)

/** Back to a [Fix] (with no speed: a stored position is only ever used as a place). */
fun HoldFix.toFix() = Fix(at, null, timeMs, elapsedMs, accuracyM)

/**
 * A re-plan the check decided on while the network was blocked for the app (Doze): without the network the Kakao
 * search fails and the new window would have no branches. It is done once the network is back.
 */
@Serializable
data class PendingReplan(
    /** Where the user was when the check decided to re-plan: the center, unless a newer position comes. */
    val at: HoldFix,
    /** When the first try found the network blocked (wall time); [replanGivesUp] runs from here. */
    val since: Long,
    /** Earlier tries that also found the network blocked; see [replanRetry]. */
    val tries: Int = 0,
)

/** A re-plan held while the user moved fast (refresh_hold.json). */
@Serializable
data class RefreshHold(
    /** When the hold began; [REFRESH_HOLD_MAX_MS] runs from here. A repeated exit for the same plan keeps it. */
    val startedAt: Long,
    /** `WindowState.at` of the plan that was held; another value there means someone re-planned meanwhile. */
    val planAt: Long,
    /** The last position the hold looked at; the next check measures the speed from here. */
    val last: HoldFix,
    /** Set when the hold is over but the re-plan waits for the network: the next run re-plans instead of checking. */
    val replan: PendingReplan? = null,
)

/** How a re-plan that found the network blocked tries again. */
enum class ReplanRetry {
    /**
     * At once, as an expedited job that needs the network: Android lets such a job through Doze's network block
     * (Android documentation; seen on the API 35 emulator 12-08, not yet on a phone).
     */
    EXPEDITED,

    /** [REFRESH_HOLD_CHECK_MS] later, as a job that needs the network: it runs once Doze opens the network. */
    DELAYED,
}

/**
 * The first blocked try goes again at once as an expedited job. Expedited time is shared with the geofence worker,
 * which handles every entry, so a try that still finds the network blocked does not ask for it again.
 */
fun replanRetry(tries: Int): ReplanRetry = if (tries <= 0) ReplanRetry.EXPEDITED else ReplanRetry.DELAYED

/** A re-plan has waited for the network long enough ([REFRESH_HOLD_REPLAN_WAIT_MAX_MS]), or the clock was set back. */
fun replanGivesUp(waitingSince: Long, now: Long): Boolean {
    val waited = now - waitingSince
    return waited < 0 || waited >= REFRESH_HOLD_REPLAN_WAIT_MAX_MS
}

/** How much longer (ms) a re-plan waiting for the network since `waitingSince` waits; 0 once [replanGivesUp]. */
fun replanWaitLeft(waitingSince: Long, now: Long): Long =
    if (replanGivesUp(waitingSince, now)) 0L else waitingSince + REFRESH_HOLD_REPLAN_WAIT_MAX_MS - now

/**
 * Someone else re-planned while the re-plan waited (the app was opened): the window is a newer one ([windowAt] is not
 * the plan the re-plan was meant to replace), its registration finished, and its center is within the refresh radius
 * of where the user is (`centerDistanceM`). A restart re-plans at the old center, which is farther: that one is not
 * enough.
 */
fun replanSuperseded(windowAt: Long?, planAt: Long, registered: Boolean, centerDistanceM: Double?): Boolean =
    windowAt != planAt && registered && centerDistanceM != null && centerDistanceM <= REFRESH_RADIUS_M

/**
 * The position to re-plan at when the re-plan finally runs: a new fix taken then, when it is not older than the one
 * the check decided at, so that a user who walked on meanwhile gets the window around where they are now.
 */
fun replanCenter(fresh: HoldFix?, decided: HoldFix): HoldFix {
    if (fresh == null) return decided
    val freshAt = fresh.timeMs ?: return decided
    val decidedAt = decided.timeMs ?: return fresh
    return if (freshAt >= decidedAt) fresh else decided
}

enum class ExitStep { HOLD, REFRESH }

enum class CheckStep { HOLD, RECHECK, REFRESH }

private fun accuracyOf(f: HoldFix) = (f.accuracyM ?: REFRESH_HOLD_ASSUMED_ACCURACY_M).toDouble()

/** Time from the plan to the fix (ms), or null when the fix has no wall time. */
fun spanSincePlan(planAt: Long, fix: HoldFix): Long? = fix.timeMs?.let { it - planAt }

/**
 * Average speed (m/s) since the last re-plan: from the plan's center at the time it was made to `fix`, less the fix's
 * accuracy so that a rough fix does not make a slow trip look fast. Null (unknown) without a center, without a time,
 * or less than [REFRESH_HOLD_MIN_SPAN_MS] after the plan (which also covers a time before it).
 */
fun speedSincePlan(here: Coords?, planAt: Long, fix: HoldFix): Float? {
    if (here == null) return null
    val span = spanSincePlan(planAt, fix) ?: return null
    if (span < REFRESH_HOLD_MIN_SPAN_MS) return null
    val moved = (distanceMeters(here, fix.at) - accuracyOf(fix)).coerceAtLeast(0.0)
    return (moved / (span / 1000.0)).toFloat()
}

/**
 * Time between two fixes (ms). Time since boot is steadier, but it starts again at a reboot, so it is used only when
 * both fixes have it, it does not run backwards, and it agrees with the wall times within [REFRESH_HOLD_CLOCK_AGREE_MS].
 * Otherwise the wall times; null when either fix has none.
 */
fun spanMs(a: HoldFix, b: HoldFix): Long? {
    val wall = if (a.timeMs != null && b.timeMs != null) b.timeMs - a.timeMs else null
    val sinceBoot = if (a.elapsedMs != null && b.elapsedMs != null && b.elapsedMs >= a.elapsedMs) b.elapsedMs - a.elapsedMs else null
    if (wall != null && sinceBoot != null && abs(sinceBoot - wall) <= REFRESH_HOLD_CLOCK_AGREE_MS) return sinceBoot
    return wall
}

/**
 * Speed (m/s) between two fixes, less both accuracies: only a move larger than the two fixes' error counts. Null when
 * the time between them is unknown or shorter than [REFRESH_HOLD_MIN_SPAN_MS].
 */
fun moveSpeed(a: HoldFix, b: HoldFix): Float? {
    val span = spanMs(a, b) ?: return null
    if (span < REFRESH_HOLD_MIN_SPAN_MS) return null
    val moved = (distanceMeters(a.at, b.at) - accuracyOf(a) - accuracyOf(b)).coerceAtLeast(0.0)
    return (moved / (span / 1000.0)).toFloat()
}

/** A hold that ran out, or whose start is in the future because the clock was set back. */
fun holdOver(heldMs: Long): Boolean = heldMs < 0 || heldMs >= REFRESH_HOLD_MAX_MS

/**
 * Leaving the refresh region: hold only when clearly fast. Unknown re-plans as before. Battery saver (`powerSave`,
 * Samsung's 절전 모드 too) re-plans as before as well: it stops an app's ordinary background jobs, so the minute check
 * may not run until the phone charges, the saver is turned off or the app is opened (API 35 emulator, 2026-12-09).
 */
fun decideAtExit(speed: Float?, powerSave: Boolean = false): ExitStep =
    if (!powerSave && speed != null && speed >= REFRESH_HOLD_SPEED_MPS) ExitStep.HOLD else ExitStep.REFRESH

/**
 * The check a minute into a hold. Battery saver on (see [decideAtExit]: the next check might not run), too long held
 * or a clock set back → re-plan. Too little time between the two fixes to tell → look again later without re-planning.
 * Still fast → keep holding. Slow or unknown → re-plan.
 */
fun decideCheck(speed: Float?, spanMs: Long?, heldMs: Long, powerSave: Boolean = false): CheckStep = when {
    powerSave || holdOver(heldMs) -> CheckStep.REFRESH
    spanMs == null || spanMs < REFRESH_HOLD_MIN_SPAN_MS -> CheckStep.RECHECK
    speed != null && speed >= REFRESH_HOLD_SPEED_MPS -> CheckStep.HOLD
    else -> CheckStep.REFRESH
}

/** One line for the diagnostic record, e.g. `spd=3.10;span=245s;held=180s`; `?` where unknown. */
fun describeHold(speed: Float?, spanMs: Long?, heldMs: Long?): String {
    val spd = speed?.let { String.format(Locale.US, "%.2f", it) } ?: "?"
    val span = spanMs?.let { "${it / 1000}s" } ?: "?"
    val held = heldMs?.let { "${it / 1000}s" } ?: "?"
    return "spd=$spd;span=$span;held=$held"
}

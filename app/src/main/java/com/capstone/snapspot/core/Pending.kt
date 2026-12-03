/**
 * Alerts held back while the user is in a vehicle. Passing a saved place on a bus is not a moment
 * anyone can act on; getting off nearby and walking is. Pure, so tests cover every rule.
 */
package com.capstone.snapspot.core

import kotlinx.serialization.Serializable
import com.capstone.snapspot.diagnostics.Trace

/** 10 km/h (2.8 m/s). Walking is about 1.4 m/s, a jog about 2.8; city buses average 5–8 m/s. */
const val VEHICLE_SPEED_MPS = 2.8f

const val RECHECK_DELAY_MS = 3 * 60_000L

/** Counted from the first hold; after this the alert is dropped. */
const val PENDING_MAX_MS = 30 * 60_000L

/** Got off within this distance of the held place or branch: worth an alert. */
const val PENDING_NEAR_M = 1000.0

/** Unknown speed (Wi-Fi or cell fix) counts as walking: one extra alert beats a missed one. */
fun isVehicleSpeed(speed: Float?): Boolean = speed != null && speed >= VEHICLE_SPEED_MPS

/** A position with the speed it was moving at, if known (m/s). */
data class Fix(
    val at: Coords,
    val speed: Float?,
    val timeMs: Long? = null,
    val elapsedMs: Long? = null,
    val accuracyM: Float? = null,
)

@Serializable
data class PendingAlert(
    /** A place id, or a branch region id "b|<brandKey>|<kakaoId>". */
    val regionId: String,
    /**
     * One held alert per group: the place id, or the brand key for coupons. A branch hold that waits for the user to
     * come inside its alert radius ([alertWithinM]) is a group of its own (its region id): another branch of the brand
     * entered later must not take its place, or a user who walks into this branch would be measured against that one.
     */
    val group: String,
    val latitude: Double,
    val longitude: Double,
    /** When it was first held; [PENDING_MAX_MS] runs from here. */
    val since: Long,
    /** Correlation only; old pending.json entries decode without it. */
    val trace: Trace? = null,
    /** The step counter (steps since boot) when the current check window began; null when it could not be read. */
    val stepBase: Long? = null,
    /** When [stepBase] was read (ms). */
    val stepAt: Long? = null,
    /**
     * When this hold's first step check is due (ms): [STEP_CHECK_DELAY_MS] after a slow arrival. Null when no such
     * check is waiting: the hold was made by speed or by the OS state, or the check has been done.
     */
    val stepCheckAt: Long? = null,
    /**
     * Held because the entry came from the wider circle registered to wake the walk tracker ([wakeRadiusM]), with the
     * user still outside the alert radius or with no position to tell ([outsideAlertRadius]): alert only within this
     * distance (the alert radius), and look again until then. Null for a hold by speed or for a step check inside the radius: those alert anywhere within
     * [PENDING_NEAR_M], as before. Old pending.json entries decode without it.
     */
    val alertWithinM: Double? = null,
)

enum class PendingDecision { ALERT, RECHECK, DROP }

/**
 * Whether an entry decided without the walk tracker may have come from the wider circle registered to wake it
 * ([wakeRadiusM]): the alert radius when the event's position is clearly outside it (farther than the radius even after
 * its error radius is taken off) or unknown, so the alert waits for a position inside ([PendingAlert.alertWithinM]);
 * null when the user may be inside, and the entry is decided as before. An unknown position is not taken as inside:
 * the entry alone no longer says the user reached the alert radius, only that they reached the wake circle.
 */
fun outsideAlertRadius(at: Coords?, accuracyM: Float?, target: Coords, alertRadiusM: Double): Double? {
    if (at == null) return alertRadiusM
    val sure = distanceMeters(at, target) - (accuracyM ?: 0f)
    return if (sure > alertRadiusM) alertRadiusM else null
}

/**
 * The held alert for a region entered at `now`: what the geofence worker stores when it holds, and what a shadow
 * hold is made of (`core/motion/ShadowHolds.kt`), so that both are the same thing.
 * `latitude`, `longitude`: where the place or branch is. `steps`: the step counter read at the entry (it starts the
 * step window), or null. `stepCheckInMs`: how long until this hold's first step check, or null when it has none (a
 * hold by speed or by the OS state). `trace`: stored for correlation; the caller passes one without a position.
 * `alertWithinM`: [outsideAlertRadius] of the entry, or null.
 */
fun heldAlert(
    regionId: String, latitude: Double, longitude: Double, now: Long,
    steps: Long?, stepCheckInMs: Long?, trace: Trace?, alertWithinM: Double? = null,
): PendingAlert = PendingAlert(
    regionId = regionId,
    group = if (isBranchRegion(regionId) && alertWithinM == null) brandKeyOfRegion(regionId) else regionId,
    latitude = latitude, longitude = longitude, since = now, trace = trace,
    stepBase = steps, stepAt = if (steps != null) now else null,
    stepCheckAt = stepCheckInMs?.let { now + it },
    alertWithinM = alertWithinM,
)

/** Steps per minute that count as walking. A bus shakes the sensor into a few steps, never this many. */
const val STEP_WALK_PER_MIN = 10f

/**
 * With this many steps a fast fix is not a vehicle. Ordinary walking is already about 100 steps a minute, so this
 * does not tell a runner from a walker: it says "clearly stepping", whatever the speed reads.
 */
const val STEP_RUN_PER_MIN = 100f

/** A slow arrival waits this long before the first step check. */
const val STEP_CHECK_DELAY_MS = 60_000L

/** Shorter windows say too little about steps per minute. */
const val STEP_MIN_WINDOW_MS = 30_000L

/**
 * "Few steps" over a longer window is not trusted. In the background Android stops delivering sensor events about a
 * minute after the app was last active (Android 9+), and the counter then stops for the app. The first step check
 * ([STEP_CHECK_DELAY_MS], even when it runs late) fits; the three-minute rechecks do not.
 */
const val STEP_MAX_WINDOW_MS = 2 * 60_000L

/**
 * Steps per minute between a stored counter reading and a new one, or null when that cannot be told: no reading, a
 * window under [STEP_MIN_WINDOW_MS], or a counter that went down (the phone restarted).
 *
 * The counter only counts while an app keeps it on (`location/Steps.kt`), so it can miss steps but never invents
 * them. A rate of [STEP_WALK_PER_MIN] or more is therefore always real. A lower one ("sitting") is only told when
 * the counter was kept on for the whole window, which must not be longer than [STEP_MAX_WINDOW_MS]; otherwise it is
 * null and the position decides. `countingSince`: since when the phone has counted for the app without a break.
 */
fun stepRate(base: Long?, baseAt: Long?, nowSteps: Long?, now: Long, countingSince: Long?): Float? {
    if (base == null || baseAt == null || nowSteps == null) return null
    val ms = now - baseAt
    if (ms < STEP_MIN_WINDOW_MS || nowSteps < base) return null
    val rate = (nowSteps - base) * 60_000f / ms
    val keptOn = countingSince != null && countingSince <= baseAt && ms <= STEP_MAX_WINDOW_MS
    return if (keptOn || rate >= STEP_WALK_PER_MIN) rate else null
}

/** Steps per minute of a held alert's current window, given a fresh counter reading and since when it has counted. */
fun stepRateOf(p: PendingAlert, nowSteps: Long?, now: Long, countingSince: Long?): Float? =
    stepRate(p.stepBase, p.stepAt, nowSteps, now, countingSince)

/** What the debug screen's step sensor test found: the steps between two readings, or why that cannot be told. */
data class StepProbe(val outcome: String, val steps: Long? = null, val windowMs: Long? = null, val countingMs: Long? = null)

/**
 * Two counter readings, the first at `firstAt` and the second at `now`. "unreadable": a reading is missing.
 * "interrupted": the counter was not kept on from the first reading, or went down. "counted": the difference is the
 * number of steps really taken in between.
 */
fun stepProbe(first: Long?, firstAt: Long, second: Long?, countingSince: Long?, now: Long): StepProbe = when {
    first == null || second == null || countingSince == null -> StepProbe("unreadable")
    countingSince > firstAt || second < first -> StepProbe("interrupted")
    else -> StepProbe("counted", second - first, now - firstAt, now - countingSince)
}

/** A position is only worth asking for when steps are unknown or say the user is walking: sitting needs no GPS. */
fun needsPosition(stepsPerMin: Float?): Boolean = stepsPerMin == null || stepsPerMin >= STEP_WALK_PER_MIN

/** What to do when a geofence is entered. */
enum class EntryAction { ALERT_NOW, HOLD, HOLD_AND_CHECK_STEPS, LEAVE_TO_TRACKER }

/**
 * A fast arrival is a vehicle: hold. A slow or unknown one is walking, unless steps can be counted:
 * then it waits for a step check, because a jam is slow too and only steps tell it from a walk.
 * Without a step reading the speed alone decides, as before.
 *
 * `tracking`: walk tracking is running (core/Tracking.kt), switched on by the user or woken by this very event
 * ([wakesTracker]). It sees steps and speed at every position and alerts by itself, so nothing is decided from this
 * one event, and nothing is held: a hold is looked at again by the speed of one moment, which is how five places
 * were alerted on a real bus standing at a red light (README "걸어서 지나가기 전에 알림", 4차).
 */
fun entryAction(speed: Float?, stepsReadable: Boolean, tracking: Boolean = false): EntryAction = when {
    tracking -> EntryAction.LEAVE_TO_TRACKER
    isVehicleSpeed(speed) -> EntryAction.HOLD
    stepsReadable -> EntryAction.HOLD_AND_CHECK_STEPS
    else -> EntryAction.ALERT_NOW
}

/**
 * `stepsPerMin`: from [stepRate]; null when steps are unknown, then the position decides alone.
 * `tracking`: walk tracking is running and decides by itself ([entryAction]); a hold made before it started waits
 * for it to end.
 */
fun decidePending(
    p: PendingAlert, fix: Fix?, now: Long, stepsPerMin: Float? = null, tracking: Boolean = false,
): PendingDecision {
    if (now - p.since > PENDING_MAX_MS) return PendingDecision.DROP
    if (tracking) return PendingDecision.RECHECK
    // Still sitting: no need for a position at all.
    if (stepsPerMin != null && stepsPerMin < STEP_WALK_PER_MIN) return PendingDecision.RECHECK
    val stepping = stepsPerMin != null && stepsPerMin >= STEP_RUN_PER_MIN
    return decideByPosition(p, fix, stepping)
}

/**
 * The position part of a recheck, shared by every way of telling motion: no fix, or a fast fix of a user who is not
 * clearly on foot, keeps waiting; too far from the held place drops; otherwise alert. A hold from the wider wake
 * circle ([PendingAlert.alertWithinM]) alerts only once the user may be inside the alert radius (the fix's error
 * radius taken off, as [outsideAlertRadius] does), and keeps waiting while still on the way.
 * `onFoot`: motion says the user is clearly stepping, so a fast-looking fix is not a vehicle.
 */
fun decideByPosition(p: PendingAlert, fix: Fix?, onFoot: Boolean): PendingDecision {
    if (fix == null || (isVehicleSpeed(fix.speed) && !onFoot)) return PendingDecision.RECHECK
    val d = distanceMeters(fix.at, Coords(p.latitude, p.longitude))
    if (d > PENDING_NEAR_M) return PendingDecision.DROP
    val within = p.alertWithinM ?: return PendingDecision.ALERT
    return if (d - (fix.accuracyM ?: 0f) <= within) PendingDecision.ALERT else PendingDecision.RECHECK
}

/**
 * Adds `p`, folding it into a held alert of the same group ([PendingAlert.group]): the latest target, the first `since`.
 * A held alert already past [PENDING_MAX_MS] (left behind if a recheck never ran) is replaced, so it
 * cannot hand its old start to a new pass.
 */
fun mergePending(list: List<PendingAlert>, p: PendingAlert): List<PendingAlert> {
    val old = list.firstOrNull { it.group == p.group } ?: return list + p
    if (p.since - old.since > PENDING_MAX_MS) return list.map { if (it.group == p.group) p else it }
    val since = minOf(old.since, p.since)
    // Same hold: the first start, and the step window that is already running. Only when that window's first check is
    // over (or it never had one) and this arrival asks for a check does its own minute start here.
    val merged = if (old.stepCheckAt == null && p.stepCheckAt != null) p.copy(since = since)
    else p.copy(since = since, stepBase = old.stepBase ?: p.stepBase, stepAt = old.stepAt ?: p.stepAt, stepCheckAt = old.stepCheckAt)
    return list.map { if (it.group == p.group) merged else it }
}

/**
 * Whether a held alert can be looked at now. Its first step check waits for its own minute, and after that a step
 * window under [STEP_MIN_WINDOW_MS] says nothing yet. Looking anyway would leave the position to decide alone, which
 * is how a bus passenger held seconds ago got an alert from another hold's check. A hold past its 30 minutes is
 * always looked at, so that it is dropped.
 */
fun readyForRecheck(p: PendingAlert, now: Long): Boolean = when {
    now - p.since > PENDING_MAX_MS -> true
    p.stepCheckAt != null -> now >= p.stepCheckAt
    p.stepAt != null -> now - p.stepAt >= STEP_MIN_WINDOW_MS
    else -> true
}

/**
 * How long until the held alerts are worth looking at again: until the earliest first step check that is still
 * waiting, and at most [RECHECK_DELAY_MS]. Null when nothing is held.
 */
fun nextRecheckDelayMs(held: List<PendingAlert>, now: Long): Long? {
    if (held.isEmpty()) return null
    val firstCheck = held.mapNotNull { it.stepCheckAt }.minOrNull() ?: return RECHECK_DELAY_MS
    return (firstCheck - now).coerceIn(0L, RECHECK_DELAY_MS)
}

/** What a slow arrival does once steps can be counted. */
enum class StepCheckPlan {
    /** No alert could go out anyway: no hold, no check. */
    SKIP,
    /** Hold and keep the app awake for the minute, so the check runs on time with the counter on. */
    HOLD_AWAKE,
}

/**
 * `blocked`: why an alert for this place could not go out right now, or null when it could
 * (`AlertService.blockedReason`). A step check that cannot end in an alert is skipped: it would only put the
 * "checking" notification on the screen for nothing. `evenIfBlocked`: the debug build measures every arrival.
 */
fun stepCheckPlan(blocked: String?, evenIfBlocked: Boolean): StepCheckPlan = when {
    blocked == null -> StepCheckPlan.HOLD_AWAKE
    evenIfBlocked -> StepCheckPlan.HOLD_AWAKE
    else -> StepCheckPlan.SKIP
}

/** A position with the time it was seen (ms), for working out a speed when a fix carried none. */
@Serializable
data class TimedPos(val at: Coords, val timeMs: Long)

/** Positions closer in time than this say little about speed; further apart than the max say nothing about *now*. */
const val AVG_SPEED_MIN_MS = 30_000L
const val AVG_SPEED_MAX_MS = 10 * 60_000L

/** Average speed (m/s) between two positions, or null when they are too close or too far apart in time. */
fun averageSpeed(from: TimedPos, to: TimedPos): Float? {
    val dt = to.timeMs - from.timeMs
    if (dt < AVG_SPEED_MIN_MS || dt > AVG_SPEED_MAX_MS) return null
    return (distanceMeters(from.at, to.at) / (dt / 1000.0)).toFloat()
}

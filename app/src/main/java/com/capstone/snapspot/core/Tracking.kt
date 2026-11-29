/**
 * Walk tracking: while the user walks, the app takes a position every few seconds and measures the distance to the
 * saved places and registered branches itself, instead of waiting for the OS geofence. On a real phone the geofence
 * event came 80 seconds to 10 minutes after the boundary was crossed (README "걸어서 지나가기 전에 알림"), which is
 * after a walker has reached the place. The geofences stay, to wake the tracker and as the fallback without it.
 *
 * Steps and speed arrive all the time while tracking, so walking is told from a vehicle on the spot, without the
 * one-minute step check of an entry (core/Pending.kt). Pure, so tests cover every rule; the Android side is
 * location/WalkTrackingService.kt.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place

/** How often the tracker asks for a position. */
const val TRACK_INTERVAL_MS = 5_000L

/** A fix less exact than this decides nothing: on the phone, ±65 m fixes jumped 200 m within seconds. */
const val TRACK_MAX_ACCURACY_M = 50f

/** A target within this distance keeps an automatic session going. */
const val TRACK_NEAR_M = 600.0

/** An automatic session ends after this long with nothing near, or without a step. */
const val TRACK_IDLE_MS = 5 * 60_000L

/** The longest an automatic session runs, and one the user switched on. */
const val TRACK_AUTO_MAX_MS = 30 * 60_000L
const val TRACK_MANUAL_MAX_MS = 2 * 60 * 60_000L

/**
 * Steps are counted over the last minute, as the step check of an entry does (10 steps in a minute is walking; a
 * shorter stretch would take a jammed bus shaking the sensor five times for a walker). While a session is younger
 * than that, over what there is, from [STEP_MIN_WINDOW_MS] on.
 */
const val TRACK_STEP_WINDOW_MS = 60_000L

/** Step readings older than this are dropped. */
const val TRACK_STEP_KEEP_MS = 90_000L

/** Something the tracker watches: a saved place (its id) or a registered branch (its region id). */
data class TrackTarget(val id: String, val at: Coords, val radiusM: Double)

/**
 * What to watch: the saved places that have not ended, with their own radius, and the branches of the registered
 * window (`branches`: region id → position). The caller leaves out what the user muted. Nothing is registered with
 * the OS for these, so the window's limit is not touched.
 */
fun trackTargets(places: List<Place>, branches: Map<String, Coords>, now: Long): List<TrackTarget> =
    places.filterNot { placeEnded(it, now) }.map { TrackTarget(it.id, Coords(it.latitude, it.longitude), it.radius.toDouble()) } +
        branches.map { (id, at) -> TrackTarget(id, at, BRANCH_RADIUS_M) }

/** The step counter (steps since boot) as it read at `atMs`. */
data class StepSample(val atMs: Long, val count: Long)

/**
 * Steps per minute over the last [TRACK_STEP_WINDOW_MS] before the newest sample (or as much of it as the samples
 * cover), by the rules of [stepRate]: null when that is under [STEP_MIN_WINDOW_MS], the counter went down, or a low
 * rate comes from a counter that was not kept on for the whole stretch (`countingSinceMs`).
 */
fun recentStepRate(samples: List<StepSample>, countingSinceMs: Long?): Float? {
    val last = samples.lastOrNull() ?: return null
    val base = samples.first { last.atMs - it.atMs <= TRACK_STEP_WINDOW_MS }
    return stepRate(base.count, base.atMs, last.count, last.atMs, countingSinceMs)
}

enum class TrackMotion { WALKING, VEHICLE, WAITING }

/**
 * The same rules as an entry and its recheck (core/Pending.kt), decided at once. `speed`: the fix's own (m/s) or null.
 * `stepsReadable`: the phone gives step readings. `stepsPerMin`: [recentStepRate], null while it cannot be told yet.
 *
 * Without step readings the speed decides alone, and an unknown speed counts as walking. With them: clearly stepping
 * is walking whatever the speed reads; a vehicle's speed is a vehicle; walking steps are walking; and slow without
 * steps is someone standing or a traffic jam, which waits until steps come.
 */
fun trackMotion(speed: Float?, stepsReadable: Boolean, stepsPerMin: Float?): TrackMotion = when {
    !stepsReadable -> if (isVehicleSpeed(speed)) TrackMotion.VEHICLE else TrackMotion.WALKING
    stepsPerMin != null && stepsPerMin >= STEP_RUN_PER_MIN -> TrackMotion.WALKING
    isVehicleSpeed(speed) -> TrackMotion.VEHICLE
    stepsPerMin != null && stepsPerMin >= STEP_WALK_PER_MIN -> TrackMotion.WALKING
    else -> TrackMotion.WAITING
}

/** A fix exact enough to measure distances with; one that states no accuracy is taken as it is. */
fun trackable(fix: Fix): Boolean = fix.accuracyM?.let { it <= TRACK_MAX_ACCURACY_M } ?: true

/** The targets `fix` is inside of, nearest first. */
fun insideTargets(fix: Fix, targets: List<TrackTarget>): List<TrackTarget> =
    targets.map { it to distanceMeters(fix.at, it.at) }.filter { (t, d) -> d <= t.radiusM }.sortedBy { it.second }.map { it.first }

/**
 * What one position means for the session. `entered`: targets the user is inside of for the first time in this
 * session (the moment the boundary was crossed, for the diagnostic record). `alert`: targets inside whose alert
 * should be tried now. `vehicle`: targets passed in a vehicle, named once each. `nearestM`: to the nearest target.
 */
data class TrackTick(
    val motion: TrackMotion,
    val stepsPerMin: Float?,
    val entered: List<TrackTarget>,
    val alert: List<TrackTarget>,
    val vehicle: List<TrackTarget>,
    val nearestM: Double?,
)

/**
 * One run of the tracker, from its start to its stop. Keeps what has been seen and settled, the recent step
 * readings, and when a target was last near and a step last taken. `manual`: the user switched it on; then only
 * the time limit ends it. Not thread-safe: the service feeds it one position at a time.
 */
class TrackSession(private val startedAt: Long, private val manual: Boolean) {
    private val seen = HashSet<String>()
    private val settled = HashSet<String>()
    private val vehicleNoted = HashSet<String>()
    private val samples = ArrayDeque<StepSample>()
    private var lastNearAt = startedAt
    private var lastStepAt = startedAt
    private var stepsReadable = false

    /** Positions taken so far, for the diagnostic record. */
    var fixes = 0
        private set

    /**
     * `stepCount`, `countingSinceMs`: the step counter read just now and since when it has counted without a break
     * (location/Steps.kt), or null when it cannot be read; then the step rate is unknown for this position. A fix that
     * is not [trackable] still feeds the steps, but enters and alerts nothing.
     */
    fun onFix(fix: Fix, stepCount: Long?, countingSinceMs: Long?, targets: List<TrackTarget>, now: Long): TrackTick {
        fixes++
        if (stepCount != null) {
            val before = samples.lastOrNull()
            // A counter that went down restarted with the phone: what came before says nothing about it.
            if (before != null && stepCount < before.count) samples.clear()
            if (before != null && stepCount > before.count) lastStepAt = now
            samples.addLast(StepSample(now, stepCount))
        }
        while (samples.isNotEmpty() && now - samples.first().atMs > TRACK_STEP_KEEP_MS) samples.removeFirst()
        stepsReadable = samples.isNotEmpty()
        // A read that failed says nothing about the steps now: the rate of the last good readings is not carried over,
        // or someone who walked and then stood still would count as walking for as long as the readings fail.
        val rate = if (stepCount != null) recentStepRate(samples, countingSinceMs) else null
        val motion = trackMotion(fix.speed, stepsReadable, stepsPerMin = rate)
        if (!trackable(fix)) return TrackTick(motion, rate, emptyList(), emptyList(), emptyList(), null)

        val nearest = targets.minOfOrNull { distanceMeters(fix.at, it.at) }
        if (nearest != null && nearest <= TRACK_NEAR_M) lastNearAt = now
        val inside = insideTargets(fix, targets)
        val entered = inside.filter { seen.add(it.id) }
        val open = inside.filter { it.id !in settled }
        return TrackTick(
            motion, rate, entered,
            alert = if (motion == TrackMotion.WALKING) open else emptyList(),
            vehicle = if (motion == TrackMotion.VEHICLE) open.filter { vehicleNoted.add(it.id) } else emptyList(),
            nearestM = nearest,
        )
    }

    /** No more alerts for this target in this session: it was sent, or cannot be for a reason that will not pass soon. */
    fun settle(id: String) {
        settled += id
    }

    /**
     * Why the session ends now ("max_time", "nothing_near", "no_steps"), or null while it goes on. One the user
     * switched on runs until its time limit; an automatic one also ends when nothing is near or nobody is walking
     * (on a phone that gives no step readings, only the first of the two).
     */
    fun stopReason(now: Long): String? = when {
        now - startedAt >= (if (manual) TRACK_MANUAL_MAX_MS else TRACK_AUTO_MAX_MS) -> "max_time"
        manual -> null
        now - lastNearAt >= TRACK_IDLE_MS -> "nothing_near"
        stepsReadable && now - lastStepAt >= TRACK_IDLE_MS -> "no_steps"
        else -> null
    }
}

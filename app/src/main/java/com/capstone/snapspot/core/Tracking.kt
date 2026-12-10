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

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place

/** How often the tracker asks for a position. */
const val TRACK_INTERVAL_MS = 5_000L

/** A fix less exact than this decides nothing: on the phone, ±65 m fixes jumped 200 m within seconds. */
const val TRACK_MAX_ACCURACY_M = 50f

/** A target within this distance keeps an automatic session going; one registered wider, within that ([trackNearM]). */
const val TRACK_NEAR_M = 600.0

/**
 * How near `t` keeps an automatic session going: [TRACK_NEAR_M], or the circle registered for it when that is wider
 * ([wakeRadiusM], a place with a 500 m radius). A session woken at the edge of that circle must not end there.
 */
fun trackNearM(t: TrackTarget): Double = maxOf(TRACK_NEAR_M, wakeRadiusM(t.radiusM))

/** An automatic session ends after this long with nothing near, or without a step or a ride. */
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

/**
 * The speed is also worked out from how far the positions moved, over the last minute like the steps: a fix often
 * carries no speed of its own (on the phone, 4 of 137 geofence positions did), and without one a bus shaking the
 * step counter reads as a walker. From [AVG_SPEED_MIN_MS] of positions on.
 */
const val TRACK_SPEED_WINDOW_MS = 60_000L

/**
 * A fix that carries no speed was not taken by GPS but from Wi-Fi or cell towers. On the phone two such fixes read
 * 650 m from where the user was, each claiming to be good to 20 m, and the tracker entered the shops there. While
 * walking outdoors nearly every fix carries a speed (210 of 211), so once a session has had one, a fix without is
 * not measured with. Before that, a session waits this long for GPS to come up; a phone that never gives a speed is
 * measured with after it, as before.
 */
const val TRACK_GPS_WAIT_MS = 60_000L

/**
 * Something the tracker watches: a saved place (its id) or a registered branch (its region id). `resting`: a place
 * alerted within its cooldown, or a branch whose brand was alerted within its own or has no gifticon left to use. It
 * is still watched (and named once in the record when walked into), but it cannot alert, so it neither wakes the
 * tracker nor keeps an automatic session going.
 */
data class TrackTarget(val id: String, val at: Coords, val radiusM: Double, val resting: Boolean = false)

/**
 * What to watch: the saved places that have not ended, with their own radius, and the branches of the registered
 * window (`branches`: region id → position). The caller leaves out what the user muted. Nothing is registered with
 * the OS for these, so the window's limit is not touched. `coupons`: the gifticons, to tell which branches can alert
 * (the same two questions `AlertService.onBranchEnter` asks first).
 */
fun trackTargets(places: List<Place>, branches: Map<String, Coords>, coupons: List<Coupon>, now: Long): List<TrackTarget> =
    places.filterNot { placeEnded(it, now) }.map {
        val resting = it.lastNotifiedAt?.let { last -> now - last < PLACE_COOLDOWN_MS } ?: false
        TrackTarget(it.id, Coords(it.latitude, it.longitude), it.radius.toDouble(), resting)
    } + branches.map { (id, at) ->
        val key = brandKeyOfRegion(id)
        TrackTarget(id, at, BRANCH_RADIUS_M, resting = couponsForBrand(coupons, key, now).isEmpty() || brandCoolingDown(coupons, key, now))
    }

/**
 * Whether a geofence event wakes the tracker: the user came inside the circle registered for a saved place or a branch
 * (its alert radius and [WAKE_MARGIN_M] more; not the refresh region, which only says "moved a kilometre"), and alerts
 * are not resting. The OS event itself came 80
 * seconds to 10 minutes late on a real phone, so it is used for this and nothing else: from here the tracker measures
 * and decides, and ends by itself ([TrackSession.stopReason]).
 *
 * `targets`: what the tracker would watch ([trackTargets]). Only a place or branch that can still alert wakes it:
 * opening the app registers the geofences again and repeats the entry of every radius the user already sits in,
 * places alerted an hour ago included, and those are nothing to track for. (On the phone a place not yet alerted
 * 598 m away would otherwise have switched the tracker on at every opening of the app.) An empty list is known too
 * (the stored places and window are read when the app starts): everything entered is muted or has ended. Only null,
 * a caller that cannot tell, wakes it; it ends by itself.
 */
fun wakesTracker(enter: Boolean, regionIds: List<String>, pausedUntil: Long?, now: Long, targets: List<TrackTarget>? = null): Boolean {
    val entered = regionIds.filter { it != REFRESH_ID }
    if (!enter || entered.isEmpty() || alertsPaused(pausedUntil, now)) return false
    if (targets == null) return true
    return targets.any { it.id in entered && !it.resting }
}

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

/** A position the tracker measured with: when (ms, a clock that only runs forward), where, and its error radius (m). */
data class TrackPos(val atMs: Long, val at: Coords, val accuracyM: Float)

/**
 * The speed (m/s) the positions show over the last [TRACK_SPEED_WINDOW_MS] before the newest one: the straight
 * distance between the oldest of them and the newest, over the time between. Null under [AVG_SPEED_MIN_MS] of them.
 *
 * It is the speed the user moved at *at least*: both error radii are taken off the distance first. So rough positions
 * can hide a slow vehicle, but cannot make a walker look like one, and a walker's alert never waits for this.
 */
fun movedSpeed(samples: List<TrackPos>): Float? {
    val last = samples.lastOrNull() ?: return null
    val base = samples.first { last.atMs - it.atMs <= TRACK_SPEED_WINDOW_MS }
    val dt = last.atMs - base.atMs
    if (dt < AVG_SPEED_MIN_MS) return null
    val sure = (distanceMeters(base.at, last.at) - base.accuracyM - last.accuracyM).coerceAtLeast(0.0)
    return (sure / (dt / 1000.0)).toFloat()
}

enum class TrackMotion { WALKING, VEHICLE, WAITING }

/**
 * The same rules as an entry and its recheck (core/Pending.kt), decided at once. `speed` (m/s): the faster of the
 * fix's own and [movedSpeed], or null when neither is known.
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
 * should be tried now. `vehicle`: targets passed in a vehicle, named once each. `nearestM`: to the nearest target,
 * resting or settled ones included.
 * `movedMps`: [movedSpeed] at this position, for the diagnostic record.
 * `located`: the position was measured with. `next`, `nextM`: the nearest target that can still alert (not resting,
 * not settled) and how far it is, for the notification that stays up ([trackStatus]).
 */
data class TrackTick(
    val motion: TrackMotion,
    val stepsPerMin: Float?,
    val movedMps: Float?,
    val entered: List<TrackTarget>,
    val alert: List<TrackTarget>,
    val vehicle: List<TrackTarget>,
    val nearestM: Double?,
    val located: Boolean = false,
    val next: TrackTarget? = null,
    val nextM: Double? = null,
)

/** What the notification that stays up while tracking says: its title and the line under it. */
data class TrackStatus(val title: String, val text: String)

/** "120m" to the nearest ten metres, "1.2km" from a kilometre on. */
fun trackDistanceText(meters: Double): String {
    val tens = (Math.round(meters / 10) * 10).coerceAtLeast(10)
    return if (tens >= 1000) String.format(java.util.Locale.US, "%.1fkm", meters / 1000) else "${tens}m"
}

/**
 * Android makes the tracker keep a notification up for as long as it follows the position, so it says something worth
 * a glance: how far the next saved place that can still alert is. `located`: the last position was measured with.
 * `nextName`, `nextM`: that place and the distance ([TrackTick.next]); null when nothing can alert. `manual`: the user
 * switched tracking on, otherwise a geofence event woke it. "걷기 모드" is named only when the user switched it on: one
 * who never touched the setting does not know the word, so a woken run says what is near instead.
 */
fun trackStatus(located: Boolean, nextName: String?, nextM: Double?, motion: TrackMotion?, manual: Boolean): TrackStatus = when {
    !located -> TrackStatus(if (manual) "걷기 모드가 켜져 있어요" else "근처에 저장한 장소가 있어요", "위치를 확인하고 있어요.")
    nextName == null || nextM == null ->
        if (manual) TrackStatus("걷기 모드가 켜져 있어요", "근처에 저장한 곳이 없어요.")
        else TrackStatus("근처에 알릴 장소가 없어요", "알림을 곧 종료할게요.")
    else -> TrackStatus(
        "${nextName}까지 ${trackDistanceText(nextM)}",
        when {
            motion == TrackMotion.VEHICLE -> "차량으로 이동 중이에요."
            manual -> "걷다가 가까워지면 알려 드려요."
            else -> "근처에 저장한 장소가 있어요."
        },
    )
}

/**
 * One run of the tracker, from its start to its stop. Keeps what has been seen and settled, the recent step
 * readings, and when a target was last near, a step last taken and a vehicle last moving. `manual`: the user switched
 * it on; then only the time limit ends it. Not thread-safe: the service feeds it one position at a time.
 *
 * `alertWhileRiding`: the user's setting, asked at every position. The app cannot tell every way of moving apart (a
 * bicycle reads as a vehicle, a car at a light as someone standing), so the user may switch the telling off: then a
 * target alerts as soon as the user is inside its radius, riding, standing or walking. Nothing else changes: where
 * the radius is, which positions are measured with, and when the session ends. Off, everything is as without it.
 */
class TrackSession(
    private val startedAt: Long,
    private val manual: Boolean,
    private val alertWhileRiding: () -> Boolean = { false },
) {
    private val seen = HashSet<String>()
    private val settled = HashSet<String>()
    private val vehicleNoted = HashSet<String>()
    private val samples = ArrayDeque<StepSample>()
    private val positions = ArrayDeque<TrackPos>()

    /** This session has had a fix that carries a speed (one from GPS, [TRACK_GPS_WAIT_MS]). */
    private var gpsSeen = false
    private var lastNearAt = startedAt
    private var lastStepAt = startedAt

    /**
     * The last measured fix that read a vehicle. A ride takes no steps but is not standing still: ended on the bus, a
     * session would not see the places passed on it once the user gets off inside their radius, and no entry would
     * come again for them.
     */
    private var lastRideAt = startedAt
    private var stepsReadable = false

    /** Positions taken so far, and how many of them carried a speed of their own, for the diagnostic record. */
    var fixes = 0
        private set
    var fixesWithSpeed = 0
        private set

    /**
     * `stepCount`, `countingSinceMs`: the step counter read just now and since when it has counted without a break
     * (location/Steps.kt), or null when it cannot be read; then the step rate is unknown for this position. A fix that
     * is not [trackable], or carries no speed where one is expected ([TRACK_GPS_WAIT_MS]), still feeds the steps, but
     * enters and alerts nothing.
     */
    fun onFix(fix: Fix, stepCount: Long?, countingSinceMs: Long?, targets: List<TrackTarget>, now: Long): TrackTick {
        fixes++
        if (fix.speed != null) fixesWithSpeed++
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
        // The first GPS fix: the positions kept before it (Wi-Fi or cell, possibly hundreds of metres off) are dropped.
        if (trackable(fix) && fix.speed != null && !gpsSeen) {
            gpsSeen = true
            positions.clear()
        }
        // A fix too rough to measure with says nothing about how far the user moved either, nor one without a speed
        // once GPS has been seen ([TRACK_GPS_WAIT_MS]).
        val located = trackable(fix) && (fix.speed != null || !gpsSeen)
        val moved = if (located) moved(fix, now) else null
        // Either speed says "vehicle": the fix's own reads 0 while a bus waits at a light.
        val motion = trackMotion(listOfNotNull(fix.speed, moved).maxOrNull(), stepsReadable, stepsPerMin = rate)
        // Nothing is entered or alerted from a fix that is not measured with, or without a speed while GPS may still come.
        if (!located || (fix.speed == null && now - startedAt < TRACK_GPS_WAIT_MS)) {
            return TrackTick(motion, rate, moved, emptyList(), emptyList(), emptyList(), null)
        }
        if (motion == TrackMotion.VEHICLE) lastRideAt = now

        val nearest = targets.minOfOrNull { distanceMeters(fix.at, it.at) }
        // Only what can still alert keeps an automatic session going: not a place in its cooldown, not one settled here.
        if (targets.any { !it.resting && it.id !in settled && distanceMeters(fix.at, it.at) <= trackNearM(it) }) lastNearAt = now
        val inside = insideTargets(fix, targets)
        val entered = inside.filter { seen.add(it.id) }
        val open = inside.filter { it.id !in settled }
        val next = targets.filter { !it.resting && it.id !in settled }.map { it to distanceMeters(fix.at, it.at) }.minByOrNull { it.second }
        // Switched on by the user, the motion no longer decides: inside the radius is enough, and nothing is passed over.
        val anyMotion = alertWhileRiding()
        return TrackTick(
            motion, rate, moved, entered,
            alert = if (motion == TrackMotion.WALKING || anyMotion) open else emptyList(),
            vehicle = if (motion == TrackMotion.VEHICLE && !anyMotion) open.filter { vehicleNoted.add(it.id) } else emptyList(),
            nearestM = nearest, located = true, next = next?.first, nextM = next?.second,
        )
    }

    /** Keeps `fix` with the positions of the last [TRACK_SPEED_WINDOW_MS] and gives their [movedSpeed]. */
    private fun moved(fix: Fix, now: Long): Float? {
        // The fix's own clock where it has one (a position can reach the app seconds after it was taken).
        val at = fix.elapsedMs ?: now
        val last = positions.lastOrNull()
        // The same fix handed over twice adds nothing.
        if (last != null && at == last.atMs) return movedSpeed(positions)
        // Out of order, or on another clock than the last one: what is kept cannot be compared with it.
        if (last != null && (at < last.atMs || at - last.atMs > TRACK_SPEED_WINDOW_MS)) positions.clear()
        positions.addLast(TrackPos(at, fix.at, fix.accuracyM ?: 0f))
        while (at - positions.first().atMs > TRACK_SPEED_WINDOW_MS) positions.removeFirst()
        return movedSpeed(positions)
    }

    /** No more alerts for this target in this session: it was sent, or cannot be for a reason that will not pass soon. */
    fun settle(id: String) {
        settled += id
    }

    /**
     * Why the session ends now ("max_time", "nothing_near", "no_steps"), or null while it goes on. One the user
     * switched on runs until its time limit; an automatic one also ends when nothing that can still alert is near, or
     * nobody is walking or riding (on a phone that gives no step readings, only the first of the two).
     */
    fun stopReason(now: Long): String? = when {
        now - startedAt >= (if (manual) TRACK_MANUAL_MAX_MS else TRACK_AUTO_MAX_MS) -> "max_time"
        manual -> null
        now - lastNearAt >= TRACK_IDLE_MS -> "nothing_near"
        stepsReadable && now - maxOf(lastStepAt, lastRideAt) >= TRACK_IDLE_MS -> "no_steps"
        else -> null
    }
}

/**
 * How often alerts may reach the user (docs/feedback/수정사항.pdf, 알림 피로도). Pure, so tests cover every rule.
 * Walking through a neighborhood should cost one alert, not one per brand, and a busy day a few, not dozens.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.diagnostics.LimitEvidence
import kotlinx.serialization.Serializable

/** Within this distance of the last alert's position, and within the region time, it is the same region. */
const val REGION_RADIUS_M = 1000.0

/** The default region time (18 hours). The user can pick another one: [REGION_HOURS_MIN]..[REGION_HOURS_MAX]. */
const val REGION_LIMIT_MS = 18 * 60 * 60 * 1000L
const val REGION_HOURS_DEFAULT = 18

/**
 * Shortest region time worth offering: with the default gap, two alerts of one kind are at least
 * [MIN_ALERT_GAP_MS] (3 hours) apart anyway. A user who picks a longer gap hides the region limit behind the gap,
 * which does no harm. Longest: the alert log only keeps [DAILY_WINDOW_MS] (24 hours), so a longer time could not be honored.
 */
const val REGION_HOURS_MIN = 3
const val REGION_HOURS_MAX = 24

/** The user's region time in hours, kept inside [REGION_HOURS_MIN]..[REGION_HOURS_MAX]. */
fun clampRegionHours(hours: Int): Int = hours.coerceIn(REGION_HOURS_MIN, REGION_HOURS_MAX)

fun regionLimitMs(hours: Int): Long = clampRegionHours(hours) * 60 * 60 * 1000L

/**
 * The default for at most this many alerts in any [DAILY_WINDOW_MS], counted per kind (coupon alerts and place
 * alerts each get this many). The user can pick another one: [DAILY_CAP_MIN]..[DAILY_CAP_MAX]. With the gap
 * below, a kind sends at most min(cap, ceil(24 h / gap)) alerts a day: the cap is what stops a busy day only with
 * a short gap, and with a long gap ([GAP_HOURS_MAX]) the gap does.
 */
const val DAILY_ALERT_CAP = 3
const val DAILY_CAP_MIN = 1
const val DAILY_CAP_MAX = 8
const val DAILY_WINDOW_MS = 24 * 60 * 60 * 1000L

/** The user's daily cap, kept inside [DAILY_CAP_MIN]..[DAILY_CAP_MAX]. */
fun clampDailyCap(cap: Int): Int = cap.coerceIn(DAILY_CAP_MIN, DAILY_CAP_MAX)

/**
 * The default gap between two alerts of one kind, wherever they are (3 hours). The user can pick another one:
 * [GAP_HOURS_MIN]..[GAP_HOURS_MAX]. The longest is well inside [DAILY_WINDOW_MS], which is all the alert log keeps.
 */
const val MIN_ALERT_GAP_MS = 3 * 60 * 60 * 1000L
const val GAP_HOURS_DEFAULT = 3
const val GAP_HOURS_MIN = 1
const val GAP_HOURS_MAX = 6

/** The user's gap in hours, kept inside [GAP_HOURS_MIN]..[GAP_HOURS_MAX]. */
fun clampGapHours(hours: Int): Int = hours.coerceIn(GAP_HOURS_MIN, GAP_HOURS_MAX)

fun minGapMs(hours: Int): Long = clampGapHours(hours) * 60 * 60 * 1000L

/**
 * Alerts that hold an item ending within [URGENT_DAYS] days may go out this many more times per
 * [DAILY_WINDOW_MS] once the normal limits above stop them. They do not use up the normal limits.
 */
const val URGENT_EXTRA_PER_DAY = 3

/**
 * An alert that was really posted. No position when the event carried none. `urgent`: it went out on the
 * extra allowance for urgent items. `place`: it was a place alert (a place, a neighborhood of places, or
 * a digest of places only); the rest are coupon alerts. Each kind is counted against its own limits, so a
 * place alert never holds back a coupon alert nearby (and the other way round). Older records without
 * these fields read as normal coupon alerts.
 */
@Serializable
data class AlertRecord(
    val at: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val urgent: Boolean = false,
    val place: Boolean = false,
) {
    val position: Coords? get() = if (latitude != null && longitude != null) Coords(latitude, longitude) else null
}

/** Records still needed for the rules; older ones can go. */
fun pruneAlertLog(log: List<AlertRecord>, now: Long): List<AlertRecord> = log.filter { now - it.at < DAILY_WINDOW_MS }

/** The latest alert still counting for this region (within `regionLimitMs`), or null when the region is quiet. */
fun lastRegionAlert(log: List<AlertRecord>, here: Coords?, now: Long, regionLimitMs: Long = REGION_LIMIT_MS): Long? {
    if (here == null) return null
    return log.filter { r ->
        now - r.at < regionLimitMs && r.position?.let { distanceMeters(it, here) <= REGION_RADIUS_M } == true
    }.maxOfOrNull { it.at }
}

/**
 * The normal limits: `"daily_cap"`, `"min_gap"` or `"region_limit"`, or null when an alert may go out.
 * Only alerts of the same kind count (`place` = a place alert, else a coupon alert), and alerts that used
 * the urgent allowance are not counted. An item saved after the region's last alert (`itemCreatedAt`)
 * passes the region rule only, since the user has not heard of it yet. `regionLimitMs` is how long a region
 * stays quiet (the user's setting, [REGION_LIMIT_MS] by default). `dailyCap` and `minGapMs` are the user's
 * daily cap and gap ([DAILY_ALERT_CAP] and [MIN_ALERT_GAP_MS] by default); both apply to each kind on its own.
 */
fun normalLimitReason(
    log: List<AlertRecord>, here: Coords?, now: Long, itemCreatedAt: List<Long>, place: Boolean = false,
    regionLimitMs: Long = REGION_LIMIT_MS, dailyCap: Int = DAILY_ALERT_CAP, minGapMs: Long = MIN_ALERT_GAP_MS,
): String? {
    val normal = log.filter { !it.urgent && it.place == place }
    if (normal.count { now - it.at < DAILY_WINDOW_MS } >= dailyCap) return "daily_cap"
    val last = normal.maxOfOrNull { it.at }
    if (last != null && now - last < minGapMs) return "min_gap"
    val regionLast = lastRegionAlert(normal, here, now, regionLimitMs) ?: return null
    if (itemCreatedAt.any { it > regionLast }) return null
    return "region_limit"
}

/** How many alerts went out on the urgent allowance in the last [DAILY_WINDOW_MS], of either kind. */
fun urgentAlertsInLastDay(log: List<AlertRecord>, now: Long): Int = log.count { it.urgent && now - it.at < DAILY_WINDOW_MS }

/**
 * Why an alert must not go out now, or null when it may. The normal limits come first. An alert that holds
 * an `urgent` item (a coupon or a place ending within [URGENT_DAYS] days) that they stop may still go out
 * on the urgent allowance, up to [URGENT_EXTRA_PER_DAY] per day; after that the reason is `"urgent_cap"`.
 * A skipped alert is dropped, never queued.
 */
fun limitReason(
    log: List<AlertRecord>, here: Coords?, now: Long, urgent: Boolean, itemCreatedAt: List<Long>, place: Boolean = false,
    regionLimitMs: Long = REGION_LIMIT_MS, dailyCap: Int = DAILY_ALERT_CAP, minGapMs: Long = MIN_ALERT_GAP_MS,
): String? {
    val normal = normalLimitReason(log, here, now, itemCreatedAt, place, regionLimitMs, dailyCap, minGapMs) ?: return null
    if (!urgent) return normal
    return if (urgentAlertsInLastDay(log, now) < URGENT_EXTRA_PER_DAY) null else "urgent_cap"
}

/**
 * What the limits saw, for the developer diagnostics (docs/alerts/알림-한도-측정.md). Counts the same records the
 * normal limits count: alerts of this `place` kind that did not use the urgent allowance.
 */
fun limitEvidence(
    log: List<AlertRecord>, here: Coords?, now: Long, place: Boolean, urgent: Boolean, coupons: Int, places: Int,
    regionLimitMs: Long = REGION_LIMIT_MS, dailyCap: Int = DAILY_ALERT_CAP, minGapMs: Long = MIN_ALERT_GAP_MS,
): LimitEvidence {
    val normal = log.filter { !it.urgent && it.place == place }
    val last = normal.maxOfOrNull { it.at }
    val nearest = if (here == null) null else normal
        .filter { now - it.at < regionLimitMs }
        .mapNotNull { r -> r.position?.let { distanceMeters(it, here) } }
        .minOrNull()
    return LimitEvidence(
        kind = if (place) "place" else "coupon",
        urgent = urgent,
        normalToday = normal.count { now - it.at < DAILY_WINDOW_MS },
        urgentToday = urgentAlertsInLastDay(log, now),
        sinceLastMin = last?.let { ((now - it) / 60_000L).toInt() },
        nearestM = nearest?.toInt(),
        coupons = coupons,
        places = places,
        regionLimitHours = (regionLimitMs / (60 * 60 * 1000L)).toInt(),
        dailyCap = dailyCap,
        minGapHours = (minGapMs / (60 * 60 * 1000L)).toInt(),
    )
}

/** True when this alert goes out only because of the urgent allowance, so its record must say `urgent`. */
fun usesUrgentQuota(
    log: List<AlertRecord>, here: Coords?, now: Long, urgent: Boolean, itemCreatedAt: List<Long>, place: Boolean = false,
    regionLimitMs: Long = REGION_LIMIT_MS, dailyCap: Int = DAILY_ALERT_CAP, minGapMs: Long = MIN_ALERT_GAP_MS,
): Boolean = urgent && normalLimitReason(log, here, now, itemCreatedAt, place, regionLimitMs, dailyCap, minGapMs) != null

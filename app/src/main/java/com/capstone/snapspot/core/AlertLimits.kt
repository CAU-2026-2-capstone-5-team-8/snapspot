/**
 * How often alerts may reach the user (docs/수정사항.pdf, 알림 피로도). Pure, so tests cover every rule.
 * Walking through a neighborhood should cost one alert, not one per brand, and a busy day a few, not dozens.
 */
package com.capstone.snapspot.core

import kotlinx.serialization.Serializable

/** Within this distance of the last alert's position, and within [REGION_LIMIT_MS], it is the same region. */
const val REGION_RADIUS_M = 1000.0
const val REGION_LIMIT_MS = 18 * 60 * 60 * 1000L

/** At most this many alerts in any [DAILY_WINDOW_MS]. */
const val DAILY_ALERT_CAP = 3
const val DAILY_WINDOW_MS = 24 * 60 * 60 * 1000L

/** Between two alerts, wherever they are. */
const val MIN_ALERT_GAP_MS = 3 * 60 * 60 * 1000L

/** An alert that was really posted. No position when the event carried none. */
@Serializable
data class AlertRecord(val at: Long, val latitude: Double? = null, val longitude: Double? = null) {
    val position: Coords? get() = if (latitude != null && longitude != null) Coords(latitude, longitude) else null
}

/** Records still needed for the rules; older ones can go. */
fun pruneAlertLog(log: List<AlertRecord>, now: Long): List<AlertRecord> = log.filter { now - it.at < DAILY_WINDOW_MS }

/** The latest alert still counting for this region, or null when the region is quiet. */
fun lastRegionAlert(log: List<AlertRecord>, here: Coords?, now: Long): Long? {
    if (here == null) return null
    return log.filter { r ->
        now - r.at < REGION_LIMIT_MS && r.position?.let { distanceMeters(it, here) <= REGION_RADIUS_M } == true
    }.maxOfOrNull { it.at }
}

/**
 * Why an alert must not go out now, or null when it may: `"daily_cap"`, `"min_gap"` or `"region_limit"`.
 * `urgent` (a coupon or a place ends within [URGENT_DAYS] days) passes all three. An item saved after the region's
 * last alert (`itemCreatedAt`) passes the region rule only, since the user has not heard of it yet.
 * A skipped alert is dropped, never queued.
 */
fun limitReason(log: List<AlertRecord>, here: Coords?, now: Long, urgent: Boolean, itemCreatedAt: List<Long>): String? {
    if (urgent) return null
    if (log.count { now - it.at < DAILY_WINDOW_MS } >= DAILY_ALERT_CAP) return "daily_cap"
    val last = log.maxOfOrNull { it.at }
    if (last != null && now - last < MIN_ALERT_GAP_MS) return "min_gap"
    val regionLast = lastRegionAlert(log, here, now) ?: return null
    if (itemCreatedAt.any { it > regionLast }) return null
    return "region_limit"
}

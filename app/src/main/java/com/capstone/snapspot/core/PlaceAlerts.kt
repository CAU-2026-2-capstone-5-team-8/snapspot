/**
 * A saved place's alert. Each place speaks for itself when the user walks past it (the team's decision of
 * 2026-11-29: one alert for a whole neighborhood hid most of the saved places). Only places right next to each
 * other, the same building or the next door, are told of in one alert: they would ring within seconds of each
 * other anyway. Pure, so tests cover every rule.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place

/**
 * Places this close to the entered one go out in its alert. Measured between the saved coordinates, so the phone's
 * accuracy does not matter. Of 2,691 pairs of shops Kakao lists at one street address, 39% lie within 10 m of each
 * other, 74% within 30 m and 86% within 50 m, while the next building is 41 m away at the median: 30 m takes most of
 * one building and rarely the one next to it.
 */
const val SAME_SPOT_M = 30.0

/**
 * The places one alert for `entered` tells of: `entered` first, then the others within [SAME_SPOT_M] of it, nearest
 * first. Not chained: a street of shops 25 m apart is not one spot. Ended places never join; ones alerted within
 * their cooldown do not either, unless `withCooledDown` (a preview). The caller leaves out what the user muted.
 */
fun sameSpotOf(places: List<Place>, entered: Place, now: Long, withCooledDown: Boolean = false): List<Place> {
    val at = Coords(entered.latitude, entered.longitude)
    val near = places
        .filter { it.id != entered.id && distanceMeters(at, Coords(it.latitude, it.longitude)) <= SAME_SPOT_M }
        .filter { if (withCooledDown) !placeEnded(it, now) else suppressReason(it, now) == null }
        .sortedBy { distanceMeters(at, Coords(it.latitude, it.longitude)) }
    return listOf(entered) + near
}

/**
 * The alert for several places at one spot, `spot` as [sameSpotOf] gives it: how many there are, then the names.
 * Places ending within [URGENT_DAYS] days come first with their deadline, and the title says so.
 */
fun spotAlertText(spot: List<Place>, now: Long = System.currentTimeMillis()): Pair<String, String> {
    val (urgent, others) = spot.partition { isPlaceUrgent(it, now) }
    val ordered = urgent.sortedBy { placeDaysLeft(it, now) ?: Int.MAX_VALUE } + others
    val body = ordered.take(SPOT_NAMES).joinToString(", ") { withDeadline(it.name, placeDeadline(it, now)) } +
        if (spot.size > SPOT_NAMES) " 외 ${spot.size - SPOT_NAMES}곳" else ""
    return alertTitle("📍", "저장해 둔 곳 ${spot.size}곳 근처예요", urgent.isNotEmpty()) to body
}

/** Names the alert spells out before "외 n곳". */
private const val SPOT_NAMES = 3

/**
 * Place alerts. This app is for not walking past the places one saved, so a saved place speaks for itself whenever
 * the user walks past it: place alerts are not held by the daily cap, gap and region limits (core/AlertLimits.kt keeps
 * those for gifticon alerts). What keeps them from piling up: a place at most once per [PLACE_COOLDOWN_MS], place
 * alerts at least [PLACE_GAP_MS] apart, and places right next to each other ([SAME_SPOT_M]) told of in one alert.
 * Gifticon digests leave saved places out: the places have alerts of their own. Pure, so tests cover every rule.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place

/** Places this close to the entered one are at the same spot: one alert tells of them together. */
const val SAME_SPOT_M = 150.0

/**
 * Two place alerts are at least this far apart in time. Four minutes is about 300 m on foot: on a street of saved
 * places every 100 to 300 m, about every second or third one speaks.
 */
const val PLACE_GAP_MS = 4 * 60_000L

/**
 * The places one alert for `entered` tells of: `entered` first, then the others within [SAME_SPOT_M], nearest first.
 * Ended places never join; ones alerted within their cooldown do not either, unless `withCooledDown` (a preview).
 */
fun sameSpotOf(places: List<Place>, entered: Place, now: Long, withCooledDown: Boolean = false): List<Place> {
    val at = Coords(entered.latitude, entered.longitude)
    val near = places
        .filter { it.id != entered.id && distanceMeters(at, Coords(it.latitude, it.longitude)) <= SAME_SPOT_M }
        .filter { if (withCooledDown) !placeEnded(it, now) else suppressReason(it, now) == null }
        .sortedBy { distanceMeters(at, Coords(it.latitude, it.longitude)) }
    return listOf(entered) + near
}

/** When the latest place alert went out (the latest `lastNotifiedAt` that is not in the future), or null when none did. */
fun lastPlaceAlertAt(places: List<Place>, now: Long): Long? = places.mapNotNull { p -> p.lastNotifiedAt?.takeIf { it <= now } }.maxOrNull()

/** Why a place alert must wait (`"place_gap"`), or null when it may go out. `lastAt`: [lastPlaceAlertAt]. */
fun placeGapReason(lastAt: Long?, now: Long): String? = if (lastAt != null && now - lastAt < PLACE_GAP_MS) "place_gap" else null

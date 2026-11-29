/**
 * Place alerts on a walk. The first place alert in an area tells of the neighborhood around the place the user
 * entered: the saved places within [NEIGHBORHOOD_M] of it, not a chain of places that can run on for kilometres
 * (core/Bundles.kt keeps the chains for the map). After that, while the user keeps walking past saved places, each
 * place gets an alert of its own, at least [FOLLOW_UP_GAP_MS] apart. So the step check that tells a walk from a bus
 * runs at every place, not once per neighborhood. Pure, so tests cover every rule.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place

/** The neighborhood alert lists the saved places within this distance of the entered one. */
const val NEIGHBORHOOD_M = 500.0

/**
 * On a walk, two place alerts are at least this far apart in time. Four minutes is about 300 m on foot: on a street
 * of saved places every 100 to 300 m, about every second or third one speaks.
 */
const val FOLLOW_UP_GAP_MS = 4 * 60_000L

/** A place alert within [REGION_RADIUS_M] and this long ago means the user is on a walk that was already alerted. */
const val WALK_SESSION_MS = 30 * 60_000L

/** The places that make the neighborhood alert of `entered`: live ones within [NEIGHBORHOOD_M], `entered` first, then nearest first. */
fun neighborhoodOf(places: List<Place>, entered: Place, now: Long): List<Place> {
    val at = Coords(entered.latitude, entered.longitude)
    val near = places
        .filter { it.id != entered.id && !placeEnded(it, now) && distanceMeters(at, Coords(it.latitude, it.longitude)) <= NEIGHBORHOOD_M }
        .sortedBy { distanceMeters(at, Coords(it.latitude, it.longitude)) }
    return listOf(entered) + near
}

/**
 * When the latest place alert of this walk went out: the latest `lastNotifiedAt` of a place within [REGION_RADIUS_M]
 * of `here` that is under [WALK_SESSION_MS] old. Null when there is none: the next place alert here is the first.
 */
fun walkAlertAt(places: List<Place>, here: Coords, now: Long): Long? =
    places.mapNotNull { p ->
        p.lastNotifiedAt?.takeIf { now - it in 0 until WALK_SESSION_MS && distanceMeters(here, Coords(p.latitude, p.longitude)) <= REGION_RADIUS_M }
    }.maxOrNull()

/** Why a place's own alert on a walk must wait (`"follow_gap"`), or null when it may go out. `lastAt`: [walkAlertAt]. */
fun followUpReason(lastAt: Long, now: Long): String? = if (now - lastAt < FOLLOW_UP_GAP_MS) "follow_gap" else null

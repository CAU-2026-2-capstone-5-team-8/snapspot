/**
 * Which gifticon branches the home map draws. The map looks branches up by itself around where it is looking,
 * apart from the alert plan (which only covers the user's surroundings), and draws only the nearest few.
 */
package com.capstone.snapspot.core

/** The map searches again once it looks this far from where it last searched. */
const val MAP_SEARCH_MOVE_M = 1500.0

/** Zoomed out further than this, the map covers too much to search: it asks to zoom in instead. */
const val MAP_MIN_SEARCH_ZOOM = 13

/** Branches are drawn only this close to the user (while the map follows them) or to the map's center. */
const val MAP_SHOW_RADIUS_M = 1000.0

/** With one brand picked, at most this many of its branches are drawn, the nearest ones. */
const val MAP_SHOW_PER_BRAND = 5

/** With every brand shown, each brand draws only its nearest branch, so many brands stay readable. */
const val MAP_SHOW_EACH_BRAND = 1

fun needsMapSearch(last: Coords?, at: Coords): Boolean = last == null || distanceMeters(last, at) > MAP_SEARCH_MOVE_M

/**
 * Ids of the branches worth drawing around `center`: within `radiusM`, and the `perBrand` nearest of each brand
 * (the brand is read from the id, `b|brand|kakaoId`): one each for every brand, or five of `brand` once picked. Without a center
 * nothing is left out but the other brands.
 */
fun limitBranches(
    pins: Map<String, Coords>,
    center: Coords?,
    brand: String? = null,
    radiusM: Double = MAP_SHOW_RADIUS_M,
    perBrand: Int = if (brand == null) MAP_SHOW_EACH_BRAND else MAP_SHOW_PER_BRAND,
): Set<String> {
    val pool = if (brand == null) pins else pins.filterKeys { brandKeyOfRegion(it) == brand }
    if (center == null) return pool.keys
    return pool.map { (id, at) -> id to distanceMeters(center, at) }
        .filter { it.second <= radiusM }
        .groupBy { brandKeyOfRegion(it.first) }
        .values.flatMap { g -> g.sortedBy { it.second }.take(perBrand).map { it.first } }
        .toSet()
}

/**
 * Points to fit the camera to so that `points` all show while the map stays centered on `center`: each point is
 * pushed `margin` times as far out and also mirrored through the center, leaving room for the chips over the
 * map's top. Keeping the center keeps the same branches the nearest ones.
 */
fun fitAround(center: Coords, points: List<Coords>, margin: Double = 1.5): List<Coords> {
    val out = points.map { Coords(center.latitude + (it.latitude - center.latitude) * margin, center.longitude + (it.longitude - center.longitude) * margin) }
    return listOf(center) + out + out.map { Coords(2 * center.latitude - it.latitude, 2 * center.longitude - it.longitude) }
}

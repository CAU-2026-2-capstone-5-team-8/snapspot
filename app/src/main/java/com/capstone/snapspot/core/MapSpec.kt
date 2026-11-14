/**
 * What the 동네 widget's map shows, independent of how it is drawn. CONTRACT STUB: the renderer
 * (image/NeighborhoodMap.kt) and the widget code against these types; projection and curve maths are filled in
 * separately (with tests).
 */
package com.capstone.snapspot.core

enum class PinKind {
    /** The place the page is about: ink dot with a lime halo. */
    MAIN,
    /** Other stops / places: small grey dots. */
    OTHER,
    /** A course stop already passed or a plain waypoint: hollow ink ring. */
    STOP,
}

data class MapPin(val at: Coords, val kind: PinKind)

data class MapSpec(
    val pins: List<MapPin>,
    /** The user's position (blue dot), when known and fresh. */
    val me: Coords?,
    /** Points the dotted route passes through, in order; drawn as a smooth curve. Empty for no route. */
    val route: List<Coords>,
)

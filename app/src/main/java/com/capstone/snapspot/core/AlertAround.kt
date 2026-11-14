/**
 * "주위 N곳" on the 알림 widget: the same count as the home screen's "근처에 가 볼 곳이 N곳" (saved places whose alert
 * radius holds the user), from the last position the app kept. The widget never asks for a location itself.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place

/** A kept position older than this no longer says where the user is: the widget asks to open the app instead. */
const val AROUND_STALE_MS = 3 * 60 * 60 * 1000L

/** Saved places, not yet ended, whose alert radius holds [here]. The home screen and the widget both count these. */
fun placesAround(places: List<Place>, here: Coords?, now: Long): Set<String> {
    val at = here ?: return emptySet()
    return places.filter { !placeEnded(it, now) && distanceMeters(at, Coords(it.latitude, it.longitude)) <= it.radius }.map { it.id }.toSet()
}

/** How many places are around the position kept at [fixAt], or null when there is none or it is stale. */
fun aroundCount(places: List<Place>, here: Coords?, fixAt: Long?, now: Long): Int? {
    if (here == null || fixAt == null || now - fixAt > AROUND_STALE_MS) return null
    return placesAround(places, here, now).size
}

/** The 알림 widget's main line and the small line under it. */
data class AroundText(val main: String, val sub: String?)

/** [count] from [aroundCount]; [pausedCaption] replaces the small line while alerts rest. */
fun aroundText(count: Int?, pausedCaption: String?): AroundText = when {
    count == null -> AroundText("앱을 열면 주위를 다시 볼게요", pausedCaption)
    count == 0 -> AroundText("주위에 알림 장소가 없어요", pausedCaption ?: "근처에 가면 알려 드려요")
    else -> AroundText("주위 ${count}곳", pausedCaption ?: "근처에 가면 알려 드려요")
}

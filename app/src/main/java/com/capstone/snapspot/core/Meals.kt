/**
 * A visiting order that gets a restaurant to a meal time. The shortest order ([recommendRouteOrder])
 * can pass the restaurant at 11:05 and the café at 1:15; this moves the restaurant so the course
 * reaches it during lunch or dinner, when a short enough detour allows it. Whether a place is a
 * restaurant, and how long each stop lasts, come from its category (core/Schedule.kt). Opening
 * hours are not considered: Kakao does not give them.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import java.time.Instant
import java.time.ZoneId

/** A meal time, in minutes of the day, both ends included. */
data class MealWindow(val name: String, val from: Int, val to: Int)

/** When an arrival counts as "at lunch" or "at dinner". Assumed, not measured. */
val MEAL_WINDOWS = listOf(MealWindow("점심", 11 * 60 + 30, 13 * 60 + 30), MealWindow("저녁", 17 * 60 + 30, 19 * 60 + 30))

/** Extra straight-line meters a meal may cost: about 15 more minutes on foot. */
const val MEAL_DETOUR_MAX_M = 800.0

/** Up to this many places every order is tried (7! = 5,040); above it, only moving the restaurants. */
const val MEAL_EXACT_MAX = 7

/** The window as people read it: "11:30~13:30". */
val MealWindow.hours: String get() = listOf(from, to).joinToString("~") { "%d:%02d".format(it / 60, it % 60) }

fun mealWindow(name: String): MealWindow? = MEAL_WINDOWS.firstOrNull { it.name == name }

fun mealWindowAt(at: Long, zone: ZoneId = ZoneId.systemDefault()): MealWindow? {
    val minute = Instant.ofEpochMilli(at).atZone(zone).let { it.hour * 60 + it.minute }
    return MEAL_WINDOWS.firstOrNull { minute in it.from..it.to }
}

/** Restaurant [placeId] is reached during [meal]. */
data class MealFit(val placeId: String, val meal: String)

/** [moved]: the order differs from the shortest one because of [fits]. */
data class TimedOrder(val order: List<String>, val fits: List<MealFit>, val moved: Boolean)

private class MealPlan(val order: List<String>, val fits: List<MealFit>, val meters: Double)

/**
 * [recommendRouteOrder], unless another order reaches a restaurant during more meal times within
 * [MEAL_DETOUR_MAX_M] of extra walking; of those, the shortest. A meal time counts once: two
 * restaurants at lunch are no better than one. Leaving at [departAt].
 */
fun recommendTimedOrder(places: List<Place>, here: Coords?, departAt: Long, zone: ZoneId = ZoneId.systemDefault()): TimedOrder {
    val base = recommendRouteOrder(places, here)
    val byId = places.associateBy { it.id }
    val start = walkingRouteStart(places, here)
    fun plan(order: List<String>): MealPlan {
        val stops = order.map { byId.getValue(it) }
        val coords = stops.map { Coords(it.latitude, it.longitude) }
        val visits = schedule(departAt, legSeconds(start, coords), stops.map { stayMinutes(it.category) })
        val fits = stops.indices.mapNotNull { i ->
            if (!isMeal(stops[i].category)) null else mealWindowAt(visits[i].arriveAt, zone)?.let { MealFit(stops[i].id, it.name) }
        }.distinctBy { it.meal }
        return MealPlan(order, fits, (listOfNotNull(start) + coords).zipWithNext { a, b -> distanceMeters(a, b) }.sum())
    }
    val shortest = plan(base)
    val meals = base.filter { isMeal(byId.getValue(it).category) }
    if (meals.isEmpty()) return TimedOrder(base, emptyList(), false)
    val orders = if (base.size <= MEAL_EXACT_MAX) permutations(base) else mealMoves(base, meals)
    val best = orders.map(::plan).filter { it.meters <= shortest.meters + MEAL_DETOUR_MAX_M }
        .maxWithOrNull(compareBy<MealPlan> { it.fits.size }.thenByDescending { it.meters })
    return if (best == null || best.fits.size <= shortest.fits.size) TimedOrder(base, shortest.fits, false)
    else TimedOrder(best.order, best.fits, true)
}

private fun <T> permutations(items: List<T>): Sequence<List<T>> =
    if (items.size <= 1) sequenceOf(items)
    else items.indices.asSequence().flatMap { i -> permutations(items - items[i]).map { listOf(items[i]) + it } }

/** [order] with [id] taken out and put back at every position. */
private fun inserts(order: List<String>, id: String): List<List<String>> {
    val rest = order - id
    return (0..rest.size).map { i -> rest.take(i) + id + rest.drop(i) }
}

/** For a long course: one restaurant moved, then a second one moved as well (lunch and dinner). */
private fun mealMoves(base: List<String>, meals: List<String>): Sequence<List<String>> {
    val one = meals.flatMap { inserts(base, it) }
    return (one.asSequence() + one.asSequence().flatMap { moved -> meals.asSequence().flatMap { inserts(moved, it) } }).distinct()
}

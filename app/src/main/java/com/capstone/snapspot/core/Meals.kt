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

/** Up to this many places every order is tried (7! = 5,040); above it, only the restaurants are moved. */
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

/**
 * [fits]: every restaurant [order] reaches at a meal time. [movedFits]: the ones it reaches only
 * because the order is not the shortest one, the reason to give for the detour; the shortest order
 * may already have had lunch when only the dinner restaurant was moved.
 */
data class TimedOrder(val order: List<String>, val fits: List<MealFit>, val movedFits: List<MealFit> = emptyList()) {
    val moved: Boolean get() = movedFits.isNotEmpty()
}

private class MealPlan(val order: List<String>, val fits: List<MealFit>, val meters: Double)

/**
 * [recommendRouteOrder], unless another order reaches a restaurant during more meal times within
 * [MEAL_DETOUR_MAX_M] of extra walking; of those, the shortest. A meal time counts once: two
 * restaurants at lunch are no better than one. Leaving at [departAt].
 *
 * Up to [MEAL_EXACT_MAX] places every order is tried. Above it one restaurant is moved to its best
 * place, then one more from there (lunch, then dinner): a few hundred orders however many of the
 * places are restaurants, none of them kept.
 */
fun recommendTimedOrder(
    places: List<Place>, here: Coords?, departAt: Long, zone: ZoneId = ZoneId.systemDefault(), stayTimes: StayTimes = StayTimes(),
): TimedOrder {
    val base = recommendRouteOrder(places, here)
    val byId = places.associateBy { it.id }
    val start = walkingRouteStart(places, here)
    fun plan(order: List<String>): MealPlan {
        val stops = order.map { byId.getValue(it) }
        val coords = stops.map { Coords(it.latitude, it.longitude) }
        val visits = schedule(departAt, legSeconds(start, coords), stops.map { stayMinutes(it.category, stays = stayTimes) })
        val fits = stops.indices.mapNotNull { i ->
            if (!isMeal(stops[i].category)) null else mealWindowAt(visits[i].arriveAt, zone)?.let { MealFit(stops[i].id, it.name) }
        }.distinctBy { it.meal }
        return MealPlan(order, fits, (listOfNotNull(start) + coords).zipWithNext { a, b -> distanceMeters(a, b) }.sum())
    }
    val shortest = plan(base)
    val meals = base.filter { isMeal(byId.getValue(it).category) }
    // Nothing to gain: no restaurant, or the shortest order already has every meal it could.
    val most = minOf(meals.size, MEAL_WINDOWS.size)
    if (shortest.fits.size >= most) return TimedOrder(base, shortest.fits)
    val limit = shortest.meters + MEAL_DETOUR_MAX_M
    val better = compareBy<MealPlan> { it.fits.size }.thenByDescending { it.meters }
    // The plan to beat goes first: of equals, maxWith keeps the first.
    fun best(orders: Sequence<List<String>>, among: MealPlan): MealPlan =
        (sequenceOf(among) + orders.map(::plan).filter { it.meters <= limit }).maxWith(better)
    val found = if (base.size <= MEAL_EXACT_MAX) best(permutations(base), shortest)
    else (1..most).fold(shortest) { soFar, _ -> best(meals.asSequence().flatMap { inserts(soFar.order, it) }, soFar) }
    return if (found.fits.size <= shortest.fits.size) TimedOrder(base, shortest.fits)
    else TimedOrder(found.order, found.fits, found.fits - shortest.fits.toSet())
}

private fun <T> permutations(items: List<T>): Sequence<List<T>> =
    if (items.size <= 1) sequenceOf(items)
    else items.indices.asSequence().flatMap { i -> permutations(items - items[i]).map { listOf(items[i]) + it } }

/** [order] with [id] taken out and put back at every position. */
private fun inserts(order: List<String>, id: String): List<List<String>> {
    val rest = order - id
    return (0..rest.size).map { i -> rest.take(i) + id + rest.drop(i) }
}

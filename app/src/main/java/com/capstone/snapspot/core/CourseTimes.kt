/**
 * The times a shared course carries, so the page a plain camera opens (and the receiving app) can say when each place
 * comes and how long it takes. They start at the first place: the walk there, which would say where the sender is, and
 * the gifticon stops, which say what the sender holds, are left out.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import java.time.Instant
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A day: no course on foot is longer, and a code claiming so is refused. */
const val COURSE_MAX_MIN = 24 * 60

/**
 * A course on screen, as much as sharing it takes. [startAt]: when it reaches its first place. [walkSeconds]: from there
 * to the last place; null before it is known. [movedMeals]: the restaurants auto sort moved to a meal time.
 */
data class CourseStart(val startAt: Long, val walkSeconds: Int? = null, val movedMeals: List<MealFit> = emptyList())

/** One place of a timed course. [after]: minutes from the course's start. [moved]: the order was changed to get there at [meal]. */
data class StopTime(val after: Int, val stay: Int, val meal: String? = null, val moved: Boolean = false)

/** [startMinute]: the time of day the course reaches its first place, in minutes. One of [stops] per place, in order. */
data class CourseTimes(val startMinute: Int, val walkMinutes: Int?, val stops: List<StopTime>) {
    val endMinute: Int get() = startMinute + (stops.lastOrNull()?.let { it.after + it.stay } ?: 0)
}

/**
 * Seconds on foot from the first of [places] to the last, at the pace of the whole course: with [totalSeconds] (the
 * street path through [stops], gifticon branches included) the straight-line estimate is stretched the same way.
 */
fun placeWalkSeconds(start: Coords?, stops: List<Coords>, places: List<Coords>, totalSeconds: Int?): Int {
    val whole = legSeconds(start, stops).sum()
    val pace = if (totalSeconds == null || whole <= 0) 1.0 else totalSeconds / whole
    return (legSeconds(null, places).sum() * pace).roundToInt()
}

/**
 * Times for [places] in this order, as the course screen would show them. [walkSeconds] is the walk through exactly
 * these places, or null to estimate it. Null when there is no order to time (fewer than two places) or it takes over a day.
 */
fun courseTimes(
    places: List<Place>, startAt: Long, walkSeconds: Int?, movedMeals: List<MealFit>,
    zone: ZoneId = ZoneId.systemDefault(), stayTimes: StayTimes = StayTimes(),
): CourseTimes? {
    if (places.size < 2) return null
    val from = roundedTime(startAt, 1)
    val stays = places.map { stayMinutes(it.category, stays = stayTimes) }
    val legs = legSeconds(null, places.map { Coords(it.latitude, it.longitude) }, walkSeconds)
    val visits = schedule(startAt, legs, stays)
    val stops = places.mapIndexed { i, p ->
        val meal = if (isMeal(p.category)) mealWindowAt(visits[i].arriveAt, zone)?.name else null
        StopTime(
            // From whole minutes on both ends, so that a time is never more than half a minute off the screen's.
            after = ((roundedTime(visits[i].arriveAt, 1) - from) / 60_000L).toInt(), stay = stays[i], meal = meal,
            moved = meal != null && movedMeals.any { it.placeId == p.id && it.meal == meal },
        )
    }
    if (stops.last().let { it.after + it.stay } > COURSE_MAX_MIN) return null
    val clock = Instant.ofEpochMilli(from).atZone(zone)
    return CourseTimes(clock.hour * 60 + clock.minute, ceil(legs.sum().roundToInt() / 60.0).toInt().coerceIn(1, COURSE_MAX_MIN), stops)
}

/** Minutes of the day, past midnight too, to the nearest five the way the course screen says it ("오후 12:10"). */
fun minuteText(minute: Int): String {
    val m = (roundedTime(minute * 60_000L) / 60_000L).toInt() % COURSE_MAX_MIN
    val h = m / 60
    return "${if (h < 12) "오전" else "오후"} ${if (h % 12 == 0) 12 else h % 12}:${"${m % 60}".padStart(2, '0')}"
}

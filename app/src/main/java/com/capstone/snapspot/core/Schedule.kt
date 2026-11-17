/**
 * When a course reaches each stop: the route's order is already decided ([shortestRoute] and
 * friends), this only lays clock times over it. Walking legs are straight-line estimates with the
 * home card's own factors, stretched to the street path's total once TMAP has answered. Stays are
 * defaults by category: nothing here is stored, and nobody has measured them.
 */
package com.capstone.snapspot.core

import kotlin.math.roundToLong

/** One stop of a timed course, in epoch milliseconds. */
data class Visit(val arriveAt: Long, val leaveAt: Long)

/** Picking up a gifticon order at a branch. */
const val STAY_COUPON_MIN = 10

/** A category none of [STAYS] recognizes (팝업, 쇼핑, 기타, a blank or a hand-typed one). */
const val STAY_DEFAULT_MIN = 30

/**
 * Minutes by a word in the category. The category is one of Gemini's nine (카페, 식당, 술집, ...),
 * the last level of a Kakao category (한식, 커피전문점, 호프,요리주점, ...) or typed by the user, so
 * this matches words instead of whole names. The first row with a word in the category wins:
 * bars come before meals because "요리주점" is a bar.
 */
private val BAR = listOf("술집", "주점", "호프", "포차", "이자카야", "와인", "칵테일", "펍")
private val CAFE = listOf("카페", "커피", "디저트", "베이커리", "제과", "빵", "찻집", "아이스크림", "도넛")
private val MEAL = listOf("식당", "음식", "한식", "일식", "중식", "양식", "분식", "아시아", "뷔페", "레스토랑", "고기", "맛집")
private val SHOW = listOf("전시", "미술관", "박물관", "갤러리", "기념관", "화랑", "공연", "영화")
private val SIGHT = listOf("관광", "명소", "공원", "고궁", "유적")
private val STAYS: List<Pair<Int, List<String>>> = listOf(90 to BAR, 40 to CAFE, 60 to MEAL, 60 to SHOW, 40 to SIGHT)

private fun kindOf(category: String): Pair<Int, List<String>>? = STAYS.firstOrNull { (_, words) -> words.any { it in category } }

/** Somewhere to have a meal: a restaurant, not a café or a bar (core/Meals.kt times these). */
fun isMeal(category: String): Boolean = kindOf(category)?.second === MEAL

/** How long a stop is expected to take. A coupon stop has no category of its own. */
fun stayMinutes(category: String, isCoupon: Boolean = false): Int =
    if (isCoupon) STAY_COUPON_MIN
    else kindOf(category)?.first ?: STAY_DEFAULT_MIN

/**
 * Walking seconds to each stop from the one before it; the first from [start], or 0 without one
 * (the course then begins at its first place). With [totalSeconds] (the street path's time for the
 * same stops) the legs keep their proportions and add up to it, so the course ends when the
 * "걸어서 N분" above it says.
 */
fun legSeconds(start: Coords?, stops: List<Coords>, totalSeconds: Int? = null): List<Double> {
    val points = listOfNotNull(start) + stops
    val walked = points.zipWithNext { a, b -> distanceMeters(a, b) * DETOUR_FACTOR / WALK_M_PER_MIN * 60 }
    val legs = if (start == null && stops.isNotEmpty()) listOf(0.0) + walked else walked
    val sum = legs.sum()
    return if (totalSeconds == null || sum <= 0) legs else legs.map { it * totalSeconds / sum }
}

/** Leaves at [departAt], walks each leg, stays at each stop. [legs] and [stays] go stop by stop. */
fun schedule(departAt: Long, legs: List<Double>, stays: List<Int>): List<Visit> {
    require(legs.size == stays.size) { "One leg and one stay per stop" }
    var at = departAt
    return legs.indices.map { i ->
        val arrive = at + (legs[i] * 1000).roundToLong()
        at = arrive + stays[i] * 60_000L
        Visit(arrive, at)
    }
}

/** The times are estimates: show them to the nearest [stepMinutes], not to the minute. */
fun roundedTime(at: Long, stepMinutes: Int = 5): Long {
    val step = stepMinutes * 60_000L
    return Math.floorDiv(at + step / 2, step) * step
}

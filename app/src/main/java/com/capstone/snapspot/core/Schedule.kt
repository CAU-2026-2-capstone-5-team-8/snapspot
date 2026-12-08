/**
 * When a course reaches each stop: the route's order is already decided ([shortestRoute] and
 * friends), this only lays clock times over it. Walking legs are straight-line estimates with the
 * home card's own factors, stretched to the street path's total once TMAP has answered. Stays go by
 * category: every kind by the user's [StayTimes] (설정 > 머무는 시간).
 */
package com.capstone.snapspot.core

import kotlin.math.roundToLong

/** One stop of a timed course, in epoch milliseconds. */
data class Visit(val arriveAt: Long, val leaveAt: Long)

/** Picking up a gifticon order at a branch, until the user sets another. */
const val STAY_COUPON_MIN = 10

/** A category no [Kind] recognizes (팝업, 쇼핑, 기타, a blank or a hand-typed one), until the user sets another. */
const val STAY_DEFAULT_MIN = 30

const val STAY_BAR_DEFAULT = 90
const val STAY_MEAL_DEFAULT = 60
const val STAY_CAFE_DEFAULT = 40
const val STAY_SHOW_DEFAULT = 60
const val STAY_SIGHT_DEFAULT = 40

/** The range and step of a stay the user sets: ten minutes to three hours, by ten minutes. */
const val STAY_SET_MIN = 10
const val STAY_SET_MAX = 180
const val STAY_SET_STEP = 10

/** A stay brought into [STAY_SET_MIN]..[STAY_SET_MAX] on a [STAY_SET_STEP]-minute mark. */
fun clampStay(minutes: Int): Int =
    ((minutes.coerceIn(STAY_SET_MIN, STAY_SET_MAX) + STAY_SET_STEP / 2) / STAY_SET_STEP * STAY_SET_STEP).coerceAtMost(STAY_SET_MAX)

/** Minutes a stop of each kind the user can set is taken to last (Settings.stayTimes()). */
data class StayTimes(
    val bar: Int = STAY_BAR_DEFAULT,
    val meal: Int = STAY_MEAL_DEFAULT,
    val cafe: Int = STAY_CAFE_DEFAULT,
    val show: Int = STAY_SHOW_DEFAULT,
    val sight: Int = STAY_SIGHT_DEFAULT,
    val coupon: Int = STAY_COUPON_MIN,
    val other: Int = STAY_DEFAULT_MIN,
) {
    val isDefault: Boolean get() = this == StayTimes()
}

/**
 * Minutes by a word in the category. The category is one of Gemini's nine (카페, 식당, 술집, ...),
 * a level of a Kakao path (한식, 감자탕, 커피전문점, 호프,요리주점, ...; [shortCategory]) or typed by
 * the user, so this matches words instead of whole names. The first kind with a word in the category
 * wins: bars come before meals because "요리주점" is a bar.
 *
 * Kakao publishes no list of its categories. The restaurant kinds (한식 > 감자탕) are the ones its
 * search gave around 23 spots in Korea on 2026-11-26 (22,775 places). What is a meal follows Kakao's
 * own second level: all of 음식점 but 카페, 술집 and 간식 (닭강정, 토스트, 떡,한과).
 *
 * [names] are kinds too short to look for inside another name: 가죽공예 is not 죽, 교회 is not 회.
 */
private enum class Kind(val words: List<String>, val names: Set<String> = emptySet()) {
    BAR(listOf("술집", "주점", "호프", "포차", "포장마차", "이자카야", "와인", "칵테일", "오뎅바", "펍")),
    CAFE(listOf("카페", "커피", "디저트", "베이커리", "제과", "빵", "찻집", "다방", "생과일", "아이스크림", "도넛")),
    MEAL(
        listOf(
            "식당", "음식", "한식", "일식", "중식", "양식", "분식", "아시아", "뷔페", "레스토랑", "고기", "맛집",
            "감자탕", "곰탕", "설렁탕", "삼계탕", "해장국", "영양탕", "국밥", "쌈밥", "주먹밥", "한정식", "국수", "냉면", "수제비",
            "순대", "찌개", "두부전문점", "닭요리", "갈비", "삼겹살", "곱창", "족발", "해물", "대게", "전복",
            "초밥", "돈까스", "라면", "참치", "중국요리", "양꼬치", "떡볶이", "피자", "버거", "스테이크", "이탈리안", "멕시칸", "바닷가재",
            "치킨", "도시락", "샐러드", "샌드위치", "샤브", "패스트푸드", "푸드코트", "철판요리", "퓨전요리", "야식",
        ),
        setOf("죽", "회", "오리", "조개", "아구", "장어", "복어", "추어", "해산물"),
    ),
    SHOW(listOf("전시", "미술관", "박물관", "갤러리", "기념관", "화랑", "공연", "영화")),
    SIGHT(listOf("관광", "명소", "공원", "고궁", "유적")),
}

private fun Kind.minutes(stays: StayTimes): Int = when (this) {
    Kind.BAR -> stays.bar
    Kind.CAFE -> stays.cafe
    Kind.MEAL -> stays.meal
    Kind.SHOW -> stays.show
    Kind.SIGHT -> stays.sight
}

private fun kindOf(category: String): Kind? = Kind.entries.firstOrNull { k -> category in k.names || k.words.any { it in category } }

/**
 * The category to save for a Kakao path: its last level ("음식점 > 한식 > 감자탕" → 감자탕). A chain's last
 * level is its brand ("음식점 > 패스트푸드 > 맥도날드"), which says nothing or something else ("술집 >
 * 호프,요리주점 > 구도로통닭"), and there are too many to list: 703 of the 820 paths found under 음식점. So
 * for those, the deepest level that is the kind Kakao files the place under (패스트푸드, 호프,요리주점).
 */
fun shortCategory(path: String): String {
    val levels = categoryLevels(path)
    if (levels.size < 3 || levels[0] != "음식점") return levels.lastOrNull().orEmpty()
    // 간식 alone is no kind: 제과,베이커리 under it is a café, 닭강정 is not.
    val kind = kindOf(levels[1]) ?: kindOf(levels[2])
    return levels.drop(1).last { kindOf(it) == kind }
}

/** Somewhere to have a meal: a restaurant, not a café or a bar (core/Meals.kt times these). */
fun isMeal(category: String): Boolean = kindOf(category) == Kind.MEAL

/** How long a stop is expected to take, by the user's [stays]. A coupon stop has no category of its own. */
fun stayMinutes(category: String, isCoupon: Boolean = false, stays: StayTimes = StayTimes()): Int =
    if (isCoupon) stays.coupon
    else kindOf(category)?.minutes(stays) ?: stays.other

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

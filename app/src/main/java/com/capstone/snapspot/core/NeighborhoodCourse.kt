/** The pieces of the 동네 widget's content ([neighborhoodContent]): the course, the near branch and the suggestion lines. */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place
import kotlin.math.roundToInt

/** A gifticon counts for a course when its brand has a branch this close to a stop, like the course's coupon stops (Bundles.kt). */
const val COURSE_COUPON_M = 500.0

/** At most this many taste suggestions on the widget. */
const val NEIGHBORHOOD_SUGGESTIONS = 3

private fun Place.at() = Coords(latitude, longitude)

/**
 * The bundle nearest [here] (or the first one [bundles] gives without it), walked in the shortest straight-line order.
 * The start is [here] only when the user is in the neighborhood ([walkingRouteStart]), as on the home screen, and the
 * minutes are [walkMinutes] of that route, the home card's own estimate.
 */
fun courseCard(
    places: List<Place>, coupons: List<Coupon>, branches: List<KnownBranch>, here: Coords?, now: Long,
    regionName: (Coords) -> String?,
): CourseCard? {
    val bundle = bundles(places, now, here).firstOrNull() ?: return null
    val start = walkingRouteStart(bundle.places, here)
    val route = shortestRoute(stopsOf(bundle.places.map { it.at() }), start)
    val stops = route.order.map { bundle.places[it].at() }
    val nearKeys = branches.filter { br -> stops.any { distanceMeters(it, br.at) <= COURSE_COUPON_M } }.map { it.brandKey }.toSet()
    return CourseCard(
        bundleId = bundle.id,
        title = "${regionName(bundle.center) ?: fallbackBundleName(bundle)} 동선",
        placeCount = bundle.places.size,
        walkMinutes = walkMinutes(route.meters),
        gifticonCount = coupons.count { isActive(it, now) && brandKey(it.brand) in nearKeys },
        stops = stops,
        stopNames = route.order.map { bundle.places[it].name },
    )
}

/** The known branch nearest [here] whose brand has an active gifticon, with that brand's soonest-expiring one. */
fun nearBranchCard(coupons: List<Coupon>, branches: List<KnownBranch>, here: Coords, now: Long): NearBranchCard? {
    val keys = coupons.filter { isActive(it, now) }.map { brandKey(it.brand) }.toSet()
    val branch = branches.filter { it.brandKey in keys }
        .minWithOrNull(compareBy<KnownBranch> { distanceMeters(here, it.at) }.thenBy { it.name }) ?: return null
    val coupon = couponsForBrand(coupons, branch.brandKey, now).first()
    return NearBranchCard(
        couponId = coupon.id,
        brand = coupon.brand,
        benefit = coupon.benefit,
        dDay = dDay(daysLeft(coupon, now)),
        urgent = isUrgent(coupon, now),
        branchName = branch.name,
        at = branch.at,
        meters = distanceMeters(here, branch.at).roundToInt(),
    )
}

/** Up to [NEIGHBORHOOD_SUGGESTIONS] suggestions, nearest first: from [here] when known, else as they were found. */
fun suggestionCards(suggestions: List<Suggestion>, here: Coords?): List<SuggestionCard> =
    suggestions.map { s ->
        val at = Coords(s.latitude, s.longitude)
        val meters = here?.let { distanceMeters(it, at) }
        SuggestionCard(s.kakaoId, s.name, s.category, at, meters?.roundToInt(), shortTasteReason(s)) to (meters ?: s.meters)
    }.sortedBy { it.second }.take(NEIGHBORHOOD_SUGGESTIONS).map { it.first }

/** "저장한 카페와 비슷해요", "저장한 음식점과 비슷해요"; without a category, "저장한 곳과 비슷해요". */
fun suggestionReason(category: String): String = "저장한 ${withAnd(category.trim().ifEmpty { "곳" })} 비슷해요"

/**
 * Why a suggestion came up, naming the saves it is like: "저장한 찰스H, 르챔버와 같은 칵테일바예요", or with
 * only a top level in common "저장한 레이어드와 비슷한 곳이에요". Null for a suggestion kept from before
 * the names were recorded.
 */
fun tasteReason(s: Suggestion): String? {
    if (s.like.isEmpty()) return null
    val names = withAnd(s.like.joinToString(", "))
    val kind = s.shared.replace(",", "·")
    return if (kind.isEmpty()) "저장한 $names 비슷한 곳이에요" else "저장한 $names 같은 ${withIs(kind)}"
}

/** The widget's short reason: "찰스H와 비슷해요", or [suggestionReason] when no save is named. */
fun shortTasteReason(s: Suggestion): String = s.like.firstOrNull()?.let { "${withAnd(it)} 비슷해요" } ?: suggestionReason(s.category)

/** "칵테일바" → "칵테일바예요", "한식" → "한식이에요". */
fun withIs(word: String): String = word + if (hasBatchim(word)) "이에요" else "예요"

private fun hasBatchim(word: String): Boolean = when (val last = word.lastOrNull()) {
    null -> false
    in '가'..'힣' -> (last - '가') % 28 != 0
    in '0'..'9' -> last in DIGITS_WITH_BATCHIM
    else -> false
}

/** Digits read with a final consonant: 영 일 삼 육 칠 팔 (as ui/home/HomeCopy.kt `copula`). */
private const val DIGITS_WITH_BATCHIM = "013678"

/** "카페" → "카페와", "음식점" → "음식점과". */
fun withAnd(word: String): String {
    val batchim = when (val last = word.lastOrNull() ?: return word) {
        in '가'..'힣' -> (last - '가') % 28 != 0
        in '0'..'9' -> last in DIGITS_WITH_BATCHIM
        else -> false
    }
    return word + if (batchim) "과" else "와"
}

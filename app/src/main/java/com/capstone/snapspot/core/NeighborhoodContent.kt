/**
 * What the 동네 widget shows (가 볼 곳 / 지금 근처에서 / 근처에 이런 곳), worked out on the phone from data the app
 * already keeps. Pure, tested on the JVM. The pieces are in NeighborhoodCourse.kt.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place

/** A gifticon branch the app already found (the alert window's branches), without Android or storage types. */
data class KnownBranch(val name: String, val brandKey: String, val at: Coords)

/** 1장 가 볼 곳: the neighborhood bundle to walk, in walking order. */
data class CourseCard(
    val bundleId: String,
    /** "역삼동 동선" when the region name is known, else "<place nearest the center> 근처 동선". Not "한 바퀴": this is not a tour app. */
    val title: String,
    val placeCount: Int,
    /** [walkMinutes] of the straight-line route (the home card's estimate); the street path is not available to the widget. */
    val walkMinutes: Int,
    /** Active gifticons whose brand has a branch near the course ("기프티콘 2장 같이 써요"); 0 hides the line. */
    val gifticonCount: Int,
    /** Stops in walking order (place positions), for the map. */
    val stops: List<Coords>,
    /** The stops' place names in the same walking order, listed small under the title. */
    val stopNames: List<String> = emptyList(),
)

/** 2장 지금 근처에서: the nearest branch where an active gifticon can be used. */
data class NearBranchCard(
    val couponId: String,
    val brand: String,
    val benefit: String,
    val dDay: String?,
    val urgent: Boolean,
    val branchName: String,
    val at: Coords,
    val meters: Int,
)

/** 3장 근처에 이런 곳: a taste suggestion the app already computed (no new request from the widget). */
data class SuggestionCard(
    val kakaoId: String,
    val name: String,
    val category: String,
    val at: Coords,
    val meters: Int?,
    /** Short reason line, e.g. "저장한 카페와 비슷해요". */
    val reason: String,
)

data class NeighborhoodContent(
    /** The position used (null when there is none). */
    val here: Coords?,
    /** True when [here] is older than [AROUND_STALE_MS]: the widget shows "앱을 열면 주위를 다시 볼게요". */
    val stale: Boolean,
    /** Region name for the header ("성수동"), when cached. */
    val region: String?,
    val course: CourseCard?,
    val nearBranch: NearBranchCard?,
    val suggestions: List<SuggestionCard>,
)

/**
 * Everything the 동네 widget draws. [fixAt] is when [here] was taken. [suggestions] are the app's last taste
 * suggestions (cached on the phone). [regionName] looks up a cached region name for a position.
 */
fun neighborhoodContent(
    places: List<Place>,
    coupons: List<Coupon>,
    branches: List<KnownBranch>,
    suggestions: List<Suggestion>,
    here: Coords?,
    fixAt: Long?,
    now: Long,
    regionName: (Coords) -> String? = { null },
): NeighborhoodContent {
    val stale = here == null || fixAt == null || now - fixAt > AROUND_STALE_MS
    val at = here.takeUnless { stale }
    return NeighborhoodContent(
        here = here,
        stale = stale,
        region = at?.let(regionName),
        course = courseCard(places, coupons, branches, at, now, regionName),
        nearBranch = at?.let { nearBranchCard(coupons, branches, it, now) },
        suggestions = suggestionCards(notSaved(suggestions, places), at),
    )
}

/**
 * The cached [suggestions] without the places saved since they were made, by the same test the app's own
 * suggestions use ([findDuplicatePlace], core/TasteNearby.kt tasteCandidates): the cache is only replaced when the
 * app looks again, and a place saved from the share sheet would otherwise stay on the widget as "근처에 이런 곳".
 */
fun notSaved(suggestions: List<Suggestion>, places: List<Place>): List<Suggestion> =
    suggestions.filter { s -> findDuplicatePlace(places, s.name, s.kakaoId, Coords(s.latitude, s.longitude)) == null }

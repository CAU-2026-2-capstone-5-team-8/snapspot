/**
 * What the 동네 widget shows (오늘 코스 / 지금 근처에서 / 근처에 이런 곳), worked out on the phone from data the app
 * already keeps. Pure, tested on the JVM. CONTRACT STUB: the signatures below are what the widget UI and the map
 * renderer code against; the bodies are filled in separately.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place

/** A gifticon branch the app already found (the alert window's branches), without Android or storage types. */
data class KnownBranch(val name: String, val brandKey: String, val at: Coords)

/** 1장 오늘 코스: the neighborhood bundle to walk today, in walking order. */
data class CourseCard(
    val bundleId: String,
    /** "성수동 한 바퀴" style title; the region name when known, else the first place's name. */
    val title: String,
    val placeCount: Int,
    /** Straight-line walk at walking speed, rounded up; the app's street path is not available to the widget. */
    val walkMinutes: Int,
    /** Active gifticons whose brand has a branch near the course ("기프티콘 2장 같이 써요"); 0 hides the line. */
    val gifticonCount: Int,
    /** Stops in walking order (place positions), for the map. */
    val stops: List<Coords>,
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
): NeighborhoodContent = NeighborhoodContent(here, stale = here == null, region = null, course = null, nearBranch = null, suggestions = emptyList())

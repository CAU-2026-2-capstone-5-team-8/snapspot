package com.capstone.snapspot.ui.home

import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.placeEnded
import com.capstone.snapspot.core.placesAround
import com.capstone.snapspot.core.untilLabel

/** Digits read with a final consonant: 영 일 삼 육 칠 팔. */
private const val DIGITS_WITH_BATCHIM = "013678"

/** "성수동" → "성수동이에요", "을지로3가" → "을지로3가예요". */
fun copula(word: String): String {
    val last = word.lastOrNull() ?: return word
    val batchim = when (last) {
        in '가'..'힣' -> (last - '가') % 28 != 0
        in '0'..'9' -> last in DIGITS_WITH_BATCHIM
        else -> false
    }
    return word + if (batchim) "이에요" else "예요"
}

/** The sentence on top of the home sheet. `count`, when set, is drawn on lime. */
data class Headline(val kicker: String?, val before: String, val count: String? = null, val after: String? = null) {
    val text: String get() = listOfNotNull(before, count, after).joinToString(" ")
}

fun homeHeadline(region: String?, near: Int, saved: Int, alertsOn: Boolean): Headline {
    val kicker = region?.let { "지금 ${copula(it)}" }
    return when {
        saved == 0 -> Headline(kicker, "가 보고 싶은 곳을 저장해 보세요")
        near > 0 -> Headline(kicker, "근처에 가 볼 곳이", "${near}곳", "있어요")
        alertsOn -> Headline(kicker, "저장한 곳 ${saved}곳")
        else -> Headline(kicker, "저장한 곳 ${saved}곳, 알림은 꺼져 있어요")
    }
}

/** Places the user is inside the alert radius of right now. Ended pop-ups never count. */
fun nearPlaces(places: List<Place>, here: Coords?, now: Long): Set<String> = placesAround(places, here, now)

/** "카페 · 10월 31일까지 · 창가 자리". */
fun placeMeta(p: Place, ended: Boolean): String =
    listOfNotNull(p.category.ifBlank { null }, if (ended) "운영 종료" else untilLabel(p.endDate), p.note.ifBlank { null }).joinToString(" · ")

/** The coupon row's second line: where to use it, or why it no longer alerts. */
fun couponMeta(item: CouponItem): String {
    val c = item.coupon
    return when {
        c.usedAt != null -> "사용한 기프티콘이에요"
        !item.active -> "기간이 지났어요"
        // The row's first line is the brand already.
        item.nearest != null -> "${c.benefit} · ${branchShortName(item.nearest.first, c.brand)} ${formatDistance(item.nearest.second)}"
        else -> listOfNotNull(c.benefit.ifBlank { null }, untilLabel(c.expiresAt)).joinToString(" · ").ifBlank { "유효기간 없음" }
    }
}

/** "성수동" → "성수동 코스"; the fallback "어니언 성수 근처" already reads as a name. */
fun bundleTitle(name: String): String = if (name.endsWith("근처")) name else "$name 코스"

/** Rows above the first place in the home list: headline, permission notice, bundle cards, tabs. */
fun listHeader(alertsOn: Boolean, bundles: Boolean): Int = 2 + (if (alertsOn) 0 else 1) + (if (bundles) 1 else 0)

/** Label of the per-place alert switch on a place's card. */
const val PLACE_ALERT_SWITCH = "이 장소 알림 받기"

/** Small chip on a place row whose alerts are off. */
const val PLACE_ALERT_OFF_CHIP = "알림 꺼짐"

/** One line under the switch, only while it is off. */
const val PLACE_ALERT_OFF_HINT = "이 장소에서는 알림이 오지 않아요"

/** Helper text under the card's switch; null while alerts are on. */
fun placeAlertHint(muted: Boolean): String? = if (muted) PLACE_ALERT_OFF_HINT else null

/** Label of the brand-level alert switch on a gifticon's screen: "스타벅스 알림 받기". */
fun couponAlertSwitch(brandName: String): String = "$brandName 알림 받기"

/** Small chip on a gifticon row whose brand's alerts are off. */
const val COUPON_ALERT_OFF_CHIP = "알림 꺼짐"

/** Under the brand switch while it is off: it covers every gifticon and branch of the brand. */
const val COUPON_ALERT_BRAND_OFF_HINT = "이 브랜드의 모든 기프티콘과 지점에서 알림이 오지 않아요"

/** Under a branch switch that is off while the brand is still on. */
const val COUPON_ALERT_BRANCH_OFF_HINT = "꺼 둔 지점 근처에서는 알림이 오지 않아요"

/** Spoken label of a branch's switch: "강남점 알림 받기". */
fun branchAlertLabel(branchName: String): String = "$branchName 알림 받기"

/** Hint under the brand switch; the brand being off wins over a branch being off. Null when nothing is muted. */
fun couponAlertHint(brandMuted: Boolean, branchMuted: Boolean): String? = when {
    brandMuted -> COUPON_ALERT_BRAND_OFF_HINT
    branchMuted -> COUPON_ALERT_BRANCH_OFF_HINT
    else -> null
}

/** A branch's alerts are off when the brand is off or the branch itself was turned off. */
fun branchAlertsOn(brandMuted: Boolean, regionId: String, mutedBranchIds: Set<String>): Boolean =
    !brandMuted && regionId !in mutedBranchIds

/** Above the suggestions in the places tab. */
const val TASTE_TITLE = "저장한 곳과 비슷한 근처 장소"

/** On a suggestion's card: why it showed up, when no save can be named ([com.capstone.snapspot.core.tasteReason]). */
const val TASTE_WHY = "저장한 곳들과 같은 종류의 장소라서 골랐어요"

/** Under the reason on a suggestion's card; no period, like the reason line above it. */
const val TASTE_SAVE_HINT = "저장하면 근처를 지날 때 알려 드려요"

/** On a suggestion's card: shows another place of the same taste, and fewer like this one. */
const val TASTE_DISLIKE = "별로예요, 다른 곳 보기"

/** A suggestion's second line: its category ("디저트카페"), never a score. */
fun suggestionMeta(s: Suggestion): String = s.category.ifBlank { "장소" }

/** Under the name on a suggestion's card: "카페 · 서울 성동구 연무장3길 14". */
fun suggestionPlaceLine(s: Suggestion): String = listOfNotNull(suggestionMeta(s), s.address.ifBlank { null }).joinToString(" · ")

/** The chip on the map: whether alerts can come, are resting, and how many places are registered. */
fun watchChipText(on: Boolean, registered: Boolean, watching: Int, pause: AlertMode): String = when {
    !on -> "알림 꺼짐 ›"
    pause == AlertMode.OFF -> "알림 꺼 둠 ›"
    pause == AlertMode.PAUSED -> "알림 쉬는 중 ›"
    registered -> "알림 ${watching}곳 ›"
    else -> "등록 확인 필요 ›"
}

/** The small line over an open course's walking time. Gifticon branches are counted apart, so the place count matches the course the user picked. */
fun courseStopsText(places: Int, gifticons: Int): String =
    if (gifticons == 0) "가 볼 곳 ${places}곳" else "장소 ${places}곳 · 기프티콘 ${gifticons}곳"

/** "메가MGC커피 성수역점" → "성수역점" on the brand's own gifticon screen; a name that is only the brand stays whole. */
fun branchShortName(name: String, brand: String): String = name.removePrefix(brand).trim().ifEmpty { name }

/** The 장소 list: nearest first when the position is known, ended places last, as used or expired gifticons are. */
fun homePlaceOrder(places: List<Place>, here: Coords?, now: Long): List<Place> {
    val near = if (here == null) places else places.sortedBy { distanceMeters(here, Coords(it.latitude, it.longitude)) }
    return near.sortedBy { placeEnded(it, now) }
}

/** The 장소 tab's count: places not ended, as the 기프티콘 tab counts usable gifticons. */
fun openPlaceCount(places: List<Place>, now: Long): Int = places.count { !placeEnded(it, now) }

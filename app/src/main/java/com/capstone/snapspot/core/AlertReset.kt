/**
 * Settings' 관리자 section (debug builds only): forgets which saved places and brands were alerted, so the same street
 * can be walked again and alert again, as a demo recording does.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place

/**
 * What a reset stamps on the saved places. The team's data contract (data/Repository.kt) has a call that sets a place's
 * alert time but none that clears it, so a reset sets the epoch: as long past as never, for every cooldown.
 */
const val ALERT_RESET_AT = 0L

/** What will not alert again yet: saved places within their cooldown, and brands within theirs. */
data class AlertRest(val places: Int, val brands: Int)

fun alertRest(places: List<Place>, coupons: List<Coupon>, now: Long): AlertRest = AlertRest(
    places = places.count { p -> p.lastNotifiedAt?.let { now - it < PLACE_COOLDOWN_MS } == true },
    brands = coupons.filter { c -> c.lastNotifiedAt?.let { now - it < BRAND_COOLDOWN_MS } == true }
        .map { brandKey(it.brand) }.toSet().size,
)

/** The folded section's value. */
fun alertRestValue(rest: AlertRest): String = when {
    rest.places == 0 && rest.brands == 0 -> "최근 알린 곳 없음"
    rest.brands == 0 -> "최근 알린 곳 ${rest.places}곳"
    rest.places == 0 -> "최근 알린 브랜드 ${rest.brands}개"
    else -> "최근 알린 곳 ${rest.places}곳 · 브랜드 ${rest.brands}개"
}

/** What the section says once the button has been pressed; `before`: what rested just before. */
fun alertResetDone(before: AlertRest): String =
    if (before.places == 0 && before.brands == 0) "초기화했어요. 최근 알린 곳은 원래 없었어요."
    else "초기화했어요. " + listOfNotNull(
        "장소 ${before.places}곳".takeIf { before.places > 0 },
        "브랜드 ${before.brands}개".takeIf { before.brands > 0 },
    ).joinToString(", ") + "에 다시 알림이 와요."

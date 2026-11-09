/**
 * One alert for a whole region: the coupons (any brands) and saved places around where the user just
 * arrived, instead of one alert per brand and per place. Pure, so tests cover every rule.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place

/** `coupons`: the soonest-expiring usable coupon of each brand near here, soonest first. */
data class Digest(val coupons: List<Coupon>, val places: List<Place>) {
    val size: Int get() = coupons.size + places.size
    val brandKeys: Set<String> get() = coupons.map { brandKey(it.brand) }.toSet()
}

/**
 * `nearBrandKeys`: brands with a registered branch within [REGION_RADIUS_M] of `entry`. A brand that
 * alerted recently stays out, and so does a place that ended or alerted recently.
 */
fun regionDigest(entry: Coords, places: List<Place>, coupons: List<Coupon>, nearBrandKeys: Set<String>, now: Long): Digest {
    val brandCoupons = nearBrandKeys
        .filterNot { brandCoolingDown(coupons, it, now) }
        .mapNotNull { couponsForBrand(coupons, it, now).firstOrNull() }
        .sortedWith(compareBy({ it.expiresAt ?: "9999" }, { it.id }))
    val nearPlaces = places
        .filter { suppressReason(it, now) == null && distanceMeters(entry, Coords(it.latitude, it.longitude)) <= REGION_RADIUS_M }
        .sortedBy { distanceMeters(entry, Coords(it.latitude, it.longitude)) }
    return Digest(brandCoupons, nearPlaces)
}

fun digestText(d: Digest): Pair<String, String> {
    val parts = listOfNotNull(
        d.coupons.size.takeIf { it > 0 }?.let { "쿠폰 ${it}장" },
        d.places.size.takeIf { it > 0 }?.let { "저장한 곳 ${it}곳" },
    )
    val names = d.coupons.map { "${it.brand} ${it.benefit}" } + d.places.map { it.name }
    val body = names.take(2).joinToString(", ") + if (names.size > 2) " 외 ${names.size - 2}개" else ""
    return "📍 근처예요: ${parts.joinToString(", ")}" to body
}

/** The most urgent coupon opens (its screen swipes through the rest), else the nearest place. */
fun digestLink(d: Digest): String =
    d.coupons.firstOrNull()?.let { "snapspot://coupon/${it.id}" } ?: "snapspot://place/${d.places.first().id}"

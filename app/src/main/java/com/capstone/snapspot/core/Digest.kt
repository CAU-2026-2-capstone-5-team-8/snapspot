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

/** True when a coupon or a place in the digest ends within [URGENT_DAYS] days. */
fun digestHasUrgent(d: Digest, now: Long): Boolean = d.coupons.any { isUrgent(it, now) } || d.places.any { isPlaceUrgent(it, now) }

private class Entry(val name: String, val label: String?, val days: Int)

/** Urgent items first, fewest days left first, then the rest in the digest's own order. */
private fun entries(d: Digest, now: Long): List<Entry> {
    val all = d.coupons.map { Entry("${it.brand} ${it.benefit}", couponDeadline(it, now), daysLeft(it, now) ?: Int.MAX_VALUE) } +
        d.places.map { Entry(it.name, placeDeadline(it, now), placeDaysLeft(it, now) ?: Int.MAX_VALUE) }
    val (urgent, rest) = all.partition { it.label != null }
    return urgent.sortedBy { it.days } + rest
}

/** The digest's names in that order, "이름(D-2)" when they end soon. */
fun digestNames(d: Digest, now: Long): List<String> = entries(d, now).map { withDeadline(it.name, it.label) }

fun digestText(d: Digest, now: Long): Pair<String, String> {
    val parts = listOfNotNull(
        d.coupons.size.takeIf { it > 0 }?.let { "기프티콘 ${it}장" },
        d.places.size.takeIf { it > 0 }?.let { "저장한 곳 ${it}곳" },
    )
    val names = digestNames(d, now)
    val body = names.take(2).joinToString(", ") + if (names.size > 2) " 외 ${names.size - 2}개" else ""
    return alertTitle("📍", "근처예요: ${parts.joinToString(", ")}", digestHasUrgent(d, now)) to body
}

/**
 * The most urgent item opens (a coupon wins a tie; a coupon's screen swipes through the rest). With
 * nothing urgent: the soonest-expiring coupon, else the nearest place.
 */
fun digestLink(d: Digest, now: Long): String {
    val coupon = d.coupons.filter { isUrgent(it, now) }.minByOrNull { daysLeft(it, now) ?: Int.MAX_VALUE }
    val place = d.places.filter { isPlaceUrgent(it, now) }.minByOrNull { placeDaysLeft(it, now) ?: Int.MAX_VALUE }
    val couponDays = coupon?.let { daysLeft(it, now) } ?: Int.MAX_VALUE
    val placeDays = place?.let { placeDaysLeft(it, now) } ?: Int.MAX_VALUE
    return when {
        place != null && (coupon == null || placeDays < couponDays) -> "snapspot://place/${place.id}"
        coupon != null -> "snapspot://coupon/${coupon.id}"
        else -> d.coupons.firstOrNull()?.let { "snapspot://coupon/${it.id}" } ?: "snapspot://place/${d.places.first().id}"
    }
}

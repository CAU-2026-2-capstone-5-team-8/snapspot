/**
 * Once a morning, everything that ends within [URGENT_DAYS] days, in one alert. The nearby alerts only reach the user
 * who walks past in time, and their limits can hold an ending item back; this one does not depend on where the user is
 * and counts toward no limit. Pure, so tests cover every rule; notify/MorningAlertService.kt posts it.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The hour it is asked for. Android may run the work later (a phone asleep), so it counts as morning until [MORNING_END_HOUR]. */
const val MORNING_HOUR = 9
const val MORNING_END_HOUR = 12

/** The system's clock may be set back a little between planning the work and running it. */
private const val EARLY_MS = 10 * 60_000L

private fun morningOf(day: LocalDate, zone: ZoneId): Long = day.atTime(MORNING_HOUR, 0).atZone(zone).toInstant().toEpochMilli()

fun dayOf(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

/** Whether an alert about the day ahead still makes sense at [now]. */
fun isMorning(now: Long, zone: ZoneId): Boolean {
    val day = dayOf(now, zone)
    return now >= morningOf(day, zone) - EARLY_MS && now < day.atTime(MORNING_END_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
}

/**
 * When the next one is due: today's if its time has not come, else tomorrow's. [afterRun]: the work has just run, so
 * one that ran a little early ([isMorning]) was today's already.
 */
fun nextMorning(now: Long, zone: ZoneId, afterRun: Boolean = false): Long {
    val day = dayOf(now, zone)
    val today = morningOf(day, zone)
    return if (now < today - (if (afterRun) EARLY_MS else 0)) today else morningOf(day.plusDays(1), zone)
}

/**
 * What the alert holds, or null when nothing ends soon: every usable gifticon and every place ending within
 * [URGENT_DAYS] days, soonest first, without the brands and places whose alerts are switched off.
 */
fun morningDigest(places: List<Place>, coupons: List<Coupon>, mutedPlaces: Set<String>, mutedBrands: Set<String>, now: Long): Digest? {
    val endingCoupons = coupons.filter { isUrgent(it, now) && !isBrandMuted(brandKey(it.brand), mutedBrands) }
        .sortedWith(compareBy({ it.expiresAt }, { it.id }))
    val endingPlaces = withoutMuted(places, mutedPlaces).filter { isPlaceUrgent(it, now) }
        .sortedWith(compareBy({ it.endDate }, { it.id }))
    return Digest(endingCoupons, endingPlaces).takeIf { it.size > 0 }
}

/** Names listed before "외 N개". */
private const val NAMES = 3

/** "⏰ 마감 임박 · 기프티콘 2장, 저장한 곳 1곳" and the soonest names with their deadlines. */
fun morningText(d: Digest, now: Long): Pair<String, String> {
    val parts = listOfNotNull(
        d.coupons.size.takeIf { it > 0 }?.let { "기프티콘 ${it}장" },
        d.places.size.takeIf { it > 0 }?.let { "저장한 곳 ${it}곳" },
    )
    val names = digestNames(d, now)
    val body = names.take(NAMES).joinToString(", ") + if (names.size > NAMES) " 외 ${names.size - NAMES}개" else ""
    return alertTitle("", parts.joinToString(", "), urgent = true) to body
}

/**
 * What the 기프티콘 widget shows on each page (곧 만료 list, 바로 쓰기 barcode, 이번 주 strip) and in its large
 * version. Pure, so the paging and day maths are tested on the JVM; `ui/widget/` only draws the result.
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Pages of the medium 기프티콘 widget, in order. */
enum class GifticonPage { SOON, USE_NOW, WEEK }

/** Rows of the 곧 만료 page (medium) and of the large widget's list. */
const val GIFTICON_ROWS_MEDIUM = 3
const val GIFTICON_ROWS_LARGE = 3

/** Days in the 이번 주 strip, today first. */
const val WEEK_DAYS = 7

/** A gifticon marked used stays in the list, checked, for this long, so a mistaken tap can be undone. */
const val USED_GRACE_MS = 24 * 60 * 60 * 1000L

data class GifticonRow(
    val id: String,
    val brand: String,
    val benefit: String,
    /** "D-3", "오늘까지", or null without an expiry date. */
    val dDay: String?,
    val urgent: Boolean,
    /** Marked used within [USED_GRACE_MS]: drawn checked and grey, tapping the check again undoes it. */
    val used: Boolean,
    /** The gift card number read on the phone, if any. Never sent anywhere. */
    val barcode: String?,
    val imageUri: String?,
)

private fun Coupon.row(now: Long, used: Boolean = false) =
    GifticonRow(id, brand, benefit, if (used) null else dDay(daysLeft(this, now)), !used && isUrgent(this, now), used, barcode, imageUri)

/** Active gifticons, soonest expiry first (no expiry date last, then oldest saved first). */
fun activeGifticons(coupons: List<Coupon>, now: Long): List<GifticonRow> =
    coupons.filter { isActive(it, now) }
        .sortedWith(compareBy({ it.expiresAt ?: "9999" }, { it.createdAt }))
        .map { it.row(now) }

/**
 * The 곧 만료 list: the soonest active gifticons, with the last row given to the gifticon marked used most recently
 * (within [USED_GRACE_MS]) so the check the user just tapped stays visible, checked, and can be undone.
 */
fun gifticonList(coupons: List<Coupon>, now: Long, limit: Int): List<GifticonRow> {
    if (limit <= 0) return emptyList()
    val recent = coupons.filter { it.usedAt != null && now - it.usedAt in 0 until USED_GRACE_MS }
        .maxByOrNull { it.usedAt!! }
        ?.row(now, used = true)
    val active = activeGifticons(coupons, now)
    return if (recent == null) active.take(limit) else active.take(limit - 1) + recent
}

/** The page after/before [page], wrapping around. */
fun nextPage(page: Int, count: Int): Int = if (count <= 0) 0 else Math.floorMod(page + 1, count)
fun prevPage(page: Int, count: Int): Int = if (count <= 0) 0 else Math.floorMod(page - 1, count)

/** A stored index brought back into 0 until [count] (the list may have shrunk since it was saved). */
fun wrapIndex(index: Int, count: Int): Int = if (count <= 0) 0 else Math.floorMod(index, count)

/** One day of the 이번 주 strip. [date] is YYYY-MM-DD; [weekday] is "월".."일". */
data class WeekDay(
    val date: String,
    val weekday: String,
    val dayOfMonth: Int,
    /** Active gifticons whose last day is this day (dots under the day, at most a few). */
    val count: Int,
    /** Any of them is urgent: the dots are red. */
    val urgent: Boolean,
)

private val WEEKDAYS = listOf("월", "화", "수", "목", "금", "토", "일")

fun today(now: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

/** [WEEK_DAYS] days starting today, each with the active gifticons that end that day. */
fun weekStrip(coupons: List<Coupon>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<WeekDay> {
    val start = today(now, zone)
    val active = coupons.filter { isActive(it, now) }
    return (0 until WEEK_DAYS).map { i ->
        val d = start.plusDays(i.toLong())
        val key = d.toString()
        val ending = active.filter { it.expiresAt == key }
        WeekDay(key, WEEKDAYS[d.dayOfWeek.value - 1], d.dayOfMonth, ending.size, ending.any { isUrgent(it, now) })
    }
}

/** Active gifticons whose last day is [date] (YYYY-MM-DD), oldest saved first. */
fun gifticonsOn(coupons: List<Coupon>, date: String, now: Long): List<GifticonRow> =
    coupons.filter { isActive(it, now) && it.expiresAt == date }.sortedBy { it.createdAt }.map { it.row(now) }

/** "수요일" for the selected day's caption. */
fun weekdayName(date: String): String = runCatching { WEEKDAYS[LocalDate.parse(date).dayOfWeek.value - 1] + "요일" }.getOrDefault("")

/** The strip opens on the first day that has something ending, or today when nothing ends this week. */
fun firstBusyDay(strip: List<WeekDay>): Int = strip.indexOfFirst { it.count > 0 }.coerceAtLeast(0)

/** A gift card number in groups of four for reading out at the counter: "8102 4471 2093". */
fun groupedCode(code: String): String = code.filter { it.isLetterOrDigit() }.chunked(4).joinToString(" ")

/** Most list rows any widget shows, however tall the launcher makes it. */
const val GIFTICON_ROWS_MAX = 6

/**
 * How many rows of [rowDp] fit in [availableDp], kept between [min] and [max]: the launcher decides the widget's
 * height, and a tall widget should show more instead of leaving a blank block.
 */
fun rowsThatFit(availableDp: Float, rowDp: Float, min: Int, max: Int): Int =
    if (rowDp <= 0f) min else (availableDp / rowDp).toInt().coerceIn(min, max)

/** "오늘", "내일", or the weekday ("화요일") for a day in the 이번 주 strip. */
fun dayLabel(date: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return ""
    return when (d.toEpochDay() - today(now, zone).toEpochDay()) {
        0L -> "오늘"
        1L -> "내일"
        else -> weekdayName(date)
    }
}

/** One day of the 이번 주 list: the strip offset, its label, and the active gifticons ending that day. */
data class DayGroup(val offset: Int, val date: String, val label: String, val rows: List<GifticonRow>)

/** Every day of the strip that has something ending, in order. */
fun weekGroups(coupons: List<Coupon>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<DayGroup> =
    weekStrip(coupons, now, zone).withIndex()
        .filter { it.value.count > 0 }
        .map { (i, day) -> DayGroup(i, day.date, dayLabel(day.date, now, zone), gifticonsOn(coupons, day.date, now)) }

/** The active gifticon that expires first after this week, for "다음 만료" when nothing ends this week. */
fun nextExpiry(coupons: List<Coupon>, now: Long): GifticonRow? =
    activeGifticons(coupons, now).firstOrNull { coupons.firstOrNull { c -> c.id == it.id }?.expiresAt != null }

/** "12월 3일" from YYYY-MM-DD, or "" when unparsable. */
fun monthDay(date: String?): String =
    runCatching { LocalDate.parse(date).let { "${it.monthValue}월 ${it.dayOfMonth}일" } }.getOrDefault("")

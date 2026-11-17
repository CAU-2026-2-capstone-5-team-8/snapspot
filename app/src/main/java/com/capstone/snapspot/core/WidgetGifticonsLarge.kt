/**
 * The choices the 기프티콘 widget makes from its stored state: which list the large version shows, which row is
 * selected, which day of the strip is open. Pure, next to [gifticonList] and [weekStrip].
 */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import java.time.ZoneId

/** The two chips of the large 기프티콘 widget. */
enum class GifticonFilter { SOON, WEEK }

/** The stored chip (its ordinal), [GifticonFilter.SOON] when unset or unknown. */
fun gifticonFilter(stored: Int?): GifticonFilter = GifticonFilter.entries.getOrNull(stored ?: 0) ?: GifticonFilter.SOON

/** The stored page (its ordinal), the first page when unset or unknown. */
fun gifticonPage(stored: Int?): GifticonPage = GifticonPage.entries.getOrNull(stored ?: 0) ?: GifticonPage.SOON

/**
 * Gifticons whose last day is in the 이번 주 strip, by the same rule as [gifticonList]: soonest first, the last row
 * kept for the one marked used most recently so a check can still be undone.
 */
fun weekGifticons(coupons: List<Coupon>, now: Long, limit: Int, zone: ZoneId = ZoneId.systemDefault()): List<GifticonRow> {
    val days = weekStrip(coupons, now, zone).map { it.date }.toSet()
    val inWeek = coupons.filter { it.expiresAt in days }
    return gifticonList(inWeek, now, limit)
}

/** The large widget's list for [filter]. */
fun largeGifticons(coupons: List<Coupon>, now: Long, filter: GifticonFilter, limit: Int = GIFTICON_ROWS_LARGE): List<GifticonRow> =
    when (filter) {
        GifticonFilter.SOON -> gifticonList(coupons, now, limit)
        GifticonFilter.WEEK -> weekGifticons(coupons, now, limit)
    }

/**
 * The row whose barcode the large widget shows: the stored one while it is listed and not used, else the first
 * unused row. Null when every row is used or the list is empty.
 */
fun selectedGifticon(rows: List<GifticonRow>, selectedId: String?): GifticonRow? =
    rows.firstOrNull { it.id == selectedId && !it.used } ?: rows.firstOrNull { !it.used }

/** The open day of the 이번 주 strip: the stored offset if valid, else [firstBusyDay]. */
fun weekDayIndex(stored: Int?, strip: List<WeekDay>): Int =
    if (stored != null && stored in strip.indices) stored else firstBusyDay(strip)

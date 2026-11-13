package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WidgetGifticonsLargeTest {
    // NOW is 2026-10-10 (a Saturday) 12:00; the strip runs 10-10 .. 10-16.

    @Test
    fun `stored chip and page fall back to the first one`() {
        assertEquals(GifticonFilter.SOON, gifticonFilter(null))
        assertEquals(GifticonFilter.WEEK, gifticonFilter(1))
        assertEquals(GifticonFilter.SOON, gifticonFilter(7))
        assertEquals(GifticonPage.SOON, gifticonPage(null))
        assertEquals(GifticonPage.WEEK, gifticonPage(2))
        assertEquals(GifticonPage.SOON, gifticonPage(-1))
    }

    @Test
    fun `this week lists only gifticons ending in the strip, soonest first`() {
        val coupons = listOf(
            coupon("later", expiresAt = "2026-10-20"),
            coupon("sun", expiresAt = "2026-10-11"),
            coupon("fri", expiresAt = "2026-10-16"),
            coupon("none"),
            coupon("used", expiresAt = "2026-10-12", usedAt = NOW - 1_000),
            coupon("usedLater", expiresAt = "2026-10-25", usedAt = NOW - 1_000),
        )
        val week = largeGifticons(coupons, NOW, GifticonFilter.WEEK)
        assertEquals(listOf("sun", "fri", "used"), week.map { it.id })
        assertEquals(listOf("sun", "fri", "later"), largeGifticons(coupons, NOW, GifticonFilter.SOON).map { it.id })
    }

    @Test
    fun `the selected row is the stored one unless it was used`() {
        val rows = gifticonList(
            listOf(coupon("a", expiresAt = "2026-10-12"), coupon("b", expiresAt = "2026-10-13"), coupon("u", usedAt = NOW - 1)),
            NOW, limit = 3,
        )
        assertEquals("b", selectedGifticon(rows, "b")?.id)
        assertEquals("a", selectedGifticon(rows, "u")?.id)
        assertEquals("a", selectedGifticon(rows, "gone")?.id)
        assertEquals("a", selectedGifticon(rows, null)?.id)
        assertNull(selectedGifticon(rows.filter { it.used }, null))
    }

    @Test
    fun `the open day is the stored one, else the first busy day`() {
        val strip = weekStrip(listOf(coupon("x", expiresAt = "2026-10-13")), NOW)
        assertEquals(3, weekDayIndex(null, strip))
        assertEquals(5, weekDayIndex(5, strip))
        assertEquals(3, weekDayIndex(9, strip))
    }
}

package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WidgetGifticonsTest {
    // NOW is 2026-10-10 (a Saturday) 12:00.

    @Test
    fun `the list puts the soonest first and keeps a just-used gifticon checked at the end`() {
        val list = gifticonList(
            listOf(
                coupon("late", expiresAt = "2026-10-30"),
                coupon("soon", expiresAt = "2026-10-12"),
                coupon("used", expiresAt = "2026-10-11", usedAt = NOW - 60_000),
                coupon("old-used", expiresAt = "2026-10-11", usedAt = NOW - USED_GRACE_MS - 1),
            ),
            NOW, limit = 3,
        )
        assertEquals(listOf("soon", "late", "used"), list.map { it.id })
        assertTrue(list.last().used)
        assertNull(list.last().dDay)
        assertFalse(list.last().urgent)
        assertTrue(list.first().urgent)
    }

    @Test
    fun `a just-used gifticon takes the last row even when the list is full`() {
        val list = gifticonList(
            listOf(
                coupon("a", expiresAt = "2026-10-12"),
                coupon("b", expiresAt = "2026-10-13"),
                coupon("c"),
                coupon("older", usedAt = NOW - 10_000),
                coupon("used", usedAt = NOW - 1),
            ),
            NOW, limit = 3,
        )
        assertEquals(listOf("a", "b", "used"), list.map { it.id })
    }

    @Test
    fun `pages wrap both ways`() {
        assertEquals(1, nextPage(0, 3))
        assertEquals(0, nextPage(2, 3))
        assertEquals(2, prevPage(0, 3))
        assertEquals(0, nextPage(5, 0))
        assertEquals(1, wrapIndex(4, 3))
        assertEquals(2, wrapIndex(-1, 3))
    }

    @Test
    fun `the week strip starts today and dots the days something ends`() {
        val strip = weekStrip(
            listOf(
                coupon("mon", expiresAt = "2026-10-12"),
                coupon("mon2", expiresAt = "2026-10-12"),
                coupon("fri", expiresAt = "2026-10-16"),
                coupon("next-week", expiresAt = "2026-10-17"),
                coupon("used", expiresAt = "2026-10-13", usedAt = 1),
            ),
            NOW,
        )
        assertEquals(7, strip.size)
        assertEquals("2026-10-10", strip[0].date)
        assertEquals("토", strip[0].weekday)
        assertEquals(10, strip[0].dayOfMonth)
        assertEquals("월", strip[2].weekday)
        assertEquals(2, strip[2].count)
        assertTrue(strip[2].urgent)
        assertEquals(0, strip[3].count)
        assertEquals(1, strip[6].count)
        assertFalse(strip[6].urgent)
        assertEquals(2, firstBusyDay(strip))
    }

    @Test
    fun `an empty week opens on today`() {
        assertEquals(0, firstBusyDay(weekStrip(emptyList(), NOW)))
    }

    @Test
    fun `gifticons on a day are the active ones ending that day`() {
        val c = listOf(coupon("a", expiresAt = "2026-10-12"), coupon("b", expiresAt = "2026-10-13"), coupon("u", expiresAt = "2026-10-12", usedAt = 1))
        assertEquals(listOf("a"), gifticonsOn(c, "2026-10-12", NOW).map { it.id })
        assertEquals("월요일", weekdayName("2026-10-12"))
    }

    @Test
    fun `gift card numbers are read in groups of four`() {
        assertEquals("8102 4471 2093", groupedCode("810244712093"))
        assertEquals("1234 5", groupedCode("12-34 5"))
    }
}

class WidgetGifticonsFillTest {
    @Test
    fun `rows grow with the height but stay in range`() {
        assertEquals(3, rowsThatFit(40f, 31f, 3, 6))
        assertEquals(4, rowsThatFit(130f, 31f, 3, 6))
        assertEquals(6, rowsThatFit(900f, 31f, 3, 6))
        assertEquals(3, rowsThatFit(100f, 0f, 3, 6))
    }

    @Test
    fun `days are today, tomorrow, then weekdays`() {
        assertEquals("오늘", dayLabel("2026-10-10", NOW))
        assertEquals("내일", dayLabel("2026-10-11", NOW))
        assertEquals("월요일", dayLabel("2026-10-12", NOW))
    }

    @Test
    fun `the week list groups every day with something ending`() {
        val groups = weekGroups(
            listOf(
                coupon("sun", expiresAt = "2026-10-11"),
                coupon("tue1", expiresAt = "2026-10-13"),
                coupon("tue2", expiresAt = "2026-10-13"),
                coupon("later", expiresAt = "2026-10-30"),
            ),
            NOW,
        )
        assertEquals(listOf("내일", "화요일"), groups.map { it.label })
        assertEquals(listOf(1, 3), groups.map { it.offset })
        assertEquals(listOf("tue1", "tue2"), groups[1].rows.map { it.id })
    }

    @Test
    fun `next expiry skips gifticons without a date`() {
        val next = nextExpiry(listOf(coupon("none"), coupon("dec", expiresAt = "2026-12-03"), coupon("used", expiresAt = "2026-11-01", usedAt = 1)), NOW)
        assertEquals("dec", next?.id)
        assertEquals("12월 3일", monthDay("2026-12-03"))
        assertNull(nextExpiry(listOf(coupon("none")), NOW))
    }
}

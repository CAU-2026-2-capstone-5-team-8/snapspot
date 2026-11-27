package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** NOW is 2026-10-10. */
class MorningAlertTest {
    private val seoul = ZoneId.of("Asia/Seoul")
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 11, day, hour, minute).atZone(seoul).toInstant().toEpochMilli()

    @Test
    fun `it is planned for nine in the morning, today's or the next day's`() {
        assertEquals(at(26, 9), nextMorning(at(26, 0, 30), seoul))
        assertEquals(at(26, 9), nextMorning(at(26, 8, 0), seoul))
        assertEquals(at(27, 9), nextMorning(at(26, 9), seoul))
        assertEquals(at(27, 9), nextMorning(at(26, 23, 59), seoul))
    }

    @Test
    fun `work that runs a little early is today's, and the next one is tomorrow's`() {
        assertTrue(isMorning(at(26, 8, 55), seoul))
        assertEquals(at(27, 9), nextMorning(at(26, 8, 55), seoul, afterRun = true))
        assertEquals(at(27, 9), nextMorning(at(26, 8, 50), seoul, afterRun = true))
        // Too early to count (the clock or the time zone was changed): it runs again at nine.
        assertFalse(isMorning(at(26, 8, 49), seoul))
        assertEquals(at(26, 9), nextMorning(at(26, 8, 49), seoul, afterRun = true))
    }

    @Test
    fun `opening the app or switching it on just before nine still plans today's`() {
        assertEquals(at(26, 9), nextMorning(at(26, 8, 55), seoul))
        assertEquals(at(26, 9), nextMorning(at(26, 9) - 1, seoul))
        assertEquals(at(27, 9), nextMorning(at(26, 9, 5), seoul))
    }

    @Test
    fun `work that runs late still counts until noon`() {
        assertTrue(isMorning(at(26, 11, 59), seoul))
        assertFalse(isMorning(at(26, 12), seoul))
        assertFalse(isMorning(at(26, 8, 49), seoul))
        assertFalse(isMorning(at(26, 22), seoul))
    }

    @Test
    fun `the hour is the phone's own, also where a day is not 24 hours`() {
        val newYork = ZoneId.of("America/New_York")
        val saturday = LocalDateTime.of(2026, 10, 31, 9, 30).atZone(newYork).toInstant().toEpochMilli()
        val sunday = nextMorning(saturday, newYork) // the clocks go back that night
        assertEquals(LocalDate.of(2026, 11, 1), dayOf(sunday, newYork))
        assertEquals(24 * 60 + 30, ((sunday - saturday) / 60_000).toInt())
    }

    @Test
    fun `it holds what ends within three days, soonest first`() {
        val d = morningDigest(
            listOf(place(id = "late", endDate = "2026-10-14"), place(id = "p2", endDate = "2026-10-12"), place(id = "p0", endDate = "2026-10-10"), place(id = "open"), place(id = "over", endDate = "2026-10-09")),
            listOf(
                coupon(id = "c3", expiresAt = "2026-10-13"), coupon(id = "c1", expiresAt = "2026-10-11"), coupon(id = "far", expiresAt = "2026-10-14"),
                coupon(id = "used", expiresAt = "2026-10-11", usedAt = 1), coupon(id = "none"), coupon(id = "gone", expiresAt = "2026-10-09"),
            ),
            emptySet(), emptySet(), NOW,
        )!!
        assertEquals(listOf("c1", "c3"), d.coupons.map { it.id })
        assertEquals(listOf("p0", "p2"), d.places.map { it.id })
    }

    @Test
    fun `every gifticon counts, also two of one brand`() {
        val d = morningDigest(emptyList(), listOf(coupon(id = "a", expiresAt = "2026-10-11"), coupon(id = "b", expiresAt = "2026-10-12")), emptySet(), emptySet(), NOW)!!
        assertEquals(2, d.coupons.size)
    }

    @Test
    fun `what the user switched off is left out, and nothing is no alert`() {
        val places = listOf(place(id = "p", endDate = "2026-10-11"))
        val coupons = listOf(coupon(id = "c", brand = "스타벅스", expiresAt = "2026-10-11"))
        assertEquals(1, morningDigest(places, coupons, setOf("p"), emptySet(), NOW)!!.size)
        assertEquals(1, morningDigest(places, coupons, emptySet(), setOf(brandKey("스타벅스")), NOW)!!.size)
        assertNull(morningDigest(places, coupons, setOf("p"), setOf(brandKey("스타벅스")), NOW))
        assertNull(morningDigest(listOf(place(id = "open")), emptyList(), emptySet(), emptySet(), NOW))
    }

    @Test
    fun `the text counts both kinds and names the soonest three`() {
        val places = listOf(place(id = "p", name = "향수 팝업", endDate = "2026-10-10"))
        val coupons = (1..3).map { coupon(id = "c$it", brand = "스타벅스", benefit = "라떼 $it", expiresAt = "2026-10-1$it") }
        val (title, body) = morningText(morningDigest(places, coupons, emptySet(), emptySet(), NOW)!!, NOW)
        assertEquals("⏰ 마감 임박 · 기프티콘 3장, 저장한 곳 1곳", title)
        assertEquals("향수 팝업(오늘 종료), 스타벅스 라떼 1(D-1), 스타벅스 라떼 2(D-2) 외 1개", body)
    }

    @Test
    fun `one item is said alone, without a count of the rest`() {
        val d = morningDigest(emptyList(), listOf(coupon(id = "c", brand = "이디야", benefit = "아메리카노", expiresAt = "2026-10-10")), emptySet(), emptySet(), NOW)!!
        assertEquals("⏰ 마감 임박 · 기프티콘 1장" to "이디야 아메리카노(오늘 만료)", morningText(d, NOW))
        assertEquals("snapspot://coupon/c", digestLink(d, NOW))
    }
}

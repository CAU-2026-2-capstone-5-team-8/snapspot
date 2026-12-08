package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScheduleTest {
    private val min = 60_000L

    /** A point `meters` north of (0, 0): legs of a known length. */
    private fun north(meters: Double) = Coords(Math.toDegrees(meters / 6_371_000.0), 0.0)

    /** 700m straight is 13 minutes on foot: × 1.3 for streets, 70m a minute. */
    private val leg700 = 700 * DETOUR_FACTOR / WALK_M_PER_MIN * 60

    @Test
    fun `walks and stays add up stop by stop`() {
        val visits = schedule(departAt = 0, legs = listOf(600.0, 300.0), stays = listOf(40, 60))
        assertEquals(listOf(Visit(10 * min, 50 * min), Visit(55 * min, 115 * min)), visits)
    }

    @Test
    fun `an empty course has no visits`() {
        assertEquals(emptyList<Visit>(), schedule(0, emptyList(), emptyList()))
        assertEquals(emptyList<Double>(), legSeconds(null, emptyList()))
        assertEquals(emptyList<Double>(), legSeconds(north(0.0), emptyList()))
    }

    @Test
    fun `a leg and a stay are needed for every stop`() {
        assertThrows(IllegalArgumentException::class.java) { schedule(0, listOf(60.0), emptyList()) }
    }

    @Test
    fun `a course past midnight keeps counting`() {
        val elevenPm = 23 * 60 * min
        val visits = schedule(elevenPm, listOf(1800.0, 600.0), listOf(60, 30))
        assertEquals(elevenPm + 30 * min, visits[0].arriveAt)
        assertEquals(24 * 60 * min + 40 * min, visits[1].arriveAt)
    }

    @Test
    fun `legs use the home card's walking estimate`() {
        val legs = legSeconds(north(0.0), listOf(north(700.0), north(1400.0)))
        assertEquals(2, legs.size)
        assertEquals(leg700, legs[0], 1.0)
        assertEquals(leg700, legs[1], 1.0)
    }

    @Test
    fun `without a start the course begins at its first place`() {
        val legs = legSeconds(null, listOf(north(0.0), north(700.0)))
        assertEquals(0.0, legs[0])
        assertEquals(leg700, legs[1], 1.0)
        assertEquals(listOf(0.0), legSeconds(null, listOf(north(0.0))))
    }

    @Test
    fun `legs stretch to the street path's total and keep their proportions`() {
        val legs = legSeconds(north(0.0), listOf(north(300.0), north(1200.0)), totalSeconds = 2000)
        assertEquals(2000.0, legs.sum(), 0.001)
        assertEquals(500.0, legs[0], 1.0)
        assertEquals(1500.0, legs[1], 1.0)
    }

    @Test
    fun `a total cannot stretch a course that does not move`() {
        assertEquals(listOf(0.0), legSeconds(null, listOf(north(0.0)), totalSeconds = 600))
    }

    @Test
    fun `stays follow the category Gemini reads from a screenshot`() {
        assertEquals(60, stayMinutes("식당"))
        assertEquals(90, stayMinutes("술집"))
        assertEquals(40, stayMinutes("카페"))
        assertEquals(40, stayMinutes("디저트"))
        assertEquals(60, stayMinutes("전시"))
        assertEquals(40, stayMinutes("관광"))
        assertEquals(STAY_DEFAULT_MIN, stayMinutes("팝업"))
        assertEquals(STAY_DEFAULT_MIN, stayMinutes("쇼핑"))
        assertEquals(STAY_DEFAULT_MIN, stayMinutes("기타"))
    }

    @Test
    fun `stays follow the last level of a Kakao category`() {
        assertEquals(60, stayMinutes("한식"))
        assertEquals(40, stayMinutes("커피전문점"))
        assertEquals(40, stayMinutes("제과,베이커리"))
        assertEquals(60, stayMinutes("미술관"))
        // A bar that also serves food is a bar.
        assertEquals(90, stayMinutes("호프,요리주점"))
    }

    @Test
    fun `every kind of restaurant Kakao has lasts a meal`() {
        assertEquals(emptyList<String>(), KAKAO_MEALS.filter { stayMinutes(shortCategory(it)) != 60 })
        assertEquals(emptyList<String>(), KAKAO_BARS.filter { stayMinutes(shortCategory(it)) != 90 })
        assertEquals(emptyList<String>(), KAKAO_CAFES.filter { stayMinutes(shortCategory(it)) != 40 })
        assertEquals(emptyList<String>(), KAKAO_SNACKS.filter { stayMinutes(shortCategory(it)) != STAY_DEFAULT_MIN })
    }

    @Test
    fun `a Kakao kind is saved by its own name`() {
        val kinds = KAKAO_MEALS + KAKAO_BARS + KAKAO_CAFES + KAKAO_SNACKS + KAKAO_NOT_FOOD
        assertEquals(kinds.map { it.substringAfterLast(" > ") }, kinds.map { shortCategory(it) })
        assertEquals("음식점", shortCategory("음식점"))
        assertEquals("", shortCategory(""))
    }

    @Test
    fun `a chain is saved by its kind, not by a brand that says nothing or something else`() {
        assertEquals(KAKAO_BRANDS, KAKAO_BRANDS.mapValues { shortCategory(it.key) })
        assertEquals(60, stayMinutes(shortCategory("음식점 > 패스트푸드 > 맥도날드")))
        assertEquals(40, stayMinutes(shortCategory("음식점 > 카페 > 커피전문점 > 스타벅스")))
        assertEquals(90, stayMinutes(shortCategory("음식점 > 술집 > 호프,요리주점 > 생활맥주")))
        // Outside 음식점 the last level is kept as it is.
        assertEquals("GS25", shortCategory("가정,생활 > 편의점 > GS25"))
    }

    @Test
    fun `a kind Kakao adds later counts as the kind above it`() {
        assertEquals("한식", shortCategory("음식점 > 한식 > 처음 보는 분류"))
        assertEquals("처음 보는 분류", shortCategory("음식점 > 처음 보는 분류"))
    }

    @Test
    fun `an unknown or blank category gets the default`() {
        assertEquals(STAY_DEFAULT_MIN, stayMinutes(""))
        assertEquals(STAY_DEFAULT_MIN, stayMinutes("문구점"))
    }

    @Test
    fun `the user's stays replace every kind, gifticons and the rest too`() {
        val mine = StayTimes(bar = 120, meal = 50, cafe = 70, show = 150, sight = 100, coupon = 20, other = 60)
        assertEquals(120, stayMinutes("호프,요리주점", stays = mine))
        assertEquals(50, stayMinutes("한식", stays = mine))
        assertEquals(70, stayMinutes("디저트", stays = mine))
        assertEquals(150, stayMinutes("미술관", stays = mine))
        assertEquals(100, stayMinutes("관광", stays = mine))
        assertEquals(100, stayMinutes("공원", stays = mine))
        assertEquals(60, stayMinutes("쇼핑", stays = mine))
        assertEquals(60, stayMinutes("", stays = mine))
        assertEquals(20, stayMinutes("식당", isCoupon = true, stays = mine))
    }

    @Test
    fun `a set stay stays between ten minutes and three hours on a ten-minute mark`() {
        assertEquals(STAY_SET_MIN, clampStay(0))
        assertEquals(STAY_SET_MAX, clampStay(999))
        assertEquals(40, clampStay(44))
        assertEquals(50, clampStay(45))
        assertEquals(90, clampStay(90))
    }

    @Test
    fun `a gifticon branch is a short stop whatever it is called`() {
        assertEquals(STAY_COUPON_MIN, stayMinutes("", isCoupon = true))
        assertEquals(STAY_COUPON_MIN, stayMinutes("식당", isCoupon = true))
        assertTrue(STAY_COUPON_MIN < STAY_DEFAULT_MIN)
    }

    @Test
    fun `times round to the nearest five minutes`() {
        assertEquals(10 * min, roundedTime(12 * min))
        assertEquals(15 * min, roundedTime(13 * min))
        assertEquals(15 * min, roundedTime(12 * min + 30_000))
        assertEquals(0, roundedTime(2 * min))
        assertEquals(60 * min, roundedTime(58 * min))
    }
}

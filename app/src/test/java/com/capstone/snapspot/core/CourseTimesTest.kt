package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId

class CourseTimesTest {
    private val zone = ZoneId.of("Asia/Seoul")

    /** `n` places 700m apart going north: 13 minutes on foot between two. */
    private fun north(vararg categories: String): List<Place> = categories.mapIndexed { i, c ->
        place(id = "p$i", category = c, latitude = 37.5 + i * Math.toDegrees(700 / 6_371_000.0), longitude = 127.0)
    }

    private fun at(hour: Int, minute: Int, second: Int = 0) =
        LocalDateTime.of(2026, 11, 26, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun Place.at() = Coords(latitude, longitude)

    @Test
    fun `a longer café stay from the settings moves the next stops later`() {
        val t = courseTimes(north("카페", "전시"), at(10, 30), null, emptyList(), zone, StayTimes(cafe = 90))!!
        assertEquals(listOf(StopTime(0, 90), StopTime(103, 60)), t.stops)
    }

    @Test
    fun `times start at the first place and add up`() {
        val t = courseTimes(north("카페", "전시", "쇼핑"), at(10, 30), null, emptyList(), zone)!!
        assertEquals(10 * 60 + 30, t.startMinute)
        assertEquals(listOf(StopTime(0, 40), StopTime(53, 60), StopTime(126, 30)), t.stops)
        assertEquals(26, t.walkMinutes)
        assertEquals(10 * 60 + 30 + 156, t.endMinute)
    }

    @Test
    fun `the street path's time stretches the walk`() {
        val t = courseTimes(north("카페", "카페", "카페"), at(10, 30), 40 * 60, emptyList(), zone)!!
        assertEquals(40, t.walkMinutes)
        assertEquals(listOf(0, 60, 120), t.stops.map { it.after })
    }

    @Test
    fun `a restaurant reached at a meal time says so, and why when it was moved there`() {
        val places = north("카페", "식당", "식당")
        val t = courseTimes(places, at(10, 40), null, listOf(MealFit("p1", "점심")), zone)!!
        assertEquals(StopTime(53, 60, "점심", moved = true), t.stops[1])
        assertEquals(StopTime(126, 60, "점심", moved = false), t.stops[2], "12:46, but not the one moved")
        assertNull(t.stops[0].meal, "a café is not a meal")
    }

    @Test
    fun `a reason that no longer holds is left out`() {
        val places = north("카페", "식당")
        assertEquals(StopTime(53, 60), courseTimes(places, at(14, 0), null, listOf(MealFit("p1", "점심")), zone)!!.stops[1])
        val dinner = courseTimes(places, at(17, 0), null, listOf(MealFit("p1", "점심")), zone)!!.stops[1]
        assertEquals("저녁", dinner.meal)
        assertFalse(dinner.moved, "it was moved for lunch")
    }

    @Test
    fun `seconds do not move the times`() {
        val places = north("카페", "카페")
        for (second in listOf(0, 29, 31, 59)) {
            val t = courseTimes(places, at(10, 30, second), null, emptyList(), zone)!!
            assertEquals(0, t.stops[0].after)
            assertEquals(if (second < 30) 630 else 631, t.startMinute)
            val real = at(10, 30, second) + schedule(0, legSeconds(null, places.map { it.at() }), listOf(40, 40))[1].arriveAt
            val shown = at(0, 0) + (t.startMinute + t.stops[1].after) * 60_000L
            assertTrue(kotlin.math.abs(real - shown) <= 30_000, "$second")
        }
    }

    @Test
    fun `one place has no order to time, and a course of more than a day is not timed`() {
        assertNull(courseTimes(north("카페"), at(10, 30), null, emptyList(), zone))
        assertNull(courseTimes(emptyList(), at(10, 30), null, emptyList(), zone))
        assertNull(courseTimes(north("카페", "카페"), at(10, 30), 25 * 3600, emptyList(), zone))
    }

    @Test
    fun `the walk to the first place and gifticon stops are not in the shared walk`() {
        val places = north("카페", "카페", "카페").map { it.at() }
        val here = Coords(37.49, 127.0)
        val alone = placeWalkSeconds(null, places, places, null)
        assertEquals(26 * 60, alone)
        assertEquals(alone, placeWalkSeconds(here, places, places, null))
        val branch = Coords(37.5 + 0.003, 127.004)
        assertEquals(alone, placeWalkSeconds(here, listOf(places[0], branch, places[1], places[2]), places, null))
    }

    @Test
    fun `the shared walk keeps the street path's pace`() {
        val places = north("카페", "카페", "카페").map { it.at() }
        val here = Coords(37.49, 127.0)
        val estimate = legSeconds(here, places).sum()
        val slower = placeWalkSeconds(here, places, places, (estimate * 1.5).toInt())
        assertTrue(slower in 39 * 60 - 2..39 * 60 + 2, "$slower")
        assertEquals(0, placeWalkSeconds(null, listOf(places[0]), listOf(places[0]), 0))
    }

    @Test
    fun `minutes read the way the course screen says them, past midnight too`() {
        assertEquals("오전 10:30", minuteText(630))
        assertEquals("오후 12:10", minuteText(12 * 60 + 12))
        assertEquals("오전 12:00", minuteText(0))
        assertEquals("오전 12:05", minuteText(24 * 60 + 5))
        assertEquals("오전 12:00", minuteText(24 * 60 - 1))
        assertEquals("오후 11:55", minuteText(24 * 60 - 4))
    }
}

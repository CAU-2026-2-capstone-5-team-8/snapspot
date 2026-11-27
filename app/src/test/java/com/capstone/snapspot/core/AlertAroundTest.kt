package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AlertAroundTest {
    // place() sits at 37.5447, 127.0582 with a 200 m radius.
    private val inside = Coords(37.5450, 127.0585) // ~40 m away
    private val outside = Coords(37.5547, 127.0582) // ~1.1 km away

    @Test
    fun `counts places whose radius holds the kept position`() {
        val places = listOf(place("a"), place("b", latitude = 37.5449), place("far", latitude = 37.60))
        assertEquals(2, aroundCount(places, inside, fixAt = NOW - 60_000, now = NOW))
        assertEquals(0, aroundCount(places, outside, fixAt = NOW - 60_000, now = NOW))
    }

    @Test
    fun `ended places do not count`() {
        assertEquals(0, aroundCount(listOf(place(endDate = "2026-10-09")), inside, NOW, NOW))
    }

    @Test
    fun `a stale or missing position gives no number`() {
        assertNull(aroundCount(listOf(place()), inside, fixAt = NOW - AROUND_STALE_MS - 1, now = NOW))
        assertEquals(1, aroundCount(listOf(place()), inside, fixAt = NOW - AROUND_STALE_MS, now = NOW))
        assertNull(aroundCount(listOf(place()), null, NOW, NOW))
        assertNull(aroundCount(listOf(place()), inside, null, NOW))
    }

    @Test
    fun `the home screen and the widget count the same places`() {
        val places = listOf(place("a"), place("far", latitude = 37.60))
        assertEquals(setOf("a"), placesAround(places, inside, NOW))
        assertEquals(placesAround(places, inside, NOW).size, aroundCount(places, inside, NOW, NOW))
    }

    @Test
    fun `copy for each case`() {
        assertEquals(AroundText("주위 3곳", "저장한 곳이 가까이 있어요"), aroundText(3, null))
        assertEquals(AroundText("주위에 알림 장소가 없어요", "근처에 가면 알려 드려요"), aroundText(0, null))
        assertEquals(AroundText("앱을 열면 주위를 다시 볼게요", null), aroundText(null, null))
        assertEquals(AroundText("주위 2곳", "오늘은 쉬어요"), aroundText(2, "오늘은 쉬어요"))
    }

    @Test
    fun `a widget counts from the live fix only while it is newer than the plan`() {
        val plan = Coords(37.50, 127.00)
        // Tracking, fresher than the plan: the live fix and when it was taken (not "now").
        assertEquals(inside to NOW - 5_000, widgetPosition(LiveFix(inside, NOW - 5_000), plan, NOW - 60_000))
        // A fix taken before the background plan moved on: the plan wins.
        assertEquals(plan to NOW - 60_000, widgetPosition(LiveFix(inside, NOW - 3_600_000), plan, NOW - 60_000))
        // Not tracking (the app closed): the plan, even when the app still remembers a position.
        assertEquals(plan to NOW - 60_000, widgetPosition(null, plan, NOW - 60_000))
        // No plan yet: whatever is live.
        assertEquals(inside to NOW, widgetPosition(LiveFix(inside, NOW), null, null))
        assertEquals(null to null, widgetPosition(null, null, null))
    }
}

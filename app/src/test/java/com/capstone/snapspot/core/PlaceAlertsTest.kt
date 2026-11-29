package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PlaceAlertsTest {
    /** `m` metres north of 어니언 성수. */
    private fun north(id: String, m: Double, lastNotifiedAt: Long? = null, endDate: String? = null) =
        place(id = id, name = id, latitude = 37.5447 + m / 111_320.0, longitude = 127.0582, lastNotifiedAt = lastNotifiedAt, endDate = endDate)

    @Test
    fun `places within 150 m are at the same spot, the entered one first and then the nearest`() {
        val a = north("a", 0.0)
        val list = listOf(north("far", 160.0), north("b", 120.0), north("c", 40.0), a)
        assertEquals(listOf("a", "c", "b"), sameSpotOf(list, a, NOW).map { it.id })
    }

    @Test
    fun `a street of places 150 m apart is not one spot, unlike the map's chained neighborhood`() {
        val street = (0..4).map { north("p$it", it * 160.0) }
        assertEquals(1, bundles(street, NOW).size) // one chain for the map
        assertEquals(listOf("p2"), sameSpotOf(street, street[2], NOW).map { it.id })
    }

    @Test
    fun `ended places and places in their cooldown stay out of the spot, except in a preview`() {
        val a = north("a", 0.0)
        val ended = north("ended", 20.0, endDate = "2026-10-01")
        val cooling = north("cooling", 30.0, lastNotifiedAt = NOW - 60 * 60_000)
        assertEquals(listOf("a"), sameSpotOf(listOf(a, ended, cooling), a, NOW).map { it.id })
        assertEquals(listOf("a", "cooling"), sameSpotOf(listOf(a, ended, cooling), a, NOW, withCooledDown = true).map { it.id })
    }

    @Test
    fun `the last place alert is the latest stamp that is not in the future`() {
        val list = listOf(north("a", 0.0, NOW - 10 * 60_000), north("b", 5000.0, NOW - 2 * 60_000), north("c", 0.0, NOW + 60_000), north("d", 0.0))
        assertEquals(NOW - 2 * 60_000, lastPlaceAlertAt(list, NOW))
        assertNull(lastPlaceAlertAt(listOf(north("d", 0.0)), NOW))
    }

    @Test
    fun `place alerts are at least 4 minutes apart, wherever they are`() {
        assertEquals("place_gap", placeGapReason(NOW - 3 * 60_000, NOW))
        assertNull(placeGapReason(NOW - 4 * 60_000, NOW))
        assertNull(placeGapReason(null, NOW))
    }
}

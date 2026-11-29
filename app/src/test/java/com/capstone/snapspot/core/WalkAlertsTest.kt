package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WalkAlertsTest {
    /** `m` metres north of 어니언 성수. */
    private fun north(id: String, m: Double, lastNotifiedAt: Long? = null) =
        place(id = id, name = id, latitude = 37.5447 + m / 111_320.0, longitude = 127.0582, lastNotifiedAt = lastNotifiedAt)

    @Test
    fun `the neighborhood is what lies within 500 m of the entered place, not the whole chain`() {
        // 400 m apart: one chain of four for the map (700 m links), but only the next one is near enough to tell of.
        val street = listOf(north("a", 0.0), north("b", 400.0), north("c", 800.0), north("d", 1200.0))
        assertEquals(4, bundles(street, NOW).single().places.size)
        assertEquals(listOf("a", "b"), neighborhoodOf(street, street[0], NOW).map { it.id })
        assertEquals(listOf("c", "b", "d"), neighborhoodOf(street, street[2], NOW).map { it.id })
    }

    @Test
    fun `the entered place comes first, then the nearest, and ended places are left out`() {
        val a = north("a", 0.0)
        val far = north("far", 300.0)
        val near = north("near", 100.0)
        val ended = place(id = "ended", latitude = a.latitude, longitude = a.longitude, endDate = "2026-10-01")
        assertEquals(listOf("a", "near", "far"), neighborhoodOf(listOf(far, ended, near, a), a, NOW).map { it.id })
    }

    @Test
    fun `a walk is a place alert within 1 km in the last 30 minutes`() {
        val here = Coords(37.5447, 127.0582)
        assertEquals(NOW - 60_000, walkAlertAt(listOf(north("a", 900.0, NOW - 60_000)), here, NOW))
        assertNull(walkAlertAt(listOf(north("a", 1100.0, NOW - 60_000)), here, NOW))
        assertNull(walkAlertAt(listOf(north("a", 0.0, NOW - 31 * 60_000)), here, NOW))
        assertNull(walkAlertAt(listOf(north("a", 0.0)), here, NOW))
        // The latest one counts, wherever it is within the radius.
        assertEquals(NOW - 2 * 60_000, walkAlertAt(listOf(north("a", 0.0, NOW - 20 * 60_000), north("b", 500.0, NOW - 2 * 60_000)), here, NOW))
    }

    @Test
    fun `a stamp from the future does not make a walk`() {
        assertNull(walkAlertAt(listOf(north("a", 0.0, NOW + 60_000)), Coords(37.5447, 127.0582), NOW))
    }

    @Test
    fun `place alerts on a walk are at least 4 minutes apart`() {
        assertEquals("follow_gap", followUpReason(NOW - 3 * 60_000, NOW))
        assertNull(followUpReason(NOW - 4 * 60_000, NOW))
    }
}

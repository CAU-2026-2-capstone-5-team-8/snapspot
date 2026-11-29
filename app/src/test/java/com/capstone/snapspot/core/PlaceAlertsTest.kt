package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlaceAlertsTest {
    /** `m` metres north of 어니언 성수. */
    private fun north(id: String, m: Double, lastNotifiedAt: Long? = null, endDate: String? = null) =
        place(id = id, name = id, latitude = 37.5447 + m / 111_320.0, longitude = 127.0582, lastNotifiedAt = lastNotifiedAt, endDate = endDate)

    @Test
    fun `places within 30 m go out together, the entered one first and then the nearest`() {
        val a = north("a", 0.0)
        val list = listOf(north("next", 31.0), north("b", 28.0), north("c", 12.0), a)
        assertEquals(listOf("a", "c", "b"), sameSpotOf(list, a, NOW).map { it.id })
    }

    @Test
    fun `a street of shops 25 m apart is not one spot`() {
        val street = (0..4).map { north("p$it", it * 25.0) }
        assertEquals(1, bundles(street, NOW).size) // one chain for the map's neighborhood card
        val middle = sameSpotOf(street, street[2], NOW).map { it.id }
        assertEquals("p2", middle.first())
        assertEquals(setOf("p1", "p3"), middle.drop(1).toSet()) // both 25 m away; 50 m is too far
        assertEquals(listOf("p0", "p1"), sameSpotOf(street, street[0], NOW).map { it.id })
    }

    @Test
    fun `ended places and places in their cooldown stay out, except in a preview`() {
        val a = north("a", 0.0)
        val ended = north("ended", 10.0, endDate = "2026-10-01")
        val cooling = north("cooling", 20.0, lastNotifiedAt = NOW - 60 * 60_000)
        assertEquals(listOf("a"), sameSpotOf(listOf(a, ended, cooling), a, NOW).map { it.id })
        assertEquals(listOf("a", "cooling"), sameSpotOf(listOf(a, ended, cooling), a, NOW, withCooledDown = true).map { it.id })
    }

    @Test
    fun `the alert for one spot says how many places and names them`() {
        val two = listOf(north("천년갈비", 0.0), north("프롬더스크래치", 13.0))
        assertEquals("📍 저장해 둔 곳 2곳 근처예요" to "천년갈비, 프롬더스크래치", spotAlertText(two, NOW))
        val five = (1..5).map { north("가게$it", it * 5.0) }
        assertEquals("📍 저장해 둔 곳 5곳 근처예요" to "가게1, 가게2, 가게3 외 2곳", spotAlertText(five, NOW))
    }

    @Test
    fun `a place ending soon comes first with its deadline, and the title says so`() {
        val spot = listOf(north("카페", 0.0), north("팝업", 10.0, endDate = "2026-10-12"))
        assertEquals("⏰ 마감 임박 · 저장해 둔 곳 2곳 근처예요" to "팝업(D-2), 카페", spotAlertText(spot, NOW))
    }
}

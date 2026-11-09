package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DigestTest {
    private val entry = Coords(37.5446, 127.0565)
    private fun north(meters: Double) = Coords(entry.latitude + meters / 111_320.0, entry.longitude)
    private val sb = brandKey("스타벅스")
    private val ed = brandKey("이디야")

    @Test
    fun `coupons of several brands and a saved place make one digest`() {
        val coupons = listOf(coupon("c1", "스타벅스", "아메리카노", "2026-12-31"), coupon("c2", "이디야", "라떼", "2026-11-30"))
        val places = listOf(place("p1", "어니언 성수", latitude = north(300.0).latitude, longitude = entry.longitude))
        val d = regionDigest(entry, places, coupons, setOf(sb, ed), NOW)
        assertEquals(listOf("c2", "c1"), d.coupons.map { it.id }) // soonest expiry first
        assertEquals(listOf("p1"), d.places.map { it.id })
        assertEquals(3, d.size)
        assertEquals("📍 근처예요: 쿠폰 2장, 저장한 곳 1곳" to "이디야 라떼, 스타벅스 아메리카노 외 1개", digestText(d))
        assertEquals("snapspot://coupon/c2", digestLink(d))
    }

    @Test
    fun `one coupon per brand, the one ending first`() {
        val coupons = listOf(coupon("late", "스타벅스", expiresAt = "2026-12-31"), coupon("soon", "스타벅스", expiresAt = "2026-10-20"))
        assertEquals(listOf("soon"), regionDigest(entry, emptyList(), coupons, setOf(sb), NOW).coupons.map { it.id })
    }

    @Test
    fun `a brand that alerted recently, or has no branch nearby, stays out`() {
        val coupons = listOf(
            coupon("c1", "스타벅스", lastNotifiedAt = NOW - 60_000),
            coupon("c2", "이디야"),
            coupon("c3", "메가커피"),
        )
        assertEquals(listOf("c2"), regionDigest(entry, emptyList(), coupons, setOf(sb, ed), NOW).coupons.map { it.id })
    }

    @Test
    fun `places beyond 1km, ended places and recently alerted places stay out`() {
        val places = listOf(
            place("near", latitude = north(900.0).latitude, longitude = entry.longitude),
            place("far", latitude = north(1100.0).latitude, longitude = entry.longitude),
            place("ended", endDate = "2026-10-01", latitude = entry.latitude, longitude = entry.longitude),
            place("recent", lastNotifiedAt = NOW - 60_000, latitude = entry.latitude, longitude = entry.longitude),
        )
        assertEquals(listOf("near"), regionDigest(entry, places, emptyList(), emptySet(), NOW).places.map { it.id })
    }

    @Test
    fun `without coupons the link opens the nearest place`() {
        val places = listOf(place("a", latitude = north(500.0).latitude, longitude = entry.longitude), place("b", latitude = north(100.0).latitude, longitude = entry.longitude))
        val d = regionDigest(entry, places, emptyList(), emptySet(), NOW)
        assertEquals("snapspot://place/b", digestLink(d))
        assertEquals("📍 근처예요: 저장한 곳 2곳", digestText(d).first)
    }
}

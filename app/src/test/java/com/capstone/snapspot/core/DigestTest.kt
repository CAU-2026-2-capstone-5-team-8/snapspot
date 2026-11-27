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
        assertEquals("📍 근처예요: 기프티콘 2장, 저장한 곳 1곳" to "이디야 라떼, 스타벅스 아메리카노 외 1개", digestText(d, NOW))
        assertEquals("snapspot://coupon/c2", digestLink(d, NOW))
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
    fun `urgent items come first with their deadline, even a place that would be third, and the title is marked`() {
        val coupons = listOf(coupon("c1", "스타벅스", "아메리카노", "2026-12-31"), coupon("c2", "이디야", "라떼", "2026-11-30"))
        val places = listOf(
            place("far", "먼 곳", latitude = north(800.0).latitude, longitude = entry.longitude),
            place("soon", "어니언 성수", endDate = "2026-10-12", latitude = north(600.0).latitude, longitude = entry.longitude),
        )
        val d = regionDigest(entry, places, coupons, setOf(sb, ed), NOW)
        val (title, body) = digestText(d, NOW)
        assertEquals("⏰ 마감 임박 · 근처예요: 기프티콘 2장, 저장한 곳 2곳", title)
        assertEquals("어니언 성수(D-2), 이디야 라떼 외 2개", body)
    }

    @Test
    fun `several urgent items are ordered by days left and coupon and place deadlines read the same`() {
        val coupons = listOf(coupon("c1", "스타벅스", "아메리카노", "2026-10-13"))
        val places = listOf(place("p1", "어니언 성수", endDate = "2026-10-10", latitude = north(100.0).latitude, longitude = entry.longitude))
        val d = regionDigest(entry, places, coupons, setOf(sb), NOW)
        assertEquals("어니언 성수(오늘 종료), 스타벅스 아메리카노(D-3)", digestText(d, NOW).second)
    }

    @Test
    fun `the link opens the most urgent item, a coupon winning a tie, else the old rule`() {
        val coupons = listOf(coupon("c1", "스타벅스", "아메리카노", "2026-10-12"), coupon("c2", "이디야", "라떼", "2026-12-31"))
        val nearPlace = { id: String, end: String? -> place(id, endDate = end, latitude = north(100.0).latitude, longitude = entry.longitude) }
        // a place ending sooner than any coupon
        assertEquals("snapspot://place/p", digestLink(regionDigest(entry, listOf(nearPlace("p", "2026-10-11")), coupons, setOf(sb, ed), NOW), NOW))
        // the same number of days left: the coupon
        assertEquals("snapspot://coupon/c1", digestLink(regionDigest(entry, listOf(nearPlace("p", "2026-10-12")), coupons, setOf(sb, ed), NOW), NOW))
        // nothing urgent: the soonest-expiring coupon, as before
        val calm = listOf(coupon("c2", "이디야", "라떼", "2026-12-31"), coupon("c3", "스타벅스", "아메리카노", "2026-11-30"))
        assertEquals("snapspot://coupon/c3", digestLink(regionDigest(entry, listOf(nearPlace("p", null)), calm, setOf(sb, ed), NOW), NOW))
    }

    @Test
    fun `without coupons the link opens the nearest place`() {
        val places = listOf(place("a", latitude = north(500.0).latitude, longitude = entry.longitude), place("b", latitude = north(100.0).latitude, longitude = entry.longitude))
        val d = regionDigest(entry, places, emptyList(), emptySet(), NOW)
        assertEquals("snapspot://place/b", digestLink(d, NOW))
        assertEquals("📍 근처예요: 저장한 곳 2곳", digestText(d, NOW).first)
    }
}

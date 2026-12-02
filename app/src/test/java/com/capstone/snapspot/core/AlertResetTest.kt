package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AlertResetTest {
    private val hour = 3_600_000L

    @Test
    fun `places and brands within their cooldown are counted, a brand once however many gifticons it has`() {
        val places = listOf(
            place(id = "a", lastNotifiedAt = NOW - hour),
            place(id = "b", lastNotifiedAt = NOW - PLACE_COOLDOWN_MS), // just out of it
            place(id = "c"),
            place(id = "d", lastNotifiedAt = ALERT_RESET_AT),
        )
        val coupons = listOf(
            coupon(id = "1", brand = "스타벅스", lastNotifiedAt = NOW - hour),
            coupon(id = "2", brand = "스타벅스", lastNotifiedAt = NOW - hour),
            coupon(id = "3", brand = "투썸플레이스", lastNotifiedAt = NOW - BRAND_COOLDOWN_MS),
        )
        assertEquals(AlertRest(places = 1, brands = 1), alertRest(places, coupons, NOW))
    }

    @Test
    fun `a place stamped by the reset alerts again, in the geofence path and in walk mode`() {
        val reset = place(lastNotifiedAt = ALERT_RESET_AT)
        assertNull(suppressReason(reset, NOW))
        assertFalse(trackTargets(listOf(reset), emptyMap(), emptyList(), NOW).single().resting)
    }

    @Test
    fun `the section says what rests and what the reset freed`() {
        assertEquals("최근 알린 곳 없음", alertRestValue(AlertRest(0, 0)))
        assertEquals("최근 알린 곳 3곳", alertRestValue(AlertRest(3, 0)))
        assertEquals("최근 알린 브랜드 2개", alertRestValue(AlertRest(0, 2)))
        assertEquals("최근 알린 곳 3곳 · 브랜드 2개", alertRestValue(AlertRest(3, 2)))
        assertEquals("초기화했어요. 장소 3곳, 브랜드 2개에 다시 알림이 와요.", alertResetDone(AlertRest(3, 2)))
        assertEquals("초기화했어요. 장소 4곳에 다시 알림이 와요.", alertResetDone(AlertRest(4, 0)))
        assertEquals("초기화했어요. 최근 알린 곳은 원래 없었어요.", alertResetDone(AlertRest(0, 0)))
    }
}

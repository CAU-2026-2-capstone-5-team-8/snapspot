package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AlertLimitsTest {
    private val here = Coords(37.5446, 127.0565)
    private fun north(meters: Double) = Coords(here.latitude + meters / 111_320.0, here.longitude)
    private val h = 60 * 60 * 1000L
    private fun rec(agoMs: Long, at: Coords? = here) = AlertRecord(NOW - agoMs, at?.latitude, at?.longitude)

    @Test
    fun `the region time follows the user's setting`() {
        val seven = listOf(rec(7 * h))
        assertEquals("region_limit", limitReason(seven, here, NOW, emptyList())) // the default, 18 hours
        assertNull(limitReason(seven, here, NOW, emptyList(), regionLimitMs = regionLimitMs(6)))
        val twenty = listOf(rec(20 * h))
        assertNull(limitReason(twenty, here, NOW, emptyList())) // past the default 18 hours
        assertEquals("region_limit", limitReason(twenty, here, NOW, emptyList(), regionLimitMs = regionLimitMs(24)))
        // exactly at the limit it is over, as with the default
        assertNull(limitReason(listOf(rec(6 * h)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(6)))
        assertEquals("region_limit", limitReason(listOf(rec(6 * h - 1)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(6)))
    }

    @Test
    fun `the setting only moves the region time, not the gap or the daily cap`() {
        val short = regionLimitMs(REGION_HOURS_MIN)
        assertEquals("min_gap", limitReason(listOf(rec(2 * h)), here, NOW, emptyList(), regionLimitMs = short))
        val three = listOf(rec(20 * h), rec(12 * h), rec(4 * h))
        assertEquals("daily_cap", limitReason(three, here, NOW, emptyList(), regionLimitMs = short))
    }

    @Test
    fun `the region time is kept between 3 and 24 hours and 24 hours is within what the log keeps`() {
        assertEquals(3, clampRegionHours(2))
        assertEquals(3, clampRegionHours(-5))
        assertEquals(24, clampRegionHours(25))
        assertEquals(18, clampRegionHours(18))
        assertEquals(18 * h, regionLimitMs(18))
        assertEquals(REGION_LIMIT_MS, regionLimitMs(REGION_HOURS_DEFAULT))
        assertEquals(24 * h, regionLimitMs(100)) // asking for more is held at 24 hours
        // the log forgets alerts after a day, so a longer region time could not be honored
        assertTrue(regionLimitMs(REGION_HOURS_MAX) <= DAILY_WINDOW_MS)
        // and the shortest time worth offering is the gap that applies anyway
        assertEquals(MIN_ALERT_GAP_MS, regionLimitMs(REGION_HOURS_MIN))
    }

    @Test
    fun `evidence looks as far back as the region time and names it`() {
        val log = listOf(rec(10 * h, at = north(300.0)))
        val short = limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 1, places = 0, regionLimitMs = regionLimitMs(6))
        assertNull(short.nearestM) // 10 hours ago is past a 6 hour region time
        assertEquals(6, short.regionLimitHours)
        val long = limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 1, places = 0, regionLimitMs = regionLimitMs(18))
        assertEquals(300.0, long.nearestM!!.toDouble(), 5.0)
        assertEquals(18, long.regionLimitHours)
        assertEquals(18, limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 1, places = 0).regionLimitHours) // default
    }

    @Test
    fun `an empty log limits nothing`() {
        assertNull(limitReason(emptyList(), here, NOW, itemCreatedAt = emptyList()))
    }

    @Test
    fun `the same region stays quiet for 18 hours, then speaks again`() {
        // 4h ago: past the 3h gap, still inside the 18h region limit
        assertEquals("region_limit", limitReason(listOf(rec(4 * h)), here, NOW, emptyList()))
        assertEquals("region_limit", limitReason(listOf(rec(18 * h - 1)), here, NOW, emptyList()))
        assertNull(limitReason(listOf(rec(18 * h)), here, NOW, emptyList()))
    }

    @Test
    fun `region means within 1km of the last alert`() {
        assertEquals("region_limit", limitReason(listOf(rec(5 * h)), north(990.0), NOW, emptyList()))
        assertNull(limitReason(listOf(rec(5 * h)), north(1010.0), NOW, emptyList()))
    }

    @Test
    fun `another region still waits for the minimum gap of 3 hours`() {
        val far = north(5_000.0)
        assertEquals("min_gap", limitReason(listOf(rec(3 * h - 1)), far, NOW, emptyList()))
        assertNull(limitReason(listOf(rec(3 * h)), far, NOW, emptyList()))
    }

    @Test
    fun `three alerts in 24 hours is the cap`() {
        val far = north(20_000.0)
        val three = listOf(rec(20 * h, north(3_000.0)), rec(12 * h, north(6_000.0)), rec(4 * h, north(9_000.0)))
        assertEquals("daily_cap", limitReason(three, far, NOW, emptyList()))
        // the oldest slips out of the 24h window: 2 left, so another may go
        val slipped = listOf(rec(24 * h, north(3_000.0))) + three.drop(1)
        assertNull(limitReason(slipped, far, NOW, emptyList()))
    }

    private fun placeRec(agoMs: Long, at: Coords? = here) = AlertRecord(NOW - agoMs, at?.latitude, at?.longitude, place = true)

    @Test
    fun `place alerts and coupon alerts are counted apart, in both directions`() {
        val threeCoupons = listOf(rec(20 * h), rec(12 * h), rec(5 * h))
        assertEquals("daily_cap", limitReason(threeCoupons, here, NOW, emptyList()))
        assertNull(limitReason(threeCoupons, here, NOW, emptyList(), place = true))
        val threePlaces = listOf(placeRec(20 * h), placeRec(12 * h), placeRec(5 * h))
        assertEquals("daily_cap", limitReason(threePlaces, here, NOW, emptyList(), place = true))
        assertNull(limitReason(threePlaces, here, NOW, emptyList()))
    }

    @Test
    fun `the gap and the region limit of one kind do not hold back the other kind`() {
        val couponNearby = listOf(rec(1 * h))
        assertEquals("min_gap", limitReason(couponNearby, here, NOW, emptyList()))
        assertNull(limitReason(couponNearby, here, NOW, emptyList(), place = true))
        val placeNearby = listOf(placeRec(5 * h))
        assertEquals("region_limit", limitReason(placeNearby, here, NOW, emptyList(), place = true))
        assertNull(limitReason(placeNearby, here, NOW, emptyList()))
    }

    @Test
    fun `records without a kind read as coupon alerts`() {
        assertEquals("min_gap", limitReason(listOf(rec(1 * h)), here, NOW, emptyList(), place = false))
        assertNull(limitReason(listOf(rec(1 * h)), here, NOW, emptyList(), place = true))
    }

    @Test
    fun `evidence counts the alerts of its own kind only, with the minutes since the last one`() {
        val log = listOf(rec(20 * h), rec(5 * h), placeRec(1 * h))
        val coupon = limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 2, places = 1)
        assertEquals("coupon", coupon.kind)
        assertEquals(2, coupon.normalToday)
        assertEquals(300, coupon.sinceLastMin)
        assertEquals(2, coupon.coupons)
        assertEquals(1, coupon.places)
        val place = limitEvidence(log, here, NOW, place = true, urgent = true, coupons = 0, places = 3)
        assertEquals("place", place.kind)
        assertEquals(1, place.normalToday)
        assertEquals(60, place.sinceLastMin)
        assertTrue(place.urgent)
    }

    @Test
    fun `evidence says nothing about the last alert or the distance when there is none`() {
        val none = limitEvidence(emptyList(), here, NOW, place = false, urgent = false, coupons = 1, places = 0)
        assertEquals(0, none.normalToday)
        assertNull(none.sinceLastMin)
        assertNull(none.nearestM)
        // no position of the new alert, or an alert older than the 18 hour region limit
        assertNull(limitEvidence(listOf(rec(2 * h)), null, NOW, place = false, urgent = false, coupons = 1, places = 0).nearestM)
        assertNull(limitEvidence(listOf(rec(19 * h)), here, NOW, place = false, urgent = false, coupons = 1, places = 0).nearestM)
    }

    @Test
    fun `evidence gives the distance to the nearest alert of the last 18 hours, even beyond the region radius`() {
        val log = listOf(rec(2 * h, at = north(1500.0)), rec(3 * h, at = north(4000.0)))
        // the test helper moves 111,320 m per degree, haversine uses a slightly different earth: allow a few meters
        assertEquals(1500.0, limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 1, places = 0).nearestM!!.toDouble(), 5.0)
        assertEquals(500.0, limitEvidence(log, north(1000.0), NOW, place = false, urgent = false, coupons = 1, places = 0).nearestM!!.toDouble(), 5.0)
    }

    @Test
    fun `an item saved after the last alert of the region passes the region limit only`() {
        val log = listOf(rec(5 * h))
        assertNull(limitReason(log, here, NOW, itemCreatedAt = listOf(NOW - 1 * h)))
        assertEquals("region_limit", limitReason(log, here, NOW, itemCreatedAt = listOf(NOW - 6 * h)))
        // but not the gap or the cap
        assertEquals("min_gap", limitReason(listOf(rec(1 * h)), here, NOW, itemCreatedAt = listOf(NOW - 30 * 60_000L)))
    }

    @Test
    fun `an alert without a position counts for the cap and the gap but not for a region`() {
        assertNull(limitReason(listOf(rec(5 * h, at = null)), here, NOW, emptyList()))
        assertEquals("min_gap", limitReason(listOf(rec(1 * h, at = null)), here, NOW, emptyList()))
        assertNull(limitReason(listOf(rec(5 * h)), null, NOW, emptyList()))
    }

    @Test
    fun `records older than a day are pruned`() {
        val log = listOf(rec(25 * h), rec(24 * h), rec(23 * h))
        assertEquals(listOf(NOW - 23 * h), pruneAlertLog(log, NOW).map { it.at })
    }

    // The daily cap and the minimum gap as user settings.

    @Test
    fun `a daily cap of 2 stops the same kind after the second alert, a cap of 5 lets three pass`() {
        val two = listOf(rec(20 * h, at = null), rec(10 * h, at = null))
        assertNull(limitReason(two, here, NOW, emptyList())) // the default cap of 3 lets a third go
        assertEquals("daily_cap", limitReason(two, here, NOW, emptyList(), dailyCap = 2))
        val three = two + rec(4 * h, at = null)
        assertEquals("daily_cap", limitReason(three, here, NOW, emptyList())) // the default cap
        assertNull(limitReason(three, here, NOW, emptyList(), dailyCap = 5))
        assertEquals("daily_cap", limitReason(three, here, NOW, emptyList(), dailyCap = 3))
        assertNull(limitReason(three, here, NOW, emptyList(), dailyCap = 4))
    }

    @Test
    fun `a gap of 1 hour lets an alert through after 90 minutes, a gap of 6 hours holds it after 5 hours`() {
        val ninety = listOf(rec(90 * 60_000L, at = null))
        assertEquals("min_gap", limitReason(ninety, here, NOW, emptyList())) // the default 3 hours
        assertNull(limitReason(ninety, here, NOW, emptyList(), minGapMs = minGapMs(1)))
        val five = listOf(rec(5 * h, at = null))
        assertNull(limitReason(five, here, NOW, emptyList())) // past the default gap
        assertEquals("min_gap", limitReason(five, here, NOW, emptyList(), minGapMs = minGapMs(6)))
        // exactly at the gap it is over, as with the default
        assertNull(limitReason(listOf(rec(6 * h, at = null)), here, NOW, emptyList(), minGapMs = minGapMs(6)))
        assertEquals("min_gap", limitReason(listOf(rec(6 * h - 1, at = null)), here, NOW, emptyList(), minGapMs = minGapMs(6)))
    }

    @Test
    fun `a smaller daily cap is counted per kind, so coupon alerts and place alerts do not block each other`() {
        val log = listOf(rec(10 * h, at = null), placeRec(10 * h, at = null), placeRec(5 * h, at = null))
        // 1 coupon alert and 2 place alerts, cap 2: the coupon side has room, the place side is full
        assertNull(limitReason(log, here, NOW, emptyList(), place = false, dailyCap = 2))
        assertEquals("daily_cap", limitReason(log, here, NOW, emptyList(), place = true, dailyCap = 2))
        // 2 of each: both full, each by its own count
        val full = log + rec(5 * h, at = null)
        assertEquals("daily_cap", limitReason(full, here, NOW, emptyList(), place = false, dailyCap = 2))
        assertEquals("daily_cap", limitReason(full, here, NOW, emptyList(), place = true, dailyCap = 2))
        // and with room for 3, neither side is stopped although 4 alerts went out in all
        assertNull(limitReason(full, here, NOW, emptyList(), place = false, dailyCap = 3))
        assertNull(limitReason(full, here, NOW, emptyList(), place = true, dailyCap = 3))
    }

    @Test
    fun `the daily cap, the gap and the region time are independent settings`() {
        // gap 6 hours, region 3 hours: 4 hours ago is past the region time but inside the gap
        assertEquals("min_gap", limitReason(listOf(rec(4 * h)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(3), minGapMs = minGapMs(6)))
        // gap 1 hour, region 3 hours: 2 hours ago is past the gap but inside the region time
        assertEquals("region_limit", limitReason(listOf(rec(2 * h)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(3), minGapMs = minGapMs(1)))
        // the same alert 4 hours ago, past both
        assertNull(limitReason(listOf(rec(4 * h)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(3), minGapMs = minGapMs(1)))
        // a cap of 1 stops before the gap and the region are asked, a cap of 8 does not touch them
        assertEquals("daily_cap", limitReason(listOf(rec(20 * h)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(3), dailyCap = 1))
        assertEquals("region_limit", limitReason(listOf(rec(4 * h)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(6), dailyCap = 8))
        assertEquals("min_gap", limitReason(listOf(rec(1 * h)), here, NOW, emptyList(), regionLimitMs = regionLimitMs(3), dailyCap = 8))
    }

    @Test
    fun `the daily cap is kept between 1 and 8 and the gap between 1 and 6 hours`() {
        assertEquals(1, clampDailyCap(0))
        assertEquals(1, clampDailyCap(-4))
        assertEquals(1, clampDailyCap(1))
        assertEquals(8, clampDailyCap(9))
        assertEquals(8, clampDailyCap(8))
        assertEquals(3, clampDailyCap(DAILY_ALERT_CAP))
        assertEquals(1, clampGapHours(0))
        assertEquals(1, clampGapHours(-2))
        assertEquals(6, clampGapHours(7))
        assertEquals(6, clampGapHours(6))
        assertEquals(3, clampGapHours(GAP_HOURS_DEFAULT))
        assertEquals(1 * h, minGapMs(1))
        assertEquals(6 * h, minGapMs(6))
        assertEquals(1 * h, minGapMs(0)) // out of range values are held at the nearest end
        assertEquals(6 * h, minGapMs(99))
        assertEquals(MIN_ALERT_GAP_MS, minGapMs(GAP_HOURS_DEFAULT))
        // the log forgets alerts after a day, so the longest gap must fit in it
        assertTrue(minGapMs(GAP_HOURS_MAX) <= DAILY_WINDOW_MS)
    }

    @Test
    fun `evidence names the daily cap and the gap in hours that were applied`() {
        val log = listOf(rec(10 * h))
        val set = limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 1, places = 0, dailyCap = 5, minGapMs = minGapMs(6))
        assertEquals(5, set.dailyCap)
        assertEquals(6, set.minGapHours)
        val default = limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 1, places = 0)
        assertEquals(3, default.dailyCap)
        assertEquals(3, default.minGapHours)
        assertEquals(1, limitEvidence(log, here, NOW, place = false, urgent = false, coupons = 1, places = 0, minGapMs = minGapMs(1)).minGapHours)
    }
}

package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AlertPauseTest {
    private val seoul = ZoneId.of("Asia/Seoul")
    private fun at(h: Int, m: Int, day: Int = 14) = ZonedDateTime.of(2026, 11, day, h, m, 0, 0, seoul).toInstant().toEpochMilli()

    @Test
    fun `null, a past time and a future time`() {
        val now = at(14, 20)
        assertFalse(alertsPaused(null, now))
        assertFalse(alertsPaused(now - 1, now))
        assertFalse(alertsPaused(now, now))
        assertTrue(alertsPaused(now + 1, now))
        assertTrue(alertsPaused(ALERTS_OFF, now))
    }

    @Test
    fun `an hour and the end of today`() {
        val now = at(14, 20)
        assertEquals(at(15, 20), pauseForHour(now))
        assertEquals(at(0, 0, day = 15), pauseUntilEndOfToday(now, seoul))
        assertEquals(at(0, 0, day = 15), pauseUntilEndOfToday(at(23, 59), seoul))
        assertEquals(at(0, 0, day = 15), pauseUntilEndOfToday(at(0, 0), seoul))
        assertEquals(at(0, 0), startOfToday(now, seoul))
    }

    @Test
    fun `alerts since local midnight`() {
        val now = at(14, 20)
        val records = listOf(at(23, 50, day = 13), at(0, 0), at(9, 0), at(14, 19)).map { AlertRecord(it) }
        assertEquals(3, alertsToday(records, now, seoul))
        assertEquals(0, alertsToday(emptyList(), now, seoul))
    }

    @Test
    fun `widget state and caption`() {
        val now = at(14, 20)
        assertEquals(AlertPauseState(AlertMode.ON), alertPauseState(null, now, seoul))
        assertEquals(AlertPauseState(AlertMode.ON), alertPauseState(now - 1, now, seoul))
        assertEquals(AlertMode.OFF, alertPauseState(ALERTS_OFF, now, seoul).mode)
        assertEquals(AlertPauseState(AlertMode.PAUSED, "오후 3:20까지 쉬어요"), alertPauseState(pauseForHour(now), now, seoul))
        assertEquals(AlertPauseState(AlertMode.PAUSED, "오늘은 쉬어요"), alertPauseState(pauseUntilEndOfToday(now, seoul), now, seoul))
        assertEquals("오전 9:05까지 쉬어요", alertPauseState(at(9, 5), at(8, 30), seoul).caption)
        assertEquals("오후 12:00까지 쉬어요", alertPauseState(at(12, 0), at(11, 30), seoul).caption)
        assertEquals("내일 오전 12:30까지 쉬어요", alertPauseState(at(0, 30, day = 15), at(23, 40), seoul).caption)
    }
}

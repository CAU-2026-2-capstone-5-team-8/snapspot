package com.capstone.snapspot.ui.settings

import com.capstone.snapspot.core.ALERTS_OFF
import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.DISLIKE_DAYS
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.alertPauseState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SettingsCopyTest {
    @Test
    fun `walk mode says off, or how many minutes are left`() {
        val now = 1_000_000_000L
        assertEquals("꺼짐", walkModeValue(null, now))
        assertEquals("켜짐 · 120분 남음", walkModeValue(now + 120 * 60_000L, now))
        assertEquals("켜짐 · 120분 남음", walkModeValue(now + 120 * 60_000L, now - 29_000)) // the screen's clock is behind
        assertEquals("켜짐 · 45분 남음", walkModeValue(now + 45 * 60_000L + 10_000, now))
        assertEquals("켜짐 · 1분 남음", walkModeValue(now + 5_000, now))
    }

    private val zone = ZoneId.of("Asia/Seoul")
    private val now = ZonedDateTime.of(2026, 11, 24, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val day = 24L * 3600 * 1000

    @Test
    fun `the pause section says what alerts are doing now`() {
        assertEquals("알림 받는 중", pauseValue(alertPauseState(null, now, zone)))
        assertEquals("오후 4:00까지 쉬어요", pauseValue(alertPauseState(now + 3_600_000, now, zone)))
        assertEquals("꺼 둠", pauseValue(alertPauseState(ALERTS_OFF, now, zone)))
        assertEquals("알림 받는 중", pauseValue(alertPauseState(now - 1, now, zone)), "a pause that has run out")
    }

    @Test
    fun `a dislike says its kind and when`() {
        val d = TasteDislike("1", "음식점 > 카페 > 디저트카페", now, "누데이크")
        assertEquals("누데이크", dislikeTitle(d))
        assertEquals("디저트카페 · 오늘", dislikeMeta(d, now, zone))
        assertEquals("디저트카페 · 어제", dislikeMeta(d.copy(at = now - day), now, zone))
        assertEquals("디저트카페 · 5일 전", dislikeMeta(d.copy(at = now - 5 * day), now, zone))
    }

    @Test
    fun `a dislike from before names were kept still shows`() {
        val old = TasteDislike("1", "", now)
        assertEquals("이름을 모르는 곳", dislikeTitle(old))
        assertEquals("오늘", dislikeMeta(old, now, zone))
    }

    @Test
    fun `the limits row says the daily cap and the gap`() {
        assertEquals("하루 3개 · 3시간 간격", limitsValue(3, 3))
        assertEquals("하루 8개 · 1시간 간격", limitsValue(8, 1))
    }

    @Test
    fun `the limits reset shows only once one of the three moved`() {
        assertTrue(limitsAtDefault(DAILY_ALERT_CAP, GAP_HOURS_DEFAULT, REGION_HOURS_DEFAULT))
        assertFalse(limitsAtDefault(DAILY_ALERT_CAP + 1, GAP_HOURS_DEFAULT, REGION_HOURS_DEFAULT))
        assertFalse(limitsAtDefault(DAILY_ALERT_CAP, GAP_HOURS_DEFAULT + 1, REGION_HOURS_DEFAULT))
        assertFalse(limitsAtDefault(DAILY_ALERT_CAP, GAP_HOURS_DEFAULT, REGION_HOURS_DEFAULT - 1), "the region time is not in the row's value")
    }

    @Test
    fun `the region step names its radius`() {
        assertEquals("반경 1km 안에서 한 번 받은 뒤", LIMIT_REGION_META)
    }

    @Test
    fun `the walk mode button says how long it stays on`() {
        assertEquals("2시간 켜기", WALK_MODE_ON_BUTTON)
    }

    @Test
    fun `counts read as places`() {
        assertEquals("없음", countValue(0))
        assertEquals("3곳", countValue(3))
    }

    @Test
    fun `a dislike leaves the list when its days run out, without being written again`() {
        val list = listOf(TasteDislike("old", "", now - DISLIKE_DAYS * day), TasteDislike("new", "", now - day))
        assertEquals(listOf("new", "old"), shownDislikes(list, now).map { it.kakaoId })
        assertEquals(listOf("new"), shownDislikes(list, now + 1).map { it.kakaoId })
    }
}

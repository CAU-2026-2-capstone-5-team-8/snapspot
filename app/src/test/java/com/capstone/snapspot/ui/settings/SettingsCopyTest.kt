package com.capstone.snapspot.ui.settings

import com.capstone.snapspot.core.ALERTS_OFF
import com.capstone.snapspot.core.DISLIKE_DAYS
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.alertPauseState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SettingsCopyTest {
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

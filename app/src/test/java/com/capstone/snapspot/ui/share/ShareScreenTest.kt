package com.capstone.snapspot.ui.share

import com.capstone.snapspot.core.CourseTimes
import com.capstone.snapspot.core.StopTime
import com.capstone.snapspot.core.looksLikeShare
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The reader recognizes the share screen by its words: changing them here has to change them there. */
class ShareScreenTest {
    private val times = CourseTimes(10 * 60 + 30, 21, listOf(StopTime(0, 40), StopTime(225, 40)))

    @Test
    fun `every text on the share screen and picture is recognized by itself`() {
        for (text in listOf(SHARE_HOW, SHARE_PRIVACY, SHARE_PRIVACY_COURSE, SHARE_SEND, sharedTimesText(times), shareCaption(3, course = false), shareCaption(10, course = true))) {
            assertTrue(looksLikeShare(text), text)
        }
    }

    @Test
    fun `the picture says what is in it`() {
        assertEquals("오전 10:30쯤 시작해서 오후 2:55쯤 끝나는 코스로 담겨요.", sharedTimesText(times))
        assertEquals("SnapSpot 코스 7곳 · 카메라로 찍거나 앱의 갤러리로 넣어 주세요", shareCaption(7, course = true))
    }
}

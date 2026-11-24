package com.capstone.snapspot.ui.share

import com.capstone.snapspot.core.looksLikeShare
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The reader recognizes the share screen by its words: changing them here has to change them there. */
class ShareScreenTest {
    @Test
    fun `every text on the share screen and picture is recognized by itself`() {
        for (text in listOf(SHARE_HOW, SHARE_PRIVACY, SHARE_SEND, shareCaption(3, course = false), shareCaption(10, course = true))) {
            assertTrue(looksLikeShare(text), text)
        }
    }

    @Test
    fun `the picture says what is in it`() {
        assertEquals("SnapSpot 코스 7곳 · 앱의 갤러리로 넣어 주세요", shareCaption(7, course = true))
    }
}

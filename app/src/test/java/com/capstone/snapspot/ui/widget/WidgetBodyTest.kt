package com.capstone.snapspot.ui.widget

import com.capstone.snapspot.core.CourseCard
import com.capstone.snapspot.core.WidgetKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WidgetBodyTest {
    @Test
    fun `no gifticons gives the same message for both widgets and sizes`() {
        for (kind in WidgetKind.entries) for (compact in listOf(false, true)) {
            assertEquals("저장한 기프티콘이 없어요", emptyMessage(kind, hasGifticons = false, compact = compact))
        }
    }

    @Test
    fun `expiring widget never mentions branches`() {
        assertEquals("저장한 기프티콘이 없어요", emptyMessage(WidgetKind.EXPIRING, hasGifticons = true))
    }

    @Test
    fun `nearby widget with gifticons but no branch near`() {
        assertEquals("근처에 쓸 수 있는 곳이 없어요", emptyMessage(WidgetKind.NEARBY, hasGifticons = true))
        assertEquals("근처 지점이 없어요", emptyMessage(WidgetKind.NEARBY, hasGifticons = true, compact = true))
    }

    @Test
    fun `the course link names the course the widget shows`() {
        val card = CourseCard("p_abc", "연남동 동선", 3, 20, 0, emptyList(), emptyList())
        assertEquals("route/p_abc", courseLink(card))
    }

    @Test
    fun `stop names that do not all fit end with how many are left out`() {
        val names = listOf("로우키", "버터컵", "어니언", "대림창고")
        assertEquals(names to null, stopLines(names, 4))
        assertEquals(names to null, stopLines(names, 6))
        assertEquals(listOf("로우키", "버터컵") to "외 2곳", stopLines(names, 3))
        assertEquals(listOf("로우키") to "외 3곳", stopLines(names, 2))
        assertEquals(listOf("로우키") to null, stopLines(names, 1))
        assertEquals(emptyList<String>() to null, stopLines(names, 0))
        assertEquals(emptyList<String>() to null, stopLines(names, -2))
    }

    @Test
    fun `a short course title counts as one line, a long one as two`() {
        assertEquals(true, fitsOneLine("성수동 동선", 16f, 150f))
        assertEquals(false, fitsOneLine("성수동 서울숲 카페거리 동선", 16f, 150f))
        // A larger system font makes the same title too wide.
        assertEquals(false, fitsOneLine("성수동 서울숲 동선", 16f * 1.3f, 150f))
    }
}

package com.capstone.snapspot.ui.settings

import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_HOURS_MAX
import com.capstone.snapspot.core.REGION_HOURS_MIN
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HoursWheelMathTest {
    private val min = REGION_HOURS_MIN
    private val max = REGION_HOURS_MAX
    private val count = max - min + 1

    @Test
    fun `the first row is the shortest time and the last row the longest`() {
        assertEquals(0, wheelIndex(min))
        assertEquals(count - 1, wheelIndex(max))
        assertEquals(0, wheelIndex(1)) // out of range values stay on a row
        assertEquals(count - 1, wheelIndex(99))
    }

    @Test
    fun `every whole hour survives the trip from hours to row and back`() {
        for (h in min..max) assertEquals(h, wheelHours(wheelIndex(h)), "hours $h")
    }

    @Test
    fun `the default sits on its own row`() {
        assertEquals(REGION_HOURS_DEFAULT, wheelHours(wheelIndex(REGION_HOURS_DEFAULT)))
        assertEquals(REGION_HOURS_DEFAULT - min, wheelIndex(REGION_HOURS_DEFAULT))
    }

    @Test
    fun `a row index past either end shows the nearest end`() {
        assertEquals(min, wheelHours(-3))
        assertEquals(max, wheelHours(count + 5))
    }

    @Test
    fun `less than half a row away still picks the row, more than half picks the next`() {
        val row = 44f
        assertEquals(5, wheelSelected(5 * row + 0.4f * row, row, count))
        assertEquals(6, wheelSelected(5 * row + 0.6f * row, row, count))
        assertEquals(4, wheelSelected(5 * row - 0.6f * row, row, count))
    }

    @Test
    fun `scrolling past the ends keeps the first or last row`() {
        assertEquals(0, wheelSelected(-200f, 44f, count))
        assertEquals(count - 1, wheelSelected(99999f, 44f, count))
        assertEquals(0, wheelSelected(100f, 0f, count)) // no row height yet
    }

    @Test
    fun `the picked row is the boldest and rows fade the farther they are`() {
        assertEquals(1f, wheelEmphasis(0f), 1e-6f)
        assertTrue(wheelEmphasis(1f) < wheelEmphasis(0f))
        assertTrue(wheelEmphasis(2f) < wheelEmphasis(1f))
        assertEquals(0f, wheelEmphasis(3f), 1e-6f)
        assertEquals(0f, wheelEmphasis(10f), 1e-6f)
        assertEquals(wheelEmphasis(1.5f), wheelEmphasis(-1.5f), 1e-6f) // above and below look the same
    }
}

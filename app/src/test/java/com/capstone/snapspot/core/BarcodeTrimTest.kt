package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class BarcodeTrimTest {
    private val w = 120
    private fun white() = IntArray(w) { 255 }
    /** Bars: 2px dark, 2px light across the middle. */
    private fun bars() = IntArray(w) { x -> if (x in 10 until 110 && (x / 2) % 2 == 0) 0 else 255 }
    /** A line of "text": many edges, but a different pattern from the bars. */
    private fun text(seed: Int) = IntArray(w) { x -> if (x in 5 until 115 && ((x * 7 + seed * 3) / 3) % 3 == 0) 20 else 250 }

    @Test
    fun `text above and digits below are cut, blank margins kept`() {
        val rows = List(4) { white() } + List(6) { text(it) } + List(3) { white() } + List(20) { bars() } +
            List(2) { white() } + List(5) { text(it + 10) } + List(2) { white() }
        val keep = trimToBars(rows, maxMargin = 8)!!
        assertEquals(10, keep.first) // the 3 blank rows above the bars stay, the text does not
        assertEquals(10 + 3 + 20 + 2 - 1, keep.last) // bars and 2 blank rows below, not the digits
    }

    @Test
    fun `margins are capped`() {
        val rows = List(30) { white() } + List(10) { bars() } + List(30) { white() }
        val keep = trimToBars(rows, maxMargin = 4)!!
        assertEquals(26..43, keep)
    }

    @Test
    fun `no bars keeps the crop as it is`() {
        assertNull(trimToBars(List(10) { white() }))
        assertNull(trimToBars(emptyList()))
    }

    @Test
    fun `a real gifticon screenshot loses the product name above the barcode`() {
        // docs/samples/gifticons/gifticon-01.png: name text around y 1256..1308, bars 1350..1551, digits 1580..1608.
        // The sample's rows, run-length coded (see the file header); kept as text because the Android unit test
        // classpath has no image decoder.
        val top = 1240
        val rows = File("src/test/resources/barcode/gifticon-01-rows.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                line.split(" ").flatMap { run ->
                    val (v, n) = run.split("*").map(String::toInt)
                    List(n) { v }
                }.toIntArray()
            }
        val keep = trimToBars(rows, maxMargin = 10)!!
        val first = top + keep.first
        val last = top + keep.last
        assertTrue(first in 1312..1352, "top $first")
        assertTrue(last in 1548..1576, "bottom $last")
    }
}

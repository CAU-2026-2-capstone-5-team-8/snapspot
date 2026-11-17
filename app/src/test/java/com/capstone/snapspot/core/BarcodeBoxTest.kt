package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BarcodeBoxTest {
    private val w = 1024
    private val h = 2000

    /** A typical gifticon barcode on a 1024px-wide screenshot: 600×150. */
    private val linear = Box(212, 1400, 812, 1550)

    @Test
    fun `nothing found gives null`() {
        assertNull(widgetBarcodeBox(emptyList(), w, h, null))
        assertNull(widgetBarcodeBox(emptyList(), w, h, "1234567890"))
    }

    @Test
    fun `an empty image gives null`() {
        assertNull(widgetBarcodeBox(listOf(Barcode(linear)), 0, h, null))
        assertNull(widgetBarcodeBox(listOf(Barcode(linear)), w, -1, null))
    }

    @Test
    fun `a single barcode is padded with a quiet zone`() {
        val got = widgetBarcodeBox(listOf(Barcode(linear, "123456789012")), w, h, null)!!
        // height 150: 15px above and below; width 600: 48px at the sides (8% beats 25% of height)
        assertEquals(Box(164, 1385, 860, 1565), got)
    }

    @Test
    fun `the side quiet zone follows the height when the code is short and narrow`() {
        // 100×40: width share 8, height share 10, floor 8 -> 10 at the sides; 4 above and below
        val got = withQuietZone(Box(500, 500, 600, 540), w, h)
        assertEquals(Box(490, 496, 610, 544), got)
    }

    @Test
    fun `small codes still get the minimum margins`() {
        // 40×10: every share rounds below the floors
        val got = withQuietZone(Box(500, 500, 540, 510), w, h)
        assertEquals(Box(500 - H_PAD_MIN, 500 - V_PAD_MIN, 540 + H_PAD_MIN, 510 + V_PAD_MIN), got)
    }

    @Test
    fun `the padding stays on the image`() {
        val edge = Box(0, 0, 1024, 150)
        assertEquals(Box(0, 0, 1024, 165), widgetBarcodeBox(listOf(Barcode(edge)), w, h, null))
        val bottomRight = Box(700, 1900, 1024, 2000)
        val got = widgetBarcodeBox(listOf(Barcode(bottomRight)), w, h, null)!!
        assertEquals(1024, got.right)
        assertEquals(2000, got.bottom)
        assertTrue(got.left < 700 && got.top < 1900)
    }

    @Test
    fun `a box running off the image is clamped before padding`() {
        val got = widgetBarcodeBox(listOf(Barcode(Box(-50, 1400, 1100, 1550))), w, h, null)!!
        assertEquals(Box(0, 1385, 1024, 1565), got)
    }

    @Test
    fun `a box entirely off the image is ignored`() {
        assertNull(widgetBarcodeBox(listOf(Barcode(Box(1100, 10, 1400, 100))), w, h, null))
        assertNull(widgetBarcodeBox(listOf(Barcode(Box(10, -300, 300, -10))), w, h, null))
    }

    @Test
    fun `swapped corners are read as the same rectangle`() {
        val swapped = Box(linear.right, linear.bottom, linear.left, linear.top)
        assertEquals(widgetBarcodeBox(listOf(Barcode(linear)), w, h, null), widgetBarcodeBox(listOf(Barcode(swapped)), w, h, null))
    }

    @Test
    fun `tiny and degenerate boxes are rejected`() {
        val bad = listOf(
            Box(100, 100, 100, 200), // no width
            Box(100, 100, 400, 100), // no height
            Box(100, 100, 400, 105), // thinner than the minimum side
            Box(100, 100, 120, 120), // a speck: both sides under the long-side minimum
        )
        for (b in bad) assertNull(widgetBarcodeBox(listOf(Barcode(b)), w, h, null), "$b")
        // the smallest that passes
        val ok = Box(100, 100, 100 + BARCODE_MIN_LONG_SIDE, 100 + BARCODE_MIN_SIDE)
        assertTrue(widgetBarcodeBox(listOf(Barcode(ok)), w, h, null) != null)
    }

    @Test
    fun `junk is skipped in favour of a real barcode`() {
        val got = widgetBarcodeBox(listOf(Barcode(Box(5, 5, 9, 9)), Barcode(linear)), w, h, null)
        assertEquals(withQuietZone(linear, w, h), got)
    }

    @Test
    fun `the barcode matching the stored number wins`() {
        val qr = Box(100, 200, 500, 600) // larger, and square
        val other = Box(100, 800, 900, 950) // wider 1D code
        val mine = Box(300, 1400, 700, 1500)
        val boxes = listOf(Barcode(qr, "https://example.com"), Barcode(other, "999999999999"), Barcode(mine, "123456789012"))
        assertEquals(withQuietZone(mine, w, h), widgetBarcodeBox(boxes, w, h, "123456789012"))
    }

    @Test
    fun `the stored number matches ignoring spaces and dashes`() {
        val other = Box(100, 800, 900, 950)
        val mine = Box(300, 1400, 700, 1500)
        val boxes = listOf(Barcode(other, "999999999999"), Barcode(mine, "123456789012"))
        assertEquals(withQuietZone(mine, w, h), widgetBarcodeBox(boxes, w, h, "1234 5678-9012"))
    }

    @Test
    fun `a stored number nothing matches falls back to the widest 1D code`() {
        val qr = Box(100, 200, 600, 700)
        val narrow = Box(100, 800, 400, 900)
        val wide = Box(100, 1000, 900, 1150)
        val boxes = listOf(Barcode(qr, "x"), Barcode(narrow, "1"), Barcode(wide, "2"))
        assertEquals(withQuietZone(wide, w, h), widgetBarcodeBox(boxes, w, h, "000"))
        assertEquals(withQuietZone(wide, w, h), widgetBarcodeBox(boxes, w, h, null))
        assertEquals(withQuietZone(wide, w, h), widgetBarcodeBox(boxes, w, h, "  "))
    }

    @Test
    fun `a 1D code beats a larger QR code`() {
        val qr = Box(100, 100, 700, 700)
        val boxes = listOf(Barcode(qr), Barcode(linear))
        assertEquals(withQuietZone(linear, w, h), widgetBarcodeBox(boxes, w, h, null))
    }

    @Test
    fun `without a 1D-looking code the largest is taken`() {
        val small = Box(100, 100, 200, 200)
        val big = Box(300, 300, 700, 700)
        assertEquals(withQuietZone(big, w, h), widgetBarcodeBox(listOf(Barcode(small), Barcode(big)), w, h, null))
    }

    @Test
    fun `a box exactly twice as wide as tall counts as 1D`() {
        val twoToOne = Box(100, 100, 300, 200)
        val square = Box(400, 400, 800, 800)
        assertEquals(withQuietZone(twoToOne, w, h), widgetBarcodeBox(listOf(Barcode(square), Barcode(twoToOne)), w, h, null))
    }

    @Test
    fun `when two codes share the stored number the larger is taken`() {
        val a = Box(100, 100, 300, 160)
        val b = Box(100, 500, 800, 650)
        val boxes = listOf(Barcode(a, "123"), Barcode(b, "123"))
        assertEquals(withQuietZone(b, w, h), widgetBarcodeBox(boxes, w, h, "123"))
    }

    @Test
    fun `a non-numeric stored value matches exactly after trimming`() {
        val a = Box(100, 100, 900, 250)
        val b = Box(100, 500, 400, 600)
        val boxes = listOf(Barcode(a, "OTHER"), Barcode(b, "ABC-XYZ"))
        // "ABC-XYZ" has no digits, so it is compared as text
        assertEquals(withQuietZone(b, w, h), widgetBarcodeBox(boxes, w, h, " ABC-XYZ "))
    }

    @Test
    fun `the result always lies within the image`() {
        val boxes = listOf(
            Box(-10, -10, 2000, 3000), Box(0, 1990, 1024, 2000), Box(1000, 0, 1024, 40), linear,
        )
        for (b in boxes) {
            val got = widgetBarcodeBox(listOf(Barcode(b)), w, h, null) ?: continue
            assertTrue(got.left >= 0 && got.top >= 0 && got.right <= w && got.bottom <= h, "$b -> $got")
            assertTrue(got.right > got.left && got.bottom > got.top, "$b -> $got")
        }
    }
}

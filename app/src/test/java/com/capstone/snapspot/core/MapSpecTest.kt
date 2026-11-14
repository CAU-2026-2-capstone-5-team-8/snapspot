package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.hypot

class MapSpecTest {
    private val seongsu = Coords(37.5446, 127.0565)
    private val ttukseom = Coords(37.5474, 127.0473)
    private val yeonbang = Coords(37.5430, 127.0530)

    private fun spec(vararg c: Coords, me: Coords? = null, route: List<Coords> = emptyList()) =
        MapSpec(c.map { MapPin(it, PinKind.OTHER) }, me, route)

    private fun near(a: Float, b: Float, tol: Float = 0.5f) = assertTrue(abs(a - b) <= tol, "$a vs $b")

    @Test
    fun `every pin, the user and the route land inside the padding`() {
        val far = Coords(37.5500, 127.0600)
        val s = spec(seongsu, ttukseom, me = yeonbang, route = listOf(seongsu, far))
        val f = mapFrame(s, 400, 240, paddingPx = 24)
        for (c in listOf(seongsu, ttukseom, yeonbang, far)) {
            val (x, y) = f.toPx(c)
            assertTrue(x >= 23.5f && x <= 376.5f, "x=$x for $c")
            assertTrue(y >= 23.5f && y <= 216.5f, "y=$y for $c")
        }
    }

    @Test
    fun `the binding side touches the padding and the frame is centered`() {
        // Two points side by side: width binds, so they sit exactly on the left and right padding.
        val a = Coords(37.5446, 127.0400)
        val b = Coords(37.5446, 127.0600)
        val f = mapFrame(spec(a, b), 400, 200, paddingPx = 20)
        near(f.toPx(a).first, 20f)
        near(f.toPx(b).first, 380f)
        near(f.toPx(a).second, 100f)
    }

    @Test
    fun `keeps the aspect ratio so a square in meters stays square`() {
        val f = mapFrame(spec(seongsu, ttukseom), 300, 150, paddingPx = 10)
        // 100 m east and 100 m north of the center span the same number of pixels.
        val c = Coords((f.bounds.north + f.bounds.south) / 2, (f.bounds.east + f.bounds.west) / 2)
        val east = Coords(c.latitude, c.longitude + 100 / (111_320.0 * kotlin.math.cos(Math.toRadians(c.latitude))))
        val north = Coords(c.latitude + 100 / 111_320.0, c.longitude)
        val (cx, cy) = f.toPx(c)
        val dx = f.toPx(east).first - cx
        val dy = cy - f.toPx(north).second
        assertTrue(abs(dx - dy) / dx < 0.01, "dx=$dx dy=$dy")
    }

    @Test
    fun `a lone pin gets at least the minimum span, centered`() {
        val f = mapFrame(spec(seongsu), 200, 100, paddingPx = 10, minSpanMeters = 300.0)
        assertTrue(abs(f.widthMeters - 300.0) < 3.0, "width ${f.widthMeters}")
        val (x, y) = f.toPx(seongsu)
        near(x, 100f)
        near(y, 50f)
    }

    @Test
    fun `an empty spec still gives a usable frame`() {
        val f = mapFrame(MapSpec(emptyList(), null, emptyList()), 100, 100, paddingPx = 8)
        assertTrue(f.bounds.north > f.bounds.south && f.bounds.east > f.bounds.west)
    }

    @Test
    fun `capture rect cuts the frame out of a larger capture`() {
        val f = mapFrame(spec(seongsu, ttukseom), 400, 200, paddingPx = 20)
        val b = f.bounds
        // A capture exactly the frame at the same size maps to the whole capture.
        val same = captureRect(f, b, 400, 200)!!
        near(same[0], 0f); near(same[1], 0f); near(same[2], 400f); near(same[3], 200f)
        // A capture twice as wide on each side (in degrees) and twice the pixels: the frame is the middle half.
        val dLng = b.east - b.west
        val wide = GeoBounds(b.south - 0.01, b.west - dLng / 2, b.north + 0.01, b.east + dLng / 2)
        val r = captureRect(f, wide, 800, 1000)
        assertNotNull(r)
        r!!
        near(r[0], 200f, 1f); near(r[2], 600f, 1f)
    }

    @Test
    fun `capture rect refuses a capture that misses part of the frame or is too coarse`() {
        val f = mapFrame(spec(seongsu, ttukseom), 400, 200, paddingPx = 20)
        val b = f.bounds
        val shifted = b.copy(west = b.west + 0.001, east = b.east + 0.001)
        assertNull(captureRect(f, shifted, 400, 200))
        // Covers the frame but only with 100 px across it: blown up 4×.
        val dLng = b.east - b.west
        val huge = GeoBounds(b.south - 0.05, b.west - 1.5 * dLng, b.north + 0.05, b.east + 1.5 * dLng)
        assertNull(captureRect(f, huge, 400, 400))
    }

    @Test
    fun `catmull-rom passes through every point and stays smooth`() {
        val pts = listOf(0f to 100f, 50f to 20f, 100f to 80f, 150f to 10f, 200f to 90f)
        val c = catmullRom(pts, segmentsPerSpan = 10)
        assertEquals((pts.size - 1) * 10 + 1, c.size)
        pts.forEachIndexed { i, p -> assertEquals(p, c[i * 10]) }
        // No sharp corners: consecutive steps turn by well under 90 degrees.
        for (i in 1 until c.size - 1) {
            val ax = c[i].first - c[i - 1].first; val ay = c[i].second - c[i - 1].second
            val bx = c[i + 1].first - c[i].first; val by = c[i + 1].second - c[i].second
            val cos = (ax * bx + ay * by) / (hypot(ax, ay) * hypot(bx, by))
            assertTrue(cos > 0.3f, "turn at $i: cos=$cos")
        }
        // Centripetal: hardly overshoots the points' own range.
        assertTrue(c.all { it.second in 0f..110f && it.first in -5f..205f })
    }

    @Test
    fun `catmull-rom handles tiny inputs and repeats`() {
        assertEquals(emptyList<Pair<Float, Float>>(), catmullRom(emptyList()))
        assertEquals(listOf(3f to 4f), catmullRom(listOf(3f to 4f)))
        assertEquals(listOf(3f to 4f), catmullRom(listOf(3f to 4f, 3f to 4f)))
        val line = catmullRom(listOf(0f to 0f, 10f to 0f), segmentsPerSpan = 5)
        assertEquals(6, line.size)
        assertTrue(line.all { abs(it.second) < 1e-4f })
        assertEquals(listOf(0f, 2f, 4f, 6f, 8f, 10f), line.map { Math.round(it.first * 1000) / 1000f })
        val withRepeat = catmullRom(listOf(0f to 0f, 10f to 0f, 10f to 0f, 20f to 5f), segmentsPerSpan = 4)
        assertEquals(9, withRepeat.size)
        assertTrue(withRepeat.all { !it.first.isNaN() && !it.second.isNaN() })
    }

    @Test
    fun `dots are evenly spaced along a bent path`() {
        val d = dots(listOf(0f to 0f, 10f to 0f, 10f to 10f), spacing = 4f)
        assertEquals(listOf(0f to 0f, 4f to 0f, 8f to 0f, 10f to 2f, 10f to 6f, 10f to 10f), d)
        assertEquals(emptyList<Pair<Float, Float>>(), dots(emptyList(), 4f))
        assertEquals(listOf(1f to 1f), dots(listOf(1f to 1f), 4f))
    }

    @Test
    fun `dashes alternate dash and gap along the path`() {
        val d = dashes(listOf(0f to 0f, 10f to 0f, 10f to 10f), dash = 4f, gap = 2f)
        assertEquals(listOf(0f to 0f, 4f to 0f), d[0])
        assertEquals(listOf(6f to 0f, 10f to 0f), d[1])
        assertEquals(listOf(10f to 2f, 10f to 6f), d[2])
        assertEquals(listOf(10f to 8f, 10f to 10f), d[3])
        assertEquals(4, d.size)
        assertEquals(emptyList<List<Pair<Float, Float>>>(), dashes(listOf(0f to 0f), 4f, 2f))
    }

    @Test
    fun `captures again only after time passes or the view moves`() {
        val t = 1_000_000L
        assertTrue(shouldCaptureMap(t, seongsu, null, null))
        assertTrue(!shouldCaptureMap(t + 60_000, seongsu, t, seongsu))
        assertTrue(shouldCaptureMap(t + 10 * 60_000, seongsu, t, seongsu))
        assertTrue(shouldCaptureMap(t + 60_000, ttukseom, t, seongsu)) // ~860 m away
        assertTrue(!shouldCaptureMap(t + 60_000, Coords(37.5450, 127.0565), t, seongsu)) // ~45 m
    }

    @Test
    fun `a bottom inset keeps every point above the covered part`() {
        val a = Coords(37.5000, 127.0000)
        val b = Coords(37.5040, 127.0060)
        val spec = MapSpec(pins = listOf(MapPin(a, PinKind.MAIN)), me = b, route = listOf(b, a), bottomInset = 0.4f)
        val f = mapFrame(spec, 400, 200, paddingPx = 10)
        for (c in listOf(a, b)) {
            val (x, y) = f.toPx(c)
            assertTrue(x in 0f..400f, "x $x")
            assertTrue(y in 0f..(200f * 0.6f), "y $y")
        }
    }

    @Test
    fun `a narrow capture covers the middle of a wide frame`() {
        val sp = MapSpec(pins = listOf(MapPin(Coords(37.50, 127.00), PinKind.MAIN), MapPin(Coords(37.50, 127.01), PinKind.OTHER)), me = null, route = emptyList())
        val f = mapFrame(sp, 400, 200, paddingPx = 0)
        val b = f.bounds
        val span = b.east - b.west
        val cap = GeoBounds(south = b.south - 0.01, west = b.west + span * 0.2, north = b.north + 0.01, east = b.east - span * 0.2)
        val (src, dst) = captureOverlap(f, cap, 600, 1200)!!
        near(dst[0], 80f, 2f); near(dst[2], 320f, 2f)
        near(src[0], 0f, 1f); near(src[2], 600f, 1f)
        // Covering under half of the frame is not used.
        val thin = GeoBounds(south = cap.south, west = b.west + span * 0.45, north = cap.north, east = b.east - span * 0.45)
        assertNull(captureOverlap(f, thin, 600, 1200))
    }
}

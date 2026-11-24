package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.math.roundToInt

class SpeedProbeTest {
    private val a = Coords(37.5000, 127.0000)

    /** 0.001 degrees north of [a]: about 111 m. */
    private val b = Coords(37.5010, 127.0000)

    /** A fix `atMs` into the window. Without a `speed` it is a Wi-Fi or cell fix. */
    private fun fix(
        atMs: Long,
        speed: Float? = null,
        accuracyM: Float? = null,
        speedAccuracy: Float? = null,
        at: Coords = a,
    ) = SpeedSample(atMs, at, speed, accuracyM, speedAccuracy)

    /** `size` seconds, empty but for the ones given as `second to speed`. */
    private fun seconds(vararg speeds: Pair<Int, Float>, size: Int = 60): List<Float?> {
        val bySecond = speeds.toMap()
        return List(size) { bySecond[it] }
    }

    /** Second by second: an empty second must be empty, a speed may differ by rounding only. */
    private fun assertSpeeds(expected: List<Float?>, actual: List<Float?>) {
        assertEquals(expected.size, actual.size, "seconds")
        expected.forEachIndexed { second, want ->
            val got = actual[second]
            if (want == null) {
                assertNull(got, "second $second")
            } else {
                assertNotNull(got, "second $second")
                assertEquals(want, got!!, 0.001f, "second $second")
            }
        }
    }

    /** A summary with nothing in it, to fill in one figure at a time. */
    private val bare = SpeedProbeSummary(
        fixes = 0, firstMs = null, firstSpeedMs = null, speedN = 0, median = null, max = null, fastS = 0,
        accuracyM = null, speedAccuracy = null, distM = null, spanMs = null, perSecond = emptyList(),
    )

    @Test
    fun `a window without a fix is sixty empty seconds and nothing else`() {
        val s = summarizeSpeedProbe(emptyList())
        assertEquals(0, s.fixes)
        assertNull(s.firstMs)
        assertNull(s.firstSpeedMs)
        assertEquals(0, s.speedN)
        assertNull(s.median)
        assertNull(s.max)
        assertEquals(0, s.fastS)
        assertNull(s.accuracyM)
        assertNull(s.speedAccuracy)
        assertNull(s.distM)
        assertNull(s.spanMs)
        assertSpeeds(seconds(), s.perSecond)
        assertEquals("no_fix", speedProbeOutcome(s, complete = true))
        assertEquals("fixes=0;speed_n=0;fast=0s;speeds=" + List(60) { "-" }.joinToString(","), s.describe())
    }

    @Test
    fun `fixes without a speed count as fixes and leave the speed figures empty`() {
        // Wi-Fi fixes: a position and its accuracy, never a speed.
        val s = summarizeSpeedProbe(listOf(fix(1_500, accuracyM = 20f), fix(21_500, accuracyM = 30f), fix(41_500, accuracyM = 40f)))
        assertEquals(3, s.fixes)
        assertEquals(1_500L, s.firstMs)
        assertNull(s.firstSpeedMs)
        assertEquals(0, s.speedN)
        assertNull(s.median)
        assertNull(s.max)
        assertEquals(0, s.fastS)
        assertEquals(30f, s.accuracyM!!, 0.001f)
        assertNull(s.speedAccuracy)
        assertSpeeds(seconds(), s.perSecond)
        assertEquals("finished", speedProbeOutcome(s, complete = true))
        assertEquals(
            "fixes=3;first=1.5s;speed_n=0;fast=0s;acc=30.0;dist=0;span=40s;speeds=" + List(60) { "-" }.joinToString(","),
            s.describe(),
        )
    }

    @Test
    fun `a steady fast speed makes every second of the window fast`() {
        val s = summarizeSpeedProbe(List(60) { fix(it * 1000L, speed = 6.0f) })
        assertEquals(60, s.fixes)
        assertEquals(0L, s.firstMs)
        assertEquals(0L, s.firstSpeedMs)
        assertEquals(60, s.speedN)
        assertEquals(6.0f, s.median!!, 0.001f)
        assertEquals(6.0f, s.max!!, 0.001f)
        assertEquals(60, s.fastS)
        assertSpeeds(List(60) { 6.0f }, s.perSecond)
    }

    @Test
    fun `one jump among slow speeds is one fast second and leaves the median slow`() {
        val s = summarizeSpeedProbe(List(60) { fix(it * 1000L, speed = if (it == 30) 9.0f else 1.0f) })
        assertEquals(60, s.speedN)
        assertEquals(1, s.fastS)
        assertEquals(1.0f, s.median!!, 0.001f)
        assertEquals(9.0f, s.max!!, 0.001f)
        assertSpeeds(List(60) { if (it == 30) 9.0f else 1.0f }, s.perSecond)
    }

    @Test
    fun `exactly the vehicle speed is a fast second and just under it is not`() {
        assertEquals(1, summarizeSpeedProbe(listOf(fix(0, speed = 2.8f))).fastS)
        assertEquals(1, summarizeSpeedProbe(listOf(fix(0, speed = VEHICLE_SPEED_MPS))).fastS)
        val under = summarizeSpeedProbe(listOf(fix(0, speed = 2.79f)))
        assertEquals(0, under.fastS)
        assertEquals(1, under.speedN) // still a speed, only not a fast one
    }

    @Test
    fun `fixes from before the window or from its end onwards are left out`() {
        val s = summarizeSpeedProbe(listOf(
            fix(-500L, speed = 9.0f),
            fix(-1L, speed = 9.0f),
            fix(0, speed = 1.0f),
            fix(59_999, speed = 2.0f),
            fix(60_000, speed = 9.0f),
            fix(75_000, speed = 9.0f),
        ))
        assertEquals(2, s.fixes)
        assertEquals(0L, s.firstMs)
        assertEquals(2, s.speedN)
        assertEquals(2.0f, s.max!!, 0.001f)
        assertEquals(0, s.fastS)
        assertEquals(59_999L, s.spanMs)
        assertSpeeds(seconds(0 to 1.0f, 59 to 2.0f), s.perSecond)
    }

    @Test
    fun `a window cut short keeps the seconds it ran and reads as interrupted`() {
        val s = summarizeSpeedProbe(
            listOf(fix(1_000, speed = 3.0f), fix(20_400, speed = 4.0f), fix(20_500, speed = 9.0f), fix(30_000, speed = 9.0f)),
            coveredMs = 20_500,
        )
        assertEquals(21, s.perSecond.size)
        assertEquals(2, s.fixes)
        assertEquals(4.0f, s.max!!, 0.001f)
        assertEquals(2, s.fastS)
        assertEquals(19_400L, s.spanMs)
        assertSpeeds(seconds(1 to 3.0f, 20 to 4.0f, size = 21), s.perSecond)
        assertEquals("interrupted", speedProbeOutcome(s, complete = false))
    }

    @Test
    fun `a covered time longer than the window is cut to the window, and none at all leaves nothing`() {
        val samples = listOf(fix(0, speed = 1.0f), fix(59_000, speed = 2.0f), fix(60_000, speed = 9.0f), fix(80_000, speed = 9.0f))

        val long = summarizeSpeedProbe(samples, coveredMs = 90_000)
        assertEquals(60, long.perSecond.size)
        assertEquals(2, long.fixes)
        assertEquals(2.0f, long.max!!, 0.001f)
        assertSpeeds(seconds(0 to 1.0f, 59 to 2.0f), long.perSecond)

        val none = summarizeSpeedProbe(samples, coveredMs = 0)
        assertEquals(0, none.perSecond.size)
        assertEquals(0, none.fixes)
        assertNull(none.firstMs)
        assertNull(none.max)
        assertEquals(0, none.fastS)
        assertEquals("fixes=0;speed_n=0;fast=0s;speeds=", none.describe())
        assertEquals(none, summarizeSpeedProbe(samples, coveredMs = -5_000L)) // below zero counts as zero
    }

    @Test
    fun `a second with several fixes takes the last one that carried a speed`() {
        val s = summarizeSpeedProbe(listOf(
            fix(5_100, speed = 1.0f), fix(5_900, speed = 3.0f),   // the later speed
            fix(7_200, speed = 4.0f), fix(7_800),                 // the last fix has no speed: the one before it
            fix(9_300), fix(9_600),                               // no speed at all
            fix(11_100, speed = 9.0f), fix(11_900, speed = 1.0f), // fast, then slow: a slow second
        ))
        assertSpeeds(seconds(5 to 3.0f, 7 to 4.0f, 11 to 1.0f), s.perSecond)
        assertEquals(8, s.fixes)
        assertEquals(5, s.speedN)
        assertEquals(2, s.fastS)
        assertEquals(9.0f, s.max!!, 0.001f) // the highest of all the speeds, not of the seconds
    }

    @Test
    fun `the order the fixes arrive in does not change the summary`() {
        val inOrder = listOf(
            fix(500, accuracyM = 40f),
            fix(2_000, speed = 1.0f, accuracyM = 10f),
            fix(2_600, speed = 5.0f, accuracyM = 12f),
            fix(30_000, accuracyM = 30f),
            fix(45_500, speed = 3.0f, accuracyM = 8f, at = b),
        )
        val s = summarizeSpeedProbe(listOf(inOrder[4], inOrder[2], inOrder[0], inOrder[1], inOrder[3]))
        assertEquals(summarizeSpeedProbe(inOrder), s)
        assertEquals(500L, s.firstMs)        // the earliest fix, not the first one handed in
        assertEquals(2_000L, s.firstSpeedMs) // and the earliest one that carried a speed
        assertEquals(45_000L, s.spanMs)
        assertEquals(distanceMeters(a, b).roundToInt(), s.distM)
        assertEquals(3.0f, s.median!!, 0.001f)
        assertEquals(12.0f, s.accuracyM!!, 0.001f)
        assertSpeeds(seconds(2 to 5.0f, 45 to 3.0f), s.perSecond) // second 2: the later fix, though it was handed in first
    }

    @Test
    fun `the median is the middle value, or the mean of the middle two`() {
        val odd = summarizeSpeedProbe(listOf(fix(0, speed = 5.0f), fix(1_000, speed = 1.0f), fix(2_000, speed = 2.0f)))
        assertEquals(2.0f, odd.median!!, 0.001f)

        val even = summarizeSpeedProbe(listOf(fix(0, speed = 5.0f), fix(1_000, speed = 1.0f), fix(2_000, speed = 2.0f), fix(3_000, speed = 8.0f)))
        assertEquals(3.5f, even.median!!, 0.001f)

        // Each median is over the fixes that carried that value.
        val mixed = summarizeSpeedProbe(listOf(
            fix(0, speed = 5.0f, accuracyM = 12f, speedAccuracy = 0.5f),
            fix(1_000, speed = 1.0f, accuracyM = 4f),
            fix(2_000, accuracyM = 30f),
            fix(3_000, speed = 2.0f, accuracyM = 6f, speedAccuracy = 1.5f),
            fix(4_000),
        ))
        assertEquals(2.0f, mixed.median!!, 0.001f)        // 1, 2, 5
        assertEquals(9.0f, mixed.accuracyM!!, 0.001f)     // 4, 6, 12, 30
        assertEquals(1.0f, mixed.speedAccuracy!!, 0.001f) // 0.5, 1.5
    }

    @Test
    fun `distance and time run from the first fix to the last and need two fixes at different times`() {
        val two = summarizeSpeedProbe(listOf(fix(3_000, at = a), fix(43_000, at = b)))
        assertEquals(distanceMeters(a, b).roundToInt(), two.distM)
        assertEquals(111, two.distM)
        assertEquals(40_000L, two.spanMs)

        // A straight line between the two ends, not the way walked in between.
        val detour = summarizeSpeedProbe(listOf(fix(3_000, at = a), fix(20_000, at = Coords(37.5100, 127.0000)), fix(43_000, at = b)))
        assertEquals(111, detour.distM)
        assertEquals(40_000L, detour.spanMs)

        val one = summarizeSpeedProbe(listOf(fix(3_000, at = a)))
        assertNull(one.distM)
        assertNull(one.spanMs)

        val sameTime = summarizeSpeedProbe(listOf(fix(3_000, at = a), fix(3_000, at = b)))
        assertEquals(2, sameTime.fixes)
        assertNull(sameTime.distM)
        assertNull(sameTime.spanMs)
    }

    @Test
    fun `a position that is not a number gives no distance and does not stop the summary`() {
        val s = summarizeSpeedProbe(listOf(fix(3_000, speed = 1.0f, at = a), fix(43_000, speed = 2.0f, at = Coords(Double.NaN, 127.0000))))
        assertEquals(2, s.fixes)
        assertNull(s.distM)
        assertEquals(40_000L, s.spanMs)
        assertEquals(1.5f, s.median!!, 0.001f)
        // The line still comes out, without the distance.
        assertEquals(false, s.describe().contains("dist="))
        assertEquals(true, s.describe().contains("span=40s"))
    }

    @Test
    fun `the record line gives the figures in order, with one decimal and a unit, and leaves out what is missing`() {
        val full = SpeedProbeSummary(
            fixes = 58, firstMs = 1_200, firstSpeedMs = 2_300, speedN = 56, median = 6.1f, max = 9.8f, fastS = 31,
            accuracyM = 5.4f, speedAccuracy = 0.4f, distM = 312, spanMs = 56_600,
            perSecond = listOf(null, null, 0.3f, 1.2f, null, 6.1f, 9.8f),
        )
        assertEquals(
            "fixes=58;first=1.2s;first_speed=2.3s;speed_n=56;median=6.1;max=9.8;fast=31s;acc=5.4;sacc=0.4;dist=312;span=57s;" +
                "speeds=-,-,0.3,1.2,-,6.1,9.8",
            full.describe(),
        )

        assertEquals("fixes=0;speed_n=0;fast=0s;speeds=", bare.describe())
        assertEquals("fixes=0;first=1.2s;speed_n=0;fast=0s;speeds=", bare.copy(firstMs = 1_200).describe())
        assertEquals("fixes=0;first_speed=2.3s;speed_n=0;fast=0s;speeds=", bare.copy(firstSpeedMs = 2_300).describe())
        assertEquals("fixes=0;speed_n=0;median=6.0;max=12.0;fast=0s;speeds=", bare.copy(median = 6f, max = 12f).describe())
        assertEquals("fixes=0;speed_n=0;fast=0s;acc=5.4;sacc=0.5;speeds=", bare.copy(accuracyM = 5.44f, speedAccuracy = 0.46f).describe())
        assertEquals("fixes=0;speed_n=0;fast=0s;dist=312;speeds=", bare.copy(distM = 312).describe())
        assertEquals("fixes=0;speed_n=0;fast=0s;span=57s;speeds=", bare.copy(spanMs = 56_600).describe())
        assertEquals("fixes=0;speed_n=0;fast=0s;span=56s;speeds=", bare.copy(spanMs = 56_400).describe())
        assertEquals("fixes=0;speed_n=0;fast=0s;speeds=-,3.0,-", bare.copy(perSecond = listOf(null, 3.0f, null)).describe())
    }

    @Test
    fun `decimals keep their point on a phone whose language writes a comma`() {
        val savedDefault = Locale.getDefault()
        val savedDisplay = Locale.getDefault(Locale.Category.DISPLAY)
        val savedFormat = Locale.getDefault(Locale.Category.FORMAT)
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("6,1", String.format("%.1f", 6.1f)) // German does write a comma, so the line below proves something
            val s = SpeedProbeSummary(
                fixes = 3, firstMs = 1_200, firstSpeedMs = 2_300, speedN = 2, median = 6.1f, max = 9.8f, fastS = 2,
                accuracyM = 5.4f, speedAccuracy = 0.4f, distM = 1_234, spanMs = 2_600,
                perSecond = listOf(null, 6.1f, 9.8f),
            )
            assertEquals(
                "fixes=3;first=1.2s;first_speed=2.3s;speed_n=2;median=6.1;max=9.8;fast=2s;acc=5.4;sacc=0.4;dist=1234;span=3s;speeds=-,6.1,9.8",
                s.describe(),
            )
        } finally {
            Locale.setDefault(savedDefault)
            Locale.setDefault(Locale.Category.DISPLAY, savedDisplay)
            Locale.setDefault(Locale.Category.FORMAT, savedFormat)
        }
    }

    @Test
    fun `the outcome is interrupted when cut short, no_fix without a fix, and finished otherwise`() {
        val none = summarizeSpeedProbe(emptyList())
        val some = summarizeSpeedProbe(listOf(fix(1_000, speed = 1.0f)))
        assertEquals("interrupted", speedProbeOutcome(none, complete = false))
        assertEquals("interrupted", speedProbeOutcome(some, complete = false))
        assertEquals("no_fix", speedProbeOutcome(none, complete = true))
        assertEquals("finished", speedProbeOutcome(some, complete = true))
    }
}

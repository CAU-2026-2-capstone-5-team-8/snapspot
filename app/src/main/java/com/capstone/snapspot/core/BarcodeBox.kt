/**
 * Picks which barcode of a gifticon screenshot the home-screen widget shows, and how much of the
 * screenshot around it to keep. Pure, so it is tested on the JVM; `image/BarcodeCrop.kt` feeds it
 * ML Kit's boxes and crops the bitmap.
 */
package com.capstone.snapspot.core

import kotlin.math.max
import kotlin.math.roundToInt

/** A found barcode narrower or shorter than this (in pixels, after clamping) is noise. */
internal const val BARCODE_MIN_SIDE = 8

/** ...and its longer side must reach this, so a speck is never blown up into the widget. */
internal const val BARCODE_MIN_LONG_SIDE = 32

/** Width over height from which a box is taken for a 1D (linear) barcode rather than a QR code. */
internal const val LINEAR_ASPECT = 2.0

/** Quiet zone above and below, as a share of the barcode's height, and its floor in pixels. */
internal const val V_PAD_SHARE = 0.10
internal const val V_PAD_MIN = 4

/**
 * Quiet zone left and right. 1D scanners need white margins of about ten bar widths at the sides,
 * so this grows with the barcode's width (a ~100-module code puts ten modules in ~8%), with a floor
 * tied to its height and a few pixels at least.
 */
internal const val H_PAD_WIDTH_SHARE = 0.08
internal const val H_PAD_HEIGHT_SHARE = 0.25
internal const val H_PAD_MIN = 8

/**
 * The part of a [width]×[height] screenshot to crop for the widget, or null when nothing usable
 * was found. Among [boxes] it takes, in order: the one whose value matches [preferValue] (the
 * coupon's stored number), else the widest 1D-looking (wide and short) one, else the largest.
 * The pick is grown by a quiet zone and kept on the image.
 */
fun widgetBarcodeBox(boxes: List<Barcode>, width: Int, height: Int, preferValue: String?): Box? {
    if (width <= 0 || height <= 0) return null
    val usable = boxes.mapNotNull { b -> clamp(b.box, width, height)?.let { b.copy(box = it) } }
    if (usable.isEmpty()) return null
    val want = preferValue?.let(::digitsOrSelf)
    val pick = want?.takeIf { it.isNotEmpty() }?.let { v -> usable.filter { it.value != null && digitsOrSelf(it.value) == v }.maxByOrNull { area(it.box) } }
        ?: usable.filter { isLinear(it.box) }.maxByOrNull { it.box.right - it.box.left }
        ?: usable.maxBy { area(it.box) }
    return withQuietZone(pick.box, width, height)
}

/** [box] with quiet-zone margins (see the constants above), kept on the image. */
fun withQuietZone(box: Box, width: Int, height: Int): Box {
    val w = box.right - box.left
    val h = box.bottom - box.top
    val v = max(V_PAD_MIN, (h * V_PAD_SHARE).roundToInt())
    val hz = maxOf(H_PAD_MIN, (h * H_PAD_HEIGHT_SHARE).roundToInt(), (w * H_PAD_WIDTH_SHARE).roundToInt())
    return Box(
        (box.left - hz).coerceAtLeast(0),
        (box.top - v).coerceAtLeast(0),
        (box.right + hz).coerceAtMost(width),
        (box.bottom + v).coerceAtMost(height),
    )
}

/** [b] kept on the image (corners in either order are fine), or null if what is left is too small. */
private fun clamp(b: Box, width: Int, height: Int): Box? {
    val l = minOf(b.left, b.right).coerceIn(0, width)
    val r = maxOf(b.left, b.right).coerceIn(0, width)
    val t = minOf(b.top, b.bottom).coerceIn(0, height)
    val btm = maxOf(b.top, b.bottom).coerceIn(0, height)
    val w = r - l
    val h = btm - t
    if (w < BARCODE_MIN_SIDE || h < BARCODE_MIN_SIDE || max(w, h) < BARCODE_MIN_LONG_SIDE) return null
    return Box(l, t, r, btm)
}

private fun isLinear(b: Box) = (b.right - b.left).toDouble() >= LINEAR_ASPECT * (b.bottom - b.top)

private fun area(b: Box) = (b.right - b.left).toLong() * (b.bottom - b.top)

/** Its digits when it has any (so "1234 5678-9012" matches "123456789012"), else the trimmed text. */
private fun digitsOrSelf(s: String): String = s.filter { it.isDigit() }.ifEmpty { s.trim() }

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

/** The seed row must have at least this many light/dark edges to be a row of bars. */
internal const val BAR_MIN_EDGES = 16

/** Luminance (0..255) below this is dark ink. */
internal const val INK_LUMA = 128

/** A row counts as blank (quiet zone) when every pixel is at least this light. */
internal const val BLANK_LUMA = 200

/** Rows whose ink pattern matches the seed row on at least this share of pixels are the same bars. */
internal const val BAR_SAME_SHARE = 0.9

/**
 * The rows of a padded barcode crop to keep: the bars themselves plus only the blank rows right above and below
 * them (at most [maxMargin] each side). ML Kit's box and the quiet-zone padding can reach into the line of text
 * above the barcode (the product name) or the digits below it, and the widget showed that text cut in half.
 *
 * Bars are vertical, so every row through them has the same ink pattern. The seed is the row with many edges
 * nearest the middle (where ML Kit found the barcode); the bars run up and down while rows keep that pattern.
 * Text rows have a different pattern even when they have many edges, and the crop stops at the first row that is
 * neither bars nor blank. [rows] are the crop's luminance rows, top to bottom. Null when no bars are found.
 */
fun trimToBars(rows: List<IntArray>, maxMargin: Int = 8): IntRange? {
    if (rows.isEmpty()) return null
    val ink = rows.map { r -> BooleanArray(r.size) { r[it] < INK_LUMA } }
    val mid = rows.size / 2
    val seed = rows.indices.filter { edges(ink[it]) >= BAR_MIN_EDGES }.minByOrNull { kotlin.math.abs(it - mid) } ?: return null
    val pattern = ink[seed]
    fun same(i: Int) = sameShare(ink[i], pattern) >= BAR_SAME_SHARE
    var top = seed
    while (top > 0 && same(top - 1)) top--
    var bottom = seed
    while (bottom < rows.size - 1 && same(bottom + 1)) bottom++
    var t = top
    while (t > 0 && top - t < maxMargin && blank(rows[t - 1])) t--
    var b = bottom
    while (b < rows.size - 1 && b - bottom < maxMargin && blank(rows[b + 1])) b++
    return t..b
}

private fun edges(ink: BooleanArray): Int {
    var n = 0
    for (i in 1 until ink.size) if (ink[i] != ink[i - 1]) n++
    return n
}

private fun sameShare(a: BooleanArray, b: BooleanArray): Double {
    val n = minOf(a.size, b.size)
    if (n == 0) return 0.0
    var same = 0
    for (i in 0 until n) if (a[i] == b[i]) same++
    return same.toDouble() / n
}

private fun blank(row: IntArray): Boolean = row.all { it >= BLANK_LUMA }

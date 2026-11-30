/**
 * Finds personal information in what the phone read from a screenshot, so it can be hidden
 * before anything leaves the device. Pure, so it is tested on the JVM; the Android side
 * (`image/ShotReader.kt`) fills [OcrPage] from ML Kit and paints the [maskBoxes] black.
 */
package com.capstone.snapspot.core

/** A rectangle in image pixels. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun padded(p: Int, width: Int, height: Int) = Box(
        (left - p).coerceAtLeast(0),
        (top - p).coerceAtLeast(0),
        (right + p).coerceAtMost(width),
        (bottom + p).coerceAtMost(height),
    )
}

/** One word the on-device text recognizer found, with where it is. */
data class OcrWord(val text: String, val box: Box)

/** One line of words, in reading order. */
data class OcrLine(val words: List<OcrWord>) {
    /** The words joined by single spaces; [findPii] ranges index into this. */
    val text: String get() = words.joinToString(" ") { it.text }
}

/**
 * A barcode or QR code the phone found. [value] is what it encodes (the gift card number),
 * read on the device; it is kept on the phone and never sent.
 */
data class Barcode(val box: Box, val value: String? = null)

/** Everything read on the device from one screenshot. */
data class OcrPage(
    val width: Int,
    val height: Int,
    val lines: List<OcrLine>,
    val barcodes: List<Barcode> = emptyList(),
)

enum class Pii(val label: String) {
    EMAIL("이메일"),
    RRN("주민등록번호"),
    PHONE("전화번호"),
    CARD("카드번호"),

    /** 10+ digits in a row: barcode numbers, PINs, order and account numbers. */
    CODE("번호"),
}

data class PiiHit(val kind: Pii, val range: IntRange)

/** Checked in this order; a later pattern never claims characters an earlier one took. */
private val PATTERNS: List<Pair<Pii, Regex>> = listOf(
    // A name, @ and a domain. The recognizer drops dots, reads them as commas and adds spaces
    // around them, so the domain's dots are optional; a handle with nothing before @ is not a match.
    Pii.EMAIL to Regex("""[A-Za-z0-9._%+-]+\s?@\s?[A-Za-z0-9-]{2,}(?:\s?[.,]\s?[A-Za-z0-9-]+)*"""),
    // The recognizer reads dashes as dots and adds or drops spaces, so between groups any of
    // " ", "-", "." (or none) is a separator, and a stray space may split a group.
    Pii.RRN to Regex("""(?<!\d)\d(?:\s?\d){5}$SEP[1-4](?:\s?\d){6}(?!\d)"""),
    Pii.PHONE to Regex("""(?<!\d)(?:01[016789]|02|0[3-6][1-5]|070)$SEP\d(?:\s?\d){2,3}$SEP\d(?:\s?\d){3}(?!\d)"""),
    Pii.CARD to Regex("""(?<!\d)$G4$SEP$G4$SEP$G4$SEP$G4(?!\d)"""),
    // Groups of three or more digits, so dates (2026.12.31) and times never join one; at least
    // ten digits in all, checked in findPii.
    Pii.CODE to Regex("""(?<![\d.])\d(?:\s?\d){2,}(?:(?:\s?[-.]\s?|\s)\d(?:\s?\d){2,})*(?![\d])"""),
)

private const val SEP = """\s?[-.]?\s?"""

/** Four digits, maybe split by a stray space. */
private const val G4 = """\d(?:\s?\d){3}"""
private const val CODE_MIN_DIGITS = 10

/**
 * `text` with the recognizer's usual misreads inside numbers undone, letter for letter so
 * positions still match: O or o next to a digit is a 0, and ~ is a dash.
 */
private fun normalizeDigits(text: String): String {
    val c = text.toCharArray()
    repeat(2) { // twice, so "OO1" becomes "001"
        for (i in c.indices) {
            if ((c[i] == 'O' || c[i] == 'o') && (c.getOrNull(i - 1)?.isDigit() == true || c.getOrNull(i + 1)?.isDigit() == true)) c[i] = '0'
        }
    }
    for (i in c.indices) if (c[i] == '~') c[i] = '-'
    return String(c)
}

/** Personal information in `text`, by position. Dates (2026.12.31) and prices are left alone. */
fun findPii(text: String): List<PiiHit> {
    val hits = mutableListOf<PiiHit>()
    val numbers = normalizeDigits(text)
    for ((kind, re) in PATTERNS) {
        for (m in re.findAll(if (kind == Pii.EMAIL) text else numbers)) {
            if (kind == Pii.CODE && m.value.count { it.isDigit() } < CODE_MIN_DIGITS) continue
            if (hits.none { it.range.first <= m.range.last && m.range.first <= it.range.last }) {
                hits += PiiHit(kind, m.range)
            }
        }
    }
    return hits.sortedBy { it.range.first }
}

/** `text` with each piece of personal information replaced by a label such as "[전화번호]". */
fun redactText(text: String): String {
    val sb = StringBuilder(text)
    for (h in findPii(text).sortedByDescending { it.range.first }) {
        sb.replace(h.range.first, h.range.last + 1, "[${h.kind.label}]")
    }
    return sb.toString()
}

/** The page's text, line by line, with personal information replaced by labels. */
fun redactedText(page: OcrPage): String = page.lines.joinToString("\n") { redactText(it.text) }

/** How many pieces of personal information the page holds (text hits and barcodes). */
fun piiCount(page: OcrPage): Int = page.lines.sumOf { findPii(it.text).size } + page.barcodes.size

/**
 * Rectangles to paint over before the image leaves the phone: every word that is part of a
 * [findPii] hit and every barcode, each grown by `pad` pixels and kept on the image.
 */
fun maskBoxes(page: OcrPage, pad: Int = 6): List<Box> {
    val out = mutableListOf<Box>()
    for (line in page.lines) {
        val hits = findPii(line.text)
        if (hits.isEmpty()) continue
        var start = 0
        // Neighbouring hidden words become one bar ("9123 4567 8901" is one black strip, not three).
        var run: Box? = null
        for (w in line.words) {
            val end = start + w.text.length - 1
            if (hits.any { it.range.first <= end && start <= it.range.last }) {
                run = run?.let { Box(minOf(it.left, w.box.left), minOf(it.top, w.box.top), maxOf(it.right, w.box.right), maxOf(it.bottom, w.box.bottom)) } ?: w.box
            } else {
                run?.let { out += it }
                run = null
            }
            start = end + 2
        }
        run?.let { out += it }
    }
    out += page.barcodes.map { it.box }
    if (page.barcodes.isEmpty()) out += unseenBarcodes(page)
    return out.map { it.padded(pad, page.width, page.height) }
}

/**
 * Where a barcode probably is when the scanner found none (it misses some, e.g. on the emulator):
 * a long number (gift card, order number) with a tall stretch of no text right above it is the
 * number printed under the bars, so that stretch, a bit wider than the number, is hidden too.
 */
fun unseenBarcodes(page: OcrPage): List<Box> {
    val boxes = page.lines.map { line ->
        val w = line.words
        Box(w.minOf { it.box.left }, w.minOf { it.box.top }, w.maxOf { it.box.right }, w.maxOf { it.box.bottom })
    }
    val out = mutableListOf<Box>()
    page.lines.forEachIndexed { i, line ->
        if (findPii(line.text).none { it.kind == Pii.CODE || it.kind == Pii.CARD }) return@forEachIndexed
        val num = boxes[i]
        val lineH = (num.bottom - num.top).coerceAtLeast(1)
        // The nearest text above the number, anywhere across the page.
        val above = boxes.filterIndexed { j, b -> j != i && b.bottom <= num.top + lineH / 4 }.maxOfOrNull { it.bottom } ?: 0
        if (num.top - above < 3 * lineH) return@forEachIndexed
        val spread = (num.right - num.left) * 3 / 5
        out += Box(
            (num.left - spread).coerceAtLeast(0),
            maxOf(above, num.top - 8 * lineH),
            (num.right + spread).coerceAtMost(page.width),
            num.top,
        )
    }
    return out
}

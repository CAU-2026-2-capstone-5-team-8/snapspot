package com.capstone.snapspot.core

import com.google.zxing.WriterException
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/** The squares of a QR code, without the white border around them ([QR_QUIET] squares on each side). */
class QrMatrix(val size: Int, private val dark: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = dark[y * size + x]
}

/** White squares a QR code needs on each side to be found. */
const val QR_QUIET = 4

/**
 * The QR code for [text], or null when it is too long for one. Low error correction: the code is shown on a screen or
 * sent as a picture, where nothing covers part of it, and the same squares then hold about a quarter more.
 */
fun qrMatrix(text: String): QrMatrix? = try {
    val m = Encoder.encode(text, ErrorCorrectionLevel.L).matrix
    QrMatrix(m.width, BooleanArray(m.width * m.width) { m[it % m.width, it / m.width].toInt() == 1 })
} catch (_: WriterException) {
    null
}

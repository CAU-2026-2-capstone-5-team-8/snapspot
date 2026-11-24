package com.capstone.snapspot.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.readShare
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException

/**
 * Looks for a SnapSpot QR code in a picture before it is scaled down. A code of ten places photographed from a
 * little far has squares of two or three pixels once the photo is [Screenshots]' width, too small to read.
 */
internal object ShareCodes {
    /** Pictures narrower than this lose nothing worth a second look: screenshots, and pictures sent in a messenger. */
    private const val MIN_SIDE = 1600

    /** Larger photos are read at half size or less. */
    private const val MAX_SIDE = 4096

    private val scanner by lazy {
        BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
    }

    /** A full camera photo takes about 50MB in memory, so only one at a time. */
    private val one = Mutex()

    /** Null without a code, or when the picture could not be looked at: it is then read as any other. */
    suspend fun find(width: Int, height: Int, open: () -> InputStream?): ShareRead? {
        if (minOf(width, height) < MIN_SIDE) return null
        var sample = 1
        while (maxOf(width, height) / sample > MAX_SIDE) sample *= 2
        return one.withLock {
            try {
                val bitmap = open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
                try {
                    look(bitmap) ?: middle(bitmap)
                } finally {
                    bitmap.recycle()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    private suspend fun look(bitmap: Bitmap): ShareRead? =
        scanner.process(InputImage.fromBitmap(bitmap, 0)).await().firstNotNullOfOrNull { it.rawValue?.let(::readShare) }

    /** A code that fills little of the photo is found when it fills more of what is looked at; people aim at the middle. */
    private suspend fun middle(bitmap: Bitmap): ShareRead? {
        val w = bitmap.width / 2
        val h = bitmap.height / 2
        val part = Bitmap.createBitmap(bitmap, w / 2, h / 2, w, h)
        try {
            return look(part)
        } finally {
            part.recycle()
        }
    }
}

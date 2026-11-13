package com.capstone.snapspot.image

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.capstone.snapspot.core.Barcode
import com.capstone.snapspot.core.Box
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.widgetBarcodeBox
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "BarcodeCrop"

/** Under `cacheDir`: derived from the saved screenshot, so the OS may reclaim it and we just scan again. */
private const val DIR = "widget-barcodes"

/** Decoded no wider than this: stored shots are 1024px already, and a 1D code needs its full width to scan. */
private const val MAX_DECODE_WIDTH = 2048

/** One scan at a time, so several widgets updating together do not scan the same shot twice. */
private val lock = Mutex()
private val scanner by lazy { BarcodeScanning.getClient() }

/**
 * The barcode of a saved gifticon screenshot, cropped for the home-screen widget, or null when none was found
 * (the widget then shows a button that opens the gifticon instead). At most [maxWidthPx] wide so it fits in a
 * widget update. Cached on the phone per gifticon, so the screenshot is scanned once.
 *
 * The cache lives in `cacheDir/widget-barcodes/`: `<id>-<key>.png` holds the crop and `<id>-<key>.none` marks a
 * shot with no barcode, so it is not rescanned on every update. `<key>` hashes the image's URI, size, change
 * time and [maxWidthPx], so a replaced screenshot is scanned again and older entries for the coupon are removed.
 */
suspend fun widgetBarcode(ctx: Context, coupon: Coupon, maxWidthPx: Int = 720): Bitmap? {
    val uriText = coupon.imageUri?.takeIf { it.isNotBlank() } ?: return null
    if (maxWidthPx <= 0) return null
    return try {
        withContext(Dispatchers.IO) {
            lock.withLock { cropCached(ctx, coupon, Uri.parse(uriText), maxWidthPx) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) { // OutOfMemoryError included: the widget falls back to its button
        Log.w(TAG, "widget barcode failed: ${e.javaClass.simpleName}")
        null
    }
}

/** Removes the cached crop (and no-barcode marker) of [couponId], e.g. when the gifticon is deleted. */
fun clearWidgetBarcode(ctx: Context, couponId: String) {
    val prefix = "${safeId(couponId)}-"
    File(ctx.cacheDir, DIR).listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
}

private suspend fun cropCached(ctx: Context, coupon: Coupon, uri: Uri, maxWidthPx: Int): Bitmap? {
    val dir = File(ctx.cacheDir, DIR).apply { mkdirs() }
    val id = safeId(coupon.id)
    val key = sourceKey(ctx, uri, maxWidthPx) ?: return null // the image is gone
    val png = File(dir, "$id-$key.png")
    val none = File(dir, "$id-$key.none")
    if (none.exists()) return null
    if (png.exists()) {
        decodeCached(png)?.let { return it }
        png.delete() // unreadable: scan again
    }

    val crop = scanAndCrop(ctx, uri, coupon.barcode, maxWidthPx)
    // Only the current entry for this coupon is kept.
    dir.listFiles { f -> f.name.startsWith("$id-") }?.forEach { it.delete() }
    if (crop == null) {
        none.createNewFile()
        return null
    }
    val tmp = File(dir, "$id-$key.tmp")
    tmp.outputStream().use { check(crop.compress(Bitmap.CompressFormat.PNG, 100, it)) { "png" } }
    if (!tmp.renameTo(png)) tmp.delete()
    // Black and white bars lose nothing in RGB_565, and it halves the widget update.
    val small = crop.copy(Bitmap.Config.RGB_565, false) ?: return crop
    crop.recycle()
    return small
}

private fun decodeCached(png: File): Bitmap? =
    BitmapFactory.decodeFile(png.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })

private suspend fun scanAndCrop(ctx: Context, uri: Uri, stored: String?, maxWidthPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open(ctx, uri).use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > MAX_DECODE_WIDTH) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    val src = open(ctx, uri).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
    try {
        val found = scanner.process(InputImage.fromBitmap(src, 0)).await()
            .mapNotNull { b -> b.boundingBox?.let { Barcode(Box(it.left, it.top, it.right, it.bottom), b.rawValue) } }
        val box = widgetBarcodeBox(found, src.width, src.height, stored) ?: return null
        val w = box.right - box.left
        val h = box.bottom - box.top
        val cut = Bitmap.createBitmap(src, box.left, box.top, w, h)
        if (w <= maxWidthPx) return cut
        val outH = (h.toLong() * maxWidthPx / w).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(cut, maxWidthPx, outH, true)
        if (scaled !== cut) cut.recycle()
        return scaled
    } finally {
        src.recycle()
    }
}

private fun open(ctx: Context, uri: Uri): InputStream = when (uri.scheme) {
    ContentResolver.SCHEME_FILE, null -> FileInputStream(requireNotNull(uri.path))
    else -> requireNotNull(ctx.contentResolver.openInputStream(uri))
}

/**
 * A short hash of what identifies the image as it is now, or null if it cannot be found. A file is keyed on
 * its path, size and change time; a content URI on itself and its size when the provider gives one.
 */
private fun sourceKey(ctx: Context, uri: Uri, maxWidthPx: Int): String? {
    val parts = when (uri.scheme) {
        ContentResolver.SCHEME_FILE, null -> {
            val f = File(uri.path ?: return null)
            if (!f.isFile) return null
            "${f.absolutePath}|${f.length()}|${f.lastModified()}"
        }
        else -> {
            val size = runCatching {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
                }
            }.getOrNull()
            "$uri|${size ?: -1}"
        }
    }
    val digest = MessageDigest.getInstance("SHA-256").digest("$parts|$maxWidthPx".toByteArray())
    return digest.take(8).joinToString("") { "%02x".format(it) }
}

/** The coupon id made safe for a file name (ids are UUIDs, but nothing should escape the folder). */
private fun safeId(id: String): String = id.replace(Regex("[^A-Za-z0-9_]"), "_").take(64).ifEmpty { "_" }

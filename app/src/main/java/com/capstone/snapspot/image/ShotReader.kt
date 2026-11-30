package com.capstone.snapspot.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.util.Base64
import com.capstone.snapspot.core.Barcode
import com.capstone.snapspot.core.Box
import com.capstone.snapspot.core.OcrLine
import com.capstone.snapspot.core.OcrPage
import com.capstone.snapspot.core.OcrWord
import com.capstone.snapspot.core.ReadRoute
import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.maskBoxes
import com.capstone.snapspot.core.model.Extracted
import com.capstone.snapspot.core.needsImage
import com.capstone.snapspot.core.planRead
import com.capstone.snapspot.net.GeminiClient
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** The on-device step failed, so the screenshot was not sent anywhere. */
class RedactionFailed(cause: Throwable) : Exception("on-device scan failed", cause)

/**
 * What reading one screenshot took: the answer, how it was read, how much was hidden, and the
 * gift card number read from its barcode on the phone (kept here, never sent).
 */
data class ReadOutcome(
    val extracted: Extracted, val route: ReadRoute, val masked: Int, val barcode: String? = null,
    /** Set when the picture is a SnapSpot QR code of shared places; [extracted] is then empty. */
    val share: ShareRead? = null,
    /** The screenshot with what was hidden painted black, saved on the phone to show on the confirm screen; null when nothing was hidden. */
    val maskedUri: String? = null,
)

private val NOTHING = Extracted(
    kind = "place", brand = "", benefit = "", isPlace = false, name = "", address = "", category = "", note = "", endDate = null,
)

/**
 * Reads a screenshot with as little leaving the phone as possible:
 * 1. ML Kit reads the text and barcodes (with their numbers) on the device. A SnapSpot QR code ends it here.
 * 2. Personal information is found (`core/Redact.kt`) and hidden.
 * 3. A gift card the rules can read is finished here; otherwise only the redacted text goes to
 *    Gemini, and the masked image only when the text is not enough.
 * If the on-device step fails, nothing is sent (fail closed).
 */
class ShotReader(private val gemini: GeminiClient, private val maskDir: File? = null) {
    private val text by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    private val barcodes by lazy { BarcodeScanning.getClient() }

    suspend fun read(shot: PreparedShot): ReadOutcome {
        shot.share?.let { return ReadOutcome(NOTHING, ReadRoute.SHARE, masked = 0, share = it) }
        val bitmap = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(Uri.parse(shot.fileUri).path) ?: error("이미지를 열 수 없어요.")
        }
        val page = try {
            scan(bitmap)
        } catch (e: CancellationException) {
            throw e // the read was stopped (closed, or typed in instead), not a failed scan
        } catch (e: Exception) {
            throw RedactionFailed(e)
        }
        val plan = planRead(page)
        if (plan.route == ReadRoute.SHARE) return ReadOutcome(NOTHING, ReadRoute.SHARE, plan.masked, share = plan.share)
        val boxes = maskBoxes(page)
        val shown = if (boxes.isEmpty()) null else withContext(Dispatchers.IO) { saveMasked(bitmap, boxes, shot.fileUri) }
        when (plan.route) {
            ReadRoute.LOCAL -> return ReadOutcome(plan.local!!, ReadRoute.LOCAL, plan.masked, plan.barcode, maskedUri = shown)
            ReadRoute.TEXT -> {
                val ex = gemini.extractText(plan.text)
                if (!needsImage(ex)) return ReadOutcome(ex, ReadRoute.TEXT, plan.masked, plan.barcode, maskedUri = shown)
            }
            else -> Unit
        }
        val masked = withContext(Dispatchers.Default) { maskedJpeg(bitmap, boxes) }
        return ReadOutcome(gemini.extract(masked), ReadRoute.IMAGE, plan.masked, plan.barcode, maskedUri = shown)
    }

    /** Writes the masked picture next to the others in [maskDir]; null if there is nowhere to write or it fails. */
    private fun saveMasked(src: Bitmap, boxes: List<Box>, fileUri: String): String? = runCatching {
        val dir = maskDir ?: return null
        dir.mkdirs()
        val name = (Uri.parse(fileUri).lastPathSegment ?: "shot").substringBeforeLast('.') + "-masked.jpg"
        val file = File(dir, name)
        val copy = paintBoxes(src, boxes)
        file.outputStream().use { copy.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        copy.recycle()
        Uri.fromFile(file).toString()
    }.getOrNull()

    private fun paintBoxes(src: Bitmap, boxes: List<Box>): Bitmap {
        val copy = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(copy)
        val paint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
        for (b in boxes) canvas.drawRect(Rect(b.left, b.top, b.right, b.bottom), paint)
        return copy
    }

    private suspend fun scan(bitmap: Bitmap): OcrPage {
        val image = InputImage.fromBitmap(bitmap, 0)
        val found = text.process(image).await()
        val lines = found.textBlocks.flatMap { block ->
            block.lines.map { line ->
                OcrLine(line.elements.mapNotNull { el -> el.boundingBox?.let { OcrWord(el.text, it.toBox()) } })
            }
        }.filter { it.words.isNotEmpty() }
        val codes = barcodes.process(image).await().mapNotNull { b -> b.boundingBox?.let { Barcode(it.toBox(), b.rawValue) } }
        return OcrPage(bitmap.width, bitmap.height, lines, codes)
    }

    private fun maskedJpeg(src: Bitmap, boxes: List<Box>): String {
        val copy = paintBoxes(src, boxes)
        val bytes = ByteArrayOutputStream().use { out ->
            copy.compress(Bitmap.CompressFormat.JPEG, 80, out)
            out.toByteArray()
        }
        copy.recycle()
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}

private fun Rect.toBox() = Box(left, top, right, bottom)

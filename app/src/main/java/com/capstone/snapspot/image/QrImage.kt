package com.capstone.snapspot.image

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.capstone.snapspot.R
import com.capstone.snapspot.core.QR_QUIET
import com.capstone.snapspot.core.QrMatrix
import com.capstone.snapspot.share.ShareActivity
import com.capstone.snapspot.ui.theme.SnapColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The QR code as a picture to send in a messenger. One file, overwritten by the next one. */
object QrImage {
    /** Pixels per square: big enough to survive a messenger's compression. */
    private const val SCALE = 10
    private const val CAPTION = 90

    suspend fun write(ctx: Context, qr: QrMatrix, caption: String): File = withContext(Dispatchers.IO) {
        val file = File(File(ctx.cacheDir, "qr").apply { mkdirs() }, "snapspot-places.png")
        val bitmap = draw(ctx, qr, caption)
        try {
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "QR 이미지를 저장하지 못했어요." } }
        } finally {
            bitmap.recycle()
        }
        file
    }

    private fun draw(ctx: Context, qr: QrMatrix, caption: String): Bitmap {
        val side = (qr.size + 2 * QR_QUIET) * SCALE
        val bitmap = Bitmap.createBitmap(side, side + CAPTION, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(SnapColors.surface.toArgb())
        val ink = Paint().apply { color = SnapColors.ink.toArgb() }
        for (y in 0 until qr.size) for (x in 0 until qr.size) if (qr[x, y]) {
            val left = (x + QR_QUIET) * SCALE
            val top = (y + QR_QUIET) * SCALE
            canvas.drawRect(Rect(left, top, left + SCALE, top + SCALE), ink)
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SnapColors.ink2.toArgb()
            textAlign = Paint.Align.CENTER
            textSize = 32f
            typeface = ResourcesCompat.getFont(ctx, R.font.pretendard_semibold)
        }
        // A long caption on a small code is made smaller instead of cut off.
        val room = side - 2f * SCALE
        text.measureText(caption).let { if (it > room) text.textSize *= room / it }
        canvas.drawText(caption, side / 2f, side + CAPTION / 2f, text)
        return bitmap
    }

    /** Android's share sheet for the picture, without SnapSpot itself in it. */
    fun send(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.camera", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        ctx.startActivity(
            Intent.createChooser(send, "QR 이미지 보내기")
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(ctx, ShareActivity::class.java))),
        )
    }
}

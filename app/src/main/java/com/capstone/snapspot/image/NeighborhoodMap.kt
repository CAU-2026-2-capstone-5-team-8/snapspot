package com.capstone.snapspot.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.Log
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.capstone.snapspot.core.MapFrame
import com.capstone.snapspot.core.MapSpec
import com.capstone.snapspot.core.PinKind
import com.capstone.snapspot.core.catmullRom
import com.capstone.snapspot.core.dots
import com.capstone.snapspot.core.mapFrame
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.WidgetColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "NeighborhoodMap"

/** Widget bitmaps stay within this width (RemoteViews budget); a larger request is scaled down, keeping its shape. */
private const val MAX_WIDTH = 720

/** OTHER pins: muted, lightened to between [WidgetColors.faint] and muted (drawn on a white ring). */
private val PIN_GREY = lerp(WidgetColors.muted, WidgetColors.surface, 0.45f)

/**
 * The 동네 widget's map as a bitmap of [widthPx] × [heightPx] (scaled down to at most [MAX_WIDTH] wide): a
 * background, then the curved dotted route, the pins and the user's dot. Never requests a location, never touches
 * the network. The corners are rounded in the picture itself (Glance cannot clip below Android 12). Null only if drawing fails.
 *
 * Background: a self-drawn abstract base (a soft grey gradient with a faint dot grid), so only our pins and route
 * read as marks. It deliberately draws no streets or blocks: an invented street plan would look like a real map and
 * mislead. A capture of the app's Kakao map was tried and dropped: blown up to the widget's small area it showed the
 * app's own gift pins and labels as smudges (docs/widget-nearby-decisions.md).
 */
suspend fun neighborhoodMap(ctx: Context, spec: MapSpec, widthPx: Int, heightPx: Int): Bitmap? = withContext(Dispatchers.IO) {
    try {
        render(ctx, spec, widthPx, heightPx)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "neighborhood map failed: ${e.javaClass.simpleName}")
        null
    }
}

private fun render(ctx: Context, spec: MapSpec, widthPx: Int, heightPx: Int): Bitmap? {
    if (widthPx <= 0 || heightPx <= 0) return null
    val k = min(1f, MAX_WIDTH.toFloat() / widthPx)
    val w = (widthPx * k).roundToInt().coerceAtLeast(1)
    val h = (heightPx * k).roundToInt().coerceAtLeast(1)
    // Marks scale with the picture, not the screen: about a 140th of the short side, i.e. 1 dp on a 140 dp map.
    val dp = (min(w, h) / 140f).coerceIn(1f, 4f)
    val frame = mapFrame(spec, w, h, paddingPx = (16 * dp).roundToInt())

    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    drawBase(c, w, h, dp)

    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    // Route: dots along a smooth curve through the stops, never straight segments.
    if (spec.route.size >= 2) {
        p.color = WidgetColors.ink.copy(alpha = 0.78f).toArgb()
        val curve = catmullRom(spec.route.map(frame::toPx), segmentsPerSpan = 16)
        for ((x, y) in dots(curve, spacing = 4.5f * dp)) c.drawCircle(x, y, 1.25f * dp, p)
    }
    // Pins, quietest first so the main one is never covered.
    val order = listOf(PinKind.OTHER, PinKind.STOP, PinKind.MAIN)
    for (kind in order) for (pin in spec.pins.filter { it.kind == kind }) {
        val (x, y) = frame.toPx(pin.at)
        when (kind) {
            PinKind.OTHER -> {
                p.style = Paint.Style.FILL
                p.color = WidgetColors.surface.toArgb()
                c.drawCircle(x, y, 4.5f * dp, p)
                p.color = PIN_GREY.toArgb()
                c.drawCircle(x, y, 3.5f * dp, p)
            }
            PinKind.STOP -> {
                p.style = Paint.Style.FILL
                p.color = WidgetColors.surface.toArgb()
                c.drawCircle(x, y, 4.5f * dp, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2f * dp
                p.color = WidgetColors.ink.toArgb()
                c.drawCircle(x, y, 4.5f * dp, p)
                p.style = Paint.Style.FILL
            }
            PinKind.MAIN -> {
                p.style = Paint.Style.FILL
                p.color = SnapColors.lime.toArgb()
                c.drawCircle(x, y, 10f * dp, p)
                p.color = WidgetColors.surface.toArgb()
                c.drawCircle(x, y, 6.5f * dp, p)
                p.color = WidgetColors.ink.toArgb()
                c.drawCircle(x, y, 5f * dp, p)
            }
        }
    }
    spec.me?.let { me ->
        val (x, y) = frame.toPx(me)
        p.style = Paint.Style.FILL
        p.color = SnapColors.me.copy(alpha = 0.18f).toArgb()
        c.drawCircle(x, y, 9f * dp, p)
        p.color = WidgetColors.surface.toArgb()
        c.drawCircle(x, y, 6f * dp, p)
        p.color = SnapColors.me.toArgb()
        c.drawCircle(x, y, 4.25f * dp, p)
    }
    return rounded(bmp, ctx.resources.displayMetrics.density * MAP_CORNER_DP * k)
}

/** Corner radius of the map, matching the widget's light blocks (widget_fill). */
private const val MAP_CORNER_DP = 14f

/**
 * [src] with rounded, transparent corners. Glance cannot clip an image below Android 12 (the test phone runs 8),
 * so the corners are part of the picture.
 */
private fun rounded(src: Bitmap, radius: Float): Bitmap {
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = android.graphics.BitmapShader(src, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP) }
    Canvas(out).drawRoundRect(android.graphics.RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()), radius, radius, paint)
    src.recycle()
    return out
}

/** The self-drawn base: a soft top-to-bottom grey and a faint dot grid. Abstract on purpose; no fake streets. */
private fun drawBase(c: Canvas, w: Int, h: Int, dp: Float) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), lerp(WidgetColors.fill, WidgetColors.surface, 0.4f).toArgb(), WidgetColors.fill.toArgb(), Shader.TileMode.CLAMP)
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    p.shader = null
    p.color = WidgetColors.line.toArgb()
    val step = 12f * dp
    var y = step / 2
    while (y < h) {
        var x = step / 2
        while (x < w) {
            c.drawCircle(x, y, 0.9f * dp, p)
            x += step
        }
        y += step
    }
}

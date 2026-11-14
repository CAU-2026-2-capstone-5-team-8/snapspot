package com.capstone.snapspot.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import androidx.lifecycle.Lifecycle
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.GeoBounds
import com.capstone.snapspot.core.shouldCaptureMap
import com.kakao.vectormap.KakaoMap
import com.kakao.vectormap.MapView
import org.json.JSONObject
import androidx.glance.appwidget.updateAll
import com.capstone.snapspot.ui.widget.NearbyWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.abs

/*
 * A picture of the app's own Kakao map for the 동네 widget's background. Kakao Map SDK v2 (2.15.2) has no capture or
 * snapshot call, so the map's SurfaceView (`MapView.getSurfaceView()`) is copied with PixelCopy (API 24+) while the
 * app is open, and its visible bounds come from `KakaoMap.fromScreenPoint` on the view's corners. No extra network
 * traffic: it is exactly what the map already drew on screen. One capture is kept, overwritten in place.
 */

/** How long the app's own pins stay hidden before the copy: Kakao fades labels out, 0.3 s caught them half-faded. */
private const val HIDE_FOR_MS = 900L

private const val TAG = "MapCapture"

/** Under `filesDir`, so the widget can draw it after the app is gone; a single PNG plus a JSON sidecar, ≤ ~1.5 MB. */
private const val DIR = "widget-map"
private const val META = "map.json"

/** Captures are stored no wider than this, matching the widget bitmap budget. */
private const val MAX_WIDTH = 720

/** The camera must rest this long before a capture, so tiles finish loading. */
private const val IDLE_MS = 1_500L

/** A stored capture of the map: [file] is a [width] × [height] PNG showing [bounds], taken at [at]. */
class Capture(val file: File, val width: Int, val height: Int, val bounds: GeoBounds, val at: Long) {
    /** The pixels inside [rect] (clamped to the picture), or null if the file cannot be read. */
    fun decode(rect: Rect): Bitmap? = runCatching {
        val r = Rect(rect)
        if (!r.intersect(0, 0, width, height)) return null
        @Suppress("DEPRECATION")
        val d = BitmapRegionDecoder.newInstance(file.path, false) ?: return null
        try { d.decodeRegion(r, null) } finally { d.recycle() }
    }.getOrNull()
}

/**
 * Stores [bitmap] (the map as shown, covering [bounds]) as the latest capture, scaled down to [MAX_WIDTH]. The PNG
 * gets a new name each time and the sidecar is switched over last, so a reader never pairs a picture with the wrong
 * bounds; older PNGs are deleted afterwards.
 */
fun saveMapCapture(ctx: Context, bitmap: Bitmap, bounds: GeoBounds, at: Long) {
    val dir = File(ctx.filesDir, DIR).apply { mkdirs() }
    val scaled = if (bitmap.width > MAX_WIDTH) {
        Bitmap.createScaledBitmap(bitmap, MAX_WIDTH, (bitmap.height.toLong() * MAX_WIDTH / bitmap.width).toInt().coerceAtLeast(1), true)
    } else bitmap
    val name = "map-$at.png"
    val png = File(dir, name)
    png.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
    val meta = JSONObject()
        .put("file", name).put("width", scaled.width).put("height", scaled.height).put("at", at)
        .put("south", bounds.south).put("west", bounds.west).put("north", bounds.north).put("east", bounds.east)
    val tmp = File(dir, "$META.tmp")
    tmp.writeText(meta.toString())
    if (!tmp.renameTo(File(dir, META))) {
        File(dir, META).delete()
        tmp.renameTo(File(dir, META))
    }
    dir.listFiles()?.filter { it.name.endsWith(".png") && it.name != name }?.forEach { it.delete() }
    if (scaled !== bitmap) scaled.recycle()
    // The 동네 widget redraws its map on the new background.
    val app = ctx.applicationContext
    CoroutineScope(Dispatchers.Default).launch { runCatching { NearbyWidget().updateAll(app) } }
}

/** When the latest capture was taken (0 without one): part of the widget map's key, so a new capture redraws it. */
fun mapCaptureStamp(ctx: Context): Long = latestMapCapture(ctx, Long.MAX_VALUE)?.at ?: 0L

/** The latest capture, if one exists and is at most [maxAgeMs] old. */
fun latestMapCapture(ctx: Context, maxAgeMs: Long, now: Long = System.currentTimeMillis()): Capture? = runCatching {
    val dir = File(ctx.filesDir, DIR)
    val j = JSONObject(File(dir, META).takeIf { it.exists() }?.readText() ?: return null)
    val at = j.getLong("at")
    if (now - at > maxAgeMs || at > now + 60_000) return null
    val file = File(dir, j.getString("file")).takeIf { it.exists() } ?: return null
    Capture(
        file, j.getInt("width"), j.getInt("height"),
        GeoBounds(j.getDouble("south"), j.getDouble("west"), j.getDouble("north"), j.getDouble("east")), at,
    )
}.getOrNull()

/** Last capture made by this process (or read back from the sidecar), shared by every map on screen. */
private object LastCapture {
    var loaded = false
    var at: Long? = null
    var center: Coords? = null

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        latestMapCapture(ctx, Long.MAX_VALUE)?.let { c ->
            at = c.at
            center = Coords((c.bounds.north + c.bounds.south) / 2, (c.bounds.east + c.bounds.west) / 2)
        }
    }
}

/**
 * Captures a map for the widget once its camera has rested [IDLE_MS], while [lifecycle] is resumed, the map
 * is flat and north-up, and [shouldCaptureMap] agrees (10 minutes or 300 m since the last one). Every failure is
 * logged and dropped: it must never disturb the map. Main thread only.
 */
class MapCaptureHook(private val ctx: Context, private val lifecycle: Lifecycle) {
    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    /** The camera started moving or the map is going away. */
    fun cancel() {
        pending?.let(main::removeCallbacks)
        pending = null
    }

    /** [view]'s camera came to rest. */
    fun onRest(map: KakaoMap, view: MapView) {
        cancel()
        val r = Runnable {
            pending = null
            try {
                capture(map, view)
            } catch (e: Exception) {
                Log.w(TAG, "map capture failed: ${e.javaClass.simpleName}")
            }
        }
        pending = r
        main.postDelayed(r, IDLE_MS)
    }

    private fun capture(map: KakaoMap, view: MapView) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val pos = map.cameraPosition ?: return
        // Tilted or turned, the picture is no longer a north-up box and our pins would not line up.
        if (abs(pos.tiltAngle) > 1e-3 || abs(pos.rotationAngle) > 1e-3) return
        val center = Coords(pos.position.latitude, pos.position.longitude)
        val now = System.currentTimeMillis()
        LastCapture.load(ctx.applicationContext)
        if (!shouldCaptureMap(now, center, LastCapture.at, LastCapture.center)) return
        val surface = view.surfaceView ?: return
        val w = surface.width
        val h = surface.height
        if (w <= 0 || h <= 0 || !surface.holder.surface.isValid) return
        val nw = map.fromScreenPoint(0, 0) ?: return
        val se = map.fromScreenPoint(w, h) ?: return
        val bounds = GeoBounds(south = se.latitude, west = nw.longitude, north = nw.latitude, east = se.longitude)
        if (bounds.north <= bounds.south || bounds.east <= bounds.west) return
        map.viewport?.let { vp ->
            if (vp.width() != w || vp.height() != h) Log.w(TAG, "map capture: viewport ${vp.width()}x${vp.height()} vs surface ${w}x$h")
        }
        val prevAt = LastCapture.at
        val prevCenter = LastCapture.center
        LastCapture.at = now
        LastCapture.center = center
        // A capture that came to nothing does not count, so the next rest tries again.
        fun undo() {
            main.post {
                if (LastCapture.at == now) {
                    LastCapture.at = prevAt
                    LastCapture.center = prevCenter
                }
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val app = ctx.applicationContext
        // The app's own pins, rings and route would be copied too and show up under the widget's pins as clutter,
        // so they are hidden for the copy and shown again right after: a short blink at most once per few minutes.
        val labels = map.labelManager?.layer
        val lod = map.labelManager?.lodLayer
        val shapes = map.shapeManager?.layer
        fun hidePins(hide: Boolean) = runCatching {
            labels?.setVisible(!hide)
            lod?.setVisible(!hide)
            shapes?.setVisible(!hide)
        }
        hidePins(true)
        // If the map moved while the pins were hidden, the bounds no longer match the picture: skip this one.
        fun still(): Boolean = map.cameraPosition?.position?.let { p ->
            distanceMeters(Coords(p.latitude, p.longitude), center) < 2.0
        } ?: false
        main.postDelayed({ copy(surface, bmp, app, bounds, now, ::undo, ::still) { hidePins(false) } }, HIDE_FOR_MS)
    }

    private fun copy(
        surface: android.view.SurfaceView, bmp: Bitmap, app: Context, bounds: GeoBounds, now: Long,
        undo: () -> Unit, still: () -> Boolean, restore: () -> Unit,
    ) {
        if (!surface.holder.surface.isValid || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !still()) {
            restore()
            bmp.recycle()
            undo()
            return
        }
        PixelCopy.request(surface, bmp, { result ->
            restore()
            if (result != PixelCopy.SUCCESS) {
                Log.w(TAG, "map capture: PixelCopy $result")
                bmp.recycle()
                undo()
                return@request
            }
            thread(name = "map-capture") {
                try {
                    if (looksBlank(bmp)) {
                        Log.w(TAG, "map capture: blank, skipped")
                        undo()
                    } else saveMapCapture(app, bmp, bounds, now)
                } catch (e: Exception) {
                    Log.w(TAG, "map capture save failed: ${e.javaClass.simpleName}")
                    undo()
                } finally {
                    bmp.recycle()
                }
            }
        }, main)
    }
}

/** True when a 12 × 12 sample of [b] is all one color: tiles not drawn yet, or a black surface. */
private fun looksBlank(b: Bitmap): Boolean {
    val first = b.getPixel(0, 0)
    for (i in 0 until 12) for (j in 0 until 12) {
        val p = b.getPixel((b.width - 1) * i / 11, (b.height - 1) * j / 11)
        if (p != first) return false
    }
    return true
}

/**
 * What the 동네 widget's map shows, independent of how it is drawn. The renderer (image/NeighborhoodMap.kt) and the
 * widget code against these types. Below them: the projection ([mapFrame], [captureRect]), the smooth dotted route
 * ([catmullRom], [dots], [dashes]) and when to capture the app's map ([shouldCaptureMap]), all tested on the JVM.
 */
package com.capstone.snapspot.core

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.tan

enum class PinKind {
    /** The place the page is about: ink dot with a lime halo. */
    MAIN,
    /** Other stops / places: small grey dots. */
    OTHER,
    /** A course stop already passed or a plain waypoint: hollow ink ring. */
    STOP,
}

data class MapPin(val at: Coords, val kind: PinKind)

data class MapSpec(
    val pins: List<MapPin>,
    /** The user's position (blue dot), when known and fresh. */
    val me: Coords?,
    /** Points the dotted route passes through, in order; drawn as a smooth curve. Empty for no route. */
    val route: List<Coords>,
    /** Share of the picture's height at the bottom that something covers (a card): everything is kept above it. */
    val bottomInset: Float = 0f,
)

/** A lat/lng box in degrees. */
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double)

private const val EARTH_R = 6_378_137.0

/** Web-Mercator y of a latitude (x is just the longitude in radians), the projection Kakao's map uses. */
private fun mercY(lat: Double): Double = ln(tan(PI / 4 + Math.toRadians(lat) / 2))

private fun latOfMercY(y: Double): Double = Math.toDegrees(2 * atan(exp(y)) - PI / 2)

/**
 * What a [widthPx] × [heightPx] picture shows: [bounds], projected in Web Mercator like Kakao's own map, so a
 * capture of the Kakao map and our pins line up.
 */
data class MapFrame(val bounds: GeoBounds, val widthPx: Int, val heightPx: Int) {
    private val x0 get() = Math.toRadians(bounds.west)
    private val x1 get() = Math.toRadians(bounds.east)
    private val y0 get() = mercY(bounds.north)
    private val y1 get() = mercY(bounds.south)

    /** Pixel position of [c], (0, 0) being the top-left corner. Points outside the frame fall outside 0..size. */
    fun toPx(c: Coords): Pair<Float, Float> {
        val x = (Math.toRadians(c.longitude) - x0) / (x1 - x0) * widthPx
        val y = (y0 - mercY(c.latitude)) / (y0 - y1) * heightPx
        return x.toFloat() to y.toFloat()
    }

    /** Ground width of the frame in meters, along its middle latitude. */
    val widthMeters: Double
        get() = (x1 - x0) * EARTH_R * cos(Math.toRadians((bounds.north + bounds.south) / 2))
}

/** Where the frame centers when the spec has nothing to place (서울시청). */
private val FALLBACK_CENTER = Coords(37.5665, 126.9780)

/**
 * The smallest frame that holds every pin, the user and the route at least [paddingPx] inside each edge, has the
 * picture's aspect ratio (nothing stretched) and is at least [minSpanMeters] wide, so a lone pin is not drawn at
 * street level. Centered on the middle of what it holds; an empty spec centers on 서울시청.
 */
fun mapFrame(spec: MapSpec, widthPx: Int, heightPx: Int, paddingPx: Int, minSpanMeters: Double = 300.0): MapFrame {
    val w = widthPx.coerceAtLeast(1)
    val h = heightPx.coerceAtLeast(1)
    val all = (spec.pins.map { it.at } + listOfNotNull(spec.me) + spec.route).ifEmpty { listOf(FALLBACK_CENTER) }
    val xs = all.map { Math.toRadians(it.longitude) }
    val ys = all.map { mercY(it.latitude) }
    val cx = (xs.min() + xs.max()) / 2
    val cy = (ys.min() + ys.max()) / 2
    val metersPerUnit = EARTH_R * cos(Math.toRadians(latOfMercY(cy)))
    // The usable area inside the padding; a padding eating the whole picture still leaves a pixel.
    val insetPx = (spec.bottomInset.coerceIn(0f, 0.8f) * h).toInt()
    val iw = (w - 2 * paddingPx).coerceAtLeast(1)
    val ih = (h - 2 * paddingPx - insetPx).coerceAtLeast(1)
    val unitsPerPx = maxOf((xs.max() - xs.min()) / iw, (ys.max() - ys.min()) / ih, minSpanMeters / metersPerUnit / w)
    val halfW = unitsPerPx * w / 2
    val halfH = unitsPerPx * h / 2
    // With a bottom inset the content is centred in the part above it, so the frame's centre moves south.
    val fy = cy - unitsPerPx * insetPx / 2
    val bounds = GeoBounds(
        south = latOfMercY(fy - halfH),
        west = Math.toDegrees(cx - halfW),
        north = latOfMercY(fy + halfH),
        east = Math.toDegrees(cx + halfW),
    )
    return MapFrame(bounds, w, h)
}

/**
 * The part of a [capW] × [capH] map capture covering [capture] that shows [frame], as (left, top, right, bottom)
 * pixels of the capture. Null when the capture does not hold the whole frame, or when the cut-out is narrower than
 * [minScale] × the frame's width (blown up that far it turns to mush).
 */
fun captureRect(frame: MapFrame, capture: GeoBounds, capW: Int, capH: Int, minScale: Float = 0.5f): FloatArray? {
    val cx0 = Math.toRadians(capture.west)
    val cx1 = Math.toRadians(capture.east)
    val cy0 = mercY(capture.north)
    val cy1 = mercY(capture.south)
    if (cx1 <= cx0 || cy0 <= cy1 || capW <= 0 || capH <= 0) return null
    val b = frame.bounds
    val l = (Math.toRadians(b.west) - cx0) / (cx1 - cx0) * capW
    val r = (Math.toRadians(b.east) - cx0) / (cx1 - cx0) * capW
    val t = (cy0 - mercY(b.north)) / (cy0 - cy1) * capH
    val btm = (cy0 - mercY(b.south)) / (cy0 - cy1) * capH
    val slack = 0.5 // rounding
    if (l < -slack || t < -slack || r > capW + slack || btm > capH + slack) return null
    if (r - l < minScale * frame.widthPx) return null
    return floatArrayOf(l.toFloat(), t.toFloat(), r.toFloat(), btm.toFloat())
}

/**
 * The part of the frame a capture covers, when it covers at least [minShare] of it and is not blown up more than
 * 1/[minScale]: (source rect in capture pixels, destination rect in frame pixels), each as (left, top, right,
 * bottom). A phone capture is tall and narrow while the widget's map is wide, so a capture often covers only the
 * middle; the rest is drawn without it.
 */
fun captureOverlap(
    frame: MapFrame, capture: GeoBounds, capW: Int, capH: Int, minShare: Float = 0.5f, minScale: Float = 0.4f,
): Pair<FloatArray, FloatArray>? {
    val cx0 = Math.toRadians(capture.west)
    val cx1 = Math.toRadians(capture.east)
    val cy0 = mercY(capture.north)
    val cy1 = mercY(capture.south)
    if (cx1 <= cx0 || cy0 <= cy1 || capW <= 0 || capH <= 0) return null
    val b = frame.bounds
    // The frame's edges in capture pixels.
    val l = (Math.toRadians(b.west) - cx0) / (cx1 - cx0) * capW
    val r = (Math.toRadians(b.east) - cx0) / (cx1 - cx0) * capW
    val t = (cy0 - mercY(b.north)) / (cy0 - cy1) * capH
    val btm = (cy0 - mercY(b.south)) / (cy0 - cy1) * capH
    if (r <= l || btm <= t) return null
    if (r - l < minScale * frame.widthPx) return null
    val sl = l.coerceIn(0.0, capW.toDouble())
    val sr = r.coerceIn(0.0, capW.toDouble())
    val st = t.coerceIn(0.0, capH.toDouble())
    val sb = btm.coerceIn(0.0, capH.toDouble())
    if (sr <= sl || sb <= st) return null
    val share = (sr - sl) * (sb - st) / ((r - l) * (btm - t))
    if (share < minShare) return null
    val fx = frame.widthPx / (r - l)
    val fy = frame.heightPx / (btm - t)
    val src = floatArrayOf(sl.toFloat(), st.toFloat(), sr.toFloat(), sb.toFloat())
    val dst = floatArrayOf(((sl - l) * fx).toFloat(), ((st - t) * fy).toFloat(), ((sr - l) * fx).toFloat(), ((sb - t) * fy).toFloat())
    return src to dst
}

/**
 * A smooth curve through [points] in order: centripetal Catmull-Rom, which neither loops nor overshoots much when
 * the points are unevenly spaced. It passes exactly through every point, with [segmentsPerSpan] pieces between two
 * neighbours. Repeated neighbours are dropped first; 0 or 1 point comes back as is, 2 points give a straight line.
 */
fun catmullRom(points: List<Pair<Float, Float>>, segmentsPerSpan: Int = 12): List<Pair<Float, Float>> {
    val p = points.filterIndexed { i, q -> i == 0 || q != points[i - 1] }
    if (p.size < 2) return p
    val n = segmentsPerSpan.coerceAtLeast(1)
    // Mirrored ghost points past both ends, so the end spans bend like the inner ones.
    fun mirror(a: Pair<Float, Float>, b: Pair<Float, Float>) = (2 * a.first - b.first) to (2 * a.second - b.second)
    val q = listOf(mirror(p[0], p[1])) + p + listOf(mirror(p.last(), p[p.size - 2]))
    fun knot(a: Pair<Float, Float>, b: Pair<Float, Float>): Double =
        sqrt(hypot((b.first - a.first).toDouble(), (b.second - a.second).toDouble())).coerceAtLeast(1e-4)
    val out = ArrayList<Pair<Float, Float>>((p.size - 1) * n + 1)
    out += p[0]
    for (i in 1 until q.size - 2) {
        val pts = listOf(q[i - 1], q[i], q[i + 1], q[i + 2]).map { it.first.toDouble() to it.second.toDouble() }
        val t0 = 0.0
        val t1 = t0 + knot(q[i - 1], q[i])
        val t2 = t1 + knot(q[i], q[i + 1])
        val t3 = t2 + knot(q[i + 1], q[i + 2])
        for (k in 1 until n) {
            val t = t1 + (t2 - t1) * k / n
            fun mix(a: Pair<Double, Double>, b: Pair<Double, Double>, ta: Double, tb: Double): Pair<Double, Double> {
                val u = (tb - t) / (tb - ta)
                val v = (t - ta) / (tb - ta)
                return (u * a.first + v * b.first) to (u * a.second + v * b.second)
            }
            val a1 = mix(pts[0], pts[1], t0, t1)
            val a2 = mix(pts[1], pts[2], t1, t2)
            val a3 = mix(pts[2], pts[3], t2, t3)
            val c = mix(mix(a1, a2, t0, t2), mix(a2, a3, t1, t3), t1, t2)
            out += c.first.toFloat() to c.second.toFloat()
        }
        out += q[i + 1] // exactly the point, so the curve really passes through it
    }
    return out
}

/**
 * Pieces of a dashed line along [path], [dash] long and [gap] apart, measured along the path so the dashes bend
 * with it. The last dash may be shorter.
 */
fun dashes(path: List<Pair<Float, Float>>, dash: Float, gap: Float): List<List<Pair<Float, Float>>> {
    if (path.size < 2 || dash <= 0f) return emptyList()
    if (gap <= 0f) return listOf(path)
    val out = mutableListOf<List<Pair<Float, Float>>>()
    var cur = mutableListOf(path[0])
    var drawing = true
    var left = dash // what is left of the current dash or gap
    for (i in 1 until path.size) {
        var a = path[i - 1]
        val b = path[i]
        var seg = hypot(b.first - a.first, b.second - a.second)
        while (seg > 0f) {
            if (seg < left) {
                if (drawing) cur += b
                left -= seg
                seg = 0f
            } else {
                val k = left / seg
                val m = (a.first + (b.first - a.first) * k) to (a.second + (b.second - a.second) * k)
                if (drawing) {
                    cur += m
                    out += cur
                } else {
                    cur = mutableListOf(m)
                }
                seg -= left
                a = m
                drawing = !drawing
                left = if (drawing) dash else gap
            }
        }
    }
    if (drawing && cur.size >= 2) out += cur
    return out
}

/** Centers of round dots every [spacing] along [path], starting at its first point: the dotted route. */
fun dots(path: List<Pair<Float, Float>>, spacing: Float): List<Pair<Float, Float>> {
    if (path.isEmpty()) return emptyList()
    if (spacing <= 0f) return listOf(path[0])
    val out = mutableListOf(path[0])
    var need = spacing
    for (i in 1 until path.size) {
        var a = path[i - 1]
        val b = path[i]
        var seg = hypot(b.first - a.first, b.second - a.second)
        while (seg >= need) {
            val k = need / seg
            a = (a.first + (b.first - a.first) * k) to (a.second + (b.second - a.second) * k)
            out += a
            seg -= need
            need = spacing
        }
        need -= seg
    }
    return out
}

/**
 * Whether the app's map, at rest on [center] at [now], should be captured again for the widget: never captured
 * yet, the last capture at least [minIntervalMs] old, or the view moved more than [minMoveMeters] since.
 */
fun shouldCaptureMap(
    now: Long, center: Coords, lastAt: Long?, lastCenter: Coords?,
    minIntervalMs: Long = 10 * 60_000L, minMoveMeters: Double = 300.0,
): Boolean {
    if (lastAt == null || lastCenter == null) return true
    if (now - lastAt >= minIntervalMs) return true
    return distanceMeters(center, lastCenter) > minMoveMeters
}

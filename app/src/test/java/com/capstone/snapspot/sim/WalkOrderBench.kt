/*
 * Does ordering a course by real walking distance change it? The app orders a course by straight lines
 * (core/Route.kt) and asks TMAP only to draw the chosen order along the streets.
 *
 * Real Seoul places (sim/seoul.json): in each of the 8 neighborhoods, the [CLUSTER] places nearest its center,
 * and the center itself as the user's start. Every pair is walked once with TMAP pedestrian routes (cached in
 * app/build/sim-cache/walk-pairs.tsv, so a rerun sends nothing), then every subset of [SIZES] places is ordered
 * twice: as the course picker recommends ([recommendRouteOrder]: the place nearest the start first, the rest by
 * straight lines) and with the same first place, the rest by the walked distances (every order tried). Also, with
 * no first-place rule, the straight-line optimum ([exactRoute]) against the walked one: the metric alone.
 *
 * Also measured, with no more calls: how often the best of the k shortest straight-line orders is the walking
 * optimum (what an app could afford: k whole-route calls instead of a pair matrix), how far streets are from
 * straight lines (the app's [DETOUR_FACTOR]), TMAP's walking pace (the app's [WALK_M_PER_MIN]), and whether a pair
 * walks the same both ways. The report is written only when every pair and reverse check was walked.
 *
 * ./gradlew :app:testDebugUnitTest -PwalkBench [-PwalkWrite] [-PwalkMaxCalls=N] → docs/neighborhood/route-walk.md
 */
package com.capstone.snapspot.sim

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.DETOUR_FACTOR
import com.capstone.snapspot.core.WALK_M_PER_MIN
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.exactRoute
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.recommendRouteOrder
import com.capstone.snapspot.core.stopsOf
import com.capstone.snapspot.net.TmapWalk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil

/** Places per neighborhood: every pair among them and the start is walked (C(9, 2) = 36 calls a neighborhood). */
private const val CLUSTER = 8
/** Course sizes compared: every subset of this many of the [CLUSTER] places. */
private val SIZES = 4..7
/** Candidates for the cheap way: the k shortest straight-line orders, each walked as one route. */
private val KS = listOf(1, 2, 3, 5, 10)
/** Pairs per neighborhood also walked the other way, to check that one direction stands for both. */
private const val REVERSED_PER_HOOD = 2
/** Pairs shorter than this are left out of the street/straight ratio: snapping to the nearest road dominates. */
private const val RATIO_MIN_M = 50.0
/** TMAP gives whole meters: within this, two walking lengths count as the same. */
private const val SAME_M = 1.0
/** Between TMAP calls, to stay well under its rate limit. */
private const val PAUSE_MS = 150L

private class HoodSet(val name: String, val start: Coords, val places: List<Coords>) {
    /** Places first, the start last. */
    val nodes = places + start
    val startNode = places.size
}

private fun hoodSets(): List<HoodSet> {
    val text = WalkOrderBench::class.java.classLoader!!.getResource("sim/seoul.json")!!.readText()
    val data = Json { ignoreUnknownKeys = true }.decodeFromString(SimData.serializer(), text)
    return data.hoods.map { h ->
        val center = Coords(h.lat, h.lng)
        val near = data.places.filter { it.hood == h.name }.map { Coords(it.lat, it.lng) }
            .sortedBy { distanceMeters(center, it) }.take(CLUSTER)
        HoodSet(h.name, center, near)
    }
}

/** Walked pairs on disk, one line each: from lat, lng, to lat, lng, meters, seconds. */
private class PairCache(private val file: File) {
    private val walked = HashMap<Pair<Coords, Coords>, Pair<Int, Int>>()

    init {
        if (file.isFile) file.readLines().forEach { line ->
            val f = line.split('\t')
            if (f.size == 6) walked[Coords(f[0].toDouble(), f[1].toDouble()) to Coords(f[2].toDouble(), f[3].toDouble())] = f[4].toInt() to f[5].toInt()
        }
    }

    operator fun get(a: Coords, b: Coords) = walked[a to b]

    fun put(a: Coords, b: Coords, meters: Int, seconds: Int) {
        walked[a to b] = meters to seconds
        file.appendText("${a.latitude}\t${a.longitude}\t${b.latitude}\t${b.longitude}\t$meters\t$seconds\n")
    }
}

/** One pair at a time, from the cache when it can; at most [maxCalls] requests to TMAP in a run. */
private class Walker(private val api: TmapWalk?, private val cache: PairCache, private val maxCalls: Int) {
    var calls = 0
        private set
    var fromCache = 0
        private set
    var failed = 0
        private set
    var outOfCalls = false
        private set

    /** Walked meters and seconds from [a] to [b], or null when it could not be walked (no key, out of calls, a TMAP error). */
    suspend fun walk(a: Coords, b: Coords): Pair<Int, Int>? {
        cache[a, b]?.let { fromCache++; return it }
        var wait = 1_000L
        while (true) {
            if (api == null || calls >= maxCalls) { outOfCalls = true; return null }
            calls++
            if (calls % 25 == 0) println("TMAP ${calls}번째 호출")
            try {
                val w = api.walk(listOf(a, b))
                cache.put(a, b, w.meters, w.seconds)
                delay(PAUSE_MS)
                return w.meters to w.seconds
            } catch (e: IOException) {
                // A 4xx other than 429 will not get better by asking again; a 429, a 5xx or a dropped connection may.
                val final = Regex("""\((4(?!29)\d\d)\)""").containsMatchIn(e.message.orEmpty())
                if (final || wait > 8_000) {
                    failed++
                    println("걷기 실패 ${"%.5f,%.5f".format(Locale.US, a.latitude, a.longitude)} → ${"%.5f,%.5f".format(Locale.US, b.latitude, b.longitude)}: ${e.message?.take(160)}")
                    return null
                }
                delay(wait)
                wait *= 2
            }
        }
    }
}

/** Walked meters between every two nodes of a neighborhood, or null when some pair is missing (out of calls). */
private class Matrix(val meters: Array<DoubleArray>, val seconds: Array<DoubleArray>, val stood: Int)

private suspend fun matrix(h: HoodSet, walker: Walker): Matrix? {
    val n = h.nodes.size
    val m = Array(n) { DoubleArray(n) }
    val s = Array(n) { DoubleArray(n) }
    var stood = 0
    for (i in 0 until n) for (j in i + 1 until n) {
        // From the start toward a place, the way a course is walked; between places either way stands for both.
        val (a, b) = if (j == h.startNode) h.nodes[j] to h.nodes[i] else h.nodes[i] to h.nodes[j]
        val w = walker.walk(a, b)
        if (w == null && walker.outOfCalls) return null
        val straight = distanceMeters(a, b)
        val meters = w?.first?.toDouble() ?: (straight * DETOUR_FACTOR).also { stood++ }
        val secs = w?.second?.toDouble() ?: (meters / WALK_M_PER_MIN * 60)
        m[i][j] = meters; m[j][i] = meters
        s[i][j] = secs; s[j][i] = secs
    }
    return Matrix(m, s, stood)
}

private fun permutations(n: Int): List<IntArray> {
    val out = mutableListOf<IntArray>()
    fun go(prefix: IntArray, rest: List<Int>) {
        if (rest.isEmpty()) { out += prefix; return }
        for (x in rest) go(prefix + x, rest - x)
    }
    go(IntArray(0), (0 until n).toList())
    return out
}

private fun <T> combinations(items: List<T>, k: Int): List<List<T>> =
    if (k == 0) listOf(emptyList()) else if (items.size < k) emptyList()
    else combinations(items.drop(1), k - 1).map { listOf(items[0]) + it } + combinations(items.drop(1), k)

/** One course: [places] (node indices) walked from the start in [order] (indices into [places]). */
private fun length(d: Array<DoubleArray>, start: Int, places: List<Int>, order: IntArray): Double {
    var total = d[start][places[order[0]]]
    for (i in 1 until order.size) total += d[places[order[i - 1]]][places[order[i]]]
    return total
}

/**
 * One course of [n] places, walked lengths from the start. [appWalk]: the order the course picker recommends.
 * [bestWalk]: the same first place, the rest in the shortest walked order. [topK]: the best walked length among the
 * k shortest straight-line orders with that first place. [freeStraightWalk] and [freeBestWalk]: with no first-place
 * rule, the straight-line optimum and the walked optimum.
 */
private class Trial(
    val hood: String, val n: Int, val appWalk: Double, val bestWalk: Double, val topK: Map<Int, Double>,
    val freeStraightWalk: Double, val freeBestWalk: Double,
) {
    val saved get() = appWalk - bestWalk
    val changed get() = saved >= SAME_M
    val savedPct get() = saved / appWalk * 100
    val freeSaved get() = freeStraightWalk - freeBestWalk
}

/** A saved place for [recommendRouteOrder]; ids sort like [index], so the app's order maps back to positions. */
private fun place(index: Int, at: Coords) = Place(
    id = "%02d".format(index), name = "", address = "", category = "", note = "", endDate = null,
    latitude = at.latitude, longitude = at.longitude, radius = 0, imageUri = null, createdAt = 0,
)

private fun trials(h: HoodSet, mx: Matrix, size: Int, perms: List<IntArray>): List<Trial> {
    val straight = Array(h.nodes.size) { i -> DoubleArray(h.nodes.size) { j -> distanceMeters(h.nodes[i], h.nodes[j]) } }
    return combinations(h.places.indices.toList(), size).map { places ->
        // The picker's own suggestion (core/RouteSelection.kt), before any meal-time move.
        val app = recommendRouteOrder(places.mapIndexed { i, node -> place(i, h.nodes[node]) }, h.start).map { it.toInt() }.toIntArray()
        val ls = perms.map { length(straight, h.startNode, places, it) }
        val lw = perms.map { length(mx.meters, h.startNode, places, it) }
        val sameFirst = perms.indices.filter { perms[it][0] == app[0] }
        assertTrue(length(straight, h.startNode, places, app) <= sameFirst.minOf { ls[it] } + 1e-6, "after its first place the app's order is the straight-line optimum")
        val byStraight = sameFirst.sortedWith(compareBy({ ls[it] }, { it }))
        val topK = KS.associateWith { k -> byStraight.take(k).minOf { lw[it] } }
        // No first-place rule: the straight-line optimum against the walked optimum.
        val free = exactRoute(stopsOf(places.map { h.nodes[it] }), h.start).order.toIntArray()
        assertTrue(length(straight, h.startNode, places, free) <= ls.min() + 1e-6, "exactRoute is the straight-line optimum")
        Trial(
            h.name, size, length(mx.meters, h.startNode, places, app), sameFirst.minOf { lw[it] }, topK,
            length(mx.meters, h.startNode, places, free), lw.min(),
        )
    }
}

private fun f0(v: Double) = String.format(Locale.US, "%.0f", v)
private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)
private fun pct(part: Int, whole: Int) = if (whole == 0) "-" else "${f0(part * 100.0 / whole)}% ($part/$whole)"
private fun quantile(sorted: List<Double>, q: Double) = sorted[((sorted.size - 1) * q).toInt()]

/** Calls an app would make to walk one candidate order of [n] places from the start (7 points a call). */
private fun callsPerRoute(n: Int) = ceil(n / (7 - 1.0)).toInt()

class WalkOrderBench {
    @Test
    fun bench() = runBlocking {
        assumeTrue(System.getProperty("walk.run") == "true", "run with ./gradlew :app:testDebugUnitTest -PwalkBench")
        val key = System.getProperty("walk.tmapKey").orEmpty()
        val cacheDir = File(System.getProperty("sim.cache").orEmpty().ifEmpty { "build/sim-cache" }).apply { mkdirs() }
        val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
        val walker = Walker(
            key.takeIf { it.isNotEmpty() }?.let { TmapWalk(it, client) },
            PairCache(File(cacheDir, "walk-pairs.tsv")),
            System.getProperty("walk.maxCalls")?.toIntOrNull() ?: 320,
        )
        if (key.isEmpty()) println("TMAP_APP_KEY가 없어요: 캐시에 있는 쌍만 써요.")

        val hoods = hoodSets()
        val matrices = hoods.associateWith { matrix(it, walker) }
        val done = hoods.filter { matrices[it] != null }
        val missing = hoods - done.toSet()

        // The same pair the other way, where the run still has calls left.
        val reversed = mutableListOf<Pair<Double, Double>>()
        for (h in done) {
            val longest = h.places.indices.flatMap { i -> (i + 1 until h.places.size).map { j -> i to j } }
                .sortedByDescending { (i, j) -> distanceMeters(h.places[i], h.places[j]) }.take(REVERSED_PER_HOOD)
            for ((i, j) in longest) {
                val back = walker.walk(h.places[j], h.places[i]) ?: continue
                reversed += matrices.getValue(h)!!.meters[i][j] to back.first.toDouble()
            }
        }

        val permsBySize = SIZES.associateWith { permutations(it) }
        val all = done.flatMap { h -> SIZES.flatMap { n -> trials(h, matrices.getValue(h)!!, n, permsBySize.getValue(n)) } }

        // Streets against straight lines, every walked pair once.
        val ratios = mutableListOf<Double>()
        val paces = mutableListOf<Double>()
        for (h in done) {
            val mx = matrices.getValue(h)!!
            for (i in h.nodes.indices) for (j in i + 1 until h.nodes.size) {
                val straight = distanceMeters(h.nodes[i], h.nodes[j])
                if (straight >= RATIO_MIN_M) ratios += mx.meters[i][j] / straight
                if (mx.seconds[i][j] > 0) paces += mx.meters[i][j] / (mx.seconds[i][j] / 60)
            }
        }
        val stood = done.sumOf { matrices.getValue(it)!!.stood }
        // For a look by hand, not the report: the pairs streets stretch most.
        done.flatMap { h ->
            val mx = matrices.getValue(h)!!
            h.nodes.indices.flatMap { i -> (i + 1 until h.nodes.size).map { j -> Triple(h, i, j) } }
                .map { (_, i, j) -> Triple(h.name, distanceMeters(h.nodes[i], h.nodes[j]), mx.meters[i][j]) to (h.nodes[i] to h.nodes[j]) }
        }.filter { it.first.second >= RATIO_MIN_M }.sortedByDescending { it.first.third / it.first.second }.take(5).forEach { (t, p) ->
            println("늘어난 쌍: ${t.first} 직선 ${f0(t.second)}m → 걸어서 ${f0(t.third)}m (${f2(t.third / t.second)}배) ${"%.5f,%.5f → %.5f,%.5f".format(Locale.US, p.first.latitude, p.first.longitude, p.second.latitude, p.second.longitude)}")
        }

        val doc = report(done, missing, all, ratios.sorted(), paces.sorted(), reversed, stood, walker)
        println(doc)
        // Only a whole measurement replaces the report: no neighborhood cut short, no pair stood in for, every reverse check walked.
        val expectedReversed = hoods.size * REVERSED_PER_HOOD
        val complete = missing.isEmpty() && stood == 0 && reversed.size == expectedReversed
        if (System.getProperty("walk.write") == "true") {
            if (complete) File(System.getProperty("walk.out")!!).writeText(doc)
            else println(
                "측정이 다 되지 않아서 문서는 그대로 뒀어요: 빠진 동네 ${missing.size}곳, 직선으로 대신한 쌍 ${stood}개, " +
                    "반대 방향 ${reversed.size}/${expectedReversed}쌍. 다시 돌리면 캐시에 없는 쌍만 물어요.",
            )
        }
    }
}

private fun report(
    done: List<HoodSet>, missing: List<HoodSet>, all: List<Trial>, ratios: List<Double>, paces: List<Double>,
    reversed: List<Pair<Double, Double>>, stood: Int, walker: Walker,
): String = buildString {
    val pairs = done.size * (CLUSTER + 1) * CLUSTER / 2
    appendLine("## 걷는 거리로 순서를 정하면 달라질까 (${LocalDate.now()})")
    appendLine()
    appendLine("지금 앱은 코스 순서를 직선 거리로 정하고, TMAP 보행자 경로는 정해진 순서대로 선을 그릴 때만 써요. 실제로 걸어 보면 다른 순서가 더 짧은지 쟀어요.")
    appendLine()
    appendLine("- 데이터: 실제 서울 ${done.size}개 동네(`sim/seoul.json`)마다 동네 중심에서 가장 가까운 장소 ${CLUSTER}곳, 출발점은 동네 중심.")
    appendLine("- 거리표: 그 ${CLUSTER + 1}곳의 모든 쌍을 TMAP 보행자 경로로 한 번씩 걸었어요(동네마다 ${(CLUSTER + 1) * CLUSTER / 2}쌍, 모두 ${pairs}쌍). 장소끼리는 한쪽 방향만 걷고 반대 방향도 같다고 봤어요(아래 대칭 확인).")
    appendLine("- 비교: ${CLUSTER}곳 중 ${SIZES.first}~${SIZES.last}곳을 고르는 모든 경우(동네마다 ${SIZES.sumOf { combinations((0 until CLUSTER).toList(), it).size }}가지, 모두 ${all.size}가지)에서 두 순서를 걸은 거리로 비교했어요.")
    appendLine("  - **지금 앱 순서**: 코스 장소 선택 화면이 추천하는 순서와 같은 계산(`recommendRouteOrder`). 출발점에서 직선으로 가장 가까운 곳이 1번이고, 나머지는 직선 거리로 가장 짧은 순서예요. 식당을 식사 시간에 맞춰 옮기는 조정(`recommendTimedOrder`)은 출발 시각과 식당 여부에 따라 달라져서 뺐어요.")
    appendLine("  - **걷는 거리 순서**: 1번은 그대로 두고, 나머지를 걸은 거리표로 모든 순서를 따져 본 가장 짧은 순서")
    appendLine("- TMAP으로 걸은 쌍: 거리표 ${pairs}쌍 + 반대 방향 ${reversed.size}쌍. 걷지 못해 직선 × ${DETOUR_FACTOR}로 대신한 쌍 ${stood}개.")
    if (missing.isNotEmpty()) appendLine("- 빠진 동네: ${missing.joinToString { it.name }} (호출 한도에 걸림)")
    appendLine()

    appendLine("### 순서가 바뀌나")
    appendLine()
    appendLine("| 장소 수 | 경우 | 걷는 거리 순서가 더 짧음 | 줄어든 거리 평균 (전체) | 바뀐 경우 평균 | 가장 많이 준 경우 | 50m 넘게 준 경우 |")
    appendLine("|---:|---:|---:|---:|---:|---:|---:|")
    fun row(label: String, ts: List<Trial>) {
        val changed = ts.filter { it.changed }
        val best = ts.maxByOrNull { it.saved }
        appendLine(
            "| $label | ${ts.size} | ${pct(changed.size, ts.size)} | ${f0(ts.map { it.saved }.average())}m (${f1(ts.map { it.savedPct }.average())}%) | " +
                (if (changed.isEmpty()) "-" else "${f0(changed.map { it.saved }.average())}m (${f1(changed.map { it.savedPct }.average())}%)") + " | " +
                (if (best == null || !best.changed) "-" else "${f0(best.saved)}m (${f1(best.savedPct)}%)") + " | ${pct(ts.count { it.saved >= 50 }, ts.size)} |",
        )
    }
    for (n in SIZES) row("${n}곳", all.filter { it.n == n })
    row("전체", all)
    appendLine()
    appendLine("거리는 출발점에서 마지막 장소까지 걸은 거리예요. \"줄어든 거리\"는 지금 앱 순서를 걸은 거리에서 걷는 거리 순서를 걸은 거리를 뺀 값이에요.")
    appendLine()
    val freeChanged = all.count { it.freeSaved >= SAME_M }
    appendLine(
        "1번 규칙 없이 거리 기준만 바꿔 보면(직선으로 가장 짧은 순서 `exactRoute` 대 걸은 거리로 가장 짧은 순서): 걷는 거리 순서가 더 짧은 경우 " +
            "${pct(freeChanged, all.size)}, 줄어든 거리 평균 ${f0(all.map { it.freeSaved }.average())}m (${f1(all.map { it.freeSaved / it.freeStraightWalk * 100 }.average())}%).",
    )
    appendLine()
    appendLine("동네별 (${SIZES.first}~${SIZES.last}곳 모두):")
    appendLine()
    appendLine("| 동네 | 경우 | 걷는 거리 순서가 더 짧음 | 줄어든 거리 평균 (전체) | 바뀐 경우 평균 | 가장 많이 준 경우 | 50m 넘게 준 경우 |")
    appendLine("|---|---:|---:|---:|---:|---:|---:|")
    for (h in done) row(h.name, all.filter { it.hood == h.name })
    appendLine()

    appendLine("### 싸게 하는 방법: 직선으로 짧은 순서 k개만 걸어 보기")
    appendLine()
    appendLine("모든 쌍을 걷는 대신, 1번은 그대로 두고 직선 거리로 가장 짧은 순서 k개를 하나씩 통째로 걸어 보고 그중 가장 짧은 걸 고르는 방법이에요. k = 1이 지금 앱이에요.")
    appendLine()
    appendLine("| k | 코스 하나에 TMAP 호출 (${SIZES.first}~6곳 / 7곳) | 걷는 거리 최적을 찾은 경우 | 바뀌어야 하는 경우 중 찾은 비율 | 남은 차이 평균 |")
    appendLine("|---:|---:|---:|---:|---:|")
    val needsChange = all.filter { it.changed }
    for (k in KS) {
        val found = all.count { it.topK.getValue(k) - it.bestWalk < SAME_M }
        val foundOfChanged = needsChange.count { it.topK.getValue(k) - it.bestWalk < SAME_M }
        appendLine(
            "| $k | ${k * callsPerRoute(6)} / ${k * callsPerRoute(7)} | ${pct(found, all.size)} | ${pct(foundOfChanged, needsChange.size)} | " +
                "${f1(all.map { it.topK.getValue(k) - it.bestWalk }.average())}m |",
        )
    }
    appendLine()
    appendLine("앱은 지금도 고른 순서를 그리려고 한 번 걸어요. 그래서 k개를 걸어 보는 방법이 더 쓰는 호출은 그 한 번을 뺀 나머지예요. 모든 쌍을 걸으려면 ${SIZES.first}곳이면 ${(SIZES.first + 1) * SIZES.first / 2}번, 7곳이면 ${8 * 7 / 2}번이 들어요.")
    appendLine()

    appendLine("### 직선과 실제 걷는 거리")
    appendLine()
    if (ratios.isNotEmpty()) {
        appendLine("- 걸은 거리 ÷ 직선 거리 (직선 ${f0(RATIO_MIN_M)}m 이상인 ${ratios.size}쌍): 중앙값 ${f2(quantile(ratios, 0.5))}, 가운데 절반 ${f2(quantile(ratios, 0.25))}~${f2(quantile(ratios, 0.75))}, 상위 10% ${f2(quantile(ratios, 0.9))} 이상, 최대 ${f2(ratios.last())}. 앱은 걷는 시간을 추정할 때 ${DETOUR_FACTOR}배로 가정해요(`DETOUR_FACTOR`).")
    }
    if (paces.isNotEmpty()) {
        appendLine("- TMAP이 잡는 걷는 속도: 분당 중앙값 ${f0(quantile(paces, 0.5))}m. 앱은 분당 ${f0(WALK_M_PER_MIN)}m로 가정해요(`WALK_M_PER_MIN`).")
    }
    if (reversed.isNotEmpty()) {
        val diffs = reversed.map { (a, b) -> abs(a - b) }
        appendLine("- 대칭 확인: 동네마다 가장 먼 장소 쌍 ${REVERSED_PER_HOOD}개를 반대로도 걸었어요(${reversed.size}쌍). 차이 평균 ${f0(diffs.average())}m, 최대 ${f0(diffs.max())}m (${f1(reversed.zip(diffs).maxOf { (p, d) -> d / p.first * 100 })}%).")
    }
    appendLine()

    appendLine("### 앱에 넣지 않은 이유")
    appendLine()
    val k5 = all.count { it.topK.getValue(5) - it.bestWalk < SAME_M }
    appendLine("재 보니 걷는 거리 순서가 더 짧은 경우가 많지만, 지금은 앱의 순서 계산을 바꾸지 않았어요. README의 \"순서는 직선 거리로, 지도에는 실제 걷는 길로\"에 적힌 원래 판단(느리고 무료 한도가 금방 참) 가운데 \"동네 안에서는 순서가 거의 같다\"는 틀렸지만, 나머지는 그대로예요.")
    appendLine()
    appendLine("- **호출이 늘어요.** 가장 싼 방법(직선으로 짧은 순서 5개를 걸어 보기, ${pct(k5, all.size)}에서 가장 짧은 순서를 찾음)도 코스 하나에 ${5 * callsPerRoute(6)}번(7곳이면 ${5 * callsPerRoute(7)}번)이라 지금(1번)의 5배예요. 키가 앱에 들어 있어서 하루 무료 1,000번을 모든 사용자가 나눠 써요.")
    appendLine("- **순서가 화면에서 바뀌어요.** 지금은 직선 순서가 바로 뜨고 TMAP 답이 오면 선만 바뀌어요. 걷는 거리로 다시 고르면 답이 온 뒤 1·2·3 번호가 뒤바뀌거나, 답이 올 때까지 순서를 보여 주지 못해요.")
    appendLine("- **얻는 건 크지 않아요.** 평균 ${f0(all.map { it.saved }.average())}m, 걸어서 약 ${f0(all.map { it.saved }.average() / WALK_M_PER_MIN * 60)}초예요. 큰길과 큰 블록이 많은 동네에서만 크고, 골목이 촘촘한 동네에서는 작아요(위 동네별 표).")
    appendLine()
    appendLine("다음에 넣는다면 먼저 이 거리표(캐시)로 호출 없이 따져 볼 수 있는 방법이 있어요.")
    appendLine()
    appendLine("- 직선으로 1등과 2등 순서가 비슷할 때만 걸어 보기: 대부분의 코스는 지금처럼 1번만 불러요.")
    appendLine("- 저장한 장소끼리의 걷는 거리를 폰에 한 번 저장해 두고 계속 쓰기: 코스를 바꿀 때마다 부르지 않아요. 한쪽 방향만 재면 돼요(위 대칭 확인).")
    if (ratios.isNotEmpty()) {
        val median = quantile(ratios, 0.5)
        appendLine("- 걷는 시간 추정(`DETOUR_FACTOR` $DETOUR_FACTOR)도 바꾸지 않았어요. 실측 중앙값 ${f2(median)}에 맞추면 TMAP 답이 오기 전에 보여 주는 \"걸어서 약 N분\"이 약 ${f0((median / DETOUR_FACTOR - 1) * 100)}% 길어져요. 홈 카드, 동네 위젯의 오늘 코스(`core/NeighborhoodCourse.kt`), 도착 예정 시각(`core/Schedule.kt`)이 같이 바뀌어서 팀에서 정할 일로 남겨요.")
    }
    appendLine()

    appendLine("### 한계")
    appendLine()
    appendLine("- 경우들은 동네마다 같은 ${CLUSTER}곳에서 뽑은 부분집합이라 서로 독립이 아니에요. 동네 ${done.size}곳의 결과로 읽어 주세요.")
    appendLine("- 출발점은 동네 중심으로 고정했어요. 앱에서는 사용자 위치예요(장소 하나라도 1km 안일 때만).")
    appendLine("- 장소만 넣었어요. 기프티콘 지점(브랜드마다 한 곳을 고르는 경우)은 넣지 않았어요.")
    appendLine("- 걷는 길은 TMAP이 고른 길이에요. 횡단보도, 계단, 지하도를 실제 사람이 다르게 고를 수 있어요.")
    appendLine("- TMAP은 가장 가까운 길에서 출발해요. 같은 쇼핑몰 안의 두 가게처럼 실내로 바로 갈 수 있는 곳도 바깥 길로 돌아가는 거리가 나와요. 직선의 3배 넘게 늘어난 쌍이 여의도·잠실에 몰려 있는데, 큰길 건널목까지 돌아가는 것도 있고 이런 경우도 섞여 있을 수 있어요.")
    appendLine()
    appendLine("다시 재기: `./gradlew :app:testDebugUnitTest -PwalkBench -PwalkWrite` (TMAP 응답은 `app/build/sim-cache/walk-pairs.tsv`에 남아서 다시 돌려도 호출하지 않아요. `TMAP_APP_KEY` 필요, 하루 무료 1,000건).")
}

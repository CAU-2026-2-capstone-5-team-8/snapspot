/**
 * Taste suggestions, live: the app's own code path (core/TasteNearby.kt) against real Kakao, for
 * made-up users with different tastes standing in different Seoul neighborhoods. Compares the app's
 * scorer (Kakao category levels, on the phone, no AI) with Gemini embeddings on the same candidates.
 *
 * Two judges, neither of them the method being measured:
 *  - category rule: a rule per theme over Kakao's category_name, decided before running. It favors the
 *    category scorer, which reads the same text, so it is reported but not trusted alone.
 *  - blind judge: a Gemini model gets the user's description, their saves, and the suggestions of both
 *    methods shuffled together with no label, and picks the ones that suit the user. Used only here,
 *    to measure; the app never calls it. Agreement with the rule is reported.
 *
 * Other metrics: missed (the pool had a fitting place, none shown), overlap between different users in
 * one neighborhood (Jaccard; low = the suggestions follow the user), and time.
 *
 *   ./gradlew :app:testDebugUnitTest -PtasteLive                   # prints the report
 *   ./gradlew :app:testDebugUnitTest -PtasteLive -PtasteLiveWrite  # also writes docs/recommend/taste-live.md
 *   ./gradlew :app:testDebugUnitTest -PtasteLive -PtasteLiveOffline  # no Gemini call: rule and human sheet only
 *
 * Gemini answers (embeddings, judging) are cached in app/build/sim-cache, so a rerun with the same
 * inputs calls Gemini only for what changed.
 */
package com.capstone.snapspot.sim

import com.capstone.snapspot.core.CategoryScorer
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.ParkTable
import com.capstone.snapspot.core.isSmall
import com.capstone.snapspot.core.Embedder
import com.capstone.snapspot.core.EmbeddingScorer
import com.capstone.snapspot.core.KakaoApi
import com.capstone.snapspot.core.KakaoDoc
import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.TasteSave
import com.capstone.snapspot.core.TasteScorer
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.suggestNearby
import com.capstone.snapspot.core.tasteCandidates
import com.capstone.snapspot.core.MAX_TASTES
import com.capstone.snapspot.core.tasteFamily
import com.capstone.snapspot.core.tasteGroups
import com.capstone.snapspot.core.tasteSaves
import com.capstone.snapspot.net.GeminiClient
import com.capstone.snapspot.net.KakaoHttp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.random.Random
import com.capstone.snapspot.net.GEMINI_EMBED_MODEL

/**
 * [single]: one theme, counted in the overlap between users. [resolve]: false for places typed in by
 * hand that Kakao does not have, so only their short category is known.
 */
private class LiveUser(
    val label: String,
    val about: String,
    val saves: List<Pair<String, String>>,
    val single: Boolean = true,
    val resolve: Boolean = true,
    val fits: (String) -> Boolean,
)

private fun has(cat: String, vararg words: String) = words.any { it in cat }

private val DESSERT = { c: String -> has(c, "베이커리", "디저트", "제과", "도넛", "케이크", "아이스크림", "떡,한과") }
private val BAR = { c: String -> has(c, "술집") }

private val USERS = listOf(
    LiveUser(
        "디저트·베이커리", "빵집과 디저트 카페를 찾아다니는 사람",
        listOf("어니언 성수" to "카페", "누데이크 하우스 도산" to "디저트", "레이어드 연남" to "디저트", "태극당 본점" to "디저트", "런던베이글뮤지엄 안국" to "카페"),
        fits = DESSERT,
    ),
    LiveUser(
        "전시·미술관", "미술관과 갤러리 전시를 보러 다니는 사람",
        listOf("국립현대미술관 서울" to "전시", "리움미술관" to "전시", "대림미술관" to "전시", "아라리오뮤지엄 인 스페이스" to "전시", "서울시립미술관" to "전시"),
    ) { c -> has(c, "미술관", "갤러리", "전시관", "박물관", "화랑", "기념관") },
    LiveUser(
        "국밥·노포 한식", "오래된 한식집과 국밥·냉면 노포를 좋아하는 사람",
        listOf("하동관 명동본점" to "한식", "농민백암순대 본점" to "한식", "우래옥" to "한식", "을지면옥" to "한식", "이문설농탕" to "한식"),
    ) { c -> has(c, "한식") },
    LiveUser(
        "술집·바", "칵테일바와 분위기 좋은 술집을 다니는 사람",
        listOf("찰스H" to "술집", "르챔버" to "술집", "앨리스 청담" to "술집", "만선호프" to "술집", "바 참" to "술집"),
        fits = BAR,
    ),
    LiveUser(
        "산책·공원", "공원과 숲길을 걷는 걸 좋아하는 사람",
        listOf("서울숲" to "공원", "올림픽공원" to "공원", "북서울꿈의숲" to "공원", "선유도공원" to "공원", "경의선숲길" to "공원"),
    ) { c -> has(c, "공원", "하천", "호수", "도보여행", "둘레길", "숲") },
    LiveUser(
        "섞인 취향 (디저트 2 + 술집 2)", "디저트 카페도 좋아하고 칵테일바·호프도 좋아하는 사람",
        listOf("어니언 성수" to "카페", "레이어드 연남" to "디저트", "찰스H" to "술집", "만선호프" to "술집"),
        single = false,
    ) { c -> DESSERT(c) || BAR(c) },
    LiveUser(
        "경계: 딱 3곳 (전시)", "미술관과 갤러리 전시를 보러 다니는 사람",
        listOf("국립현대미술관 서울" to "전시", "리움미술관" to "전시", "대림미술관" to "전시"),
        single = false,
    ) { c -> has(c, "미술관", "갤러리", "전시관", "박물관", "화랑", "기념관") },
    LiveUser(
        "경계: 세 취향 (디저트·전시·국밥 2곳씩)", "디저트, 전시, 국밥을 다 좋아하는 사람",
        listOf("레이어드 연남" to "디저트", "태극당 본점" to "디저트", "리움미술관" to "전시", "대림미술관" to "전시", "하동관 명동본점" to "한식", "우래옥" to "한식"),
        single = false,
    ) { c -> DESSERT(c) || has(c, "미술관", "갤러리", "전시관", "박물관", "화랑", "기념관", "한식") },
    LiveUser(
        "경계: 술집 4곳 + 편의점 1곳", "칵테일바와 분위기 좋은 술집을 다니는 사람 (편의점은 우연히 저장)",
        listOf("찰스H" to "술집", "르챔버" to "술집", "앨리스 청담" to "술집", "만선호프" to "술집", "GS25 성수역점" to "기타"),
        single = false,
        fits = BAR,
    ),
    LiveUser(
        "경계: 프랜차이즈 카페만 저장", "카페에서 커피 마시며 시간을 보내는 사람",
        listOf("스타벅스 성수역점" to "카페", "스타벅스 강남R점" to "카페", "투썸플레이스 홍대역점" to "카페"),
        single = false,
    ) { c -> has(c, "카페") },
    LiveUser(
        "경계: 카카오에 없는 곳만 (직접 입력)", "빵집과 디저트 카페를 찾아다니는 사람",
        listOf("동네 빵집 (직접 입력)" to "디저트", "친구 추천 케이크집 (직접 입력)" to "디저트", "회사 앞 디저트 (직접 입력)" to "디저트", "골목 카페 (직접 입력)" to "카페"),
        single = false,
        resolve = false,
        fits = DESSERT,
    ),
)

private val SPOTS = listOf(
    "성수동" to Coords(37.5447, 127.0582),
    "을지로3가" to Coords(37.5662, 126.9910),
    "홍대입구" to Coords(37.5563, 126.9236),
    "안국·삼청" to Coords(37.5794, 126.9850),
    "석촌호수" to Coords(37.5096, 127.1027),
    "망원동" to Coords(37.5559, 126.9019),
    "이태원" to Coords(37.5345, 126.9946),
    "강남역" to Coords(37.4980, 127.0276),
    "노원 (주거지)" to Coords(37.6543, 127.0568),
    "목동 (주거지)" to Coords(37.5265, 126.8750),
    "신림 (주거지)" to Coords(37.4842, 126.9297),
    "부산 서면" to Coords(35.1579, 129.0597),
    "대전 둔산" to Coords(36.3510, 127.3780),
)

/** Same Kakao answers for both methods: each distinct request is made once. */
private class MemoKakao(private val inner: KakaoApi) : KakaoApi {
    private val kw = HashMap<Map<String, String>, List<KakaoDoc>>()
    private val cat = HashMap<Map<String, String>, List<KakaoDoc>>()
    override suspend fun keyword(params: Map<String, String>) = kw.getOrPut(params) { inner.keyword(params) }
    override suspend fun category(params: Map<String, String>) = cat.getOrPut(params) { inner.category(params) }
    override suspend fun address(query: String) = inner.address(query)
}

/**
 * Gemini answers kept on disk (app/build/sim-cache, gone with `clean`), so a rerun with the same
 * inputs sends nothing: a text is embedded once, a judging prompt asked once.
 */
private class DiskCache(dir: String) {
    private val root = File(dir.ifEmpty { "build/sim-cache" }).apply { mkdirs() }
    private fun file(kind: String, key: String): File {
        val h = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return File(root, "$kind-$h")
    }
    fun get(kind: String, key: String): ByteArray? = file(kind, key).takeIf { it.isFile }?.readBytes()
    fun put(kind: String, key: String, value: ByteArray) = file(kind, key).writeBytes(value)
}

private fun FloatArray.toBytes(): ByteArray = ByteBuffer.allocate(4 * size).also { b -> forEach { b.putFloat(it) } }.array()
private fun ByteArray.toFloats(): FloatArray = ByteBuffer.wrap(this).let { b -> FloatArray(size / 4) { b.getFloat() } }

/** One for the whole run (the same saves and candidates come up in every spot), backed by [DiskCache]. */
private class MemoEmbedder(private val gemini: GeminiClient, private val cache: DiskCache) : Embedder {
    private val memo = HashMap<String, FloatArray>()
    /** Texts actually sent to Gemini in this run. */
    var sent = 0
        private set
    override suspend fun embed(texts: List<String>): List<FloatArray> {
        val unique = texts.distinct()
        for (t in unique) if (t !in memo) cache.get("embed", "$GEMINI_EMBED_MODEL\u0000$t")?.let { memo[t] = it.toFloats() }
        val missing = unique.filter { it !in memo }
        if (missing.isNotEmpty()) {
            sent += missing.size
            missing.zip(gemini.embed(missing)).forEach { (t, v) ->
                memo[t] = v
                cache.put("embed", "$GEMINI_EMBED_MODEL\u0000$t", v.toBytes())
            }
        }
        return texts.map { memo.getValue(it) }
    }
}

private enum class Method(val label: String) { CATEGORY("카카오 분류 단계 (앱)"), FLOOR("분류 단계 + 최소 유사도 0.7 (시험)"), EMBED("Gemini 임베딩 (이전 앱)") }

private class Run(val method: Method, val user: LiveUser, val spot: String, val at: Coords, val pool: List<KakaoDoc>, val shown: List<Suggestion>, val ms: Long, val tastes: List<String>) {
    /** Every one of the user's tastes (at most [MAX_TASTES]) has a place among the suggestions. */
    val allTastes get() = tastes.all { t -> shown.any { tasteFamily(it.path) == t } }
    val byId = pool.associateBy { it.id }
    fun ruleFits(s: Suggestion) = user.fits(byId[s.kakaoId]?.category_name ?: s.path)
    val ruleHits get() = shown.count(::ruleFits)
    val poolFits get() = pool.count { user.fits(it.category_name) }
    val nearest3 get() = pool.sortedBy { distanceMeters(at, Coords(it.y.toDouble(), it.x.toDouble())) }.take(3)
}

/**
 * Places a person judged by hand (docs/recommend/taste-human.tsv): (spot, user label, place name) → "O", "△" or "X".
 * A fixed answer sheet, so a change is scored the same way every run (the blind judge flips about 12%).
 */
private fun humanLabels(): Map<Triple<String, String, String>, String> {
    val f = File(System.getProperty("taste.human").orEmpty())
    if (!f.isFile) return emptyMap()
    return f.readLines().drop(1).mapNotNull { line ->
        val c = line.split("\t")
        if (c.size < 5) null else Triple(c[0], c[1], c[2]) to c[4]
    }.toMap()
}

/**
 * What the blind judge sees of a place: Kakao's path, and for a park the city park table's area when it
 * has a row. From the name alone a judge took a 128,000㎡ 근린공원 for a corner spot and a tiny theme
 * park for a walk; a person nearby would know the size.
 */
private fun judgeLabel(s: Suggestion): String {
    if ("공원" !in s.path) return s.path
    val row = ParkTable.match(s.name, Coords(s.latitude, s.longitude)) ?: return s.path
    return "${s.path}, 넓이 약 ${String.format(Locale.ROOT, "%,.0f", row.area)}㎡"
}

/** A model picking, blind, which places suit a user. Measurement only; the app never calls it. */
private abstract class BlindJudge(val model: String, private val cache: DiskCache) {
    protected val json = Json { ignoreUnknownKeys = true }

    /** Prompts actually sent in this run (the rest came from [cache]). */
    @Volatile var asked = 0
        private set

    /** The same prompt is answered from [cache]; a timeout or a server error gets [TRIES] tries in all. */
    fun pick(user: LiveUser, places: List<Pair<String, String>>): Set<Int> {
        val prompt = prompt(user, places)
        val answer = cache.get("judge", "$model\u0000$prompt")?.toString(Charsets.UTF_8)
            ?: retry { asked++; ask(prompt) }.also { cache.put("judge", "$model\u0000$prompt", it.toByteArray(Charsets.UTF_8)) }
        return numbers(answer).map { it - 1 }.filter { it in places.indices }.toSet()
    }

    private fun <T> retry(f: () -> T): T {
        var last: Exception? = null
        repeat(TRIES) { i ->
            try {
                return f()
            } catch (e: NoAnswerYet) {
                throw e
            } catch (e: Exception) {
                last = e
                Thread.sleep(2_000L * (i + 1))
            }
        }
        throw last!!
    }

    /** The answer text, which holds a JSON array of 1-based numbers. */
    protected abstract fun ask(prompt: String): String

    companion object {
        const val TRIES = 4

        /** The last `[1, 3]`-style array in the answer: models that think out loud put it at the end. */
        fun numbers(answer: String): List<Int> =
            Regex("""\[\s*(\d+(\s*,\s*\d+)*)?\s*]""").findAll(answer).lastOrNull()?.value
                ?.removeSurrounding("[", "]")?.split(",")?.mapNotNull { it.trim().toIntOrNull() }.orEmpty()

        fun prompt(user: LiveUser, places: List<Pair<String, String>>): String =
            buildString {
                appendLine("어떤 사람에게 근처 장소를 추천하려고 해요. 이 사람에게 맞는 장소의 번호만 고르세요.")
                appendLine("이 사람: ${user.about}")
                appendLine("이 사람이 저장해 둔 곳: ${user.saves.joinToString(", ") { it.first }}")
                appendLine("후보:")
                places.forEachIndexed { i, (name, cat) -> appendLine("${i + 1}. $name ($cat)") }
                appendLine("이 사람이 가 보고 싶어 할 만한 곳이면 고르고, 취향과 거리가 멀면 고르지 마세요. 번호 배열만 JSON으로 답하세요.")
            }
    }
}

/** Gemini as the judge, answering with a schema-checked JSON array. */
private class GeminiJudge(private val key: String, model: String, private val http: OkHttpClient, cache: DiskCache) : BlindJudge(model, cache) {
    override fun ask(prompt: String): String {
        val body = buildJsonObject {
            putJsonArray("contents") { add(buildJsonObject { put("role", "user"); putJsonArray("parts") { add(buildJsonObject { put("text", prompt) }) } }) }
            putJsonObject("generationConfig") {
                put("temperature", 0)
                put("responseMimeType", "application/json")
                putJsonObject("responseSchema") { put("type", "ARRAY"); putJsonObject("items") { put("type", "INTEGER") } }
            }
        }
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            check(res.isSuccessful) { "판정 요청 실패 (${res.code}): ${raw.take(200)}" }
            return json.parseToJsonElement(raw).jsonObject["candidates"]!!.jsonArray[0].jsonObject["content"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        }
    }
}

/**
 * An open model on NVIDIA's free API (build.nvidia.com, OpenAI-style chat) as the judge, so measuring needs no
 * Gemini quota. About 40 requests a minute and 20 to 60 seconds an answer, so several are asked at once.
 */
private class NvidiaJudge(
    private val key: String, model: String, private val http: OkHttpClient, cache: DiskCache,
    private val url: String = "https://integrate.api.nvidia.com/v1/chat/completions",
) : BlindJudge(model, cache) {
    override fun ask(prompt: String): String {
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("messages") { add(buildJsonObject { put("role", "user"); put("content", prompt) }) }
            put("temperature", 0)
            put("max_tokens", 4096)
        }
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            check(res.isSuccessful) { "판정 요청 실패 (${res.code}): ${raw.take(200)}" }
            val text = json.parseToJsonElement(raw).jsonObject["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
            check(Regex("""\[[\d\s,]*]""").containsMatchIn(text)) { "번호 배열이 없는 답: ${text.takeLast(200)}" }
            return text
        }
    }
}

/** A [FileJudge] question nobody has answered yet: not retried, left unjudged for this run. */
private class NoAnswerYet : Exception()

/** The agents that answered the files first (docs/recommend/taste-live-claude.md). */
private const val FILE_JUDGE_MODEL = "claude-fable-5-2"

/**
 * Answers written by hand or by agents (Claude sessions, no API key): each question the run needs is
 * written to `pending/<hash>.txt` under [dir], and an answer put in `answers/<hash>.txt` is read on the
 * next run. A question without an answer is left unjudged, so the first run only writes them out.
 */
private class FileJudge(model: String, private val dir: File, cache: DiskCache) : BlindJudge(model, cache) {
    override fun ask(prompt: String): String {
        val h = MessageDigest.getInstance("SHA-256").digest(prompt.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)
        File(dir, "answers/$h.txt").takeIf { it.isFile }?.readText(Charsets.UTF_8)?.let { a ->
            check(Regex("""\[[\d\s,]*]""").containsMatchIn(a)) { "번호 배열이 없는 답: answers/$h.txt" }
            File(dir, "pending/$h.txt").delete()
            return a
        }
        File(dir, "pending").mkdirs()
        File(dir, "pending/$h.txt").writeText(prompt, Charsets.UTF_8)
        throw NoAnswerYet()
    }
}

private fun pct(n: Int, d: Int) = if (d == 0) "-" else String.format(Locale.ROOT, "%.0f%%", 100.0 * n / d)
private fun pct(x: Double) = String.format(Locale.ROOT, "%.0f%%", 100.0 * x)
private fun f1(x: Double) = String.format(Locale.ROOT, "%.1f", x)

/** Mistral Large 4 answered every Korean test question with no error (2026-11-17, five free models tried). */
private const val NVIDIA_JUDGE_MODEL = "mistralai/mistral-large-4-1t-a52b"

/** Questions to NVIDIA at once: well under its ~40 a minute at 20 to 60 seconds an answer. */
private const val NVIDIA_PARALLEL = 5

class TasteLive {
    @Test
    fun live() = runBlocking {
        assumeTrue(System.getProperty("taste.live.run") == "true")
        val gKey = System.getProperty("taste.key").orEmpty()
        val kKey = System.getProperty("taste.kakao").orEmpty()
        // -PtasteLiveOffline: no Gemini at all (no embedding method, no Gemini judge), rule and human sheet only.
        val useGemini = System.getProperty("taste.live.gemini") != "false"
        // -PtasteJudge=nvidia: an open model on NVIDIA's free API judges instead of Gemini (works with -PtasteLiveOffline).
        val nvidia = System.getProperty("taste.judge") == "nvidia"
        // -PtasteJudge=file: questions go to files and agents answer them (see FileJudge), no API at all.
        val byFile = System.getProperty("taste.judge") == "file"
        // -PtasteJudge=baze -PtasteJudgeModel=<id>: any model on the school's BAZE gateway (BAZE_API_KEY), OpenAI-style chat.
        val baze = System.getProperty("taste.judge") == "baze"
        val bazeKey = System.getProperty("taste.baze.key").orEmpty()
        val bazeModel = System.getProperty("taste.baze.model").orEmpty().ifEmpty { "gemini-3.5-flash" }
        assumeTrue(!baze || bazeKey.isNotEmpty(), "BAZE 판정에는 BAZE_API_KEY가 있어야 해요.")
        val nKey = System.getProperty("taste.nvidia.key").orEmpty()
        assumeTrue(kKey.isNotEmpty() && (gKey.isNotEmpty() || !useGemini), "KAKAO_REST_KEY가 있어야 해요 (Gemini를 쓰면 GEMINI_API_KEY도).")
        assumeTrue(!nvidia || nKey.isNotEmpty(), "엔비디아 판정에는 NVIDIA_API_KEY가 있어야 해요.")
        val http = OkHttpClient.Builder().callTimeout(120, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()
        val raw = KakaoHttp(kKey, http)
        val gemini = GeminiClient(gKey, "unused", http, timeoutMs = 60_000)
        val cache = DiskCache(System.getProperty("sim.cache").orEmpty())
        // -PtasteFileModel=<name>: who answers the files (another chat model pasted by hand), in its own folder.
        val fileModel = System.getProperty("taste.file.model").orEmpty().ifEmpty { FILE_JUDGE_MODEL }
        val judge: BlindJudge? = when {
            byFile -> FileJudge(
                fileModel,
                File(System.getProperty("sim.cache").orEmpty().ifEmpty { "build/sim-cache" })
                    .resolveSibling(if (fileModel == FILE_JUDGE_MODEL) "sim-judge" else "sim-judge-$fileModel"), cache,
            )
            // The free endpoint queues: an answer can take minutes, so its own, longer timeout.
            nvidia -> NvidiaJudge(
                nKey, System.getProperty("taste.nvidia.model").orEmpty().ifEmpty { NVIDIA_JUDGE_MODEL },
                http.newBuilder().callTimeout(300, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).build(), cache,
            )
            baze -> NvidiaJudge(
                bazeKey, bazeModel, http.newBuilder().callTimeout(300, TimeUnit.SECONDS).readTimeout(300, TimeUnit.SECONDS).build(), cache,
                url = "https://api.baze.co/v1/gateway/chat/completions",
            )
            useGemini -> GeminiJudge(gKey, System.getProperty("taste.judge.model").orEmpty().ifEmpty { "gemini-3.5-flash" }, http, cache)
            else -> null
        }
        val embedder = MemoEmbedder(gemini, cache)
        val methods = if (useGemini) Method.entries else Method.entries - Method.EMBED

        // Saved places found on Kakao as the app does when saving: real ids, coordinates and category paths.
        val savesOf = USERS.associateWith { user ->
            user.saves.mapIndexed { i, (name, cat) ->
                val d = if (user.resolve) raw.keyword(mapOf("query" to name, "size" to "1")).firstOrNull() else null
                val p = Place("p$i", name, d?.road_address_name.orEmpty(), cat, "", null, d?.y?.toDouble() ?: 0.0, d?.x?.toDouble() ?: 0.0, 200, null, kakaoId = d?.id, createdAt = 0)
                TasteSave(p, d?.category_name ?: cat)
            }
        }

        val runs = mutableListOf<Run>()
        for ((spot, at) in SPOTS) {
            val kakao = MemoKakao(raw)
            for (user in USERS) for (m in methods) {
                val saves = savesOf.getValue(user)
                val scorer: TasteScorer = if (m == Method.EMBED) EmbeddingScorer(embedder) else CategoryScorer
                tasteCandidates(at, tasteSaves(saves), kakao) // Kakao answers cached first, so the time below is the method's own
                val t0 = System.nanoTime()
                val shown = suggestNearby(at, saves, kakao, scorer, minSimilarity = if (m == Method.FLOOR) 0.7 else 0.0)
                val ms = (System.nanoTime() - t0) / 1_000_000
                val tastes = tasteGroups(tasteSaves(saves)).take(MAX_TASTES).map { it.family }
                runs += Run(m, user, spot, at, tasteCandidates(at, tasteSaves(saves), kakao), shown, ms, tastes)
            }
        }

        // Blind judging: per user and spot, both methods' suggestions shuffled together, no labels.
        val judged = HashMap<Pair<Run, String>, Boolean>()
        val rnd = Random(7)
        // Shuffled in a fixed order first, so the prompts (and the cache) do not depend on how the asking is spread.
        val asks = if (judge == null) emptyList() else SPOTS.flatMap { (spot, _) ->
            USERS.mapNotNull { user ->
                val both = runs.filter { it.spot == spot && it.user === user }
                val places = both.flatMap { it.shown }.distinctBy { it.kakaoId }.shuffled(rnd)
                if (places.isEmpty()) null else Triple(user, both, places)
            }
        }
        val pool = Executors.newFixedThreadPool(if (judge is NvidiaJudge) NVIDIA_PARALLEL else 1)
        val t0 = System.nanoTime()
        // A question that still fails after its tries is left unjudged (counted below), not the whole run lost.
        val picks = asks.map { (user, _, places) -> pool.submit<Set<Int>?> { runCatching { judge!!.pick(user, places.map { it.name to judgeLabel(it) }) }.getOrNull() } }
        var unjudged = 0
        asks.zip(picks).forEachIndexed { i, (a, f) ->
            val (_, both, places) = a
            val picked = f.get() ?: run { unjudged++; null } ?: return@forEachIndexed
            for (r in both) for (s in r.shown) judged[r to s.kakaoId] = places.indexOfFirst { it.kakaoId == s.kakaoId } in picked
            if ((i + 1) % 10 == 0) println("판정 ${i + 1}/${asks.size} (${(System.nanoTime() - t0) / 1_000_000_000}초)")
        }
        pool.shutdown()
        if (unjudged > 0) println("판정 못 한 질문: $unjudged/${asks.size}개 (다시 돌리면 그것만 물어요)")

        // -PtasteTeamOut=<file>: the app's 3 (with the blind judge's verdict) and the nearest 3 per user and spot, for the teammate test page.
        System.getProperty("taste.team.out").orEmpty().takeIf { it.isNotEmpty() }?.let { path ->
            val doc = buildJsonObject {
                putJsonArray("runs") {
                    for (r in runs.filter { it.method == Method.CATEGORY && it.shown.isNotEmpty() }) add(buildJsonObject {
                        put("spot", r.spot); put("user", r.user.label); put("about", r.user.about)
                        putJsonArray("saves") { r.user.saves.forEach { (n, c) -> add(buildJsonObject { put("name", n); put("kind", c) }) } }
                        putJsonArray("app") {
                            r.shown.forEach { s -> add(buildJsonObject {
                                put("id", s.kakaoId); put("name", s.name); put("path", judgeLabel(s)); put("url", s.placeUrl.orEmpty())
                                put("m", distanceMeters(r.at, Coords(s.latitude, s.longitude)).toInt())
                                judged[r to s.kakaoId]?.let { put("ai", it) }
                            }) }
                        }
                        putJsonArray("near") {
                            r.nearest3.forEach { d -> add(buildJsonObject {
                                put("id", d.id); put("name", d.place_name); put("path", d.category_name); put("url", d.place_url)
                                put("m", distanceMeters(r.at, Coords(d.y.toDouble(), d.x.toDouble())).toInt())
                            }) }
                        }
                    })
                }
            }
            File(path).writeText(doc.toString())
            println("팀원 테스트 데이터: $path")
        }


        if (judge == null) {
            println(offlineReport(runs)) // never written over docs/recommend/taste-live.md: it has no blind judge
            return@runBlocking
        }
        val report = report(runs, judged, judge.model)
        println(report)
        println("보낸 것: 임베딩 ${embedder.sent}개 문장(Gemini), 판정 ${judge.asked}번(${judge.model}) (나머지는 캐시)")
        // An NVIDIA-judged report goes next to the Gemini one instead of over it.
        val out = System.getProperty("taste.live.out").let { when {
            nvidia -> it.replace("taste-live.md", "taste-live-nvidia.md")
            baze -> it.replace("taste-live.md", "taste-live-baze-$bazeModel.md")
            byFile -> it.replace("taste-live.md", if (fileModel == FILE_JUDGE_MODEL) "taste-live-claude.md" else "taste-live-$fileModel.md")
            else -> it
        } }
        if (System.getProperty("taste.live.write") == "true") File(out).writeText(report)
    }

    /** The report without Gemini: category rule, human answer sheet, and what kinds each taste got. */
    private fun offlineReport(runs: List<Run>): String = buildString {
        val ms = Method.entries.filter { m -> runs.any { it.method == m } }
        val sums = ms.map { m -> Summary(runs.filter { it.method == m }, emptyMap()) }
        fun row(label: String, f: (Summary) -> String) = appendLine("| $label | ${sums.joinToString(" | ") { f(it) }} |")
        appendLine("## 취향 추천 실측, Gemini 없이 (${LocalDate.now()})")
        appendLine()
        appendLine("블라인드 판정과 Gemini 임베딩 방식은 뺐어요. 분류 규칙과 사람 판정 정답표로만 봐요.")
        appendLine()
        appendLine("| 지표 | ${ms.joinToString(" | ") { it.label }} |")
        appendLine("|---|${ms.joinToString("") { "---:|" }}")
        row("취향 적중률: 분류 규칙") { "${pct(it.rule, it.shown)} (${it.rule}/${it.shown})" }
        if (sums[0].human.isNotEmpty()) row("사람 판정 정답표: 괜찮아요 / 애매·아니에요 / 표에 없음") { "${it.humanOk} / ${it.humanNot} / ${it.humanNone}곳" }
        row("추천이 하나도 없던 경우") { "${it.empty}/${it.n}번" }
        row("취향이 여럿인 사용자: 취향마다 하나 이상 나온 경우") { "${it.covered}/${it.multi.size}번" }
        row("추천 3곳의 종류 수 (평균)") { f1(it.kinds) }
        appendLine()
        appendLine("### 취향마다 뜬 종류 (카카오 분류 단계, 앱)")
        appendLine()
        for (u in USERS) {
            val kinds = runs.filter { it.method == Method.CATEGORY && it.user === u }.flatMap { r -> r.shown.map { it.category } }
                .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            appendLine("- ${u.label}: ${kinds.joinToString(", ") { "${it.key} ${it.value}" }.ifEmpty { "(없음)" }}")
        }
        // Parks each walker got, with the city park table's row (kind, area) when it has one.
        val human = humanLabels()
        appendLine()
        appendLine("### 산책·공원 취향이 받은 공원 (공원 표: 종류·면적)")
        appendLine()
        appendLine("| 동네 | 추천 | 공원 표 | 사람 |")
        appendLine("|---|---|---|---|")
        for (r in runs.filter { it.method == Method.CATEGORY && "공원" in it.user.label }) {
            for (s in r.shown) {
                val row = ParkTable.match(s.name, Coords(s.latitude, s.longitude))
                val info = row?.let { "${it.name}: ${it.kind} ${String.format(Locale.ROOT, "%,.0f", it.area)}㎡${if (it.isSmall()) " (작음)" else ""}" } ?: "없음"
                appendLine("| ${r.spot} | ${s.name} (${s.category}) | $info | ${human[Triple(r.spot, r.user.label, s.name)] ?: "-"} |")
            }
        }
    }

    private class Summary(val rs: List<Run>, judged: Map<Pair<Run, String>, Boolean>) {
        val n = rs.size
        val shown = rs.sumOf { it.shown.size }
        val rule = rs.sumOf { it.ruleHits }
        val blind = rs.sumOf { r -> r.shown.count { judged[r to it.kakaoId] == true } }
        val agree = rs.sumOf { r -> r.shown.count { judged[r to it.kakaoId] == r.ruleFits(it) } }

        /** Shown places the blind judge answered for: a question that failed is left out, not counted as a miss. */
        val judgedShown = rs.sumOf { r -> r.shown.count { (r to it.kakaoId) in judged } }
        val nearRule = rs.sumOf { r -> r.nearest3.count { r.user.fits(it.category_name) } }
        val nearShown = rs.sumOf { it.nearest3.size }
        val randomExp = rs.filter { it.pool.isNotEmpty() }.map { it.poolFits.toDouble() / it.pool.size }.average()
        val missed = rs.count { it.poolFits > 0 && it.ruleHits == 0 }
        val withFit = rs.count { it.poolFits > 0 }
        val empty = rs.count { it.shown.isEmpty() }
        val overlap: Double = run {
            val single = USERS.filter { it.single }.toSet()
            SPOTS.flatMap { (spot, _) ->
                val sets = rs.filter { it.spot == spot && it.user in single }.map { r -> r.shown.map { it.kakaoId }.toSet() }
                sets.indices.flatMap { i -> (i + 1 until sets.size).map { j -> sets[i] to sets[j] } }
                    .filter { (a, b) -> a.isNotEmpty() || b.isNotEmpty() }
                    .map { (a, b) -> (a intersect b).size.toDouble() / (a union b).size }
            }.average()
        }
        val human = humanLabels()
        private fun label(r: Run, s: Suggestion) = human[Triple(r.spot, r.user.label, s.name)]
        val humanOk = rs.sumOf { r -> r.shown.count { label(r, it) == "O" } }
        val humanNot = rs.sumOf { r -> r.shown.count { label(r, it).let { l -> l != null && l != "O" } } }
        val humanNone = shown - humanOk - humanNot
        val ms = rs.map { it.ms }.sorted()
        val multi = rs.filter { it.tastes.size >= 2 }
        val covered = multi.count { it.allTastes }
        val kinds = rs.filter { it.shown.isNotEmpty() }.map { r -> r.shown.map { it.category }.toSet().size.toDouble() }.average()
    }

    private fun report(runs: List<Run>, judged: Map<Pair<Run, String>, Boolean>, judgeModel: String): String = buildString {
        // Without Gemini the embedding method does not run; its column is left out.
        val methods = Method.entries.filter { m -> runs.any { it.method == m } }
        val sums = methods.map { m -> Summary(runs.filter { it.method == m }, judged) }
        val c = sums[0]
        fun row(label: String, f: (Summary) -> String) = appendLine("| $label | ${sums.joinToString(" | ") { f(it) }} |")

        appendLine("## 취향 추천 실측 (실제 카카오)")
        appendLine()
        appendLine("측정일 ${LocalDate.now()}. 앱과 같은 코드(`core/TasteNearby.kt`의 `suggestNearby`)로 가상 사용자 ${USERS.size}명 × 동네 ${SPOTS.size}곳 = ${c.n}번 추천하고, 방식마다 같은 후보로 비교했어요(`sim/TasteLive.kt`).")
        appendLine()
        appendLine("- **카카오 분류 단계 (앱)**: 카카오 분류(\"음식점 > 카페 > 테마카페 > 디저트카페\")를 위에서부터 몇 단계 공유하는지로 비슷함을 재요. 폰 안에서 계산하고 AI를 부르지 않아요(`core/TasteCategory.kt`).")
        appendLine("- **분류 단계 + 최소 유사도 0.7**: 같은 부모만 공유하는 곳(미술관 좋아하는 사람에게 공연장)은 점수가 0.67이라 빠져요. 맞는 곳이 없으면 아무것도 안 보여 줘요.")
        if (Method.EMBED in methods) appendLine("- **Gemini 임베딩 (이전 앱)**: \"이름 | 분류\"를 Gemini 임베딩으로 바꿔 비교해요.")
        appendLine("- 모두 같은 순서로 골라요. 저장한 프랜차이즈 지점은 취향에서 빼고(남은 곳이 3곳 미만이면 추천 없음), 저장한 곳을 카카오 분류 두 번째 칸으로 취향마다 묶어요(카페와 베이커리는 한 취향, 1곳뿐인 취향은 빼요). 취향마다 그 취향의 저장 장소 중 가장 비슷한 3곳의 평균으로 점수를 매기고, 다른 후보보다 0.5 표준편차 이상 튀는 곳만 남겨요. 3곳은 취향 수에 따라 3 / 2+1 / 1+1+1로 나누고, 점수가 같으면 분류가 더 구체적인 곳, 그다음 가까운 곳이에요(`core/TasteGroups.kt`). 후보는 같아요(분류마다 가까운 15곳 + 저장한 종류로 키워드 검색).")
        appendLine()
        appendLine("판정은 두 가지예요. 어느 쪽도 재는 방식 자체가 아니에요.")
        appendLine("- **블라인드 판정**: `$judgeModel`에게 사용자 설명, 저장한 곳, ${methods.size}가지 방식의 추천을 섞어 이름표 없이 보여 주고 맞는 곳을 고르게 했어요. 측정할 때만 쓰고 앱에는 없어요.")
        appendLine("- **분류 규칙**: 취향마다 미리 정한 카카오 분류 규칙(아래). 분류 단계 방식과 같은 글자를 보니 그쪽에 유리해서, 이것만 믿지 않아요.")
        appendLine()
        appendLine("### 한눈에")
        appendLine()
        appendLine("| 지표 | ${methods.joinToString(" | ") { if (it == Method.CATEGORY) "**${it.label}**" else it.label }} |")
        appendLine("|---|${methods.joinToString("") { "---:|" }}")
        row("취향 적중률: 블라인드 판정") { "${pct(it.blind, it.judgedShown)} (${it.blind}/${it.judgedShown})" }
        row("취향 적중률: 분류 규칙") { "${pct(it.rule, it.shown)} (${it.rule}/${it.shown})" }
        if (c.human.isNotEmpty()) row("사람 판정 정답표: 괜찮아요 / 애매·아니에요 / 표에 없음") { "${it.humanOk} / ${it.humanNot} / ${it.humanNone}곳" }
        row("비교: 가까운 순 3곳 / 무작위 3곳 (분류 규칙)") { "${pct(it.nearRule, it.nearShown)} / ${pct(it.randomExp)}" }
        row("맞는 후보가 있었는데 하나도 못 보여 준 경우") { "${it.missed}/${it.withFit}번" }
        row("추천이 하나도 없던 경우") { "${it.empty}/${it.n}번" }
        row("추천 3곳의 종류 수 (평균)") { f1(it.kinds) }
        row("취향이 여럿인 사용자: 취향마다 하나 이상 나온 경우") { "${it.covered}/${it.multi.size}번" }
        row("같은 동네, 다른 취향끼리 추천 겹침 (평균 Jaccard)") { pct(it.overlap) }
        row("점수 매기는 시간 (보통 / 최대, 카카오 요청 제외)") { "${it.ms[it.n / 2]} / ${it.ms.last()}ms" }
        row("AI 호출 (앱에서, 추천 한 번에)") { if (it.rs.first().method == Method.EMBED) "1번 (임베딩)" else "**0번**" }
        appendLine()
        val all = sums.sumOf { it.judgedShown }
        val agree = sums.sumOf { it.agree }
        appendLine("두 판정이 같은 답을 낸 비율: ${pct(agree, all)} (${agree}/${all}곳). 시간은 PC 기준이고, 임베딩 쪽은 Gemini 왕복이 들어가요.")
        appendLine()
        appendLine("### 취향별 (블라인드 판정 / 분류 규칙)")
        appendLine()
        appendLine("| 취향 | ${methods.joinToString(" | ") { it.label }} |")
        appendLine("|---|${methods.joinToString("") { "---:|" }}")
        for (u in USERS) {
            val cells = methods.map { m -> Summary(runs.filter { it.method == m && it.user === u }, judged) }
            appendLine("| ${u.label} | ${cells.joinToString(" | ") { "${pct(it.blind, it.judgedShown)} / ${pct(it.rule, it.shown)}" }} |")
        }
        appendLine()
        appendLine("### 동네별 (블라인드 판정, 카카오 분류 단계)")
        appendLine()
        appendLine("| 동네 | 적중률 | 점수 매기는 시간 (최대) |")
        appendLine("|---|---:|---:|")
        for ((spot, _) in SPOTS) {
            val ss = Summary(runs.filter { it.method == Method.CATEGORY && it.spot == spot }, judged)
            appendLine("| $spot | ${pct(ss.blind, ss.judgedShown)} (${ss.blind}/${ss.judgedShown}) | ${ss.ms.last()}ms |")
        }
        appendLine()
        val fails = runs.filter { it.method == Method.CATEGORY && it.shown.count { s -> judged[it to s.kakaoId] == true } <= 1 }
        appendLine("### 실패 목록: 3곳 중 1곳 이하만 맞은 경우 (${fails.size}/${runs.count { it.method == Method.CATEGORY }}번)")
        appendLine()
        appendLine("| 동네 | 사용자 | 추천 (블라인드 / 규칙) | 후보 중 규칙상 맞는 곳 |")
        appendLine("|---|---|---|---:|")
        for (r in fails) {
            val list = r.shown.joinToString(", ") { s -> "${if (judged[r to s.kakaoId] == true) "O" else "X"}/${if (r.ruleFits(s)) "O" else "X"} ${s.name} (${s.category})" }.ifEmpty { "(없음)" }
            appendLine("| ${r.spot} | ${r.user.label} | $list | ${r.poolFits}/${r.pool.size} |")
        }
        appendLine()
        appendLine("### 실제로 뜬 추천 (카카오 분류 단계, 앱)")
        appendLine()
        appendLine("앞의 표시는 블라인드 판정 / 분류 규칙이에요. O = 맞음, X = 아님. 괄호는 카카오 분류의 마지막 칸이에요.")
        for ((spot, _) in SPOTS) {
            appendLine()
            appendLine("**$spot**")
            appendLine()
            appendLine("| 취향 | 추천 |")
            appendLine("|---|---|")
            for (r in runs.filter { it.method == Method.CATEGORY && it.spot == spot }) {
                val list = r.shown.joinToString(", ") { s ->
                    val b = if (judged[r to s.kakaoId] == true) "O" else "X"
                    val rl = if (r.ruleFits(s)) "O" else "X"
                    "$b/$rl ${s.name} (${s.category})"
                }.ifEmpty { "(없음)" }
                appendLine("| ${r.user.label} | $list |")
            }
        }
        appendLine()
        appendLine("### 판정 규칙과 한계")
        appendLine()
        appendLine("- 분류 규칙: 디저트 = 분류에 베이커리·디저트·제과·도넛·케이크·아이스크림·떡,한과. 전시 = 미술관·갤러리·전시관·박물관·화랑·기념관. 국밥·노포 = 한식. 술집 = 술집. 산책 = 공원·하천·호수·도보여행·둘레길·숲. 섞인 취향 = 디저트 또는 술집.")
        appendLine("- 블라인드 판정에는 공원마다 공원 표의 넓이를 같이 보여 줘요(표에 없는 공원은 이름과 분류만). 이름만으로는 큰 근린공원을 작은 쉼터로 보는 일이 많았어요.")
        appendLine("- 블라인드 판정도 AI라 틀릴 수 있어요. 분류 규칙과 얼마나 같은 답을 냈는지 위에 적었어요. 사람이 일부를 직접 보고 맞춰 보는 확인이 더 필요해요.")
        appendLine("- 동네에 그 취향의 가게가 실제로 없으면 후보에도 없어요. 이때도 상대 점수로 고르기 때문에 취향과 먼 곳이 뜰 수 있어요.")
        appendLine("- 가상 사용자예요. 실제로 마음에 들어 했는지는 사용자 테스트로 따로 봐야 해요.")
    }
}

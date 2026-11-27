package com.capstone.snapspot.net

import com.capstone.snapspot.core.isDate
import com.capstone.snapspot.core.model.Extracted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.intOrNull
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
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

private const val PROMPT = """너는 스마트폰 스크린샷에서 "나중에 가 보고 싶은 장소"나 "프랜차이즈 쿠폰"을 뽑아내는 도우미야.
이미지(인스타그램 게시물, 지도 앱, 블로그, 팝업스토어·전시 포스터, 기프티콘·모바일 쿠폰 등)를 보고 아래 JSON만 출력해.
- kind: 여러 지점이 있는 브랜드(스타벅스, 올리브영, 메가커피 등)의 쿠폰·기프티콘·교환권이면 "coupon", 그 밖에는 "place"
- brand: coupon일 때 브랜드 이름만 (예: "스타벅스", "올리브영"). 지점명은 빼. place면 빈 문자열
- benefit: coupon일 때 받을 수 있는 것 (예: "아메리카노 Tall", "5,000원 할인"). place면 빈 문자열
- isPlace: 특정 오프라인 장소(가게, 카페, 식당, 전시, 팝업, 관광지 등)가 보이면 true
- name: 가게/장소 이름 (지점명 포함, 모르면 빈 문자열)
- address: 이미지에 보이는 주소나 위치 단서 (예: "서울 성동구 연무장길 12", "성수동"). 없으면 빈 문자열
- category: 카페, 식당, 술집, 디저트, 전시, 팝업, 쇼핑, 관광, 기타 중 하나
- note: 사용자가 왜 저장했을지 한 문장 (예: "소금빵 맛집", "10월까지 하는 사진전")
- endDate: 운영 종료일이나 쿠폰 유효기간 마지막 날이 보이면 YYYY-MM-DD, 아니면 null
추측으로 주소를 지어내지 마."""

/** Sent before text-only input, so Gemini knows there is no image and why some parts read "[전화번호]". */
private const val TEXT_INTRO = "이미지 대신, 휴대폰이 스크린샷에서 읽은 글자만 보낼게. 개인정보는 [전화번호]처럼 가려 뒀어.\n---\n"

private val SCHEMA = buildJsonObject {
    put("type", "OBJECT")
    putJsonObject("properties") {
        putJsonObject("kind") { put("type", "STRING"); putJsonArray("enum") { add("place"); add("coupon") } }
        for (f in listOf("brand", "benefit", "name", "address", "category", "note")) putJsonObject(f) { put("type", "STRING") }
        putJsonObject("isPlace") { put("type", "BOOLEAN") }
        putJsonObject("endDate") { put("type", "STRING"); put("nullable", true) }
    }
    putJsonArray("required") {
        for (f in listOf("kind", "brand", "benefit", "isPlace", "name", "address", "category", "note")) add(f)
    }
}

/** Gemini's JSON text → [Extracted], with every field defaulted and cleaned. */
fun parseExtracted(text: String): Extracted {
    val o = json.parseToJsonElement(text).jsonObject
    fun str(k: String) = o[k]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.trim().orEmpty()
    val endDate = str("endDate").takeIf { isDate(it) }
    return Extracted(
        kind = if (str("kind") == "coupon") "coupon" else "place",
        brand = str("brand"),
        benefit = str("benefit"),
        isPlace = o["isPlace"]?.let { runCatching { it.jsonPrimitive.booleanOrNull }.getOrNull() } ?: false,
        name = str("name"),
        address = str("address"),
        category = str("category").ifEmpty { "기타" },
        note = str("note"),
        endDate = endDate,
    )
}

/** Gemini answered with an error status. */
/** `data[i].embedding` of an OpenAI-style embeddings answer, put back in input order by `index`. */
internal fun parseOpenAiEmbeddings(raw: String): List<FloatArray> =
    Json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray.orEmpty()
        .map { it.jsonObject }
        .sortedBy { it["index"]?.jsonPrimitive?.intOrNull ?: 0 }
        .map { o -> o["embedding"]?.jsonArray.orEmpty().let { v -> FloatArray(v.size) { v[it].jsonPrimitive.float } } }

class GeminiHttpException(val code: Int, body: String) : Exception("Gemini 요청 실패 ($code): ${body.take(200)}")

/** Bounds each attempt, including waiting for slow response headers. */
const val GEMINI_TIMEOUT_MS = 30_000L

/** Embedding model for taste (core/Taste.kt); compared in docs/recommend/taste.md. */
const val GEMINI_EMBED_MODEL = "gemini-embedding-2"

/** The API takes at most 100 texts per batchEmbedContents call. */
const val EMBED_BATCH = 100

/** Worth one more try: a timeout or dropped connection, rate limiting, or a server error. Not when offline. */
fun isRetryable(e: Throwable): Boolean = when (e) {
    is UnknownHostException, is ConnectException -> false
    is IOException -> true
    is GeminiHttpException -> e.code == 429 || e.code >= 500
    else -> false
}

/** Reads a screenshot with Gemini (structured JSON output). A slow or failed try is tried once more. */
class GeminiClient(
    private val key: String,
    private val model: String,
    client: OkHttpClient,
    private val base: String = "https://generativelanguage.googleapis.com/v1beta",
    timeoutMs: Long = GEMINI_TIMEOUT_MS,
    private val retryDelayMs: Long = 1_000,
    private val embedModel: String = GEMINI_EMBED_MODEL,
    /** An OpenAI-style embeddings endpoint (the BAZE gateway has no native batchEmbedContents); empty = native. */
    private val embedUrl: String = "",
) {
    private val client = client.newBuilder()
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    /**
     * One embedding vector per text, in order (core/Taste.kt). Sent in batches of
     * [EMBED_BATCH]; a slow or failed batch is tried once more.
     */
    suspend fun embed(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        checkKey()
        return texts.chunked(EMBED_BATCH).flatMap { batch -> withRetry { embedBatch(batch) } }
    }

    private suspend fun embedBatch(texts: List<String>): List<FloatArray> {
        if (embedUrl.isNotEmpty()) return embedBatchOpenAi(texts)
        val body = buildJsonObject {
            putJsonArray("requests") {
                for (t in texts) add(
                    buildJsonObject {
                        put("model", "models/$embedModel")
                        putJsonObject("content") { putJsonArray("parts") { add(buildJsonObject { put("text", t) }) } }
                    },
                )
            }
        }
        val req = Request.Builder()
            .url("$base/models/$embedModel:batchEmbedContents")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val vectors = client.newCall(req).await().use { res ->
            val raw = withContext(Dispatchers.IO) { res.body?.string().orEmpty() }
            if (!res.isSuccessful) throw GeminiHttpException(res.code, raw)
            json.parseToJsonElement(raw).jsonObject["embeddings"]?.jsonArray?.map { e ->
                val values = e.jsonObject["values"]?.jsonArray.orEmpty()
                FloatArray(values.size) { values[it].jsonPrimitive.float }
            }.orEmpty()
        }
        check(vectors.size == texts.size) { "Gemini 임베딩 응답이 모자라요 (${vectors.size}/${texts.size})." }
        return vectors
    }

    /** The same vectors through an OpenAI-style `/embeddings` endpoint: `data[i].embedding`, ordered by `index`. */
    private suspend fun embedBatchOpenAi(texts: List<String>): List<FloatArray> {
        val body = buildJsonObject {
            put("model", embedModel)
            putJsonArray("input") { texts.forEach { add(it) } }
        }
        val req = Request.Builder()
            .url(embedUrl)
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val vectors = client.newCall(req).await().use { res ->
            val raw = withContext(Dispatchers.IO) { res.body?.string().orEmpty() }
            if (!res.isSuccessful) throw GeminiHttpException(res.code, raw)
            parseOpenAiEmbeddings(raw)
        }
        check(vectors.size == texts.size) { "임베딩 개수가 맞지 않아요 (${vectors.size}/${texts.size})." }
        return vectors
    }

    private fun checkKey() = check(key.isNotEmpty()) { "Gemini API 키가 없어요. local.properties의 GEMINI_API_KEY를 설정하세요." }

    private suspend fun <T> withRetry(block: suspend () -> T): T = try {
        block()
    } catch (e: Exception) {
        if (e is CancellationException || !isRetryable(e)) throw e
        delay(retryDelayMs)
        block()
    }

    /** Reads a (masked) screenshot image. */
    suspend fun extract(base64Jpeg: String): Extracted = generate(
        buildJsonObject { putJsonObject("inline_data") { put("mime_type", "image/jpeg"); put("data", base64Jpeg) } },
    )

    /** Reads only the text the phone recognized, with personal information already replaced by labels. */
    suspend fun extractText(redactedText: String): Extracted = generate(
        buildJsonObject { put("text", TEXT_INTRO + redactedText) },
    )

    private suspend fun generate(input: JsonObject): Extracted {
        checkKey()
        return withRetry { request(input) }
    }

    private suspend fun request(input: JsonObject): Extracted {
        val body = buildJsonObject {
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", PROMPT) })
                            add(input)
                        }
                    },
                )
            }
            putJsonObject("generationConfig") {
                put("temperature", 0)
                put("responseMimeType", "application/json")
                put("responseSchema", SCHEMA)
            }
        }
        val req = Request.Builder()
            .url("$base/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val text = client.newCall(req).await().use { res ->
            val raw = withContext(Dispatchers.IO) { res.body?.string().orEmpty() }
            if (!res.isSuccessful) throw GeminiHttpException(res.code, raw)
            val root = json.parseToJsonElement(raw).jsonObject
            root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject?.get("parts")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("text")?.jsonPrimitive?.contentOrNull
        }
        check(!text.isNullOrBlank()) { "Gemini 응답이 비어 있어요." }
        return parseExtracted(text)
    }
}

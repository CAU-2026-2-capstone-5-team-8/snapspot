/**
 * Builds the kind table (app/src/main/resources/taste-kinds.tsv): how alike two Kakao kinds under
 * the same parent are ("음식점 > 한식": 곰탕 ~ 설렁탕 0.90, 곰탕 ~ 육류,고기 0.65), by Gemini
 * embeddings of the kind names. Run once on a PC; the app only reads the table, no AI call.
 *
 * Kakao publishes no list of its categories, so the kinds are collected from category and keyword
 * searches around many places in Korea.
 *
 *   ./gradlew :app:testDebugUnitTest -PtasteKinds                    # prints what it found
 *   ./gradlew :app:testDebugUnitTest -PtasteKinds -PtasteKindsWrite  # also writes the table
 */
package com.capstone.snapspot.sim

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.TASTE_CATEGORIES
import com.capstone.snapspot.core.categoryLevels
import com.capstone.snapspot.core.cosine
import com.capstone.snapspot.core.isFranchise
import com.capstone.snapspot.net.GeminiClient
import com.capstone.snapspot.net.KakaoHttp
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Busy and quiet places across Korea, so both trendy and everyday kinds show up. */
private val KIND_SPOTS = listOf(
    Coords(37.5447, 127.0582), Coords(37.5662, 126.9910), Coords(37.5563, 126.9236), Coords(37.5794, 126.9850),
    Coords(37.5096, 127.1027), Coords(37.5559, 126.9019), Coords(37.5345, 126.9946), Coords(37.4980, 127.0276),
    Coords(37.6543, 127.0568), Coords(37.5265, 126.8750), Coords(37.4842, 126.9297), Coords(35.1579, 129.0597),
    Coords(36.3510, 127.3780), Coords(37.5598, 126.9426), Coords(37.5404, 127.0696), Coords(37.5704, 126.9920),
    Coords(37.5219, 126.9245), Coords(37.5822, 127.0018), Coords(37.3595, 127.1054), Coords(37.6584, 126.7700),
    Coords(37.2636, 127.0286), Coords(37.4895, 126.7240), Coords(35.8714, 128.6014), Coords(35.1468, 126.9145),
    Coords(35.8150, 127.1530), Coords(37.7519, 128.8761), Coords(33.4996, 126.5312), Coords(35.1532, 129.1186),
)

/** Searched by name too: kinds the nearest 45 of a category group rarely reach. */
private val KIND_WORDS = listOf(
    "곰탕", "설렁탕", "국밥", "해장국", "순대국", "감자탕", "냉면", "칼국수", "막국수", "한정식", "백반", "삼계탕", "닭갈비", "족발",
    "갈비", "삼겹살", "찌개", "두부", "죽", "비빔밥", "초밥", "라멘", "우동", "돈까스", "이자카야", "파스타", "스테이크", "브런치",
    "피자", "햄버거", "타코", "쌀국수", "태국음식", "인도음식", "마라탕", "딤섬", "중국집", "베이글", "도넛", "케이크", "빙수",
    "아이스크림", "떡", "디저트", "베이커리", "와인바", "칵테일바", "위스키바", "포차", "호프", "전통주", "LP바", "갤러리", "미술관",
    "박물관", "전시관", "기념관", "공연장", "소극장", "영화관", "도서관", "서점", "공원", "수목원", "산책로", "한옥", "궁",
)

private const val KIND_PAGES = 3

class TasteKinds {
    @Test
    fun build() = runBlocking {
        assumeTrue(System.getProperty("taste.kinds.run") == "true", "-PtasteKinds 로 실행해요.")
        val gKey = System.getProperty("taste.key").orEmpty()
        val kKey = System.getProperty("taste.kakao").orEmpty()
        assumeTrue(gKey.isNotEmpty() && kKey.isNotEmpty(), "GEMINI_API_KEY와 KAKAO_REST_KEY가 있어야 해요.")
        val http = OkHttpClient.Builder().callTimeout(120, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()
        val kakao = KakaoHttp(kKey, http)
        val gemini = GeminiClient(gKey, "unused", http, timeoutMs = 60_000)

        val paths = HashSet<String>()
        // A brand is Kakao's last level for a chain ("… > 커피전문점 > 메가MGC커피"): most places under
        // it are named after it. A kind such as 곰탕 has a few places named "곰탕…" too, but not most.
        val docs = HashMap<String, com.capstone.snapspot.core.KakaoDoc>()
        fun seen(d: com.capstone.snapspot.core.KakaoDoc) {
            paths += d.category_name
            docs[d.id] = d
        }
        for (at in KIND_SPOTS) {
            val around = mapOf("x" to at.longitude.toString(), "y" to at.latitude.toString(), "radius" to "2000", "size" to "15")
            for (code in TASTE_CATEGORIES) for (page in 1..KIND_PAGES) {
                kakao.category(around + mapOf("category_group_code" to code, "page" to "$page")).forEach(::seen)
            }
            for (w in KIND_WORDS) kakao.keyword(around + mapOf("query" to w)).forEach(::seen)
        }

        val brands = docs.values.groupBy { categoryLevels(it.category_name).lastOrNull().orEmpty() }
            .filter { (leaf, ds) -> leaf.isNotEmpty() && ds.count { isFranchise(it) } * 2 > ds.size }.keys
        // Siblings: kinds (last level) under the same parent path, brands left out.
        val byParent = paths.map { categoryLevels(it) }.filter { it.size >= 3 && it.last() !in brands }
            .groupBy({ it.dropLast(1).joinToString(" > ") }, { it.last() })
            .mapValues { (_, v) -> v.distinct().sorted() }
            .filterValues { it.size >= 2 }
        val kinds = byParent.values.flatten().distinct()
        val vectors = kinds.zip(gemini.embed(kinds.map { it.replace(",", " ") })).toMap()

        val lines = mutableListOf<String>()
        for ((parent, list) in byParent.toSortedMap()) {
            for (i in list.indices) for (j in i + 1 until list.size) {
                val c = cosine(vectors.getValue(list[i]), vectors.getValue(list[j]))
                lines += listOf(parent, list[i], list[j], String.format(Locale.ROOT, "%.3f", c)).joinToString("\t")
            }
        }
        println("카카오 분류 ${paths.size}개, 브랜드 ${brands.size}개 뺌, 형제 묶음 ${byParent.size}개, 종류 ${kinds.size}개, 쌍 ${lines.size}개")
        for (parent in listOf("음식점 > 한식", "문화,예술 > 문화시설", "음식점 > 술집")) println("$parent: ${byParent[parent]}")
        if (System.getProperty("taste.kinds.write") == "true") {
            val header = "# ${LocalDate.now()} sim/TasteKinds.kt, gemini-embedding-2 cosine of kind names. parent\tkind\tkind\tcosine"
            File(System.getProperty("taste.kinds.out")).writeText((listOf(header) + lines).joinToString("\n") + "\n")
        }
    }
}

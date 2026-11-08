package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TasteNearbyTest {
    private val here = Coords(37.5446, 127.0560)

    private fun place(name: String, category: String, kakaoId: String? = null) = Place(
        id = name, name = name, address = "서울 성동구", category = category, note = "", endDate = null,
        latitude = 37.55, longitude = 127.05, radius = 200, imageUri = null, kakaoId = kakaoId, createdAt = 0,
    )

    private fun save(name: String, path: String, kakaoId: String? = null) = TasteSave(place(name, categoryLevels(path).last(), kakaoId), path)

    private fun doc(id: String, name: String, category: String, dy: Double = 0.001) = KakaoDoc(
        id = id, place_name = name, category_name = category, x = (here.longitude).toString(), y = (here.latitude + dy).toString(),
        place_url = "http://place.map.kakao.com/$id",
    )

    /** Kakao answers per category group code and per keyword; records the parameters. */
    private class FakeKakaoLocal(private val byCode: Map<String, List<KakaoDoc>>, private val byQuery: Map<String, List<KakaoDoc>> = emptyMap()) : KakaoApi {
        val asked = mutableListOf<Map<String, String>>()
        val queries = mutableListOf<Map<String, String>>()
        override suspend fun keyword(params: Map<String, String>): List<KakaoDoc> {
            queries += params
            return byQuery[params.getValue("query")].orEmpty()
        }
        override suspend fun address(query: String) = emptyList<AddressDoc>()
        override suspend fun category(params: Map<String, String>): List<KakaoDoc> {
            asked += params
            return byCode[params.getValue("category_group_code")].orEmpty()
        }
    }

    private val dessert = "음식점 > 카페 > 테마카페 > 디저트카페"
    private val bakery = "음식점 > 간식 > 제과,베이커리"

    private val saves = listOf(
        save("버터컵", dessert),
        save("누데이크", dessert),
        save("태극당", bakery),
    )

    private val kakao = FakeKakaoLocal(
        mapOf(
            "CE7" to listOf(
                doc("1", "달콤디저트", dessert, dy = 0.004),
                doc("2", "동네커피", "음식점 > 카페"),
                doc("3", "역앞커피", "음식점 > 카페"),
            ),
            "FD6" to listOf(
                doc("4", "성수술집", "음식점 > 술집 > 호프,요리주점"),
                doc("5", "분식집", "음식점 > 분식"),
                doc("6", "국밥집", "음식점 > 한식 > 국밥"),
                doc("9", "작은빵집", bakery, dy = 0.002),
            ),
            "CT1" to listOf(doc("7", "작은극장", "문화,예술 > 문화시설 > 공연장,연극극장")),
            "AT4" to listOf(doc("8", "서울숲", "여행 > 공원")),
        ),
    )

    @Test
    fun `a place of the saved kind comes first, with its short category, path and distance`() = runTest {
        val out = suggestNearby(here, saves, kakao)
        assertEquals("1", out.first().kakaoId)
        assertEquals("디저트카페", out.first().category)
        assertEquals(dessert, out.first().path)
        assertTrue(out.first().meters in 430.0..460.0, "${out.first().meters}")
        // The dessert café, then the bakery; a plain café shares only "음식점 > 카페" and comes after.
        assertEquals(listOf("1", "9"), out.take(2).map { it.kakaoId })
    }

    @Test
    fun `asks each category group around the user within 1km`() = runTest {
        suggestNearby(here, saves, kakao)
        assertEquals(TASTE_CATEGORIES, kakao.asked.map { it["category_group_code"] })
        assertTrue(kakao.asked.all { it["radius"] == "1000" && it["x"] == here.longitude.toString() && it["y"] == here.latitude.toString() })
    }

    @Test
    fun `searches the deepest level of the most saved kinds, most frequent first`() = runTest {
        suggestNearby(here, saves, kakao)
        assertEquals(listOf("디저트카페", "제과 베이커리"), kakao.queries.map { it["query"] })
        assertTrue(kakao.queries.all { it["radius"] == "1000" && it["x"] == here.longitude.toString() })
    }

    @Test
    fun `at most three kinds are searched, and 기타 is not one`() {
        val many = listOf("술집", "술집", "디저트", "전시", "공원", "기타", "기타", "기타").mapIndexed { i, c -> TasteSave(place("p$i", c), c) }
        assertEquals(listOf("술집", "디저트", "전시"), tasteQueries(many))
    }

    @Test
    fun `a place only the keyword search finds can be suggested`() = runTest {
        val k = FakeKakaoLocal(
            mapOf("FD6" to listOf(doc("4", "성수술집", "음식점 > 술집"), doc("5", "김밥집", "음식점 > 분식"), doc("6", "국밥집", "음식점 > 한식"), doc("7", "짜장면집", "음식점 > 중식"))),
            mapOf("디저트카페" to listOf(doc("1", "달콤디저트", dessert))),
        )
        assertEquals("1", suggestNearby(here, saves, k).first().kakaoId)
        assertNull(suggestNearby(here, saves, k, byTaste = false).firstOrNull { it.kakaoId == "1" })
    }

    @Test
    fun `at most two of one kind while other kinds are left, filled up when not`() {
        val kinds = listOf("냉면", "냉면", "냉면", "곰탕", "순대")
        assertEquals(listOf(0, 1, 3), varied(kinds.indices.toList(), 3) { kinds[it] })
        assertEquals(listOf(0, 1, 2), varied(listOf(0, 1, 2), 3) { "냉면" })
        assertEquals(listOf(0, 1), varied(listOf(0, 1, 2), 2) { "냉면" })
    }

    @Test
    fun `equally alike places come nearest first`() = runTest {
        val k = FakeKakaoLocal(
            mapOf(
                "CE7" to listOf(doc("far", "먼디저트", dessert, dy = 0.008), doc("near", "가까운디저트", dessert, dy = 0.001)),
                "FD6" to listOf(doc("4", "술집", "음식점 > 술집"), doc("5", "분식", "음식점 > 분식"), doc("6", "중식", "음식점 > 중식"), doc("7", "일식", "음식점 > 일식")),
            ),
        )
        assertEquals(listOf("near", "far"), suggestNearby(here, saves, k).take(2).map { it.kakaoId })
    }

    @Test
    fun `already saved places and franchise branches are not suggested`() = runTest {
        val k = FakeKakaoLocal(
            mapOf(
                "CE7" to listOf(
                    doc("1", "달콤디저트", dessert),
                    doc("10", "노티드 성수점", "$dessert > 노티드"),
                    doc("2", "동네커피", "음식점 > 카페"),
                    doc("3", "역앞커피", "음식점 > 카페"),
                ),
                "FD6" to listOf(doc("4", "성수술집", "음식점 > 술집"), doc("5", "분식", "음식점 > 분식")),
            ),
        )
        val out = suggestNearby(here, saves + save("달콤디저트", dessert, kakaoId = "1"), k)
        assertTrue(out.none { it.kakaoId == "1" || it.kakaoId == "10" }, out.toString())
    }

    @Test
    fun `franchise branches are told apart from places whose name only shares a word`() {
        assertTrue(isFranchise(doc("9", "메가MGC커피 성수역점", "음식점 > 카페 > 커피전문점 > 메가MGC커피")))
        assertTrue(isFranchise(doc("9", "스타벅스 성수점", "음식점 > 카페 > 커피전문점 > 스타벅스")))
        assertTrue(!isFranchise(doc("9", "북눅 성수", "음식점 > 카페 > 북카페")))
        assertTrue(!isFranchise(doc("9", "카페 어니언", "음식점 > 카페")))
    }

    @Test
    fun `fewer than three saves means no suggestions and no requests`() = runTest {
        assertEquals(emptyList<Suggestion>(), suggestNearby(here, saves.take(2), kakao))
        assertTrue(kakao.asked.isEmpty() && kakao.queries.isEmpty())
    }

    @Test
    fun `the default scorer makes no AI call`() = runTest {
        // CategoryScorer needs nothing but the paths; an embedding scorer that throws shows the default never embeds.
        val never = EmbeddingScorer { error("임베딩을 부르면 안 돼요") }
        assertTrue(suggestNearby(here, saves, kakao).isNotEmpty())
        assertTrue(runCatching { suggestNearby(here, saves, kakao, scorer = never) }.isFailure)
    }

    @Test
    fun `the Kakao path of a saved place is the entry with its id, or the same name within 50m`() = runTest {
        val p = place("버터컵", "디저트", kakaoId = "77").copy(latitude = here.latitude, longitude = here.longitude)
        val byId = FakeKakaoLocal(emptyMap(), mapOf("버터컵" to listOf(doc("1", "버터컵 2호점", bakery), doc("77", "버터컵", dessert))))
        assertEquals(dessert, kakaoPathOf(p, byId))
        val byName = FakeKakaoLocal(emptyMap(), mapOf("버터컵" to listOf(doc("5", "버터컵", bakery, dy = 0.0001))))
        assertEquals(bakery, kakaoPathOf(p.copy(kakaoId = null), byName))
        assertNull(kakaoPathOf(p.copy(kakaoId = null), FakeKakaoLocal(emptyMap(), mapOf("버터컵" to listOf(doc("5", "버터컵", bakery, dy = 0.01))))))
    }

    @Test
    fun `franchise saves are not taste, so Starbucks-only saves get no suggestions and no requests`() = runTest {
        val sb = "음식점 > 카페 > 커피전문점 > 스타벅스"
        val only = listOf(save("스타벅스 성수점", sb, "s1"), save("스타벅스 강남점", sb, "s2"), save("투썸플레이스 홍대역점", "음식점 > 카페 > 커피전문점 > 투썸플레이스", "s3"))
        val k = FakeKakaoLocal(mapOf("CE7" to listOf(doc("1", "동네로스터리", "음식점 > 카페 > 커피전문점"), doc("2", "디저트집", dessert))))
        assertTrue(suggestNearby(here, only, k).isEmpty())
        assertTrue(k.asked.isEmpty() && k.queries.isEmpty())
    }

    @Test
    fun `franchise saves drop out but the user's own places still count`() = runTest {
        val sb = "음식점 > 카페 > 커피전문점 > 스타벅스"
        val mixed = saves + listOf(save("스타벅스 성수점", sb, "s1"), save("스타벅스 강남점", sb, "s2"))
        val out = suggestNearby(here, mixed, kakao)
        assertEquals(listOf("1", "9"), out.take(2).map { it.kakaoId })
        // Only the user's own kinds are searched, never the chain.
        assertTrue(kakao.queries.none { it["query"] == "스타벅스" }, kakao.queries.toString())
    }

    @Test
    fun `saves Kakao did not have still work by their short category`() = runTest {
        val short = listOf(save("집앞디저트", "디저트"), save("친구가게", "디저트"), save("동네바", "술집"))
        val out = suggestNearby(here, short, kakao)
        assertEquals("1", out.first().kakaoId)
    }

    @Test
    fun `when nothing stands out nothing is shown`() = runTest {
        val same = FakeKakaoLocal(mapOf("CE7" to (1..6).map { doc("$it", "카페$it", "음식점 > 카페") }))
        assertTrue(suggestNearby(here, saves, same).isEmpty())
    }

    @Test
    fun `a candidate with no category scores 0 and does not break ranking`() = runTest {
        val k = FakeKakaoLocal(mapOf("CE7" to listOf(doc("1", "달콤디저트", dessert), doc("x", "이름만", ""), doc("2", "동네커피", "음식점 > 카페"), doc("3", "분식", "음식점 > 분식"))))
        val out = suggestNearby(here, saves, k)
        assertEquals("1", out.first().kakaoId)
        assertTrue(out.none { it.kakaoId == "x" })
    }

    @Test
    fun `50 saves against 100 candidates rank in well under 50ms`() {
        val kinds = listOf(dessert, bakery, "음식점 > 술집 > 칵테일바", "여행 > 공원", "문화,예술 > 문화시설 > 미술관", "음식점 > 한식 > 국밥")
        val many = (0 until 50).map { kinds[it % kinds.size] }
        val cands = (0 until 100).map { it to kinds[(it * 7) % kinds.size] + if (it % 3 == 0) " > 하위$it" else "" }
        rankByCategory(many, cands) // warm up
        val t0 = System.nanoTime()
        repeat(10) { rankByCategory(many, cands) }
        val ms = (System.nanoTime() - t0) / 1e6 / 10
        assertTrue(ms < 50, "${ms}ms")
    }

    @Test
    fun `a suggestion saves as a place with Kakao id and link, no screenshot`() {
        val s = Suggestion("1", "달콤디저트", "디저트카페", dessert, "서울 성동구 1", 37.5, 127.0, "http://x", 100.0)
        val p = placeFromSuggestion(s, "p_1", 42)
        assertEquals("1", p.kakaoId)
        assertEquals("http://x", p.placeUrl)
        assertNull(p.imageUri)
        assertEquals(200, p.radius)
        assertEquals("디저트카페", p.category)
    }
}

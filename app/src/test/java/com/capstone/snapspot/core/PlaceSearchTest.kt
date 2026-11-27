package com.capstone.snapspot.core

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaceSearchTest {
    private fun doc(id: String, name: String, road: String, code: String = "") = KakaoDoc(
        id = id, place_name = name, category_group_code = code, address_name = road, road_address_name = road,
        x = "126.9", y = "37.5", place_url = "http://place.map.kakao.com/$id",
    )

    @Test
    fun `keeps shortening past noisy hits until a confident match (더현대 서울 B1 regression)`() = runTest {
        val k = FakeKakao(
            mapOf(
                // Real Kakao behavior on 2026-10-10: "B1" matches unrelated places.
                "더현대 서울 B1" to listOf(doc("9", "페어몬트앰배서더서울웨딩", "서울 영등포구 여의대로 108"), doc("8", "B1 홍대", "서울 마포구 와우산로 1")),
                "영등포구 더현대 서울" to listOf(doc("1", "더현대 서울", "서울 영등포구 여의대로 108")),
            ),
        )
        val out = searchPlace(Extract("더현대 서울 B1 이벤트홀", "서울 영등포구 여의대로 108", "팝업"), k)
        assertEquals("더현대 서울", out[0].name)
        assertTrue(out[0].score >= CONFIDENT, "score ${out[0].score}")
        assertFalse("kw:더현대" in k.asked, "should stop once confident")
    }

    @Test
    fun `stops at the full name when it already matches`() = runTest {
        val k = FakeKakao(mapOf("성동구 어니언 성수" to listOf(doc("1", "어니언 성수", "서울 성동구 아차산로9길 8", "CE7"))))
        val out = searchPlace(Extract("어니언 성수", "서울 성동구 아차산로9길 8", "카페"), k)
        assertEquals("어니언 성수", out[0].name)
        assertEquals(listOf("kw:성동구 어니언 성수", "kw:어니언 성수"), k.asked.filter { it.startsWith("kw:") })
    }

    @Test
    fun `name search keeps Kakao's order and drops repeats`() = runTest {
        val k = FakeKakao(any = listOf(doc("2", "대림창고", "서울 성동구 성수이로 78"), doc("1", "대림미술관", "서울 종로구 자하문로4길 21"), doc("2", "대림창고", "서울 성동구 성수이로 78")))
        val out = searchByName("  대림 ", k)
        assertEquals(listOf("대림창고", "대림미술관"), out.map { it.name })
        assertEquals(listOf("kw:대림"), k.asked, "the typed name is trimmed and asked once")
        assertTrue(out.all { it.score >= CONFIDENT && it.source == "keyword" }, "a result the user picks is a sure match")
        assertEquals("http://place.map.kakao.com/2", out[0].placeUrl)
    }

    @Test
    fun `a result's category is its kind, also for a chain`() = runTest {
        val k = FakeKakao(
            any = listOf(
                doc("1", "일미집", "서울 용산구 후암로 1").copy(category_name = "음식점 > 한식 > 감자탕"),
                doc("2", "맥도날드 서울역점", "서울 용산구 한강대로 405").copy(category_name = "음식점 > 패스트푸드 > 맥도날드"),
                doc("3", "서울역", "서울 용산구 한강대로 405"),
            ),
        )
        assertEquals(listOf("감자탕", "패스트푸드", ""), searchByName("서울역", k).map { it.category })
    }

    @Test
    fun `with a position the nearest match comes first`() = runTest {
        val far = doc("1", "어니언 미아", "서울 강북구 솔매로50길 55").copy(x = "127.0258", y = "37.6247")
        val near = doc("2", "어니언 성수", "서울 성동구 아차산로9길 8").copy(x = "127.0582", y = "37.5448")
        val k = FakeKakao(any = listOf(far, near))
        assertEquals(listOf("어니언 성수", "어니언 미아"), searchByName("어니언", k, near = Coords(37.5447, 127.0582)).map { it.name })
        assertEquals(listOf("어니언 미아", "어니언 성수"), searchByName("어니언", k).map { it.name }, "without a position, Kakao's order")
    }

    @Test
    fun `a blank name asks Kakao nothing`() = runTest {
        val k = FakeKakao(any = listOf(doc("1", "아무 데나", "서울")))
        assertEquals(emptyList<Candidate>(), searchByName("   ", k))
        assertEquals(emptyList<String>(), k.asked)
    }
}

package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TasteGroupsTest {
    private val here = Coords(37.5446, 127.0560)

    private fun save(name: String, path: String, at: Long = 0, kakaoId: String? = null) = TasteSave(
        Place(
            id = name, name = name, address = "서울", category = categoryLevels(path).last(), note = "", endDate = null,
            latitude = 37.55, longitude = 127.05, radius = 200, imageUri = null, kakaoId = kakaoId, createdAt = at,
        ),
        path,
    )

    private var nextId = 0
    private fun doc(name: String, path: String, dy: Double = 0.001, id: String = "d${nextId++}") = KakaoDoc(
        id = id, place_name = name, category_name = path, x = here.longitude.toString(), y = (here.latitude + dy).toString(),
    )

    private val dessert = "음식점 > 카페 > 테마카페 > 디저트카페"
    private val bakery = "음식점 > 간식 > 제과,베이커리"
    private val gallery = "문화,예술 > 문화시설 > 미술관"
    private val theater = "문화,예술 > 문화시설 > 공연장,연극극장"
    private val gukbap = "음식점 > 한식 > 국밥"
    private val naengmyeon = "음식점 > 한식 > 냉면"
    private val cocktail = "음식점 > 술집 > 칵테일바"

    /** Places no taste here is about, so the ones that fit stand out. */
    private fun others() = listOf("음식점 > 분식", "음식점 > 중식", "음식점 > 일식", "가정,생활 > 편의점", "의료,건강 > 병원", "금융,보험 > 은행").map { doc(it, it) }

    @Test
    fun `tastes follow Kakao's second level for restaurants, with cafés and bakeries together`() {
        assertEquals("카페·디저트", tasteFamily(dessert))
        assertEquals("카페·디저트", tasteFamily(bakery))
        assertEquals("카페·디저트", tasteFamily("디저트"))
        assertEquals("한식", tasteFamily(gukbap))
        assertEquals("술집", tasteFamily(cocktail))
        assertEquals("술집", tasteFamily("술집"))
        assertEquals("문화,예술", tasteFamily(gallery))
        assertEquals("문화,예술", tasteFamily("전시"))
        assertEquals("여행", tasteFamily("여행 > 공원"))
        assertNull(tasteFamily("기타"))
        assertNull(tasteFamily(""))
    }

    @Test
    fun `one odd save is not a taste, unless no taste has two`() {
        val bars = listOf(save("a", cocktail), save("b", cocktail), save("c", cocktail), save("GS25", "가정,생활 > 편의점 > GS25"))
        assertEquals(listOf("술집"), tasteGroups(bars).map { it.family })
        val each = listOf(save("a", cocktail), save("b", dessert), save("c", gallery))
        assertEquals(3, tasteGroups(each).size)
    }

    @Test
    fun `the most saved taste comes first, ties go to the most recent save`() {
        val s = listOf(save("a", dessert, 1), save("b", dessert, 2), save("c", cocktail, 5), save("d", cocktail, 6), save("e", gallery, 3), save("f", gallery, 4), save("g", gallery, 0))
        assertEquals(listOf("문화,예술", "술집", "카페·디저트"), tasteGroups(s).map { it.family })
    }

    @Test
    fun `three slots split by taste`() {
        assertEquals(listOf(3), tasteSlots(1, 3))
        assertEquals(listOf(2, 1), tasteSlots(2, 3))
        assertEquals(listOf(1, 1, 1), tasteSlots(3, 3))
        assertEquals(listOf(1, 1, 1), tasteSlots(5, 3))
        assertEquals(emptyList<Int>(), tasteSlots(0, 3))
    }

    @Test
    fun `picks take turns between tastes, and a short taste leaves its slot to the others`() {
        assertEquals(listOf("a1", "b1", "a2"), pickByTaste(listOf(listOf("a1", "a2", "a3"), listOf("b1", "b2")), 3))
        assertEquals(listOf("a1", "b1", "c1"), pickByTaste(listOf(listOf("a1", "a2"), listOf("b1"), listOf("c1")), 3))
        assertEquals(listOf("a1", "b1", "a2"), pickByTaste(listOf(listOf("a1", "a2"), listOf("b1"), emptyList()), 3))
        assertEquals(listOf("a1", "a2", "a3"), pickByTaste(listOf(listOf("a1", "a2", "a3"), emptyList()), 3))
        // The same place in two tastes is shown once.
        assertEquals(listOf("x", "b2", "a2"), pickByTaste(listOf(listOf("x", "a2"), listOf("x", "b2")), 3))
    }

    @Test
    fun `three tastes get one place each, not three galleries`() = runTest {
        val saves = listOf(
            save("레이어드", dessert, 1), save("태극당", bakery, 2),
            save("리움", gallery, 3), save("대림", gallery, 4),
            save("하동관", gukbap, 5), save("우래옥", naengmyeon, 6),
        )
        val cands = listOf(
            doc("갤러리1", gallery), doc("갤러리2", gallery), doc("갤러리3", gallery),
            doc("디저트1", dessert), doc("디저트2", dessert), doc("국밥1", gukbap), doc("냉면1", naengmyeon),
        ) + others()
        val out = pickSuggestions(here, saves, cands)
        assertEquals(3, out.size, out.toString())
        assertEquals(setOf("카페·디저트", "문화,예술", "한식"), out.map { tasteFamily(it.path) }.toSet(), out.toString())
    }

    @Test
    fun `two tastes split two and one, the bigger one first`() = runTest {
        val mixed = listOf(save("a", dessert, 1), save("b", dessert, 2), save("c", dessert, 3), save("d", cocktail, 4), save("e", cocktail, 5))
        val cands = listOf(doc("바1", cocktail), doc("바2", cocktail), doc("디저트1", dessert), doc("디저트2", dessert)) + others()
        val out = pickSuggestions(here, mixed, cands)
        assertEquals(listOf("디저트카페", "칵테일바", "디저트카페"), out.map { it.category })
    }

    @Test
    fun `a disliked place gives its slot to the next one of the same taste`() = runTest {
        val bars = listOf(save("a", cocktail), save("b", cocktail), save("c", cocktail))
        val cands = listOf(doc("바1", cocktail, 0.001, "1"), doc("바2", cocktail, 0.002, "2"), doc("바3", cocktail, 0.003, "3"), doc("바4", cocktail, 0.004, "4")) + others()
        assertEquals(listOf("1", "2", "3"), pickSuggestions(here, bars, cands).map { it.kakaoId })
        val after = pickSuggestions(here, bars, cands, dislikes = listOf(TasteDislike("2", cocktail, 0)))
        assertEquals(listOf("1", "3", "4"), after.map { it.kakaoId })
    }

    @Test
    fun `a disliked place comes back when nothing else of the taste is near`() = runTest {
        val bars = listOf(save("a", cocktail), save("b", cocktail), save("c", cocktail))
        val cands = listOf(doc("바1", cocktail, 0.001, "1")) + others()
        assertEquals(listOf("1"), pickSuggestions(here, bars, cands, dislikes = listOf(TasteDislike("1", cocktail, 0))).map { it.kakaoId })
    }

    @Test
    fun `disliking theaters twice lets a museum come before them, but theaters are not banned`() = runTest {
        // One theater among the saves, so theaters are a kind of the user's own and can be suggested.
        val art = listOf(save("a", gallery), save("b", gallery), save("c", gallery), save("d", theater))
        val cands = listOf(
            doc("극장1", theater, 0.001, "t1"), doc("극장2", theater, 0.002, "t2"), doc("극장3", theater, 0.003, "t3"), doc("극장4", theater, 0.0035, "t4"),
            doc("박물관", "문화,예술 > 문화시설 > 박물관", 0.004, "m"),
        ) + others()
        val two = listOf(TasteDislike("t1", theater, 0), TasteDislike("t2", theater, 0))
        assertTrue(dislikeWeight(cands[2], two) in 0.72..0.73)
        val after = pickSuggestions(here, art, cands, dislikes = two)
        assertEquals("m", after.first().kakaoId, after.toString())
        assertTrue(after.any { it.kakaoId == "t3" }, after.toString())
        // Many dislikes still leave theaters half their score.
        assertEquals(DISLIKED_KIND_FLOOR, dislikeWeight(cands[2], (1..10).map { TasteDislike("x$it", theater, 0) }))
    }

    @Test
    fun `dislikes end after 30 days, and saving the place clears its dislike`() {
        val day = 24L * 3600 * 1000
        val now = 100 * day
        val all = listOf(TasteDislike("old", cocktail, now - 31 * day), TasteDislike("new", cocktail, now - 1 * day), TasteDislike("saved", cocktail, now))
        val saves = listOf(save("a", cocktail, kakaoId = "saved"))
        assertEquals(listOf("new"), activeDislikes(all, saves, now).map { it.kakaoId })
    }

    @Test
    fun `when a plain café and a dessert café score the same, the dessert café comes first`() = runTest {
        // A saved plain café (어니언 is just "카페" on Kakao) and a saved dessert café: both kinds score 0.75.
        val sweet = listOf(save("어니언", "음식점 > 카페", 1), save("레이어드", dessert, 2), save("a", cocktail, 3), save("b", cocktail, 4))
        val cands = listOf(doc("동네커피", "음식점 > 카페", 0.0005), doc("디저트1", dessert, 0.003), doc("바1", cocktail), doc("디저트2", dessert, 0.004)) + others()
        val out = pickSuggestions(here, sweet, cands)
        // Bars were saved last, so that taste goes first; the plain café nearby is left out.
        assertEquals(listOf("바1", "디저트1", "디저트2"), out.map { it.name }, out.toString())
    }

    @Test
    fun `a meal place of another menu is shown once at most to a one-taste user`() = runTest {
        val gomtang = "음식점 > 한식 > 곰탕"
        val saves = listOf(save("하동관", gomtang, 1), save("이문설농탕", "음식점 > 한식 > 설렁탕", 2), save("우래옥", naengmyeon, 3))
        val cands = listOf(
            doc("감자탕집", "음식점 > 한식 > 감자탕"), doc("고깃집", "음식점 > 한식 > 육류,고기"), doc("부대찌개", "음식점 > 한식 > 찌개,전골"),
        ) + others()
        val out = pickSuggestions(here, saves, cands)
        assertEquals(1, out.size, out.toString())
    }

    @Test
    fun `with more than one taste a loose meal place gets no slot, the other taste takes it`() = runTest {
        val gomtang = "음식점 > 한식 > 곰탕"
        val saves = listOf(save("하동관", gomtang, 1), save("이문설농탕", "음식점 > 한식 > 설렁탕", 2), save("우래옥", naengmyeon, 3), save("리움", gallery, 4), save("대림", gallery, 5))
        val cands = listOf(
            doc("감자탕집", "음식점 > 한식 > 감자탕"), doc("고깃집", "음식점 > 한식 > 육류,고기"), doc("부대찌개", "음식점 > 한식 > 찌개,전골"),
            doc("갤러리1", gallery), doc("갤러리2", gallery), doc("갤러리3", gallery),
        ) + others()
        val out = pickSuggestions(here, saves, cands)
        assertEquals(listOf("갤러리1", "갤러리2", "갤러리3"), out.map { it.name }, out.toString())
        // A real 곰탕 place nearby still gets the 한식 slots.
        val withGomtang = pickSuggestions(here, saves, cands + doc("곰탕집", gomtang))
        assertTrue(withGomtang.any { it.name == "곰탕집" }, withGomtang.toString())
    }

    @Test
    fun `a suggestion names the saves it is like and the kind they share`() = runTest {
        val bars = listOf(save("찰스H", cocktail, 1), save("르챔버", cocktail, 2), save("만선호프", "음식점 > 술집 > 호프,요리주점", 3))
        val out = pickSuggestions(here, bars, listOf(doc("바1", cocktail)) + others())
        assertEquals(listOf("르챔버", "찰스H"), out.single().like)
        assertEquals("저장한 르챔버, 찰스H와 같은 칵테일바예요", tasteReason(out.single()))
        assertEquals("르챔버와 비슷해요", shortTasteReason(out.single()))
    }

    @Test
    fun `reasons read right for a parent kind, a top level only, and old suggestions`() {
        fun s(like: List<String>, shared: String) = Suggestion("1", "x", "x", "", "", 0.0, 0.0, null, 0.0, like, shared)
        assertEquals("저장한 하동관과 같은 한식이에요", tasteReason(s(listOf("하동관"), "한식")))
        assertEquals("저장한 태극당과 같은 제과·베이커리예요", tasteReason(s(listOf("태극당"), "제과,베이커리")))
        assertEquals("저장한 레이어드와 비슷한 곳이에요", tasteReason(s(listOf("레이어드"), "")))
        assertNull(tasteReason(s(emptyList(), "")))
        assertEquals("저장한 카페와 비슷해요", shortTasteReason(Suggestion("1", "x", "카페", "", "", 0.0, 0.0, null, 0.0)))
        assertEquals("칵테일바", sharedLevel(cocktail, cocktail))
        assertEquals("한식", sharedLevel(gukbap, naengmyeon))
        assertEquals("", sharedLevel(dessert, bakery))
    }

    @Test
    fun `the same menu as a save is not capped, and cafés and bars never count as loose`() {
        val gomtang = "음식점 > 한식 > 곰탕"
        val saves = listOf(save("하동관", gomtang))
        assertTrue(!looseMeal(doc("곰탕집", gomtang), saves))
        assertTrue(looseMeal(doc("감자탕집", "음식점 > 한식 > 감자탕"), saves))
        assertTrue(!looseMeal(doc("카페", "음식점 > 카페"), saves))
        assertTrue(!looseMeal(doc("바", cocktail), saves))
        assertTrue(!looseMeal(doc("빵집", bakery), saves))
        assertTrue(!looseMeal(doc("미술관", gallery), saves))
    }

    @Test
    fun `a gallery lover gets museums freely and no theater`() = runTest {
        val art = listOf(save("a", gallery), save("b", gallery), save("c", gallery))
        val cands = listOf(
            doc("극장1", theater, 0.001), doc("극장2", theater, 0.002), doc("극장3", theater, 0.003),
            doc("박물관", "문화,예술 > 문화시설 > 박물관", 0.004),
        ) + others()
        val out = pickSuggestions(here, art, cands)
        assertEquals(0, out.count { it.category == "공연장,연극극장" }, out.toString())
        assertTrue(out.any { it.name == "박물관" }, out.toString())
        assertTrue(!looseCulture(doc("전시관", "문화,예술 > 문화시설 > 전시관"), art))
        // Someone who saved a theater gets theaters freely.
        assertTrue(!looseCulture(doc("극장", theater), art + save("d", theater)))
    }

    @Test
    fun `playgrounds and rest spots by name are not suggested`() = runTest {
        val park = "여행 > 공원 > 도시근린공원"
        val walks = listOf(save("서울숲", park), save("올림픽공원", park), save("선유도", park))
        val cands = listOf(
            doc("햇님어린이공원", park, 0.001), doc("역앞쉼터", park, 0.0015), doc("큰근린공원", park, 0.004), doc("호수공원", park, 0.005),
        ) + others()
        val out = pickSuggestions(here, walks, cands)
        assertEquals(listOf("큰근린공원", "호수공원"), out.map { it.name }, out.toString())
        assertTrue(smallPark(doc("엄지어린이공원", park)) && !smallPark(doc("어린이대공원 카페", "음식점 > 카페")))
    }

    @Test
    fun `a taste never fills its slot with another kind of place`() = runTest {
        // 한식 saves, but the only 한식 nearby is another menu: with three tastes it gets no slot, and the bar
        // that shares just "음식점" does not fill it either. The two dessert places are all that fit.
        val saves = listOf(
            save("하동관", "음식점 > 한식 > 곰탕", 1), save("우래옥", naengmyeon, 2),
            save("리움", gallery, 3), save("대림", gallery, 4), save("레이어드", dessert, 5), save("태극당", bakery, 6),
        )
        val cands = listOf(
            doc("디저트1", dessert, 0.001), doc("디저트2", dessert, 0.002), doc("극장", theater, 0.001),
            doc("고깃집", "음식점 > 한식 > 육류,고기", 0.002), doc("호프", "음식점 > 술집 > 호프,요리주점", 0.001),
        ) + others()
        val out = pickSuggestions(here, saves, cands)
        assertTrue(out.none { it.name == "호프" || it.name == "고깃집" }, out.toString())
        assertEquals(listOf("디저트1", "디저트2"), out.map { it.name }, out.toString())
    }

    @Test
    fun `kids play rooms, studios and art class branches filed as 미술관 are not exhibitions`() {
        val museum = "문화,예술 > 문화시설 > 미술관"
        assertTrue(notExhibit(doc("모래야놀자", "문화,예술 > 문화시설 > 전시관")))
        assertTrue(notExhibit(doc("한스타일 스튜디오", museum)))
        assertTrue(notExhibit(doc("성수미술관 연남점", museum)))
        assertTrue(!notExhibit(doc("리움미술관", museum)) && !notExhibit(doc("갤러리신라 이태원", museum)))
        assertTrue(!notExhibit(doc("롯데갤러리 잠실 에비뉴엘점", museum)))
        assertTrue(!notExhibit(doc("키즈카페 놀자", "음식점 > 카페")))
    }
}

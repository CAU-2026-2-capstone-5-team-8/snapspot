package com.capstone.snapspot.ui.add

import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.FakeKakao
import com.capstone.snapspot.core.KakaoDoc
import com.capstone.snapspot.core.KakaoException
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.AddressDoc
import com.capstone.snapspot.core.CourseTimes
import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.StopTime
import com.capstone.snapspot.core.SharedPlace
import com.capstone.snapspot.core.toPlace
import com.capstone.snapspot.core.KakaoApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AddLogicTest {
    private val geocoded = Coords(37.0, 127.0)
    private val geocoder: suspend (String, String) -> Coords? = { _, _ -> geocoded }

    @Test
    fun `a good Kakao match places the pin`() = runTest {
        val k = FakeKakao(
            mapOf("성동구 어니언 성수" to listOf(KakaoDoc(id = "1", place_name = "어니언 성수", category_group_code = "CE7", road_address_name = "서울 성동구 아차산로9길 8", x = "127.05", y = "37.54"))),
        )
        val r = locate("어니언 성수", "서울 성동구 아차산로9길 8", "카페", k, geocoder)
        assertEquals(Coords(37.54, 127.05), r.coords)
        assertEquals("1", r.matched?.kakaoId)
    }

    @Test
    fun `weak Kakao results fall back to the device geocoder but stay as choices`() = runTest {
        val k = FakeKakao(mapOf("어니언 성수" to listOf(KakaoDoc(id = "9", place_name = "김밥천국", category_group_code = "FD6", x = "1", y = "2"))))
        val r = locate("어니언 성수", "", "카페", k, geocoder)
        assertEquals(geocoded, r.coords)
        assertNull(r.matched)
        assertEquals(listOf("9"), r.candidates.map { it.kakaoId })
    }

    @Test
    fun `Kakao errors fall back to the device geocoder`() = runTest {
        val failing = object : KakaoApi {
            override suspend fun keyword(params: Map<String, String>): List<KakaoDoc> = throw KakaoException("카카오 검색 실패 (401): x")
            override suspend fun address(query: String) = emptyList<AddressDoc>()
        }
        assertEquals(geocoded, locate("어니언", "성수동", "카페", failing, geocoder).coords)
    }

    @Test
    fun `place built from a draft cleans up empty and malformed fields`() {
        val d = Draft(stage = Stage.READY, kind = "place", imageUri = "file:///x.jpg", name = "", category = "", endDate = "10월 31일", coords = Coords(1.0, 2.0), radius = 300)
        val p = buildPlace(d, "p_1", NOW)!!
        assertEquals("이름 없는 장소", p.name)
        assertEquals("기타", p.category)
        assertNull(p.endDate)
        assertEquals(300, p.radius)
        assertEquals(1.0, p.latitude)
    }

    @Test
    fun `no place without coordinates, no coupon without a brand`() {
        assertNull(buildPlace(Draft(stage = Stage.READY, kind = "place", imageUri = ""), "p", NOW))
        assertNull(buildCoupon(Draft(stage = Stage.READY, kind = "coupon", imageUri = "", brand = "  "), "c", NOW))
    }

    @Test
    fun `coupon built from a draft defaults the benefit and keeps a valid date`() {
        val c = buildCoupon(Draft(stage = Stage.READY, kind = "coupon", imageUri = "u", brand = " 스타벅스 ", benefit = "", endDate = "2026-12-31"), "c_1", NOW)!!
        assertEquals("스타벅스", c.brand)
        assertEquals("기프티콘", c.benefit)
        assertEquals("2026-12-31", c.expiresAt)
    }

    private val found = Candidate(
        kakaoId = "77", name = "대림창고", address = "서울 성동구 성수이로 78", category = "카페", latitude = 37.541, longitude = 127.056,
        placeUrl = "http://place.map.kakao.com/77", score = 1.0, source = "keyword",
    )

    @Test
    fun `a place picked by name is saved without a photo`() {
        val d = draftOf(found)
        assertEquals(Stage.READY, d.stage)
        assertFalse(d.hasPhoto)
        val p = buildPlace(d, "p_1", NOW)!!
        assertNull(p.imageUri)
        assertEquals("대림창고", p.name)
        assertEquals("77", p.kakaoId)
        assertEquals("http://place.map.kakao.com/77", p.placeUrl)
        assertEquals(Coords(37.541, 127.056), Coords(p.latitude, p.longitude))
    }

    @Test
    fun `a search result already saved is recognized, also after its name was edited`() {
        val saved = buildPlace(draftOf(found).copy(name = "토요일에 갈 카페"), "p_1", NOW)!!
        assertEquals("p_1", savedAs(found, listOf(saved))?.id)
        assertNull(savedAs(found.copy(kakaoId = "78", name = "다른 곳"), listOf(saved)))
    }

    private val shared = ShareRead.Places(
        listOf("1" to "대림창고", "2" to "어니언 성수", "3" to "누데이크").map { (id, name) ->
            SharedPlace(name, "서울 성동구", "카페", 37.54 + id.toInt() * 0.001, 127.05, 200, null, id)
        },
        course = true,
    )

    @Test
    fun `received places not saved yet start out picked`() {
        val mine = shared.places[1].toPlace("mine", 0)
        assertEquals(setOf(0, 2), sharedImport(shared, listOf(mine)).picked)
        assertEquals(setOf(0), sharedImport(shared, listOf(mine)).toggle(2).picked)
    }

    @Test
    fun `the sender's times come with the places`() {
        val times = CourseTimes(630, 21, listOf(StopTime(0, 40), StopTime(50, 40), StopTime(112, 60, "점심", moved = true)))
        assertEquals(times, sharedImport(shared.copy(times = times), emptyList()).toggle(0).times)
        assertNull(sharedImport(shared, emptyList()).times)
        assertEquals("보낸 사람의 코스는 오전 10:30쯤 시작해서 오후 1:20쯤 끝나요.\n머무는 시간은 어림한 값이에요.", receivedTimesText(times))
        assertEquals("오전 10:30쯤 · 40분 머묾", receivedTimeText(630, times.stops[0]))
        assertEquals("오후 12:20쯤 · 60분 머묾 · 점심 시간", receivedTimeText(630, times.stops[2]))
        assertNull(receivedMealReason(times.stops[0]))
        assertEquals("점심 시간(11:30~13:30)에 도착하도록 순서를 조정한 곳이에요.", receivedMealReason(times.stops[2]))
        assertNull(receivedMealReason(times.stops[2].copy(moved = false)))
    }

    @Test
    fun `an import saves the picked places and keeps the received order, saved ones included`() {
        val mine = shared.places[1].toPlace("mine", 0)
        val plan = planImport(sharedImport(shared, listOf(mine)), listOf(mine), NOW)
        assertEquals(listOf("대림창고", "누데이크"), plan.add.map { it.name })
        assertEquals(listOf(plan.add[0].id, "mine", plan.add[1].id), plan.ids)
        assertEquals(plan.add.size, plan.add.map { it.id }.toSet().size, "each one has its own id")
    }

    @Test
    fun `places left out of an import are not saved`() {
        val plan = planImport(sharedImport(shared, emptyList()).toggle(0).toggle(2), emptyList(), NOW)
        assertEquals(listOf("어니언 성수"), plan.add.map { it.name })
    }

    @Test
    fun `the same place twice in one code is saved once`() {
        val twice = shared.copy(places = listOf(shared.places[0], shared.places[0].copy(name = "대림창고 갤러리")))
        val plan = planImport(sharedImport(twice, emptyList()), emptyList(), NOW)
        assertEquals(1, plan.add.size)
        assertEquals(listOf(plan.add[0].id), plan.ids)
    }

    @Test
    fun `a QR photo becomes places to confirm, or says why it cannot be read`() {
        val photo = Draft(stage = Stage.READING, kind = "place", imageUri = "file:///qr.jpg")
        assertEquals(3, photo.withShare(shared, emptyList()).shared?.places?.size)
        val broken = photo.withShare(ShareRead.Broken, emptyList())
        assertNull(broken.shared)
        assertEquals("공유 QR을 읽지 못했어요\nQR이 잘렸거나 흐려요. 화면을 밝게 하고 다시 찍거나 이미지로 받아 주세요.", broken.readError)
    }
}

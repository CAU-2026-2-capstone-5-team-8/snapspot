package com.capstone.snapspot.ui.add

import com.capstone.snapspot.core.ReadRoute
import com.capstone.snapspot.core.CONFIDENT
import com.capstone.snapspot.core.Candidate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.FileNotFoundException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class AddCopyTest {
    private fun cand(score: Double) = Candidate(
        kakaoId = "1", name = "어니언 성수", address = "서울 성동구 아차산로9길 8", category = "카페",
        latitude = 37.54, longitude = 127.05, placeUrl = null, score = score, source = "keyword",
    )

    @Test
    fun `match label says how sure the pin is`() {
        assertEquals("위치를 못 찾았어요", matchLabel(cand(0.9), hasCoords = false))
        assertEquals("주소로 짐작한 위치예요", matchLabel(null, hasCoords = true))
        assertEquals("카카오맵에서 찾았어요", matchLabel(cand(CONFIDENT), hasCoords = true))
        assertEquals("비슷한 곳을 찾았어요", matchLabel(cand(0.5), hasCoords = true))
    }

    @Test
    fun `kicker names where the details came from`() {
        assertEquals("기프티콘에서 찾았어요", foundKicker("coupon", isPlace = false))
        assertEquals("사진에서 찾았어요", foundKicker("place", isPlace = true))
        assertEquals("장소를 찾기 어려웠어요", foundKicker("place", isPlace = false))
    }

    @Test
    fun `read errors become plain Korean, never the raw exception`() {
        assertEquals("이 사진을 열 수 없어요. 다시 찍거나 갤러리에서 골라 주세요.", readErrorMessage(SecurityException("com.capstone.snapspot has no access to content://…")))
        assertEquals("이 사진을 열 수 없어요. 다시 찍거나 갤러리에서 골라 주세요.", readErrorMessage(FileNotFoundException("x")))
        assertEquals("인터넷 연결을 확인해 주세요.", readErrorMessage(UnknownHostException("generativelanguage.googleapis.com")))
        assertEquals("응답이 너무 늦어요. 잠시 뒤 다시 해 보거나 직접 입력해 주세요.", readErrorMessage(SocketTimeoutException("timeout")))
        assertEquals("잠시 뒤 다시 해 보거나 직접 입력해 주세요.", readErrorMessage(IllegalStateException("Gemini 요청 실패 (500): …")))
    }

    @Test
    fun `a place found by name says so`() {
        assertEquals("이름으로 찾았어요", foundKicker("place", isPlace = true, hasPhoto = false))
    }

    @Test
    fun `name search errors become plain Korean`() {
        assertEquals("인터넷 연결을 확인해 주세요.", searchErrorMessage(UnknownHostException("dapi.kakao.com")))
        assertEquals("응답이 너무 늦어요. 잠시 뒤 다시 찾아 주세요.", searchErrorMessage(SocketTimeoutException("timeout")))
        assertEquals("장소를 찾지 못했어요. 잠시 뒤 다시 찾아 주세요.", searchErrorMessage(IllegalStateException("카카오 검색 실패 (401): …")))
    }

    @Test
    fun `the import button says how many it saves`() {
        assertEquals("3곳 저장", importButton(3, course = true))
        assertEquals("코스 보기", importButton(0, course = true))
        assertEquals("저장할 곳을 골라 주세요", importButton(0, course = false))
        assertEquals("받은 장소 2곳을 저장했어요", importSummary(2))
        assertEquals("새로 저장한 곳이 없어요", importSummary(0))
    }

    @Test
    fun `the import hint does not ask to pick when every place is already saved`() {
        assertEquals("방문 순서대로 보여 드려요. 저장하면 이 휴대폰에서도 근처 알림을 받아요. 뺄 곳은 눌러서 빼세요.", importHint(course = true, allSaved = false))
        assertEquals("저장하면 이 휴대폰에서도 근처 알림을 받아요. 뺄 곳은 눌러서 빼세요.", importHint(course = false, allSaved = false))
        assertEquals("방문 순서대로 보여 드려요. 모두 이미 저장한 곳이에요.", importHint(course = true, allSaved = true))
        assertEquals("모두 이미 저장한 곳이에요.", importHint(course = false, allSaved = true))
    }

    @Test
    fun `the line under a read screenshot says what left the phone`() {
        assertEquals("휴대폰 안에서만 읽었어요. 밖으로 보낸 건 없어요.", maskNote(true, ReadRoute.LOCAL))
        assertEquals("검게 가린 사진을 AI로 보냈어요.", maskNote(true, ReadRoute.IMAGE))
        assertEquals("글자만 AI로 보냈어요.", maskNote(false, ReadRoute.TEXT))
        assertEquals(null, maskNote(false, null))
    }
}

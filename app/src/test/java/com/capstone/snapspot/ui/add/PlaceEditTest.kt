package com.capstone.snapspot.ui.add

import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.placeRegionKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaceEditTest {
    private val saved = Place(
        id = "p_1", name = "어니언 성수", address = "서울 성동구 아차산로9길 8", category = "카페", note = "빵이 맛있음",
        endDate = null, latitude = 37.5447, longitude = 127.0583, radius = 200, imageUri = "content://shot/1",
        kakaoId = "11", placeUrl = "http://place.map.kakao.com/11", createdAt = 1_000L, lastNotifiedAt = 5_000L,
    )

    @Test
    fun `the form opens with what was saved`() {
        val d = draftForEdit(saved)
        assertEquals(Stage.READY, d.stage)
        assertEquals("place", d.kind)
        assertEquals("어니언 성수", d.name)
        assertEquals("카페", d.category)
        assertEquals("빵이 맛있음", d.note)
        assertEquals("", d.endDate)
        assertEquals(Coords(37.5447, 127.0583), d.coords)
        assertEquals(200, d.radius)
        assertTrue(d.keptSpot)
    }

    @Test
    fun `an edit keeps the id, when it was saved, when it last alerted, the photo and the Kakao match`() {
        val d = draftForEdit(saved).copy(name = "어니언 성수점", category = "디저트", note = "", endDate = "2026-12-31")
        val p = editedPlace(d, saved)!!
        assertEquals("p_1", p.id)
        assertEquals(1_000L, p.createdAt)
        assertEquals(5_000L, p.lastNotifiedAt)
        assertEquals("content://shot/1", p.imageUri)
        assertEquals("11", p.kakaoId)
        assertEquals("어니언 성수점", p.name)
        assertEquals("디저트", p.category)
        assertEquals("", p.note)
        assertEquals("2026-12-31", p.endDate)
    }

    @Test
    fun `clearing the end date saves none, and a bad date is not saved`() {
        val withEnd = saved.copy(endDate = "2026-12-31")
        assertNull(editedPlace(draftForEdit(withEnd).copy(endDate = ""), withEnd)!!.endDate)
        assertNull(editedPlace(draftForEdit(withEnd).copy(endDate = "12월 말"), withEnd)!!.endDate)
    }

    @Test
    fun `moving to another Kakao place takes its match`() {
        val other = Candidate("77", "대림창고", "서울 성동구 성수이로 78", "카페", 37.541, 127.056, "http://place.map.kakao.com/77", 1.0, "keyword")
        val d = draftForEdit(saved).copy(coords = Coords(other.latitude, other.longitude), matched = other, address = other.address)
        assertFalse(d.keptSpot)
        val p = editedPlace(d, saved)!!
        assertEquals("77", p.kakaoId)
        assertEquals(37.541, p.latitude)
        assertEquals("p_1", p.id)
    }

    @Test
    fun `a pin moved by hand drops the old Kakao match`() {
        val d = draftForEdit(saved).copy(coords = Coords(37.55, 127.06))
        val p = editedPlace(d, saved)!!
        assertNull(p.kakaoId)
        assertNull(p.placeUrl)
    }

    @Test
    fun `alert regions are set again when a place moves or its radius or end changes, not for a new name`() {
        val key = placeRegionKey(saved)
        assertEquals(key, placeRegionKey(saved.copy(name = "다른 이름", category = "식당", note = "메모")))
        assertNotEquals(key, placeRegionKey(saved.copy(latitude = 37.55)))
        assertNotEquals(key, placeRegionKey(saved.copy(radius = 300)))
        assertNotEquals(key, placeRegionKey(saved.copy(endDate = "2026-12-31")))
    }

    @Test
    fun `an edit is not a duplicate of itself, but moving onto another saved place is`() {
        val other = saved.copy(id = "p_2", name = "대림창고", kakaoId = "77", latitude = 37.541, longitude = 127.056)
        val all = listOf(saved, other)
        assertNull(editDuplicate(all, editedPlace(draftForEdit(saved).copy(note = "새 메모"), saved)!!))
        val found = Candidate("77", "대림창고", "서울 성동구 성수이로 78", "카페", 37.541, 127.056, null, 1.0, "keyword")
        val moved = editedPlace(draftForEdit(saved).copy(coords = Coords(37.541, 127.056), matched = found), saved)!!
        assertEquals("p_2", editDuplicate(all, moved)?.id)
    }
}

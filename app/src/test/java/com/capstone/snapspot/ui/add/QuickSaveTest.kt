package com.capstone.snapspot.ui.add

import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.SharedPlace
import com.capstone.snapspot.core.model.Extracted
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class QuickSaveTest {
    private val base = Draft(stage = Stage.READY, kind = "place", imageUri = "file:///shots/a.jpg")
    private val coupon = base.filledFrom(
        Extracted("coupon", "스타벅스", "아메리카노 T", false, "", "", "", "", "2026-12-31"), barcode = "1234",
    )
    private val match = Candidate("k1", "어니언 성수", "서울 성동구 아차산로9길 8", "카페", 37.54, 127.05, null, 0.9, "keyword")
    private val place = base.copy(name = "어니언 성수", coords = Coords(37.54, 127.05), matched = match)

    @Test
    fun `a coupon with a brand is saved, keeping its barcode`() {
        val q = quickDecision(coupon, "c1", 0, emptyList(), emptyList())
        val saved = assertInstanceOf(Quick.SaveCoupon::class.java, q).coupon
        assertEquals("스타벅스", saved.brand)
        assertEquals("1234", saved.barcode)
        assertEquals("2026-12-31", saved.expiresAt)
    }

    @Test
    fun `a coupon without a brand waits for the user`() {
        assertEquals(Quick.Review, quickDecision(coupon.copy(brand = ""), "c1", 0, emptyList(), emptyList()))
    }

    @Test
    fun `the same coupon twice is skipped`() {
        val first = (quickDecision(coupon, "c1", 0, emptyList(), emptyList()) as Quick.SaveCoupon).coupon
        assertInstanceOf(Quick.Duplicate::class.java, quickDecision(coupon, "c2", 0, emptyList(), listOf(first)))
    }

    @Test
    fun `a confidently matched place is saved`() {
        val q = quickDecision(place, "p1", 0, emptyList(), emptyList())
        assertEquals("k1", assertInstanceOf(Quick.SavePlace::class.java, q).place.kakaoId)
    }

    @Test
    fun `a place pinned only by the geocoder, or a failed read, waits for the user`() {
        assertEquals(Quick.Review, quickDecision(place.copy(matched = null), "p1", 0, emptyList(), emptyList()))
        assertEquals(Quick.Review, quickDecision(place.copy(readError = "x"), "p1", 0, emptyList(), emptyList()))
    }

    @Test
    fun `one saved coupon opens that coupon`() {
        val q = quickDecision(coupon, "c1", 0, emptyList(), emptyList())
        val n = quickNotice(listOf(q, Quick.Review))!!
        assertEquals("기프티콘 1장을 저장했어요", n.title)
        assertEquals("스타벅스 아메리카노 T", n.body)
        assertEquals("snapspot://coupon/c1", n.link)
    }

    @Test
    fun `several saves open the map and mention skipped duplicates`() {
        val n = quickNotice(
            listOf(
                quickDecision(coupon, "c1", 0, emptyList(), emptyList()),
                quickDecision(place, "p1", 0, emptyList(), emptyList()),
                Quick.Duplicate("메가커피 아이스티"),
            ),
        )!!
        assertEquals("기프티콘 1장, 장소 1곳을 저장했어요", n.title)
        assertEquals("스타벅스 아메리카노 T · 어니언 성수\n이미 저장된 1개는 건너뛰었어요", n.body)
        assertEquals("snapspot://map", n.link)
    }

    @Test
    fun `nothing to say when everything waits for the user`() {
        assertNull(quickNotice(listOf(Quick.Review)))
    }

    @Test
    fun `only a freshly copied image offers the paste pill`() {
        val now = 10 * CLIP_FRESH_MS
        assertEquals(true, pasteableClip(true, now - 60_000, now))
        assertEquals(false, pasteableClip(false, now - 60_000, now))
        assertEquals(false, pasteableClip(true, now - CLIP_FRESH_MS - 1, now))
    }

    @Test
    fun `received places are never saved without the user`() {
        val shared = SharedImport(listOf(SharedPlace("어니언 성수", "", "카페", 37.54, 127.05, 200, null, "k1")), course = false, picked = setOf(0))
        assertEquals(Quick.Review, quickDecision(place.copy(shared = shared), "p1", 0, emptyList(), emptyList()))
        assertEquals("공유받은 장소가 있어요", reviewNotice(1, received = true).first)
        assertEquals("확인이 필요한 사진이 2장 있어요", reviewNotice(2, received = false).first)
    }
}

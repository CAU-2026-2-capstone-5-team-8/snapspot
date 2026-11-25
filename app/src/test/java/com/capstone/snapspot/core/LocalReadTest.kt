package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Extracted
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun page(vararg lines: String, barcodes: List<Barcode> = emptyList()) =
    OcrPage(1080, 2000, lines.mapIndexed { i, t -> ocrLine(t, top = i * 40) }, barcodes)

class LocalReadTest {
    /** The sample gift card in docs/samples, as ML Kit reads it. */
    private val giftCard = page(
        "11:42", "받은 선물", "교환권", "정", "중간발표 끝나고 커피 한 잔 해",
        "스타벅스", "카페 아메리카노 Tall",
        "9123 4567 8901",
        "유효기간 2026.12.31 까지 D-82", "사용처 전국 스타벅스 매장 (일부 매장 제외)", "주문번호 2610 0412 7731",
        barcodes = listOf(Barcode(Box(100, 1200, 980, 1400), "912345678901")),
    )

    @Test
    fun `a readable gift card never leaves the phone`() {
        val plan = planRead(giftCard)
        assertEquals(ReadRoute.LOCAL, plan.route)
        val e = plan.local!!
        assertEquals("coupon", e.kind)
        assertEquals("스타벅스", e.brand)
        assertEquals("카페 아메리카노 Tall", e.benefit)
        assertEquals("2026-12-31", e.endDate)
        // The barcode number, the order number and the barcode itself.
        assertEquals(3, plan.masked)
        assertFalse(plan.text.contains("9123"))
        // The number is read from the barcode on the phone and kept, not sent.
        assertEquals("912345678901", plan.barcode)
    }

    @Test
    fun `a barcode with a gift card number marks a gift card even without gift words`() {
        val plan = planRead(page("스타벅스", "카페 아메리카노 Tall", "2026.12.31", barcodes = listOf(Barcode(Box(0, 0, 10, 10), "9123 4567 8901"))))
        assertEquals(ReadRoute.LOCAL, plan.route)
        assertEquals("912345678901", plan.barcode)
    }

    @Test
    fun `a QR code holding a link is masked but is not a gift card number`() {
        val p = page("스타벅스", barcodes = listOf(Barcode(Box(0, 0, 10, 10), "https://example.com/e?id=1")))
        assertNull(giftCode(p))
        assertNull(giftCode(page("스타벅스", barcodes = listOf(Barcode(Box(0, 0, 10, 10), null)))))
        assertEquals(1, planRead(p).masked)
    }

    @Test
    fun `the product under the brand wins over a message that mentions coffee`() {
        assertEquals("카페 아메리카노 Tall", findBenefit(listOf("커피 한 잔 해", "스타벅스", "카페 아메리카노 Tall"), "스타벅스"))
    }

    @Test
    fun `a gift card without a readable product goes to Gemini as text`() {
        val plan = planRead(page("교환권", "스타벅스", "유효기간 2026.12.31 까지"))
        assertEquals(ReadRoute.TEXT, plan.route)
        assertNull(plan.local)
    }

    @Test
    fun `a place post goes as redacted text`() {
        val plan = planRead(page("cafe_lover_seoul 성수 어니언 다녀왔어요", "서울 성동구 아차산로9길 8 어니언 성수", "예약 010-1234-5678"))
        assertEquals(ReadRoute.TEXT, plan.route)
        assertTrue(plan.text.contains("[전화번호]"))
        assertFalse(plan.text.contains("010-1234"))
        assertEquals(1, plan.masked)
    }

    @Test
    fun `too little text means the masked image is needed`() {
        assertEquals(ReadRoute.IMAGE, planRead(page("ONION")).route)
        assertEquals(ReadRoute.IMAGE, planRead(page()).route)
    }

    @Test
    fun `brand names match across spacing and the longest name wins`() {
        assertEquals("메가MGC커피", findBrand("메가 MGC 커피 아이스아메리카노"))
        assertEquals("스타벅스", findBrand("스타 벅스 e-Gift"))
        assertNull(findBrand("동네 카페"))
    }

    @Test
    fun `the latest date is the expiry`() {
        assertEquals("2026-12-31", findExpiry("2026.01.01 ~ 2026.12.31"))
        assertEquals("2027-03-05", findExpiry("유효기간 2027년 3월 5일까지"))
        assertNull(findExpiry("2026.13.40"))
    }

    @Test
    fun `an empty text-only answer falls back to the image`() {
        fun ex(kind: String, brand: String = "", name: String = "", isPlace: Boolean = false) =
            Extracted(kind, brand, "", isPlace, name, "", "기타", "", null)
        assertTrue(needsImage(ex("coupon")))
        assertFalse(needsImage(ex("coupon", brand = "스타벅스")))
        assertTrue(needsImage(ex("place", isPlace = true)))
        assertFalse(needsImage(ex("place", name = "어니언 성수", isPlace = true)))
    }

    @Test
    fun `a QR code of shared places is read on the phone, whatever else is in the photo`() {
        val link = shareLink(listOf(place(id = "a", kakaoId = "1")), course = false)
        val plan = planRead(page("채팅방", "010-1234-5678", "받은 선물 스타벅스 유효기간 2026.12.31", barcodes = listOf(Barcode(Box(0, 0, 9, 9), "912345678901"), Barcode(Box(0, 0, 9, 9), link))))
        assertEquals(ReadRoute.SHARE, plan.route)
        assertEquals("", plan.text, "nothing to send")
        assertEquals(1, (plan.share as ShareRead.Places).places.size)
        assertNull(plan.barcode)
    }

    @Test
    fun `a code made before there was a page is still read on the phone`() {
        val old = "snapspot://import?v=1&d=" + "AAAA"
        assertEquals(ReadRoute.SHARE, planRead(page("장소 공유", barcodes = listOf(Barcode(Box(0, 0, 9, 9), old)))).route)
    }

    @Test
    fun `a damaged SnapSpot code is not sent to be read as a picture either`() {
        val plan = planRead(page("SnapSpot 장소 3곳", barcodes = listOf(Barcode(Box(0, 0, 9, 9), "https://cau-2026-2-capstone-5-team-8.github.io/course/#2.AAAA"))))
        assertEquals(ReadRoute.SHARE, plan.route)
        assertEquals(ShareRead.Broken, plan.share)
    }

    @Test
    fun `any other QR code changes nothing`() {
        val lines = arrayOf("이번 주말 성수동 팝업", "서울 성동구 연무장길 45")
        val qr = listOf(Barcode(Box(0, 0, 9, 9), "https://example.com/popup"))
        assertEquals(ReadRoute.TEXT, planRead(page(*lines, barcodes = qr)).route)
        assertNull(planRead(page(*lines, barcodes = qr)).share)
    }

    @Test
    fun `a photo of the share screen with an unreadable code is not sent`() {
        val plan = planRead(page("코스 공유", "받는 사람은 SnapSpot의 카메라나 갤러리로 이 OR을 넣으면 돼요.", "이름, 주소, 위치, 분류, 종료일, 알림 반경만 담겨요. 사진, 메모, 기프티콘은 담", "기지 않아요.", "1 연무장길 파스타", "서울 성동구 성수동2가"))
        assertEquals(ReadRoute.SHARE, plan.route)
        assertEquals(ShareRead.Broken, plan.share)
        assertEquals("", plan.text)
    }

    @Test
    fun `posts that mention sharing, QR codes or a gallery are read as usual`() {
        for (line in listOf("QR을 찍으면 성수동 팝업 사전예약", "갤러리로 변신한 성수동 창고 카페", "카메라나 갤러리로 인증샷을 올려 주세요 성수 팝업", "기프티콘은 담당자에게 문의해 주세요")) {
            assertEquals(ReadRoute.TEXT, planRead(page(line, "서울 성동구 연무장길 45")).route, line)
        }
    }
}

package com.capstone.snapspot.core

import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.zip.Deflater

class ShareCodeTest {
    private val onion = place(id = "a", kakaoId = "1234567").copy(note = "엄마랑 가기", imageUri = "file:///shots/x.jpg", lastNotifiedAt = 5, radius = 300, endDate = "2026-12-31")
    private val noKakao = place(id = "b", name = "골목 끝 작은 전시", category = "전시", latitude = 37.5412, longitude = 127.0561)

    /** Ten places as long as real Seongsu ones, all with different addresses. */
    private val ten = listOf(
        Triple("OWF STUDIO(오우프스튜디오)", "서울 성동구 성수동2가 309-152", "전시관"),
        Triple("에스팩토리 A동", "서울 성동구 연무장15길 11", "복합문화공간"),
        Triple("대림창고갤러리", "서울 성동구 성수이로 78", "카페"),
        Triple("어니언 성수", "서울 성동구 아차산로9길 8", "제과,베이커리"),
        Triple("누데이크 성수 플래그십스토어", "서울 성동구 성수이로7길 26", "디저트카페"),
        Triple("블루보틀 성수 카페", "서울 성동구 아차산로 7", "커피전문점"),
        Triple("소문난성수감자탕", "서울 성동구 연무장길 45", "감자탕"),
        Triple("LCDC SEOUL", "서울 성동구 연무장17길 10", "문화시설"),
        Triple("디올 성수 컨셉 스토어", "서울 성동구 연무장5길 7", "패션"),
        Triple("서울숲 갤러리아포레 더페이지갤러리", "서울 성동구 서울숲2길 32-14", "갤러리,화랑"),
    ).mapIndexed { i, (name, address, category) ->
        place(id = "p$i", name = name, category = category, latitude = 37.54 + i * 0.00137, longitude = 127.05 + i * 0.00091, kakaoId = "${749898900L + i * 51_733_217L}")
            .copy(address = address, endDate = if (i % 3 == 0) "2026-12-${10 + i}" else null)
    }

    private fun places(link: String) = readShare(link) as ShareRead.Places

    @Test
    fun `places come back in order with what the receiver needs`() {
        val got = places(shareLink(listOf(onion, noKakao), course = false))
        assertFalse(got.course)
        assertEquals(listOf("어니언 성수", "골목 끝 작은 전시"), got.places.map { it.name })
        val p = got.places[0]
        assertEquals("서울 성동구 아차산로9길 8", p.address)
        assertEquals(300, p.radius)
        assertEquals("2026-12-31", p.endDate)
        assertEquals("1234567", p.kakaoId)
        assertTrue(distanceMeters(Coords(onion.latitude, onion.longitude), Coords(p.latitude, p.longitude)) < 2.0)
        assertNull(got.places[1].kakaoId)
    }

    @Test
    fun `a course says its order is the visiting order`() {
        assertTrue(places(shareLink(listOf(noKakao, onion), course = true)).course)
    }

    @Test
    fun `notes, photos and when the sender was there are never in the link`() {
        val other = onion.copy(note = "", imageUri = null, lastNotifiedAt = null, createdAt = 99, id = "zzz")
        assertEquals(shareLink(listOf(other), course = false), shareLink(listOf(onion), course = false))
    }

    @Test
    fun `a received place is saved without a photo and opens Kakao's own page`() {
        val p = places(shareLink(listOf(onion), course = false)).places[0].toPlace("p_1", 7)
        assertNull(p.imageUri)
        assertEquals("", p.note)
        assertNull(p.lastNotifiedAt)
        assertEquals("http://place.map.kakao.com/1234567", p.placeUrl)
        assertEquals(7, p.createdAt)
    }

    @Test
    fun `a received place already saved is recognized`() {
        val got = places(shareLink(listOf(onion, noKakao), course = false)).places
        assertEquals("mine", got[0].savedIn(listOf(onion.copy(id = "mine", name = "내가 바꾼 이름")))?.id)
        assertEquals("mine", got[1].savedIn(listOf(noKakao.copy(id = "mine")))?.id, "no Kakao id: the same name within 50m")
        assertNull(got[1].savedIn(listOf(onion)))
    }

    @Test
    fun `at most ten places go in`() {
        assertEquals(MAX_SHARE, places(shareLink(ten + ten.map { it.copy(kakaoId = it.kakaoId + "1") }, course = false)).places.size)
    }

    @Test
    fun `other codes are not links, cut or foreign ones are refused`() {
        assertNull(readShare("8801234567890"))
        assertNull(readShare("https://example.com/import?v=1&d=abc"))
        val link = shareLink(listOf(onion), course = false)
        assertEquals(ShareRead.Broken, readShare(link.dropLast(10)))
        assertEquals(ShareRead.Broken, readShare("snapspot://import?v=1&d="))
        assertEquals(ShareRead.Broken, readShare("snapspot://import?v=1&d=####"))
        assertEquals(ShareRead.Broken, readShare(pack("x\n이름")))
        assertEquals(ShareRead.TooNew, readShare(link.replace("v=1", "v=2")))
    }

    @Test
    fun `values that cannot be right are dropped or put back in range`() {
        assertEquals(ShareRead.Broken, readShare(pack("p\n\t주소\t카페\t3754000\t12705000\t200\t\t")), "no name")
        assertEquals(ShareRead.Broken, readShare(pack("p\n이름\t주소\t카페\t99999999\t12705000\t200\t\t")), "off the map")
        val p = places(pack("p\n이름\t주소\t\t3754000\t12705000\t99999\t2026-99-99\thttps://evil.example")).places[0]
        assertEquals(200, p.radius)
        assertEquals("기타", p.category)
        assertNull(p.endDate)
        assertNull(p.kakaoId)
        assertNull(p.toPlace("p", 0).placeUrl)
    }

    @Test
    fun `a code that unpacks to far more than a real one is refused`() {
        val bomb = pack("p\n" + "가".repeat(200_000))
        assertTrue(bomb.length < 2_000)
        assertEquals(ShareRead.Broken, readShare(bomb))
    }

    @Test
    fun `ten real places fit a code that can be photographed, and the code reads back`() {
        val link = shareLink(ten, course = true)
        val qr = qrMatrix(link)!!
        println("QR: ${ten.size} places = ${link.length} characters, ${qr.size} squares a side")
        // A photo is scaled to 1024px wide: at half the photo's width, each square still gets 4 pixels.
        assertTrue(512 / (qr.size + 2 * QR_QUIET) >= 4, "${qr.size} squares a side")
        assertEquals(link, scan(qr))
    }

    @Test
    fun `text too long for any QR code has no matrix`() {
        assertNull(qrMatrix("x".repeat(5_000)))
    }

    private fun pack(body: String): String {
        val d = Deflater(9, true).apply { setInput(body.toByteArray()); finish() }
        val buf = ByteArray(8_192)
        val n = d.deflate(buf)
        return "snapspot://import?v=1&d=" + Base64.getUrlEncoder().withoutPadding().encodeToString(buf.copyOf(n))
    }

    /** Reads the matrix with ZXing's own reader, drawn at 4 pixels a square. */
    private fun scan(qr: QrMatrix): String {
        val side = (qr.size + 2 * QR_QUIET) * 4
        val source = object : LuminanceSource(side, side) {
            private fun lum(x: Int, y: Int): Byte {
                val i = x / 4 - QR_QUIET
                val j = y / 4 - QR_QUIET
                return if (i in 0 until qr.size && j in 0 until qr.size && qr[i, j]) 0 else -1
            }
            override fun getRow(y: Int, row: ByteArray?) = ByteArray(side) { lum(it, y) }
            override fun getMatrix() = ByteArray(side * side) { lum(it % side, it / side) }
        }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }
}

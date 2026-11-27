package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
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
import kotlin.random.Random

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

    /** Ten more of the same kind, for codes that hold more than ten. */
    private val more = listOf(
        Triple("성수연방", "서울 성동구 성수이로14길 14", "복합문화공간"),
        Triple("포인트오브뷰 성수", "서울 성동구 연무장길 18", "문구,팬시"),
        Triple("카페 할아버지공장", "서울 성동구 성수이로7길 9", "카페"),
        Triple("성수족발", "서울 성동구 아차산로7길 7", "족발,보쌈"),
        Triple("로우키 성수", "서울 성동구 연무장길 30", "커피전문점"),
        Triple("메가박스 성수", "서울 성동구 왕십리로 50", "영화관"),
        Triple("탬버린즈 성수 플래그십", "서울 성동구 연무장길 9", "화장품"),
        Triple("자연도소금빵 성수", "서울 성동구 연무장7길 3", "베이커리"),
        Triple("성수 사진전", "서울 성동구 성수동1가 685-1", "전시"),
        Triple("향수 팝업스토어", "서울 성동구 성수동2가 277-17", "팝업스토어"),
    ).mapIndexed { i, (name, address, category) ->
        place(id = "q$i", name = name, category = category, latitude = 37.5421 + i * 0.00137, longitude = 127.0483 + i * 0.00091, kakaoId = "${1267231070L + i * 51_733_217L}")
            .copy(address = address, endDate = if (i % 3 == 0) "2026-12-${20 + i}" else null)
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

    /** Every place a stop: 40 minutes there, 10 to the next. */
    private fun times(n: Int, meal: Map<Int, StopTime> = emptyMap()) =
        CourseTimes(10 * 60 + 30, 10 * (n - 1), List(n) { i -> meal[i] ?: StopTime(i * 50, 40) })

    @Test
    fun `a course's times come back with it`() {
        val t = times(2, mapOf(1 to StopTime(65, 60, "점심", moved = true)))
        assertEquals(t, places(shareLink(listOf(onion, noKakao), course = true, times = t)).times)
        val reached = t.copy(stops = listOf(t.stops[0], StopTime(450, 60, "저녁")))
        assertEquals(reached, places(shareLink(listOf(onion, noKakao), course = true, times = reached)).times)
        val early = t.copy(startMinute = 5)
        assertEquals(early, places(shareLink(listOf(onion, noKakao), course = true, times = early)).times, "five past midnight")
    }

    @Test
    fun `places that are not a course have no times`() {
        assertNull(places(shareLink(listOf(onion, noKakao), course = true)).times)
        assertNull(places(shareLink(listOf(onion, noKakao), course = false, times = times(2))).times)
        assertNull(places(shareLink(listOf(onion, noKakao), course = true, times = times(3))).times, "not one per place")
    }

    @Test
    fun `a timetable that cannot be right is dropped, the places are kept`() {
        val place = "이름\t주소\t카페\t3754000\t12705000\t200\t\t"
        for ((head, time) in listOf("c\t2500\t10" to "0\t40", "c\t1030\t10" to "0", "c\t1030\t10" to "-5\t40", "c\t1030\t10" to "9999\t40", "c" to "0\t40", "p\t1030\t10" to "0\t40")) {
            val got = places(pack("$head\n$place\t$time\t"))
            assertEquals(1, got.places.size, "$head $time")
            assertNull(got.times, "$head $time")
        }
        assertEquals(listOf(StopTime(0, 40)), places(pack("c\t1030\t10\n$place\t0\t40\tx")).times?.stops, "an unknown meal is none")
        assertNull(places(pack("c\t1030\t99999\n$place\t0\t40\t")).times?.walkMinutes)
    }

    @Test
    fun `a timetable longer than a day or out of order is dropped, the places are kept`() {
        fun two(first: String, second: String) =
            places(pack("c\t1030\t10\n이름1\t주소\t카페\t3754000\t12705000\t200\t\t\t$first\t\n이름2\t주소\t카페\t3754100\t12705000\t200\t\t\t$second\t"))
        assertEquals(listOf(StopTime(0, 40), StopTime(1400, 40)), two("0\t40", "1400\t40").times?.stops, "just a day")
        for ((first, second) in listOf("0\t40" to "1440\t600", "0\t40" to "1400\t41", "0\t40" to "39\t40", "50\t40" to "0\t40")) {
            val got = two(first, second)
            assertEquals(2, got.places.size, "$first $second")
            assertNull(got.times, "$first $second")
        }
        assertNull(places(pack("c\t1030\t10\n이름\t주소\t카페\t3754000\t12705000\t200\t\t\t1440\t600\t")).times)
    }

    @Test
    fun `the times the app works out are always read back`() {
        val long = ten.map { it.copy(category = "술집") }
        val zone = java.time.ZoneId.of("Asia/Seoul")
        for (start in listOf(NOW, NOW + 29_999, NOW + 30_001, NOW + 59_999)) for (walk in listOf(null, 0, 1_234, 7_777)) {
            val t = courseTimes(long, start, walk, emptyList(), zone)!!
            assertEquals(t, places(shareLink(long, course = true, times = t)).times, "$start $walk")
        }
    }

    /** Made by the script the page was tested with, not by [shareLink]: what the page reads and the app reads stay the same. */
    @Test
    fun `a link of the page's own format is read`() {
        val got = places(PAGE_SAMPLE)
        assertEquals(listOf("대림창고", "에스팩토리 A동", "소문난성수감자탕"), got.places.take(3).map { it.name })
        assertEquals(5, got.places.size)
        assertEquals(10 * 60 + 30, got.times?.startMinute)
        assertEquals(21, got.times?.walkMinutes)
        assertEquals(StopTime(112, 60, "점심", moved = true), got.times?.stops?.get(2))
        assertEquals(StopTime(224, 40), got.times?.stops?.get(4))
    }

    @Test
    fun `the page's button and the codes made before the page open the same places`() {
        val link = shareLink(listOf(onion, noKakao), course = true, times = times(2))
        val data = link.substringAfter("#2.")
        assertEquals(readShare(link), readShare("snapspot://import?v=2&d=$data"))
        assertEquals("이름", places(pack("p\n이름\t주소\t카페\t3754000\t12705000\t200\t\t")).places.single().name)
    }

    @Test
    fun `one changed letter is refused, not read as other places`() {
        val link = shareLink(listOf(onion, noKakao), course = true, times = times(2))
        val from = link.indexOf("#2.") + 3
        for (i in from until link.length) {
            val other = if (link[i] == 'A') 'B' else 'A'
            val changed = link.replaceRange(i, i + 1, other.toString())
            val got = readShare(changed)
            // The last letter's spare bits may not matter; anything read must be exactly what was sent.
            assertTrue(got == ShareRead.Broken || got == readShare(link), "letter $i")
        }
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
    fun `at most MAX_SHARE places go in`() {
        val thirty = ten + ten.map { it.copy(kakaoId = it.kakaoId + "1") } + ten.map { it.copy(kakaoId = it.kakaoId + "2") }
        assertEquals(MAX_SHARE, places(shareLink(thirty, course = false)).places.size)
    }

    @Test
    fun `other codes are not links, cut or foreign ones are refused`() {
        assertNull(readShare("8801234567890"))
        assertNull(readShare("https://example.com/import?v=1&d=abc"))
        assertNull(readShare("https://cau-2026-2-capstone-5-team-8.github.io/other/#2.AAAA"))
        assertNull(readShare("https://cau-2026-2-capstone-5-team-8.github.io.evil.example/course/#2.AAAA"))
        val link = shareLink(listOf(onion), course = false)
        assertTrue(link.startsWith("https://cau-2026-2-capstone-5-team-8.github.io/course/#2."))
        assertEquals(ShareRead.Broken, readShare(link.dropLast(10)))
        assertEquals(ShareRead.Broken, readShare(link.substringBefore("#")))
        assertEquals(ShareRead.Broken, readShare("${link}AAAA"))
        assertEquals(ShareRead.Broken, readShare(link.replace("#2.", "#1.")))
        assertEquals(ShareRead.Broken, readShare("snapspot://import?v=1&d="))
        assertEquals(ShareRead.Broken, readShare("snapspot://import?v=1&d=####"))
        assertEquals(ShareRead.Broken, readShare(pack("x\n이름")))
        assertEquals(ShareRead.TooNew, readShare(link.replace("#2.", "#3.")))
        assertEquals(ShareRead.TooNew, readShare("snapspot://import?v=3&d=${link.substringAfter("#2.")}"))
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
        val link = shareLink(ten, course = true, times = times(10, mapOf(6 to StopTime(312, 60, "저녁", moved = true))))
        val qr = shareQr(link)!!
        println("QR: ${ten.size} places = ${link.length} characters, ${qr.size} squares a side")
        // A photo is scaled to 1024px wide: at half the photo's width, each square still gets 4 pixels.
        assertTrue(512 / (QR_MAX_SIDE + 2 * QR_QUIET) >= 4)
        assertEquals(link, scan(qr))
    }

    @Test
    fun `places go in while the code can still be photographed`() {
        val twenty = ten + more
        fun course(ps: List<Place>) = shareLink(ps, course = true, times = times(ps.size))
        val n = placesThatFit(twenty) { course(it) }
        val link = course(twenty.take(n))
        val qr = shareQr(link)!!
        println("QR: $n Seongsu places fit one code, ${qr.size} squares a side")
        assertTrue(n in 11 until MAX_SHARE, "$n places")
        assertEquals(link, scan(qr))
        assertNull(shareQr(course(twenty.take(n + 1))), "one more is too many")
    }

    @Test
    fun `long names leave room for fewer places, short ones for the most`() {
        val r = Random(1)
        fun words(n: Int) = String(CharArray(n) { (0xAC00 + r.nextInt(11_172)).toChar() })
        val long = ten.map { it.copy(name = words(60), address = words(100), category = words(30)) }
        assertTrue(placesThatFit(long) { shareLink(it, course = false) } in 1..3)
        val short = List(MAX_SHARE + 5) { i -> place(id = "s$i", name = "카페$i", latitude = 37.54 + i * 0.001).copy(address = "") }
        assertEquals(MAX_SHARE, placesThatFit(short) { shareLink(it, course = false) })
    }

    @Test
    fun `text too long for any QR code has no matrix`() {
        assertNull(qrMatrix("x".repeat(5_000)))
    }

    /** A code of the first version. */
    private fun pack(body: String): String {
        val d = Deflater(9, true).apply { setInput(body.toByteArray()); finish() }
        val buf = ByteArray(8_192)
        val n = d.deflate(buf)
        return "snapspot://import?v=1&d=" + Base64.getUrlEncoder().withoutPadding().encodeToString(buf.copyOf(n))
    }

    private companion object {
        const val PAGE_SAMPLE =
            "https://cau-2026-2-capstone-5-team-8.github.io/course/#2.eNp9kc1Kw0AUhde3T5EXKMy9mZlMllLdFVyIT-CLlBpKsUW7sH8SS4VaFLKIGCGCvlDm5h2aSaoilO5mMXzfOfdcAQpfA" +
            "GHLjnt2-8Xpd_G-Bo5ifsg9jt7s3bL4SNyLhwt-zOxT7AUG-DMrbxfgB0piQIAUCKVlCCQEACKZ0IQh-iBACmjxfMI3m3L8Wg7Wdpt4JxX1gGOe2iTj1TOqIs89ROB1xKO4yHq1iAw2IhOKWkSCdBu" +
            "pXXlQaWWEoVCD1KCdczC2SW77cRO9SCe8mpTX0yNeZ5UK_r7WVlSNteI39Vw_p-i2up3Tjndxdn7ZPdYmqNsIqOKUy_uqEEeb5nIkarRG-Ys2Pvgu_SyzoyHP8v3lD_CnEacv3E-rRUJn-DeKDMT-V" +
            "vSDJpJujB1g79uh"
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

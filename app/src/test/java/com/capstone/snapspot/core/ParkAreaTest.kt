package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParkAreaTest {
    private val park = "여행 > 공원 > 도시근린공원"
    private fun doc(name: String, path: String = park, lat: Double = 37.5, lng: Double = 127.0) =
        KakaoDoc(id = name, place_name = name, category_name = path, address_name = "", road_address_name = "", x = lng.toString(), y = lat.toString())

    private fun table(vararg rows: CityPark): (String, Coords) -> CityPark? = { _, _ -> rows.firstOrNull() }

    @Test
    fun `a tiny park is dropped, a small one keeps half, a big one keeps all whatever its name`() {
        val small = CityPark("역삼까치공원", Coords(37.5, 127.0), 987.0, "어린이공원")
        val big = CityPark("어린이대공원", Coords(37.5, 127.0), 530_000.0, "근린공원")
        assertEquals(0.0, parkWeight(doc("역삼까치공원"), table(small)))
        assertEquals(1.0, parkWeight(doc("서울어린이대공원"), table(big)))
        assertEquals(0.0, parkWeight(doc("어딘가공원"), table(CityPark("어딘가", Coords(37.5, 127.0), 1_200.0, "근린공원"))))
        assertEquals(SMALL_PARK, parkWeight(doc("중간공원"), table(CityPark("중간", Coords(37.5, 127.0), 2_400.0, "근린공원"))))
    }

    @Test
    fun `without a table row the name words and the plain park kind decide`() {
        assertEquals(0.0, parkWeight(doc("성수2마을마당", "여행 > 공원"), table()))
        assertEquals(0.0, parkWeight(doc("이태원어린이놀이터", "여행 > 공원"), table()))
        assertEquals(1.0, parkWeight(doc("서울어린이대공원"), table()))
        assertEquals(PLAIN_PARK, parkWeight(doc("라틴아메리카공원", "여행 > 공원"), table()))
        assertEquals(1.0, parkWeight(doc("서울숲"), table()))
        assertEquals(1.0, parkWeight(doc("대림창고", "음식점 > 카페"), table()))
    }

    @Test
    fun `the bundled table matches by name nearby and not a smaller park with a similar name`() {
        assertTrue(ParkTable.size > 10_000)
        // 탑골공원, 종로: a 근린공원 of about 14,800㎡ in the table.
        val tapgol = ParkTable.match("탑골공원", Coords(37.5711, 126.9883))
        assertNotNull(tapgol)
        assertTrue(!tapgol!!.isSmall())
        // Far from every row: nothing.
        assertNull(ParkTable.match("탑골공원", Coords(35.0, 129.5)))
    }

    @Test
    fun `park keys drop spaces, brackets and the park ending`() {
        assertEquals("평화의", parkKey("평화의 공원(난지)"))
        assertEquals("월천", parkKey("월천근린공원"))
    }
}

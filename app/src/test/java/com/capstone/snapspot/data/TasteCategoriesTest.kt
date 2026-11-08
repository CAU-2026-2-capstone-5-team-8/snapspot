package com.capstone.snapspot.data

import com.capstone.snapspot.core.model.Place
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class TasteCategoriesTest {
    @TempDir
    lateinit var dir: File

    private fun place(id: String, category: String) = Place(id, id, "", category, "", null, 37.5, 127.0, 200, null, createdAt = 0)

    @Test
    fun `looks each place up once, remembers misses, survives a restart`() = runTest {
        val asked = mutableListOf<String>()
        val lookup: suspend (Place) -> String? = { p -> asked += p.id; if (p.id == "a") "음식점 > 술집 > 칵테일바" else null }
        val places = listOf(place("a", "술집"), place("b", "디저트"))
        val first = TasteCategories(dir).saves(places, lookup)
        assertEquals(listOf("음식점 > 술집 > 칵테일바", "디저트"), first.map { it.path })
        TasteCategories(dir).saves(places, lookup)
        assertEquals(listOf("a", "b"), asked)
    }

    @Test
    fun `many new places are looked up together, at most 8 at a time`() = runTest {
        var inFlight = 0
        var most = 0
        val lookup: suspend (Place) -> String? = {
            inFlight++
            most = maxOf(most, inFlight)
            kotlinx.coroutines.delay(100)
            inFlight--
            "여행 > 공원"
        }
        val places = (1..20).map { place("p$it", "공원") }
        val out = TasteCategories(dir).saves(places, lookup)
        assertEquals(20, out.count { it.path == "여행 > 공원" })
        assertEquals(8, most)
    }

    @Test
    fun `a failed lookup is asked again next time, the short category stands in`() = runTest {
        var fail = true
        val lookup: suspend (Place) -> String? = { if (fail) throw java.io.IOException("offline") else "여행 > 공원" }
        val c = TasteCategories(dir)
        assertEquals("공원", c.saves(listOf(place("a", "공원")), lookup).single().path)
        fail = false
        assertEquals("여행 > 공원", c.saves(listOf(place("a", "공원")), lookup).single().path)
    }

    @Test
    fun `a known path is kept without asking, deleted places are forgotten`() = runTest {
        val c = TasteCategories(dir)
        c.put("s", "음식점 > 카페 > 테마카페 > 디저트카페")
        assertEquals("음식점 > 카페 > 테마카페 > 디저트카페", c.saves(listOf(place("s", "디저트카페"))) { error("묻지 않아야 해요") }.single().path)
        c.saves(emptyList()) { null }
        assertEquals("디저트카페", TasteCategories(dir).saves(listOf(place("s", "디저트카페"))) { null }.single().path)
    }
}

package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TasteCategoryTest {
    private val dessert = "음식점 > 카페 > 테마카페 > 디저트카페"

    @Test
    fun `the same path is 1, sharing more levels from the top scores higher`() {
        assertEquals(1.0, categorySimilarity(dessert, dessert))
        assertEquals(0.5, categorySimilarity(dessert, "음식점 > 카페"))
        assertEquals(0.25, categorySimilarity(dessert, "음식점 > 술집 > 칵테일바"), 1e-9)
        assertEquals(0.0, categorySimilarity(dessert, "문화,예술 > 문화시설 > 미술관"))
    }

    @Test
    fun `a short category gets half credit when a level contains it or it contains a level`() {
        assertEquals(0.5, categorySimilarity("디저트", dessert))
        assertEquals(0.5, categorySimilarity("전시", "문화,예술 > 문화시설 > 전시관"))
        assertEquals(0.0, categorySimilarity("술집", dessert))
    }

    @Test
    fun `a one-level Kakao path is a path, not a short category`() {
        assertEquals(0.5, categorySimilarity("음식점", "음식점 > 카페"))
    }

    @Test
    fun `empty paths score 0`() {
        assertEquals(0.0, categorySimilarity("", dessert))
        assertEquals(0.0, categorySimilarity(dessert, ""))
    }

    @Test
    fun `a user with two tastes keeps both near the top`() {
        val saved = listOf(dessert, dessert, "음식점 > 술집 > 칵테일바", "음식점 > 술집 > 칵테일바")
        val ranked = rankByCategory(
            saved,
            listOf("디저트" to dessert, "바" to "음식점 > 술집 > 칵테일바", "분식" to "음식점 > 분식", "공원" to "여행 > 공원"),
            k = 2,
        )
        assertEquals(setOf("디저트", "바"), ranked.take(2).map { it.item }.toSet())
        assertTrue(ranked[0].lift > 0.5 && ranked[1].lift > 0.5)
    }
}

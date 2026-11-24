package com.capstone.snapspot.data

import com.capstone.snapspot.core.DISLIKE_DAYS
import com.capstone.snapspot.core.Suggestion
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class TasteDislikesTest {
    @TempDir
    lateinit var dir: File
    private val now = 1_800_000_000_000L
    private val day = 24L * 3600 * 1000

    @Test
    fun `a dislike keeps the place's name across a restart`() = runTest {
        TasteDislikes(dir).add(SUGGESTION, now)
        val d = TasteDislikes(dir).all().single()
        assertEquals("1", d.kakaoId)
        assertEquals("누데이크", d.name)
    }

    @Test
    fun `taking one back or clearing is published and stored`() = runTest {
        val store = TasteDislikes(dir)
        store.add(SUGGESTION, now)
        store.add(SUGGESTION.copy(kakaoId = "2", name = "대림창고"), now)
        store.remove("1")
        assertEquals(listOf("2"), store.state.value.map { it.kakaoId })
        assertEquals(listOf("2"), TasteDislikes(dir).all().map { it.kakaoId })
        store.clear()
        assertEquals(0, store.state.value.size)
        assertEquals(0, TasteDislikes(dir).all().size)
    }

    @Test
    fun `a file written before names were kept reads with a blank name`() {
        File(dir, "taste-dislikes.json").writeText("""[{"kakaoId":"9","path":"음식점 > 카페","at":5}]""")
        val d = TasteDislikes(dir).all().single()
        assertEquals("9", d.kakaoId)
        assertEquals("", d.name)
    }

    @Test
    fun `adding drops entries past their days`() = runTest {
        val store = TasteDislikes(dir)
        store.add(SUGGESTION, now - (DISLIKE_DAYS + 1) * day)
        store.add(SUGGESTION.copy(kakaoId = "2"), now)
        assertEquals(listOf("2"), store.all().map { it.kakaoId })
    }
}

private val SUGGESTION = Suggestion(
    kakaoId = "1", name = "누데이크", category = "디저트카페", path = "음식점 > 카페 > 디저트카페", address = "서울 성동구 성수이로7길 26",
    latitude = 37.54, longitude = 127.05, placeUrl = null, meters = 120.0,
)

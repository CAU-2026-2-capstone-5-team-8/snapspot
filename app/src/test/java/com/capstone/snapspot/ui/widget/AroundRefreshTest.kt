package com.capstone.snapspot.ui.widget

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.place
import com.capstone.snapspot.data.WindowState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AroundRefreshTest {
    @Test
    fun `the live fix refreshes only when it moves about 100 m`() = runTest {
        val places = MutableStateFlow<List<Place>>(listOf(place()))
        val window = MutableStateFlow<WindowState?>(null)
        val here = MutableStateFlow<Coords?>(Coords(37.54470, 127.05820))
        var calls = 0
        val job = refreshAroundOn(places, window, here, debounceMs = 100) { calls++ }
        advanceUntilIdle()
        val start = calls
        here.value = Coords(37.54471, 127.05821) // ~1 m: GPS jitter
        advanceUntilIdle()
        assertEquals(start, calls)
        here.value = Coords(37.54670, 127.05820) // ~220 m
        advanceUntilIdle()
        assertEquals(start + 1, calls)
        job.cancel()
    }

    @Test
    fun `a new plan or a new place refreshes`() = runTest {
        val places = MutableStateFlow<List<Place>>(emptyList())
        val window = MutableStateFlow<WindowState?>(null)
        val here = MutableStateFlow<Coords?>(null)
        var calls = 0
        val job = refreshAroundOn(places, window, here, debounceMs = 100) { calls++ }
        advanceUntilIdle()
        val start = calls
        window.value = WindowState(at = 5, here = Coords(37.0, 127.0), slots = 0, byGroup = emptyMap(), branches = emptyMap(), requests = 0)
        advanceUntilIdle()
        places.value = listOf(place())
        advanceUntilIdle()
        assertEquals(start + 2, calls)
        job.cancel()
    }

    @Test
    fun `an edited name or kind refreshes, a new alert time does not`() = runTest {
        val places = MutableStateFlow(listOf(place(id = "p", name = "대림창고", category = "카페")))
        val window = MutableStateFlow<WindowState?>(null)
        val here = MutableStateFlow<Coords?>(null)
        var calls = 0
        val job = refreshAroundOn(places, window, here, debounceMs = 100) { calls++ }
        advanceUntilIdle()
        val start = calls
        places.value = listOf(places.value[0].copy(name = "대림창고 갤러리"))
        advanceUntilIdle()
        places.value = listOf(places.value[0].copy(category = "전시"))
        advanceUntilIdle()
        assertEquals(start + 2, calls)
        places.value = listOf(places.value[0].copy(lastNotifiedAt = 9_000L))
        advanceUntilIdle()
        assertEquals(start + 2, calls)
        job.cancel()
    }
}

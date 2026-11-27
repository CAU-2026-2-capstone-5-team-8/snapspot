package com.capstone.snapspot.ui.share

import com.capstone.snapspot.core.CourseStart
import com.capstone.snapspot.core.MealFit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ShareRouteTest {
    private fun args(route: String): (String) -> String {
        val given = route.substringAfter("?").split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
        return { given[it].orEmpty() }
    }

    @Test
    fun `a course keeps its start across the route`() {
        for (start in listOf(
            CourseStart(1_795_621_000_000, 1260, listOf(MealFit("p_abc", "점심"), MealFit("p_d", "저녁"))),
            CourseStart(0, null, emptyList()),
        )) {
            assertEquals(start, sharedStart(args(shareRoute(listOf("p_abc", "p_d"), start))))
        }
        assertEquals("p_abc,p_d", args(shareRoute(listOf("p_abc", "p_d"), CourseStart(1)))("ids"))
    }

    @Test
    fun `places are not a course`() {
        assertEquals("share?ids=p_abc", shareRoute(listOf("p_abc"), null))
        assertNull(sharedStart(args(shareRoute(listOf("p_abc"), null))))
    }

    @Test
    fun `a meal that is no longer known is dropped`() {
        assertEquals(CourseStart(1, null, emptyList()), sharedStart { mapOf("at" to "1", "meals" to "p:9,q,,r:x")[it].orEmpty() })
        assertEquals("", args(shareRoute(listOf("p"), CourseStart(1, 2, listOf(MealFit("p", "야식")))))("meals"))
    }
}

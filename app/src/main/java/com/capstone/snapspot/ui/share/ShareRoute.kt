/** How the share screen is opened: its arguments survive the app being killed in the background. */
package com.capstone.snapspot.ui.share

import com.capstone.snapspot.core.CourseStart
import com.capstone.snapspot.core.MEAL_WINDOWS
import com.capstone.snapspot.core.MealFit

const val SHARE_ROUTE = "share?ids={ids}&at={at}&walk={walk}&meals={meals}"

/** [start] null: places, not a course. A meal is written as its position, so that nothing needs escaping. */
fun shareRoute(ids: List<String>, start: CourseStart?): String {
    val route = "share?ids=${ids.joinToString(",")}"
    if (start == null) return route
    val meals = start.movedMeals.mapNotNull { fit ->
        MEAL_WINDOWS.indexOfFirst { it.name == fit.meal }.takeIf { it >= 0 }?.let { "${fit.placeId}:$it" }
    }
    return "$route&at=${start.startAt}&walk=${start.walkSeconds ?: ""}&meals=${meals.joinToString(",")}"
}

/** The course's start from the route's arguments; null for places. */
fun sharedStart(arg: (String) -> String): CourseStart? = arg("at").toLongOrNull()?.let { at ->
    CourseStart(
        at, arg("walk").toIntOrNull(),
        arg("meals").split(",").mapNotNull { pair ->
            val meal = MEAL_WINDOWS.getOrNull(pair.substringAfterLast(":", "").toIntOrNull() ?: -1) ?: return@mapNotNull null
            MealFit(pair.substringBeforeLast(":"), meal.name)
        },
    )
}

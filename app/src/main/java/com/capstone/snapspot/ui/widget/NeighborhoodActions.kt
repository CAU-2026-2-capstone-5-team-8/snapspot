package com.capstone.snapspot.ui.widget

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.nextPage
import com.capstone.snapspot.core.prevPage
import java.util.Locale

/** The 동네 widget's medium pages, in order. */
internal enum class NeighborhoodPage { COURSE, NEAR, SUGGEST }

/** Which [NeighborhoodPage] a 동네 widget shows (its ordinal), per widget instance. Only this widget uses it. */
private val neighborhoodPageKey = intPreferencesKey("neighborhood_page")

private fun neighborhoodPage(stored: Int?): NeighborhoodPage =
    NeighborhoodPage.entries.getOrElse(stored ?: 0) { NeighborhoodPage.COURSE }

@Composable
internal fun currentNeighborhoodPage(): NeighborhoodPage = neighborhoodPage(currentState(neighborhoodPageKey))

private fun Preferences.pageOrdinal() = neighborhoodPage(this[neighborhoodPageKey]).ordinal

/** Writes this widget instance's state, then redraws it. */
private suspend fun edit(ctx: Context, id: GlanceId, f: (MutablePreferences) -> Unit) {
    updateAppWidgetState(ctx, id) { prefs -> f(prefs) }
    NearbyWidget().update(ctx, id)
}

internal fun neighborhoodGoTo(page: Int): Action =
    actionRunCallback<NeighborhoodGoToPage>(actionParametersOf(WidgetParams.target to page))

/** A page dot: jump to page [WidgetParams.target]. */
class NeighborhoodGoToPage : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val target = parameters[WidgetParams.target] ?: return
        edit(context, glanceId) { it[neighborhoodPageKey] = neighborhoodPage(target).ordinal }
    }
}

/** The right edge of the medium widget: the next page, wrapping around. */
class NeighborhoodNextPage : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        edit(context, glanceId) { it[neighborhoodPageKey] = nextPage(it.pageOrdinal(), NeighborhoodPage.entries.size) }
    }
}

/** The left edge of the medium widget: the previous page, wrapping around. */
class NeighborhoodPrevPage : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        edit(context, glanceId) { it[neighborhoodPageKey] = prevPage(it.pageOrdinal(), NeighborhoodPage.entries.size) }
    }
}

private val placeName = ActionParameters.Key<String>("place_name")
private val placeAt = ActionParameters.Key<String>("place_at")

/** 길찾기 to [name] at [at]: walking directions in Kakao Map. */
internal fun walkDirections(name: String, at: Coords): Action = actionRunCallback<NeighborhoodDirections>(
    actionParametersOf(placeName to name, placeAt to String.format(Locale.US, "%.6f,%.6f", at.latitude, at.longitude)),
)

/**
 * 길찾기: Kakao Map's walking route to the branch, or Kakao's web "길찾기" page when Kakao Map is not installed.
 * Starting it and catching the miss needs no `<queries>` entry, which a `resolveActivity` check would on Android 11+.
 */
class NeighborhoodDirections : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val at = parameters[placeAt] ?: return
        val name = parameters[placeName].orEmpty()
        val app = Intent(Intent.ACTION_VIEW, Uri.parse("kakaomap://route?ep=$at&by=FOOT")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(app)
        } catch (e: ActivityNotFoundException) {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://map.kakao.com/link/to/${Uri.encode(name)},$at"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(web)
            } catch (_: ActivityNotFoundException) {
                // No browser either: nothing sensible to open.
            }
        }
    }
}

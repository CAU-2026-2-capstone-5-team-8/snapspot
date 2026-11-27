package com.capstone.snapspot.ui.widget

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.KnownBranch
import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.neighborhoodContent
import com.capstone.snapspot.core.widgetPosition

/** 4x4: map, course and suggestions together. Chosen once the widget is at least this tall; below it, three pages. */
private val NEIGHBORHOOD_LARGE_HEIGHT = 300.dp

/**
 * 동네: 가 볼 곳, 지금 근처에서 쓸 기프티콘, 근처에 이런 곳. The medium paged widget, or the large one-screen version
 * when stretched to 4x4. The class keeps its old name (근처 지점) because it is already placed on home screens.
 * The position is the one the app already kept (the live fix while the app runs, else the last geofence plan's);
 * the widget never asks for a location.
 */
class NearbyWidget : GlanceAppWidget() {
    // Exact: the pages read the real size to fit the map and the rows instead of leaving a blank block.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val c = (context.applicationContext as SnapSpotApp).container
        val repo = loadRepository(context)
        provideContent {
            // Collected here, not read once: while Glance keeps the session open an update only recomposes.
            val places by repo.places.collectAsState()
            val coupons by repo.coupons.collectAsState()
            val window by repo.window.collectAsState()
            val live by c.location.live.collectAsState()
            // Read in composition so a newly cached region name redraws the header.
            c.regionNames.names.collectAsState().value
            val now = System.currentTimeMillis()
            val branches = window?.branches?.values.orEmpty().map { KnownBranch(it.name, it.brandKey, Coords(it.latitude, it.longitude)) }
            val (here, fixAt) = widgetPosition(live, window?.here, window?.at)
            val content = neighborhoodContent(
                places = places,
                coupons = coupons,
                branches = branches,
                suggestions = cachedSuggestions(c),
                here = here,
                fixAt = fixAt,
                now = now,
                regionName = c.regionNames::cached,
            )
            if (LocalSize.current.height >= NEIGHBORHOOD_LARGE_HEIGHT) NeighborhoodLarge(content) else NeighborhoodMedium(content)
        }
    }
}

/** The app's last taste suggestions, kept on the phone; the widget never asks Kakao itself. */
/** The app's last taste suggestions, cached on the phone: the widget makes no request of its own. */
private fun cachedSuggestions(c: AppContainer): List<Suggestion> =
    runCatching { c.suggestionCache.read() }.getOrDefault(emptyList())

class NearbyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = NearbyWidget()
}

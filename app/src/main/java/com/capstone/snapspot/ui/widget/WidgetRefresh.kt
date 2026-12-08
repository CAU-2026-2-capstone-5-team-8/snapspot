package com.capstone.snapspot.ui.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.data.WindowState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Every widget, redrawn from the store. Does nothing for widgets not on a home screen. */
suspend fun updateAllWidgets(ctx: Context) {
    ExpiringWidget().updateAll(ctx)
    NearbyWidget().updateAll(ctx)
    updateSmallWidgets(ctx)
}

/**
 * Calls [refresh] whenever what the widgets show may have changed: the gifticons, or which brands have a branch in
 * the alert window. Anything else in the window (its position, counters) is ignored, and a burst of writes
 * (saving several gifticons, a window plan) becomes one refresh. A failing refresh is logged and the next change tries again.
 */
@OptIn(FlowPreview::class)
fun CoroutineScope.refreshWidgetsOn(
    coupons: Flow<List<Coupon>>,
    window: Flow<WindowState?>,
    debounceMs: Long = 500,
    refresh: suspend () -> Unit,
): Job = launch {
    val nearBrands = window.map { w -> w?.branches?.values?.map { it.brandKey }?.toSet().orEmpty() }
    combine(coupons, nearBrands) { c, b -> c to b }
        .distinctUntilChanged()
        .debounce(debounceMs)
        .collect {
            try {
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SnapSpot", "widget refresh failed", e)
            }
        }
}

/**
 * Calls [refresh] when the 알림 widget's "주위 N곳" may have changed: saved places (added, deleted or edited), a new geofence plan (its
 * position and time), or the live fix moving by about 100 m. Small jitters of the live fix are ignored so the
 * widget is not redrawn every few seconds while the app is open.
 */
@OptIn(FlowPreview::class)
fun CoroutineScope.refreshAroundOn(
    places: Flow<List<com.capstone.snapspot.core.model.Place>>,
    window: Flow<WindowState?>,
    here: Flow<com.capstone.snapspot.core.Coords?>,
    debounceMs: Long = 1000,
    refresh: suspend () -> Unit,
): Job = launch {
    val plan = window.map { w -> w?.at to w?.here }
    // About 100 m in latitude; enough for "주위" (alert radii are 100 m or more).
    val roughHere = here.map { c -> c?.let { Math.round(it.latitude * 1000) to Math.round(it.longitude * 1000) } }
    // What the widgets draw of a place (its name, kind, photo, spot, end), not when it last alerted: an edited name shows at once.
    combine(places, plan, roughHere) { p, w, h -> Triple(p.map { it.copy(lastNotifiedAt = null) }, w, h) }
        .distinctUntilChanged()
        .debounce(debounceMs)
        .collect {
            try {
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SnapSpot", "widget refresh failed", e)
            }
        }
}

package com.capstone.snapspot.ui.widget

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import com.capstone.snapspot.core.GifticonFilter
import com.capstone.snapspot.core.GifticonPage
import com.capstone.snapspot.core.activeGifticons
import com.capstone.snapspot.core.gifticonPage
import com.capstone.snapspot.core.nextPage
import com.capstone.snapspot.core.prevPage
import com.capstone.snapspot.core.wrapIndex

/** Large 기프티콘: which chip is selected ([GifticonFilter] ordinal). Only this widget uses it. */
internal val largeFilterKey = intPreferencesKey("large_filter")

/** Writes this widget instance's state, then redraws it. */
private suspend fun edit(ctx: Context, id: GlanceId, f: (MutablePreferences) -> Unit) {
    updateAppWidgetState(ctx, id) { prefs -> f(prefs) }
    ExpiringWidget().update(ctx, id)
}

private fun Preferences.page() = gifticonPage(this[WidgetKeys.page]).ordinal

/** A page dot: jump to page [WidgetParams.target]. */
class GifticonGoToPage : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val target = parameters[WidgetParams.target] ?: return
        edit(context, glanceId) { it[WidgetKeys.page] = gifticonPage(target).ordinal }
    }
}

/** The right edge of the medium widget: the next page, wrapping around. */
class GifticonNextPage : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        edit(context, glanceId) { it[WidgetKeys.page] = nextPage(it.page(), GifticonPage.entries.size) }
    }
}

/** The left edge of the medium widget: the previous page, wrapping around. */
class GifticonPrevPage : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        edit(context, glanceId) { it[WidgetKeys.page] = prevPage(it.page(), GifticonPage.entries.size) }
    }
}

/** 바로 쓰기 `>` / `<`: step the shown barcode by [WidgetParams.target] (+1 or -1) through the active gifticons. */
class GifticonStepBarcode : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val step = parameters[WidgetParams.target] ?: 1
        val count = activeGifticons(loadRepository(context).coupons.value, System.currentTimeMillis()).size
        edit(context, glanceId) {
            val current = wrapIndex(it[WidgetKeys.barcodeIndex] ?: 0, count)
            it[WidgetKeys.barcodeIndex] = wrapIndex(current + step, count)
        }
    }
}

/** 이번 주: open day [WidgetParams.target] (offset from today). */
class GifticonSelectDay : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val day = parameters[WidgetParams.target] ?: return
        edit(context, glanceId) { it[WidgetKeys.weekDay] = day }
    }
}

/** Large: select row [WidgetParams.couponId], whose barcode is shown under the list. */
class GifticonSelectRow : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[WidgetParams.couponId] ?: return
        edit(context, glanceId) { it[WidgetKeys.selectedId] = id }
    }
}

/** Large: a day of the strip selects that day's first gifticon and switches to 이번 주 so it is listed. */
class GifticonLargeDay : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[WidgetParams.couponId] ?: return
        edit(context, glanceId) {
            it[WidgetKeys.selectedId] = id
            it[largeFilterKey] = GifticonFilter.WEEK.ordinal
        }
    }
}

/** Large: chip [WidgetParams.target] ([GifticonFilter] ordinal). */
class GifticonLargeFilter : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val target = parameters[WidgetParams.target] ?: return
        edit(context, glanceId) { it[largeFilterKey] = target }
    }
}

/**
 * The round check: marks [WidgetParams.couponId] used, or undoes it when it is already checked (the row stays for
 * a day so a mistaken tap can be taken back). Same write the app's 사용했어요 makes.
 */
class GifticonToggleUsed : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[WidgetParams.couponId] ?: return
        val repo = loadRepository(context)
        val used = repo.coupons.value.firstOrNull { it.id == id }?.usedAt != null
        repo.updateCoupons(listOf(id)) { it.copy(usedAt = if (used) null else System.currentTimeMillis()) }
        // Every 기프티콘 widget shows this gifticon, not only the tapped one.
        updateAllWidgets(context)
    }
}

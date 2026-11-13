package com.capstone.snapspot.ui.widget

import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.action.ActionParameters

/**
 * Per-widget state, kept by Glance in each widget instance's own preferences (the default
 * `PreferencesGlanceStateDefinition`), so two 기프티콘 widgets on the home screen page independently.
 * Read in composition with `currentState(key)`, written from an `ActionCallback` with `updateAppWidgetState`.
 */
object WidgetKeys {
    /** 기프티콘 medium: which [com.capstone.snapspot.core.GifticonPage] is shown (its ordinal). */
    val page = intPreferencesKey("gifticon_page")

    /** 바로 쓰기: index into the active gifticons (soonest first) whose barcode is shown; wraps with [com.capstone.snapspot.core.wrapIndex]. */
    val barcodeIndex = intPreferencesKey("barcode_index")

    /** 이번 주: selected day as an offset from today (0..6). Unset means "first day with something ending". */
    val weekDay = intPreferencesKey("week_day")

    /** Large 기프티콘: id of the selected list row, whose barcode is shown under the list. Unset means the first row. */
    val selectedId = stringPreferencesKey("selected_id")
}

/** Parameters passed from a tap to an `ActionCallback`. */
object WidgetParams {
    val couponId = ActionParameters.Key<String>("coupon_id")
    /** Target page / index / day offset, depending on the callback. */
    val target = ActionParameters.Key<Int>("target")
}

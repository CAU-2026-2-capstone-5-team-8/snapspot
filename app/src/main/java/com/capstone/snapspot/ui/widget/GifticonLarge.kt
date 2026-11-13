package com.capstone.snapspot.ui.widget

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.Text
import com.capstone.snapspot.core.GifticonFilter
import com.capstone.snapspot.core.gifticonFilter
import com.capstone.snapspot.core.gifticonsOn
import com.capstone.snapspot.core.largeGifticons
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.selectedGifticon
import com.capstone.snapspot.core.weekStrip

/** Content width of the large card's barcode well, for sizing the bitmap. */
private const val LARGE_WELL_DP = 220

/**
 * The large (4x4) 기프티콘 widget: no paging. The list (곧 만료 or 이번 주), the selected row's barcode right under
 * it, and the week strip at the bottom.
 */
@Composable
fun GifticonLarge(coupons: List<Coupon>, now: Long) {
    val ctx = LocalContext.current
    val filter = gifticonFilter(currentState(largeFilterKey))
    val rows = largeGifticons(coupons, now, filter)
    val selected = selectedGifticon(rows, currentState(WidgetKeys.selectedId))
    val strip = weekStrip(coupons, now)

    MonoCard(padding = 14.dp) {
        Row(modifier = GlanceModifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("기프티콘", maxLines = 1, modifier = GlanceModifier.defaultWeight().clickable(openSnapSpot(ctx)), style = MonoText.title())
            Chip("곧 만료", filter == GifticonFilter.SOON, filterAction(GifticonFilter.SOON))
            Spacer(GlanceModifier.width(4.dp))
            Chip("이번 주", filter == GifticonFilter.WEEK, filterAction(GifticonFilter.WEEK))
        }
        Spacer(GlanceModifier.height(4.dp))
        if (rows.isEmpty()) {
            val text = if (filter == GifticonFilter.SOON) EMPTY_GIFTICONS else "이번 주에 끝나는 기프티콘은 없어요"
            Box(
                modifier = GlanceModifier.fillMaxWidth().defaultWeight().clickable(openSnapSpot(ctx)),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(text, style = MonoText.muted(13.sp))
            }
        } else {
            rows.forEach { row ->
                val on = row.id == selected?.id
                GifticonLine(
                    row,
                    onBody = actionRunCallback<GifticonSelectRow>(actionParametersOf(WidgetParams.couponId to row.id)),
                    modifier = GlanceModifier.let { if (on) it.background(MonoBg.fill) else it }.padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            Spacer(GlanceModifier.height(6.dp))
            selected?.let { s -> coupons.firstOrNull { it.id == s.id } }?.let { coupon ->
                BarcodeWell(coupon, barcodeHeight = 52.dp, widthDp = LARGE_WELL_DP, caption = "${coupon.brand} · 계산대에서 보여 주세요")
            }
            Spacer(GlanceModifier.defaultWeight())
        }
        Spacer(GlanceModifier.height(6.dp))
        // Today is the selected day; a day with something ending selects its first gifticon.
        WeekStrip(strip, selected = 0, showWeekday = false) { i ->
            gifticonsOn(coupons, strip[i].date, now).firstOrNull()?.let {
                actionRunCallback<GifticonLargeDay>(actionParametersOf(WidgetParams.couponId to it.id))
            }
        }
    }
}

private fun filterAction(f: GifticonFilter): Action =
    actionRunCallback<GifticonLargeFilter>(actionParametersOf(WidgetParams.target to f.ordinal))

/** A pill: black with white text when selected, light grey otherwise. */
@Composable
private fun Chip(label: String, on: Boolean, action: Action) {
    Box(
        modifier = GlanceModifier.background(if (on) MonoBg.ink else MonoBg.fill).padding(horizontal = 10.dp, vertical = 4.dp).clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, maxLines = 1, style = if (on) MonoText.onInk(11.sp) else MonoText.body(11.sp, bold = true))
    }
}

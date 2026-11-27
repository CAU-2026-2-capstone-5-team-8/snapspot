package com.capstone.snapspot.ui.widget

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import com.capstone.snapspot.core.GIFTICON_ROWS_LARGE
import com.capstone.snapspot.core.nextExpiry
import com.capstone.snapspot.core.activeGifticons
import com.capstone.snapspot.core.rowsThatFit
import com.capstone.snapspot.core.GIFTICON_ROWS_MAX
import androidx.glance.LocalSize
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
    val height = LocalSize.current.height.value
    // Fixed parts: padding, header, the barcode well's caption/number/padding, the strip and the gaps between, plus
    // slack for the launcher's loose cell size and a large system font (the strip at the bottom must never be cut).
    val fixed = 28f + 32f + 50f + 6f + 6f + 34f + 30f
    val n = rowsThatFit(height - fixed - 52f, 34f, GIFTICON_ROWS_LARGE, GIFTICON_ROWS_MAX)
    val rows = largeGifticons(coupons, now, filter, n)
    val selected = selectedGifticon(rows, currentState(WidgetKeys.selectedId))
    val strip = weekStrip(coupons, now)
    val bars = (height - fixed - rows.size.coerceAtLeast(1) * 34f).coerceIn(52f, 100f)

    MonoCard(padding = 14.dp) {
        Row(modifier = GlanceModifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("기프티콘", maxLines = 1, modifier = GlanceModifier.defaultWeight().clickable(openSnapSpot(ctx)), style = MonoText.title())
            Chip("곧 만료", filter == GifticonFilter.SOON, filterAction(GifticonFilter.SOON))
            Spacer(GlanceModifier.width(4.dp))
            Chip("이번 주", filter == GifticonFilter.WEEK, filterAction(GifticonFilter.WEEK))
        }
        Spacer(GlanceModifier.height(4.dp))
        when {
            activeGifticons(coupons, now).isEmpty() && rows.isEmpty() -> {
                Box(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) { EmptyState() }
            }
            rows.isEmpty() -> {
                Column(
                    modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("이번 주에 끝나는 기프티콘은 없어요", maxLines = 1, style = MonoText.muted(12.sp))
                    nextExpiry(coupons, now)?.let { NextExpiry(ctx, it, coupons, centered = true) }
                }
            }
            else -> {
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
                    val until = untilText(coupon)?.let { " · $it" }.orEmpty()
                    BarcodeWell(coupon, barcodeHeight = bars.dp, widthDp = LARGE_WELL_DP, caption = "${coupon.brand} · ${coupon.benefit}$until")
                }
                Spacer(GlanceModifier.defaultWeight())
            }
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

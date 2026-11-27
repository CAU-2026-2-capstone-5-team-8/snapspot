package com.capstone.snapspot.ui.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.Text
import com.capstone.snapspot.MainActivity
import com.capstone.snapspot.R
import com.capstone.snapspot.core.DayGroup
import com.capstone.snapspot.core.GIFTICON_ROWS_MAX
import com.capstone.snapspot.core.GIFTICON_ROWS_MEDIUM
import com.capstone.snapspot.core.monthDay
import com.capstone.snapspot.core.nextExpiry
import com.capstone.snapspot.core.rowsThatFit
import com.capstone.snapspot.core.weekGroups
import com.capstone.snapspot.core.GifticonPage
import com.capstone.snapspot.core.GifticonRow
import com.capstone.snapspot.core.WeekDay
import com.capstone.snapspot.core.activeGifticons
import com.capstone.snapspot.core.gifticonList
import com.capstone.snapspot.core.gifticonPage
import com.capstone.snapspot.core.gifticonsOn
import com.capstone.snapspot.core.groupedCode
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.weekDayIndex
import com.capstone.snapspot.core.weekStrip
import com.capstone.snapspot.core.weekdayName
import com.capstone.snapspot.core.wrapIndex
import com.capstone.snapspot.image.widgetBarcode
import kotlinx.coroutines.CancellationException

// ---- Shared pieces (the large widget uses them too) ----


internal fun openGifticon(ctx: Context, id: String): Action =
    actionStartActivity(Intent(Intent.ACTION_VIEW, "snapspot://coupon/$id".toUri()).setClass(ctx, MainActivity::class.java))

internal fun openSnapSpot(ctx: Context): Action = actionStartActivity(Intent(ctx, MainActivity::class.java))

internal fun toggleUsed(id: String): Action = actionRunCallback<GifticonToggleUsed>(actionParametersOf(WidgetParams.couponId to id))

/** The barcode crop of one gifticon, loaded off the main thread. Tagged with its id so a stale bitmap is never shown for another gifticon. */
internal sealed interface BarcodeImage {
    data object Loading : BarcodeImage
    data class Ready(val id: String, val bitmap: Bitmap?) : BarcodeImage
}

@Composable
internal fun rememberBarcode(coupon: Coupon?, widthDp: Int): BarcodeImage {
    val ctx = LocalContext.current
    val maxPx = (widthDp * ctx.resources.displayMetrics.density).toInt().coerceIn(1, 720)
    val state = produceState<BarcodeImage>(BarcodeImage.Loading, coupon?.id, coupon?.imageUri) {
        if (coupon == null) return@produceState
        val bitmap = try {
            widgetBarcode(ctx, coupon, maxPx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        value = BarcodeImage.Ready(coupon.id, bitmap)
    }
    val v = state.value
    return if (v is BarcodeImage.Ready && v.id == coupon?.id) v else BarcodeImage.Loading
}

/** Round check: an outline circle, or black with a white check once used. Tapping it marks used / undoes. */
@Composable
internal fun CheckButton(row: GifticonRow) {
    Box(modifier = GlanceModifier.size(30.dp).clickable(toggleUsed(row.id)), contentAlignment = Alignment.Center) {
        Box(
            modifier = GlanceModifier.size(18.dp).background(if (row.used) MonoBg.circleInk else MonoBg.circleOutline),
            contentAlignment = Alignment.Center,
        ) {
            if (row.used) {
                Image(ImageProvider(R.drawable.ic_w_gift_check), contentDescription = "사용 취소", modifier = GlanceModifier.size(11.dp))
            }
        }
    }
}

/** A light grey round button holding a small icon. */
@Composable
internal fun RoundIcon(icon: Int, description: String, action: Action, size: Dp = 26.dp) {
    Box(modifier = GlanceModifier.size(size).background(MonoBg.circleFill).clickable(action), contentAlignment = Alignment.Center) {
        Image(ImageProvider(icon), contentDescription = description, modifier = GlanceModifier.size(size / 2))
    }
}

/**
 * One gifticon line: check | brand bold + benefit muted | D-day, then [trailing]. A used row goes grey and says
 * 사용했어요 instead of the benefit.
 */
@Composable
internal fun GifticonLine(
    row: GifticonRow,
    onBody: Action,
    modifier: GlanceModifier = GlanceModifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        CheckButton(row)
        Spacer(GlanceModifier.width(6.dp))
        Row(modifier = GlanceModifier.defaultWeight().height(30.dp).clickable(onBody), verticalAlignment = Alignment.CenterVertically) {
            Text(row.brand, maxLines = 1, style = if (row.used) MonoText.muted(13.sp) else MonoText.body(13.sp, bold = true))
            Spacer(GlanceModifier.width(6.dp))
            Text(
                if (row.used) "사용했어요" else row.benefit,
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
                style = MonoText.muted(11.sp),
            )
            row.dDay?.let {
                Spacer(GlanceModifier.width(6.dp))
                Text(it, maxLines = 1, style = MonoText.dDay(row.urgent))
            }
        }
        trailing?.invoke()
    }
}

/**
 * The light grey well with a gifticon's barcode and its number in groups of four. Without a barcode crop it holds
 * a "바코드 열기" button instead; either way a tap opens the gifticon.
 */
@Composable
internal fun BarcodeWell(coupon: Coupon, barcodeHeight: Dp, widthDp: Int, caption: String? = null) {
    val ctx = LocalContext.current
    val image = rememberBarcode(coupon, widthDp)
    val open = openGifticon(ctx, coupon.id)
    Column(
        modifier = GlanceModifier.fillMaxWidth().background(MonoBg.fill).padding(horizontal = 12.dp, vertical = 8.dp).clickable(open),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        caption?.let {
            Text(it, maxLines = 1, style = MonoText.muted(10.sp))
            Spacer(GlanceModifier.height(4.dp))
        }
        when {
            image is BarcodeImage.Ready && image.bitmap != null -> Image(
                ImageProvider(image.bitmap),
                contentDescription = "${coupon.brand} 바코드",
                contentScale = ContentScale.Fit,
                modifier = GlanceModifier.fillMaxWidth().height(barcodeHeight),
            )
            image is BarcodeImage.Ready -> Box(
                modifier = GlanceModifier.fillMaxWidth().height(barcodeHeight),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = GlanceModifier.background(MonoBg.ink).padding(horizontal = 14.dp, vertical = 7.dp).clickable(open)) {
                    Text("바코드 열기", style = MonoText.onInk(12.sp))
                }
            }
            // Still loading: keep the space so the card does not jump.
            else -> Spacer(GlanceModifier.fillMaxWidth().height(barcodeHeight))
        }
        coupon.barcode?.takeIf { it.isNotBlank() }?.let {
            Spacer(GlanceModifier.height(3.dp))
            Text(groupedCode(it), maxLines = 1, style = MonoText.muted(10.sp))
        }
    }
}

/**
 * The 7-day strip, today first. The selected day sits in a black rounded block; days with something ending get up
 * to two dots, red when one of them is urgent. [onDay] gives the tap for a day, or null to leave it untappable.
 */
@Composable
internal fun WeekStrip(strip: List<WeekDay>, selected: Int, showWeekday: Boolean, onDay: (Int) -> Action?) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        strip.forEachIndexed { i, day ->
            val on = i == selected
            val tap = onDay(i)
            Column(
                modifier = GlanceModifier.defaultWeight().let { if (tap != null) it.clickable(tap) else it },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 2.dp)
                        .let { if (on) it.background(MonoBg.ink) else it }
                        .padding(vertical = if (showWeekday) 4.dp else 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (showWeekday) {
                        // The strip starts today.
                        Text(if (i == 0) "오늘" else day.weekday, maxLines = 1, style = if (on) MonoText.onInk(9.sp) else MonoText.muted(9.sp))
                    }
                    Text(day.dayOfMonth.toString(), style = if (on) MonoText.onInk(13.sp) else MonoText.body(13.sp, bold = true))
                }
                Spacer(GlanceModifier.height(2.dp))
                Row(modifier = GlanceModifier.height(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val dot = ImageProvider(if (day.urgent) R.drawable.ic_w_gift_dot_red else R.drawable.ic_w_gift_dot_ink)
                    repeat(day.count.coerceAtMost(2)) { n ->
                        if (n > 0) Spacer(GlanceModifier.width(2.dp))
                        Spacer(GlanceModifier.size(4.dp).background(dot))
                    }
                }
            }
        }
    }
}

// ---- Medium (4x2): three pages ----

private fun goToPage(i: Int): Action = actionRunCallback<GifticonGoToPage>(actionParametersOf(WidgetParams.target to i))

/**
 * The medium widget: one page at a time with page dots at the bottom. Glance cannot swipe, so the dots jump to
 * their page and thin strips along the left and right edges go to the previous / next page.
 */
@Composable
fun GifticonMedium(coupons: List<Coupon>, now: Long) {
    val page = gifticonPage(currentState(WidgetKeys.page))
    Row(modifier = GlanceModifier.fillMaxSize().background(MonoBg.card)) {
        Box(modifier = GlanceModifier.width(EDGE).fillMaxHeight().clickable(actionRunCallback<GifticonPrevPage>())) {}
        Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight().padding(top = 12.dp)) {
            Column(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                when (page) {
                    GifticonPage.SOON -> SoonPage(coupons, now)
                    GifticonPage.USE_NOW -> UseNowPage(coupons, now)
                    GifticonPage.WEEK -> WeekPage(coupons, now)
                }
            }
            Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PageDots(GifticonPage.entries.size, page.ordinal, ::goToPage)
            }
        }
        Box(modifier = GlanceModifier.width(EDGE).fillMaxHeight().clickable(actionRunCallback<GifticonNextPage>())) {}
    }
}

/** The left/right tap strips double as the card's side padding. */
private val EDGE = 14.dp

/** Content width of the medium card's barcode well, for sizing the bitmap. */
private const val MEDIUM_WELL_DP = 220

/**
 * Height the page content gets: the widget's height minus the top padding and the page dots' 24dp row. The slack
 * for launchers that report the cell size loosely and for a large system font is in each page's row heights.
 */
@Composable
private fun pageHeight(): Float = LocalSize.current.height.value - 12f - 24f

private const val HEADER_DP = 26f
/** A list row (30dp) and its divider, plus slack for a large system font. */
private const val ROW_DP = 33f
private const val DAY_ROW_DP = 24f
/** The barcode well's own padding, plus slack for a large system font. */
private const val WELL_PAD_DP = 23f
/** The gap and the number line under the bars. */
private const val WELL_NUMBER_DP = 17f

@Composable
private fun Header(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier = GlanceModifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, maxLines = 1, modifier = GlanceModifier.defaultWeight(), style = MonoText.title())
        trailing?.invoke()
    }
}

/** 1장 곧 만료: as many rows as the height allows (3 to 6), with the used check and a barcode button. */
@Composable
private fun SoonPage(coupons: List<Coupon>, now: Long) {
    val ctx = LocalContext.current
    val n = rowsThatFit(pageHeight() - HEADER_DP, ROW_DP, GIFTICON_ROWS_MEDIUM, GIFTICON_ROWS_MAX)
    val rows = gifticonList(coupons, now, n)
    Header("곧 만료")
    if (rows.isEmpty()) {
        EmptyState()
        return
    }
    rows.forEachIndexed { i, row ->
        if (i > 0) MonoDivider()
        GifticonLine(row, openGifticon(ctx, row.id)) {
            Spacer(GlanceModifier.width(6.dp))
            RoundIcon(R.drawable.ic_w_gift_barcode, "바코드 보기", openGifticon(ctx, row.id), 24.dp)
        }
    }
}

/** "11월 16일까지", or null without an expiry date. */
internal fun untilText(c: Coupon): String? = monthDay(c.expiresAt).takeIf { it.isNotEmpty() }?.let { "${it}까지" }

/**
 * 2장 바로 쓰기: one gifticon's barcode, stepped through the active ones soonest first. Brand and D-day, then the
 * item and its last day, then the barcode, which takes whatever height is left.
 */
@Composable
private fun UseNowPage(coupons: List<Coupon>, now: Long) {
    val ctx = LocalContext.current
    val active = activeGifticons(coupons, now)
    if (active.isEmpty()) {
        Header("바로 쓰기")
        EmptyState()
        return
    }
    val index = wrapIndex(currentState(WidgetKeys.barcodeIndex) ?: 0, active.size)
    val row = active[index]
    val coupon = coupons.firstOrNull { it.id == row.id } ?: return
    Header("바로 쓰기") {
        Text("${index + 1} / ${active.size}", style = MonoText.muted(11.sp))
        if (active.size > 1) {
            Spacer(GlanceModifier.width(6.dp))
            RoundIcon(R.drawable.ic_w_gift_chevron_left, "이전 기프티콘", actionRunCallback<GifticonStepBarcode>(actionParametersOf(WidgetParams.target to -1)), 22.dp)
            Spacer(GlanceModifier.width(4.dp))
            RoundIcon(R.drawable.ic_w_gift_chevron_right, "다음 기프티콘", actionRunCallback<GifticonStepBarcode>(actionParametersOf(WidgetParams.target to 1)), 22.dp)
        }
    }
    Column(modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp).clickable(openGifticon(ctx, row.id))) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Larger than the page title beside it: the brand is what this page is about.
            Text(row.brand, maxLines = 1, modifier = GlanceModifier.defaultWeight(), style = MonoText.title(16.sp))
            row.dDay?.let { Text(it, style = MonoText.dDay(row.urgent)) }
        }
        val detail = listOfNotNull(row.benefit.takeIf { it.isNotBlank() }, untilText(coupon)).joinToString(" · ")
        if (detail.isNotEmpty()) Text(detail, maxLines = 1, style = MonoText.muted(11.sp))
    }
    // Header, the two lines above and the well's padding, plus its number line only when there is one; the bars get the rest.
    val well = if (coupon.barcode.isNullOrBlank()) WELL_PAD_DP else WELL_PAD_DP + WELL_NUMBER_DP
    val bars = (pageHeight() - HEADER_DP - 43f - well).coerceIn(40f, 110f)
    BarcodeWell(coupon, barcodeHeight = bars.dp, widthDp = MEDIUM_WELL_DP)
}

/**
 * 3장 이번 주에 끝나요: the 7-day strip, then every day with something ending as one line each (the tapped day
 * highlighted). With room left, or nothing this week, the next gifticon to expire after that.
 */
@Composable
private fun WeekPage(coupons: List<Coupon>, now: Long) {
    val ctx = LocalContext.current
    val strip = weekStrip(coupons, now)
    val selected = weekDayIndex(currentState(WidgetKeys.weekDay), strip)
    Header("이번 주에 끝나요")
    if (activeGifticons(coupons, now).isEmpty()) {
        EmptyState()
        return
    }
    Spacer(GlanceModifier.height(2.dp))
    WeekStrip(strip, selected, showWeekday = true) { i -> actionRunCallback<GifticonSelectDay>(actionParametersOf(WidgetParams.target to i)) }
    Spacer(GlanceModifier.height(6.dp))
    MonoDivider()
    Spacer(GlanceModifier.height(4.dp))
    val groups = weekGroups(coupons, now)
    val room = rowsThatFit(pageHeight() - HEADER_DP - 2f - 46f - 11f, DAY_ROW_DP, 1, GIFTICON_ROWS_MAX)
    val shown = groups.take(room)
    shown.forEach { g -> DayLine(ctx, g, on = g.offset == selected) }
    val inWeek = groups.flatMap { g -> g.rows.map { it.id } }.toSet()
    val next = nextExpiry(coupons.filter { it.id !in inWeek }, now)
    if (groups.isEmpty()) {
        Column(
            modifier = GlanceModifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("이번 주에 끝나는 기프티콘은 없어요", maxLines = 1, style = MonoText.muted(12.sp))
            next?.let { NextExpiry(ctx, it, coupons, centered = true) }
        }
    } else if (next != null && shown.size < room) {
        NextExpiry(ctx, next, coupons)
    }
}

/** One day of the week list: "화요일  버거킹 · 이디야커피   D-3"; the day selects it in the strip. */
@Composable
private fun DayLine(ctx: Context, g: DayGroup, on: Boolean) {
    Row(
        modifier = GlanceModifier.fillMaxWidth().height(DAY_ROW_DP.dp)
            .let { if (on) it.background(MonoBg.fill) else it }
            .padding(horizontal = 6.dp)
            .clickable(actionRunCallback<GifticonSelectDay>(actionParametersOf(WidgetParams.target to g.offset))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(g.label, maxLines = 1, style = MonoText.body(12.sp, bold = true))
        Spacer(GlanceModifier.width(8.dp))
        // Each brand opens its own gifticon; three fit on one line.
        Row(modifier = GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            g.rows.take(3).forEachIndexed { i, row ->
                if (i > 0) Text(" · ", style = MonoText.muted(11.sp))
                Text(row.brand, maxLines = 1, modifier = GlanceModifier.clickable(openGifticon(ctx, row.id)), style = MonoText.muted(11.sp))
            }
        }
        g.rows.first().dDay?.let { Text(it, style = MonoText.dDay(g.rows.first().urgent)) }
    }
}

/**
 * "다음 만료 · 스타벅스 · 12월 3일 D-19", opening that gifticon. It starts where the day lines above it start;
 * [centered] is for standing under the centered "nothing this week" line.
 */
@Composable
internal fun NextExpiry(ctx: Context, row: GifticonRow, coupons: List<Coupon>, centered: Boolean = false) {
    val date = monthDay(coupons.firstOrNull { it.id == row.id }?.expiresAt)
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp).clickable(openGifticon(ctx, row.id)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Text("다음 만료 · ", maxLines = 1, style = MonoText.muted(11.sp))
        Text(row.brand, maxLines = 1, style = MonoText.body(11.sp, bold = true))
        Text(" · $date ", maxLines = 1, style = MonoText.muted(11.sp))
        row.dDay?.let { Text(it, maxLines = 1, style = MonoText.dDay(row.urgent, 11.sp)) }
    }
}

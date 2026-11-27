package com.capstone.snapspot.ui.widget

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.capstone.snapspot.R
import com.capstone.snapspot.ui.theme.WidgetColors

/**
 * The one look every SnapSpot widget shares, in the app's colors ([WidgetColors]): white card, ink text, the app's
 * orange for an urgent D-day, lime only on ink blocks. No brand colors, no number badges, no oversized numbers.
 *
 * Rounded corners come from drawables, not `cornerRadius`: that modifier does nothing below Android 12, and the
 * team's test phone (LG G7+) runs Android 8.
 */
object Mono {
    val surface = WidgetColors.surface
    val ink = WidgetColors.ink
    val muted = WidgetColors.muted
    val line = WidgetColors.line
    /** Chips, the selected list row, the barcode well. */
    val fill = WidgetColors.fill
    /** Unchecked circle outline, inactive page dot. */
    val faint = WidgetColors.faint
    val urgent = WidgetColors.urgent
    val onInk = WidgetColors.onInk

    val pad = 16.dp
    val rowGap = 8.dp
}

fun mono(c: Color) = ColorProvider(c)

object MonoText {
    fun title(size: TextUnit = 14.sp) = TextStyle(color = mono(Mono.ink), fontSize = size, fontWeight = FontWeight.Bold)
    fun body(size: TextUnit = 13.sp, bold: Boolean = false) =
        TextStyle(color = mono(Mono.ink), fontSize = size, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    fun muted(size: TextUnit = 11.sp) = TextStyle(color = mono(Mono.muted), fontSize = size)
    /** D-day: red and bold when urgent, otherwise muted. */
    fun dDay(urgent: Boolean, size: TextUnit = 12.sp) = TextStyle(
        color = mono(if (urgent) Mono.urgent else Mono.muted),
        fontSize = size,
        fontWeight = if (urgent) FontWeight.Bold else FontWeight.Normal,
    )
    fun onInk(size: TextUnit = 11.sp) = TextStyle(color = mono(Mono.onInk), fontSize = size, fontWeight = FontWeight.Bold)
}

/** Shared drawable backgrounds (res/drawable/widget_*.xml). */
object MonoBg {
    val card get() = ImageProvider(R.drawable.widget_card)
    /** Light grey rounded block: chips, selected row, barcode well. */
    val fill get() = ImageProvider(R.drawable.widget_fill)
    /** Black pill/rounded block: the selected chip, the selected day, primary buttons. */
    val ink get() = ImageProvider(R.drawable.widget_ink)
    val circleOutline get() = ImageProvider(R.drawable.widget_circle_outline)
    val circleInk get() = ImageProvider(R.drawable.widget_circle_ink)
    val circleFill get() = ImageProvider(R.drawable.widget_circle_fill)
    /** Inactive page dot. */
    val dot get() = ImageProvider(R.drawable.widget_dot)
}

/** The white rounded card every widget sits in. */
@Composable
fun MonoCard(modifier: GlanceModifier = GlanceModifier, padding: Dp = Mono.pad, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = GlanceModifier.fillMaxSize().background(MonoBg.card).padding(padding).then(modifier), content = content)
}

/**
 * Page dots: the current page is a short black bar, the others small grey dots. Each dot is a tap target
 * ([onDot] gives the action for page i) because Glance cannot swipe.
 */
@Composable
fun PageDots(count: Int, current: Int, onDot: (Int) -> Action) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            // 16x24dp to tap: the pages reserve 24dp for this row, so the padding fills it without taking page room.
            Box(modifier = GlanceModifier.padding(horizontal = 6.dp, vertical = 10.dp).clickable(onDot(i)), contentAlignment = Alignment.Center) {
                Spacer(
                    GlanceModifier
                        .width(if (i == current) 14.dp else 4.dp).height(4.dp)
                        .background(if (i == current) MonoBg.ink else MonoBg.dot),
                )
            }
        }
    }
}

/** A thin horizontal divider in [Mono.line]. */
@Composable
fun MonoDivider(modifier: GlanceModifier = GlanceModifier) {
    Spacer(modifier.fillMaxWidth().height(1.dp).background(mono(Mono.line)))
}

/** Shown when there are no gifticons at all: where they come from, and the one step that adds one. */
const val EMPTY_HINT = "캡처를 공유하면 여기 모여요"

/**
 * A designed empty state, centered in whatever space is left: a small icon in a light circle, one line of guidance
 * and an ink pill with lime text (like the app's dark buttons). Defaults to "캡처 추가" → `snapspot://add`.
 * [compact] drops the icon for a short 2×2 cell.
 */
@Composable
fun EmptyState(
    message: String = EMPTY_HINT,
    button: String? = "캡처 추가",
    host: String = "add",
    icon: Int = R.drawable.ic_w_gift_box,
    compact: Boolean = false,
    modifier: GlanceModifier = GlanceModifier,
) {
    val ctx = androidx.glance.LocalContext.current
    Column(
        modifier = modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!compact) {
            Box(modifier = GlanceModifier.size(36.dp).background(MonoBg.circleFill), contentAlignment = Alignment.Center) {
                androidx.glance.Image(ImageProvider(icon), contentDescription = null, modifier = GlanceModifier.size(18.dp))
            }
            Spacer(GlanceModifier.height(8.dp))
        }
        androidx.glance.text.Text(
            message,
            maxLines = 2,
            style = TextStyle(color = mono(Mono.muted), fontSize = 12.sp, textAlign = androidx.glance.text.TextAlign.Center),
        )
        if (button != null) {
            Spacer(GlanceModifier.height(if (compact) 6.dp else 10.dp))
            Box(
                modifier = GlanceModifier.background(MonoBg.ink).padding(horizontal = 14.dp, vertical = 7.dp).clickable(openApp(ctx, host)),
                contentAlignment = Alignment.Center,
            ) {
                androidx.glance.text.Text(button, maxLines = 1, style = MonoText.onInk(12.sp))
            }
        }
    }
}

/**
 * A white card no taller than [maxHeight] for the cell's width, centered in the cell. Some launchers (the LG G7's)
 * give a 2×2 widget a cell much taller than it is wide; filling it stretches a small widget into a tall slab, so the
 * card keeps its own proportions and the rest of the cell stays transparent. Needs `SizeMode.Exact`.
 */
@Composable
fun FittedCard(maxHeight: (width: Dp) -> Dp, padding: Dp = Mono.pad, content: @Composable ColumnScope.() -> Unit) {
    val size = androidx.glance.LocalSize.current
    val h = minOf(size.height, maxHeight(size.width))
    Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(modifier = GlanceModifier.fillMaxWidth().height(h).background(MonoBg.card).padding(padding), content = content)
    }
}

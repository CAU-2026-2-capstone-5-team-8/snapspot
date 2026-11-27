package com.capstone.snapspot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.core.REGION_HOURS_MAX
import com.capstone.snapspot.core.REGION_HOURS_MIN
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs
import kotlin.math.roundToInt

// The wheel is a vertical list of whole numbers (hours, or a count of alerts). Row i shows `min + i`; the row in the
// middle is the picked one.

/** Rows shown above and below the picked one. */
const val WHEEL_SIDE_ROWS = 2

/** The row (list index) that shows `hours`; out of range values stay on the first or last row. */
fun wheelIndex(hours: Int, min: Int = REGION_HOURS_MIN, max: Int = REGION_HOURS_MAX): Int = hours.coerceIn(min, max) - min

/** The hours shown on row `index`. */
fun wheelHours(index: Int, min: Int = REGION_HOURS_MIN, max: Int = REGION_HOURS_MAX): Int = (min + index).coerceIn(min, max)

/**
 * The row in the middle of the wheel after scrolling `scrollPx` (the distance the list has moved from the position
 * where row 0 is in the middle), with rows `itemPx` tall. More than half a row away from a row means the next one.
 */
fun wheelSelected(scrollPx: Float, itemPx: Float, count: Int): Int =
    if (itemPx <= 0f || count <= 0) 0 else (scrollPx / itemPx).roundToInt().coerceIn(0, count - 1)

/** 1 for the row in the middle, falling to 0 three rows away; `distanceRows` is how far a row is from the middle. */
fun wheelEmphasis(distanceRows: Float): Float = (1f - abs(distanceRows) / 3f).coerceIn(0f, 1f)

private val ROW_HEIGHT = 44.dp
private val WHEEL_WIDTH = 180.dp

/** Numbers end here from the wheel's left edge: right-aligned, so the unit sits right after one digit or two. */
private val NUMBER_END = 96.dp

/**
 * An iPhone-style wheel for picking a whole number (hours by default; `unit` and `label` change the words, as for
 * a count of alerts) between `min` and `max`: scroll it and it settles on a row, with
 * the picked row large in the middle and the others fading away. The value is reported once the wheel stops, not
 * on every row it passes. Tapping a row rolls to it; screen readers can read the value and raise or lower it.
 */
@Composable
fun HoursWheel(
    hours: Int,
    onHoursChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    min: Int = REGION_HOURS_MIN,
    max: Int = REGION_HOURS_MAX,
    label: String = "같은 지역 알림 간격",
    unit: String = "시간",
) {
    val count = max - min + 1
    val value = hours.coerceIn(min, max)
    val change by rememberUpdatedState(onHoursChange)
    val latest by rememberUpdatedState(value)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = wheelIndex(value, min, max))
    val itemPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }
    val haptic = LocalHapticFeedback.current

    fun scrollPx() = state.firstVisibleItemIndex * itemPx + state.firstVisibleItemScrollOffset
    fun selected() = wheelSelected(scrollPx(), itemPx, count)

    // Tick once per row while rolling.
    LaunchedEffect(state) {
        snapshotFlow { selected() }.distinctUntilChanged().collect { if (state.isScrollInProgress) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }
    // Report the settled row, once.
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.distinctUntilChanged().collect { rolling ->
            if (!rolling) {
                val h = wheelHours(selected(), min, max)
                if (h != latest) change(h)
            }
        }
    }
    // A value set from outside (the reset button) rolls the wheel there.
    LaunchedEffect(value) {
        if (!state.isScrollInProgress && selected() != wheelIndex(value, min, max)) state.animateScrollToItem(wheelIndex(value, min, max))
    }

    Box(
        modifier
            .width(WHEEL_WIDTH)
            .height(ROW_HEIGHT * (2 * WHEEL_SIDE_ROWS + 1))
            .semantics {
                contentDescription = label
                stateDescription = "$value$unit"
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), min.toFloat()..max.toFloat(), steps = max - min - 1)
                setProgress { target ->
                    change(target.roundToInt().coerceIn(min, max))
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(ROW_HEIGHT).background(SnapColors.line.copy(alpha = 0.55f), SnapShapes.card))
        LazyColumn(
            state = state,
            flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Center),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = ROW_HEIGHT * WHEEL_SIDE_ROWS),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(count) { i ->
                val e = wheelEmphasis(i - scrollPx() / itemPx)
                Box(
                    Modifier.fillMaxWidth().height(ROW_HEIGHT).clickable(onClickLabel = "${wheelHours(i, min, max)}$unit 고르기") {
                        change(wheelHours(i, min, max))
                    },
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        "${wheelHours(i, min, max)}",
                        style = SnapType.display.copy(
                            fontSize = (20 + 16 * e).sp,
                            color = SnapColors.ink.copy(alpha = 0.25f + 0.75f * e),
                        ),
                        modifier = Modifier.padding(end = WHEEL_WIDTH - NUMBER_END),
                    )
                }
            }
        }
        // The unit stays right after the picked number, like "hours" in the iPhone timer; nudged down toward its baseline.
        Text(
            unit, style = SnapType.label.copy(color = SnapColors.ink),
            modifier = Modifier.align(Alignment.CenterStart).padding(start = NUMBER_END + 4.dp, top = 8.dp),
        )
    }
}

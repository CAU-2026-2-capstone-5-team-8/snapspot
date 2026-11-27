package com.capstone.snapspot.ui.widget

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.Text
import com.capstone.snapspot.R
import com.capstone.snapspot.core.NeighborhoodContent

private const val PAD_DP = 14f
/** Everything under the map except the suggestion rows: gaps, the course block, divider, sub-header and slack. */
private const val BELOW_MAP_DP = 10f + 44f + 8f + 1f + 6f + 18f + 12f
private const val MAP_MIN_DP = 100f
private const val MAP_MAX_DP = 260f
/** Two suggestions, as in the design; the map takes the rest of the height. */
private const val LARGE_SUGGESTIONS = 2

/**
 * The large (4x4) 동네 widget, no paging: the course map on top, the course's title and stats with 출발 under it,
 * then 근처에 이런 곳. Without a course the map shows what is around and the course block says how to get one.
 */
@Composable
fun NeighborhoodLarge(content: NeighborhoodContent) {
    val ctx = LocalContext.current
    val size = LocalSize.current
    val course = content.course
    val showRows = !content.stale && content.suggestions.isNotEmpty()
    val rows = if (showRows) minOf(content.suggestions.size, LARGE_SUGGESTIONS) else 1
    val mapW = size.width.value - 2 * PAD_DP
    val mapH = (size.height.value - 2 * PAD_DP - BELOW_MAP_DP - rows * SUGGEST_ROW_DP).coerceIn(MAP_MIN_DP, MAP_MAX_DP)

    MonoCard(padding = PAD_DP.dp) {
        NeighborhoodMapBox(
            spec = if (course != null) courseMap(content, course) else aroundMap(content),
            widthDp = mapW,
            heightDp = mapH,
            modifier = GlanceModifier.fillMaxWidth().height(mapH.dp).clickable(openApp(ctx, if (course != null) courseLink(course) else "map")),
        ) {
            Column(modifier = GlanceModifier.padding(8.dp)) { MapLabel(if (course != null) "가 볼 곳" else "내 주변") }
        }
        Spacer(GlanceModifier.height(10.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (course != null) {
                Column(modifier = GlanceModifier.defaultWeight().clickable(openApp(ctx, courseLink(course)))) {
                    Text(course.title, maxLines = 1, style = MonoText.title(15.sp))
                    val stats = listOfNotNull(courseStats(course), courseGifticons(course)).joinToString(" · ")
                    Text(stats, maxLines = 1, style = MonoText.muted(11.sp))
                }
                Spacer(GlanceModifier.width(8.dp))
                InkPill("출발", openApp(ctx, courseLink(course)), R.drawable.ic_w_nb_walk)
            } else {
                Column(modifier = GlanceModifier.defaultWeight().padding(end = 8.dp)) {
                    Text("가 볼 곳", maxLines = 1, style = MonoText.title(15.sp))
                    Text(COURSE_EMPTY, maxLines = 2, style = MonoText.muted(11.sp))
                }
                InkPill("지도 열기", openApp(ctx, "map"))
            }
        }
        Spacer(GlanceModifier.height(8.dp))
        MonoDivider()
        Spacer(GlanceModifier.height(6.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("근처에 이런 곳", maxLines = 1, modifier = GlanceModifier.defaultWeight(), style = MonoText.body(11.sp, bold = true))
            content.region?.takeIf { !content.stale }?.let { Text(it, maxLines = 1, style = MonoText.muted(11.sp)) }
        }
        when {
            content.stale -> CenteredLine(STALE_LINE)
            content.suggestions.isEmpty() -> CenteredLine(SUGGEST_EMPTY)
            else -> SuggestionRows(content.suggestions, rows * SUGGEST_ROW_DP, max = rows)
        }
    }
}

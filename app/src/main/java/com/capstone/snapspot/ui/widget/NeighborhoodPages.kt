package com.capstone.snapspot.ui.widget

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.background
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
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.capstone.snapspot.R
import com.capstone.snapspot.core.CourseCard
import com.capstone.snapspot.core.MapPin
import com.capstone.snapspot.core.MapSpec
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.NearBranchCard
import com.capstone.snapspot.core.NeighborhoodContent
import com.capstone.snapspot.core.PinKind
import com.capstone.snapspot.core.SuggestionCard
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.core.rowsThatFit
import com.capstone.snapspot.image.mapCaptureStamp
import com.capstone.snapspot.image.neighborhoodMap
import kotlinx.coroutines.CancellationException

// ---- Copy ----

internal const val COURSE_EMPTY = "가까이 저장한 곳이 3곳 이상이면 코스를 만들어 드려요"
internal const val NEAR_EMPTY = "근처에서 쓸 수 있는 기프티콘이 없어요"
internal const val SUGGEST_EMPTY = "앱에서 취향 추천을 보면 여기에도 보여요"
/** Pages 2 and 3 when the last position is too old to say what is around. */
internal const val STALE_LINE = "앱을 열면 주위를 다시 볼게요"

/** The app link that opens this course: the bundle the widget shows, not the app's first one. */
internal fun courseLink(c: CourseCard): String = "route/${c.bundleId}"

internal fun courseStats(c: CourseCard): String = "${c.placeCount}곳 · 걸어서 ${c.walkMinutes}분"
internal fun courseGifticons(c: CourseCard): String? = c.gifticonCount.takeIf { it > 0 }?.let { "기프티콘 ${it}장 같이 써요" }

// ---- Map specs (what each page's map shows) ----

/** The user's dot, only while the position is fresh. */
private fun NeighborhoodContent.me() = here.takeIf { !stale }

/** 가 볼 곳: the dotted route through the stops, the first stop as the main pin, the rest as rings. */
internal fun courseMap(content: NeighborhoodContent, course: CourseCard): MapSpec = MapSpec(
    pins = course.stops.mapIndexed { i, at -> MapPin(at, if (i == 0) PinKind.MAIN else PinKind.STOP) },
    // The user's dot only when they are near the course: from across the city it would shrink the course to a speck.
    me = content.me()?.takeIf { me -> course.stops.any { distanceMeters(me, it) <= COURSE_ME_M } },
    route = course.stops,
)

/** How close the user must be to a course stop for their dot to share the course map. */
private const val COURSE_ME_M = 1000.0

/** 지금 근처에서: the branch as the main pin, with a dotted line from the user to it. */
internal fun nearMap(content: NeighborhoodContent, near: NearBranchCard): MapSpec {
    val me = content.me()
    return MapSpec(
        pins = listOf(MapPin(near.at, PinKind.MAIN)),
        me = me,
        route = if (me != null) listOf(me, near.at) else emptyList(),
        // The branch card covers the bottom of the map: keep the pins above it.
        bottomInset = 0.4f,
    )
}

/** No course yet (large widget): what is around instead, the usable branch first. */
internal fun aroundMap(content: NeighborhoodContent): MapSpec = MapSpec(
    pins = listOfNotNull(content.nearBranch?.takeIf { !content.stale }?.let { MapPin(it.at, PinKind.MAIN) }) +
        content.suggestions.takeIf { !content.stale }.orEmpty().map { MapPin(it.at, PinKind.OTHER) },
    me = content.me(),
    route = emptyList(),
)

// ---- Shared pieces (the large widget uses them too) ----

/** The rendered map, tagged with its spec and size so a bitmap for another spec is never shown. */
private data class MapImage(val key: Triple<MapSpec, Int, Int>, val bitmap: Bitmap?)

/** Longest side of the map bitmap: widget bitmaps travel to the launcher in one parcel, so keep them modest. */
private const val MAP_MAX_PX = 720f

/**
 * The 동네 map at [widthDp] × [heightDp], drawn off the main thread. Until it is ready, or when there is no map,
 * a soft rounded block holds its place so the layout does not jump.
 */
@Composable
internal fun NeighborhoodMapBox(
    spec: MapSpec,
    widthDp: Float,
    heightDp: Float,
    modifier: GlanceModifier = GlanceModifier,
    overlay: (@Composable () -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val density = ctx.resources.displayMetrics.density
    val scale = minOf(density, MAP_MAX_PX / maxOf(widthDp, heightDp, 1f))
    val w = (widthDp * scale).toInt().coerceAtLeast(1)
    val h = (heightDp * scale).toInt().coerceAtLeast(1)
    // The capture time is in the key too: a new Kakao capture from the app redraws the map with it.
    val stamp = mapCaptureStamp(ctx)
    val key = Triple(spec, w, h)
    val state = produceState<MapImage?>(null, key, stamp) {
        val bitmap = try {
            neighborhoodMap(ctx, spec, w, h)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        value = MapImage(key, bitmap)
    }
    val bitmap = state.value?.takeIf { it.key == key }?.bitmap
    Box(modifier = modifier.background(MonoBg.fill)) {
        if (bitmap != null) {
            Image(
                ImageProvider(bitmap),
                contentDescription = "지도",
                contentScale = ContentScale.Crop,
                modifier = GlanceModifier.fillMaxSize(),
            )
        }
        overlay?.invoke()
    }
}

/** Ink pill with lime text (and an optional lime icon): the page's one main action. */
@Composable
internal fun InkPill(label: String, action: Action, icon: Int? = null) {
    Row(
        modifier = GlanceModifier.background(MonoBg.ink).padding(horizontal = 12.dp, vertical = 7.dp).clickable(action),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let {
            Image(ImageProvider(it), contentDescription = null, modifier = GlanceModifier.size(13.dp))
            Spacer(GlanceModifier.width(4.dp))
        }
        Text(label, maxLines = 1, style = MonoText.onInk(12.sp))
    }
}

/** Small white label sitting on the map's top-left corner ("지금 근처에서", "가 볼 곳"). */
@Composable
internal fun MapLabel(text: String) {
    Box(modifier = GlanceModifier.background(ImageProvider(R.drawable.ic_w_nb_label)).padding(horizontal = 9.dp, vertical = 4.dp)) {
        Text(text, maxLines = 1, style = MonoText.body(11.sp, bold = true))
    }
}

/** One neutral line centered in the space left (stale position, nothing this week). */
@Composable
internal fun CenteredLine(text: String, modifier: GlanceModifier = GlanceModifier.fillMaxSize()) {
    Column(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, maxLines = 2, style = TextStyle(color = mono(Mono.muted), fontSize = 12.sp, textAlign = TextAlign.Center))
    }
}

/** A suggestion row's height, plus its divider and slack for a large system font. */
internal const val SUGGEST_ROW_DP = 46f

/**
 * One 근처에 이런 곳 row: a light square with a pin, the name bold with "category · 380m" muted after it, and the
 * reason under. Opens the app's map.
 */
@Composable
internal fun SuggestionRow(s: SuggestionCard, square: Dp = 34.dp) {
    val ctx = LocalContext.current
    Row(
        modifier = GlanceModifier.fillMaxWidth().height((SUGGEST_ROW_DP - 3f).dp).clickable(openApp(ctx, "map")),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = GlanceModifier.size(square).background(MonoBg.fill), contentAlignment = Alignment.Center) {
            Image(ImageProvider(R.drawable.ic_w_nb_pin), contentDescription = null, modifier = GlanceModifier.size(square / 2))
        }
        Spacer(GlanceModifier.width(10.dp))
        Column(modifier = GlanceModifier.defaultWeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.name, maxLines = 1, style = MonoText.body(13.sp, bold = true))
                val meta = listOfNotNull(s.category.takeIf { it.isNotBlank() }, s.meters?.let { formatDistance(it.toDouble()) }).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Spacer(GlanceModifier.width(6.dp))
                    Text(meta, maxLines = 1, style = MonoText.muted(11.sp))
                }
            }
            if (s.reason.isNotBlank()) Text(s.reason, maxLines = 1, style = MonoText.muted(11.sp))
        }
    }
}

/** The suggestion rows that fit in [availableDp], with dividers between, in their own column (Glance caps children per container). */
@Composable
internal fun SuggestionRows(suggestions: List<SuggestionCard>, availableDp: Float, max: Int) {
    val n = rowsThatFit(availableDp, SUGGEST_ROW_DP, 1, max)
    Column(modifier = GlanceModifier.fillMaxWidth()) {
        suggestions.take(n).forEachIndexed { i, s ->
            if (i > 0) MonoDivider()
            SuggestionRow(s)
        }
    }
}

// ---- Medium (4x2): three pages ----

/** The left/right tap strips double as the card's side padding. */
private val EDGE = 14.dp
private const val TOP_DP = 12f
private const val DOTS_DP = 24f
private const val HEADER_DP = 26f

/**
 * The medium 동네 widget: 가 볼 곳 → 지금 근처에서 → 근처에 이런 곳, one at a time with page dots at the bottom.
 * Glance cannot swipe, so the dots jump to their page and thin strips along the edges go to the previous / next one.
 */
@Composable
fun NeighborhoodMedium(content: NeighborhoodContent) {
    val page = currentNeighborhoodPage()
    val size = LocalSize.current
    // Room the page gets: the cell minus the edge strips, the top padding and the dots.
    val pageW = size.width.value - 2 * EDGE.value
    val pageH = size.height.value - TOP_DP - DOTS_DP
    Row(modifier = GlanceModifier.fillMaxSize().background(MonoBg.card)) {
        Box(modifier = GlanceModifier.width(EDGE).fillMaxHeight().clickable(actionRunCallback<NeighborhoodPrevPage>())) {}
        Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight().padding(top = TOP_DP.dp)) {
            Column(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                when (page) {
                    NeighborhoodPage.COURSE -> CoursePage(content, pageW, pageH)
                    NeighborhoodPage.NEAR -> NearPage(content, pageW, pageH)
                    NeighborhoodPage.SUGGEST -> SuggestPage(content, pageH)
                }
            }
            Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PageDots(NeighborhoodPage.entries.size, page.ordinal, ::neighborhoodGoTo)
            }
        }
        Box(modifier = GlanceModifier.width(EDGE).fillMaxHeight().clickable(actionRunCallback<NeighborhoodNextPage>())) {}
    }
}

@Composable
private fun Header(title: String, trailing: String? = null) {
    Row(modifier = GlanceModifier.fillMaxWidth().height(HEADER_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, maxLines = 1, modifier = GlanceModifier.defaultWeight(), style = MonoText.title())
        trailing?.let { Text(it, maxLines = 1, style = MonoText.muted(11.sp)) }
    }
}

/** A short 4x2 cell drops the empty state's icon so the line and button still fit. */
private fun compactEmpty(pageH: Float) = pageH - HEADER_DP < 120f

/**
 * 1장 가 볼 곳: the course in words on the left (label, title, stops and walk, gifticons on the way, 출발) and its
 * map on the right. Shown even when the position is old: the course is made from saved places.
 */
@Composable
private fun CoursePage(content: NeighborhoodContent, pageW: Float, pageH: Float) {
    val ctx = LocalContext.current
    val course = content.course
    if (course == null) {
        Header("가 볼 곳")
        EmptyState(COURSE_EMPTY, button = "지도 열기", host = "map", icon = R.drawable.ic_w_quick_route, compact = compactEmpty(pageH))
        return
    }
    val mapW = (pageW * 0.52f).coerceAtLeast(100f)
    Row(modifier = GlanceModifier.fillMaxSize().padding(bottom = 2.dp)) {
        Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight().padding(end = 10.dp).clickable(openApp(ctx, courseLink(course)))) {
            Text("가 볼 곳", maxLines = 1, style = MonoText.muted(11.sp))
            Text(course.title, maxLines = 2, style = MonoText.title(COURSE_TITLE_SP.sp))
            Spacer(GlanceModifier.height(4.dp))
            Text(courseStats(course), maxLines = 1, style = MonoText.muted(11.sp))
            courseGifticons(course)?.let { Text(it, maxLines = 1, style = MonoText.muted(11.sp)) }
            // The places on the way, in walking order, in whatever room is left above 출발 (no numbers: the dots
            // match the map's pins). Glance cannot say how the title wrapped, so its height is worked out from its length.
            val titleSize = COURSE_TITLE_SP * ctx.resources.configuration.fontScale
            val titleDp = if (fitsOneLine(course.title, titleSize, pageW - mapW - 10f)) TITLE_LINE_DP else 2 * TITLE_LINE_DP
            val room = ((pageH - COURSE_TEXT_DP - titleDp - (if (courseGifticons(course) != null) 15f else 0f)) / STOP_LINE_DP).toInt()
            val (names, more) = stopLines(course.stopNames, room.coerceAtMost(STOP_LINES_MAX))
            if (names.isNotEmpty()) {
                // Their own column: Glance caps children per container, and four names here would push 출발 past it.
                Column(modifier = GlanceModifier.fillMaxWidth().padding(top = 6.dp)) {
                    names.forEachIndexed { i, name -> StopLine(name, main = i == 0) }
                    more?.let { StopLine(it, main = false, dot = false) }
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            InkPill("출발", openApp(ctx, courseLink(course)), R.drawable.ic_w_nb_walk)
        }
        NeighborhoodMapBox(
            courseMap(content, course),
            widthDp = mapW,
            heightDp = pageH - 2f,
            modifier = GlanceModifier.width(mapW.dp).fillMaxHeight().clickable(openApp(ctx, courseLink(course))),
        )
    }
}

/** Label, the stats line, the gaps and the 출발 pill: what the left column needs besides the title and the names. */
private const val COURSE_TEXT_DP = 15f + 4f + 15f + 6f + 40f
private const val COURSE_TITLE_SP = 16f
/** One line of the title. */
private const val TITLE_LINE_DP = 22f
private const val STOP_LINE_DP = 17f
/** The names share one column, and Glance keeps ten children at most. */
private const val STOP_LINES_MAX = 8

/** Counts Hangul a full em and the rest 0.7em, wide on purpose: a wrongly guessed second line only costs a name, a missed one pushes 출발 out. */
internal fun fitsOneLine(text: String, sizeDp: Float, widthDp: Float): Boolean =
    text.sumOf { c -> if (c == ' ') 0.3 else if (c.code < 0x2E80) 0.7 else 1.0 } * sizeDp <= widthDp

/** The stop names for [room] lines, and the last line when they do not all fit: "외 N곳" for the ones left out. */
internal fun stopLines(names: List<String>, room: Int): Pair<List<String>, String?> = when {
    room <= 0 -> emptyList<String>() to null
    names.size <= room -> names to null
    // One line cannot hold a name and the count: the first stop alone, as before.
    room == 1 -> names.take(1) to null
    else -> names.take(room - 1) to "외 ${names.size - (room - 1)}곳"
}

/** One place on the way: a small dot (ink for the first stop, like its pin) and the name, muted. No [dot] for the "외 N곳" line. */
@Composable
private fun StopLine(name: String, main: Boolean, dot: Boolean = true) {
    Row(modifier = GlanceModifier.fillMaxWidth().height(STOP_LINE_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(GlanceModifier.size(5.dp).let { if (dot) it.background(if (main) MonoBg.circleInk else MonoBg.circleOutline) else it })
        Spacer(GlanceModifier.width(6.dp))
        Text(name, maxLines = 1, style = MonoText.muted(11.sp))
    }
}

/**
 * 2장 지금 근처에서: the map fills the page with a label on top and a white card along the bottom: the branch and
 * how far, the gifticon and its D-day, and 길찾기. The card opens the gifticon.
 */
@Composable
private fun NearPage(content: NeighborhoodContent, pageW: Float, pageH: Float) {
    val near = content.nearBranch
    if (content.stale) {
        Header("지금 근처에서")
        CenteredLine(STALE_LINE)
        return
    }
    if (near == null) {
        Header("지금 근처에서")
        EmptyState(NEAR_EMPTY, button = null, compact = compactEmpty(pageH))
        return
    }
    NeighborhoodMapBox(
        nearMap(content, near),
        widthDp = pageW,
        heightDp = pageH - 2f,
        modifier = GlanceModifier.fillMaxSize().padding(bottom = 2.dp),
    ) {
        Column(modifier = GlanceModifier.fillMaxSize().padding(6.dp)) {
            MapLabel("지금 근처에서")
            Spacer(GlanceModifier.defaultWeight())
            NearCard(near)
        }
    }
}

/** The white card on the 지금 근처에서 map: "메가MGC커피 성수역점 120m" / "(ICE)메가리카노 · D-3", then 길찾기. */
@Composable
internal fun NearCard(near: NearBranchCard) {
    val ctx = LocalContext.current
    Row(
        modifier = GlanceModifier.fillMaxWidth().background(ImageProvider(R.drawable.ic_w_nb_panel))
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = GlanceModifier.defaultWeight().clickable(openGifticon(ctx, near.couponId))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(near.branchName, maxLines = 1, style = MonoText.body(13.sp, bold = true))
                Spacer(GlanceModifier.width(6.dp))
                Text(formatDistance(near.meters.toDouble()), maxLines = 1, style = MonoText.muted(11.sp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val benefit = near.benefit.takeIf { it.isNotBlank() } ?: near.brand
                Text(benefit, maxLines = 1, style = MonoText.muted(11.sp))
                near.dDay?.let {
                    Text(" · ", maxLines = 1, style = MonoText.muted(11.sp))
                    Text(it, maxLines = 1, style = MonoText.dDay(near.urgent, 11.sp))
                }
            }
        }
        Spacer(GlanceModifier.width(8.dp))
        InkPill("길찾기", walkDirections(near.branchName, near.at))
    }
}

/** 3장 근처에 이런 곳: up to three places like the ones the user saves, with the neighborhood name at the right. */
@Composable
private fun SuggestPage(content: NeighborhoodContent, pageH: Float) {
    Header("근처에 이런 곳", content.region?.takeIf { !content.stale })
    when {
        content.stale -> CenteredLine(STALE_LINE)
        content.suggestions.isEmpty() -> EmptyState(SUGGEST_EMPTY, button = null, icon = R.drawable.ic_w_quick_map, compact = compactEmpty(pageH))
        else -> {
            Spacer(GlanceModifier.height(2.dp))
            SuggestionRows(content.suggestions, pageH - HEADER_DP - 2f, max = 3)
        }
    }
}

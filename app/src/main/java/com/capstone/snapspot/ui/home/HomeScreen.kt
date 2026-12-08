package com.capstone.snapspot.ui.home

import com.capstone.snapspot.ui.components.rememberStayTimes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocationSearching
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material.icons.outlined.Info
// Renamed: `Place` here is the saved-place model.
import androidx.compose.material.icons.outlined.Place as PlaceIcon
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.R
import com.capstone.snapspot.core.BRANCH_RADIUS_M
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.CourseStart
import com.capstone.snapspot.core.MAP_MIN_SEARCH_ZOOM
import com.capstone.snapspot.core.URGENT_DAYS
import com.capstone.snapspot.core.BrandChoice
import com.capstone.snapspot.core.Visit
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.brandKeyOfRegion
import com.capstone.snapspot.core.couponsForBrand
import com.capstone.snapspot.core.dDay
import com.capstone.snapspot.core.daysLeft
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.hours
import com.capstone.snapspot.core.MealWindow
import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.alertPauseState
import com.capstone.snapspot.core.isMeal
import com.capstone.snapspot.core.legSeconds
import com.capstone.snapspot.core.mealWindowAt
import com.capstone.snapspot.core.placeWalkSeconds
import com.capstone.snapspot.core.roundedTime
import com.capstone.snapspot.core.schedule
import com.capstone.snapspot.core.stayMinutes
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.core.limitBranches
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.tasteReason
import com.capstone.snapspot.core.needsMapSearch
import com.capstone.snapspot.core.placeDaysLeft
import com.capstone.snapspot.core.placeEnded
import com.capstone.snapspot.core.untilLabel
import com.capstone.snapspot.ui.add.PhotoSourceFab
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.ConfirmDelete
import com.capstone.snapspot.ui.components.Dot
import com.capstone.snapspot.ui.components.QuietButton
import com.capstone.snapspot.ui.components.FloatingChip
import com.capstone.snapspot.ui.components.Gap
import com.capstone.snapspot.ui.components.NearChip
import com.capstone.snapspot.ui.components.Notice
import com.capstone.snapspot.ui.components.PrimaryButton
import com.capstone.snapspot.ui.components.SecondaryButton
import com.capstone.snapspot.ui.components.Segmented
import com.capstone.snapspot.ui.components.SheetHandle
import com.capstone.snapspot.ui.components.Shot
import com.capstone.snapspot.ui.map.MapBranch
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import com.capstone.snapspot.core.fitAround
import com.capstone.snapspot.ui.map.MapFit
import com.capstone.snapspot.ui.map.MapPlace
import com.capstone.snapspot.ui.map.SpotMap
import com.capstone.snapspot.ui.map.brandTone
import com.capstone.snapspot.ui.map.brandToneIndex
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType
import kotlin.math.roundToInt
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Tab { PLACES, COUPONS }

/** Extra bottom padding for the sheet list while collapsed: the part of the list that sits below the visible peek. */
internal fun collapsedListPadding(sheetHeight: androidx.compose.ui.unit.Dp, peek: androidx.compose.ui.unit.Dp, collapsed: Boolean) =
    if (collapsed) (sheetHeight - peek).coerceAtLeast(0.dp) else 0.dp

/** The chip row over the map, under the status bar: 8dp above it, a 40dp chip, 8dp below. */
private val TOP_CHIPS = 56.dp

/** [SheetHandle]'s height: a 4dp bar with 8dp above and below. */
private val SHEET_HANDLE = 20.dp

/** Rows of one list share a card: only the first and last rows round their outer corners. */
private fun groupShape(i: Int, n: Int): Shape {
    val r = 10.dp
    return when {
        n == 1 -> SnapShapes.card
        i == 0 -> RoundedCornerShape(topStart = r, topEnd = r)
        i == n - 1 -> RoundedCornerShape(bottomStart = r, bottomEnd = r)
        else -> RoundedCornerShape(0.dp)
    }
}

/**
 * The map fills the screen; the list lives in a bottom sheet (45% when collapsed). An open bundle swaps the sheet
 * for its walking route and the top-left chip for a way back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onSearch: () -> Unit,
    /** Set while the clipboard holds an image the user has not added yet. */
    onPaste: (() -> Unit)?,
    onStatus: () -> Unit,
    onSettings: () -> Unit,
    onCoupon: (String) -> Unit,
    /** Opens the form on a saved place, to change it. */
    onEditPlace: (Place) -> Unit,
    /** Place ids in order, and whether the order is a course's. */
    /** Places by id, in order; with the second argument they are a course, and it says when it starts. */
    onShare: (List<String>, CourseStart?) -> Unit,
    onAskPermissions: () -> Unit,
) {
    val places by vm.places.collectAsState()
    val coupons by vm.coupons.collectAsState()
    val here by vm.here.collectAsState()
    val dot by vm.dot.collectAsState()
    val hereName by vm.hereName.collectAsState()
    val win by vm.window.collectAsState()
    val perms by vm.perms.collectAsState()
    val watching by vm.watching.collectAsState()
    val pausedUntil by vm.alertsPausedUntil.collectAsState()
    val showRadius by vm.showAlertRadius.collectAsState()
    val stayTimes = rememberStayTimes()
    val registration by vm.registration.collectAsState()
    val mutedIds by vm.mutedPlaceIds.collectAsState()
    val mutedBrands by vm.mutedBrandKeys.collectAsState()
    val focus by vm.focus.collectAsState()
    val selected by vm.selected.collectAsState()
    val bundleItems by vm.bundles.collectAsState()
    val openBundle by vm.openBundle.collectAsState()
    val course by vm.openCourse.collectAsState()
    val routePicker by vm.routePicker.collectAsState()
    val couponsOn by vm.withCoupons.collectAsState()
    val walks by vm.walks.collectAsState()
    val found by vm.mapBranches.collectAsState()
    val following by vm.following.collectAsState()
    val camera by vm.camera.collectAsState()
    val searchAt by vm.mapSearchAt.collectAsState()
    val suggestions by vm.suggestions.collectAsState()
    // The suggestion whose card is up, after its row was tapped.
    var suggested by remember { mutableStateOf<Suggestion?>(null) }
    val open = course
    var tab by rememberSaveable { mutableStateOf(Tab.PLACES) }
    var deletingPlace by remember { mutableStateOf<Place?>(null) }
    // A long press asks what to do with the place: change it or delete it.
    var pressedPlace by remember { mutableStateOf<Place?>(null) }
    var deletingCoupon by remember { mutableStateOf<Coupon?>(null) }
    // The place whose card is up over the map, after its pin was tapped.
    var info by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    /** Which gifticon branches the map draws: every brand's nearest (the default), one brand's key, or none. */
    var branchView by rememberSaveable { mutableStateOf(BRANCHES_ALL) }
    val listState = rememberLazyListState()
    val sheet = rememberBottomSheetScaffoldState()
    val now = System.currentTimeMillis()
    // Nothing else recomposes a course left open: its "leaving now" times follow this clock.
    val clock = minuteClock()
    val near = nearPlaces(places, here, now)
    // Counted like the 기프티콘 tab counts usable gifticons: ended places are listed (last) but not counted.
    val openPlaces = openPlaceCount(places, now)
    val header = listHeader(perms.alertsOn, bundleItems.isNotEmpty())
    val scope = rememberCoroutineScope()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    // Back closes an open route instead of leaving the app.
    BackHandler(enabled = openBundle != null) { vm.closeRoute() }
    BackHandler(enabled = info != null) { info = null }
    BackHandler(enabled = suggested != null) { suggested = null }
    // Row taps and bundle opens move the map: collapse the sheet so the result is visible.
    val showMap: () -> Unit = { scope.launch { sheet.bottomSheetState.partialExpand() } }

    // Tapping a pin scrolls the list to that row.
    LaunchedEffect(selected, tab, open, header) {
        val id = selected ?: return@LaunchedEffect
        val i = places.indexOfFirst { it.id == id }
        if (open == null && tab == Tab.PLACES && i >= 0) listState.animateScrollToItem(header + i)
    }

    // Each gifticon brand keeps one color on the map and in the route, in the order the brands were first saved.
    val tones = brandToneIndex(coupons.map { it.coupon }.sortedBy { it.createdAt }.map { brandKey(it.brand) })
    // An open bundle numbers its stops in walking order; coupon stops are the branch the route picked.
    val stops = open?.let { routeStops(it) }.orEmpty()
    val numberOf = stops.mapIndexedNotNull { i, st -> st.placeId?.let { it to i + 1 } }.toMap()
    // Leaving now: when the course reaches each stop, by the street path's time once TMAP answers.
    val visits = open?.let { o ->
        schedule(clock, legSeconds(o.start, stops.map { it.at }, walks[o.walkKey]?.seconds), stops.map { stayMinutes(it.category, it.placeId == null, stayTimes) })
    }.orEmpty()
    // Follows the streets once TMAP answers, straight lines until then.
    val walked = open?.let { walks[it.walkKey]?.line }
    // A place whose end date has passed stays in the list but leaves the map.
    val mapPlaces = places.filter { !placeEnded(it, now) }.map {
        MapPlace(
            // Alert circles show only when switched on in the settings, and while the route is still straight
            // lines; once it follows the streets, only the line and numbered stops show, since the circles would clutter it.
            it.id, Coords(it.latitude, it.longitude), if (!showRadius || walked != null) 0.0 else it.radius.toDouble(), it.imageUri, placeEnded(it, now),
            it.id == selected, numberOf[it.id], near = it.id in near,
        )
    } + stops.mapIndexedNotNull { i, st ->
        if (st.placeId != null) null
        else MapPlace("route-$i", st.at, 0.0, null, ended = false, selected = false, number = i + 1, couponStop = true, tone = tones[brandKey(st.brand.orEmpty())] ?: 0)
    }
    val routeLine = if (open == null) emptyList() else walked ?: open.line
    // Gifticon branches: the alert plan's around the user plus what the map looked up where it was looking,
    // drawn only near the user (while following) or the map's center: each brand's nearest, or one brand's few.
    val urgentBrands = coupons.filter { it.urgent }.map { brandKey(it.coupon.brand) }.toSet()
    val branchPins: Map<String, Pair<Coords, Boolean>> =
        found.mapValues { (id, b) -> Coords(b.latitude, b.longitude) to (brandKeyOfRegion(id) in urgentBrands) } +
            win?.branches.orEmpty().mapValues { (_, b) -> Coords(b.latitude, b.longitude) to b.urgent }
    // One chip per brand of an unused gifticon, in the list's order (expiring first).
    val brands = coupons.filter { it.active }.map { brandKey(it.coupon.brand) to it.coupon.brand }.distinctBy { it.first }
    val view = branchView.takeIf { v -> v == BRANCHES_NONE || v == BRANCHES_ALL || brands.any { it.first == v } } ?: BRANCHES_ALL
    val shown = if (view == BRANCHES_NONE) emptySet() else limitBranches(
        branchPins.mapValues { it.value.first }, if (following) here else camera?.first ?: here, view.takeIf { it != BRANCHES_ALL },
    )
    // Spreading a brand also zooms the map, around the same center, until its nearest branches all show.
    var fit by remember { mutableStateOf<MapFit?>(null) }
    fun spreadBrand(key: String) {
        branchView = key
        val center = if (following) here else camera?.first ?: here
        val spot = center?.let { c ->
            limitBranches(branchPins.mapValues { it.value.first }, c, key).mapNotNull { branchPins[it]?.first }
        }.orEmpty()
        if (center != null && spot.isNotEmpty()) {
            fit = MapFit(fitAround(center, spot), System.nanoTime())
            vm.holdZoom(true)
        }
        if (vm.takeSpreadHint()) Toast.makeText(ctx, "같은 핀을 한 번 더 누르면 기프티콘을 열어요", Toast.LENGTH_SHORT).show()
    }
    // An open course numbers the branches it stops at; the other gift pins would sit on those numbers.
    val mapBranches = if (openBundle != null) emptyList() else branchPins.filterKeys { it in shown }.map { (id, v) ->
        MapBranch(id, v.first, v.second, here?.let { distanceMeters(it, v.first) <= BRANCH_RADIUS_M } == true, tones[brandKeyOfRegion(id)] ?: 0)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(SnapColors.bg)) {
        val peek = maxHeight * 0.45f
        // Pulled all the way up, the sheet stops under the chip row instead of covering its lower half.
        val sheetHeight = (maxHeight - statusTop - TOP_CHIPS - SHEET_HANDLE).coerceAtLeast(peek)
        BottomSheetScaffold(
            scaffoldState = sheet,
            sheetPeekHeight = peek,
            sheetShape = SnapShapes.sheet,
            sheetContainerColor = SnapColors.bg,
            sheetShadowElevation = 8.dp,
            sheetDragHandle = { SheetHandle() },
            containerColor = SnapColors.bg,
            sheetContent = {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().height(sheetHeight),
                    // Collapsed, only `peek` of the full-height list shows: pad the rest so the last rows can scroll to the top.
                    contentPadding = PaddingValues(
                        start = SnapSpace.gutter, end = SnapSpace.gutter,
                        bottom = 96.dp + navBottom + collapsedListPadding(sheetHeight, peek, sheet.bottomSheetState.targetValue == SheetValue.PartiallyExpanded),
                    ),
                ) {
                    if (openBundle == null) {
                        // Header rows: keep in step with listHeader().
                        item(key = "headline") {
                            HeadlineTitle(
                                homeHeadline(hereName, near.size, openPlaces.takeIf { it > 0 } ?: places.size, perms.alertsOn),
                                Modifier.padding(start = 4.dp, top = 4.dp, bottom = 12.dp),
                            )
                        }
                        if (!perms.alertsOn) item(key = "notice") {
                            Notice(
                                if (!perms.net && perms.bg) "휴대폰의 \"Google 위치 정확도\"가 꺼져 있어서 앱을 닫으면 알림이 오지 않아요."
                                else "앱을 닫아도 알림을 받으려면 알림 권한과 위치 \"항상 허용\"이 필요해요.",
                                "권한 설정하기" to onAskPermissions,
                                Modifier.padding(bottom = SnapSpace.gap),
                            )
                        }
                        if (bundleItems.isNotEmpty()) item(key = "bundles") {
                            LazyRow(Modifier.padding(bottom = SnapSpace.gap), horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap)) {
                                items(bundleItems, key = { it.bundle.id }) { b ->
                                    BundleCard(b, Modifier.fillParentMaxWidth(if (bundleItems.size == 1) 1f else 0.86f)) { info = null; vm.chooseRoutePlaces(b.bundle.id) }
                                }
                            }
                        }
                        item(key = "tabs") {
                            Segmented(
                                options = Tab.entries,
                                value = tab,
                                onChange = { tab = it },
                                format = { if (it == Tab.PLACES) "장소 $openPlaces" else "기프티콘 ${coupons.count { c -> c.active }}" },
                                modifier = Modifier.padding(bottom = SnapSpace.gap),
                            )
                        }
                        if (tab == Tab.PLACES) {
                            if (places.isEmpty()) item(key = "empty") {
                                if (coupons.isEmpty()) Empty("스크린샷 한 장으로 시작해 보세요", "가 보고 싶은 곳의 스크린샷을 넣으면 근처를 지날 때 알려 드려요.")
                                else Empty("저장한 장소가 없어요", "가 보고 싶은 곳의 스크린샷을 넣으면 근처를 지날 때 알려 드려요. 기프티콘은 기프티콘 탭에 있어요.")
                            }
                            itemsIndexed(places, key = { _, p -> p.id }) { i, p ->
                                PlaceRow(
                                    p, here?.let { distanceMeters(it, Coords(p.latitude, p.longitude)) }, near = p.id in near,
                                    ended = placeEnded(p, now), selected = p.id == selected, shape = groupShape(i, places.size), muted = p.id in mutedIds,
                                    onClick = { vm.focusOn(p.id); showMap() }, onLongClick = { pressedPlace = p },
                                )
                            }
                            if (suggestions.isNotEmpty()) {
                                item(key = "taste-head") {
                                    Text(TASTE_TITLE, style = SnapType.title.copy(fontSize = 15.sp), modifier = Modifier.padding(start = 4.dp, top = SnapSpace.gutter, bottom = SnapSpace.gap))
                                }
                                itemsIndexed(suggestions, key = { _, sg -> "taste-${sg.kakaoId}" }) { i, sg ->
                                    SuggestionRow(sg, groupShape(i, suggestions.size)) { suggested = sg }
                                }
                            }
                        } else {
                            if (coupons.isEmpty()) item(key = "empty") { Empty("저장한 기프티콘이 없어요", "기프티콘 스크린샷을 넣으면 그 브랜드 지점 근처에서 알려 드려요.") }
                            itemsIndexed(coupons, key = { _, c -> c.coupon.id }) { i, item ->
                                TicketRow(item, tones[brandKey(item.coupon.brand)] ?: 0, now, groupShape(i, coupons.size), muted = brandKey(item.coupon.brand) in mutedBrands, onClick = { onCoupon(item.coupon.id) }, onLongClick = { deletingCoupon = item.coupon })
                            }
                        }
                    } else if (open != null) {
                        item(key = "bundle-head") {
                            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
                                BigTitle(
                                    courseStopsText(stops.count { it.placeId != null }, stops.count { it.placeId == null }),
                                    "걸어서 ${walks[open.walkKey]?.minutes ?: open.minutes}분", Modifier.weight(1f),
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("기프티콘 포함", style = SnapType.label)
                                    Gap(6.dp)
                                    Switch(
                                        checked = open.bundle.id in couponsOn,
                                        onCheckedChange = { vm.toggleCoupons(open.bundle.id) },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
                                            uncheckedThumbColor = SnapColors.muted, uncheckedTrackColor = SnapColors.surface, uncheckedBorderColor = SnapColors.muted,
                                        ),
                                    )
                                }
                            }
                        }
                        if (open.bundle.id in couponsOn && open.brandChoices.isNotEmpty()) item(key = "bundle-brands") {
                            BrandChips(open.brandChoices, tones, onToggle = { vm.toggleCourseBrand(open.bundle.id, it) })
                        }
                        item(key = "bundle-edit") {
                            Row(Modifier.padding(bottom = SnapSpace.gap), horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap)) {
                                SecondaryButton("코스 변경", { info = null; vm.chooseRoutePlaces(open.bundle.id) }, Modifier.weight(1f))
                                // The walking order on screen; gifticon stops stay out of it.
                                SecondaryButton("QR로 공유", { info = null; onShare(stops.mapNotNull { it.placeId }, courseStart(open, stops, visits, walks[open.walkKey]?.seconds)) }, Modifier.weight(1f))
                            }
                        }
                        item(key = "route-start") {
                            RouteStartNotice(open.start != null, locationKnown = here != null)
                        }
                        visits.lastOrNull()?.let { last ->
                            item(key = "route-times") {
                                Text(
                                    "지금 출발하면 ${clockText(last.leaveAt)}쯤 끝나요. 머무는 시간은 어림한 값이에요.",
                                    style = SnapType.meta, modifier = Modifier.padding(start = 4.dp, top = SnapSpace.gap, bottom = SnapSpace.gap),
                                )
                            }
                        }
                        if (open.couponsLoading) item(key = "bundle-loading") {
                            Notice("이 코스에서 쓸 기프티콘 지점을 찾고 있어요.", modifier = Modifier.padding(bottom = SnapSpace.gap))
                        }
                        if (open.couponsFailed) item(key = "bundle-failed") {
                            Notice(
                                if (open.coupons.isEmpty()) "기프티콘 지점을 불러오지 못했어요" else "일부 기프티콘 지점을 불러오지 못했어요",
                                modifier = Modifier.padding(bottom = SnapSpace.gap),
                            )
                        }
                        itemsIndexed(stops, key = { i, _ -> "stop-$i" }) { i, st ->
                            val p = places.firstOrNull { it.id == st.placeId }
                            StopRow(
                                i + 1, st, p, near = p != null && p.id in near, tone = tones[brandKey(st.brand.orEmpty())] ?: 0, shape = groupShape(i, stops.size),
                                arriveAt = visits.getOrNull(i)?.arriveAt,
                                // Auto sort moved this restaurant to a meal time: its chip says why when tapped.
                                mealMoved = open.selection?.mealFits.orEmpty().any { it.placeId == st.placeId },
                                onClick = p?.let { { vm.focusOn(it.id); showMap() } },
                                // The same long press as in the place list: change or delete the place.
                                onLongClick = p?.let { { pressedPlace = it } },
                            )
                        }
                        item(key = "bundle-preview") {
                            SecondaryButton("알림 미리 보기", { vm.previewBundle(open.bundle.id) }, Modifier.fillMaxWidth().padding(top = SnapSpace.gap))
                        }
                    } else {
                        item(key = "route-solving") {
                            Notice("선택한 장소로 코스를 만들고 있어요.", modifier = Modifier.padding(vertical = SnapSpace.gap))
                        }
                    }
                }
            },
        ) { _ ->
            Box(Modifier.fillMaxSize()) {
                SpotMap(
                    places = mapPlaces,
                    branches = mapBranches,
                    here = dot ?: here,
                    focus = focus,
                    fit = fit,
                    modifier = Modifier.fillMaxSize(),
                    route = routeLine,
                    padBottom = peek,
                    onCameraRest = vm::onCameraRest,
                    start = camera,
                    onFocusDone = vm::focusDone,
                    onPinClick = { id ->
                        // A gifticon pin (a branch, or a coupon stop on the route) opens its brand's soonest-expiring gifticon.
                        val brand = when {
                            places.any { it.id == id } -> null
                            id.startsWith("route-") -> stops.getOrNull(id.removePrefix("route-").toIntOrNull() ?: -1)?.brand?.let(::brandKey)
                            else -> brandKeyOfRegion(id)
                        }
                        val gift = brand?.let { couponsForBrand(coupons.map { it.coupon }, it, now).firstOrNull() }
                        // A branch pin first spreads out its brand's nearby branches; tapped again, it opens the gifticon.
                        val spread = !id.startsWith("route-") && brand != null && view != brand && brands.any { it.first == brand }
                        when {
                            spread -> spreadBrand(brand!!)
                            gift != null -> onCoupon(gift.id)
                            places.any { it.id == id } -> { tab = Tab.PLACES; vm.focusOn(id); info = id }
                            else -> vm.focusOn(id)
                        }
                    },
                )
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (openBundle == null) {
                        FloatingChip(Modifier.weight(1f, fill = false)) { Text("SnapSpot", style = SnapType.logo) }
                    } else {
                        FloatingChip(Modifier.weight(1f, fill = false), onClick = { vm.closeRoute() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "코스 닫기", tint = SnapColors.ink, modifier = Modifier.size(18.dp))
                            Gap(6.dp)
                            Text("내가 고른 코스", style = SnapType.title.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Gap(8.dp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val pause = alertPauseState(pausedUntil, clock).mode
                        // Resting is undone in the settings; everything else is explained on the status screen.
                        WatchChip(perms.alertsOn, registration.latest?.confirmed == true, watching, pause, if (perms.alertsOn && pause != AlertMode.ON) onSettings else onStatus)
                        Gap(8.dp)
                        FloatingChip(onClick = onSettings) {
                            Icon(Icons.Filled.Settings, contentDescription = "설정", tint = SnapColors.ink, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                // Reads as the last chip of the brand row beside it: the same top, height and shadow.
                Box(
                    Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 64.dp, end = 12.dp).size(36.dp)
                        .shadow(3.dp, SnapShapes.card).clip(SnapShapes.card).background(SnapColors.surface).clickable { vm.focusHere() },
                    contentAlignment = Alignment.Center,
                ) {
                    // Filled and blue while the map follows the user; hollow once a hand has moved it away.
                    Icon(
                        if (following) Icons.Filled.MyLocation else Icons.Filled.LocationSearching,
                        contentDescription = if (following) "지도가 내 위치를 따라가는 중" else "내 위치로",
                        tint = if (following) SnapColors.me else SnapColors.ink2,
                        modifier = Modifier.size(20.dp),
                    )
                }
                val withChips = openBundle == null && brands.isNotEmpty()
                if (withChips) {
                    BrandChips(
                        brands, view, tones, onPick = { v ->
                            if (v == BRANCHES_ALL || v == BRANCHES_NONE) { branchView = v; vm.holdZoom(false) } else spreadBrand(v)
                        },
                        // Ends 8dp before the location button (12dp from the edge, 36dp wide); the chips start 8dp into the row.
                        modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(top = 56.dp, end = 56.dp),
                    )
                }
                // After moving the map by hand far from the last search: look up gifticon branches there.
                val rest = camera
                if (openBundle == null && !following && rest != null && coupons.any { it.active } && view != BRANCHES_NONE) {
                    val chip = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = if (withChips) 112.dp else 64.dp)
                    if (rest.second < MAP_MIN_SEARCH_ZOOM) {
                        FloatingChip(chip) { Text("지도를 확대하면 지점을 찾을 수 있어요", style = SnapType.label) }
                    } else if (needsMapSearch(searchAt, rest.first)) {
                        FloatingChip(chip, onClick = { vm.searchMap(rest.first) }) {
                            Icon(Icons.Filled.Search, contentDescription = null, tint = SnapColors.ink, modifier = Modifier.size(16.dp))
                            Gap(6.dp)
                            Text("이 지역 기프티콘 지점 찾기", style = SnapType.label.copy(color = SnapColors.ink))
                        }
                    }
                }
            }
        }
        if (openBundle == null) {
            PhotoSourceFab(onCamera = onCamera, onGallery = onGallery, onSearch = onSearch, onPaste = onPaste)
        }
        places.firstOrNull { it.id == info }?.let { p ->
            val bundle = bundleItems.firstOrNull { b -> b.bundle.places.any { it.id == p.id } }
            PlaceCard(
                p, now,
                muted = p.id in mutedIds,
                onToggleMute = { vm.setPlaceMuted(p, p.id !in mutedIds) },
                onRoute = bundle?.takeIf { it.bundle.id != openBundle }?.let { b -> { info = null; vm.chooseRoutePlaces(b.bundle.id) } },
                onShare = { info = null; onShare(listOf(p.id), null) }.takeIf { !placeEnded(p, now) },
                onClose = { info = null },
            )
        }
    }

    routePicker?.let { request ->
        val source = bundleItems.firstOrNull { it.bundle.id == request.bundleId }
        if (source != null) {
            RoutePlacePicker(
                requestId = request.token,
                places = places,
                originalIds = source.bundle.places.map { it.id }.toSet(),
                initialIds = request.initialIds,
                initialOrderedPlaceIds = request.initialOrderedPlaceIds,
                initialMealFits = request.initialMealFits,
                here = here,
                now = clock,
                onDismiss = vm::dismissRoutePlacePicker,
                onPlaceLongPress = { pressedPlace = it },
                gifts = if (source.bundle.id !in couponsOn) emptyList() else {
                    val placed = routeStops(source).filter { it.placeId == null }
                    source.brandChoices.map { ch ->
                        GiftChoice(ch.key, placed.firstOrNull { brandKey(it.brand.orEmpty()) == ch.key }?.name ?: ch.brand, ch.on)
                    }
                },
                onApply = { ids, mealFits, giftsOff ->
                    vm.applyRoutePlaces(ids, mealFits, giftsOff).also { applied ->
                        if (applied) showMap()
                    }
                },
            )
        }
    }

    suggested?.let { sg ->
        SuggestionCard(sg, onSave = { vm.saveSuggestion(sg); suggested = null }, onDislike = { vm.dislikeSuggestion(sg); suggested = null }, onClose = { suggested = null })
    }

    pressedPlace?.let { p ->
        PlaceActions(
            p.name,
            onEdit = { pressedPlace = null; onEditPlace(p) },
            onDelete = { pressedPlace = null; deletingPlace = p },
            onDismiss = { pressedPlace = null },
        )
    }
    deletingPlace?.let { p ->
        ConfirmDelete("${p.name} 삭제", "이 장소의 근처 알림도 함께 꺼져요.", onConfirm = { vm.deletePlace(p); deletingPlace = null }, onDismiss = { deletingPlace = null })
    }
    deletingCoupon?.let { cp ->
        ConfirmDelete("${cp.brand} 기프티콘 삭제", "이 기프티콘의 지점 알림도 함께 꺼져요.", onConfirm = { vm.deleteCoupon(cp); deletingCoupon = null }, onDismiss = { deletingCoupon = null })
    }
}

/**
 * The home sheet's headline, laid out like [BigTitle]. Its count sits on a rounded lime box drawn behind the text:
 * a span background hugs the glyphs with square corners and reads as selected text.
 */
@Composable
private fun HeadlineTitle(h: Headline, modifier: Modifier = Modifier) {
    val start = h.before.length + 1
    val end = start + (h.count?.length ?: 0)
    // Wider than a plain space, so the box's 4dp sides stay clear of the words around the count.
    val space = if (h.count != null) SpanStyle(letterSpacing = 3.sp) else SpanStyle()
    val text = buildAnnotatedString {
        append(h.before)
        h.count?.let {
            withStyle(space) { append(" ") }
            withStyle(SpanStyle(color = SnapColors.limeInk)) { append(it) }
        }
        h.after?.let {
            withStyle(space) { append(" ") }
            append(it)
        }
    }
    // Read only while drawing, so a new layout redraws the box without recomposing.
    var boxes by remember { mutableStateOf(emptyList<Rect>()) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        h.kicker?.let { Text(it, style = SnapType.label) }
        Text(
            text, style = SnapType.display,
            onTextLayout = { boxes = if (h.count == null) emptyList() else lineBoxes(it, start, end) },
            modifier = Modifier.drawBehind {
                val side = 4.dp.toPx()
                boxes.forEach { b ->
                    // A line is taller than its glyphs, more so below them: trimmed to sit evenly around the count.
                    drawRoundRect(
                        SnapColors.lime,
                        topLeft = Offset(b.left - side, b.top + 1.dp.toPx()),
                        size = Size(b.width + side * 2, b.height - 3.dp.toPx()),
                        cornerRadius = CornerRadius(4.dp.toPx()),
                    )
                }
            },
        )
    }
}

/** One box per line around the characters `start until end` of a laid out text; a count that wraps gets two. */
private fun lineBoxes(layout: TextLayoutResult, start: Int, end: Int): List<Rect> =
    (start until minOf(end, layout.layoutInput.text.length)).groupBy { layout.getLineForOffset(it) }.values.map { chars ->
        val each = chars.map { layout.getBoundingBox(it) }
        Rect(each.minOf { it.left }, each.minOf { it.top }, each.maxOf { it.right }, each.maxOf { it.bottom })
    }

/** Dragged down this far, the place card closes. */
private val CARD_DISMISS = 96.dp

/**
 * A place's card over the map: its screenshot, category, end date and note. A light shade keeps the tapped pin
 * visible; tapping outside or dragging the card down closes it.
 */
@Composable
private fun PlaceCard(
    p: Place, now: Long, muted: Boolean, onToggleMute: () -> Unit, onRoute: (() -> Unit)?,
    /** Null for a place that has ended. */
    onShare: (() -> Unit)?, onClose: () -> Unit,
) {
    val uri = LocalUriHandler.current
    val ended = placeEnded(p, now)
    val dismissPx = with(LocalDensity.current) { CARD_DISMISS.toPx() }
    var drag by remember(p.id) { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxSize().background(SnapColors.ink.copy(alpha = 0.15f)).clickable(onClickLabel = "닫기", onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.offset { IntOffset(0, drag.roundToInt()) }
                .draggable(
                    rememberDraggableState { drag = (drag + it).coerceAtLeast(0f) },
                    Orientation.Vertical,
                    onDragStopped = { if (drag > dismissPx) onClose() else drag = 0f },
                )
                .shadow(8.dp, SnapShapes.sheet).fillMaxWidth().clip(SnapShapes.sheet).background(SnapColors.surface)
                .clickable(enabled = false, onClick = {}).navigationBarsPadding().padding(start = SnapSpace.gutter, end = SnapSpace.gutter, bottom = SnapSpace.gutter),
            verticalArrangement = Arrangement.spacedBy(SnapSpace.gutter),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SheetHandle() }
            Row {
                Shot(p.imageUri, 72.dp, 96.dp, modifier = if (ended) Modifier.alpha(0.5f) else Modifier)
                Gap(SnapSpace.card)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(p.name, style = SnapType.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (p.category.isNotBlank()) Text(p.category, style = SnapType.label)
                    (if (ended) "운영 종료" else untilLabel(p.endDate))?.let { end ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(end, style = SnapType.body.copy(color = SnapColors.ink2))
                            placeDaysLeft(p, now)?.let { d ->
                                Gap(6.dp)
                                Text(dDay(d).orEmpty(), style = SnapType.label.copy(color = if (d <= URGENT_DAYS) SnapColors.urgent else SnapColors.ink))
                            }
                        }
                    }
                    p.note.trim().ifEmpty { null }?.let {
                        Text(it, style = SnapType.body.copy(fontSize = 14.sp, color = SnapColors.ink2), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(PLACE_ALERT_SWITCH, style = SnapType.body, modifier = Modifier.weight(1f))
                    Switch(
                        checked = !muted,
                        onCheckedChange = { onToggleMute() },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
                            uncheckedThumbColor = SnapColors.muted, uncheckedTrackColor = SnapColors.surface, uncheckedBorderColor = SnapColors.muted,
                        ),
                    )
                }
                placeAlertHint(muted)?.let { Text(it, style = SnapType.meta) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap)) {
                p.placeUrl?.let { url -> SecondaryButton("카카오맵에서 보기", { runCatching { uri.openUri(url) } }, Modifier.weight(1f)) }
                if (onRoute != null) PrimaryButton("코스 만들기", onRoute, Modifier.weight(1f))
                else SecondaryButton("닫기", onClose, Modifier.weight(1f))
            }
            if (onShare != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietButton("QR로 공유", onShare) }
        }
    }
}

@Composable
private fun SuggestionRow(s: Suggestion, shape: Shape, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(shape).background(SnapColors.surface).clickable(onClick = onClick)
            .padding(horizontal = SnapSpace.card, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThumbBox { Icon(Icons.Outlined.PlaceIcon, contentDescription = null, tint = SnapColors.muted, modifier = Modifier.size(20.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(s.name, style = SnapType.title.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(suggestionMeta(s), style = SnapType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(formatDistance(s.meters), style = SnapType.label)
    }
}

/** Stands where a row's screenshot would be (a suggestion, a gifticon stop), so its name starts where the other rows' names do. */
@Composable
private fun ThumbBox(content: @Composable () -> Unit) {
    Box(Modifier.size(40.dp).clip(SnapShapes.small).background(SnapColors.bg), contentAlignment = Alignment.Center) { content() }
}

/**
 * A suggestion's card: what it is and where, with saving it as a place, or "별로예요" to see another
 * place of the same taste instead. Tapping outside closes it.
 */
@Composable
private fun SuggestionCard(s: Suggestion, onSave: () -> Unit, onDislike: () -> Unit, onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    Box(
        Modifier.fillMaxSize().background(SnapColors.ink.copy(alpha = 0.15f)).clickable(onClickLabel = "닫기", onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.shadow(8.dp, SnapShapes.sheet).fillMaxWidth().clip(SnapShapes.sheet).background(SnapColors.surface)
                .clickable(enabled = false, onClick = {}).navigationBarsPadding().padding(start = SnapSpace.gutter, end = SnapSpace.gutter, bottom = SnapSpace.gutter),
            verticalArrangement = Arrangement.spacedBy(SnapSpace.gutter),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SheetHandle() }
            // Two groups 12dp apart: what and where it is, then why it is here.
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(s.name, style = SnapType.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(suggestionPlaceLine(s), style = SnapType.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(tasteReason(s) ?: TASTE_WHY, style = SnapType.body)
                    Text(TASTE_SAVE_HINT, style = SnapType.meta)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap)) {
                s.placeUrl?.let { url -> SecondaryButton("카카오맵에서 보기", { runCatching { uri.openUri(url) } }, Modifier.weight(1f)) }
                PrimaryButton("지도에 저장", onSave, Modifier.weight(1f))
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietButton(TASTE_DISLIKE, onDislike) }
        }
    }
}

/** The coupon brands a course can take stops from: tap one to leave it out or put it back. All are in by default. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrandChips(choices: List<BrandChoice>, tones: Map<String, Int>, onToggle: (String) -> Unit) {
    Column(Modifier.padding(bottom = SnapSpace.gap), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { c ->
                // The shape and height of the brand chips over the map ([BrandChip]).
                val shape = SnapShapes.card
                Row(
                    Modifier
                        .height(36.dp)
                        .clip(shape)
                        .background(if (c.on) SnapColors.ink else SnapColors.surface)
                        .border(1.dp, if (c.on) SnapColors.ink else SnapColors.line, shape)
                        .clickable(onClickLabel = if (c.on) "${c.brand} 빼기" else "${c.brand} 넣기") { onToggle(c.key) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(brandTone(tones[c.key] ?: 0)))
                    Text(c.brand, style = SnapType.label, color = if (c.on) SnapColors.surface else SnapColors.ink)
                    if (c.urgent) Text(
                        "임박",
                        style = if (c.on) SnapType.meta.copy(color = SnapColors.urgentOnInk, fontWeight = FontWeight.SemiBold) else SnapType.meta.copy(color = SnapColors.urgent),
                    )
                }
            }
        }
        if (choices.none { it.on }) Text("고른 브랜드가 없어요. 장소만으로 코스를 만들어요.", style = SnapType.meta)
    }
}

@Composable
private fun WatchChip(on: Boolean, registered: Boolean, watching: Int, pause: AlertMode, onClick: () -> Unit) {
    FloatingChip(onClick = onClick) {
        Dot(if (on && pause != AlertMode.ON) SnapColors.muted else if (on && registered) SnapColors.limeDeep else SnapColors.urgent)
        Gap(6.dp)
        Text(watchChipText(on, registered, watching, pause), style = SnapType.label.copy(color = SnapColors.ink), maxLines = 1)
    }
}

@Composable
private fun Empty(title: String, body: String) {
    Column(
        Modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = SnapType.title)
        Text(body, style = SnapType.meta)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaceRow(
    p: Place, distance: Double?, near: Boolean, ended: Boolean, selected: Boolean, shape: Shape, muted: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(shape).background(if (selected) SnapColors.line else SnapColors.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = SnapSpace.card, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Shot(p.imageUri, 40.dp, 40.dp, modifier = if (ended) Modifier.alpha(0.5f) else Modifier)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(p.name, style = SnapType.title.copy(fontSize = 15.sp, color = if (ended) SnapColors.muted else SnapColors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(placeMeta(p, ended), style = SnapType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            muted -> Text(PLACE_ALERT_OFF_CHIP, style = SnapType.label.copy(color = SnapColors.muted))
            near -> NearChip()
            distance != null -> Text(formatDistance(distance), style = SnapType.label)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
/** `tone`: the brand's color on the map, shown as a small square before the name so the gift pins read as a legend. */
private fun TicketRow(item: CouponItem, tone: Int, now: Long, shape: Shape, muted: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val c = item.coupon
    val near = item.active && item.nearest != null && item.nearest.second <= BRANCH_RADIUS_M
    Row(
        Modifier.fillMaxWidth().clip(shape).background(SnapColors.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = SnapSpace.card, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Shot(c.imageUri, 40.dp, 40.dp, modifier = if (item.active) Modifier else Modifier.alpha(0.5f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(if (item.active) brandTone(tone) else SnapColors.line))
                Text(c.brand, style = SnapType.title.copy(fontSize = 15.sp, color = if (item.active) SnapColors.ink else SnapColors.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(couponMeta(item), style = SnapType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            item.active && muted -> Text(COUPON_ALERT_OFF_CHIP, style = SnapType.label.copy(color = SnapColors.muted))
            near -> NearChip()
            item.active -> dDay(daysLeft(c, now))?.let {
                Text(it, style = SnapType.label.copy(fontWeight = FontWeight.Bold, color = if (item.urgent) SnapColors.urgent else SnapColors.ink2))
            }
        }
    }
}

/** One stop of an open bundle's route: a saved place, or the branch picked for a coupon brand. */
private class RouteStop(val placeId: String?, val name: String, val at: Coords, val brand: String? = null, val category: String = "")

private fun routeStops(b: BundleItem): List<RouteStop> = b.route.order.indices.map { i ->
    val s = b.route.order[i]
    val k = b.route.picks[i]
    if (s < b.routePlaces.size) {
        val p = b.routePlaces[s]
        RouteStop(p.id, p.name, Coords(p.latitude, p.longitude), category = p.category)
    } else {
        val cs = b.coupons[s - b.routePlaces.size]
        val br = cs.branches[k]
        RouteStop(null, br.name, Coords(br.latitude, br.longitude), cs.brand)
    }
}

/** The course on screen from its first saved place on, for sharing: the walk there and gifticon stops stay out of it. */
private fun courseStart(b: BundleItem, stops: List<RouteStop>, visits: List<Visit>, walkSeconds: Int?): CourseStart {
    val places = stops.filter { it.placeId != null }.map { it.at }
    return CourseStart(
        startAt = visits.getOrNull(stops.indexOfFirst { it.placeId != null })?.arriveAt ?: System.currentTimeMillis(),
        walkSeconds = placeWalkSeconds(b.start, stops.map { it.at }, places, walkSeconds),
        movedMeals = b.selection?.mealFits.orEmpty(),
    )
}

@Composable
private fun StopRow(
    number: Int, stop: RouteStop, place: Place?, near: Boolean, tone: Int, shape: Shape, arriveAt: Long?, mealMoved: Boolean,
    onClick: (() -> Unit)?, onLongClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().clip(shape).background(SnapColors.surface)
            .then(if (onClick != null || onLongClick != null) Modifier.combinedClickable(onClick = onClick ?: {}, onLongClick = onLongClick) else Modifier)
            .padding(horizontal = SnapSpace.card, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StopNumber(number, couponTone = if (place == null) tone else null)
        if (place != null) Shot(place.imageUri, 40.dp, 40.dp)
        else ThumbBox { Icon(painterResource(R.drawable.ic_w_gift_box), contentDescription = null, tint = SnapColors.ink2, modifier = Modifier.size(20.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stop.name, style = SnapType.title.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            // With times on the row, say how long the stop is taken to last: the gap to the next time is mostly this.
            val stayTimes = rememberStayTimes()
            val stay = if (arriveAt != null) "${stayMinutes(stop.category, place == null, stayTimes)}분 머묾" else null
            // A branch's name already starts with its brand.
            val kind = if (place != null) place.category.takeIf { it.isNotBlank() } else "기프티콘"
            Text(listOfNotNull(kind, stay).joinToString(" · "), style = SnapType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (near) NearChip()
        if (arriveAt != null) Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${clockText(arriveAt)}쯤", style = SnapType.label, maxLines = 1)
            // A restaurant the course reaches at lunch or dinner says so.
            val meal = if (place != null && isMeal(stop.category)) mealWindowAt(arriveAt) else null
            if (meal != null) MealChip(meal, mealMoved)
        }
    }
}

/**
 * "ⓘ 점심 시간" under a restaurant's arrival. Tapping it says what the meal time is and, when auto
 * sort moved the stop for it, that the order is not the shortest one. Plain, not lime: lime stays
 * "near you right now" (NearChip).
 */
@Composable
private fun MealChip(meal: MealWindow, moved: Boolean) {
    var open by remember { mutableStateOf(false) }
    val below = with(LocalDensity.current) { 32.dp.roundToPx() }
    Box {
        Row(
            Modifier.clip(SnapShapes.small).background(SnapColors.bg)
                .clickable(onClickLabel = "${meal.name} 시간 설명 보기") { open = !open }
                .padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = SnapColors.ink2, modifier = Modifier.size(14.dp))
            Text("${meal.name} 시간", style = SnapType.meta.copy(fontWeight = FontWeight.Bold, color = SnapColors.ink), maxLines = 1)
        }
        if (open) Popup(
            alignment = Alignment.TopEnd, offset = IntOffset(0, below),
            onDismissRequest = { open = false }, properties = PopupProperties(focusable = true),
        ) {
            Text(
                mealChipText(meal, moved), style = SnapType.meta.copy(color = SnapColors.surface),
                modifier = Modifier.widthIn(max = 260.dp).shadow(6.dp, SnapShapes.small).clip(SnapShapes.small)
                    .background(SnapColors.ink).padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}

internal fun mealChipText(meal: MealWindow, moved: Boolean): String =
    if (moved) "${meal.name} 시간(${meal.hours})에 도착하도록 순서를 조정했어요. 가장 짧은 순서와는 달라요."
    else "${meal.name} 시간(${meal.hours})에 도착해요."

/** The time now, read again whenever the minute changes. */
@Composable
private fun minuteClock(): Long {
    val time by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            value = System.currentTimeMillis()
        }
    }
    return time
}

/** An estimated time to the nearest five minutes, the way people say it ("오후 12:10", "오후 5:35"). */
private fun clockText(at: Long): String =
    CLOCK.format(Instant.ofEpochMilli(roundedTime(at)).atZone(ZoneId.systemDefault()))

private val CLOCK = DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN)

/** Route numbers match the map: ink circle with a lime digit for places, a square in the brand's color for coupon branches. */
@Composable
private fun StopNumber(n: Int, couponTone: Int?) {
    val shape = if (couponTone != null) RoundedCornerShape(4.dp) else CircleShape
    Box(
        Modifier.size(28.dp).clip(shape).background(if (couponTone != null) brandTone(couponTone) else SnapColors.ink),
        contentAlignment = Alignment.Center,
    ) {
        Text("$n", style = SnapType.label.copy(fontWeight = FontWeight.Bold, color = if (couponTone != null) SnapColors.surface else SnapColors.lime))
    }
}

@Composable
private fun BundleCard(b: BundleItem, modifier: Modifier, onOpen: () -> Unit) {
    Row(
        modifier.clip(SnapShapes.card).background(SnapColors.surface).clickable(onClick = onOpen).padding(SnapSpace.card),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${b.name}에 저장한 ${b.bundle.places.size}곳", style = SnapType.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("오늘 갈 곳을 골라 보세요", style = SnapType.meta, maxLines = 1)
        }
        Text(
            "코스 만들기",
            style = SnapType.meta.copy(fontWeight = FontWeight.ExtraBold, color = SnapColors.lime),
            modifier = Modifier.clip(SnapShapes.small).background(SnapColors.ink).padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

private const val BRANCHES_NONE = "none"
private const val BRANCHES_ALL = "all"

/**
 * Chips over the map for gifticon branches: 가까운 곳 (each brand's nearest, the default), one brand (its nearest few),
 * or 표시 안 함. Scrolls sideways when there are many brands; a brand chip's dot matches its pins.
 */
@Composable
private fun BrandChips(
    brands: List<Pair<String, String>>, view: String, tones: Map<String, Int>, onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = rememberLazyListState()
    LazyRow(
        // Chips running off the row fade out over its last 24dp instead of ending mid-word; scrolled to its end, nothing fades.
        // The layer clips to the row, so the padding leaves room for the chips' shadows.
        modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
            drawContent()
            if (state.canScrollForward) {
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - 24.dp.toPx(), endX = size.width),
                    blendMode = BlendMode.DstIn,
                )
            }
        },
        state = state, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item { BrandChip("가까운 곳", null, view == BRANCHES_ALL) { onPick(BRANCHES_ALL) } }
        items(brands, key = { it.first }) { (key, name) ->
            BrandChip(name, brandTone(tones[key] ?: 0), view == key) { onPick(if (view == key) BRANCHES_ALL else key) }
        }
        item { BrandChip("표시 안 함", null, view == BRANCHES_NONE) { onPick(BRANCHES_NONE) } }
    }
}

@Composable
private fun BrandChip(label: String, dot: androidx.compose.ui.graphics.Color?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.height(36.dp).shadow(3.dp, SnapShapes.card).clip(SnapShapes.card)
            .background(if (selected) SnapColors.ink else SnapColors.surface)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            // The same rounded square as the brand's mark in the list, the pins and the course chips.
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(dot))
            Gap(6.dp)
        }
        Text(label, style = SnapType.label.copy(color = if (selected) SnapColors.lime else SnapColors.ink), maxLines = 1)
    }
}

/** What a long press on a saved place offers. */
@Composable
private fun PlaceActions(name: String, onEdit: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name, style = SnapType.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Text("이름·분류·메모·종료일·위치를 고치거나 지울 수 있어요.", style = SnapType.body) },
        confirmButton = {
            Row {
                TextButton(onClick = onDelete) { Text("삭제", style = SnapType.button, color = SnapColors.danger) }
                TextButton(onClick = onEdit) { Text("수정하기", style = SnapType.button, color = SnapColors.ink) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소", style = SnapType.button, color = SnapColors.ink2) } },
        containerColor = SnapColors.surface,
        shape = SnapShapes.card,
    )
}

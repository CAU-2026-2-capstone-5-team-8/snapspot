package com.capstone.snapspot.ui.home

import com.capstone.snapspot.ui.components.rememberStayTimes
import com.capstone.snapspot.R
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.MIN_ROUTE_PLACES
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.moveRoutePlace
import com.capstone.snapspot.core.placeEnded
import com.capstone.snapspot.core.MealFit
import com.capstone.snapspot.core.hours
import com.capstone.snapspot.core.mealWindow
import com.capstone.snapspot.core.recommendTimedOrder
import com.capstone.snapspot.core.walkingRouteStart
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.CheckMark
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.PrimaryButton
import com.capstone.snapspot.ui.components.Shot
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** [MealFit]s across a rotation, next to the saved draft order they explain. */
private val MealFitsSaver = listSaver<List<MealFit>, String>(
    save = { fits -> fits.flatMap { listOf(it.placeId, it.meal) } },
    restore = { saved -> saved.chunked(2).map { (placeId, meal) -> MealFit(placeId, meal) } },
)

/** A gifticon brand of the course in the picker: the branch the course stops at (the brand while none is placed), on unless left out. */
data class GiftChoice(val key: String, val name: String, val on: Boolean)

/** Selection and drag order are drafts until confirmed; dismissing preserves the previous course. */
@Composable
internal fun RoutePlacePicker(
    requestId: Long, places: List<Place>, originalIds: Set<String>, initialIds: Set<String>,
    initialOrderedPlaceIds: List<String>, initialMealFits: List<MealFit>, here: Coords?, now: Long,
    onDismiss: () -> Unit, onApply: (List<String>, List<MealFit>, Set<String>) -> Boolean,
    /** The course's gifticon brands when it takes gifticon stops; empty otherwise. */
    gifts: List<GiftChoice> = emptyList(),
    /** A long press on a place: the same change-or-delete choice as the home list. */
    onPlaceLongPress: (Place) -> Unit = {},
) {
    // The brands left out of the course: a draft like the places, applied with them.
    var giftsOff by rememberSaveable(requestId) { mutableStateOf(gifts.filterNot { it.on }.map { it.key }) }
    val available = remember(places, originalIds, now / 60_000L) {
        places.filterNot { placeEnded(it, now) }.distinctBy { it.id }
            .sortedWith(compareBy<Place> { it.id !in originalIds }.thenBy { it.name }.thenBy { it.id })
    }
    val byId = available.associateBy { it.id }
    var chosen by rememberSaveable(requestId) { mutableStateOf((initialOrderedPlaceIds + initialIds.sorted()).distinct()) }
    var userOrdered by rememberSaveable(requestId) { mutableStateOf(initialOrderedPlaceIds.isNotEmpty()) }
    var sortRequest by rememberSaveable(requestId) { mutableIntStateOf(0) }
    var appliedSortRequest by remember(requestId) { mutableIntStateOf(0) }
    var sorting by remember(requestId) { mutableStateOf(false) }
    var error by remember(requestId) { mutableStateOf<String?>(null) }
    // The restaurants auto sort moved to a meal time: why this order is not the shortest one. A course
    // reopened unchanged keeps its reasons; they go once the user picks or orders by hand.
    var mealFits by rememberSaveable(requestId, stateSaver = MealFitsSaver) { mutableStateOf(initialMealFits) }
    val orderedIds = chosen.distinct().filter { it in byId }
    val selected = orderedIds.map { byId.getValue(it) }
    val excluded = available.filter { it.id !in orderedIds }
    val list = rememberLazyListState()
    val stayTimes = rememberStayTimes()
    val mealNote = mealFits.firstOrNull { it.placeId in orderedIds }?.let { fit ->
        val hours = mealWindow(fit.meal)?.hours.orEmpty()
        "${fit.meal} 시간($hours)에 맞게 '${byId[fit.placeId]?.name.orEmpty()}' 순서를 ${orderedIds.indexOf(fit.placeId) + 1}번으로 추천했어요."
    }

    // A late first GPS fix may improve the default. A tap or drag freezes the user's draft order.
    // The suggestion leaves "now": a new minute can change which order still reaches a meal time.
    LaunchedEffect(requestId, stayTimes, selected.map { it.id }.toSet(), here, userOrdered, sortRequest, now / 60_000L) {
        if (userOrdered) { sorting = false; return@LaunchedEffect }
        sorting = true
        try {
            // Leaving now: a restaurant is moved to lunch or dinner when a short detour gets it there.
            val timed = withContext(Dispatchers.Default) { recommendTimedOrder(selected, here, now, stayTimes = stayTimes) }
            val recommended = timed.order
            // A fresh location may update the suggestion while the user browses other saved places.
            // Preserve that viewport; explicitly asking to sort/reset still reveals the first place.
            if (sortRequest != appliedSortRequest || !list.canScrollBackward && !list.isScrollInProgress) {
                list.requestScrollToItem(0)
            }
            chosen = recommended
            mealFits = timed.movedFits
            appliedSortRequest = sortRequest
        }
        finally { if (isActive) sorting = false }
    }
    val move: (String, String) -> Unit = { from, to ->
        userOrdered = true
        mealFits = emptyList()
        // Keep the viewport at the same slot instead of anchoring it to a row whose index moved.
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        chosen = moveRoutePlace(orderedIds, from, to)
        error = null
    }
    val drag = rememberRouteOrderDragState(list, orderedIds, move)
    val toggle: (String) -> Unit = { id ->
        userOrdered = true
        mealFits = emptyList()
        chosen = if (id in orderedIds) orderedIds - id else orderedIds + id
        error = null
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = true
                    isAppearanceLightNavigationBars = true
                }
            }
        }
        Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding()) {
            // The bar holds only back and reset, like settings: one title, the big one under it.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                IconTap(Icons.AutoMirrored.Filled.ArrowBack, "갈 곳 선택 닫기", onDismiss)
                TextButton(onClick = { chosen = originalIds.sorted(); giftsOff = emptyList(); userOrdered = false; sortRequest++; error = null }) {
                    Text("초기화", style = SnapType.label.copy(color = SnapColors.ink2))
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = SnapSpace.gutter).padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                        BigTitle("장소 고르기", "${selected.size}곳 선택했어요", Modifier.weight(1f))
                        val canSort = selected.isNotEmpty()
                        Text(
                            "자동 정렬", style = SnapType.label.copy(color = if (canSort) SnapColors.ink else SnapColors.muted),
                            modifier = Modifier.clip(SortChipShape).background(SnapColors.surface).border(1.dp, SnapColors.line, SortChipShape)
                                .clickable(enabled = canSort, role = Role.Button) { userOrdered = false; sortRequest++ }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                    Text("번호를 누르면 코스에서 빼고, 손잡이를 끌면 순서를 바꿔요.", style = SnapType.meta)
                    // Only a warning or the meal reason gets a second line. Sorting is not one of them: it lasts
                    // a moment and re-runs every minute, so a line for it would make the list jump.
                    val note = when {
                        selected.size < MIN_ROUTE_PLACES -> "${MIN_ROUTE_PLACES}곳 이상 골라 주세요."
                        mealNote != null -> mealNote
                        here == null -> "위치를 확인하지 못해도 순서를 직접 정할 수 있어요."
                        else -> null
                    }
                    note?.let { Text(it, style = SnapType.meta) }
                }
                if (selected.isNotEmpty()) {
                    RouteStartNotice(walkingRouteStart(selected, here) != null, locationKnown = here != null)
                }
                LazyColumn(
                    state = list, modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
                ) {
                    itemsIndexed(selected, key = { _, place -> place.id }) { i, place ->
                        val grabbed = drag.draggingId == place.id
                        RouteChoiceRow(
                            place, i + 1, { toggle(place.id) }, { onPlaceLongPress(place) },
                            modifier = (if (grabbed) Modifier else Modifier.animateItem()).zIndex(if (grabbed) 1f else 0f)
                                .graphicsLayer { translationY = drag.translation(place.id) }
                                .shadow(if (grabbed) 8.dp else 0.dp, SnapShapes.card),
                            handle = {
                                Box(
                                    Modifier.size(48.dp).semantics {
                                        contentDescription = "${place.name} 순서 변경"
                                        customActions = buildList {
                                            if (i > 0) add(CustomAccessibilityAction("위로 이동") { move(place.id, orderedIds[i - 1]); true })
                                            if (i < orderedIds.lastIndex) add(CustomAccessibilityAction("아래로 이동") { move(place.id, orderedIds[i + 1]); true })
                                        }
                                    }.pointerInput(place.id) {
                                        detectDragGestures(
                                            onDragStart = { userOrdered = true; drag.start(place.id) },
                                            onDragCancel = drag::finish, onDragEnd = drag::finish,
                                            onDrag = { change, amount -> change.consume(); drag.drag(amount.y) },
                                        )
                                    }, contentAlignment = Alignment.Center,
                                ) { Icon(Icons.Filled.DragIndicator, contentDescription = null, tint = SnapColors.ink2, modifier = Modifier.size(24.dp)) }
                            },
                        )
                    }
                    if (gifts.isNotEmpty()) {
                        item(key = "gift-header") {
                            Column(Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("기프티콘 지점", style = SnapType.label)
                                Text("동선에 맞는 순서에 넣어 드려요. 체크를 풀면 이 코스에서 빠져요.", style = SnapType.meta)
                            }
                        }
                        items(gifts, key = { "gift-${it.key}" }) { g ->
                            GiftChoiceRow(g.name, on = g.key !in giftsOff, onToggle = {
                                giftsOff = if (g.key in giftsOff) giftsOff - g.key else giftsOff + g.key
                            }, modifier = Modifier.animateItem())
                        }
                    }
                    if (excluded.isNotEmpty()) item(key = "other-places-header") {
                        Text("저장한 다른 장소", style = SnapType.label, modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp))
                    }
                    items(excluded, key = { it.id }) { place ->
                        RouteChoiceRow(place, null, { toggle(place.id) }, { onPlaceLongPress(place) }, Modifier.animateItem())
                    }
                }
                error?.let { Text(it, style = SnapType.meta.copy(color = SnapColors.danger), modifier = Modifier.padding(start = 4.dp)) }
                if (gifts.isEmpty()) Text("기프티콘 지점은 이 순서 사이에 자동으로 넣어 드려요.", style = SnapType.meta, modifier = Modifier.padding(start = 4.dp))
                PrimaryButton(
                    "선택한 ${selected.size}곳으로 코스 만들기",
                    onClick = { if (!onApply(orderedIds, mealFits, giftsOff.toSet())) error = "장소 목록이 바뀌었어요. ${MIN_ROUTE_PLACES}곳 이상 다시 골라 주세요." },
                    enabled = selected.size >= MIN_ROUTE_PLACES, busy = sorting,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                )
            }
        }
    }
}

/** The "자동 정렬" chip: a pill, so it reads as a button next to the big count. */
private val SortChipShape = RoundedCornerShape(50)

@Composable
private fun RouteChoiceRow(
    place: Place, number: Int?, onToggle: () -> Unit, onLongPress: () -> Unit,
    modifier: Modifier = Modifier, handle: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface), verticalAlignment = Alignment.CenterVertically) {
        Row(
            // A tap still checks or unchecks; a long press changes or deletes the place, as in the home list.
            Modifier.weight(1f).combinedClickable(role = Role.Checkbox, onLongClickLabel = "수정하거나 삭제", onLongClick = onLongPress, onClick = onToggle)
                .semantics {
                    toggleableState = ToggleableState(number != null)
                    stateDescription = number?.let { "${it}번째 방문" } ?: "코스에서 제외"
                }
                .padding(horizontal = SnapSpace.card, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckMark(on = number != null, number = number)
            Shot(place.imageUri, 40.dp, 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(place.name, style = SnapType.title.copy(fontSize = 15.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(place.address.ifBlank { place.category }, style = SnapType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        handle?.invoke()
    }
}

/** A gifticon brand's row: checked = the course stops at one of its branches. */
@Composable
private fun GiftChoiceRow(name: String, on: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface)
            .toggleable(value = on, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { stateDescription = if (on) "코스에 넣음" else "코스에서 제외" }
            .padding(horizontal = SnapSpace.card, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(on = on)
        Box(Modifier.size(40.dp).clip(SnapShapes.small).background(SnapColors.bg), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_w_gift_box), contentDescription = null, tint = SnapColors.ink2, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = SnapType.title.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("기프티콘", style = SnapType.meta, maxLines = 1)
        }
    }
}

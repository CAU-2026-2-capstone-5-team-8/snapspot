package com.capstone.snapspot.ui.add

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.core.ReadRoute
import com.capstone.snapspot.core.CONFIDENT
import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Field
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.Notice
import com.capstone.snapspot.ui.components.PhotoShot
import com.capstone.snapspot.ui.components.PrimaryButton
import com.capstone.snapspot.ui.components.SecondaryButton
import com.capstone.snapspot.ui.components.Segmented
import com.capstone.snapspot.ui.components.Shot
import com.capstone.snapspot.ui.map.MapFocus
import com.capstone.snapspot.ui.map.MapPlace
import com.capstone.snapspot.ui.map.SpotMap
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AddScreen(
    vm: AddViewModel,
    onClose: () -> Unit,
    onSaved: (kind: String, id: String) -> Unit,
    onImported: (ImportDone) -> Unit,
    onFinished: (summary: String) -> Unit,
    onOpenPlace: (String) -> Unit,
    onOpenCoupon: (String) -> Unit,
) {
    val batch by vm.batch.collectAsState()
    val draft by vm.draft.collectAsState()
    val error by vm.error.collectAsState()
    val scope = rememberCoroutineScope()
    var duplicate by remember { mutableStateOf<SaveResult?>(null) }

    // Several screenshots: after the last one, go back with a summary.
    LaunchedEffect(batch?.done) {
        val b = batch ?: return@LaunchedEffect
        if (b.done && b.total > 1) {
            onFinished(batchSummary(b))
            vm.cancel()
        }
    }

    val b = batch ?: return
    val d = draft ?: return
    val many = b.total > 1
    val ready = d.stage == Stage.READY
    val isCoupon = d.kind == "coupon"

    fun save(allowDuplicate: Boolean = false) = scope.launch {
        when (val r = vm.save(allowDuplicate)) {
            is SaveResult.Saved -> if (!many) {
                vm.cancel()
                onSaved(r.kind, r.id)
            }
            is SaveResult.DuplicatePlace, is SaveResult.DuplicateCoupon -> duplicate = r
            SaveResult.NotReady -> Unit
        }
    }

    fun import() = scope.launch {
        val done = vm.saveShared() ?: return@launch
        if (!many) {
            vm.cancel()
            onImported(done)
        }
    }

    // The screen itself takes focus: before Android 9 the focus of a text field just closed (the name search) goes to
    // the first one here, and its keyboard would cover the form before anyone asked for it.
    Column(Modifier.fillMaxSize().focusTarget().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (many) "${b.position} / ${b.total}" else "", style = SnapType.label, modifier = Modifier.weight(1f))
            IconTap(Icons.Filled.Close, "닫기", { vm.cancel(); onClose() })
        }
        if (!ready) {
            Reading(d, key = b.position, onTypeInstead = vm::typeInstead)
        } else if (d.shared != null) {
            val places by vm.places.collectAsState()
            val here by vm.here.collectAsState()
            val importing by vm.importing.collectAsState()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter).padding(bottom = 8.dp)) {
                ImportForm(d.shared, places, here, vm::toggleShared)
            }
            Row(
                Modifier.fillMaxWidth().background(SnapColors.bg).padding(horizontal = SnapSpace.gutter, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap),
            ) {
                if (many) SecondaryButton("건너뛰기", onClick = vm::skip, modifier = Modifier.weight(1f))
                // A course whose places are all saved can still be opened; mid-batch there is nothing to open.
                val openable = d.shared.course && !many
                PrimaryButton(
                    importButton(d.shared.picked.size, openable), onClick = { import() },
                    enabled = d.shared.picked.isNotEmpty() || openable, busy = importing, modifier = Modifier.weight(2f),
                )
            }
        } else {
            val saving by vm.saving.collectAsState()
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter),
                verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
            ) {
                BigTitle(
                    if (d.editing != null) "장소 수정" else foundKicker(d.kind, d.isPlace, d.hasPhoto),
                    (if (isCoupon) d.brand else d.name).ifBlank { "이름을 적어 주세요" },
                    Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp),
                )
                // Found by name: no photo to show, and nothing a gifticon could be read from.
                if (d.hasPhoto) {
                    WideShot(d.imageUri, if (isCoupon) null else if (d.keptSpot) "저장한 위치예요" else matchLabel(d.matched, d.coords != null), whole = isCoupon, maskedUri = d.maskedUri, route = d.route)
                    if (d.editing == null) Segmented(listOf("place", "coupon"), d.kind, vm::setKind, { if (it == "place") "가 볼 장소" else "기프티콘" })
                }
                if (isCoupon) CouponForm(vm, d) else PlaceForm(vm, d)
                Spacer(Modifier.height(8.dp))
            }
            Row(
                Modifier.fillMaxWidth().background(SnapColors.bg).padding(horizontal = SnapSpace.gutter, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap),
            ) {
                if (many) SecondaryButton("건너뛰기", onClick = vm::skip, modifier = Modifier.weight(1f))
                PrimaryButton(
                    when { isCoupon -> "기프티콘 저장"; d.editing != null -> "수정한 내용 저장"; else -> "지도에 저장" },
                    onClick = { save() },
                    enabled = if (isCoupon) d.brand.isNotBlank() else d.coords != null,
                    busy = saving,
                    modifier = Modifier.weight(2f),
                )
            }
        }
    }

    (error ?: d.readError)?.let { msg ->
        val dismiss = { if (error != null) vm.clearError() else vm.clearReadError() }
        val (title, body) = msg.split("\n", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(title, style = SnapType.title) },
            text = { Text(body, style = SnapType.body) },
            confirmButton = { TextButton(onClick = dismiss) { Text("확인", style = SnapType.button, color = SnapColors.ink) } },
            containerColor = SnapColors.surface,
            shape = SnapShapes.card,
        )
    }
    when (val dup = duplicate) {
        is SaveResult.DuplicatePlace -> AlertDialog(
            onDismissRequest = { duplicate = null },
            title = { Text("이미 저장한 장소예요", style = SnapType.title) },
            text = { Text("${dup.existing.name}\n같은 장소는 한 번만 저장돼서 알림도 한 번만 와요.", style = SnapType.body) },
            confirmButton = {
                // Mid-batch, "see the existing one" would throw away the screenshots still waiting.
                if (many) TextButton(onClick = { duplicate = null; vm.skip() }) { Text("건너뛰기", style = SnapType.button, color = SnapColors.ink) }
                else TextButton(onClick = { duplicate = null; vm.cancel(); onOpenPlace(dup.existing.id) }) { Text("기존 것 보기", style = SnapType.button, color = SnapColors.ink) }
            },
            dismissButton = { TextButton(onClick = { duplicate = null }) { Text("취소", style = SnapType.button, color = SnapColors.ink2) } },
            containerColor = SnapColors.surface,
            shape = SnapShapes.card,
        )
        is SaveResult.DuplicateCoupon -> AlertDialog(
            onDismissRequest = { duplicate = null },
            title = { Text("같은 기프티콘이 이미 있어요", style = SnapType.title) },
            text = { Text("${dup.existing.brand} ${dup.existing.benefit} 기프티콘이 이미 저장돼 있어요. 같은 기프티콘을 한 장 더 가지고 있다면 그래도 추가할 수 있어요.", style = SnapType.body) },
            confirmButton = {
                Row {
                    TextButton(onClick = { duplicate = null; save(allowDuplicate = true) }) { Text("그래도 추가", style = SnapType.button, color = SnapColors.ink2) }
                    if (many) TextButton(onClick = { duplicate = null; vm.skip() }) { Text("건너뛰기", style = SnapType.button, color = SnapColors.ink) }
                    else TextButton(onClick = { duplicate = null; vm.cancel(); onOpenCoupon(dup.existing.id) }) { Text("기존 것 보기", style = SnapType.button, color = SnapColors.ink) }
                }
            },
            dismissButton = { TextButton(onClick = { duplicate = null }) { Text("취소", style = SnapType.button, color = SnapColors.ink2) } },
            containerColor = SnapColors.surface,
            shape = SnapShapes.card,
        )
        else -> Unit
    }
}

/** The screenshot across the screen, with how its place was found on a white chip. */
@Composable
private fun WideShot(uri: String?, label: String?, whole: Boolean, maskedUri: String? = null, route: ReadRoute? = null) {
    // What was hidden before reading is shown painted black; a tap on the chip shows the original.
    var original by remember(maskedUri) { mutableStateOf(false) }
    val showMasked = maskedUri != null && !original
    Column(Modifier.fillMaxWidth()) {
    // The screenshot's picture in full (a post's photo, a poster), not a fixed-height slice of its middle.
    Box(Modifier.fillMaxWidth().clip(SnapShapes.card)) {
        // A gifticon is shown whole (product, name, expiry, barcode), scaled down to fit.
        PhotoShot(if (showMasked) maskedUri else uri, minHeight = 160.dp, maxHeight = 340.dp, whole = whole)
        if (maskedUri != null) {
            Text(
                if (showMasked) "원본 보기" else "가린 모습 보기",
                style = SnapType.meta.copy(fontWeight = FontWeight.Bold, color = SnapColors.ink),
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).clip(SnapShapes.small)
                    .background(SnapColors.surface).clickable { original = !original }.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        label?.let {
            Text(
                it,
                style = SnapType.meta.copy(fontWeight = FontWeight.Bold, color = SnapColors.ink),
                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).clip(SnapShapes.small)
                    .background(SnapColors.surface).padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    }
    maskNote(maskedUri != null, route)?.let { Text(it, style = SnapType.meta, modifier = Modifier.padding(top = 6.dp, start = 2.dp)) }
    }
}

@Composable
private fun FormCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface).padding(SnapSpace.card),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun PlaceForm(vm: AddViewModel, d: Draft) {
    val here by vm.here.collectAsState()
    val busy by vm.busy.collectAsState()
    if (!d.isPlace) Notice("이 이미지에서는 장소를 찾기 어려웠어요. 이름과 주소를 직접 고쳐 주세요.")
    FormCard {
        Field("장소 이름", d.name, { v -> vm.update { it.copy(name = v) } }, large = true)
        Field("분류", d.category, { v -> vm.update { it.copy(category = v) } })
        // A read note is a sentence or two: one line cut it off mid-word.
        Field("메모", d.note, { v -> vm.update { it.copy(note = v) } }, singleLine = false, maxLines = 3)
        Field("주소나 위치 단서", d.address, { v -> vm.update { it.copy(address = v) } })
        Field("종료일 (팝업·전시만)", d.endDate, { v -> vm.update { it.copy(endDate = v) } }, placeholder = "예: 2026-10-31 (없으면 비워 두세요)")
    }
    FormCard {
        Text("지도에서 찾은 위치", style = SnapType.label)
        if (d.keptSpot) KeptSpot(d.editing!!.name, d.editing.address) else MatchBox(d.matched, d.coords != null)
        if (d.coords != null && here != null) Text("여기서 ${formatDistance(distanceMeters(here!!, d.coords))}", style = SnapType.meta)
        val others = d.candidates.filter { it != d.matched }.take(3)
        if (others.isNotEmpty()) {
            Column {
                Text("다른 후보", style = SnapType.meta)
                others.forEach { c -> CandidateRow(c) { vm.pickCandidate(c) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap)) {
            SecondaryButton("주소로 다시 찾기", vm::regeocode, Modifier.weight(1f), busy = busy)
            SecondaryButton("지금 위치로", vm::pinToHere, Modifier.weight(1f))
        }
    }
    FormCard {
        Text("이만큼 가까워지면 알려 드려요", style = SnapType.label)
        Segmented(RADII, d.radius, { r -> vm.update { it.copy(radius = r) } }, { "${it}m" })
        d.coords?.let { at ->
            // The chosen radius, drawn right away on a small map.
            SpotMap(
                places = listOf(MapPlace("draft", at, d.radius.toDouble(), d.imageUri.ifEmpty { null }, ended = false, selected = true)),
                branches = emptyList(),
                here = here,
                focus = MapFocus(at, d.radius.toLong(), zoomFor(d.radius)),
                modifier = Modifier.fillMaxWidth().height(180.dp),
                cornerRadius = 10.dp,
                maskColor = SnapColors.surface,
                interactive = false,
            )
        }
    }
}

private fun zoomFor(radius: Int) = when {
    radius <= 100 -> 17
    radius <= 300 -> 16
    else -> 15
}

/** What the map search found: an ink bar when sure, an orange bar when the user should check. */
/** Editing a place whose pin was not moved: it is where it was saved. */
@Composable
private fun KeptSpot(name: String, address: String) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(SnapShapes.small).background(SnapColors.bg)) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(SnapColors.ink))
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = SnapType.title.copy(fontSize = 15.sp))
            Text(listOf("저장한 위치 그대로예요", address).filter { it.isNotBlank() }.joinToString(" · "), style = SnapType.meta)
        }
    }
}

@Composable
private fun MatchBox(matched: Candidate?, hasCoords: Boolean) {
    val sure = hasCoords && matched != null && matched.score >= CONFIDENT
    val (head, body) = when {
        !hasCoords -> "위치를 못 찾았어요" to "주소를 고치고 다시 찾거나 \"지금 위치로\"를 눌러 주세요."
        matched == null -> "주소로 짐작한 위치예요" to "카카오맵에서 같은 가게를 찾지 못했어요. 핀이 맞는지 확인해 주세요."
        sure -> matched.name to "카카오맵에서 찾았어요 · ${matched.address}"
        else -> matched.name to "비슷한 곳이에요. 맞는지 확인해 주세요 · ${matched.address}"
    }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(SnapShapes.small).background(SnapColors.bg)) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(if (sure) SnapColors.ink else SnapColors.urgent))
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(head, style = SnapType.title.copy(fontSize = 15.sp))
            Text(body, style = SnapType.meta)
        }
    }
}

@Composable
private fun CandidateRow(c: Candidate, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        HorizontalDivider(color = SnapColors.line)
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.name, style = SnapType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(c.address, style = SnapType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("선택", style = SnapType.label.copy(color = SnapColors.ink, fontWeight = FontWeight.Bold))
        }
    }
}

/** Coupon fields plus a preview of the branches that will trigger alerts. */
@Composable
private fun CouponForm(vm: AddViewModel, d: Draft) {
    val here by vm.here.collectAsState()
    val busy by vm.busy.collectAsState()
    FormCard {
        Field("브랜드", d.brand, { v -> vm.update { it.copy(brand = v) } }, large = true)
        Field("상품", d.benefit, { v -> vm.update { it.copy(benefit = v) } })
        Field("유효기간", d.endDate, { v -> vm.update { it.copy(endDate = v) } }, placeholder = "예: 2026-12-31 (없으면 비워 두세요)")
    }
    FormCard {
        Text("알림이 울릴 지점", style = SnapType.label)
        val branches = d.branches
        val at = here
        when {
            at == null -> Notice("위치를 아직 몰라요. 위치를 허용하면 근처 지점을 미리 보여 드려요. 저장은 지금 해도 돼요.")
            branches == null -> Preview("근처 지점을 찾는 중이에요", null)
            branches.isEmpty() -> Notice("근처에서 ${d.brand.ifBlank { "이 브랜드" }} 지점을 못 찾았어요. 브랜드 이름을 고친 뒤 다시 찾아 보세요. 멀리 가면 그곳 지점을 다시 찾아요.")
            else -> {
                // The nearest branch and its distance are the first row of the list right below.
                Preview("근처 ${d.brand}에 가면 알려 드려요", "이동하면 그 근처 지점으로 바꿔 가며 알려 드려요.")
                Column {
                    branches.take(3).forEachIndexed { i, b ->
                        if (i > 0) HorizontalDivider(color = SnapColors.line)
                        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(b.name, style = SnapType.body, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatDistance(distanceMeters(at, Coords(b.latitude, b.longitude))), style = SnapType.label)
                        }
                    }
                }
            }
        }
        SecondaryButton("브랜드로 다시 찾기", vm::refreshBranchPreview, Modifier.fillMaxWidth(), busy = busy)
    }
}

@Composable
private fun Preview(head: String, body: String?) {
    Column(Modifier.fillMaxWidth().clip(SnapShapes.small).background(SnapColors.bg).padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(head, style = SnapType.title.copy(fontSize = 15.sp))
        body?.let { Text(it, style = SnapType.meta) }
    }
}

/** After this long on one screenshot, offer typing it in instead of waiting. */
private const val SLOW_READ_MS = 5_000L

/**
 * The screenshot, with an ink band sweeping over it while it is being read. When the read
 * takes long, offers [onTypeInstead]; `key` restarts that wait for each screenshot.
 */
@Composable
private fun Reading(d: Draft, key: Any, onTypeInstead: () -> Unit) {
    var slow by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        delay(SLOW_READ_MS)
        slow = true
    }
    val sweep by rememberInfiniteTransition(label = "sweep").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Restart), label = "y",
    )
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        BigTitle(null, "사진 읽는 중", Modifier.fillMaxWidth())
        BoxWithConstraints(Modifier.fillMaxWidth(0.62f).aspectRatio(9f / 16f).clip(SnapShapes.card)) {
            Shot(d.imageUri, maxWidth, maxHeight, shape = SnapShapes.card)
            Box(Modifier.fillMaxWidth().height(40.dp).offset(y = (maxHeight + 40.dp) * sweep - 40.dp).background(SnapColors.ink.copy(alpha = 0.14f)))
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Step("사진에서 장소 정보 읽기", if (d.stage == Stage.READING) 1 else 2)
            Step(if (d.kind == "coupon") "근처 지점 찾기" else "카카오맵에서 장소 찾기", if (d.stage == Stage.LOCATING) 1 else 0)
            if (d.name.isNotBlank()) Text("찾은 이름: ${d.name}", style = SnapType.meta)
        }
        if (slow) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("조금 오래 걸리고 있어요. 기다리거나 직접 입력할 수 있어요.", style = SnapType.meta)
                SecondaryButton("직접 입력하기", onClick = onTypeInstead, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** state: 0 todo, 1 now, 2 done. */
@Composable
private fun Step(label: String, state: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(20.dp).clip(CircleShape).background(if (state == 2) SnapColors.ink else SnapColors.surface)
                .border(2.dp, if (state == 0) SnapColors.line else SnapColors.ink, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (state == 2) Icon(Icons.Filled.Check, null, tint = SnapColors.surface, modifier = Modifier.size(12.dp)) }
        Text(label, style = SnapType.body.copy(color = if (state == 0) SnapColors.muted else SnapColors.ink, fontWeight = if (state == 1) FontWeight.Bold else FontWeight.Normal))
    }
}

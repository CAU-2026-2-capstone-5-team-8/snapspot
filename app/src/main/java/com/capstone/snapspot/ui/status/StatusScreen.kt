package com.capstone.snapspot.ui.status

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.geofence.RegistrationPhase
import com.capstone.snapspot.geofence.RequestOutcome
import com.capstone.snapspot.geofence.registrationErrorLabel
import com.capstone.snapspot.core.CheckLevel
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.MAX_REGIONS
import com.capstone.snapspot.core.PLACE_GROUP
import com.capstone.snapspot.core.REFRESH_RADIUS_M
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.brandKeyOfRegion
import com.capstone.snapspot.core.placeEnded
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Card
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.Notice
import com.capstone.snapspot.ui.home.HomeViewModel
import com.capstone.snapspot.ui.map.MapBranch
import com.capstone.snapspot.ui.map.MapFocus
import com.capstone.snapspot.ui.map.MapPlace
import com.capstone.snapspot.ui.map.SpotMap
import com.capstone.snapspot.ui.map.brandTone
import com.capstone.snapspot.ui.map.brandToneIndex
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType

private fun ago(at: Long): String {
    val min = ((System.currentTimeMillis() - at) / 60_000).toInt()
    return when {
        min < 1 -> "방금"
        min < 60 -> "${min}분 전"
        else -> "${min / 60}시간 전"
    }
}

@Composable
fun StatusScreen(vm: HomeViewModel, onBack: () -> Unit, onAskPermissions: () -> Unit, onLocationSettings: () -> Unit) {
    val perms by vm.perms.collectAsState()
    val win by vm.window.collectAsState()
    val registration by vm.registration.collectAsState()
    val attempt = registration.latest
    val confirmed = attempt?.confirmed == true && perms.fg && perms.bg && perms.net
    val watching by vm.watching.collectAsState()
    val places by vm.places.collectAsState()
    val coupons by vm.coupons.collectAsState()
    val here by vm.here.collectAsState()
    val brandNames = coupons.associate { brandKey(it.coupon.brand) to it.coupon.brand }
    val now = System.currentTimeMillis()
    // Same brand colors as the home map.
    val tones = brandToneIndex(coupons.map { it.coupon }.sortedBy { it.createdAt }.map { brandKey(it.brand) })

    // Places in ink, each brand's branches in its map pin color (urgent ones only say so), the refresh region in ink2.
    val parts = buildList {
        add(SlotPart("저장한 장소", win?.byGroup?.get(PLACE_GROUP) ?: 0, SnapColors.ink))
        win?.byGroup.orEmpty().filterKeys { it != PLACE_GROUP }.forEach { (g, n) ->
            val urgent = win?.branches?.values?.any { it.brandKey == g && it.urgent } == true
            add(SlotPart("${brandNames[g] ?: g} 지점", n, brandTone(tones[g] ?: 0), urgent))
        }
        if (win?.here != null) add(SlotPart("다시 고르는 범위 (${(REFRESH_RADIUS_M / 1000).toInt()}km)", 1, SnapColors.ink2))
    }
    val used = parts.sumOf { it.count }

    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onBack) }
        Column(
            // The bar's inset is inside the scroll, so cards pass behind the bar instead of being cut above it.
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter).padding(bottom = 32.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
        ) {
            BigTitle(
                if (perms.alertsOn && confirmed) null else "지금은",
                if (perms.alertsOn && confirmed) "지금 알림을 걸어 둔 곳 ${watching}곳" else "알림 등록 상태를 확인해 주세요",
                Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp),
            )

            if (!(perms.notif && perms.fg && perms.bg)) Notice("앱을 닫아도 알림을 받으려면 알림 권한과 위치 \"항상 허용\"이 필요해요.", "권한 설정하기" to onAskPermissions)
            if (perms.bg && !perms.net) Notice("휴대폰의 \"Google 위치 정확도\"가 꺼져 있어서 앱을 닫으면 알림이 오지 않아요.", "위치 정확도 켜기" to onLocationSettings)
            if (!confirmed) Notice(when (attempt?.phase) {
                RegistrationPhase.FAILED -> if (attempt.removal == RequestOutcome.SUCCEEDED && attempt.addition == RequestOutcome.FAILED)
                    "기존 목록은 제거했지만 새 목록을 등록하지 못했어요. " + registrationErrorLabel(attempt.error)
                    else "지금 알림이 등록돼 있는지 확인할 수 없어요. " + registrationErrorLabel(attempt.error)
                RegistrationPhase.REGISTERED -> "등록 완료 기록은 있지만 현재 권한과 위치 설정을 확인해야 해요."
                RegistrationPhase.CANCELLED, RegistrationPhase.INVALIDATED -> registrationErrorLabel(attempt.error)
                RegistrationPhase.REMOVING, RegistrationPhase.REMOVED, RegistrationPhase.ADDING -> "목록 교체의 완료를 아직 확인하지 못했어요. 작업이 중단됐다면 앱을 다시 열어 주세요."
                else -> "알림 목록을 골랐지만 휴대폰에 등록됐는지는 아직 확인하지 못했어요."
            })

            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("알림 자리 ${MAX_REGIONS}칸 중 ${used}칸 사용", style = CARD_TITLE)
                    SlotRows(MAX_REGIONS, parts)
                    Text(
                        "휴대폰은 한 번에 ${MAX_REGIONS}곳까지만 알림을 걸 수 있어요. 저장한 장소를 먼저, 그다음 유효기간이 임박한 기프티콘 순으로 담아요. " +
                            "지금 위치에서 ${(REFRESH_RADIUS_M / 1000).toInt()}km를 벗어나면 그 자리에서 다시 골라요.",
                        style = SnapType.meta,
                    )
                }
            }

            win?.here?.let { center ->
                SpotMap(
                    places = places.map { MapPlace(it.id, Coords(it.latitude, it.longitude), it.radius.toDouble(), it.imageUri, placeEnded(it, now), false) },
                    branches = win?.branches.orEmpty().map { (id, b) -> MapBranch(id, Coords(b.latitude, b.longitude), b.urgent, false, tones[brandKeyOfRegion(id)] ?: 0) },
                    here = here,
                    focus = MapFocus(center, 0, 14),
                    refresh = center to REFRESH_RADIUS_M,
                    // Square: the refresh circle is about as wide as the map, so a shorter map cut its top and bottom off.
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                    cornerRadius = 10.dp,
                    maskColor = SnapColors.bg,
                )
            }

            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("최근 등록 기록", style = CARD_TITLE)
                    val w = win
                    if (w == null) {
                        Text("아직 고른 적이 없어요. 위치 권한을 허용하면 바로 시작해요.", style = SnapType.meta)
                    } else {
                        FactRow("목록을 고른 때", ago(attempt?.plannedAt ?: w.at))
                        FactRow("등록 상태", attempt?.let { registrationPhaseLabel(it.phase) } ?: "아직 확인하지 못했어요", registrationLevel(attempt?.phase))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val doneAt = attempt?.addCompletedAt
                            FactRow("등록 완료", doneAt?.let(::ago) ?: "완료 기록이 없어요", if (doneAt != null) CheckLevel.OK else CheckLevel.WEAK)
                            Text("등록 완료는 휴대폰이 요청을 받았다는 뜻이고, 알림을 보장하지는 않아요.", style = SnapType.meta)
                        }
                        FactRow("지점 검색", kakaoSearchLabel(w.requests))
                        FactRow("내 위치", if (w.here != null) "확인했어요" else "아직 몰라요", if (w.here != null) CheckLevel.OK else CheckLevel.WEAK)
                    }
                }
            }
        }
    }
}

/** Both cards' titles. */
private val CARD_TITLE = SnapType.title.copy(fontSize = 15.sp)

/** One group of alert slots: [tone] is its bar segment and legend dot; [urgent] adds "· 임박" in the urgent color. */
private data class SlotPart(val label: String, val count: Int, val tone: Color, val urgent: Boolean = false)

/** How the alert slots are shared right now: one bar segment and one legend row per group, then what is left. */
@Composable
private fun SlotRows(total: Int, parts: List<SlotPart>) {
    val left = maxOf(total - parts.sumOf { it.count }, 0)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            parts.filter { it.count > 0 }.forEach { Box(Modifier.weight(it.count.toFloat()).fillMaxSize().background(it.tone)) }
            if (left > 0) Box(Modifier.weight(left.toFloat()).fillMaxSize().background(SnapColors.line))
        }
        parts.forEach { p ->
            val label = buildAnnotatedString {
                append(p.label)
                // The dot keeps the brand's pin color, so only the words turn urgent.
                if (p.urgent) withStyle(SpanStyle(color = SnapColors.urgent)) { append(" · 임박") }
            }
            SlotRow(label, p.count, p.tone, SnapColors.ink)
        }
        // The bar's empty color is too faint for a 10dp dot on a white card, so the dot gets an outline.
        SlotRow(AnnotatedString("비어 있음"), left, SnapColors.line, SnapColors.muted, outline = SnapColors.muted)
    }
}

@Composable
private fun SlotRow(label: AnnotatedString, count: Int, tone: Color, text: Color, outline: Color? = null) {
    val dot = RoundedCornerShape(3.dp)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(10.dp).clip(dot).background(tone).then(if (outline != null) Modifier.border(1.dp, outline, dot) else Modifier))
        Text(label, style = SnapType.body.copy(color = text), modifier = Modifier.weight(1f))
        Text("${count}칸", style = SnapType.label.copy(color = text, fontWeight = FontWeight.Bold))
    }
}

/** Looks like a 휴대폰 상태 row in settings: a normal value stays quiet so the ones that need a look stand out. */
@Composable
private fun FactRow(label: String, value: String, level: CheckLevel = CheckLevel.OK) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = SnapType.body, modifier = Modifier.weight(1f))
        Text(
            value,
            style = when (level) {
                CheckLevel.OK -> SnapType.label.copy(color = SnapColors.muted)
                CheckLevel.WEAK -> SnapType.label.copy(color = SnapColors.ink, fontWeight = FontWeight.Bold)
                CheckLevel.BLOCKED -> SnapType.label.copy(color = SnapColors.urgent, fontWeight = FontWeight.Bold)
            },
        )
    }
}

/** Requested is the normal end; a step still running or never seen is worth a look; a stopped one needs fixing. */
internal fun registrationLevel(phase: RegistrationPhase?): CheckLevel = when (phase) {
    RegistrationPhase.REGISTERED -> CheckLevel.OK
    RegistrationPhase.FAILED, RegistrationPhase.CANCELLED, RegistrationPhase.INVALIDATED -> CheckLevel.BLOCKED
    else -> CheckLevel.WEAK
}

/** Card 3 says whether Kakao was searched, not how many requests it took. */
internal fun kakaoSearchLabel(requests: Int) = if (requests == 0) "저장해 둔 결과를 썼어요" else "새로 검색했어요"

internal fun registrationPhaseLabel(phase: RegistrationPhase): String = when (phase) {
    RegistrationPhase.PLANNED -> "계획을 만들었어요"
    RegistrationPhase.REMOVING -> "기존 목록을 제거하고 있어요"
    RegistrationPhase.REMOVED -> "기존 목록을 제거했어요"
    RegistrationPhase.ADDING -> "새 목록을 등록하고 있어요"
    RegistrationPhase.REGISTERED -> "등록 요청을 마쳤어요"
    RegistrationPhase.FAILED -> "등록에 실패했어요"
    RegistrationPhase.CANCELLED -> "등록이 중단됐어요"
    RegistrationPhase.INVALIDATED -> "다시 등록해야 해요"
}

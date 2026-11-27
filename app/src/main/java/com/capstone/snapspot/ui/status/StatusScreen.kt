package com.capstone.snapspot.ui.status

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.geofence.RegistrationPhase
import com.capstone.snapspot.geofence.RequestOutcome
import com.capstone.snapspot.geofence.registrationErrorLabel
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
import com.capstone.snapspot.ui.components.SlotMeter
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

    // Places in ink, each brand's branches in its map color (urgent brands in orange), the refresh region in grey.
    val parts = buildList {
        add(Triple("저장한 장소", win?.byGroup?.get(PLACE_GROUP) ?: 0, SnapColors.ink))
        win?.byGroup.orEmpty().filterKeys { it != PLACE_GROUP }.forEach { (g, n) ->
            val urgent = win?.branches?.values?.any { it.brandKey == g && it.urgent } == true
            add(Triple("${brandNames[g] ?: g} 지점${if (urgent) " · 임박" else ""}", n, if (urgent) SnapColors.urgent else brandTone(tones[g] ?: 0)))
        }
        if (win?.here != null) add(Triple("갱신 구역 (반경 ${(REFRESH_RADIUS_M / 1000).toInt()}km)", 1, SnapColors.muted.copy(alpha = 0.45f)))
    }
    val used = parts.sumOf { it.second }

    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onBack) }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
        ) {
            BigTitle(
                if (perms.alertsOn && confirmed) null else "지금은",
                if (perms.alertsOn && confirmed) "등록 요청을 마친 장소 ${watching}곳" else "알림 등록 상태를 확인해 주세요",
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
                else -> "계획과 OS 등록은 달라요. 아직 현재 목록의 등록 완료를 확인하지 못했어요."
            })

            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("계획: ${MAX_REGIONS}칸 중 ${used}칸", style = SnapType.title.copy(fontSize = 15.sp), modifier = Modifier.weight(1f))
                        Text("${maxOf(MAX_REGIONS - used, 0)}칸 남음", style = SnapType.meta)
                    }
                    SlotMeter(MAX_REGIONS, parts)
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
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    cornerRadius = 10.dp,
                    maskColor = SnapColors.bg,
                )
            }

            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("계획과 등록 결과", style = SnapType.label)
                    val w = win
                    if (w == null) {
                        Text("아직 고른 적이 없어요. 위치 권한을 허용하면 바로 시작해요.", style = SnapType.meta)
                    } else {
                        FactRow("계획 생성", ago(attempt?.plannedAt ?: w.at))
                        FactRow("마지막 등록 시도", attempt?.let { registrationPhaseLabel(it.phase) } ?: "아직 확인하지 못했어요")
                        FactRow("등록 완료", attempt?.addCompletedAt?.let(::ago) ?: "완료 기록이 없어요")
                        Text("등록 완료는 휴대폰이 알림 요청을 받아들였다는 뜻이에요. 지금 알림이 꼭 온다는 뜻은 아니에요.", style = SnapType.meta)
                        FactRow("카카오 검색", kakaoSearchLabel(w.requests))
                        FactRow("기준 위치", if (w.here != null) "확인됨" else "아직 모름")
                    }
                }
            }
        }
    }
}

@Composable
private fun FactRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = SnapType.body.copy(color = SnapColors.ink2), modifier = Modifier.weight(1f))
        Text(value, style = SnapType.body.copy(fontWeight = FontWeight.Bold))
    }
}

/** Card 3 says whether Kakao was searched, not how many requests it took. */
internal fun kakaoSearchLabel(requests: Int) = if (requests == 0) "저장해 둔 결과 사용" else "새로 검색했어요"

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

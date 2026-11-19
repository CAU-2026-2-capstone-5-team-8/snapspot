package com.capstone.snapspot.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.DAILY_CAP_MAX
import com.capstone.snapspot.core.DAILY_CAP_MIN
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.GAP_HOURS_MAX
import com.capstone.snapspot.core.GAP_HOURS_MIN
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Card
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.QuietButton
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType

/** What the setting means; the first-run dialog and the settings screen say the same thing. */
internal const val REGION_HOURS_EXPLANATION =
    "같은 지역(반경 1km)에서 알림을 한 번 보낸 뒤에는, 이 시간 동안 같은 지역의 알림을 다시 보내지 않아요. " +
        "기본은 ${REGION_HOURS_DEFAULT}시간이에요."

internal const val DAILY_CAP_EXPLANATION =
    "하루에 보낼 수 있는 알림의 최대 개수예요. 쿠폰 알림과 장소 알림에 각각 적용돼요. " +
        "마감이 임박한 알림은 이 개수와 별도로 올 수 있어요. 기본은 ${DAILY_ALERT_CAP}개예요."

internal const val GAP_HOURS_EXPLANATION =
    "같은 종류의 알림 사이에 두는 최소 시간이에요. 같은 지역 알림 간격보다 길게 정하면 이 간격이 먼저 적용돼요. " +
        "기본은 ${GAP_HOURS_DEFAULT}시간이에요."

/**
 * Settings: how long a region stays quiet, the most alerts per day, and the least time between alerts. Each one is
 * folded to its title and the value picked now; tapping the title unfolds the explanation, the wheel and the reset.
 */
@Composable
fun SettingsScreen(vm: SettingsViewModel, onBack: () -> Unit, onDebug: (() -> Unit)? = null) {
    val settings by vm.settings.collectAsState()
    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onBack) }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
        ) {
            BigTitle(null, "설정", Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp))
            SettingSection("같은 지역 알림 간격", "${settings.regionHours}시간") {
                Text(REGION_HOURS_EXPLANATION, style = SnapType.meta)
                HoursWheel(settings.regionHours, vm::setRegionHours, Modifier.align(Alignment.CenterHorizontally))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    QuietButton("기본값(${REGION_HOURS_DEFAULT}시간)으로", vm::resetRegionHours)
                }
            }
            SettingSection("하루 최대 알림 개수", "${settings.dailyCap}개") {
                Text(DAILY_CAP_EXPLANATION, style = SnapType.meta)
                HoursWheel(
                    settings.dailyCap, vm::setDailyCap, Modifier.align(Alignment.CenterHorizontally),
                    min = DAILY_CAP_MIN, max = DAILY_CAP_MAX, label = "하루 최대 알림 개수", unit = "개",
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    QuietButton("기본값(${DAILY_ALERT_CAP}개)으로", vm::resetDailyCap)
                }
            }
            SettingSection("알림 사이 최소 간격", "${settings.gapHours}시간") {
                Text(GAP_HOURS_EXPLANATION, style = SnapType.meta)
                HoursWheel(
                    settings.gapHours, vm::setGapHours, Modifier.align(Alignment.CenterHorizontally),
                    min = GAP_HOURS_MIN, max = GAP_HOURS_MAX, label = "알림 사이 최소 간격", unit = "시간",
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    QuietButton("기본값(${GAP_HOURS_DEFAULT}시간)으로", vm::resetGapHours)
                }
            }
            // Only passed by a debug build: choosing how walking is told from a vehicle (docs/motion/활동-인식-버전-관리.md).
            if (onDebug != null) QuietButton("개발자 설정", onDebug)
        }
    }
}

/**
 * One setting, folded to its title and the value picked now. Tapping the title unfolds `content` (the explanation,
 * the wheel, the reset button) and tapping it again folds it. It starts folded and keeps its state through a rotation.
 * The wheel is only composed while unfolded, so it opens on the saved value.
 */
@Composable
private fun SettingSection(title: String, value: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    Card {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(onClickLabel = if (open) "접기" else "펼치기", role = Role.Button) { open = !open }
                    .semantics { stateDescription = if (open) "펼쳐짐" else "접힘" }
                    .padding(SnapSpace.card),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, style = SnapType.title, modifier = Modifier.weight(1f))
                Text(value, style = SnapType.label)
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = SnapColors.muted, modifier = Modifier.rotate(turn))
            }
            AnimatedVisibility(open) {
                Column(
                    Modifier.padding(start = SnapSpace.card, end = SnapSpace.card, bottom = SnapSpace.card),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Shown once at the first start, before any permission is asked: what the interval means, the default, and the
 * wheel. "확인" keeps the picked hours; closing it any other way keeps the default. Either way it never returns.
 */
@Composable
fun IntroDialog(onDone: (hours: Int) -> Unit) {
    var hours by remember { mutableIntStateOf(REGION_HOURS_DEFAULT) }
    AlertDialog(
        onDismissRequest = { onDone(REGION_HOURS_DEFAULT) },
        title = { Text("알림 간격을 정해 주세요", style = SnapType.title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(REGION_HOURS_EXPLANATION + " 나중에 설정에서 바꿀 수 있어요.", style = SnapType.body)
                HoursWheel(hours, { hours = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onDone(hours) }) { Text("확인", color = SnapColors.ink, fontWeight = FontWeight.Bold) }
        },
        containerColor = SnapColors.surface,
        shape = SnapShapes.card,
    )
}

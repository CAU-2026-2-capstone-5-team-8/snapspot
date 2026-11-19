package com.capstone.snapspot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

/** Settings: for now one choice, how long the same region stays quiet after an alert. */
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
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("같은 지역 알림 간격", style = SnapType.title)
                    Text(REGION_HOURS_EXPLANATION, style = SnapType.meta)
                    HoursWheel(settings.regionHours, vm::setRegionHours, Modifier.align(Alignment.CenterHorizontally))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        QuietButton("기본값(${REGION_HOURS_DEFAULT}시간)으로", vm::resetRegionHours)
                    }
                }
            }
            // Only passed by a debug build: choosing how walking is told from a vehicle (docs/motion/활동-인식-버전-관리.md).
            if (onDebug != null) QuietButton("개발자 설정", onDebug)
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

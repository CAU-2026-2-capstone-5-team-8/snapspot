package com.capstone.snapspot.ui.settings

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.motion.MOTION_VARIANTS
import com.capstone.snapspot.core.motion.MotionState
import com.capstone.snapspot.core.motion.effectiveVariantId
import com.capstone.snapspot.data.ActivityState
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Card
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.QuietButton
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** For the debug screen only: picks the motion variant, shows what the OS last said, and sets a state by hand. */
class DebugViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as SnapSpotApp).container
    val settings = c.settings.state
    private val _state = MutableStateFlow<ActivityState?>(null)
    val state: StateFlow<ActivityState?> = _state

    fun refresh() {
        viewModelScope.launch { _state.value = c.activityState.current() }
    }

    /** The next geofence entry runs this variant; the OS is asked for the reports it reads. */
    fun pick(id: String) {
        viewModelScope.launch {
            c.settings.setMotionVariant(id)
            c.applyMotionMode()
        }
    }

    /** Stands in for the OS on an emulator (no sensor there): every activity variant reads it like a real report. */
    fun setByHand(state: MotionState) {
        viewModelScope.launch {
            c.activityState.record(state, System.currentTimeMillis(), source = "manual")
            _state.value = c.activityState.current()
        }
    }

    fun register() = c.applyMotionMode()
}

private fun MotionState.label() = when (this) {
    MotionState.WALKING -> "걷기"
    MotionState.VEHICLE -> "차량"
    MotionState.STILL -> "정지"
    MotionState.UNKNOWN -> "모름"
}

/** Developer settings. Only reachable from the settings screen of a debug build. */
@Composable
fun DebugScreen(vm: DebugViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            vm.refresh()
            delay(2_000)
        }
    }
    val running = effectiveVariantId(settings.motionVariant, BuildConfig.DEBUG)
    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onBack) }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
        ) {
            BigTitle(null, "개발자 설정", Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp))
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("판단 방식", style = SnapType.title)
                    Text("다음 지오펜스 진입부터 적용돼요. 기록에는 방식 이름이 함께 남아요.", style = SnapType.meta)
                    MOTION_VARIANTS.forEach { v ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.pick(v.id) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = running == v.id, onClick = { vm.pick(v.id) })
                            Column(Modifier.padding(start = 4.dp)) {
                                Text(v.label, style = SnapType.body)
                                Text(v.note, style = SnapType.meta)
                            }
                        }
                    }
                }
            }
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("OS가 마지막으로 알려 준 상태", style = SnapType.title)
                    val s = state
                    val now = System.currentTimeMillis()
                    Text(
                        if (s == null) "아직 받은 상태가 없어요" else
                            "${s.state.label()} · ${(now - s.seenMs) / 1000}초 전 확인 · ${(now - s.sinceMs) / 1000}초 전부터" +
                                (s.previous?.let { " · 직전 ${it.label()}" } ?: "") + " · ${if (s.source == "manual") "수동" else "OS"}",
                        style = SnapType.body,
                    )
                    Text("에뮬레이터에는 센서가 없어서, 아래 버튼으로 상태를 직접 정해 볼 수 있어요.", style = SnapType.meta)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(MotionState.WALKING, MotionState.VEHICLE, MotionState.STILL).forEach {
                            TextButton(onClick = { vm.setByHand(it) }) { Text(it.label(), color = SnapColors.ink) }
                        }
                    }
                    QuietButton("OS 알림 다시 등록", vm::register)
                }
            }
        }
    }
}

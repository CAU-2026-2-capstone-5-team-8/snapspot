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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.motion.MOTION_VARIANTS
import com.capstone.snapspot.core.motion.MotionState
import com.capstone.snapspot.core.motion.effectiveVariantId
import com.capstone.snapspot.core.StepProbe
import com.capstone.snapspot.core.stepProbe
import com.capstone.snapspot.data.ActivityState
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.geofence.StepCheckService
import com.capstone.snapspot.geofence.stopShadowHolds
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Card
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.QuietButton
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** For the debug screen only: picks the motion variant, shows what the OS last said, and sets a state by hand. */
class DebugViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as SnapSpotApp).container
    val settings = c.settings.state
    private val _state = MutableStateFlow<ActivityState?>(null)
    /** The OS state kept from transition reports: what `activity` and `hybrid` read. */
    val state: StateFlow<ActivityState?> = _state
    private val _pollState = MutableStateFlow<ActivityState?>(null)
    /** The OS state kept from the one-minute reports: what `activity-poll` reads. */
    val pollState: StateFlow<ActivityState?> = _pollState

    fun refresh() {
        viewModelScope.launch { readStates() }
    }

    private suspend fun readStates() {
        _state.value = c.activityState.current()
        _pollState.value = c.activityPollState.current()
    }

    /**
     * The next geofence entry runs this variant. The OS is asked for the reports it reads, or for both kinds while
     * every variant is recorded.
     */
    fun pick(id: String) {
        viewModelScope.launch {
            c.settings.setMotionVariant(id)
            c.applyMotionMode()
        }
    }

    /**
     * Whether every variant's decision is recorded at an entry, not only the running one's (core/motion/Shadow.kt).
     * The OS is asked again right away: with it on, both kinds of reports are needed, whichever variant runs.
     *
     * Turning it off also ends the shadow holds that are still open (core/motion/ShadowHolds.kt): each gets a last
     * line saying so, and their recheck is cancelled. That may wait for a recheck that is running. This scope has no
     * handler for exceptions, so nothing may escape here: what is left undone is ended by the next shadow recheck,
     * which finds the switch off.
     */
    fun setShadowVariants(on: Boolean) {
        viewModelScope.launch {
            try {
                c.settings.setShadowVariants(on)
                c.applyMotionMode()
                if (!on) stopShadowHolds(getApplication(), c)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The switch shows what was stored; a record that could not be ended must not take the screen down.
            }
        }
    }

    /**
     * Stands in for the OS on an emulator (no sensor there): every activity variant reads it like a real report.
     * Written to both kept states, the one from transitions and the one from the one-minute reports.
     */
    fun setByHand(state: MotionState) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            c.activityState.record(state, now, source = "manual")
            c.activityPollState.record(state, now, source = "manual")
            readStates()
        }
    }

    fun register() = c.applyMotionMode()

    /** Whether a slow arrival is held for its step check even where no alert could go out (measuring every arrival). */
    fun setStepCheckWhenBlocked(on: Boolean) {
        viewModelScope.launch { c.settings.setStepCheckWhenBlocked(on) }
    }

    /** Whether a geofence entry starts the one-minute GPS speed probe (geofence/SpeedProbeService.kt). */
    fun setSpeedProbe(on: Boolean) {
        viewModelScope.launch { c.settings.setSpeedProbe(on) }
    }

    /** Whether an entry without a speed waits for the probe's GPS speed before it is decided (core/GpsSpeed.kt). */
    fun setSpeedInJudgment(on: Boolean) {
        viewModelScope.launch { c.settings.setSpeedInJudgment(on) }
    }

    /** What the one-minute service test found last. */
    val serviceProbe: StateFlow<StepProbe?> = c.stepServiceProbe

    /**
     * The same minute a held alert waits, without a geofence: the step check service counts steps for a minute and
     * says when it got to look. Turning the screen off meanwhile shows whether the check still runs on time.
     */
    fun probeService() {
        if (c.stepServiceProbe.value?.outcome == "running") return
        if (!StepCheckService.start(getApplication(), c.history, probe = true)) c.stepServiceProbe.value = StepProbe("refused")
    }

    private val _probe = MutableStateFlow<String?>(null)
    /** What the step sensor test says: running, its last result, or null before the first one. */
    val probe: StateFlow<String?> = _probe
    private var probing = false

    /**
     * Reads the step counter, waits [STEP_PROBE_MS] and reads again: whether this phone counts steps while the app
     * keeps the sensor on, without waiting for a geofence. Going to the home screen while it runs shows the
     * background case. The result also goes into the diagnostic record (`step_probe`).
     */
    fun probeSteps() {
        if (probing) return
        probing = true
        viewModelScope.launch {
            try {
                val first = c.steps.read()
                val firstAt = System.currentTimeMillis()
                if (first != null) {
                    _probe.value = "재는 중이에요. ${STEP_PROBE_MS / 1000}초 동안 걸어 보세요."
                    delay(STEP_PROBE_MS)
                }
                val second = if (first != null) c.steps.read() else null
                val r = stepProbe(first?.count, firstAt, second?.count, second?.countingSinceMs, System.currentTimeMillis())
                val motion = if (r.steps == null) null else "counted=${r.steps};window=${(r.windowMs ?: 0) / 1000}s;counting=${(r.countingMs ?: 0) / 1000}s"
                c.history.record("step_probe", Trace(reason = "debug", motion = motion), r.outcome)
                _probe.value = when (r.outcome) {
                    "counted" -> "${(r.windowMs ?: 0) / 1000}초 동안 ${r.steps}걸음을 셌어요. 센서를 ${(r.countingMs ?: 0) / 1000}초째 켜 두고 있어요."
                    "interrupted" -> "재는 동안 센서가 꺼졌어요. 다시 눌러 주세요."
                    else -> "걸음 센서를 읽을 수 없어요. 신체 활동 권한과 센서가 있는지 확인해 주세요."
                }
            } finally {
                probing = false
            }
        }
    }
}

/** How long the step sensor test waits between its two readings. */
private const val STEP_PROBE_MS = 30_000L

/** What the one-minute service test says on the screen. */
internal fun serviceProbeText(r: StepProbe): String {
    val seconds = (r.windowMs ?: 0) / 1000
    val late = if (seconds > 65) " 예정보다 ${seconds - 60}초 늦었어요." else ""
    return when (r.outcome) {
        "running" -> "재는 중이에요. 1분 동안 걸어 보세요. 화면을 꺼도 돼요."
        "counted" -> "${seconds}초 뒤에 확인했고, 그동안 ${r.steps}걸음을 셌어요.$late"
        "interrupted" -> "${seconds}초 뒤에 확인했지만, 재는 동안 센서가 꺼졌어요.$late"
        "refused" -> "서비스를 시작하지 못했어요."
        else -> "걸음 센서를 읽을 수 없어요." + if (seconds > 0) " 확인은 ${seconds}초 뒤에 했어요.$late" else ""
    }
}

private fun MotionState.label() = when (this) {
    MotionState.WALKING -> "걷기"
    MotionState.VEHICLE -> "차량"
    MotionState.STILL -> "정지"
    MotionState.UNKNOWN -> "모름"
}

/** One kept OS state on the screen: the state, when it was last confirmed, since when, the one before, and who set it. */
private fun activityStateText(s: ActivityState?, now: Long): String =
    if (s == null) "아직 받은 상태가 없어요" else
        "${s.state.label()} · ${(now - s.seenMs) / 1000}초 전 확인 · ${(now - s.sinceMs) / 1000}초 전부터" +
            (s.previous?.let { " · 직전 ${it.label()}" } ?: "") + " · ${if (s.source == "manual") "수동" else "OS"}"

/** Developer settings. Only reachable from the settings screen of a debug build. */
@Composable
fun DebugScreen(vm: DebugViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val state by vm.state.collectAsState()
    val pollState by vm.pollState.collectAsState()
    val probe by vm.probe.collectAsState()
    val serviceProbe by vm.serviceProbe.collectAsState()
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
                    Text("실제 알림은 여기서 고른 방식이 보내요. 다음 지오펜스 진입부터 적용되고, 기록에는 방식 이름이 함께 남아요.", style = SnapType.meta)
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("네 방식 판단 함께 기록", style = SnapType.title, modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.shadowVariants,
                            onCheckedChange = vm::setShadowVariants,
                            modifier = Modifier.semantics { contentDescription = "네 방식 판단 함께 기록" },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
                                uncheckedThumbColor = SnapColors.surface, uncheckedTrackColor = SnapColors.line, uncheckedBorderColor = SnapColors.line,
                            ),
                        )
                    }
                    Text(
                        "켜면 근처에 들어올 때마다 네 방식이 각각 어떻게 판단했을지를 기록에 남겨요. 실제 알림은 위에서 고른 방식만 보내요. " +
                            "알림을 미룬 뒤 어떻게 끝났을지(알림 또는 버림)도 방식마다 기록해요. 기록만 하고 알림은 보내지 않아요. " +
                            "미룬 알림이 있는 동안에는 몇 분마다 위치를 한 번 더 확인해요. 끄면 기록 중이던 것은 거기서 끝나요. " +
                            "켜 둔 동안에는 OS 활동 보고를 전환 알림과 1분 주기 두 가지 다 받아요. " +
                            "1분 뒤 걸음 수는 '진입 때 GPS 속도 기록'이 켜져 있어야 남아요. 실제 사용자 앱에서는 동작하지 않아요.",
                        style = SnapType.meta,
                    )
                }
            }
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("한도에 걸려도 걸음 확인", style = SnapType.title, modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.stepCheckWhenBlocked,
                            onCheckedChange = vm::setStepCheckWhenBlocked,
                            modifier = Modifier.semantics { contentDescription = "한도에 걸려도 걸음 확인" },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
                                uncheckedThumbColor = SnapColors.surface, uncheckedTrackColor = SnapColors.line, uncheckedBorderColor = SnapColors.line,
                            ),
                        )
                    }
                    Text(
                        "켜면 알림이 나갈 수 없는 진입(하루 상한, 같은 브랜드 간격 등)도 1분 걸음 확인을 해서 기록을 남겨요. 측정할 때 켜 두세요. " +
                            "끄면 그런 진입은 확인을 건너뛰어요. 실제 사용자 앱은 항상 건너뛰어요.",
                        style = SnapType.meta,
                    )
                }
            }
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("진입 때 GPS 속도 기록", style = SnapType.title, modifier = Modifier.weight(1f))
                        Switch(
                            checked = settings.speedProbe,
                            onCheckedChange = vm::setSpeedProbe,
                            modifier = Modifier.semantics { contentDescription = "진입 때 GPS 속도 기록" },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
                                uncheckedThumbColor = SnapColors.surface, uncheckedTrackColor = SnapColors.line, uncheckedBorderColor = SnapColors.line,
                            ),
                        )
                    }
                    Text(
                        "켜면 근처에 들어온 직후 1분 동안 GPS를 켜서 이동 속도를 기록해요. 아래 'GPS 속도로 판단'도 켜져 있으면 그 속도를 알림 판단에 써요. " +
                            "그 1분 동안은 GPS가 켜져 있어서 다시 확인할 때 받는 위치도 달라질 수 있어요. 실제 사용자 앱에서는 동작하지 않아요.",
                        style = SnapType.meta,
                    )
                }
            }
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("GPS 속도로 판단", style = SnapType.title, modifier = Modifier.weight(1f))
                        Switch(
                            // Without the record above no GPS speed comes in: this one then shows off and cannot be
                            // switched, whatever is stored for it.
                            checked = settings.speedProbe && settings.speedInJudgment,
                            onCheckedChange = vm::setSpeedInJudgment,
                            enabled = settings.speedProbe,
                            modifier = Modifier.semantics { contentDescription = "GPS 속도로 판단" },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
                                uncheckedThumbColor = SnapColors.surface, uncheckedTrackColor = SnapColors.line, uncheckedBorderColor = SnapColors.line,
                            ),
                        )
                    }
                    Text(
                        "켜면 근처에 들어왔을 때 속도를 모르는 경우 GPS 속도를 최대 10초 기다렸다가 판단해요. 빠르면 차량으로 보고 알림을 미뤄요. " +
                            "그만큼 알림이 늦어질 수 있어요. 위의 속도 기록이 켜져 있어야 동작해요. " +
                            "판단 방식끼리 비교할 때는 두 스위치를 같은 상태로 두세요.",
                        style = SnapType.meta,
                    )
                }
            }
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("OS가 마지막으로 알려 준 상태", style = SnapType.title)
                    // Two kept states: `activity` and `hybrid` read the first, `activity-poll` the second.
                    val now = System.currentTimeMillis()
                    Text("전환 알림: ${activityStateText(state, now)}", style = SnapType.body)
                    Text("1분 주기: ${activityStateText(pollState, now)}", style = SnapType.body)
                    Text(
                        "에뮬레이터에는 센서가 없어서, 아래 버튼으로 상태를 직접 정해 볼 수 있어요. " +
                            "버튼은 두 상태를 모두 바꿔요. 폰에서는 OS 보고가 오면 다시 덮어써요(1분 주기는 1분 안에, 전환 알림은 상태가 바뀔 때).",
                        style = SnapType.meta,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(MotionState.WALKING, MotionState.VEHICLE, MotionState.STILL).forEach {
                            TextButton(onClick = { vm.setByHand(it) }) { Text(it.label(), color = SnapColors.ink) }
                        }
                    }
                    QuietButton("OS 알림 다시 등록", vm::register)
                }
            }
            Card {
                Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("걸음 센서 시험", style = SnapType.title)
                    Text(
                        "누른 뒤 걸으면 그동안 센 걸음 수를 보여 줘요. 걸음 수 방식은 이 값이 0보다 커야 동작해요. " +
                            "누르고 홈 화면으로 나가서 걸으면 앱이 뒤에 있을 때도 세는지 볼 수 있어요.",
                        style = SnapType.meta,
                    )
                    probe?.let { Text(it, style = SnapType.body) }
                    QuietButton("걸음 수 재기", vm::probeSteps)
                    Text(
                        "아래는 보류된 알림이 기다리는 1분을 그대로 재요. 누른 뒤 화면을 끄고 걸으면, 1분 뒤에 제때 확인하는지와 " +
                            "그동안 걸음을 세는지 볼 수 있어요. 재는 동안 '근처 알림 확인 중' 알림이 떠요.",
                        style = SnapType.meta,
                    )
                    serviceProbe?.let { Text(serviceProbeText(it), style = SnapType.body) }
                    QuietButton("1분 확인 시험", vm::probeService)
                }
            }
        }
    }
}

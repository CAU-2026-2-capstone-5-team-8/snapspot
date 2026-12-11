package com.capstone.snapspot.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.R
import com.capstone.snapspot.core.ALERTS_OFF
import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.AlertPauseState
import com.capstone.snapspot.core.AlertRest
import com.capstone.snapspot.core.CheckLevel
import com.capstone.snapspot.core.DAILY_CAP_MAX
import com.capstone.snapspot.core.DAILY_CAP_MIN
import com.capstone.snapspot.core.DeviceCheck
import com.capstone.snapspot.core.DeviceFix
import com.capstone.snapspot.core.GAP_HOURS_MAX
import com.capstone.snapspot.core.STAY_SET_MAX
import com.capstone.snapspot.core.STAY_SET_MIN
import com.capstone.snapspot.core.GAP_HOURS_MIN
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_HOURS_MAX
import com.capstone.snapspot.core.REGION_HOURS_MIN
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.alertPauseState
import com.capstone.snapspot.core.alertResetDone
import com.capstone.snapspot.core.alertRest
import com.capstone.snapspot.core.alertRestValue
import com.capstone.snapspot.core.deviceSummary
import com.capstone.snapspot.core.pauseForHour
import com.capstone.snapspot.core.pauseUntilEndOfToday
import com.capstone.snapspot.data.Settings
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Card
import com.capstone.snapspot.ui.components.ConfirmDelete
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.PrimaryButton
import com.capstone.snapspot.ui.components.QuietButton
import com.capstone.snapspot.ui.components.SecondaryButton
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.delay

/** What the region time means, for the first-run dialog. */
internal const val REGION_HOURS_EXPLANATION =
    "같은 지역(반경 1km)에서 기프티콘 알림을 한 번 보낸 뒤에는, 이 시간 동안 그 지역의 기프티콘 알림을 다시 보내지 않아요."

/**
 * Settings, in groups: what alerts are doing now (resting, walk mode), the rules they follow, what the user switched
 * off or disliked, and the phone and app. Each group is one card with a row per setting; a row is folded to its title
 * and the value now, and tapping the title unfolds the rest.
 */
@Composable
fun SettingsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val muted by vm.muted.collectAsState()
    val stored by vm.dislikes.collectAsState()
    val device by vm.device.collectAsState()
    val walkUntil by vm.walkModeUntil.collectAsState()
    val walkRefused by vm.walkModeRefused.collectAsState()
    val places by vm.places.collectAsState()
    val coupons by vm.coupons.collectAsState()
    val resetDone by vm.resetDone.collectAsState()
    val ctx = LocalContext.current
    val now = minuteClock()
    val pause = alertPauseState(settings.alertsPausedUntil, now)
    // By the screen's clock, so one that runs out while the app stays open goes too.
    val dislikes = shownDislikes(stored, now)
    // Permissions are changed in the phone's settings: read them again on the way back.
    LifecycleResumeEffect(Unit) {
        vm.refreshDevice()
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onBack) }
        Column(
            // The bar's inset is inside the scroll, so cards pass behind the bar instead of being cut above it.
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter).padding(bottom = 32.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(GROUP_GAP),
        ) {
            BigTitle(null, "설정", Modifier.padding(start = 4.dp, top = 4.dp))
            SettingGroup(
                GROUP_NOW,
                { SettingRow("알림 쉬기", pauseValue(pause)) { PauseBody(pause, vm::setPause) } },
            )
            SettingGroup(
                GROUP_RULES,
                {
                    val atDefault = limitsAtDefault(settings.dailyCap, settings.gapHours, settings.regionHours)
                    SettingRow(LIMITS_TITLE, limitsValue(settings.dailyCap, settings.gapHours), bottom = if (atDefault) SnapSpace.card else AFTER_TEXT_BUTTON) {
                        LimitsBody(settings, atDefault, vm)
                    }
                },
                { SwitchRow(RIDING_TITLE, RIDING_EXPLANATION, settings.alertWhileRiding, vm::setAlertWhileRiding) },
                { SwitchRow(MORNING_TITLE, MORNING_EXPLANATION, settings.morningAlert, vm::setMorningAlert) },
            )
            SettingGroup(
                GROUP_COURSE,
                {
                    val stays = settings.stayTimes()
                    SettingRow(STAY_TITLE, stayValue(StayKind.entries.count { it.of(settings) != it.of(Settings()) }), bottom = if (stays.isDefault) SnapSpace.card else AFTER_TEXT_BUTTON) {
                        StaysBody(settings, stays.isDefault, vm)
                    }
                },
            )
            SettingGroup(
                GROUP_MAP,
                { SwitchRow(RADIUS_TITLE, RADIUS_EXPLANATION, settings.showAlertRadius, vm::setShowAlertRadius) },
            )
            SettingGroup(
                GROUP_MINE,
                {
                    SettingRow("알림 끈 곳", countValue(muted.size)) {
                        Text(if (muted.isEmpty()) MUTED_EMPTY else MUTED_EXPLANATION, style = SnapType.meta)
                        muted.forEach { item -> ActionRow(item.name, item.detail, "다시 켜기") { vm.unmute(item) } }
                    }
                },
                {
                    SettingRow("별로예요 기록", countValue(dislikes.size), bottom = if (dislikes.size > 1) AFTER_TEXT_BUTTON else SnapSpace.card) {
                        DislikeBody(dislikes, now, vm::removeDislike, vm::clearDislikes)
                    }
                },
            )
            // Walk mode and the phone checks are for testing and the demo, so they sit with 관리자 in debug builds.
            if (BuildConfig.DEBUG) SettingGroup(
                GROUP_DEV,
                { SettingRow(WALK_MODE_TITLE, walkModeValue(walkUntil, now)) { WalkModeBody(walkUntil != null, walkRefused, vm::setWalkMode) } },
                {
                    SettingRow("휴대폰 상태", deviceSummary(device), urgent = device.any { it.level == CheckLevel.BLOCKED }) {
                        device.forEach { DeviceRow(it) { fix -> openFix(ctx, fix) } }
                    }
                },
                { SettingRow(ADMIN_TITLE, alertRestValue(alertRest(places, coupons, now))) { AdminBody(resetDone, vm::resetAlerts) } },
            )
            AboutCard(BuildConfig.VERSION_NAME)
        }
    }
}

/** What resting means and how long to rest; while resting (or off), one button turns alerts back on. */
@Composable
private fun PauseBody(pause: AlertPauseState, onPause: (Long?) -> Unit) {
    Text(PAUSE_EXPLANATION, style = SnapType.meta)
    if (pause.mode == AlertMode.ON) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap)) {
            SecondaryButton("1시간 쉬기", { onPause(pauseForHour(System.currentTimeMillis())) }, Modifier.weight(1f))
            SecondaryButton("오늘은 쉬기", { onPause(pauseUntilEndOfToday(System.currentTimeMillis())) }, Modifier.weight(1f))
        }
        SecondaryButton("다시 켤 때까지 끄기", { onPause(ALERTS_OFF) }, Modifier.fillMaxWidth())
    } else {
        PrimaryButton("다시 켜기", { onPause(null) }, Modifier.fillMaxWidth())
    }
}

/** What the three limits are for, one stepper each, and a reset once any of them moved. */
@Composable
private fun LimitsBody(s: Settings, atDefault: Boolean, vm: SettingsViewModel) {
    Text(LIMITS_EXPLANATION, style = SnapType.meta)
    Stepper(LIMIT_CAP_LABEL, LIMIT_CAP_META, s.dailyCap, "개", DAILY_CAP_MIN, DAILY_CAP_MAX, vm::stepDailyCap)
    Stepper(LIMIT_GAP_LABEL, LIMIT_GAP_META, s.gapHours, "시간", GAP_HOURS_MIN, GAP_HOURS_MAX, vm::stepGapHours)
    Stepper(LIMIT_REGION_LABEL, LIMIT_REGION_META, s.regionHours, "시간", REGION_HOURS_MIN, REGION_HOURS_MAX, vm::stepRegionHours)
    if (!atDefault) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        QuietButton("기본값으로 되돌리기", vm::resetLimits)
    }
}

/** What a stay is for, one ten-minute stepper per kind, and a reset once any of them moved. */
@Composable
private fun StaysBody(s: Settings, atDefault: Boolean, vm: SettingsViewModel) {
    Text(STAY_EXPLANATION, style = SnapType.meta)
    StayKind.entries.forEach { k -> Stepper(k.label, k.meta, k.of(s), "분", STAY_SET_MIN, STAY_SET_MAX) { vm.stepStay(k, it) } }
    if (!atDefault) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        QuietButton("기본값으로 되돌리기", vm::resetStays)
    }
}

/**
 * A name and what it counts, then − value +. The value keeps one width, so the buttons line up row under row.
 * [onStep] gets −1 or +1, not the next value: the shown value can be a tap behind (SettingsViewModel.stepDailyCap).
 */
@Composable
private fun Stepper(label: String, meta: String, value: Int, unit: String, min: Int, max: Int, onStep: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = SnapType.body)
            Text(meta, style = SnapType.meta)
        }
        StepButton(Icons.Filled.Remove, "$label 줄이기", value > min) { onStep(-1) }
        Text("$value$unit", style = SnapType.title, textAlign = TextAlign.Center, modifier = Modifier.width(STEPPER_VALUE_WIDTH))
        StepButton(Icons.Filled.Add, "$label 늘리기", value < max) { onStep(1) }
    }
}

@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(STEP_BUTTON).clip(CircleShape).background(SnapColors.bg).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = if (enabled) SnapColors.ink else SnapColors.muted.copy(alpha = 0.35f), modifier = Modifier.size(20.dp))
    }
}

/** What walk mode does and costs, and the one button that switches it. */
@Composable
private fun WalkModeBody(on: Boolean, refused: Boolean, onSet: (Boolean) -> Unit) {
    Text(WALK_MODE_EXPLANATION, style = SnapType.meta)
    if (refused && !on) Text(WALK_MODE_REFUSED, style = SnapType.meta.copy(color = SnapColors.danger))
    if (on) SecondaryButton("끄기", { onSet(false) }, Modifier.fillMaxWidth())
    else PrimaryButton(WALK_MODE_ON_BUTTON, { onSet(true) }, Modifier.fillMaxWidth())
}

@Composable
private fun DislikeBody(dislikes: List<TasteDislike>, now: Long, onRemove: (String) -> Unit, onClear: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Text(if (dislikes.isEmpty()) DISLIKE_EMPTY else DISLIKE_EXPLANATION, style = SnapType.meta)
    dislikes.forEach { d -> ActionRow(dislikeTitle(d), dislikeMeta(d, now), "되돌리기") { onRemove(d.kakaoId) } }
    // With one record, clearing all is the same as its own 되돌리기.
    if (dislikes.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        QuietButton("모두 지우기", { confirm = true }, color = SnapColors.danger)
    }
    if (confirm) ConfirmDelete(
        "별로예요 기록 ${dislikes.size}곳 삭제", "지우면 이 장소들과 비슷한 곳이 다시 추천될 수 있어요.",
        onConfirm = { confirm = false; onClear() }, onDismiss = { confirm = false },
    )
}

/** What the reset clears, its button, and what the last press did. */
@Composable
private fun AdminBody(done: AlertRest?, onReset: () -> Unit) {
    Text(ADMIN_RESET_EXPLANATION, style = SnapType.meta)
    Text(ADMIN_RESET_DETAIL, style = SnapType.meta)
    SecondaryButton(ADMIN_RESET_BUTTON, onReset, Modifier.fillMaxWidth())
    done?.let { Text(alertResetDone(it), style = SnapType.meta.copy(color = SnapColors.ink)) }
}

/** A name, what it is, and the one thing that can be done with it. */
@Composable
private fun ActionRow(title: String, meta: String, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = SnapType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (meta.isNotBlank()) Text(meta, style = SnapType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onClick, modifier = Modifier.hangEnd(TEXT_BUTTON_INSET).semantics { contentDescription = "$title $action" }) {
            Text(action, style = SnapType.label.copy(color = SnapColors.ink))
        }
    }
}

@Composable
private fun DeviceRow(check: DeviceCheck, onFix: (DeviceFix) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(check.label, style = SnapType.body, modifier = Modifier.weight(1f))
            // A normal value stays quiet, so the rows that need a look stand out.
            Text(
                check.value,
                // Nothing to fix (a phone without a step sensor) stays quiet too, matching "모두 정상" above.
                style = when {
                    check.level == CheckLevel.OK || check.fix == null && check.level == CheckLevel.WEAK -> SnapType.label.copy(color = SnapColors.muted)
                    check.level == CheckLevel.WEAK -> SnapType.label.copy(color = SnapColors.ink, fontWeight = FontWeight.Bold)
                    else -> SnapType.label.copy(color = SnapColors.urgent, fontWeight = FontWeight.Bold)
                },
            )
        }
        check.hint?.let { Text(it, style = SnapType.meta) }
        check.fix?.let { fix ->
            Text(
                fixLabel(fix), style = SnapType.label.copy(color = SnapColors.ink, fontWeight = FontWeight.Bold),
                modifier = Modifier.clickable(role = Role.Button) { onFix(fix) }.padding(vertical = 6.dp),
            )
        }
    }
}

/** The time now, read again twice a minute: a timed rest that has run out reads as on. */
@Composable
private fun minuteClock(): Long {
    val time by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    return time
}

/** A small header, then one card holding [rows] with a thin line between each two. */
@Composable
private fun SettingGroup(header: String, vararg rows: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(header, style = SnapType.label.copy(color = SnapColors.muted), modifier = Modifier.padding(start = 4.dp))
        Card {
            Column {
                rows.forEachIndexed { i, row ->
                    if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = SnapSpace.card).height(1.dp).background(SnapColors.line))
                    row()
                }
            }
        }
    }
}

/**
 * One setting, folded to its title and the value picked now. Tapping the title unfolds `content` (the explanation,
 * the controls, the reset button) and tapping it again folds it. It starts folded and keeps its state through a rotation.
 */
@Composable
private fun SettingRow(
    title: String, value: String, urgent: Boolean = false,
    /** Space under the content: [AFTER_TEXT_BUTTON] when it ends in a text button. */
    bottom: Dp = SnapSpace.card,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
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
            Text(value, style = if (urgent) SnapType.label.copy(color = SnapColors.urgent) else SnapType.label)
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = SnapColors.muted, modifier = Modifier.hangEnd(CHEVRON_INSET).rotate(turn))
        }
        AnimatedVisibility(open) {
            Column(
                Modifier.padding(start = SnapSpace.card, end = SnapSpace.card, bottom = bottom),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

/** The foot of the screen: the app's icon, name and version, what it is and where its records stay. */
@Composable
private fun AboutCard(version: String) {
    val paragraph = SnapType.meta.copy(fontSize = 13.sp, lineHeight = 19.sp, color = SnapColors.ink2)
    Card {
        Column(Modifier.padding(SnapSpace.card), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(48.dp)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(ABOUT_NAME, style = SnapType.logo)
                    Text(versionLabel(version), style = SnapType.meta)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(ABOUT_WHAT, style = paragraph)
                Text(ABOUT_WHERE, style = paragraph)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(SnapColors.line))
            Text(if (BuildConfig.DEBUG) "$ABOUT_NOTE $ABOUT_NOTE_DEVICE" else ABOUT_NOTE, style = SnapType.meta)
        }
    }
}

/**
 * The launcher icon, drawn from its two layers: the adaptive icon itself is XML, which a painter cannot read. Each
 * layer is 108dp around the 72dp a launcher shows, so the layers are drawn half as large again and the rest is cut off.
 */
@Composable
private fun AppIcon(size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.24f)), contentAlignment = Alignment.Center) {
        val layer = Modifier.requiredSize(size * 1.5f)
        Image(painterResource(R.mipmap.ic_launcher_background), contentDescription = null, modifier = layer)
        Image(painterResource(R.mipmap.ic_launcher_foreground), contentDescription = null, modifier = layer)
    }
}

/** Space between two groups: more than inside one, so the headers read as breaks. */
private val GROUP_GAP = 20.dp

/** Wide enough for "24시간" in the title style. */
private val STEPPER_VALUE_WIDTH = 64.dp

private val STEP_BUTTON = 40.dp

/** A text button is a 48dp target around 20dp of text: its own 14dp under the text already is the card's padding. */
private val AFTER_TEXT_BUTTON = 0.dp

/** Material's side padding inside a text button. */
private val TEXT_BUTTON_INSET = 12.dp

/** Empty margin on each side of the arrow inside its 24dp icon. */
private val CHEVRON_INSET = 6.dp

/** Takes [inset] less width, so padding built into a button or icon hangs past the row's end and what is drawn ends on it. */
private fun Modifier.hangEnd(inset: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout((placeable.width - inset.roundToPx()).coerceAtLeast(0), placeable.height) { placeable.placeRelative(0, 0) }
}

/** A setting that is only on or off: one tap anywhere on the row, nothing to unfold. */
@Composable
private fun SwitchRow(title: String, explanation: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange).padding(SnapSpace.card),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = SnapType.title)
            Text(explanation, style = SnapType.meta)
        }
        Switch(
            checked = on, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
                uncheckedThumbColor = SnapColors.surface, uncheckedTrackColor = SnapColors.line, uncheckedBorderColor = SnapColors.line,
            ),
        )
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
                // No reset button here, so the dialog says the default itself.
                Text("$REGION_HOURS_EXPLANATION 기본은 ${REGION_HOURS_DEFAULT}시간이에요. 나중에 설정에서 바꿀 수 있어요.", style = SnapType.body)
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

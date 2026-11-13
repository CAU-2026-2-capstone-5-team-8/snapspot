package com.capstone.snapspot.ui.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.Text
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.alertPauseState
import com.capstone.snapspot.core.alertsToday
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.geofence.RegistrationState

/**
 * 알림 상태 (2×2): how many places alerts cover, today's alerts, an on/off switch and quick pauses.
 * The count is the home screen's "등록 N곳": the regions of the last registration the OS confirmed.
 */
class AlertWidget : GlanceAppWidget() {
    // Exact: the card reads the real cell size to keep its proportions.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val c = (context.applicationContext as SnapSpotApp).container
        val firstToday = todayCount(c.alertLog)
        provideContent {
            val s by c.settings.state.collectAsState()
            val reg by c.registration.state.collectAsState()
            // Re-read whenever the widget redraws for a pause or registration change; the log has no flow of its own.
            val today by produceState(firstToday, s, reg) { value = todayCount(c.alertLog) }
            AlertBody(context, coveredPlaces(reg), today, s.alertsPausedUntil)
        }
    }
}

class AlertWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = AlertWidget()
}

private fun coveredPlaces(reg: RegistrationState): Int =
    reg.latest?.takeIf { it.confirmed }?.window?.byGroup?.values?.sum() ?: 0

/** Null when the log cannot be read: the line is then left out. */
private suspend fun todayCount(log: AlertLogStore): Int? =
    runCatching { alertsToday(log.all(), System.currentTimeMillis()) }.getOrNull()

@Composable
private fun AlertBody(ctx: Context, places: Int, today: Int?, pausedUntil: Long?) {
    val state = alertPauseState(pausedUntil, System.currentTimeMillis())
    val on = state.mode == AlertMode.ON
    // Nearly square and centered, like 빠른 실행: a tall cell gets transparent margins instead of a stretched white slab.
    FittedCard(maxHeight = { it * 1.08f }, padding = 12.dp) {
        Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(GlanceModifier.defaultWeight().clickable(openApp(ctx, "map")), verticalAlignment = Alignment.CenterVertically) {
                    Image(ImageProvider(R.drawable.ic_w_alert_bell), contentDescription = null, modifier = GlanceModifier.size(16.dp))
                    Spacer(GlanceModifier.width(5.dp))
                    Text("알림", style = MonoText.title(13.sp), maxLines = 1)
                }
                Image(
                    ImageProvider(if (on) R.drawable.ic_w_alert_switch_on else R.drawable.ic_w_alert_switch_off),
                    contentDescription = if (on) "알림 끄기" else "알림 켜기",
                    modifier = GlanceModifier.width(36.dp).height(20.dp).clickable(actionRunCallback<AlertSwitchAction>()),
                )
            }
            Spacer(GlanceModifier.height(6.dp))
            Column(GlanceModifier.fillMaxWidth().clickable(openApp(ctx, "map"))) {
                Text("${places}곳", style = MonoText.title(22.sp), maxLines = 1)
                Spacer(GlanceModifier.height(2.dp))
                Text(state.caption ?: "근처에 가면 알려 드려요", style = MonoText.muted(), maxLines = 1)
                today?.let { n ->
                    Text("오늘 받은 알림 ${n}개", style = MonoText.muted(), maxLines = 1)
                }
            }
            Spacer(GlanceModifier.height(8.dp))
            Row(GlanceModifier.fillMaxWidth()) {
                if (on) {
                    Pill("1시간 쉬기", actionRunCallback<PauseHourAction>(), GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(4.dp))
                    Pill("오늘 끄기", actionRunCallback<PauseTodayAction>(), GlanceModifier.defaultWeight())
                } else {
                    Pill("다시 켜기", actionRunCallback<ResumeAlertsAction>(), GlanceModifier.defaultWeight())
                }
            }
        }
    }
}

@Composable
private fun Pill(label: String, action: Action, modifier: GlanceModifier = GlanceModifier) {
    // Shares the row: a fixed padding cut "오늘 끄기" off on a narrow 2×2 cell.
    Box(
        modifier.background(ImageProvider(R.drawable.ic_w_alert_pill)).padding(horizontal = 2.dp, vertical = 6.dp).clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MonoText.body(10.sp, bold = true), maxLines = 1)
    }
}

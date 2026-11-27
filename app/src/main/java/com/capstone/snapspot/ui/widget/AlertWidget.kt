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
import com.capstone.snapspot.core.aroundCount
import com.capstone.snapspot.core.aroundText
import com.capstone.snapspot.core.widgetPosition
import com.capstone.snapspot.data.AlertLogStore

/**
 * 알림 상태 (2×2): how many saved places are around the user now (the home screen's "근처에 가 볼 곳" count),
 * today's alerts, an on/off switch and quick pauses. The position is the one the app already kept (the live fix
 * while the app runs, else the last geofence plan's); the widget never asks for a location.
 */
class AlertWidget : GlanceAppWidget() {
    // Exact: the card reads the real cell size to keep its proportions.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val c = (context.applicationContext as SnapSpotApp).container
        val repo = loadRepository(context)
        val firstToday = todayCount(c.alertLog)
        provideContent {
            val s by c.settings.state.collectAsState()
            val reg by c.registration.state.collectAsState()
            val places by repo.places.collectAsState()
            val window by repo.window.collectAsState()
            val live by c.location.live.collectAsState()
            val now = System.currentTimeMillis()
            // The app's live fix while it tracks one, else the last plan's position, whichever is newer.
            val (here, fixAt) = widgetPosition(live, window?.here, window?.at)
            val around = aroundCount(places, here, fixAt, now)
            // Re-read whenever the widget redraws for a pause or registration change; the log has no flow of its own.
            val today by produceState(firstToday, s, reg) { value = todayCount(c.alertLog) }
            AlertBody(context, around, today, s.alertsPausedUntil)
        }
    }
}

class AlertWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = AlertWidget()
}

/** Null when the log cannot be read: the line is then left out. */
private suspend fun todayCount(log: AlertLogStore): Int? =
    runCatching { alertsToday(log.all(), System.currentTimeMillis()) }.getOrNull()

@Composable
private fun AlertBody(ctx: Context, around: Int?, today: Int?, pausedUntil: Long?) {
    val state = alertPauseState(pausedUntil, System.currentTimeMillis())
    val on = state.mode == AlertMode.ON
    // Nearly square and centered, like 빠른 실행: a tall cell gets transparent margins instead of a stretched white slab.
    FittedCard(maxHeight = { it * 1.15f }, padding = 12.dp) {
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
            Spacer(GlanceModifier.height(4.dp))
            Column(GlanceModifier.fillMaxWidth().clickable(openApp(ctx, "map"))) {
                val text = aroundText(around, state.caption)
                // A count reads big; a sentence (none around, or no recent position) stays body size so it fits.
                Text(text.main, style = if (around != null && around > 0) MonoText.title(22.sp) else MonoText.body(12.sp, bold = true), maxLines = 2)
                Spacer(GlanceModifier.height(2.dp))
                text.sub?.let { Text(it, style = MonoText.muted(), maxLines = 1) }
                today?.let { n ->
                    Text("오늘 받은 알림 ${n}개", style = MonoText.muted(), maxLines = 1)
                }
            }
            Spacer(GlanceModifier.height(6.dp))
            Row(GlanceModifier.fillMaxWidth()) {
                if (on) {
                    Pill("1시간 쉬기", actionRunCallback<PauseHourAction>(), GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(4.dp))
                    Pill("오늘은 쉬기", actionRunCallback<PauseTodayAction>(), GlanceModifier.defaultWeight())
                } else {
                    Pill("다시 켜기", actionRunCallback<ResumeAlertsAction>(), GlanceModifier.defaultWeight())
                }
            }
        }
    }
}

@Composable
private fun Pill(label: String, action: Action, modifier: GlanceModifier = GlanceModifier) {
    // Shares the row: a fixed padding cut the second label off on a narrow 2×2 cell.
    Box(
        modifier.background(ImageProvider(R.drawable.ic_w_alert_pill)).padding(horizontal = 2.dp, vertical = 6.dp).clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MonoText.body(10.sp, bold = true), maxLines = 1)
    }
}

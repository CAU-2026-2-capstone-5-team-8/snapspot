package com.capstone.snapspot.ui.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.capstone.snapspot.MainActivity
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.alertPauseState

/** 빠른 실행 (2×2): 캡처 추가, 코스 만들기, 지도 열기, 알림 쉬기. */
class QuickWidget : GlanceAppWidget() {
    // Exact: the card reads the real cell size to stay square.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val settings = (context.applicationContext as SnapSpotApp).container.settings
        provideContent {
            val s by settings.state.collectAsState()
            val mode = alertPauseState(s.alertsPausedUntil, System.currentTimeMillis()).mode
            QuickBody(context, mode)
        }
    }
}

class QuickWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = QuickWidget()
}

/** Opens the app on a widget deep link handled in ui/Nav.kt. */
internal fun openApp(ctx: Context, host: String): Action =
    actionStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse("snapspot://$host"), ctx, MainActivity::class.java))

@Composable
private fun QuickBody(ctx: Context, mode: AlertMode) {
    // Square: on a cell taller than wide the 2×2 grid would otherwise turn into tall slabs.
    FittedCard(maxHeight = { it }, padding = 5.dp) {
        Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            Tile(R.drawable.ic_w_quick_add, "캡처 추가", openApp(ctx, "add"), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(5.dp))
            Tile(R.drawable.ic_w_quick_route, "코스 만들기", openApp(ctx, "route"), GlanceModifier.defaultWeight())
        }
        Spacer(GlanceModifier.height(5.dp))
        Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            Tile(R.drawable.ic_w_quick_map, "지도 열기", openApp(ctx, "map"), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(5.dp))
            when (mode) {
                AlertMode.ON -> Tile(R.drawable.ic_w_quick_pause, "알림 쉬기", actionRunCallback<QuickPauseAction>(), GlanceModifier.defaultWeight())
                AlertMode.PAUSED -> Tile(R.drawable.ic_w_quick_pause_on, "쉬는 중", actionRunCallback<QuickPauseAction>(), GlanceModifier.defaultWeight(), on = true)
                AlertMode.OFF -> Tile(R.drawable.ic_w_quick_pause_on, "알림 꺼짐", actionRunCallback<QuickPauseAction>(), GlanceModifier.defaultWeight(), on = true)
            }
        }
    }
}

/** Light grey tile, icon top-left and label bottom-left; black with white ink while alerts rest. */
@Composable
private fun Tile(icon: Int, label: String, action: Action, modifier: GlanceModifier, on: Boolean = false) {
    Column(
        modifier
            .fillMaxHeight()
            .background(ImageProvider(if (on) R.drawable.ic_w_quick_tile_on else R.drawable.widget_fill))
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .clickable(action),
    ) {
        Image(ImageProvider(icon), contentDescription = null, modifier = GlanceModifier.size(18.dp))
        Spacer(GlanceModifier.defaultWeight())
        Text(
            label,
            style = TextStyle(color = mono(if (on) Mono.onInk else Mono.ink), fontSize = 10.sp, fontWeight = FontWeight.Medium),
            // One line: a wrapped second line fell below the tile on a narrow 2×2 cell (LG G7) and was cut off.
            maxLines = 1,
        )
    }
}

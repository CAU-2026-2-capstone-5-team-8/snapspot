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
import androidx.glance.layout.Alignment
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

/** 빠른 실행 (4×1): 캡처 추가, 코스 만들기, 지도 열기, 알림 쉬기. */
class QuickWidget : GlanceAppWidget() {
    // Exact: the card reads the real cell size to cap its height.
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
    // One strip of four: a 2×2 grid looked too tall next to other home-screen widgets. Capped so a tall 4×1 cell
    // (LG G7) does not stretch the tiles into slabs.
    FittedCard(maxHeight = { STRIP_MAX_HEIGHT }, padding = 5.dp) {
        Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            Tile(R.drawable.ic_w_quick_add, "캡처 추가", openApp(ctx, "add"), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(5.dp))
            Tile(R.drawable.ic_w_quick_route, "코스 만들기", openApp(ctx, "route"), GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(5.dp))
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

/** The strip's most height: icon and label stacked with room to tap, no taller. */
private val STRIP_MAX_HEIGHT = 72.dp

/** Light grey tile, icon over a centered label; black with white ink while alerts rest. */
@Composable
private fun Tile(icon: Int, label: String, action: Action, modifier: GlanceModifier, on: Boolean = false) {
    Column(
        modifier
            .fillMaxHeight()
            .background(ImageProvider(if (on) R.drawable.ic_w_quick_tile_on else R.drawable.widget_fill))
            .padding(horizontal = 3.dp, vertical = 6.dp)
            .clickable(action),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(ImageProvider(icon), contentDescription = null, modifier = GlanceModifier.size(18.dp))
        Spacer(GlanceModifier.height(4.dp))
        Text(
            label,
            style = TextStyle(color = mono(if (on) Mono.onInk else Mono.ink), fontSize = 10.sp, fontWeight = FontWeight.Medium),
            // One line: a wrapped second line would fall below the short strip and be cut off.
            maxLines = 1,
        )
    }
}

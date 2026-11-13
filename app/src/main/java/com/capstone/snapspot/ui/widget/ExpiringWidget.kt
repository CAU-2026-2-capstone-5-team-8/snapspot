package com.capstone.snapspot.ui.widget

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent

/** 4x2: three pages (곧 만료 / 바로 쓰기 / 이번 주에 끝나요). */
private val GIFTICON_MEDIUM = DpSize(250.dp, 160.dp)

/** 4x4: list, barcode and week together. Chosen once the widget is at least this tall. */
private val GIFTICON_LARGE = DpSize(250.dp, 300.dp)

/** 기프티콘: the medium paged widget, or the large one-screen version when stretched to 4x4. */
class ExpiringWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(GIFTICON_MEDIUM, GIFTICON_LARGE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repo = loadRepository(context)
        provideContent {
            // Collected here, not read once: while Glance keeps the session open an update only recomposes.
            val coupons by repo.coupons.collectAsState()
            val now = System.currentTimeMillis()
            if (LocalSize.current.height >= GIFTICON_LARGE.height) GifticonLarge(coupons, now) else GifticonMedium(coupons, now)
        }
    }
}

class ExpiringWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = ExpiringWidget()
}

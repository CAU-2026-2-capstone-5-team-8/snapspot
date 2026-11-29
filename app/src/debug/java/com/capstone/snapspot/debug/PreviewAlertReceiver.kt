package com.capstone.snapspot.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug builds only: posts a saved place's alert preview a few seconds after adb asks, so that what a nearby alert does
 * with the screen off can be checked without walking anywhere. The preview is the app's own (`force`): it ignores the
 * cooldown and stamps nothing.
 *
 * ```
 * adb shell am broadcast -a com.capstone.snapspot.debug.PREVIEW_ALERT -n com.capstone.snapspot/.debug.PreviewAlertReceiver --es place <id> --ei delay 5
 * ```
 * Without `place`, the first saved place. `delay` is in seconds, at most 8 (a broadcast has about 10).
 */
class PreviewAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as SnapSpotApp).container
        val placeId = intent.getStringExtra("place")
        val delaySec = intent.getIntExtra("delay", 5).coerceIn(0, 8)
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                delay(delaySec * 1000L)
                c.repo.reload()
                val id = placeId ?: c.repo.places.value.firstOrNull()?.id
                if (id != null) c.alerts.onPlaceEnter(id, force = true, trace = Trace(reason = "debug_preview"))
            } finally {
                done.finish()
            }
        }
    }
}

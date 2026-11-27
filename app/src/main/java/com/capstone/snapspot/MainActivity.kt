package com.capstone.snapspot

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.capstone.snapspot.share.ACTION_REVIEW
import com.capstone.snapspot.share.EXTRA_SHOTS
import com.capstone.snapspot.ui.SnapSpotNav
import com.capstone.snapspot.ui.theme.SnapTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** snapspot://coupon/{id} or snapspot://place/{id} from a tapped notification; snapspot://add|route|map from a widget; snapspot://import?… with shared places. */
    private val deepLink = MutableStateFlow<Uri?>(null)
    /** Copies of images another app shared to SnapSpot that still need confirming. */
    private val shared = MutableStateFlow<List<Uri>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            // Clear, so a white screen (a gifticon, a card over the map) runs to the bottom edge with no grey band under it.
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Android 10+ would otherwise put its own scrim behind a clear three-button bar.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        if (savedInstanceState == null) receive(intent)
        setContent {
            val link by deepLink.collectAsState()
            val images by shared.collectAsState()
            SnapTheme { SnapSpotNav(link, { deepLink.value = null }, images, { shared.value = null }) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            // Copies of shared screenshots from ShareActivity or its notification; the add screen confirms them.
            ACTION_REVIEW -> shared.value = intent.getStringArrayListExtra(EXTRA_SHOTS).orEmpty().map(Uri::parse)
            else -> deepLink.value = intent.data
        }
    }
}

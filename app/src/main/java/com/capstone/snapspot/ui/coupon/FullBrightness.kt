package com.capstone.snapspot.ui.coupon

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/**
 * The screen at full brightness while [on], so a counter scanner reads the barcode even when the phone is dimmed.
 * Only this app's window changes: the system brightness setting is untouched, and the OS drops the override
 * whenever the app leaves the screen. Turning [on] off or leaving the composition puts back what was there.
 */
@Composable
fun FullBrightness(on: Boolean) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, on) {
        if (window == null || !on) return@DisposableEffect onDispose {}
        val before = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
        onDispose { window.attributes = window.attributes.apply { screenBrightness = before } }
    }
}

package com.capstone.snapspot.ui.coupon

import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.capstone.snapspot.core.BrightnessHolds
import java.util.WeakHashMap

/** One count per window, shared by every screen on it. Touched only from composition effects (main thread). */
private val holdsByWindow = WeakHashMap<Window, BrightnessHolds>()

private fun Window.setBrightness(value: Float) {
    attributes = attributes.apply { screenBrightness = value }
}

/**
 * The screen at full brightness while [on], so a counter scanner reads the barcode even when the phone is dimmed.
 * Only this app's window changes: the system brightness setting is untouched, and the OS drops the override
 * whenever the app leaves the screen. Screens share one count per window ([BrightnessHolds]), so a coupon opened
 * on top of another keeps the screen bright, and the old brightness comes back only when the last one goes.
 */
@Composable
fun FullBrightness(on: Boolean) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, on) {
        if (window == null || !on) return@DisposableEffect onDispose {}
        val holds = holdsByWindow.getOrPut(window) { BrightnessHolds() }
        holds.hold(window.attributes.screenBrightness)?.let(window::setBrightness)
        onDispose { holds.release()?.let(window::setBrightness) }
    }
}

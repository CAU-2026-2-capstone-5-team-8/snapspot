package com.capstone.snapspot.core

/** Window brightness for "as bright as the screen goes" (Android's `BRIGHTNESS_OVERRIDE_FULL`). */
const val FULL_BRIGHTNESS = 1f

/**
 * Full brightness shared by every screen on one window that asks for it. The first [hold] saves what the window had
 * and the last [release] puts it back, so screens that overlap cannot dim the one that stays or leave the next screen
 * bright, whatever order they come and go in. That happens when a coupon is opened from a notification on top of
 * another coupon: both are on screen during the navigation transition.
 *
 * Both return the brightness to write to the window, or null to leave it. Not thread-safe: use from the main thread.
 */
class BrightnessHolds {
    private var holders = 0
    private var before = 0f

    /** [current]: the window's brightness right now, kept only by the first hold. */
    fun hold(current: Float): Float? {
        if (holders++ > 0) return null
        before = current
        return FULL_BRIGHTNESS
    }

    /** A release without a matching hold changes nothing. */
    fun release(): Float? {
        if (holders == 0) return null
        holders--
        return if (holders == 0) before else null
    }
}

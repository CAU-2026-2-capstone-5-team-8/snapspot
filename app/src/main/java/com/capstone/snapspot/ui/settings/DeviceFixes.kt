package com.capstone.snapspot.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.capstone.snapspot.core.DeviceFix

/** Opens the phone's own settings page for [fix]; permissions are changed there because a refused one cannot be asked again. */
internal fun openFix(ctx: Context, fix: DeviceFix) {
    val app = Uri.fromParts("package", ctx.packageName, null)
    val page = when (fix) {
        DeviceFix.APP_PERMISSIONS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
        DeviceFix.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        DeviceFix.LOCATION_SOURCE -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        DeviceFix.POWER_SAVER -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
    }
    // Not every phone has every page; the app's own page is always there.
    try {
        ctx.startActivity(page)
    } catch (_: ActivityNotFoundException) {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
    }
}

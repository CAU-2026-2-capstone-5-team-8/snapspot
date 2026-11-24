package com.capstone.snapspot.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.capstone.snapspot.core.DeviceState
import com.capstone.snapspot.geofence.hasBackgroundLocation
import com.capstone.snapspot.geofence.hasFineLocation
import com.capstone.snapspot.notify.alertChannelBlocked
import com.capstone.snapspot.notify.notificationsAllowed

/** Reads the permissions and phone settings alerts depend on. */
fun readDeviceState(ctx: Context): DeviceState {
    val location = ctx.getSystemService(LocationManager::class.java)
    return DeviceState(
        notifications = notificationsAllowed(ctx),
        alertChannel = !alertChannelBlocked(ctx),
        fineLocation = hasFineLocation(ctx),
        backgroundLocation = hasBackgroundLocation(ctx),
        networkLocation = runCatching { location.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(true),
        stepSensor = ctx.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null,
        stepPermission = Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED,
        powerSave = ctx.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true,
    )
}

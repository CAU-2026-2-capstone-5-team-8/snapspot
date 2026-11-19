package com.capstone.snapspot.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** The phone's step counter: steps since the last restart, or null when it cannot be read. */
interface StepSource {
    suspend fun counter(): Long?
}

/**
 * Reads `TYPE_STEP_COUNTER` once. It reports on change, so a background worker may read it. Null without
 * the Activity recognition permission (Android 10+), without the sensor, or when nothing arrives in time.
 */
class AndroidStepSource(private val ctx: Context) : StepSource {
    override suspend fun counter(): Long? {
        if (Build.VERSION.SDK_INT >= 29 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        ) return null
        val sm = ctx.getSystemService(SensorManager::class.java) ?: return null
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        return withTimeoutOrNull(READ_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        sm.unregisterListener(this)
                        if (cont.isActive) cont.resume(event.values[0].toLong())
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                if (!sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)) cont.resume(null)
                cont.invokeOnCancellation { sm.unregisterListener(listener) }
            }
        }
    }

    private companion object {
        const val READ_TIMEOUT_MS = 2_000L
    }
}

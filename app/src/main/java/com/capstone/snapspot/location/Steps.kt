package com.capstone.snapspot.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * A step counter reading. [count]: steps since the last restart. [countingSinceMs]: since when the phone has been
 * counting for this app without a break. Steps taken before that were not counted, so two readings only tell how
 * many steps lie between them when the first one was taken at or after this time.
 */
data class StepReading(val count: Long, val countingSinceMs: Long)

/** The phone's step counter, or null when it cannot be read. */
interface StepSource {
    suspend fun read(): StepReading?
}

/**
 * `TYPE_STEP_COUNTER` counts only while some app stays registered for it ("step counter does not count steps if it
 * is not activated", Android's `Sensor` reference). On a phone where no other app keeps it on, two short reads a
 * minute apart return the same number however far the user walked. So every read leaves a listener registered for
 * [KEEP_COUNTING_MS]: a second read inside that time sees the steps in between.
 *
 * Null without the Activity recognition permission (Android 10+), without the sensor, or when nothing arrives in
 * time. In the background Android stops delivering sensor events about a minute after the app was last active
 * (Android 9+), so this only covers the first step check after a geofence event, not a long hold.
 */
class AndroidStepSource(
    private val ctx: Context,
    private val clock: () -> Long = System::currentTimeMillis,
) : StepSource {
    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private var keeper: SensorEventListener? = null
    private var countingSince = 0L
    private val release: Runnable = Runnable { stopCounting() }

    override suspend fun read(): StepReading? {
        val sm = ctx.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        val allowed = Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
        if (sm == null || sensor == null || !allowed) {
            stopCounting()
            return null
        }
        val since = keepCounting(sm, sensor) ?: return null
        // A second, short-lived listener: with the sensor already on it is handed the current count at once.
        val count = withTimeoutOrNull(READ_TIMEOUT_MS) {
            suspendCancellableCoroutine<Long?> { cont ->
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
        } ?: return null
        return StepReading(count, since)
    }

    /** Registers the listener that keeps the counter on (once) and pushes its release back. Null when it cannot register. */
    private fun keepCounting(sm: SensorManager, sensor: Sensor): Long? = synchronized(lock) {
        if (keeper == null) {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) = Unit
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            if (!sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)) return@synchronized null
            keeper = listener
            countingSince = clock()
        }
        handler.removeCallbacks(release)
        handler.postDelayed(release, KEEP_COUNTING_MS)
        countingSince
    }

    private fun stopCounting() {
        synchronized(lock) {
            handler.removeCallbacks(release)
            keeper?.let { ctx.getSystemService(SensorManager::class.java)?.unregisterListener(it) }
            keeper = null
        }
    }

    private companion object {
        const val READ_TIMEOUT_MS = 2_000L

        /** Longer than the longest step window that is trusted (`STEP_MAX_WINDOW_MS`), so a late first check still counts. */
        const val KEEP_COUNTING_MS = 150_000L
    }
}

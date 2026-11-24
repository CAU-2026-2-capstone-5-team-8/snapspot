package com.capstone.snapspot.geofence

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.capstone.snapspot.MainActivity
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.GpsSpeed
import com.capstone.snapspot.core.SPEED_PROBE_EVENT
import com.capstone.snapspot.core.SPEED_PROBE_WINDOW_MS
import com.capstone.snapspot.core.SpeedSample
import com.capstone.snapspot.core.describe
import com.capstone.snapspot.core.speedProbeOutcome
import com.capstone.snapspot.core.summarizeSpeedProbe
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug builds only: watches the GPS for a minute after a geofence entry, records what speed it gave, and passes
 * that speed on to the entry's decision.
 *
 * The position Android hands over with a geofence entry rarely carries a speed, so the vehicle check has little to go
 * on at that moment. This measures what the GPS really gives right after an entry: how soon the first fix and the
 * first speed come, how many fixes carry a speed, and how fast they say the phone moves. Each entry becomes one line
 * in the diagnostic record (`speed_probe`, see core/SpeedProbe.kt): numbers only, no positions. That line is a record
 * and decides nothing. The speeds themselves, as they come in, also go into a feed (core/GpsSpeed.kt): the decision
 * about that entry waits a few seconds for the first of them and uses it, when the debug switch for that is on.
 *
 * It has a side effect as well. While it runs the GPS is on, so a recheck in that minute finds a fresh GPS fix
 * (with a speed) where it would otherwise have had a Wi-Fi or cell one. Runs with the probe on and runs with it off
 * are therefore not compared with each other.
 *
 * Started by the geofence receiver, in the moment Android lets a background app start a foreground service. It is a
 * service of the location type because an app in the background is given a position only a few times an hour. Every
 * entry gets its own minute (a window); windows that overlap share one stream of fixes, and the service ends with the
 * last window. Android sets no time limit on a location service, so three things make sure the GPS goes off: the
 * location request expires by itself, the wake lock runs out by itself, and onDestroy lets go of both. Android shows a
 * notification for as long as it runs.
 *
 * Declared in the debug manifest only (app/src/debug/AndroidManifest.xml): a release build cannot start it.
 */
class SpeedProbeService : Service() {
    // Windows and samples are touched on the main thread only: the starts, the timers and the location callback all
    // run there. A probe that fails loses a record, and the decision that waits for its speed goes without one:
    // nothing else. It must never take the app down.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, _ -> })

    /** One entry's minute. `startMs` is `elapsedRealtime`, the clock a fix's own time is on as well. */
    private class ProbeWindow(val eventId: String?, val startMs: Long)

    private val windows = mutableListOf<ProbeWindow>()

    /**
     * The fixes the running windows can still use, oldest first, with `atMs` on the `elapsedRealtime` clock until a
     * window sums them up. Positions stay here, in memory: the record gets numbers only.
     */
    private val samples = mutableListOf<SpeedSample>()
    private var fused: FusedLocationProviderClient? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var latestStart = 0

    /** The same object for every request, so that asking again replaces the running request and adds no second one. */
    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (windows.isEmpty()) return
            for (loc in result.locations) {
                samples += SpeedSample(
                    atMs = loc.elapsedRealtimeNanos / 1_000_000,
                    at = Coords(loc.latitude, loc.longitude),
                    speed = if (loc.hasSpeed()) loc.speed else null,
                    accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
                    speedAccuracy = if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond else null,
                )
                if (loc.hasSpeed()) offerToDecision(loc)
            }
            // Only a guard: a fix a second, for as long as windows overlap, stays far below it.
            if (samples.size > MAX_SAMPLES) samples.subList(0, samples.size - MAX_SAMPLES).clear()
        }
    }

    private fun container() = (application as SnapSpotApp).container

    /**
     * Passes a fix's speed on to the entry decision that may be waiting for one (core/GpsSpeed.kt). The location
     * callback runs on the main thread, where an exception takes the app down: a speed that cannot be passed on is
     * lost to the decision, which then goes without it, and the record goes on.
     */
    private fun offerToDecision(loc: Location) {
        try {
            container().speedFeed.offer(GpsSpeed(
                atMs = loc.elapsedRealtimeNanos / 1_000_000,
                mps = loc.speed,
                accuracy = if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond else null,
            ))
        } catch (_: Exception) {
            // Nothing more to do: the decision's wait ends by itself.
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Every start is one geofence entry: it gets its own window, and the GPS stays on until that window is over. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = container()
        latestStart = startId
        val eventId = intent?.getStringExtra(EXTRA_EVENT)
        if (!goForeground()) {
            // Android does not let it come to the foreground now: this entry goes without a probe.
            c.history.record(SPEED_PROBE_EVENT, Trace(eventId = eventId, reason = "foreground"), "refused")
            if (windows.isEmpty()) stopSelf()
            return START_NOT_STICKY
        }
        keepAwake()
        c.history.record(SPEED_PROBE_EVENT, Trace(eventId = eventId, reason = "geofence"), "started")
        val window = ProbeWindow(eventId, SystemClock.elapsedRealtime())
        windows += window
        requestFixes(eventId)
        scope.launch {
            delay(SPEED_PROBE_WINDOW_MS)
            finish(window, complete = true)
        }
        return START_NOT_STICKY
    }

    /**
     * False when Android refuses: the moment for a start from the background has passed, or (Android 14 and later)
     * the location permission that a location service needs is missing.
     */
    private fun goForeground(): Boolean = try {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(NOTIFICATION_ID, n)
        true
    } catch (_: Exception) {
        false
    }

    /**
     * The processor must not sleep through the minute: with the screen off it would, service or not, and the timer
     * that ends a window would stand still. Taken again at every start, so it outlasts the newest window by a little
     * and then runs out by itself.
     */
    private fun keepAwake() {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "snapspot:speed-probe")
            .also { it.setReferenceCounted(false); wakeLock = it }
        runCatching { lock.acquire(SPEED_PROBE_WINDOW_MS + 15_000) }
    }

    /**
     * Asks for a fix a second, fresh ones only, and every one of them: a first fix from Wi-Fi or cell is not held back
     * to wait for the GPS, because when the first fix of any kind comes is one of the things measured. Asked again at
     * every start: a request with the same callback replaces the one before, so the stream lasts until the newest
     * window is over. The request expires by itself a little after that, should the service ever miss taking it back.
     * If asking fails the windows still run and end without a fix; the record says that the request was refused
     * (`refused`, reason `location`, for the entry that asked), so that this does not read as "the GPS found nothing".
     */
    @SuppressLint("MissingPermission")
    private fun requestFixes(eventId: String?) {
        val refused = { container().history.record(SPEED_PROBE_EVENT, Trace(eventId = eventId, reason = "location"), "refused") }
        try {
            val client = fused ?: LocationServices.getFusedLocationProviderClient(this).also { fused = it }
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
                .setMaxUpdateAgeMillis(0)
                .setWaitForAccurateLocation(false)
                .setDurationMillis(SPEED_PROBE_WINDOW_MS + 10_000)
                .build()
            client.requestLocationUpdates(request, callback, Looper.getMainLooper()).addOnFailureListener { refused() }
        } catch (_: Exception) {
            refused()
        }
    }

    private fun stopFixes() {
        fused?.let { client -> runCatching { client.removeLocationUpdates(callback) } }
    }

    /** A window's minute is over: write its record, and end the service when no other window is running. */
    private fun finish(window: ProbeWindow, complete: Boolean) {
        writeRecord(window, complete)
        // No window still running can use a fix from before the earliest of them began.
        val earliest = windows.minOfOrNull { it.startMs }
        if (earliest == null) samples.clear() else samples.removeAll { it.atMs < earliest }
        if (windows.isEmpty()) {
            stopFixes()
            // False when another start is already on its way here: the service then stays up for that window.
            stopSelfResult(latestStart)
        }
    }

    /**
     * Takes the window off the list and writes what the GPS gave in it: numbers only, no positions.
     * `complete`: the window ran its full minute; otherwise only the part that did run is summed up.
     */
    private fun writeRecord(window: ProbeWindow, complete: Boolean) {
        if (!windows.remove(window)) return
        try {
            val covered = if (complete) SPEED_PROBE_WINDOW_MS
            else (SystemClock.elapsedRealtime() - window.startMs).coerceIn(0L, SPEED_PROBE_WINDOW_MS)
            // The summary counts a fix's time from the window's start and leaves out the fixes from outside the window.
            val summary = summarizeSpeedProbe(samples.map { it.copy(atMs = it.atMs - window.startMs) }, covered)
            container().history.record(SPEED_PROBE_EVENT,
                Trace(eventId = window.eventId, reason = "geofence", motion = summary.describe()),
                speedProbeOutcome(summary, complete))
        } catch (_: Exception) {
            // Summing up must never keep the service from ending or take the app down in onDestroy: the window is
            // closed without its numbers.
            container().history.record(SPEED_PROBE_EVENT, Trace(eventId = window.eventId, reason = "geofence"), "interrupted")
        }
    }

    /** Stopped from outside with windows still running: they are recorded as cut short. Nothing here may suspend. */
    override fun onDestroy() {
        windows.toList().forEach { writeRecord(it, complete = false) }
        samples.clear()
        stopFixes()
        scope.cancel()
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        super.onDestroy()
    }

    /** Silent and low in the list: it says why the GPS is on, nothing the user has to act on. */
    private fun notification(): Notification {
        val channel = NotificationChannel(CHANNEL, "이동 속도 기록 (개발용)", NotificationManager.IMPORTANCE_LOW).apply {
            description = "개발용 빌드에서, 근처에 들어온 직후 이동 속도를 1분 동안 기록하는 동안 잠깐 보여요."
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle("이동 속도 기록 중")
            .setContentText("GPS로 이동 속도를 1분 동안 기록하고 있어요. 곧 끝나요.")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "speed-probe"
        private const val NOTIFICATION_ID = 4244
        private const val EXTRA_EVENT = "event"

        /** More than overlapping windows ever hold at a fix a second; past it the oldest fixes go. */
        private const val MAX_SAMPLES = 1000

        /** Starts a probe for one geofence event, or adds its window to a running one. False when it cannot start; the reason is recorded. */
        fun start(ctx: Context, history: EventHistory, eventId: String?): Boolean {
            // A service started from the background is given positions only with the "all the time" permission, and
            // Android 14 does not let it become a location service without it.
            if (!hasFineLocation(ctx) || !hasBackgroundLocation(ctx)) {
                history.record(SPEED_PROBE_EVENT, Trace(eventId = eventId, reason = "permission"), "refused")
                return false
            }
            // startService, not startForegroundService: with that one the app is taken down when the service cannot
            // come to the foreground and stops. Null: this build's manifest does not have the service.
            val started = try {
                ctx.startService(Intent(ctx, SpeedProbeService::class.java).putExtra(EXTRA_EVENT, eventId)) != null
            } catch (_: Exception) {
                false
            }
            if (!started) history.record(SPEED_PROBE_EVENT, Trace(eventId = eventId, reason = "start"), "refused")
            return started
        }
    }
}

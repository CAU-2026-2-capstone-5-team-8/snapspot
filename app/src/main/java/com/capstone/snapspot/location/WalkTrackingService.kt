package com.capstone.snapspot.location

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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.MainActivity
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.TRACK_INTERVAL_MS
import com.capstone.snapspot.core.TRACK_AUTO_MAX_MS
import com.capstone.snapspot.core.TRACK_MANUAL_MAX_MS
import com.capstone.snapspot.core.TrackSession
import com.capstone.snapspot.core.TrackStatus
import com.capstone.snapspot.core.TrackTarget
import com.capstone.snapspot.core.isBranchMuted
import com.capstone.snapspot.core.trackStatus
import com.capstone.snapspot.core.trackTargets
import com.capstone.snapspot.core.withoutMuted
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.geofence.hasFineLocation
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Walk tracking (core/Tracking.kt): while it runs, a position every few seconds and the step counter, and the alert
 * of each saved place or registered branch the walking user comes inside of.
 *
 * It is a foreground service because that is the only way Android lets an app follow the position with the screen
 * off: in the background the phone looked at it once in ten minutes (README "걸어서 지나가기 전에 알림"). Android
 * shows a notification for as long as it runs, with a button to switch it off. It ends by itself at the session's
 * time limit (core/Tracking.kt [TrackSession.stopReason]).
 */
class WalkTrackingService : Service() {
    // A failure here ends the tracking, never the app: the geofences still alert, late as they are.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
    private val fixes = Channel<Location>(Channel.CONFLATED)
    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var stopped = false

    /** What the notification says right now, and whether the user switched this run on. */
    private var shown: TrackStatus? = null
    private var manualRun = true

    /** The running session and when it began, for the last line of the record. */
    @Volatile private var session: TrackSession? = null
    @Volatile private var startedAt = 0L

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { fixes.trySend(it) }
        }
    }

    private fun container() = (application as SnapSpotApp).container

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * On the same lock as [end], which the loop calls from another thread: a start either sees the tracking ended or
     * finds the loop still running, never half of each (ended between the two checks, it would start over with
     * nothing left to stop it).
     */
    @Synchronized
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = container()
        // Ended and on its way out: a start that still reaches this instance is dropped. Taking it would ask for
        // positions again with nothing left to stop them, since end() runs once. When the tracker does not come up,
        // the geofence worker decides the entry by itself (GeofenceWorker.trackerRunning).
        if (stopped) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            // Also reached from a notification left over from a run that has ended: then there is nothing to record.
            end(c, "user", record = loop != null)
            return START_NOT_STICKY
        }
        if (loop?.isActive == true) return START_NOT_STICKY
        val manual = intent?.getBooleanExtra(EXTRA_MANUAL, true) ?: true
        val limit = if (manual) TRACK_MANUAL_MAX_MS else TRACK_AUTO_MAX_MS
        // Started as a foreground service: the notification has to come first, whatever happens next.
        manualRun = manual
        if (!goForeground() || !hasFineLocation(this) || !requestPositions(c, System.currentTimeMillis() + limit)) {
            c.history.record(EVENT_START, Trace(reason = if (manual) "manual" else "auto"), "refused")
            end(c, "refused", record = false)
            return START_NOT_STICKY
        }
        keepAwake(limit)
        loop = scope.launch { run(c, manual) }
        return START_NOT_STICKY
    }

    private fun goForeground(): Boolean = try {
        val first = trackStatus(located = false, nextName = null, nextM = null, motion = null, manual = manualRun)
        shown = first
        val n = notification(first)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(NOTIFICATION_ID, n)
        true
    } catch (_: Exception) {
        false
    }

    @SuppressLint("MissingPermission")
    private fun requestPositions(c: AppContainer, until: Long): Boolean = try {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, TRACK_INTERVAL_MS)
            .setMinUpdateIntervalMillis(TRACK_INTERVAL_MS)
            .setWaitForAccurateLocation(false)
            .build()
        // The request can still fail after this returns (the task reports it): then there is nothing to track with,
        // and the session must not sit there showing "켜짐" and holding the processor awake. So the tracking counts as
        // on only once the request is accepted: the geofence worker hands its entries over when it sees that
        // (GeofenceWorker.trackerRunning), and after a failure they have to stay with the worker.
        LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(request, callback, Looper.getMainLooper())
            .addOnSuccessListener { up(c, until) }
            .addOnFailureListener { end(container(), "location_failed") }
        true
    } catch (_: Exception) {
        false
    }

    /** The positions are coming: the tracking is on, unless it has been ended meanwhile. */
    @Synchronized
    private fun up(c: AppContainer, until: Long) {
        if (!stopped) c.walkTrackingUntil.value = until
    }

    /** With the screen off the processor would sleep between positions; the step counter is read with each one. */
    private fun keepAwake(limitMs: Long) {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "snapspot:walk-tracking")
            .also { it.setReferenceCounted(false); wakeLock = it }
        runCatching { lock.acquire(limitMs + 60_000) }
    }

    private suspend fun run(c: AppContainer, manual: Boolean) {
        startedAt = System.currentTimeMillis()
        // The setting is read at every position, so switching it takes effect in a session that is already running.
        val session = TrackSession(startedAt, manual) { c.settings.state.value.alertWhileRiding }.also { this.session = it }
        val track = WalkTrack(session, c.alerts, c.history)
        var reason = "failed"
        try {
            c.repo.reload()
            c.history.record(EVENT_START, Trace(reason = if (manual) "manual" else "auto"), "started")
            while (true) {
                // Without a position for a while (indoors, the GPS still searching) the time limits are looked at anyway.
                val loc = withTimeoutOrNull(4 * TRACK_INTERVAL_MS) { fixes.receive() }
                if (loc != null) {
                    val steps = c.steps.read()
                    val now = System.currentTimeMillis()
                    val tick = track.onFix(loc.toFix(), steps?.count, steps?.countingSinceMs, currentTrackTargets(c, now), now)
                    show(trackStatus(tick.located, tick.next?.let { nameOf(c, it.id) }, tick.nextM, tick.motion, manual))
                } else {
                    show(trackStatus(located = false, nextName = null, nextM = null, motion = null, manual = manual))
                }
                val ended = session.stopReason(System.currentTimeMillis())
                if (ended != null) {
                    reason = ended
                    break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Recorded as "failed" below.
        }
        end(c, reason)
    }

    /** The name a target goes by: the saved place's, or the branch's. */
    private fun nameOf(c: AppContainer, id: String): String? =
        c.repo.places.value.firstOrNull { it.id == id }?.name ?: c.repo.window.value?.branches?.get(id)?.name

    /** Puts `status` on the notification that stays up, when it says something new. Not after the tracking has ended. */
    @Synchronized
    private fun show(status: TrackStatus) {
        if (stopped || status == shown) return
        shown = status
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(status)) }
    }

    /** Ends the tracking once, whoever asks: the session's own limit, the notification's button, or a failure. */
    @Synchronized
    private fun end(c: AppContainer, reason: String, record: Boolean = true) {
        if (stopped) return
        stopped = true
        if (record) {
            // How many positions it took (and how many carried a speed of their own) and for how long, whoever ended it.
            val ran = session?.let { "fixes=${it.fixes};speed=${it.fixesWithSpeed};sec=${(System.currentTimeMillis() - startedAt) / 1000}" }
            c.history.record(EVENT_STOP, Trace(motion = ran), reason)
        }
        c.walkTrackingUntil.value = null
        runCatching { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(callback) }
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        // No stopForeground first: Android removes the notification when it takes the service down. Leaving the
        // foreground before stopSelf() opened a gap in which a new startForegroundService was owed a startForeground,
        // and stopSelf() then had Android kill the app ("Bringing down service while still waiting for start
        // foreground" in ActiveServices).
        stopSelf()
        // Last: when the loop itself ends the tracking, everything above has run before it is cancelled.
        loop?.cancel()
    }

    override fun onDestroy() {
        // Stopped from outside (the switch, or Android): the same clean-up, recorded once.
        end(container(), "destroyed")
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Silent and low in the list. Android wants it there for as long as the position is followed, so it says how far
     * the next saved place is (core/Tracking.kt [trackStatus]) and how to stop. Kept off the lock screen, where the
     * alerts themselves belong.
     */
    private fun notification(status: TrackStatus): Notification {
        val channel = NotificationChannel(CHANNEL, "걷기 모드", NotificationManager.IMPORTANCE_LOW).apply {
            description = "걷는 동안 저장한 곳에 가까워지는지 확인하는 동안 보여요."
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, WalkTrackingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle(status.title)
            .setContentText(status.text)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOngoing(true)
            // The distance changes every few seconds: no sound, no time stamp jumping about.
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(0, "끄기", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val EVENT_START = "track_start"
        private const val EVENT_STOP = "track_stop"
        private const val CHANNEL = "walk-tracking"
        private const val NOTIFICATION_ID = 4244
        private const val ACTION_STOP = "com.capstone.snapspot.WALK_TRACKING_STOP"
        private const val EXTRA_MANUAL = "manual"

        /**
         * Starts the tracking, or leaves a running one as it is. `manual`: the user switched it on (the longer time
         * limit, and only that ends it); otherwise a geofence event woke it (core/Tracking.kt wakesTracker) and it
         * ends by itself when nothing is near or nobody walks. False when it cannot start: no precise location
         * permission, or Android does not allow a foreground service right now.
         */
        fun start(ctx: Context, history: EventHistory, manual: Boolean): Boolean {
            if (!hasFineLocation(ctx)) return false
            return try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, WalkTrackingService::class.java).putExtra(EXTRA_MANUAL, manual))
                true
            } catch (_: Exception) {
                history.record(EVENT_START, Trace(reason = if (manual) "manual" else "auto"), "refused")
                false
            }
        }

        /** Switches a running tracking off, as the notification's button does. */
        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, WalkTrackingService::class.java).setAction(ACTION_STOP)) }
        }
    }
}

/**
 * What the tracker watches right now: read again at every position, so a place saved or muted on the way counts at
 * once. Also asked by the geofence receiver, to see whether waking the tracker is worth it.
 */
internal fun currentTrackTargets(c: AppContainer, now: Long): List<TrackTarget> {
    val s = c.settings.state.value
    val branches = c.repo.window.value?.branches.orEmpty()
        .filterNot { (id, _) -> isBranchMuted(id, s.mutedBrandKeys, s.mutedBranchIds) }
        .mapValues { Coords(it.value.latitude, it.value.longitude) }
    return trackTargets(withoutMuted(c.repo.places.value, s.mutedPlaceIds), branches, c.repo.coupons.value, now)
}

private fun Location.toFix() = Fix(
    Coords(latitude, longitude), takeIf { it.hasSpeed() }?.speed, time, elapsedRealtimeNanos / 1_000_000,
    takeIf { it.hasAccuracy() }?.accuracy,
)

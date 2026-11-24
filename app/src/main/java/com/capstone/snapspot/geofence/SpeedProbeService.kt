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
import com.capstone.snapspot.core.motion.SHADOW_STEP_CHECK_EVENT
import com.capstone.snapspot.core.motion.SHADOW_STEP_INTERRUPTED
import com.capstone.snapspot.core.motion.SHADOW_STEP_PASS_MAX_MS
import com.capstone.snapspot.core.motion.SHADOW_STEP_WAIT_MAX_MS
import com.capstone.snapspot.core.motion.nextStepCheckAt
import com.capstone.snapspot.core.motion.shadowStepCheck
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
 * While every variant's decision is recorded side by side (core/motion/Shadow.kt), a window counts steps as well: the
 * step counter is read when the window begins and again when it ends, and one more line (`shadow_step_check`) says how
 * many steps lay in between. It reads a step counter of its own (`shadowSteps`), not the one the decisions read:
 * reading that one here would keep it switched on for longer, and a later recheck would then trust a low step count
 * it does not trust now. That line, too, is a record and decides nothing.
 *
 * With that record on, it also does the first step check of the shadow holds (core/motion/ShadowHolds.kt,
 * geofence/ShadowRecheckWorker.kt): what [StepCheckService] does for a real hold a minute after a slow arrival. A
 * shadow hold's minute runs from when the entry was decided, up to ten seconds after the entry itself, so the check is
 * not due yet when the window ends: the service waits for it and then runs it, off the main thread. For that it stays
 * up after its last window: for at most 20 seconds of waiting and 65 seconds of checking (a few seconds as a rule,
 * the time a position takes), with the notification showing and the processor awake, but with the GPS stream off. A
 * check that is further away, or does not get done in that time, is left to the shadow recheck worker. No alert comes
 * of it either way.
 *
 * Started by the geofence receiver, in the moment Android lets a background app start a foreground service. It is a
 * service of the location type because an app in the background is given a position only a few times an hour. Every
 * entry gets its own minute (a window); windows that overlap share one stream of fixes, and the service ends with the
 * last window (after that window's second step reading and the shadow step check, when steps are counted). Android
 * sets no time limit on a location service, so three things make sure the GPS goes off: the location request expires
 * by itself, the wake lock runs out by itself, and onDestroy lets go of both. Android shows a notification for as
 * long as it runs.
 *
 * Declared in the debug manifest only (app/src/debug/AndroidManifest.xml): a release build cannot start it.
 */
class SpeedProbeService : Service() {
    // Windows and samples are touched on the main thread only: the starts, the timers, the step readings and the
    // location callback all run there. A probe that fails loses a record, and the decision that waits for its speed
    // goes without one: nothing else. It must never take the app down.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, _ -> })

    /**
     * One entry's minute. `startMs` is `elapsedRealtime`, the clock a fix's own time is on as well; `startWallMs` is
     * the same moment on the wall clock, the one step readings are timed on.
     *
     * `shadow`: this window records a step check (the switch, read once when the window begins). `firstSteps` and
     * `firstStepsAt`: the step counter as the window began and when that reading came back; null until it has, and for
     * good when it could not be read. `stepLineWritten`: the window has its `shadow_step_check` line and gets no second one.
     */
    private class ProbeWindow(val eventId: String?, val startMs: Long, val startWallMs: Long, val shadow: Boolean) {
        var firstSteps: Long? = null
        var firstStepsAt: Long? = null
        var stepLineWritten = false
    }

    private val windows = mutableListOf<ProbeWindow>()

    /**
     * Windows whose minute is over and whose second step reading is still out. They are off [windows] already, but
     * the service must not end before the last of them is back.
     */
    private val stepChecks = mutableListOf<ProbeWindow>()

    /**
     * Windows that are waiting for the shadow holds' first step check, or running it ([shadowStepChecks]). They are
     * off both lists above by then, and the service must not end before the last of them is done.
     */
    private val shadowWaits = mutableListOf<ProbeWindow>()

    /** Set in onDestroy: a coroutine that is cancelled there must not ask the service to stop on its way out. */
    private var destroyed = false

    /** When the wake lock runs out by itself (`elapsedRealtime`), as last asked for: it is only ever made longer. */
    private var awakeUntil = 0L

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

    /** Whether a window that begins now records a step check. A switch that cannot be read counts as off. */
    private fun shadowOn(): Boolean = try {
        container().shadowOn()
    } catch (_: Exception) {
        false
    }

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
            // A step reading that is still out, or a shadow step check, ends the service itself when it is done.
            if (windows.isEmpty() && stepChecks.isEmpty() && shadowWaits.isEmpty()) stopSelf()
            return START_NOT_STICKY
        }
        keepAwake(SPEED_PROBE_WINDOW_MS + 15_000)
        c.history.record(SPEED_PROBE_EVENT, Trace(eventId = eventId, reason = "geofence"), "started")
        val window = ProbeWindow(eventId, SystemClock.elapsedRealtime(), System.currentTimeMillis(), shadow = shadowOn())
        windows += window
        requestFixes(eventId)
        scope.launch {
            delay(SPEED_PROBE_WINDOW_MS)
            finish(window)
        }
        // A coroutine of its own, started after the timer: the window's length and the time of its record stay as they were.
        if (window.shadow) scope.launch { readFirstSteps(window) }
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
     * and then runs out by itself; and once more for a shadow step check that has to be waited for.
     *
     * Taking it again sets a new time for it to run out, which may be sooner than the one before. So it is taken
     * again only when that makes it last longer: a new window must not cut short what a step check still needs, nor
     * a step check what a newer window needs.
     */
    private fun keepAwake(forMs: Long) {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "snapspot:speed-probe")
            .also { it.setReferenceCounted(false); wakeLock = it }
        val until = SystemClock.elapsedRealtime() + forMs
        if (lock.isHeld && until <= awakeUntil) return
        runCatching {
            lock.acquire(forMs)
            awakeUntil = until
        }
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

    /**
     * The step counter as a window begins. The time is taken after the reading has come back, not before: the reading
     * itself may be what switches the counter on, and against a time from before that every low count would read as
     * `unknown` (counter not on for the whole minute). A reading that fails leaves the window without one.
     */
    private suspend fun readFirstSteps(window: ProbeWindow) {
        val reading = try {
            container().shadowSteps.read()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (reading == null) return
        window.firstSteps = reading.count
        window.firstStepsAt = System.currentTimeMillis()
    }

    /**
     * A window's minute is over: write its record and let go of the GPS when no other window is running, as before.
     * Then, for a window that counts steps, read them once more and write that line, and after it do the shadow
     * holds' first step check; and end the service when nothing is left to wait for.
     */
    private suspend fun finish(window: ProbeWindow) {
        try {
            writeRecord(window, complete = true)
            // No window still running can use a fix from before the earliest of them began.
            val earliest = windows.minOfOrNull { it.startMs }
            if (earliest == null) samples.clear() else samples.removeAll { it.atMs < earliest }
            // Before the steps are read: the GPS does not stay on for that.
            if (windows.isEmpty()) stopFixes()
            if (window.shadow) {
                recordStepCheck(window)
                // Nothing suspends between the two: the window goes from one waiting list straight onto the other.
                shadowStepChecks(window)
            }
        } finally {
            // Here, so that a step reading or a step check that throws cannot leave the service and its notification
            // up for good.
            if (!destroyed) endIfIdle()
        }
    }

    /**
     * Ends the service when no window is running, no step reading is out and no shadow step check is waited for.
     * Looked at only now, after those: meanwhile another window may have begun, or another one's minute may have ended.
     */
    private fun endIfIdle() {
        if (windows.isNotEmpty() || stepChecks.isNotEmpty() || shadowWaits.isNotEmpty()) return
        // False when another start is already on its way here: the service then stays up for that window.
        stopSelfResult(latestStart)
    }

    /**
     * The first step check of the shadow holds (geofence/ShadowRecheckWorker.kt, [shadowStepPass]), at the time it is
     * due. That is a minute after the entry was decided, which is some seconds after this window began, so it is
     * waited for here: when the earliest one falls within [SHADOW_STEP_WAIT_MAX_MS] of now. One that is further away
     * (or none at all: no variant held this entry for a step check) is left to the shadow recheck worker.
     *
     * Holds of entries that overlap have checks a few seconds apart, so after a check the next one is waited for as
     * well, three checks at most. A check has to begin within [SHADOW_STEP_WAIT_MAX_MS] of when this began, and one
     * that takes longer than [SHADOW_STEP_PASS_MAX_MS] is given up (the worker then does it, late): so all of this is
     * over within those two together, whatever happens. The check runs off the main thread, since it may wait for a
     * position.
     *
     * The window is on [shadowWaits] from before the first suspension to the end, so the service stays up; whatever
     * happens in between, it comes off again, and the caller then ends the service when nothing else is waiting.
     */
    private suspend fun shadowStepChecks(window: ProbeWindow) {
        shadowWaits += window
        try {
            val c = container()
            val waitUntil = SystemClock.elapsedRealtime() + SHADOW_STEP_WAIT_MAX_MS
            repeat(SHADOW_STEP_ROUNDS) {
                val due = c.shadowHolds.read().nextStepCheckAt() ?: return
                val wait = (due - System.currentTimeMillis()).coerceAtLeast(0)
                if (SystemClock.elapsedRealtime() + wait > waitUntil) return
                // The processor has to stay awake through the wait and the check, past what the window itself asked for.
                keepAwake(wait + SHADOW_STEP_PASS_MAX_MS + 5_000)
                delay(wait)
                val done = withContext(Dispatchers.Default) {
                    withTimeoutOrNull(SHADOW_STEP_PASS_MAX_MS) { shadowStepPass(applicationContext, c) }
                }
                // Not done (nothing was due after all, the lock was busy, it failed or took too long): the worker has it.
                if (destroyed || done != true) return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only a record is lost; the shadow recheck worker still looks at what is held.
        } finally {
            shadowWaits -= window
        }
    }

    /**
     * Reads the step counter a second time, a minute after the first, and writes the `shadow_step_check` line the two
     * readings make (core/motion/Shadow.kt). Without a first reading (it failed, or is not back yet) or a second one
     * the line says `unknown`. Takes two seconds at most; the wake lock outlasts the window by more than that.
     */
    private suspend fun recordStepCheck(window: ProbeWindow) {
        stepChecks += window
        try {
            val first = window.firstSteps
            val firstAt = window.firstStepsAt ?: window.startWallMs
            val second = try {
                container().shadowSteps.read()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val check = shadowStepCheck(first, firstAt, second?.count, second?.countingSinceMs, System.currentTimeMillis())
            if (window.stepLineWritten) return
            window.stepLineWritten = true
            // A new trace, not a copy of another: numbers only, no position.
            container().history.record(SHADOW_STEP_CHECK_EVENT,
                Trace(eventId = window.eventId, reason = "geofence", motion = check.motion), check.outcome)
        } finally {
            stepChecks -= window
        }
    }

    /** The service is stopped before this window's steps were read a second time: its line says so, once. */
    private fun recordStepInterrupted(window: ProbeWindow) {
        if (window.stepLineWritten) return
        window.stepLineWritten = true
        try {
            container().history.record(SHADOW_STEP_CHECK_EVENT,
                Trace(eventId = window.eventId, reason = "geofence"), SHADOW_STEP_INTERRUPTED)
        } catch (_: Exception) {
            // A line that cannot be written must not keep onDestroy from letting go of the GPS and the wake lock.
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

    /**
     * Stopped from outside with windows still running: they are recorded as cut short. Their step checks as well, and
     * those of windows whose second step reading is still out: one `interrupted` line each. No steps are read here,
     * because nothing here may suspend.
     */
    override fun onDestroy() {
        destroyed = true
        val unchecked = windows.filter { it.shadow } + stepChecks
        windows.toList().forEach { writeRecord(it, complete = false) }
        unchecked.forEach { recordStepInterrupted(it) }
        stepChecks.clear()
        // A shadow step check that was waited for is left to the shadow recheck worker: nothing is recorded for it here.
        shadowWaits.clear()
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

        /** How many shadow step checks one window waits for and runs, at most. */
        private const val SHADOW_STEP_ROUNDS = 3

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

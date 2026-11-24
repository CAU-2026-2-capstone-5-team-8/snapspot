package com.capstone.snapspot.geofence

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.ExistingWorkPolicy
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.MainActivity
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import com.capstone.snapspot.core.StepProbe
import com.capstone.snapspot.core.nextRecheckDelayMs
import com.capstone.snapspot.core.stepProbe
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Keeps the app awake between a slow arrival and its step check a minute later.
 *
 * That check used to be left to WorkManager with a one-minute delay. With the screen off Android ran it minutes
 * late, and an app that is not in use gets no sensor events meanwhile, so the step counter stood still and the late
 * check had nothing to go on. Android's answer for reading a sensor in the background is a foreground service
 * (Android 9 behavior changes): while it runs the app counts as in use, the counter keeps counting, and the app
 * times the minute itself.
 *
 * Started by the geofence worker; Android lets an app start a foreground service from the background when it has
 * just received a geofence event. It stays up until the first step checks that are waiting are done (a minute, a
 * little longer when holds overlap) and then leaves what is still held to [RecheckWorker]. Android shows a
 * notification for as long as it runs.
 */
class StepCheckService : Service() {
    // A check that fails only makes an alert later (the worker still looks); it must never take the app down.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
    private var checks: Job? = null
    private var probe: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var foreground = false
    @Volatile private var latestStart = 0
    @Volatile private var timedOut = false

    /** `elapsedRealtime` past which no further check is waited for: Android gives a short service about three minutes. */
    @Volatile private var deadline = 0L

    private fun container() = (application as SnapSpotApp).container

    override fun onBind(intent: Intent?): IBinder? = null

    /** Every start (a new hold, or the debug screen's test) gives the service its full time again. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = container()
        latestStart = startId
        val probing = intent?.getBooleanExtra(EXTRA_PROBE, false) == true
        if (goForeground()) {
            if (!foreground) c.history.record(EVENT, Trace(eventId = intent?.getStringExtra(EXTRA_EVENT), reason = if (probing) "probe" else "hold"), "started")
            foreground = true
            deadline = SystemClock.elapsedRealtime() + MAX_RUN_MS
            keepAwake()
        } else if (!foreground) {
            // Android does not let it come to the foreground now: the scheduled recheck does the check, as before.
            c.history.record(EVENT, Trace(eventId = intent?.getStringExtra(EXTRA_EVENT), reason = "foreground"), "refused")
            if (probing) c.stepServiceProbe.value = StepProbe("refused")
            stopSelf()
            return START_NOT_STICKY
        }
        if (probing && probe?.isActive != true) probe = scope.launch { runProbe(c) }
        if (checks?.isActive != true) checks = scope.launch { run(c) }
        return START_NOT_STICKY
    }

    private fun goForeground(): Boolean = try {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        else startForeground(NOTIFICATION_ID, n)
        true
    } catch (_: Exception) {
        false
    }

    /** The processor must not sleep through the minute: with the screen off it would, service or not. */
    private fun keepAwake() {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "snapspot:step-check")
            .also { it.setReferenceCounted(false); wakeLock = it }
        runCatching { lock.acquire(MAX_RUN_MS + 10_000) }
    }

    private suspend fun run(c: AppContainer) {
        var failed = false
        while (!failed) {
            currentCoroutineContext().ensureActive()
            val seen = latestStart
            try {
                firstChecks(c)
                probe?.join()
                // What is still held goes back to the worker: in three minutes, or sooner for a first check left over here.
                nextRecheckDelayMs(c.pending.all(), System.currentTimeMillis())
                    ?.let { RecheckWorker.schedule(this, ExistingWorkPolicy.KEEP, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
            // No start since this round began: done. Otherwise a hold came in while the round was ending: go round again.
            if (!failed && stopSelfResult(seen)) break
        }
        // Once the service is told to stop, onDestroy may cancel this scope at any moment: nothing below may suspend.
        if (!timedOut) c.history.record(EVENT, Trace(reason = "end"), if (failed) "failed" else "finished")
        if (failed) {
            // Whatever went wrong here, the worker still looks at what is held.
            runCatching { RecheckWorker.schedule(this, ExistingWorkPolicy.KEEP, 0) }
            stopSelf()
        }
    }

    /** Waits for each first step check that is still waiting and runs it, as long as it fits before the deadline. */
    private suspend fun firstChecks(c: AppContainer) {
        var overdue = 0
        while (true) {
            val due = c.pending.all().mapNotNull { it.stepCheckAt }.minOrNull() ?: return
            val wait = (due - System.currentTimeMillis()).coerceAtLeast(0)
            // It would run past what a short service may: the worker takes it (late, as before the service existed).
            if (SystemClock.elapsedRealtime() + wait + CHECK_BUDGET_MS > deadline) return
            // A check clears what was due. Finding something overdue again and again means it does not: give it back.
            if (wait > 0) overdue = 0 else if (++overdue > 3) return
            delay(wait)
            recheckHeld(this, c, Trace(reason = "vehicle_recheck", workerId = WORKER_ID))
        }
    }

    /**
     * The debug screen's test, without a geofence: do the step counter and the clock keep going for a minute while the
     * app is not on screen? The result goes to the screen and into the diagnostic record (`step_probe`, reason `service`).
     */
    private suspend fun runProbe(c: AppContainer) {
        c.stepServiceProbe.value = StepProbe("running")
        try {
            val first = c.steps.read()
            val firstAt = System.currentTimeMillis()
            delay(STEP_CHECK_DELAY_MS)
            val second = c.steps.read()
            val now = System.currentTimeMillis()
            val r = stepProbe(first?.count, firstAt, second?.count, second?.countingSinceMs, now).copy(windowMs = now - firstAt)
            val motion = (if (r.steps == null) "" else "counted=${r.steps};") + "window=${(now - firstAt) / 1000}s" +
                (r.countingMs?.let { ";counting=${it / 1000}s" } ?: "")
            c.history.record("step_probe", Trace(reason = "service", motion = motion), r.outcome)
            c.stepServiceProbe.value = r
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            c.stepServiceProbe.value = StepProbe("unreadable")
        }
    }

    /** Android's time for a short service ran out before the service ended by itself: stop at once (staying is an ANR). */
    override fun onTimeout(startId: Int) {
        val c = container()
        timedOut = true
        c.history.record(EVENT, Trace(reason = "end"), "timeout")
        if (probe?.isActive == true) c.stepServiceProbe.value = StepProbe("interrupted")
        scope.coroutineContext.cancelChildren()
        runCatching { RecheckWorker.schedule(this, ExistingWorkPolicy.KEEP, 0) }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        super.onDestroy()
    }

    /** Silent and low in the list: it says why the app is awake, nothing the user has to act on. */
    private fun notification(): Notification {
        val channel = NotificationChannel(CHANNEL, "이동 방식 확인", NotificationManager.IMPORTANCE_LOW).apply {
            description = "근처 알림을 보내기 전에, 걷는 중인지 확인하는 동안 잠깐 보여요."
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle("근처 알림 확인 중")
            .setContentText("걷는 중인지 확인하고 있어요. 곧 끝나요.")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val EVENT = "step_service"
        private const val CHANNEL = "step-check"
        private const val NOTIFICATION_ID = 4243
        private const val EXTRA_PROBE = "probe"
        private const val EXTRA_EVENT = "event"

        /** What the service's rechecks carry as their worker id in the diagnostic record. */
        const val WORKER_ID = "step-service"

        /** Under the "about 3 minutes" Android gives a short service, so the service always ends by itself. */
        private const val MAX_RUN_MS = 170_000L

        /** What one check may take after its minute is over: the motion reading and, at worst, two tries for a position. */
        private const val CHECK_BUDGET_MS = 65_000L

        /**
         * Starts the service, or gives a running one its full time again. False when Android does not allow it right
         * now; the scheduled recheck then does the check, late or not, as before the service existed.
         * `eventId`: the geofence event behind the hold, for the diagnostic record. `probe`: the debug screen's test.
         */
        fun start(ctx: Context, history: EventHistory, eventId: String? = null, probe: Boolean = false): Boolean = try {
            ctx.startService(Intent(ctx, StepCheckService::class.java).putExtra(EXTRA_PROBE, probe).putExtra(EXTRA_EVENT, eventId)) != null
        } catch (_: Exception) {
            history.record(EVENT, Trace(eventId = eventId, reason = "start"), "refused")
            false
        }
    }
}

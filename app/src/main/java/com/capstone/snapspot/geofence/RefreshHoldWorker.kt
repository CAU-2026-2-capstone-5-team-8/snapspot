package com.capstone.snapspot.geofence

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.CheckStep
import com.capstone.snapspot.core.ExitStep
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PendingReplan
import com.capstone.snapspot.core.REFRESH_HOLD_CHECK_MS
import com.capstone.snapspot.core.REFRESH_RADIUS_M
import com.capstone.snapspot.core.RefreshHold
import com.capstone.snapspot.core.ReplanRetry
import com.capstone.snapspot.core.decideAtExit
import com.capstone.snapspot.core.decideCheck
import com.capstone.snapspot.core.describeHold
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.holdOver
import com.capstone.snapspot.core.moveSpeed
import com.capstone.snapspot.core.replanCenter
import com.capstone.snapspot.core.replanGivesUp
import com.capstone.snapspot.core.replanRetry
import com.capstone.snapspot.core.replanSuperseded
import com.capstone.snapspot.core.spanMs
import com.capstone.snapspot.core.spanSincePlan
import com.capstone.snapspot.core.speedSincePlan
import com.capstone.snapspot.core.toFix
import com.capstone.snapspot.core.toHoldFix
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.currentFix
import com.capstone.snapspot.location.evidence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/** What a refresh-region exit (or a hold's check) came to, for the worker's result and its trace. */
data class RefreshResult(val outcome: WorkOutcome, val failureReason: String?, val attemptId: String?)

/** Nothing re-planned: held, kept, or nothing to do. */
private val NOTHING_PLANNED = RefreshResult(WorkOutcome.SUCCESS, null, null)

/**
 * The last registration finished. Otherwise it failed or was cut off: the window was saved before the OS calls, so it
 * looks re-planned, but the OS may hold no geofences at all (not even the refresh region). Only a re-plan puts them
 * back, so nothing is held then, however fast the user moves.
 */
private fun registered(c: AppContainer) = c.registration.state.value.latest?.confirmed == true

/**
 * How long a check waits while the network is blocked for the app, and how often it looks. Short: a block that lasts
 * longer is Doze's, which waiting does not lift; the re-plan is then handed to a job that needs the network
 * ([RefreshHoldWorker.scheduleReplan]).
 */
private const val NETWORK_WAIT_MS = 20_000L
private const val NETWORK_POLL_MS = 200L
private const val NETWORK_TIMEOUT = "network_timeout"

/** What [awaitNetwork] came to (the `refresh_hold` record's outcome) and how long it waited. */
private class NetworkWait(val outcome: String, val waitedMs: Long)

/**
 * Waits while the network is blocked for this app, at most [NETWORK_WAIT_MS]. Android 15 blocks the network for an app
 * in the background and lets it through once the system job behind this work starts. When the app's process is still
 * alive, WorkManager starts the check in the process first, and a Kakao search made then fails at once. Seen on the
 * emulator: the system job started 0.07 s, 10.2 s and 31.7 s after the check, and the network opened with it. Doze
 * blocks it too (Android 14 as well, seen on the phone 12-05), until its next maintenance window, up to 15 minutes.
 * `activeNetwork` is null while the network is blocked for this app, and `activeNetworkInfo` then says BLOCKED; with no
 * network at all (offline) there is nothing to wait for, and the re-plan goes ahead without branches, as a leaving
 * event's always has. The state is read before the network, so that a network opening between the two reads is taken
 * as ready, not as offline.
 */
@Suppress("DEPRECATION") // activeNetworkInfo: tells "blocked for this app" from "no network" without a callback
private suspend fun awaitNetwork(ctx: Context): NetworkWait {
    val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return NetworkWait("network_ready", 0L)
    val start = SystemClock.elapsedRealtime()
    while (true) {
        val waited = SystemClock.elapsedRealtime() - start
        val blocked = cm.activeNetworkInfo?.detailedState == android.net.NetworkInfo.DetailedState.BLOCKED
        if (cm.activeNetwork != null) return NetworkWait("network_ready", waited)
        if (!blocked) return NetworkWait("network_offline", waited)
        if (waited >= NETWORK_WAIT_MS) return NetworkWait(NETWORK_TIMEOUT, waited)
        delay(NETWORK_POLL_MS)
    }
}

/**
 * Leaving the refresh region at `fix`: re-plan as before, or, when the average speed since the last re-plan says
 * vehicle, hold the re-plan (no Kakao search) and look again in a minute ([RefreshHoldWorker]). Alerts are not touched:
 * only when the window is re-planned changes.
 */
suspend fun refreshOrHold(ctx: Context, c: AppContainer, fix: Fix, trace: Trace, runAttempt: Int): RefreshResult =
    c.refreshHold.exclusive {
        // When it holds, REPLACE: a check still waiting for the lock is cancelled and the next one is a minute from now.
        // A check that had the lock has finished deciding by then, so no re-plan is cut off.
        exitRule(ctx, c, fix, trace, runAttempt, "refresh_exit", ExistingWorkPolicy.REPLACE, keepOnRetry = null, fromCheck = false)
    }

/**
 * Rule 1 against the current window, inside [com.capstone.snapspot.data.RefreshHoldStore.exclusive]. `policy`: REPLACE
 * from a leaving event, APPEND_OR_REPLACE from the check itself (REPLACE would cancel the running check).
 * `keepOnRetry`: the hold to keep when the re-plan fails and will be retried, see [replan]. `fromCheck`: see [replan].
 */
private suspend fun exitRule(
    ctx: Context, c: AppContainer, fix: Fix, trace: Trace, runAttempt: Int, reason: String,
    policy: ExistingWorkPolicy, keepOnRetry: RefreshHold?, fromCheck: Boolean,
): RefreshResult {
    val window = c.repo.window.value
    val here = fix.toHoldFix()
    // A registration that did not finish (a retry of a failed re-plan, say) is re-planned as before: unknown speed.
    val speed = window?.takeIf { registered(c) }?.let { speedSincePlan(it.here, it.at, here) }
    if (window == null || decideAtExit(speed) == ExitStep.REFRESH) return replan(ctx, c, fix, trace, reason, runAttempt, keepOnRetry, fromCheck)
    val now = System.currentTimeMillis()
    // The same plan held again (a repeated exit event, a rerun after the process died): the hour still runs from the first.
    val startedAt = c.refreshHold.get()?.takeIf { it.planAt == window.at }?.startedAt ?: now
    // Scheduled before saving: if the process dies in between, WorkManager runs the leaving event again.
    RefreshHoldWorker.schedule(ctx, policy)
    c.refreshHold.set(RefreshHold(startedAt, window.at, here))
    c.history.record("refresh_hold", trace.copy(location = fix.evidence(),
        motion = describeHold(speed, spanSincePlan(window.at, here), now - startedAt)), "held")
    return NOTHING_PLANNED
}

/**
 * Re-plans around `fix` exactly as a refresh-region exit always has. The hold is cleared after it, except when the
 * failure will be retried and the check owns the hold (`keepOnRetry`): then it stays, so that the retried check runs
 * and, finding the registration unfinished ([registered]), re-plans again. `fromCheck`: the timed check, which no
 * broadcast woke, first waits for the network ([awaitNetwork]); a leaving event re-plans at once, as it always has.
 * A check that still finds the network blocked does not re-plan without it: it keeps the hold with the re-plan to do
 * ([PendingReplan]) and hands it to a job that needs the network.
 */
private suspend fun replan(
    ctx: Context, c: AppContainer, fix: Fix, trace: Trace, reason: String, runAttempt: Int, keepOnRetry: RefreshHold?,
    fromCheck: Boolean,
): RefreshResult {
    if (fromCheck) {
        val wait = awaitNetwork(ctx)
        c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = "wait=${wait.waitedMs}ms"), wait.outcome)
        if (wait.outcome == NETWORK_TIMEOUT && keepOnRetry != null) {
            val now = System.currentTimeMillis()
            val pending = keepOnRetry.replan
            val since = pending?.since ?: now
            val tries = pending?.let { it.tries + 1 } ?: 0
            if (replanGivesUp(since, now)) {
                // Blocked for longer than Doze blocks: re-plan without the network, as before the wait existed.
                c.history.record("refresh_hold", trace.copy(location = fix.evidence(),
                    motion = "waited=${(now - since) / 1000}s;tries=$tries"), "replan_gave_up")
            } else {
                // planAt: the plan as it stands now, so that the next run can tell whether someone re-planned in between.
                val planAt = c.repo.window.value?.at ?: keepOnRetry.planAt
                // Scheduled before saving, like a hold: if the process dies in between, this check runs again.
                val next = RefreshHoldWorker.scheduleReplan(ctx, replanRetry(tries))
                c.refreshHold.set(keepOnRetry.copy(planAt = planAt, replan = PendingReplan(fix.toHoldFix(), since, tries)))
                c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = "tries=$tries;next=$next"), "replan_waiting")
                return NOTHING_PLANNED
            }
        }
    }
    val result = c.geofenceSync.sync(fix.at, trace.copy(reason = reason, location = fix.evidence()))
    val outcome = registrationWorkOutcome(result.registered, result.retryable, runAttempt)
    if (outcome == WorkOutcome.RETRY && keepOnRetry != null) c.refreshHold.set(keepOnRetry) else c.refreshHold.clear()
    return RefreshResult(outcome, result.error, result.attemptId)
}

/**
 * A minute into a held re-plan: still fast → keep holding; slow or unknown → re-plan here; the last registration did
 * not finish → re-plan here; the app (or a reboot) re-planned meanwhile → drop the hold. Reschedules itself only on
 * success; a failed re-plan is retried by WorkManager. A run after a check that found the network blocked makes that
 * check's re-plan ([finishReplan]) instead.
 */
class RefreshHoldWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        val start = Trace(reason = "refresh_hold", retry = runAttemptCount, workerId = id.toString())
        var trace = start
        c.history.record("worker_start", trace, "refresh_hold")
        try {
            val r = c.refreshHold.exclusive { checkHold(c, start) }
            r.attemptId?.let { trace = trace.copy(attemptId = it) }
            return workResult(c.history, trace, r.outcome, r.failureReason)
        } catch (e: CancellationException) {
            c.history.record("worker_result", trace, "cancelled")
            throw e
        } catch (_: Exception) {
            return workResult(c.history, trace, registrationWorkOutcome(false, true, runAttemptCount), "worker_exception")
        }
    }

    /** Rule 2, in order. Runs inside the hold's lock. */
    private suspend fun checkHold(c: AppContainer, trace: Trace): RefreshResult {
        c.repo.reload()
        val hold = c.refreshHold.get() ?: return NOTHING_PLANNED
        hold.replan?.let { return finishReplan(c, trace, hold, it) }
        val heldMs = System.currentTimeMillis() - hold.startedAt
        if (holdOver(heldMs)) {
            val fix = currentFix(applicationContext, needSpeed = true)
            if (fix == null) {
                // No position to re-plan at: give up the hold rather than look again forever.
                c.refreshHold.clear()
                c.history.record("refresh_hold", trace.copy(motion = describeHold(null, null, heldMs)), "released_no_fix")
                return NOTHING_PLANNED
            }
            c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = describeHold(null, null, heldMs)), "released_max")
            return replan(applicationContext, c, fix, trace, "refresh_hold_end", runAttemptCount, keepOnRetry = hold, fromCheck = true)
        }
        val fix = currentFix(applicationContext, needSpeed = true)
        if (fix == null) {
            c.history.record("refresh_hold", trace.copy(motion = describeHold(null, null, heldMs)), "no_fix")
            schedule(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
            return NOTHING_PLANNED
        }
        val here = fix.toHoldFix()
        if (!registered(c)) {
            // A re-plan failed or was cut off (this check's own, retried now, or anyone else's): put the geofences back
            // here, as a failed refresh always has been retried.
            c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = describeHold(null, null, heldMs)), "unregistered")
            return replan(applicationContext, c, fix, trace, "refresh_hold_end", runAttemptCount, keepOnRetry = hold, fromCheck = true)
        }
        val window = c.repo.window.value
        if (window?.at != hold.planAt) {
            // The app was opened or the phone restarted: someone re-planned already.
            c.refreshHold.clear()
            c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = describeHold(null, null, heldMs)), "replanned")
            // A restart re-plans at the old center (BootReceiver: sync with no position). That plan is far from here
            // and of no use, so it is judged like a leaving event.
            val center = window?.here
            if (center != null && distanceMeters(center, fix.at) <= REFRESH_RADIUS_M) return NOTHING_PLANNED
            return exitRule(applicationContext, c, fix, trace, runAttemptCount, "refresh_hold_end",
                ExistingWorkPolicy.APPEND_OR_REPLACE, keepOnRetry = hold.copy(last = here), fromCheck = true)
        }
        val span = spanMs(hold.last, here)
        val speed = moveSpeed(hold.last, here)
        val seen = trace.copy(location = fix.evidence(), motion = describeHold(speed, span, heldMs))
        return when (decideCheck(speed, span, heldMs)) {
            CheckStep.RECHECK -> {
                c.history.record("refresh_hold", seen, "rechecked")
                schedule(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
                NOTHING_PLANNED
            }
            CheckStep.HOLD -> {
                schedule(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
                c.refreshHold.set(hold.copy(last = here))
                c.history.record("refresh_hold", seen, "kept")
                NOTHING_PLANNED
            }
            CheckStep.REFRESH -> {
                c.history.record("refresh_hold", seen, "released")
                replan(applicationContext, c, fix, trace, "refresh_hold_end", runAttemptCount, keepOnRetry = hold, fromCheck = true)
            }
        }
    }

    /**
     * The re-plan an earlier check decided on but could not make without the network: no speed is judged again. At a
     * new fix when one comes ([replanCenter]); dropped when the app re-planned meanwhile near here. A restart that
     * re-planned at the old center (see [checkHold]) does not count: that window is re-planned here.
     */
    private suspend fun finishReplan(c: AppContainer, trace: Trace, hold: RefreshHold, pending: PendingReplan): RefreshResult {
        val fresh = currentFix(applicationContext)?.toHoldFix()
        val fix = replanCenter(fresh, pending.at).toFix()
        val window = c.repo.window.value
        val centerDistance = window?.here?.let { distanceMeters(it, fix.at) }
        if (replanSuperseded(window?.at, hold.planAt, registered(c), centerDistance)) {
            c.refreshHold.clear()
            c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = "tries=${pending.tries}"), "replanned")
            return NOTHING_PLANNED
        }
        c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = "tries=${pending.tries}"), "replan_retry")
        return replan(applicationContext, c, fix, trace, "refresh_hold_end", runAttemptCount,
            keepOnRetry = hold.copy(planAt = window?.at ?: hold.planAt), fromCheck = true)
    }

    companion object {
        private const val NAME = "refresh_hold"

        /** REPLACE from a leaving event (inside the lock, see [refreshOrHold]); APPEND_OR_REPLACE from the worker itself. */
        fun schedule(ctx: Context, policy: ExistingWorkPolicy) {
            val work = OneTimeWorkRequestBuilder<RefreshHoldWorker>()
                .setInitialDelay(REFRESH_HOLD_CHECK_MS, TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, policy, work)
        }

        /**
         * The next try of a re-plan that found the network blocked, as a job that needs the network. Expedited
         * ([ReplanRetry.EXPEDITED]) only from Android 12: there it is an expedited job, which Android runs in Doze with
         * the network (when the job needs it); before 12 an expedited work runs as a foreground service with a
         * notification, so it is a plain job there and waits for Doze to open the network. Out of expedited time, it
         * runs as a plain job too. APPEND_OR_REPLACE: called from the running worker, which REPLACE would cancel.
         * The worker overrides no `getForegroundInfo`: from Android 12 WorkManager does not ask for one.
         * Returns what was scheduled, for the record: `expedited` or `delayed`.
         */
        fun scheduleReplan(ctx: Context, retry: ReplanRetry): String {
            val builder = OneTimeWorkRequestBuilder<RefreshHoldWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            val expedited = retry == ReplanRetry.EXPEDITED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            if (expedited) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            } else {
                builder.setInitialDelay(REFRESH_HOLD_CHECK_MS, TimeUnit.MILLISECONDS)
            }
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, builder.build())
            return if (expedited) "expedited" else "delayed"
        }
    }
}

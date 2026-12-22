package com.capstone.snapspot.geofence

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.CheckStep
import com.capstone.snapspot.core.ExitStep
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PendingReplan
import com.capstone.snapspot.core.REFRESH_HOLD_CHECK_MS
import com.capstone.snapspot.core.REFRESH_HOLD_REPLAN_WAIT_MAX_MS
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
import com.capstone.snapspot.core.replanWaitLeft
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

/** Battery saver, Samsung's 절전 모드 included: no hold while it is on, see [decideAtExit]. */
private fun powerSaveOn(ctx: Context): Boolean = ctx.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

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
    // A re-plan already decided and waiting for the network ([PendingReplan]): a leaving event, woken by a broadcast,
    // may use the network, so it makes that re-plan here now rather than judge the speed again and drop it.
    if (!fromCheck && c.refreshHold.get()?.replan != null) {
        c.history.record("refresh_hold", trace.copy(location = fix.evidence()), "replan_on_exit")
        return replan(ctx, c, fix, trace, reason, runAttempt, keepOnRetry, fromCheck)
    }
    val window = c.repo.window.value
    val here = fix.toHoldFix()
    // A registration that did not finish (a retry of a failed re-plan, say) is re-planned as before: unknown speed.
    val speed = window?.takeIf { registered(c) }?.let { speedSincePlan(it.here, it.at, here) }
    val powerSave = powerSaveOn(ctx)
    if (window == null || decideAtExit(speed, powerSave) == ExitStep.REFRESH) {
        // Fast enough to hold, but battery saver would stop the minute check: re-plan now, and say why.
        if (window != null && powerSave && decideAtExit(speed) == ExitStep.HOLD) c.history.record("refresh_hold",
            trace.copy(location = fix.evidence(), motion = describeHold(speed, spanSincePlan(window.at, here), null)), "power_save")
        return replan(ctx, c, fix, trace, reason, runAttempt, keepOnRetry, fromCheck)
    }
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
                // The first block also sets the safety net: the network job does not run while there is no network.
                if (pending == null) RefreshHoldWorker.scheduleGiveUp(ctx, REFRESH_HOLD_REPLAN_WAIT_MAX_MS, ExistingWorkPolicy.REPLACE)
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
 * not finish → re-plan here; the app (or a reboot) re-planned meanwhile → drop the hold, or, when that plan's center
 * is more than the refresh radius away (a reboot re-plans at the old center), judge it like a leaving event.
 * Reschedules itself only on success; a failed re-plan is retried by WorkManager. A run after a check that found the
 * network blocked makes that check's re-plan ([finishReplan]) instead. Run by [scheduleGiveUp], it only makes a re-plan
 * that is still waiting for the network once the wait is over ([giveUpWaiting]).
 */
class RefreshHoldWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        val giveUp = inputData.getBoolean(GIVE_UP, false)
        val start = Trace(reason = "refresh_hold", retry = runAttemptCount, workerId = id.toString())
        var trace = start
        c.history.record("worker_start", trace, if (giveUp) "refresh_hold_give_up" else "refresh_hold")
        try {
            val r = c.refreshHold.exclusive { if (giveUp) giveUpWaiting(c, start) else checkHold(c, start) }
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
            // No position now: re-plan where the hold last saw the user. Only clearing the hold would leave the old
            // window in place for good: the user is outside its refresh region, so no leaving event comes again.
            val fresh = currentFix(applicationContext, needSpeed = true)
            val fix = fresh ?: hold.last.toFix()
            c.history.record("refresh_hold", trace.copy(location = fix.evidence(), motion = describeHold(null, null, heldMs)),
                if (fresh == null) "released_no_fix" else "released_max")
            return replan(applicationContext, c, fix, trace, "refresh_hold_end", runAttemptCount, keepOnRetry = hold, fromCheck = true)
        }
        val fix = currentFix(applicationContext, needSpeed = true)
        if (fix == null && powerSaveOn(applicationContext)) {
            // Battery saver might stop the next check (see decideAtExit): re-plan where the hold last saw the user.
            val last = hold.last.toFix()
            c.history.record("refresh_hold", trace.copy(location = last.evidence(), motion = describeHold(null, null, heldMs)), "released_power_save")
            return replan(applicationContext, c, last, trace, "refresh_hold_end", runAttemptCount, keepOnRetry = hold, fromCheck = true)
        }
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
        val powerSave = powerSaveOn(applicationContext)
        return when (decideCheck(speed, span, heldMs, powerSave)) {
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
                // Battery saver alone ends the hold: the next check might not run (see decideAtExit).
                val released = if (powerSave && decideCheck(speed, span, heldMs) != CheckStep.REFRESH) "released_power_save" else "released"
                c.history.record("refresh_hold", seen, released)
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

    /**
     * [scheduleGiveUp]'s run: a re-plan still waiting for the network once [REFRESH_HOLD_REPLAN_WAIT_MAX_MS] is over is
     * made now ([finishReplan]: with the network if it is there, otherwise without it, see [replanGivesUp]). Nothing
     * else: a hold without a waiting re-plan is the minute checks' business.
     */
    private suspend fun giveUpWaiting(c: AppContainer, trace: Trace): RefreshResult {
        c.repo.reload()
        val hold = c.refreshHold.get() ?: return NOTHING_PLANNED
        val pending = hold.replan ?: return NOTHING_PLANNED
        val left = replanWaitLeft(pending.since, System.currentTimeMillis())
        if (left > 0) {
            // The wall clock was set back since the wait began, so by it the wait is not over yet: wait the rest.
            scheduleGiveUp(applicationContext, left, ExistingWorkPolicy.APPEND_OR_REPLACE)
            return NOTHING_PLANNED
        }
        return finishReplan(c, trace, hold, pending)
    }

    companion object {
        private const val NAME = "refresh_hold"
        private const val GIVE_UP_NAME = "refresh_hold_give_up"
        private const val GIVE_UP = "give_up"

        /**
         * The safety net of a re-plan waiting for the network: [replanGivesUp] is judged only when a run happens, and
         * the job that needs the network ([scheduleReplan]) does not run while there is no network at all. This plain
         * job runs once the wait is over, whatever the network, and makes the re-plan if it still waits
         * ([giveUpWaiting]). Its own unique name, so that it neither replaces nor waits behind the minute checks.
         * REPLACE when a new wait starts (inside the hold's lock, where no earlier give-up run can be deciding);
         * APPEND_OR_REPLACE from its own run.
         */
        fun scheduleGiveUp(ctx: Context, delayMs: Long, policy: ExistingWorkPolicy) {
            val work = OneTimeWorkRequestBuilder<RefreshHoldWorker>()
                .setInputData(workDataOf(GIVE_UP to true))
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(GIVE_UP_NAME, policy, work)
        }

        /** REPLACE from a leaving event (inside the lock, see [refreshOrHold]); APPEND_OR_REPLACE from the worker itself. */
        fun schedule(ctx: Context, policy: ExistingWorkPolicy) {
            val work = OneTimeWorkRequestBuilder<RefreshHoldWorker>()
                .setInitialDelay(REFRESH_HOLD_CHECK_MS, TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, policy, work)
        }

        /**
         * The next try of a re-plan that found the network blocked, as a job that needs the network. Expedited
         * ([ReplanRetry.EXPEDITED]) only from Android 12: there it is an expedited job, which Android runs in Doze with
         * the network (when the job needs it; seen on the API 35 emulator 12-08: it started 0.03 s later in light Doze
         * and found the network open; not yet seen on a phone); before 12 an expedited work runs as a foreground service with a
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

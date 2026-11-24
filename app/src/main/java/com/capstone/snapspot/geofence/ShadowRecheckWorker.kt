/**
 * The rechecks of the shadow holds (`core/motion/ShadowHolds.kt`): what every motion variant would have done with an
 * alert it held, to the end.
 *
 * A geofence entry gives every variant that would have held the alert a shadow hold of its own
 * (`GeofenceWorker.holdShadows`). This file looks at those holds again the way the real ones are looked at
 * (`RecheckWorker`, `PendingRecheck`): the worker every three minutes, and [shadowStepPass] for a hold's first step
 * check a minute after it was made (called by `SpeedProbeService`, as `StepCheckService` does it for real holds).
 * Every variant is judged by its own rules on the same reading and the same position, and the record gets a line for
 * each look and for each end (`shadow_recheck`, `shadow_alert`, `shadow_drop`).
 *
 * **No alert is ever sent from here**, and nothing here touches the real holds, the alert limits or the alert log.
 * It runs in a debug build only, and only while the record switch is on ([AppContainer.shadowOn]): a release build
 * that still finds this work enqueued does nothing in it, and a debug build with the switch off empties the book.
 *
 * Steps are read from `c.shadowSteps`, never from `c.steps`. A step counter stays switched on for a while after it is
 * read, and a recheck trusts a low step count only from a counter that was on all along: reading the real one here
 * would keep it on for longer and so change what the real rechecks decide.
 *
 * One look at a time ([AppContainer.shadowLock]). The geofence worker never takes that lock: it only adds holds to
 * the stored book, which has a lock of its own, and a pass reads the book again after it has waited for a position.
 */
package com.capstone.snapspot.geofence

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.BuildConfig
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.motion.MotionInputs
import com.capstone.snapspot.core.motion.SHADOW_ERROR_EVENT
import com.capstone.snapspot.core.motion.SHADOW_LOCK_WAIT_MS
import com.capstone.snapspot.core.motion.SHADOW_PROBE_WORKER_ID
import com.capstone.snapspot.core.motion.SHADOW_RETRY_MS
import com.capstone.snapspot.core.motion.ShadowBook
import com.capstone.snapspot.core.motion.ShadowPassResult
import com.capstone.snapspot.core.motion.commitStepPass
import com.capstone.snapspot.core.motion.commitWorkerPass
import com.capstone.snapspot.core.motion.dueVariants
import com.capstone.snapspot.core.motion.holdsOf
import com.capstone.snapspot.core.motion.motionPolicyOf
import com.capstone.snapspot.core.motion.needsEnqueue
import com.capstone.snapspot.core.motion.readingFor
import com.capstone.snapspot.core.motion.scheduled
import com.capstone.snapspot.core.motion.scheduledAt
import com.capstone.snapspot.core.motion.shadowNeedsPosition
import com.capstone.snapspot.core.motion.shadowPassRecords
import com.capstone.snapspot.core.motion.shadowPasses
import com.capstone.snapspot.core.motion.shadowStopRecords
import com.capstone.snapspot.core.motion.stepCheckVariants
import com.capstone.snapspot.core.motion.withoutUnknownVariants
import com.capstone.snapspot.core.readyForRecheck
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.currentFix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Runs when the earliest variant's next look is due (the stored book's `workAt`), does one pass and enqueues itself
 * for the next. Always succeeds: a pass that fails is recorded (`shadow_error`) and looked at again a minute later,
 * so WorkManager's own retries are never used. It leaves no `worker_start` or `worker_result` line: those count the
 * work the app does for real.
 */
class ShadowRecheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        // A release build has no shadow holds. Work left enqueued by a debug build that was installed before it ends here.
        if (!BuildConfig.DEBUG) return Result.success()
        try {
            val c = (applicationContext as SnapSpotApp).container
            shadowWorkerPass(applicationContext, c, id.toString(), runAttemptCount)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only a record: nothing to retry, and nothing to tell WorkManager.
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "shadow_recheck"

        /**
         * REPLACE when the time the job is wanted for has changed, KEEP to bring back one that may have been lost
         * (it does nothing when one is there), APPEND_OR_REPLACE from the worker itself.
         */
        fun schedule(ctx: Context, policy: ExistingWorkPolicy, delayMs: Long) {
            val work = OneTimeWorkRequestBuilder<ShadowRecheckWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, policy, work)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
        }
    }
}

/** How often a first step check that is waiting for the shadow lock tries it again. */
private const val SHADOW_LOCK_POLL_MS = 100L

private fun shadowError(c: AppContainer, workerId: String?, outcome: String) =
    c.history.record(SHADOW_ERROR_EVENT, Trace(reason = "shadow", workerId = workerId), outcome)

/** The lines of the variants' passes, in the order of `variantIds`. A variant is given the position only when it asked for one. */
private fun recordShadowPasses(
    c: AppContainer, variantIds: List<String>, passes: Map<String, ShadowPassResult>, inputs: MotionInputs, fix: Fix?,
    workerId: String, retry: Int,
) {
    for (v in variantIds) {
        val r = passes[v] ?: continue
        val lines = shadowPassRecords(v, r, inputs.readingFor(v), inputs.readAtMs, if (r.fixAsked) fix else null, workerId, retry)
        for (line in lines) c.history.record(line.type, line.trace, line.outcome)
    }
}

/**
 * The worker's pass: every variant whose look is due is looked at once, with its own rules, and gets the time of its
 * next look. Under the shadow lock from beginning to end, however long the position takes.
 *
 * Like the real recheck it reads nothing when none of the due variants has a hold that is ready, and asks for a
 * position only when one of them can use it: once, for all of them. The book is read again after that wait (an entry
 * may have added holds meanwhile), and the lines are written before the result is stored, both without being
 * cancellable: a pass that is cut off there would otherwise leave an end recorded and its hold still open, or the
 * other way round. Every due variant is committed, also one with nothing ready: its next look would otherwise stay in
 * the past and the job would run again at once.
 *
 * The next job is enqueued last and only by a worker that is still active: one that was replaced meanwhile must not
 * append another job to the one that replaced it. The delay is counted from that moment. A gap remains: a worker
 * replaced between its commit and this check may not see it yet and append after all. Two jobs then run in a row
 * until the book is empty or the next replace; rechecks come late meanwhile, and none is lost.
 *
 * A pass that fails leaves a `shadow_error` line (`read`: steps, store or position; `pass`: judging, recording or
 * storing; `schedule`) and is tried again [SHADOW_RETRY_MS] later; the variants' own times stay as they are.
 */
internal suspend fun shadowWorkerPass(ctx: Context, c: AppContainer, workerId: String, retry: Int) {
    c.shadowLock.withLock {
        if (!c.shadowOn()) {
            // Switched off with holds still open (or work left over from before): they end here.
            stopShadowHoldsLocked(ctx, c)
            return
        }
        var stage = "read"
        try {
            val book = c.shadowHolds.read()
            val now = System.currentTimeMillis()
            val due = book.dueVariants(now)
            val ready = due.filter { v -> book.holdsOf(v).any { readyForRecheck(it, now) } }
            // Motion first, and only when something is ready; a position only when a variant can use one.
            val inputs = if (ready.isEmpty()) null else c.motion.readAll(c.shadowSteps)
            val fix = if (inputs != null && ready.any { v ->
                    shadowNeedsPosition(book.holdsOf(v), motionPolicyOf(v), inputs.readAtMs, inputs.readingFor(v))
                }) currentFix(ctx, needSpeed = true) else null
            // Read again: the wait for a position can be long, and an entry may have folded a hold in meanwhile.
            val latest = if (inputs != null) c.shadowHolds.read() else book
            stage = "pass"
            val passes = if (inputs != null) shadowPasses(latest, due, inputs, fix, c.onScreen) else emptyMap()
            val saved = withContext(NonCancellable) {
                if (inputs != null) recordShadowPasses(c, due, passes, inputs, fix, workerId, retry)
                val commitAt = System.currentTimeMillis()
                // With nothing due this only sets `workAt` to what is really due next, so that a job that ran for
                // nothing is not enqueued for a time that has passed.
                c.shadowHolds.update { b ->
                    due.fold(b) { acc, v -> acc.commitWorkerPass(v, passes[v] ?: ShadowPassResult(), commitAt) }
                        .withoutUnknownVariants().scheduled()
                }.second
            }
            stage = "schedule"
            currentCoroutineContext().ensureActive()
            saved.workAt?.let {
                ShadowRecheckWorker.schedule(ctx, ExistingWorkPolicy.APPEND_OR_REPLACE, (it - System.currentTimeMillis()).coerceAtLeast(0))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            retryShadowPass(ctx, c, workerId, stage)
        }
    }
}

/**
 * After a failed pass: says where it failed and makes sure the holds are looked at again, [SHADOW_RETRY_MS] from now.
 * This can fail as well (the store, WorkManager): then the next entry or step check that finds the job missing, or
 * long overdue, enqueues it. A cancelled worker is not rescued.
 */
private suspend fun retryShadowPass(ctx: Context, c: AppContainer, workerId: String, stage: String) {
    try {
        shadowError(c, workerId, stage)
        val at = System.currentTimeMillis() + SHADOW_RETRY_MS
        val after = c.shadowHolds.update { it.scheduledAt(at) }.second
        after.workAt?.let {
            ShadowRecheckWorker.schedule(ctx, ExistingWorkPolicy.APPEND_OR_REPLACE, (it - System.currentTimeMillis()).coerceAtLeast(0))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Nothing more to try here.
    }
}

/**
 * Takes the lock within `maxMs`, or gives up (false). Tried again and again instead of waited for under a timeout:
 * a timeout that fires in the moment the lock is handed over would leave it locked for good.
 */
private suspend fun lockWithin(lock: Mutex, maxMs: Long): Boolean {
    val until = SystemClock.elapsedRealtime() + maxMs
    while (!lock.tryLock()) {
        if (SystemClock.elapsedRealtime() >= until) return false
        delay(SHADOW_LOCK_POLL_MS)
    }
    return true
}

/**
 * The first step check of the shadow holds whose minute is over: what `StepCheckService` does for the real holds a
 * minute after a slow arrival. Only the variants that have such a hold are looked at, on a reading taken now; their
 * worker's own next look stays where it is (KEEP), as the real job stays enqueued. Lines carry [SHADOW_PROBE_WORKER_ID].
 *
 * True when a check was done. False when there was nothing to do, when the lock could not be had in
 * [SHADOW_LOCK_WAIT_MS] (the worker is waiting for a position: it does this check itself on its next look), or when
 * the check failed (`shadow_error`, `pass`). Never throws, except for cancellation. Not to be called on the main
 * thread's time budget: it may wait for a position.
 */
internal suspend fun shadowStepPass(ctx: Context, c: AppContainer): Boolean {
    if (!c.shadowOn()) return false
    if (!lockWithin(c.shadowLock, SHADOW_LOCK_WAIT_MS)) return false
    try {
        // Switched off while this waited for the lock: the book has been emptied, and nothing is recorded any more.
        if (!c.shadowOn()) return false
        val book = c.shadowHolds.read()
        val variants = book.stepCheckVariants(System.currentTimeMillis())
        if (variants.isEmpty()) return false
        val inputs = c.motion.readAll(c.shadowSteps)
        // As the real first check: walking steps (or none to go by) still need a position to decide.
        val fix = if (variants.any { v ->
                shadowNeedsPosition(book.holdsOf(v), motionPolicyOf(v), inputs.readAtMs, inputs.readingFor(v))
            }) currentFix(ctx, needSpeed = true) else null
        val passes = shadowPasses(c.shadowHolds.read(), variants, inputs, fix, c.onScreen)
        // Lines, store and job in one piece: a check that is given up for taking too long is given up before or after.
        withContext(NonCancellable) {
            recordShadowPasses(c, variants, passes, inputs, fix, SHADOW_PROBE_WORKER_ID, 0)
            val commitAt = System.currentTimeMillis()
            val (before, after) = c.shadowHolds.update { b ->
                val committed = variants.fold(b) { acc, v -> acc.commitStepPass(v, passes[v] ?: ShadowPassResult(), commitAt) }
                    .withoutUnknownVariants()
                if (committed.needsEnqueue(commitAt)) committed.scheduled() else committed
            }
            try {
                scheduleShadowIfNeeded(ctx, before, after, commitAt)
            } catch (_: Exception) {
                shadowError(c, SHADOW_PROBE_WORKER_ID, "schedule")
            }
        }
        return true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        shadowError(c, SHADOW_PROBE_WORKER_ID, "pass")
        return false
    } finally {
        c.shadowLock.unlock()
    }
}

/**
 * Ends the shadow record: empties the book, writes one `shadow_drop` (`switched_off`) for every hold that was still
 * open, and cancels the job. For the debug screen's switch. Waits for a pass that is running (it may be waiting for a
 * position). Never throws, except for cancellation.
 */
suspend fun stopShadowHolds(ctx: Context, c: AppContainer) {
    try {
        c.shadowLock.withLock { stopShadowHoldsLocked(ctx, c) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Whatever is left is ended by the worker's next pass, which finds the switch off.
    }
}

/** [stopShadowHolds] for a caller that already holds the shadow lock (the worker). Does nothing in a release build. */
internal suspend fun stopShadowHoldsLocked(ctx: Context, c: AppContainer) {
    if (!BuildConfig.DEBUG) return
    try {
        val old = c.shadowHolds.clear()
        for (line in shadowStopRecords(old)) c.history.record(line.type, line.trace, line.outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The job is cancelled all the same.
    }
    try {
        ShadowRecheckWorker.cancel(ctx)
    } catch (_: Exception) {
        // A job that stays runs once more, finds the switch off and comes back here.
    }
}

/**
 * Brings the WorkManager job in line with the book after a change that did not come from the worker: nothing when
 * the book wants no job; REPLACE when the time it wants one for has changed (`after.workAt != before.workAt`); and
 * otherwise KEEP for the same time, which brings back a job that was lost and does nothing when one is there.
 * `now`: when the change was made; the delay is counted from it.
 *
 * Does not catch what WorkManager throws: the callers do, and record it (`shadow_error`, `schedule`).
 */
internal fun scheduleShadowIfNeeded(ctx: Context, before: ShadowBook, after: ShadowBook, now: Long) {
    val at = after.workAt ?: return
    val policy = if (at != before.workAt) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
    ShadowRecheckWorker.schedule(ctx, policy, (at - now).coerceAtLeast(0))
}

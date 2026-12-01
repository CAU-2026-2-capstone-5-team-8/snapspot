package com.capstone.snapspot.geofence

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.needsPosition
import com.capstone.snapspot.core.nextRecheckDelayMs
import com.capstone.snapspot.core.readyForRecheck
import com.capstone.snapspot.core.stepRateOf
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.currentFix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/**
 * Looks once at the held alerts that are ready ([readyForRecheck]): reads the step counter, asks for a position only
 * when it can matter, decides. [RecheckWorker] and [StepCheckService] both come through here, one at a time, so a hold
 * is never decided twice.
 */
suspend fun recheckHeld(ctx: Context, c: AppContainer, trace: Trace) = c.recheckLock.withLock {
    c.repo.reload()
    if (c.pending.all().none { readyForRecheck(it, System.currentTimeMillis()) }) return@withLock
    // Steps first: while they say "still sitting" no position is needed, which spares the GPS.
    val reading = c.steps.read()
    val readAt = System.currentTimeMillis()
    val ready = c.pending.all().filter { readyForRecheck(it, readAt) }
    // Walk tracking decides while it runs (core/Pending.kt entryAction): nothing here is alerted, so no position either.
    val tracking = c.walkTrackingUntil.value != null
    val needFix = !tracking && ready.any { needsPosition(stepRateOf(it, reading?.count, readAt, reading?.countingSinceMs)) }
    val fix = if (needFix) currentFix(ctx, needSpeed = true) else null
    PendingRecheck(c.pending, c.alerts, c.history, onScreen = { c.onScreen }, tracking = { c.walkTrackingUntil.value != null })
        .check(fix, trace, steps = reading?.count, stepsSince = reading?.countingSinceMs, readAt = readAt)
}

/**
 * Every 3 minutes, for at most the held alert's 30-minute lifetime; sooner when a first step check is waiting that
 * [StepCheckService] could not take (Android may still run it late: that is what the service is for).
 */
class RecheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        val trace = Trace(reason = "vehicle_recheck", retry = runAttemptCount, workerId = id.toString())
        c.history.record("worker_start", trace, "recheck")
        try {
            recheckHeld(applicationContext, c, trace)
            nextRecheckDelayMs(c.pending.all(), System.currentTimeMillis())
                ?.let { schedule(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE, it) }
            return workResult(c.history, trace, WorkOutcome.SUCCESS)
        } catch (e: CancellationException) {
            c.history.record("worker_result", trace, "cancelled")
            throw e
        } catch (_: Exception) {
            // No unconditional finally-chain: infrastructure failure has a bounded WorkManager retry budget.
            return workResult(c.history, trace, registrationWorkOutcome(false, true, runAttemptCount), "worker_exception")
        }
    }

    companion object {
        private const val NAME = "recheck"
        /** KEEP from a new hold (one check is already coming); APPEND_OR_REPLACE from the worker itself. */
        fun schedule(ctx: Context, policy: ExistingWorkPolicy, delayMs: Long = RECHECK_DELAY_MS) {
            val work = OneTimeWorkRequestBuilder<RecheckWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, policy, work)
        }
    }
}

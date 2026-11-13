package com.capstone.snapspot.geofence

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.needsPosition
import com.capstone.snapspot.core.stepRateOf
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.currentFix
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Every 3 minutes, for at most the held alert's 30-minute lifetime. */
class RecheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        val trace = Trace(reason = "vehicle_recheck", retry = runAttemptCount, workerId = id.toString())
        c.history.record("worker_start", trace, "recheck")
        try {
            c.repo.reload()
            val held = c.pending.all()
            if (held.isNotEmpty()) {
                // Steps first: while they say "still sitting" no position is needed, which spares the GPS.
                val steps = c.steps.counter()
                val now = System.currentTimeMillis()
                val needFix = held.any { needsPosition(stepRateOf(it, steps, now)) }
                val fix = if (needFix) currentFix(applicationContext, needSpeed = true) else null
                PendingRecheck(c.pending, c.alerts, c.history, onScreen = { c.onScreen }).check(fix, trace, steps)
            }
            if (c.pending.all().isNotEmpty()) schedule(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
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

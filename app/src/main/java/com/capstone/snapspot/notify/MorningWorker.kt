package com.capstone.snapspot.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.nextMorning
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CancellationException
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Posts the morning alert and plans the next one. Each run works out the next morning anew, so it does not drift. */
class MorningWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        val trace = Trace(reason = "morning", retry = runAttemptCount, workerId = id.toString())
        try {
            c.repo.reload()
            c.morning.send(trace)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            c.history.record("morning_alert", trace, "worker_exception")
        }
        if (c.settings.state.value.morningAlert) enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE, afterRun = true)
        return Result.success()
    }

    companion object {
        private const val NAME = "morning-alert"

        /** From a starting app or the switch: one that is already coming is kept. The worker itself appends the next. */
        fun schedule(ctx: Context) = enqueue(ctx, ExistingWorkPolicy.KEEP, afterRun = false)

        private fun enqueue(ctx: Context, policy: ExistingWorkPolicy, afterRun: Boolean) {
            val now = System.currentTimeMillis()
            val delay = nextMorning(now, ZoneId.systemDefault(), afterRun) - now
            val work = OneTimeWorkRequestBuilder<MorningWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, policy, work)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
        }
    }
}

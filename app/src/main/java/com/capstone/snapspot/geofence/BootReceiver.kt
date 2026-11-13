package com.capstone.snapspot.geofence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CancellationException

/** Reboot and app updates invalidate previous OS requests before any new attempt starts. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reason = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> "boot"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "app_update"
            else -> return
        }
        val c = (context.applicationContext as SnapSpotApp).container
        c.registration.invalidate(reason)
        c.applyMotionMode()
        c.history.record("registration_invalidated", Trace(reason = reason), reason)
        val work = OneTimeWorkRequestBuilder<ResyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("reason" to reason)).build()
        WorkManager.getInstance(context).enqueueUniqueWork("resync", ExistingWorkPolicy.REPLACE, work)
    }
}

class ResyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        var trace = Trace(reason = inputData.getString("reason") ?: "resync", retry = runAttemptCount, workerId = id.toString())
        c.history.record("worker_start", trace, "resync")
        try {
            c.repo.reload()
            val result = c.geofenceSync.sync(null, trace)
            trace = trace.copy(attemptId = result.attemptId)
            return workResult(c.history, trace, registrationWorkOutcome(result.registered, result.retryable, runAttemptCount), result.error)
        } catch (e: CancellationException) {
            c.history.record("worker_result", trace, "cancelled")
            throw e
        } catch (_: Exception) {
            return workResult(c.history, trace, registrationWorkOutcome(false, true, runAttemptCount), "worker_exception")
        }
    }
}

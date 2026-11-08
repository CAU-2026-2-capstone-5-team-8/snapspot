package com.capstone.snapspot.geofence

import androidx.work.ListenableWorker
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace

internal fun workResult(history: EventHistory, trace: Trace, outcome: WorkOutcome, reason: String? = null): ListenableWorker.Result {
    if (outcome == WorkOutcome.RETRY) history.record("worker_retry", trace, reason)
    if (outcome == WorkOutcome.FAILURE && reason != null) history.record("worker_failure", trace, reason)
    history.record("worker_result", trace, outcome.name.lowercase())
    return when (outcome) {
        WorkOutcome.SUCCESS -> ListenableWorker.Result.success()
        WorkOutcome.RETRY -> ListenableWorker.Result.retry()
        WorkOutcome.FAILURE -> ListenableWorker.Result.failure()
    }
}

package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PENDING_MAX_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.decidePending
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.stepRateOf
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.LocationEvidence
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.notify.AlertService

/** JVM-testable processing; a failed/blocked post is settled without creating a cooldown or retry loop. */
class PendingRecheck(
    private val pending: PendingStore,
    private val alerts: AlertService,
    private val history: EventHistory = EventHistory(),
    private val onScreen: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * `steps`: the step counter read just now (steps since boot), or null when it cannot be read. While the steps of
     * a hold say the user is still sitting, `fix` is not needed (and may be null); a hold that stays held starts its
     * next step window from this reading.
     */
    suspend fun check(fix: Fix?, workerTrace: Trace, steps: Long? = null) {
        val now = clock()
        val settled = mutableListOf<PendingAlert>()
        for (p in pending.all()) {
            val trace = (p.trace ?: Trace(regionId = p.regionId)).copy(reason = "vehicle_recheck",
                retry = workerTrace.retry, workerId = workerTrace.workerId,
                location = fix?.let { LocationEvidence(it.at.latitude, it.at.longitude, it.timeMs, it.elapsedMs, it.accuracyM, it.speed) })
            val decision = decidePending(p, fix, now, onScreen = onScreen(), stepsPerMin = stepRateOf(p, steps, now))
            history.record("vehicle_recheck", trace, decision.name.lowercase())
            when (decision) {
                PendingDecision.ALERT -> {
                    val posted = if (isBranchRegion(p.regionId)) alerts.onBranchEnter(p.regionId, trace = trace)
                        else alerts.onPlaceEnter(p.regionId, trace = trace)
                    history.record("vehicle_settled", trace, if (posted) "request_accepted" else "not_posted_no_requeue")
                    settled += p
                }
                PendingDecision.DROP -> {
                    history.record("vehicle_discarded", trace, if (now - p.since > PENDING_MAX_MS) "expired" else "outside_recheck_range")
                    settled += p
                }
                // Still held: the next step check starts from this reading.
                PendingDecision.RECHECK -> if (steps != null) pending.replace(p, p.copy(stepBase = steps, stepAt = now))
            }
        }
        pending.remove(settled)
    }
}

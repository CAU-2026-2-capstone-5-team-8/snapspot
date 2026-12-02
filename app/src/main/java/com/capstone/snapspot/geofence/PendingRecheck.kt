package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PENDING_MAX_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.decidePending
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.readyForRecheck
import com.capstone.snapspot.core.stepRateOf
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.LocationEvidence
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.diagnostics.describeSteps
import com.capstone.snapspot.notify.AlertService

/** JVM-testable processing; a failed/blocked post is settled without creating a cooldown or retry loop. */
class PendingRecheck(
    private val pending: PendingStore,
    private val alerts: AlertService,
    private val history: EventHistory = EventHistory(),
    private val onScreen: () -> Boolean = { false },
    /** Walk tracking is running: it alerts by itself, and what is held here waits for it to end. */
    private val tracking: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * `steps`: the step counter read just now (steps since boot), or null when it cannot be read. `stepsSince`: since
     * when the phone has counted for the app without a break (`location/Steps.kt`); a low count is only trusted when
     * the counter was on for the hold's whole window (`core/Pending.kt` [com.capstone.snapspot.core.stepRate]). The
     * default treats the counter as kept on all along. While the steps of a hold say the user is still sitting, `fix`
     * is not needed (and may be null); a hold that stays held starts its next step window from this reading.
     * `readAt`: when `steps` was read. Step windows are counted up to then, not up to the moment a position arrived,
     * and a hold that was not ready then ([readyForRecheck]) is left for its own time.
     */
    suspend fun check(fix: Fix?, workerTrace: Trace, steps: Long? = null, stepsSince: Long? = steps?.let { 0L }, readAt: Long = clock()) {
        val now = readAt
        val settled = mutableListOf<PendingAlert>()
        for (p in pending.all()) {
            if (!readyForRecheck(p, now)) continue
            val trace = (p.trace ?: Trace(regionId = p.regionId)).copy(reason = "vehicle_recheck",
                retry = workerTrace.retry, workerId = workerTrace.workerId, motion = describeSteps(steps, stepsSince, now),
                location = fix?.let { LocationEvidence(it.at.latitude, it.at.longitude, it.timeMs, it.elapsedMs, it.accuracyM, it.speed) })
            val decision = decidePending(p, fix, now, onScreen = onScreen(), stepsPerMin = stepRateOf(p, steps, now, stepsSince), tracking = tracking())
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
                // Still held: its first step check is done, and the next step window starts from this reading.
                PendingDecision.RECHECK -> {
                    val next = (if (steps != null) p.copy(stepBase = steps, stepAt = now) else p).copy(stepCheckAt = null)
                    if (next != p) pending.replace(p, next)
                }
            }
        }
        pending.remove(settled)
    }
}

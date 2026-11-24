package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PENDING_MAX_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.readyForRecheck
import com.capstone.snapspot.core.motion.MotionPolicy
import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.core.motion.StepsPolicy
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
    /** The motion variant's rules; the step-counter method unless the debug build picked another. */
    private val policy: MotionPolicy = StepsPolicy,
    /** The variant's id, written into the diagnostic record. */
    private val variantId: String? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * `motion`: what the variant read just now. `steps` is the shorthand for a step-counter reading (steps since
     * boot, or null when it cannot be read) from a counter that has been kept on all along. While motion says the
     * user is still sitting or riding, `fix` is not needed (and may be null); a hold that stays held lets the policy
     * move its window forward. `readAt`: when `motion` was read. Step windows are counted up to then, not up to the
     * moment a position arrived, and a hold that was not ready then ([readyForRecheck]) is left for its own time.
     */
    suspend fun check(
        fix: Fix?, workerTrace: Trace, steps: Long? = null,
        motion: MotionReading = MotionReading(steps = steps, stepsSinceMs = steps?.let { 0L }),
        readAt: Long = clock(),
    ) {
        val now = readAt
        val settled = mutableListOf<PendingAlert>()
        for (p in pending.all()) {
            if (!readyForRecheck(p, now)) continue
            val trace = (p.trace ?: Trace(regionId = p.regionId)).copy(reason = "vehicle_recheck",
                retry = workerTrace.retry, workerId = workerTrace.workerId,
                variant = variantId, motion = motion.describe(now),
                location = fix?.let { LocationEvidence(it.at.latitude, it.at.longitude, it.timeMs, it.elapsedMs, it.accuracyM, it.speed) })
            val decision = policy.recheck(p, fix, now, onScreen = onScreen(), m = motion)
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
                // Still held: its first step check is done, and the policy may move its window forward (the next
                // step check starts from this reading).
                PendingDecision.RECHECK -> policy.afterRecheck(p, now, motion).copy(stepCheckAt = null).let { if (it != p) pending.replace(p, it) }
            }
        }
        pending.remove(settled)
    }
}

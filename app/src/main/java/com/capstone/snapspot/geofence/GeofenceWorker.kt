package com.capstone.snapspot.geofence

import android.content.Context
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.capstone.snapspot.AppContainer
import com.capstone.snapspot.R
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.SPEED_WAIT_EVENT
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import com.capstone.snapspot.core.StepCheckPlan
import com.capstone.snapspot.core.TimedPos
import com.capstone.snapspot.core.atLeast
import com.capstone.snapspot.core.averageSpeed
import com.capstone.snapspot.core.forEntry
import com.capstone.snapspot.core.heldAlert
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.speedWaitLine
import com.capstone.snapspot.core.speedWaitOutcome
import com.capstone.snapspot.core.stepCheckPlan
import com.capstone.snapspot.core.waitsForGpsSpeed
import com.capstone.snapspot.core.motion.MotionInputs
import com.capstone.snapspot.core.motion.MotionPolicy
import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.core.motion.SHADOW_ENTRY_EVENT
import com.capstone.snapspot.core.motion.SHADOW_ERROR_EVENT
import com.capstone.snapspot.core.motion.needsEnqueue
import com.capstone.snapspot.core.motion.readingFor
import com.capstone.snapspot.core.motion.scheduled
import com.capstone.snapspot.core.motion.shadowEntries
import com.capstone.snapspot.core.motion.shadowHoldPlans
import com.capstone.snapspot.core.motion.withHold
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.currentFix
import com.capstone.snapspot.location.evidence
import kotlinx.coroutines.CancellationException
import com.capstone.snapspot.diagnostics.decodeLocationEvidence
import com.capstone.snapspot.notify.CHANNEL_ID
import com.capstone.snapspot.notify.ensureChannel
import com.google.android.gms.location.Geofence

/** Enter → alert, or hold it while in a vehicle. Leaving the refresh region → re-plan the window there. */
class GeofenceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val c = (applicationContext as SnapSpotApp).container
        var trace = Trace(attemptId = inputData.getString(ATTEMPT_ID), eventId = inputData.getString(EVENT_ID),
            reason = "geofence", retry = runAttemptCount, workerId = id.toString(),
            attribution = inputData.getString(ATTRIBUTION),
            location = decodeLocationEvidence(inputData.getString(LOCATION)))
        c.history.record("worker_start", trace, "geofence")
        try {
            c.repo.reload()
            val ids = inputData.getStringArray(IDS).orEmpty()
            val transition = inputData.getInt(TRANSITION, -1)
            // The average speed since the previous event. It is not this moment's speed, so the policy gets it on its
            // own and says itself when it may stand in for a missing one. Taken before any waiting below: it also
            // stores this event's position, which must happen in the order the events came.
            val trailSpeed = speedFromTrail(c, trace)
            val entering = transition == Geofence.GEOFENCE_TRANSITION_ENTER
            // This moment's speed: the one the entry's own fix carried (a Wi-Fi or cell fix carries none), or else the
            // first one the GPS gives in the seconds after, waited for when the speed probe was started for this entry
            // (debug builds). Null when there is neither: the average is not filled in here.
            val fixSpeed = inputData.getFloat(SPEED, -1f).takeIf { it >= 0f }
            // A branch or a place among the regions, not only the refresh region.
            val hasTarget = ids.any { it != REFRESH_ID }
            val waits = waitsForGpsSpeed(entering, hasTarget = hasTarget, fixSpeed = fixSpeed,
                probing = inputData.getBoolean(PROBE, false), enabled = c.gpsSpeedInJudgment())
            val speed = fixSpeed ?: if (waits) gpsSpeedOfEntry(c, trace) else null
            // What the current motion variant reads (steps since boot, the OS's walking/vehicle/still state, or both),
            // once per entering event, and only after the wait: the decision is about now, and a step check counts from
            // the steps read here. The variant and what it read go into the diagnostic record for comparing variants.
            val variant = c.motion.current()
            // While every variant's decision is recorded (a debug build with the switch on), everything any variant
            // reads is read here in one go, and the running variant decides on its own part of it. Its line among the
            // recorded ones then says what the app really did. Null when that is off, when only the refresh region was
            // entered, or when the reading failed: the variant then reads for itself, as before.
            val inputs = if (entering && hasTarget && c.shadowOn()) inputsOfEntry(c) else null
            val motion = when {
                inputs != null -> inputs.readingFor(variant.id)
                entering -> variant.source.read()
                else -> MotionReading()
            }
            // Described at the time it was read, so that this line and the variant's shadow line say the same.
            if (entering) trace = trace.copy(variant = variant.id, motion = motion.describe(inputs?.readAtMs ?: System.currentTimeMillis()))
            if (inputs != null) recordShadow(c, trace, speed, trailSpeed, inputs)
            // Before the regions are gone through: whatever becomes of the real alert below, every variant that would
            // have held it has its shadow hold by then. A worker that runs again only folds the same holds in again.
            if (inputs != null) holdShadows(c, trace, ids, speed, trailSpeed, inputs)
            var outcome = WorkOutcome.SUCCESS
            var failureReason: String? = null
            for (regionId in ids) {
                val t = trace.copy(regionId = regionId)
                when {
                    regionId == REFRESH_ID -> if (transition == Geofence.GEOFENCE_TRANSITION_EXIT) {
                        val fix = currentFix(applicationContext)
                        if (fix == null) {
                            outcome = registrationWorkOutcome(false, true, runAttemptCount)
                            c.history.record("refresh_no_fix", t, "location_unavailable")
                            failureReason = "location_unavailable"
                        } else {
                            val result = c.geofenceSync.sync(fix.at, t.copy(reason = "refresh_exit", location = fix.evidence()))
                            trace = trace.copy(attemptId = result.attemptId)
                            outcome = registrationWorkOutcome(result.registered, result.retryable, runAttemptCount)
                            failureReason = result.error
                        }
                    }
                    transition != Geofence.GEOFENCE_TRANSITION_ENTER -> Unit
                    else -> enter(c, regionId, t, speed, trailSpeed, motion, variant.policy)
                }
            }
            return workResult(c.history, trace, outcome, failureReason)
        } catch (e: CancellationException) {
            c.history.record("worker_result", trace, "cancelled")
            throw e
        } catch (_: Exception) {
            return workResult(c.history, trace, registrationWorkOutcome(false, true, runAttemptCount), "worker_exception")
        }
    }

    /**
     * The variant's policy decides: alert now, hold for the usual recheck, or (step-counter method) hold and check
     * steps in a minute.
     */
    private suspend fun enter(
        c: AppContainer, id: String, trace: Trace, speed: Float?, trailSpeed: Float?, motion: MotionReading, policy: MotionPolicy,
    ) {
        val decision = policy.entry(speed, trailSpeed, motion)
        val held = when (decision.action) {
            EntryAction.ALERT_NOW -> false
            EntryAction.HOLD -> hold(c, id, trace, motion.steps, RECHECK_DELAY_MS, decision.reason ?: "hold", stepCheck = false)
            EntryAction.HOLD_AND_CHECK_STEPS -> holdForStepCheck(c, id, trace, motion.steps, decision.reason ?: "hold")
        }
        if (held) return
        if (isBranchRegion(id)) c.alerts.onBranchEnter(id, trace = trace) else c.alerts.onPlaceEnter(id, trace = trace)
    }

    /**
     * A slow arrival waits a minute for its step check, with [StepCheckService] keeping the app awake so that the
     * check runs on time and the counter keeps counting. Not when no alert could go out anyway (a limit, a cooldown):
     * then nothing is held and the entry is recorded as suppressed at once, like any other. False when it was not held.
     */
    private suspend fun holdForStepCheck(c: AppContainer, id: String, trace: Trace, steps: Long?, reason: String): Boolean {
        val blocked = c.alerts.blockedReason(id)
        val plan = stepCheckPlan(blocked, c.stepCheckEvenIfBlocked())
        if (plan == StepCheckPlan.SKIP) {
            c.history.record("hold_skipped", trace, blocked)
            return false
        }
        if (!hold(c, id, trace, steps, STEP_CHECK_DELAY_MS, reason, stepCheck = true)) return false
        // Refused by Android: the recheck that `hold` scheduled does the check, late or not, as before the service existed.
        if (plan == StepCheckPlan.HOLD_AWAKE) StepCheckService.start(applicationContext, c.history, trace.eventId)
        return true
    }

    /**
     * Remembers this event's position and returns the average speed since the previous one, if it says anything.
     * The position and time come from the event's own location evidence, so the receiver passes nothing new.
     */
    private suspend fun speedFromTrail(c: AppContainer, trace: Trace): Float? {
        val loc = trace.location ?: return null
        val at = loc.timeMs ?: return null
        val here = TimedPos(Coords(loc.latitude, loc.longitude), at)
        val before = runCatching { c.lastFix.swap(here) }.getOrNull() ?: return null
        return averageSpeed(before, here)
    }

    /**
     * This moment's speed for an entry whose own fix carried none: waits for the first speed the GPS gives the speed
     * probe ([SpeedProbeService], which the receiver started for this entry). It comes a few seconds after the entry
     * and says how fast the phone moves now, which the average since the previous event does not.
     *
     * The wait ends ten seconds (`ENTRY_SPEED_WAIT_MS`) after the app received the entry, not after this worker
     * began: a worker that starts late, or runs again, waits little or not at all, and a speed measured after those
     * ten seconds is not taken for the entry's. A wait that fails does not keep the entry from being decided; it is
     * then decided without this speed, as before. Only a cancelled worker stops here.
     *
     * Every wait leaves one line in the diagnostic record (`speed_wait`: the speed as measured and how long after the
     * entry it came, or `timeout`), without the entry's position. The decision is given the speed less the error the
     * GPS states for it ([atLeast]), so that a rough first fix does not turn a walker into a vehicle.
     */
    private suspend fun gpsSpeedOfEntry(c: AppContainer, trace: Trace): Float? {
        val began = SystemClock.elapsedRealtime()
        val received = inputData.getLong(RECEIVED_ELAPSED, -1L)
        val got = try {
            c.speedFeed.forEntry(received, began)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // How long after the entry was received; counted from here when the work carries no usable time for that.
        val from = if (received in 0L..began) received else began
        // `retry`: a worker that runs again leaves a line of its own, and that one says so.
        c.history.record(SPEED_WAIT_EVENT,
            Trace(attemptId = trace.attemptId, eventId = trace.eventId, reason = "geofence",
                retry = runAttemptCount, workerId = id.toString(),
                motion = speedWaitLine(got, SystemClock.elapsedRealtime() - from)),
            speedWaitOutcome(got))
        return got?.atLeast()
    }

    /**
     * Everything any variant reads, read once for this entry (`core/motion/Shadow.kt`), or null when that failed.
     * A failure must not reach the worker's own `catch`: the work would run again and the alert would come late or
     * twice. The caller then lets the running variant read for itself, and the entry is decided and alerted as it is
     * without the record. Only a cancelled worker stops here.
     */
    private suspend fun inputsOfEntry(c: AppContainer): MotionInputs? = try {
        c.motion.readAll()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * One `shadow_entry` line per variant: what it read, the speeds it was given, and what it would have decided on
     * this entry. One set per worker, not per region: the decision does not depend on the region. Each line is a
     * trace of its own, not a copy of the entry's, so it carries no position (as `speed_wait` does).
     *
     * Only a record: nothing is alerted or held here. A failure leaves some or all of the lines unwritten, and the
     * entry goes on with the inputs that were read.
     */
    private fun recordShadow(c: AppContainer, trace: Trace, speed: Float?, trailSpeed: Float?, inputs: MotionInputs) {
        try {
            for (line in shadowEntries(speed, trailSpeed, inputs)) {
                c.history.record(SHADOW_ENTRY_EVENT,
                    Trace(attemptId = trace.attemptId, eventId = trace.eventId, reason = "geofence",
                        retry = runAttemptCount, workerId = id.toString(),
                        variant = line.variant, motion = line.motion),
                    line.outcome)
            }
        } catch (_: Exception) {
            // The alert matters more than this record.
        }
    }

    /**
     * The shadow holds of this entry (`core/motion/ShadowHolds.kt`): every variant whose rules would have held the
     * alert gets a hold of its own for each region, stored apart from the real ones, and one `shadow_hold` line. The
     * holds are stored first and the lines written after, so a line always has its hold. Then the shadow recheck is
     * scheduled when the stored book asks for it ([scheduleShadowIfNeeded]).
     *
     * Only a record: no alert is sent or held for real here, and limits and cooldowns are not looked at (an entry the
     * real path skips still gets its shadow holds). It reads nothing new: the inputs are the entry's, and the regions'
     * positions come from where the real hold finds them ([targetOf]). It never takes the shadow lock: a recheck may
     * be holding that while it waits for a position, and an entry must not wait for it.
     *
     * Nothing that goes wrong here may reach the worker's own `catch`: the work would run again and the alert would
     * come late or twice. So whatever is thrown, errors included, ends here with one `shadow_error` line (`store`, or
     * `schedule` when only the scheduling failed), and the entry goes on. Only a cancelled worker stops here.
     */
    private suspend fun holdShadows(
        c: AppContainer, trace: Trace, ids: Array<out String>, speed: Float?, trailSpeed: Float?, inputs: MotionInputs,
    ) {
        try {
            val now = System.currentTimeMillis()
            val plans = shadowHoldPlans(ids.toList(), speed, trailSpeed, inputs, now, trace) { targetOf(c, it, trace.attemptId) }
            if (plans.isEmpty()) return
            val (before, after) = c.shadowHolds.update { book ->
                val held = plans.fold(book) { b, plan -> plan.hold?.let { b.withHold(plan.variantId, it, now, plan.delayMs) } ?: b }
                if (held.needsEnqueue(now)) held.scheduled() else held
            }
            for (plan in plans) c.history.record(plan.record.type, plan.record.trace, plan.record.outcome)
            try {
                scheduleShadowIfNeeded(applicationContext, before, after, now)
            } catch (_: Exception) {
                // The holds are stored: the next entry or step check that finds no job for them enqueues it again.
                c.history.record(SHADOW_ERROR_EVENT, Trace(reason = "shadow", workerId = id.toString()), "schedule")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            try {
                c.history.record(SHADOW_ERROR_EVENT, Trace(reason = "shadow", workerId = id.toString()), "store")
            } catch (_: Throwable) {
                // The alert matters more than this record.
            }
        }
    }

    /**
     * Where a region's branch or place is, or null when it is not known. A branch is looked up in the window of the
     * registration the event belongs to (`attemptId`), then in the current window; a place among the saved places.
     * The real hold and the shadow holds both ask here, so they hold the same spot.
     */
    private fun targetOf(c: AppContainer, id: String, attemptId: String?): Coords? =
        if (isBranchRegion(id)) {
            val b = listOfNotNull(c.registration.state.value.latest, c.registration.state.value.previous)
                .firstOrNull { it.id == attemptId }?.window?.branches?.get(id)
                ?: c.repo.window.value?.branches?.get(id)
            b?.let { Coords(it.latitude, it.longitude) }
        } else {
            c.repo.places.value.firstOrNull { it.id == id }?.let { Coords(it.latitude, it.longitude) }
        }

    /**
     * Passing by in a vehicle (or arriving slowly, to check steps): keep the alert for when the user gets off
     * nearby. `steps` starts the step window the recheck compares against; `stepCheck`: that window's first check is
     * due in `delayMs`, and not before. False if the target is unknown.
     */
    private suspend fun hold(
        c: AppContainer, id: String, trace: Trace, steps: Long?, delayMs: Long, reason: String, stepCheck: Boolean,
    ): Boolean {
        val now = System.currentTimeMillis()
        val at = targetOf(c, id, trace.attemptId) ?: return false
        val p = heldAlert(id, at.latitude, at.longitude, now, steps, if (stepCheck) delayMs else null, trace.copy(location = null))
        c.pending.add(p)
        c.history.record("vehicle_hold", trace, reason)
        // KEEP: a check that is already scheduled stays, so a second hold may be looked at a little later than `delayMs`.
        RecheckWorker.schedule(applicationContext, ExistingWorkPolicy.KEEP, delayMs)
        return true
    }

    /** Only used when an expedited job runs as a foreground service (Android 11 and below). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle("근처 장소 확인 중")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return ForegroundInfo(4242, n)
    }

    companion object {
        const val ATTRIBUTION = "attribution"
        const val LOCATION = "location_evidence"
        const val EVENT_ID = "event_id"
        const val ATTEMPT_ID = "attempt_id"
        const val IDS = "ids"
        const val TRANSITION = "transition"
        const val SPEED = "speed"

        /** Whether the receiver started the speed probe for this event: only then is there a GPS speed to wait for. */
        const val PROBE = "probe"

        /** When the app received the event (`elapsedRealtime`, ms): the wait for a GPS speed is counted from then. */
        const val RECEIVED_ELAPSED = "received_elapsed"
    }
}

package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PENDING_MAX_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.heldAlert
import com.capstone.snapspot.core.mergePending
import com.capstone.snapspot.core.nextRecheckDelayMs
import com.capstone.snapspot.core.readyForRecheck
import com.capstone.snapspot.diagnostics.LocationEvidence
import com.capstone.snapspot.diagnostics.Trace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

/**
 * Shadow holds (`core/motion/ShadowHolds.kt`): the holds an entry makes for every variant, when each variant's worker
 * would look at them next, what a pass leaves of them, and the lines that go into the record. That a pass decides what
 * the real recheck decides is `geofence/ShadowPassEquivalenceTest`.
 */
class ShadowHoldsTest {
    private val now = 100_000_000L
    private val ids = MOTION_VARIANTS.map { it.id }

    /** Made-up points, not places: their digits are easy to look for in a line that must not carry them. */
    private val spot = Coords(12.3456789, 98.7654321)
    private val elsewhere = Coords(21.2345678, 87.8765432)
    private val coordinateDigits = listOf("12.3", "98.7", "21.2", "87.8", "3456", "7654", "2345", "8765")

    private fun act(state: MotionState, ageS: Long = 5, prev: MotionState? = null, sinceS: Long = 600) =
        MotionReading(activity = state, activityAgeMs = ageS * 1000, previousActivity = prev, sinceChangeMs = sinceS * 1000)

    /** A shadow hold at [spot] (unless told otherwise), with the trace an entry stores with it. */
    private fun hold(
        group: String, since: Long = now - 60_000, stepBase: Long? = null, stepAt: Long? = null, stepCheckAt: Long? = null,
        regionId: String = group, at: Coords = spot,
    ) = PendingAlert(
        regionId, group, at.latitude, at.longitude, since,
        Trace(attemptId = "attempt-$group", eventId = "event-$group", regionId = regionId, reason = "geofence", workerId = "entry-worker", variant = "steps60"),
        stepBase, stepAt, stepCheckAt,
    )

    // ---- the names the analysis tool reads ----

    @Test fun `the event names, outcomes and reasons are the ones the analysis tool reads`() {
        assertEquals("shadow_hold", SHADOW_HOLD_EVENT)
        assertEquals("shadow_recheck", SHADOW_RECHECK_EVENT)
        assertEquals("shadow_alert", SHADOW_ALERT_EVENT)
        assertEquals("shadow_drop", SHADOW_DROP_EVENT)
        assertEquals("shadow_error", SHADOW_ERROR_EVENT)
        assertEquals("no_target", SHADOW_NO_TARGET)
        assertEquals("would_alert", SHADOW_WOULD_ALERT)
        assertEquals("expired", SHADOW_EXPIRED)
        assertEquals("outside_recheck_range", SHADOW_OUTSIDE)
        assertEquals("switched_off", SHADOW_SWITCHED_OFF)
        assertEquals("shadow_recheck", SHADOW_RECHECK_REASON)
        assertEquals("shadow_switch", SHADOW_SWITCH_REASON)
        assertEquals("speed-probe", SHADOW_PROBE_WORKER_ID)
        assertEquals(PENDING_MAX_MS, SHADOW_WORK_STALE_MS)
    }

    // ---- the holds an entry makes ----

    /** The entry's inputs were read two seconds before the holds are made. */
    private val readAt = now - 2_000

    /** The transition reports say vehicle and the one-minute reports say walking, both fresh; the counter was read. */
    private val transitions = act(MotionState.VEHICLE, ageS = 30, prev = MotionState.WALKING, sinceS = 90)
    private val poll = act(MotionState.WALKING, ageS = 12, prev = MotionState.STILL, sinceS = 200)
    private val inputs = MotionInputs(readAtMs = readAt, steps = 4321, stepsSinceMs = readAt - 61_000, transitions = transitions, poll = poll)

    /** The entry's own trace: it carries the entry's position, which no shadow line and no shadow hold may keep. */
    private val base = Trace(
        attemptId = "attempt", eventId = "event", regionId = "another-region", reason = "geofence", retry = 2, workerId = "entry-worker",
        attribution = "attribution",
        location = LocationEvidence(spot.latitude, spot.longitude, timeMs = now - 500, elapsedMs = 77, accuracyM = 9f, speedMps = 1.5f),
        variant = "hybrid", motion = "what the running variant read",
    )
    private val placeId = "place-1"
    private val branchId = "b|key|7"
    private val lostId = "place-gone"
    private val targets = mapOf(placeId to spot, branchId to elsewhere)

    private fun plans(
        speed: Float?, trailSpeed: Float?, i: MotionInputs = inputs,
        regions: List<String> = listOf(placeId, REFRESH_ID, branchId),
    ) = shadowHoldPlans(regions, speed, trailSpeed, i, now, base) { targets[it] }

    /** The trace of a `shadow_hold` line, made of the entry's ids alone. */
    private fun lineTrace(variantId: String, regionId: String, motion: String?) = Trace(
        attemptId = "attempt", eventId = "event", regionId = regionId, reason = "geofence", retry = 2, workerId = "entry-worker",
        variant = variantId, motion = motion,
    )

    /** The hold without what its stored trace says was read: the contract leaves open whether that is stored. */
    private fun PendingAlert?.withoutMotion(): PendingAlert? = this?.let { p -> p.copy(trace = p.trace?.copy(motion = null)) }

    @Test fun `a ride only the transition reports know of is held by three variants, each in its own way`() {
        val got = plans(null, null)
        assertEquals(
            listOf("steps60" to placeId, "steps60" to branchId, "activity" to placeId, "activity" to branchId, "hybrid" to placeId, "hybrid" to branchId),
            got.map { it.variantId to it.record.trace.regionId },
        )

        // The step-counter method: a slow arrival waits for its step check a minute on, with the step window started now.
        assertEquals(STEP_CHECK_DELAY_MS, got[0].delayMs)
        assertEquals(ShadowRecord(SHADOW_HOLD_EVENT, lineTrace("steps60", placeId, "steps=4321;counting=61s"), "step_check"), got[0].record)
        assertEquals(
            PendingAlert(
                placeId, placeId, spot.latitude, spot.longitude, now, lineTrace("steps60", placeId, null),
                stepBase = 4321, stepAt = now, stepCheckAt = now + STEP_CHECK_DELAY_MS,
            ),
            got[0].hold.withoutMotion(),
        )
        // A branch is held under its brand key, at the branch.
        assertEquals(
            PendingAlert(
                branchId, "key", elsewhere.latitude, elsewhere.longitude, now, lineTrace("steps60", branchId, null),
                stepBase = 4321, stepAt = now, stepCheckAt = now + STEP_CHECK_DELAY_MS,
            ),
            got[1].hold.withoutMotion(),
        )
        assertEquals(STEP_CHECK_DELAY_MS, got[1].delayMs)

        // The transition method: held by the OS state, looked at in three minutes, no step window and no step check.
        assertEquals(RECHECK_DELAY_MS, got[2].delayMs)
        assertEquals(
            ShadowRecord(SHADOW_HOLD_EVENT, lineTrace("activity", placeId, "activity=vehicle;age=30s;prev=walking;since=90s"), "activity_vehicle"),
            got[2].record,
        )
        assertEquals(
            PendingAlert(placeId, placeId, spot.latitude, spot.longitude, now, lineTrace("activity", placeId, null)),
            got[2].hold.withoutMotion(),
        )

        // Hybrid: held by the OS state as well, but its step window is stored, for a later recheck by steps.
        assertEquals(RECHECK_DELAY_MS, got[4].delayMs)
        assertEquals(
            ShadowRecord(
                SHADOW_HOLD_EVENT,
                lineTrace("hybrid", placeId, "steps=4321;counting=61s;activity=vehicle;age=30s;prev=walking;since=90s"),
                "activity_vehicle",
            ),
            got[4].record,
        )
        assertEquals(
            PendingAlert(placeId, placeId, spot.latitude, spot.longitude, now, lineTrace("hybrid", placeId, null), stepBase = 4321, stepAt = now),
            got[4].hold.withoutMotion(),
        )
    }

    @Test fun `held by speed, the activity variants store no step window and hybrid keeps the steps`() {
        val got = plans(6f, null, regions = listOf(placeId)).associateBy { it.variantId }
        assertEquals(ids.toSet(), got.keys)
        assertEquals(mapOf("steps60" to 4321L, "activity" to null, "activity-poll" to null, "hybrid" to 4321L), got.mapValues { it.value.hold?.stepBase })
        assertEquals(mapOf("steps60" to now, "activity" to null, "activity-poll" to null, "hybrid" to now), got.mapValues { it.value.hold?.stepAt })
        for (plan in got.values) {
            assertNull(plan.hold?.stepCheckAt, plan.variantId)
            assertEquals(RECHECK_DELAY_MS, plan.delayMs, plan.variantId)
            assertEquals(now, plan.hold?.since, plan.variantId)
        }
        assertEquals(
            mapOf("steps60" to "speed_above_threshold", "activity" to "activity_vehicle", "activity-poll" to "speed_above_threshold", "hybrid" to "activity_vehicle"),
            got.mapValues { it.value.record.outcome },
        )
    }

    @Test fun `a variant that alerts now makes no hold`() {
        assertFalse(plans(null, null).any { it.variantId == "activity-poll" })
        // Nothing read and no speed: every variant alerts at once.
        assertEquals(emptyList<ShadowHoldPlan>(), plans(null, null, MotionInputs(readAt)))
        assertEquals(ids.map { it to "alert_now" }, shadowEntries(null, null, MotionInputs(readAt)).map { it.variant to it.outcome })
    }

    @Test fun `the refresh region makes no hold`() {
        assertEquals(emptyList<ShadowHoldPlan>(), plans(6f, null, regions = listOf(REFRESH_ID)))
        assertEquals(emptyList<ShadowHoldPlan>(), plans(6f, null, regions = emptyList()))
        val got = plans(6f, null, regions = listOf(REFRESH_ID, placeId, REFRESH_ID))
        assertEquals(ids.map { it to placeId }, got.map { it.variantId to it.record.trace.regionId })
        assertEquals(ids.map { it to placeId }, got.map { it.variantId to it.hold?.regionId })
    }

    @Test fun `a region whose place or branch is not found has no hold and says so`() {
        val got = plans(null, null, regions = listOf(lostId, placeId))
        assertEquals(
            listOf("steps60" to lostId, "steps60" to placeId, "activity" to lostId, "activity" to placeId, "hybrid" to lostId, "hybrid" to placeId),
            got.map { it.variantId to it.record.trace.regionId },
        )
        for (plan in got.filter { it.record.trace.regionId == lostId }) {
            assertNull(plan.hold, plan.variantId)
            assertEquals(SHADOW_NO_TARGET, plan.record.outcome, plan.variantId)
            assertEquals(SHADOW_HOLD_EVENT, plan.record.type, plan.variantId)
            // The rest of the line is what it is for a region that is found.
            assertEquals(lineTrace(plan.variantId, lostId, inputs.readingFor(plan.variantId).describe(readAt)), plan.record.trace, plan.variantId)
        }
        assertEquals(listOf(STEP_CHECK_DELAY_MS, RECHECK_DELAY_MS, RECHECK_DELAY_MS), got.filter { it.hold == null }.map { it.delayMs })
        assertEquals(listOf("step_check", "activity_vehicle", "activity_vehicle"), got.filter { it.hold != null }.map { it.record.outcome })
    }

    @Test fun `plans come variant by variant in the order of the list, region by region inside a variant`() {
        val regions = listOf(branchId, lostId, placeId)
        val got = plans(6f, null, regions = regions)
        assertEquals(ids.flatMap { v -> regions.map { v to it } }, got.map { it.variantId to it.record.trace.regionId })
        assertEquals(listOf("steps60", "activity", "activity-poll", "hybrid").flatMap { v -> regions.map { v to it } }, got.map { it.variantId to it.record.trace.regionId })
    }

    @Test fun `no line and no stored trace keeps the position or the attribution of the entry`() {
        val got = plans(6f, null, regions = listOf(placeId, branchId, lostId))
        assertEquals(ids.size * 3, got.size)
        for (plan in got) {
            val what = "${plan.variantId} ${plan.record.trace.regionId}"
            assertNull(plan.record.trace.location, what)
            assertNull(plan.record.trace.attribution, what)
            assertEquals(plan.variantId, plan.record.trace.variant, what)
            for (digits in coordinateDigits) assertFalse(digits in plan.record.toString(), "$what: $digits in ${plan.record}")
            val stored = plan.hold?.trace
            if (plan.record.trace.regionId == lostId) assertNull(plan.hold, what)
            else {
                assertEquals(lineTrace(plan.variantId, plan.record.trace.regionId!!, null), stored?.copy(motion = null), what)
                assertNull(stored?.location, what)
                assertNull(stored?.attribution, what)
            }
        }
        // The entry's own trace did carry both, so the lines above proved something.
        assertEquals(spot.latitude, base.location?.latitude)
        assertEquals("attribution", base.attribution)
    }

    /** Every plan against the variant's `shadow_entry` line for the same inputs, and against what the real path stores. */
    private fun assertPlansFollowEntries(speed: Float?, trailSpeed: Float?, i: MotionInputs) {
        val regions = listOf(placeId, REFRESH_ID, branchId, lostId)
        val what = "speed=$speed trail=$trailSpeed $i"
        val decided = shadowEntries(speed, trailSpeed, i).associate { it.variant to it.outcome }
        val got = shadowHoldPlans(regions, speed, trailSpeed, i, now, base) { targets[it] }
        val holding = ids.filter { decided.getValue(it) != "alert_now" }
        assertEquals(holding.flatMap { v -> regions.filter { it != REFRESH_ID }.map { v to it } }, got.map { it.variantId to it.record.trace.regionId }, what)
        for (plan in got) {
            val v = plan.variantId
            val region = plan.record.trace.regionId!!
            val reading = i.readingFor(v)
            val outcome = decided.getValue(v)
            val checksSteps = outcome == "check_steps"
            assertTrue(checksSteps || outcome.startsWith("hold:"), "$v $what")
            val reason = if (checksSteps) motionPolicyOf(v).entry(speed, trailSpeed, reading).reason ?: "hold" else outcome.removePrefix("hold:")
            assertEquals(if (checksSteps) STEP_CHECK_DELAY_MS else RECHECK_DELAY_MS, plan.delayMs, "$v $what")

            val line = lineTrace(v, region, reading.describe(i.readAtMs))
            val at = targets[region]
            assertEquals(ShadowRecord(SHADOW_HOLD_EVENT, line, if (at == null) SHADOW_NO_TARGET else reason), plan.record, "$v $what")
            if (at == null) {
                assertNull(plan.hold, "$v $what")
                continue
            }
            assertEquals(
                heldAlert(region, at.latitude, at.longitude, now, reading.steps, if (checksSteps) STEP_CHECK_DELAY_MS else null, line.copy(motion = null)),
                plan.hold.withoutMotion(), "$v $what",
            )
            assertEquals(if (checksSteps) now + STEP_CHECK_DELAY_MS else null, plan.hold?.stepCheckAt, "$v $what")
            assertEquals(reading.steps, plan.hold?.stepBase, "$v $what")
        }
    }

    @Test fun `every plan is what the variant's entry line says, held as the real path holds`() {
        val fast = 6.0f
        val slow = 1.2f
        val speeds = listOf(null, 0f, slow, fast)
        val cases = listOf(
            inputs,
            inputs.copy(steps = null, stepsSinceMs = null),
            inputs.copy(transitions = poll, poll = transitions),
            inputs.copy(transitions = act(MotionState.VEHICLE, ageS = ACTIVITY_MAX_AGE_MS / 1000 + 1)),
            inputs.copy(transitions = act(MotionState.STILL, prev = MotionState.VEHICLE, sinceS = 60), poll = act(MotionState.STILL)),
            inputs.copy(transitions = act(MotionState.UNKNOWN), poll = MotionReading()),
            MotionInputs(readAt, steps = 4321, stepsSinceMs = readAt - 61_000),
            MotionInputs(readAt),
        )
        for (i in cases) for (speed in speeds) for (trail in speeds) assertPlansFollowEntries(speed, trail, i)
    }

    // ---- one variant's holds and when its worker would look next ----

    @Test fun `a variant that is not in the book has no holds`() {
        assertEquals(emptyList<PendingAlert>(), ShadowBook().holdsOf("steps60"))
        val a = hold("a")
        val book = ShadowBook(mapOf("activity" to ShadowVariantBook(listOf(a)), "hybrid" to ShadowVariantBook(dueAt = now)))
        assertEquals(listOf(a), book.holdsOf("activity"))
        assertEquals(emptyList<PendingAlert>(), book.holdsOf("hybrid"))
        assertEquals(emptyList<PendingAlert>(), book.holdsOf("steps60"))
        assertEquals(emptyList<PendingAlert>(), book.holdsOf("removed-variant"))
    }

    @Test fun `the first look is a minute on for a step check and three minutes on for a plain hold`() {
        assertEquals(STEP_CHECK_DELAY_MS, holdDelayMs(EntryAction.HOLD_AND_CHECK_STEPS))
        assertEquals(RECHECK_DELAY_MS, holdDelayMs(EntryAction.HOLD))
        assertEquals(60_000L, holdDelayMs(EntryAction.HOLD_AND_CHECK_STEPS))
        assertEquals(180_000L, holdDelayMs(EntryAction.HOLD))
    }

    @Test fun `the first hold of a variant sets its next look and a later hold leaves it where it is`() {
        val a = hold("a", since = now)
        val first = ShadowBook().withHold("steps60", a, now, STEP_CHECK_DELAY_MS)
        assertEquals(ShadowBook(mapOf("steps60" to ShadowVariantBook(listOf(a), dueAt = now + STEP_CHECK_DELAY_MS))), first)

        // KEEP: a look that is already coming stays, so a second hold may be looked at a little later than its own delay.
        val b = hold("b", since = now + 10_000)
        val second = first.withHold("steps60", b, now + 10_000, RECHECK_DELAY_MS)
        assertEquals(ShadowVariantBook(listOf(a, b), dueAt = now + STEP_CHECK_DELAY_MS), second.variants["steps60"])
        // A sooner hold does not pull it forward either.
        val third = ShadowBook().withHold("steps60", a, now, RECHECK_DELAY_MS).withHold("steps60", b, now + 10_000, STEP_CHECK_DELAY_MS)
        assertEquals(ShadowVariantBook(listOf(a, b), dueAt = now + RECHECK_DELAY_MS), third.variants["steps60"])
        // And a look that is overdue stays as well: it is the worker's to set anew.
        val late = first.withHold("steps60", b, now + 10 * 60_000, RECHECK_DELAY_MS)
        assertEquals(now + STEP_CHECK_DELAY_MS, late.variants["steps60"]?.dueAt)
    }

    @Test fun `a variant with holds left but no look coming gets one from its next hold`() {
        val a = hold("a")
        val book = ShadowBook(mapOf("activity" to ShadowVariantBook(listOf(a), dueAt = null)))
        val b = hold("b", since = now)
        assertEquals(ShadowVariantBook(listOf(a, b), dueAt = now + RECHECK_DELAY_MS), book.withHold("activity", b, now, RECHECK_DELAY_MS).variants["activity"])
    }

    @Test fun `a hold of a group that is already held is folded in as the real store folds it`() {
        val waiting = hold("a", since = now, stepBase = 1000, stepAt = now, stepCheckAt = now + STEP_CHECK_DELAY_MS)
        val checked = hold("b", since = now - 5 * 60_000, stepBase = 900, stepAt = now - 60_000)
        val book = ShadowBook(mapOf("hybrid" to ShadowVariantBook(listOf(waiting, checked), dueAt = now + 30_000)))

        // The same group again while its first check is still waiting: the latest target, the first start, the check that is running.
        val again = hold("a", since = now + 20_000, stepBase = 1010, stepAt = now + 20_000, stepCheckAt = now + 80_000, regionId = "a-2")
        val after = book.withHold("hybrid", again, now + 20_000, STEP_CHECK_DELAY_MS)
        assertEquals(mergePending(listOf(waiting, checked), again), after.holdsOf("hybrid"))
        assertEquals(
            listOf(again.copy(since = now, stepBase = 1000, stepAt = now, stepCheckAt = now + STEP_CHECK_DELAY_MS), checked),
            after.holdsOf("hybrid"),
        )
        assertEquals(now + 30_000, after.variants["hybrid"]?.dueAt)

        // A slow arrival at a group whose first check is over: its own minute starts, from the first start.
        val anew = hold("b", since = now + 20_000, stepBase = 950, stepAt = now + 20_000, stepCheckAt = now + 80_000, regionId = "b-2")
        val restarted = book.withHold("hybrid", anew, now + 20_000, STEP_CHECK_DELAY_MS)
        assertEquals(mergePending(listOf(waiting, checked), anew), restarted.holdsOf("hybrid"))
        assertEquals(listOf(waiting, anew.copy(since = now - 5 * 60_000)), restarted.holdsOf("hybrid"))

        // A hold left behind for more than its 30 minutes is replaced, not folded.
        val muchLater = hold("a", since = now + PENDING_MAX_MS + 1)
        assertEquals(listOf(muchLater, checked), book.withHold("hybrid", muchLater, now + PENDING_MAX_MS + 1, RECHECK_DELAY_MS).holdsOf("hybrid"))
    }

    private val dueNow = hold("due", stepBase = 1, stepAt = now - 60_000, stepCheckAt = now)
    private val dueLater = hold("later", stepBase = 1, stepAt = now - 10_000, stepCheckAt = now + 50_000)
    private val plain = hold("plain")

    /** Four variants, written in another order than the list's, with different looks and different first step checks. */
    private val mixed = ShadowBook(
        mapOf(
            "hybrid" to ShadowVariantBook(listOf(plain, dueNow), dueAt = now),
            "activity-poll" to ShadowVariantBook(listOf(dueLater)),                                          // no look coming
            "activity" to ShadowVariantBook(listOf(plain), dueAt = now + 1),                                 // not yet
            "steps60" to ShadowVariantBook(listOf(dueLater, dueNow.copy(stepCheckAt = now - 3_000)), dueAt = now - 1),
        ),
    )

    @Test fun `the variants whose look is due come in the order of the list, one that is no longer on it last`() {
        val book = mixed.copy(variants = mapOf("removed-variant" to ShadowVariantBook(listOf(plain), dueAt = now - 5)) + mixed.variants)
        assertEquals(listOf("steps60", "hybrid", "removed-variant"), book.dueVariants(now))
        assertEquals(listOf("steps60", "activity", "hybrid", "removed-variant"), book.dueVariants(now + 1))
        assertEquals(listOf("steps60", "removed-variant"), book.dueVariants(now - 1))
        assertEquals(listOf("removed-variant"), book.dueVariants(now - 5))
        assertEquals(emptyList<String>(), book.dueVariants(now - 6))
        assertEquals(emptyList<String>(), ShadowBook().dueVariants(now))
        // A look can be due with nothing held: the worker still has to come and clear it.
        assertEquals(listOf("activity"), ShadowBook(mapOf("activity" to ShadowVariantBook(dueAt = now))).dueVariants(now))
    }

    @Test fun `the variants with a first step check that is due come in the order of the list`() {
        assertEquals(listOf("steps60", "hybrid"), mixed.stepCheckVariants(now))
        assertEquals(listOf("steps60"), mixed.stepCheckVariants(now - 1))
        assertEquals(listOf("steps60"), mixed.stepCheckVariants(now - 3_000))
        assertEquals(emptyList<String>(), mixed.stepCheckVariants(now - 3_001))
        assertEquals(listOf("steps60", "activity-poll", "hybrid"), mixed.stepCheckVariants(now + 50_000))
        assertEquals(emptyList<String>(), ShadowBook().stepCheckVariants(now))
        // A look that is due is not a step check that is due.
        assertFalse("activity" in mixed.stepCheckVariants(now + 60_000))
    }

    @Test fun `the next look and the next first step check are the earliest of any variant`() {
        assertEquals(now - 1, mixed.nextDueAt())
        assertEquals(now - 3_000, mixed.nextStepCheckAt())
        assertNull(ShadowBook().nextDueAt())
        assertNull(ShadowBook().nextStepCheckAt())
        val idle = ShadowBook(mapOf("steps60" to ShadowVariantBook(listOf(plain)), "hybrid" to ShadowVariantBook()))
        assertNull(idle.nextDueAt())
        assertNull(idle.nextStepCheckAt())
        // Each is its own thing: a look without a step check, and a step check without a look.
        assertEquals(now + 7, ShadowBook(mapOf("activity" to ShadowVariantBook(listOf(plain), dueAt = now + 7))).nextDueAt())
        assertNull(ShadowBook(mapOf("activity" to ShadowVariantBook(listOf(plain), dueAt = now + 7))).nextStepCheckAt())
        assertEquals(now + 50_000, ShadowBook(mapOf("activity" to ShadowVariantBook(listOf(dueLater)))).nextStepCheckAt())
    }

    /** Two variants, the earlier look at `dueAt` (null: no look coming at all), and the job as it was last enqueued. */
    private fun booked(dueAt: Long?, workAt: Long?) = ShadowBook(
        mapOf(
            "hybrid" to ShadowVariantBook(listOf(hold("b")), dueAt?.plus(90_000)),
            "steps60" to ShadowVariantBook(listOf(hold("a")), dueAt),
        ),
        workAt,
    )

    @Test fun `nothing due needs no job, whatever is known of one`() {
        assertFalse(ShadowBook().needsEnqueue(now))
        assertFalse(booked(null, null).needsEnqueue(now))
        assertFalse(booked(null, now + 5).needsEnqueue(now))
        assertFalse(booked(null, now - SHADOW_WORK_STALE_MS - 1).needsEnqueue(now))
    }

    @Test fun `something due and no job known needs one`() {
        assertTrue(booked(now + 60_000, null).needsEnqueue(now))
        assertTrue(booked(now - 60_000, null).needsEnqueue(now))
        // Only the later variant has a look coming: that is something due as well.
        assertTrue(ShadowBook(mapOf("steps60" to ShadowVariantBook(listOf(hold("a"))), "hybrid" to ShadowVariantBook(listOf(hold("b")), now + 5))).needsEnqueue(now))
    }

    @Test fun `a job later than the earliest look is enqueued again, one on time or sooner is left`() {
        val due = now + 60_000
        assertTrue(booked(due, due + 1).needsEnqueue(now))
        assertTrue(booked(due, due + 90_000).needsEnqueue(now)) // on time for the later variant only
        assertFalse(booked(due, due).needsEnqueue(now))
        assertFalse(booked(due, due - 1).needsEnqueue(now))
        // A job a little overdue is still coming.
        assertFalse(booked(due, now - 1_000).needsEnqueue(now))
        assertFalse(booked(now - 1_000, now - 1_000).needsEnqueue(now))
    }

    @Test fun `a job that should have run more than thirty minutes ago is taken for lost`() {
        val due = now + 60_000
        assertFalse(booked(due, now - SHADOW_WORK_STALE_MS).needsEnqueue(now))
        assertTrue(booked(due, now - SHADOW_WORK_STALE_MS - 1).needsEnqueue(now))
        assertTrue(booked(now - SHADOW_WORK_STALE_MS - 5, now - SHADOW_WORK_STALE_MS - 5).needsEnqueue(now))
    }

    @Test fun `scheduling sets the job to the earliest look, and to none when no look is coming`() {
        assertEquals(booked(now + 60_000, now + 60_000), booked(now + 60_000, null).scheduled())
        assertEquals(booked(now + 60_000, now + 60_000), booked(now + 60_000, now - 9).scheduled())
        assertEquals(booked(now + 60_000, now + 60_000), booked(now + 60_000, now + 120_000).scheduled())
        assertEquals(booked(null, null), booked(null, now).scheduled())
        assertEquals(ShadowBook(), ShadowBook(workAt = now).scheduled())
        assertEquals(mixed.copy(workAt = now - 1), mixed.scheduled())
        // Once scheduled the job is never later than the earliest look.
        assertFalse(booked(now + 60_000, null).scheduled().needsEnqueue(now))
        assertFalse(mixed.scheduled().needsEnqueue(now))
    }

    @Test fun `after a failed pass the job is set to the time given, and to none when no look is coming`() {
        val retryAt = now + 60_000
        assertEquals(booked(now - 5_000, retryAt), booked(now - 5_000, now - 5_000).scheduledAt(retryAt))
        assertEquals(booked(now + 10 * 60_000, retryAt), booked(now + 10 * 60_000, null).scheduledAt(retryAt))
        assertEquals(mixed.copy(workAt = retryAt), mixed.scheduledAt(retryAt))
        // The looks themselves stay where they are.
        assertEquals(mixed.variants, mixed.scheduledAt(retryAt).variants)
        assertEquals(booked(null, null), booked(null, now).scheduledAt(retryAt))
        assertNull(ShadowBook().scheduledAt(retryAt).workAt)
        assertNull(ShadowBook(workAt = now).scheduledAt(retryAt).workAt)
    }

    // ---- what a pass leaves for a variant ----

    private fun alert(p: PendingAlert) = ShadowVerdict(p, PendingDecision.ALERT)
    private fun drop(p: PendingAlert, reason: String = SHADOW_OUTSIDE) = ShadowVerdict(p, PendingDecision.DROP, dropReason = reason)
    private fun stay(p: PendingAlert, kept: PendingAlert = p) = ShadowVerdict(p, PendingDecision.RECHECK, kept = kept)

    private fun bookOf(holds: List<PendingAlert>, dueAt: Long?, variantId: String = "steps60") =
        ShadowBook(mapOf(variantId to ShadowVariantBook(holds, dueAt)))

    @Test fun `the worker's pass sets the next look anew, three minutes on`() {
        val a = hold("a")
        val b = hold("b", stepBase = 1000, stepAt = now - 60_000)
        val keptB = b.copy(stepBase = 1003, stepAt = now)
        val after = bookOf(listOf(a, b, hold("c")), dueAt = now - 4_000).commitWorkerPass("steps60", ShadowPassResult(listOf(alert(a), stay(b, keptB))), now)
        assertEquals(ShadowVariantBook(listOf(keptB, hold("c")), dueAt = now + RECHECK_DELAY_MS), after.variants["steps60"])
        // From when the pass is committed, not from when the look was due.
        val late = bookOf(listOf(a), dueAt = now - 10 * 60_000).commitWorkerPass("steps60", ShadowPassResult(listOf(stay(a))), now)
        assertEquals(ShadowVariantBook(listOf(a), dueAt = now + RECHECK_DELAY_MS), late.variants["steps60"])
    }

    @Test fun `a pass that found nothing ready still sets the next look, so that it is not left in the past`() {
        // The worker comes right behind a first step check that kept the hold: its new step window is a second old.
        val justChecked = hold("a", stepBase = 1003, stepAt = now - 1_000)
        assertFalse(readyForRecheck(justChecked, now))
        val after = bookOf(listOf(justChecked), dueAt = now - 1_000).commitWorkerPass("steps60", ShadowPassResult(), now)
        assertEquals(ShadowVariantBook(listOf(justChecked), dueAt = now + RECHECK_DELAY_MS), after.variants["steps60"])
        assertEquals(emptyList<String>(), after.dueVariants(now))
    }

    @Test fun `the worker's next look is at a first step check that is still waiting, when that is sooner`() {
        val waiting = hold("a", since = now - 20_000, stepBase = 1000, stepAt = now - 20_000, stepCheckAt = now + 40_000)
        val other = hold("b")
        val after = bookOf(listOf(other, waiting), dueAt = now).commitWorkerPass("steps60", ShadowPassResult(listOf(stay(other))), now)
        assertEquals(now + 40_000, after.variants["steps60"]?.dueAt)
        assertEquals(listOf(other, waiting), after.holdsOf("steps60"))
        // A first check that is overdue (the service did not take it): at once.
        val overdue = waiting.copy(stepCheckAt = now - 5_000)
        assertEquals(now, bookOf(listOf(overdue), dueAt = now - 5_000).commitWorkerPass("steps60", ShadowPassResult(), now).variants["steps60"]?.dueAt)
        // One further off than three minutes cannot be made by a hold, but the look is three minutes on at most.
        val far = waiting.copy(stepCheckAt = now + 10 * 60_000)
        assertEquals(now + RECHECK_DELAY_MS, bookOf(listOf(far), dueAt = now).commitWorkerPass("steps60", ShadowPassResult(), now).variants["steps60"]?.dueAt)
        // Whatever the pass leaves is what the real worker's own rule says of it.
        for (left in listOf(listOf(other, waiting), listOf(overdue), listOf(far), listOf(other)))
            assertEquals(now + nextRecheckDelayMs(left, now)!!, bookOf(left, dueAt = now).commitWorkerPass("steps60", ShadowPassResult(), now).variants["steps60"]?.dueAt)
    }

    @Test fun `when the worker's pass leaves no hold there is no next look`() {
        val a = hold("a")
        val b = hold("b")
        val ended = bookOf(listOf(a, b), dueAt = now).commitWorkerPass("steps60", ShadowPassResult(listOf(alert(a), drop(b))), now)
        assertEquals(emptyList<PendingAlert>(), ended.holdsOf("steps60"))
        assertNull(ended.variants["steps60"]?.dueAt)
        assertNull(ended.nextDueAt())
        // A look that was due with nothing held (the first step check ended the hold): cleared, not left in the past.
        val nothing = bookOf(emptyList(), dueAt = now - 500).commitWorkerPass("steps60", ShadowPassResult(), now)
        assertEquals(emptyList<PendingAlert>(), nothing.holdsOf("steps60"))
        assertNull(nothing.variants["steps60"]?.dueAt)
        assertEquals(emptyList<String>(), nothing.dueVariants(now + 60 * 60_000))
        // A variant the book does not have at all.
        val absent = ShadowBook().commitWorkerPass("hybrid", ShadowPassResult(), now)
        assertEquals(emptyList<PendingAlert>(), absent.holdsOf("hybrid"))
        assertNull(absent.variants["hybrid"]?.dueAt)
        assertEquals(ShadowBook(), absent.withoutUnknownVariants())
    }

    @Test fun `the first step check leaves a look that is already coming where it is`() {
        val checked = hold("a", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val kept = checked.copy(stepBase = 1003, stepAt = now, stepCheckAt = null)
        // Still held: the worker that was enqueued with the hold is still coming.
        val still = bookOf(listOf(checked), dueAt = now).commitStepPass("steps60", ShadowPassResult(listOf(stay(checked, kept))), now)
        assertEquals(ShadowVariantBook(listOf(kept), dueAt = now), still.variants["steps60"])
        val later = bookOf(listOf(checked), dueAt = now + 100_000).commitStepPass("steps60", ShadowPassResult(listOf(stay(checked, kept))), now)
        assertEquals(now + 100_000, later.variants["steps60"]?.dueAt)
        val overdue = bookOf(listOf(checked), dueAt = now - 100_000).commitStepPass("steps60", ShadowPassResult(listOf(stay(checked, kept))), now)
        assertEquals(now - 100_000, overdue.variants["steps60"]?.dueAt)
    }

    @Test fun `the first step check leaves the coming look even when it ended every hold`() {
        val checked = hold("a", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        for (verdict in listOf(alert(checked), drop(checked), drop(checked, SHADOW_EXPIRED))) {
            val after = bookOf(listOf(checked), dueAt = now + 500).commitStepPass("steps60", ShadowPassResult(listOf(verdict)), now)
            assertEquals(ShadowVariantBook(emptyList(), dueAt = now + 500), after.variants["steps60"], verdict.toString())
            // The job comes, finds nothing, and then there is no further look.
            assertEquals(listOf("steps60"), after.dueVariants(now + 500))
            assertNull(after.commitWorkerPass("steps60", ShadowPassResult(), now + 500).variants["steps60"]?.dueAt)
        }
    }

    @Test fun `with no look coming the first step check sets one, if a hold remains`() {
        val checked = hold("a", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val kept = checked.copy(stepBase = 1003, stepAt = now, stepCheckAt = null)
        val still = bookOf(listOf(checked), dueAt = null).commitStepPass("steps60", ShadowPassResult(listOf(stay(checked, kept))), now)
        assertEquals(ShadowVariantBook(listOf(kept), dueAt = now + RECHECK_DELAY_MS), still.variants["steps60"])
        // Another first check is still waiting: the look is at that one.
        val waiting = hold("b", since = now - 20_000, stepBase = 1000, stepAt = now - 20_000, stepCheckAt = now + 40_000)
        val both = bookOf(listOf(checked, waiting), dueAt = null).commitStepPass("steps60", ShadowPassResult(listOf(stay(checked, kept))), now)
        assertEquals(ShadowVariantBook(listOf(kept, waiting), dueAt = now + 40_000), both.variants["steps60"])
        // Nothing remains: no look.
        val ended = bookOf(listOf(checked), dueAt = null).commitStepPass("steps60", ShadowPassResult(listOf(alert(checked))), now)
        assertEquals(emptyList<PendingAlert>(), ended.holdsOf("steps60"))
        assertNull(ended.variants["steps60"]?.dueAt)
    }

    @Test fun `what is done for one variant touches neither another variant nor the job`() {
        val a = hold("a", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val others = mapOf(
            "activity" to ShadowVariantBook(listOf(hold("x"), a), dueAt = now - 1),
            "activity-poll" to ShadowVariantBook(dueAt = now + 5),
            "hybrid" to ShadowVariantBook(listOf(a)),
        )
        val book = ShadowBook(others + ("steps60" to ShadowVariantBook(listOf(a), dueAt = now - 10)), workAt = now + 77)
        val pass = ShadowPassResult(listOf(alert(a)))
        val changed = listOf(
            "a new hold" to book.withHold("steps60", hold("n", since = now), now, RECHECK_DELAY_MS),
            "a hold of a held group" to book.withHold("steps60", hold("a", since = now, regionId = "a-2"), now, STEP_CHECK_DELAY_MS),
            "the worker's pass" to book.commitWorkerPass("steps60", pass, now),
            "the worker's pass with nothing ready" to book.commitWorkerPass("steps60", ShadowPassResult(), now),
            "the first step check" to book.commitStepPass("steps60", pass, now),
        )
        for ((what, after) in changed) {
            assertEquals(others, after.variants - "steps60", what)
            assertEquals(now + 77, after.workAt, what)
            assertNotEquals(book.variants["steps60"], after.variants["steps60"], what)
        }
        // A variant that was not there before is added next to the others.
        val added = book.withHold("removed-variant", hold("n"), now, RECHECK_DELAY_MS)
        assertEquals(book.variants, added.variants - "removed-variant")
        assertEquals(now + 77, added.workAt)
    }

    @Test fun `variants that are no longer on the list and entries with nothing in them are left out`() {
        val holdsOnly = ShadowVariantBook(listOf(hold("a")))
        val lookOnly = ShadowVariantBook(dueAt = now)
        val book = ShadowBook(
            mapOf(
                "steps60" to holdsOnly,
                "activity" to ShadowVariantBook(),
                "activity-poll" to lookOnly,
                "hybrid" to ShadowVariantBook(emptyList(), null),
                "removed-variant" to ShadowVariantBook(listOf(hold("r")), dueAt = now),
            ),
            workAt = now,
        )
        assertEquals(ShadowBook(mapOf("steps60" to holdsOnly, "activity-poll" to lookOnly), workAt = now), book.withoutUnknownVariants())
        assertEquals(mixed, mixed.withoutUnknownVariants())
        assertEquals(ShadowBook(), ShadowBook().withoutUnknownVariants())
        // A look that only a removed variant had is gone with it.
        val onlyRemoved = ShadowBook(mapOf("removed-variant" to ShadowVariantBook(listOf(hold("r")), dueAt = now)))
        assertNull(onlyRemoved.withoutUnknownVariants().nextDueAt())
        assertFalse(onlyRemoved.withoutUnknownVariants().needsEnqueue(now))
    }

    // ---- the next look against the real job, event by event ----

    /** The real unique work "recheck" as WorkManager keeps it: one run waiting at most. */
    private class UniqueWork {
        var runAt: Long? = null

        /** `ExistingWorkPolicy.KEEP` (a new hold, the step check service): a run that is already waiting stays. */
        fun keep(now: Long, delayMs: Long) {
            if (runAt == null) runAt = now + delayMs
        }

        /** The worker ran: that run is used up, and what it enqueues itself (`APPEND_OR_REPLACE`) is the next one, if any. */
        fun ran(now: Long, nextDelayMs: Long?) {
            runAt = nextDelayMs?.let { now + it }
        }
    }

    /** What `PendingRecheck.check` leaves of the real held alerts under the step rules, with the app closed. */
    private fun realPass(held: List<PendingAlert>, fix: Fix?, at: Long, m: MotionReading): List<PendingAlert> = held.mapNotNull { p ->
        if (!readyForRecheck(p, at)) p
        else when (StepsPolicy.recheck(p, fix, at, false, m)) {
            PendingDecision.RECHECK -> StepsPolicy.afterRecheck(p, at, m).copy(stepCheckAt = null)
            PendingDecision.ALERT, PendingDecision.DROP -> null
        }
    }

    /**
     * The real side (the held alerts and the unique work, as `GeofenceWorker.hold`, `StepCheckService` and
     * `RecheckWorker` drive them) next to one variant of the book, through the same events.
     */
    private inner class Timeline(val variantId: String, start: ShadowBook = ShadowBook()) {
        val work = UniqueWork()
        var real = emptyList<PendingAlert>()
        var book = start
        private val countingSince = now - 10 * 60_000

        private fun read(steps: Long) = MotionReading(steps = steps, stepsSinceMs = countingSince)

        private fun same(what: String) {
            assertEquals(work.runAt, book.variants[variantId]?.dueAt, "$what: the next look")
            assertEquals(real, book.holdsOf(variantId), "$what: the holds")
        }

        /** A slow arrival: held for a step check a minute later (`GeofenceWorker.hold`, KEEP with that minute). */
        fun enter(at: Long, steps: Long) {
            val p = heldAlert("place-1", spot.latitude, spot.longitude, at, steps, STEP_CHECK_DELAY_MS, Trace(eventId = "event-$at", regionId = "place-1"))
            real = mergePending(real, p)
            work.keep(at, STEP_CHECK_DELAY_MS)
            book = book.withHold(variantId, p, at, STEP_CHECK_DELAY_MS)
            same("entry at +${at - now}")
        }

        /** The service's first step check: the holds are looked at, then KEEP with the worker's own delay. */
        fun stepCheck(at: Long, steps: Long, fix: Fix? = null) {
            assertEquals(listOf(variantId), book.stepCheckVariants(at), "a first step check is due at +${at - now}")
            real = realPass(real, fix, at, read(steps))
            nextRecheckDelayMs(real, at)?.let { work.keep(at, it) }
            book = book.commitStepPass(variantId, shadowRecheckPass(book.holdsOf(variantId), StepsPolicy, fix, at, false, read(steps)), at)
            same("step check at +${at - now}")
        }

        /** The worker's run: the holds are looked at, then APPEND_OR_REPLACE with what is left, or nothing. */
        fun worker(at: Long, steps: Long, fix: Fix? = null) {
            assertTrue(work.runAt!! <= at, "the real job is due at +${at - now}")
            assertTrue(variantId in book.dueVariants(at), "the variant is due at +${at - now}")
            real = realPass(real, fix, at, read(steps))
            work.ran(at, nextRecheckDelayMs(real, at))
            book = book.commitWorkerPass(variantId, shadowRecheckPass(book.holdsOf(variantId), StepsPolicy, fix, at, false, read(steps)), at)
            same("worker at +${at - now}")
        }
    }

    @Test fun `a variant's next look is when the real recheck job would run next, event by event`() {
        // Another variant and the job's own time are in the book all along, and stay as they are.
        val other = ShadowVariantBook(listOf(hold("x")), dueAt = now + 12_345)
        val t = Timeline("steps60", ShadowBook(mapOf("activity" to other), workAt = now + 999))

        t.enter(now, steps = 1000)
        assertEquals(now + STEP_CHECK_DELAY_MS, t.work.runAt)

        // The minute is over: three steps, so the hold stays. The job enqueued with the hold is still waiting (KEEP).
        val firstCheck = now + STEP_CHECK_DELAY_MS
        t.stepCheck(firstCheck, steps = 1003)
        assertEquals(firstCheck, t.work.runAt)
        assertNull(t.real.single().stepCheckAt)

        // That job runs a second behind the check. Nothing is ready (the new step window is a second old), yet the next
        // look is set three minutes on: the real worker schedules it whether or not it found anything.
        t.worker(firstCheck + 1_000, steps = 1003)
        val secondRun = firstCheck + 1_000 + RECHECK_DELAY_MS
        assertEquals(secondRun, t.work.runAt)

        // Twenty seconds before that run the same place is entered again: folded into the hold, whose first step check
        // is now in the future. The job stays where it is (KEEP).
        t.enter(secondRun - 20_000, steps = 1010)
        assertEquals(secondRun, t.work.runAt)
        assertEquals(secondRun + 40_000, t.real.single().stepCheckAt)
        assertEquals(now, t.real.single().since)

        // The run comes: the hold is not ready, and the next look is at its first step check, 40 seconds on.
        t.worker(secondRun, steps = 1010)
        assertEquals(secondRun + 40_000, t.work.runAt)

        // That check: two steps, the hold stays, and the job that is waiting for the same moment stays too.
        t.stepCheck(secondRun + 40_000, steps = 1012)
        assertEquals(secondRun + 40_000, t.work.runAt)

        // The job, half a second behind: nothing ready again, three minutes on again.
        t.worker(secondRun + 40_500, steps = 1012)
        val thirdRun = secondRun + 40_500 + RECHECK_DELAY_MS
        assertEquals(thirdRun, t.work.runAt)

        // By then the user has walked, near the place: the alert goes out, nothing is held, and no further job is enqueued.
        t.worker(thirdRun, steps = 1500, fix = Fix(spot, 1f))
        assertTrue(t.real.isEmpty())
        assertNull(t.work.runAt)
        assertNull(t.book.nextStepCheckAt())

        assertEquals(other, t.book.variants["activity"])
        assertEquals(now + 999, t.book.workAt)
    }

    @Test fun `a first step check that ends the hold leaves the job to come and find nothing`() {
        val t = Timeline("hybrid")
        t.enter(now, steps = 1000)
        // A hundred steps in the minute and a slow position at the place: the alert goes out at the first check.
        t.stepCheck(now + STEP_CHECK_DELAY_MS, steps = 1100, fix = Fix(spot, 1f))
        assertTrue(t.real.isEmpty())
        assertEquals(now + STEP_CHECK_DELAY_MS, t.work.runAt) // the job enqueued with the hold is still waiting
        t.worker(now + STEP_CHECK_DELAY_MS + 200, steps = 1100)
        assertNull(t.work.runAt)

        // The next entry starts over: a new hold, a new job a minute on.
        val again = now + 10 * 60_000
        t.enter(again, steps = 2000)
        assertEquals(again + STEP_CHECK_DELAY_MS, t.work.runAt)
        assertEquals(again, t.real.single().since)
    }

    // ---- the holds after a pass ----

    @Test fun `holds that ended are taken out and holds that stay are swapped for what was kept`() {
        val a = hold("a")
        val b = hold("b", stepBase = 10, stepAt = now - 60_000, stepCheckAt = now)
        val c = hold("c")
        val d = hold("d", since = now - 5_000, stepBase = 10, stepAt = now - 5_000, stepCheckAt = now + 55_000) // was not ready
        val e = hold("e")
        val keptB = b.copy(stepBase = 15, stepAt = now, stepCheckAt = null)
        val pass = ShadowPassResult(listOf(alert(a), stay(b, keptB), drop(c), stay(e)))
        assertEquals(listOf(keptB, d, e), applyPass(listOf(a, b, c, d, e), pass))
        assertEquals(listOf(e, d, keptB), applyPass(listOf(e, d, c, b, a), pass)) // in the order they are held now
        assertEquals(emptyList<PendingAlert>(), applyPass(listOf(a, c), pass))
        assertEquals(emptyList<PendingAlert>(), applyPass(emptyList(), pass))
    }

    @Test fun `a pass with no verdict leaves the holds as they are`() {
        val held = listOf(hold("a"), hold("b", stepBase = 10, stepAt = now, stepCheckAt = now + 60_000))
        assertEquals(held, applyPass(held, ShadowPassResult()))
        assertEquals(held, applyPass(held, ShadowPassResult(fixAsked = true)))
    }

    @Test fun `a hold folded in while the pass was deciding stays as it is, and so does a hold of a new group`() {
        val a = hold("a")
        val b = hold("b", stepBase = 10, stepAt = now - 60_000, stepCheckAt = now)
        val c = hold("c")
        val keptB = b.copy(stepBase = 15, stepAt = now, stepCheckAt = null)
        val pass = ShadowPassResult(listOf(alert(a), stay(b, keptB), drop(c, SHADOW_EXPIRED)))

        // While the pass waited for a position: `a` and `b` were entered again, and a new group came in.
        val a2 = mergePending(listOf(a), hold("a", since = now, regionId = "a-2")).single()
        val b2 = mergePending(listOf(b), hold("b", since = now, stepBase = 12, stepAt = now, stepCheckAt = now + 60_000, regionId = "b-2")).single()
        val fresh = hold("new", since = now)
        assertNotEquals(a, a2)
        assertNotEquals(b, b2)

        // The alert that ended was `a` as it was: the hold that is there now is another one, and it is not ended with it.
        assertEquals(listOf(a2, keptB, fresh), applyPass(listOf(a2, b, c, fresh), pass))
        // Nor is what was kept of `b` put in the place of the hold that is there now.
        assertEquals(listOf(b2, fresh), applyPass(listOf(a, b2, c, fresh), pass))
        assertEquals(listOf(a2, b2, fresh), applyPass(listOf(a2, b2, fresh), pass))
        // A hold the pass decided on that is gone meanwhile is not brought back.
        assertEquals(listOf(fresh), applyPass(listOf(fresh), pass))
    }

    // ---- one pass over a variant's holds ----

    @Test fun `only the holds that are ready get a verdict, in the order they are held`() {
        val ready = hold("a")
        val waiting = hold("b", since = now - 20_000, stepBase = 1000, stepAt = now - 20_000, stepCheckAt = now + 40_000)
        val past = hold("c", since = now - PENDING_MAX_MS - 1)
        val farOff = hold("d", at = elsewhere)
        val pass = shadowRecheckPass(listOf(ready, waiting, past, farOff), StepsPolicy, Fix(spot, 1f), now, onScreen = false, m = MotionReading())
        assertEquals(listOf(alert(ready), drop(past, SHADOW_EXPIRED), drop(farOff, SHADOW_OUTSIDE)), pass.verdicts)
        assertFalse(pass.fixAsked)
        assertEquals(ShadowPassResult(), shadowRecheckPass(listOf(waiting), StepsPolicy, Fix(spot, 1f), now, false, MotionReading()))
        assertEquals(ShadowPassResult(), shadowRecheckPass(emptyList(), StepsPolicy, Fix(spot, 1f), now, false, MotionReading()))
    }

    @Test fun `a hold that stays is kept as the rules leave it, with its first step check done`() {
        val checked = hold("a", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val sitting = MotionReading(steps = 1003, stepsSinceMs = now - 61_000)
        // The step rules: the next step window starts from this reading.
        assertEquals(
            listOf(stay(checked, checked.copy(stepBase = 1003, stepAt = now, stepCheckAt = null))),
            shadowRecheckPass(listOf(checked), StepsPolicy, null, now, false, sitting).verdicts,
        )
        // The activity rules leave the step window alone; the first check is done all the same.
        assertEquals(
            listOf(stay(checked, checked.copy(stepCheckAt = null))),
            shadowRecheckPass(listOf(checked), ActivityPolicy, null, now, false, act(MotionState.VEHICLE)).verdicts,
        )
        // Hybrid moves the step window on whichever rules decided.
        assertEquals(
            listOf(stay(checked, checked.copy(stepBase = 1003, stepAt = now, stepCheckAt = null))),
            shadowRecheckPass(listOf(checked), HybridPolicy, null, now, false, act(MotionState.VEHICLE).copy(steps = 1003, stepsSinceMs = now - 61_000)).verdicts,
        )
        // The open app: an alert that is due waits, and the hold stays as it is.
        val plainHold = hold("b")
        assertEquals(listOf(stay(plainHold)), shadowRecheckPass(listOf(plainHold), StepsPolicy, Fix(spot, 1f), now, onScreen = true, m = MotionReading()).verdicts)
    }

    // ---- every variant's pass on the same inputs ----

    @Test fun `on the same inputs each variant decides by its own reading and its own rules`() {
        // The transition reports say vehicle, the one-minute reports say walking, and the user is at the place, slow.
        val h = hold("a")
        val book = ShadowBook(ids.associateWith { ShadowVariantBook(listOf(h), dueAt = now) })
        val i = MotionInputs(readAtMs = now, steps = 4321, stepsSinceMs = now - 61_000, transitions = act(MotionState.VEHICLE), poll = act(MotionState.WALKING))
        val passes = shadowPasses(book, ids, i, Fix(spot, 1f), onScreen = false)
        assertEquals(
            mapOf(
                // No step window on this hold, so the position decides.
                "steps60" to ShadowPassResult(listOf(alert(h)), fixAsked = true),
                // Still riding, the transition reports say: no position needed.
                "activity" to ShadowPassResult(listOf(stay(h)), fixAsked = false),
                "activity-poll" to ShadowPassResult(listOf(alert(h)), fixAsked = true),
                "hybrid" to ShadowPassResult(listOf(stay(h, h.copy(stepBase = 4321, stepAt = now))), fixAsked = false),
            ),
            passes,
        )
        // The two OS states the other way round: the two activity variants change places.
        val swapped = shadowPasses(book, ids, i.copy(transitions = i.poll, poll = i.transitions), Fix(spot, 1f), onScreen = false)
        assertEquals(listOf(PendingDecision.ALERT), swapped.getValue("activity").verdicts.map { it.decision })
        assertEquals(listOf(PendingDecision.RECHECK), swapped.getValue("activity-poll").verdicts.map { it.decision })
        assertEquals(listOf(PendingDecision.ALERT), swapped.getValue("hybrid").verdicts.map { it.decision })
    }

    @Test fun `the time of the pass is when the inputs were read`() {
        val waiting = hold("a", since = now - 20_000, stepBase = 4300, stepAt = now - 20_000, stepCheckAt = now + 40_000)
        val book = bookOf(listOf(waiting), dueAt = now)
        fun at(readAtMs: Long) = shadowPasses(book, listOf("steps60"), MotionInputs(readAtMs, steps = 4303, stepsSinceMs = now - 600_000), null, false).getValue("steps60")
        assertEquals(ShadowPassResult(), at(now + 39_999))
        val due = now + 40_000
        assertEquals(ShadowPassResult(listOf(stay(waiting, waiting.copy(stepBase = 4303, stepAt = due, stepCheckAt = null)))), at(due))
    }

    @Test fun `a variant whose ready holds need no position is given none, even when one is there`() {
        // Three steps in the minute on a counter that was on throughout: still sitting, whatever a position would say.
        val sitting = hold("a", stepBase = 4318, stepAt = now - 60_000, stepCheckAt = now)
        val i = MotionInputs(now, steps = 4321, stepsSinceMs = now - 61_000)
        val farOff = Fix(elsewhere, 1f)
        val alone = shadowPasses(bookOf(listOf(sitting), dueAt = now), listOf("steps60"), i, farOff, onScreen = false).getValue("steps60")
        assertEquals(ShadowPassResult(listOf(stay(sitting, sitting.copy(stepBase = 4321, stepAt = now, stepCheckAt = null))), fixAsked = false), alone)
        assertEquals(shadowRecheckPass(listOf(sitting), StepsPolicy, null, now, false, i.readingFor("steps60")).verdicts, alone.verdicts)

        // One more hold, without a step window: that one needs a position, so the variant is given it.
        val windowless = hold("b")
        val both = shadowPasses(bookOf(listOf(sitting, windowless), dueAt = now), listOf("steps60"), i, farOff, onScreen = false).getValue("steps60")
        assertTrue(both.fixAsked)
        assertEquals(listOf(stay(sitting, sitting.copy(stepBase = 4321, stepAt = now, stepCheckAt = null)), drop(windowless, SHADOW_OUTSIDE)), both.verdicts)

        // A hold that needs a position but is not ready does not count.
        val notReady = hold("c", since = now - 5_000, stepBase = 4321, stepAt = now - 5_000, stepCheckAt = now + 55_000)
        assertFalse(shadowPasses(bookOf(listOf(sitting, notReady), dueAt = now), listOf("steps60"), i, farOff, false).getValue("steps60").fixAsked)
        // Asked for, even when none came: the hold waits, and its step window starts from this reading.
        assertEquals(
            ShadowPassResult(listOf(stay(windowless, windowless.copy(stepBase = 4321, stepAt = now))), fixAsked = true),
            shadowPasses(bookOf(listOf(windowless), dueAt = now), listOf("steps60"), i, null, false).getValue("steps60"),
        )
    }

    @Test fun `every variant asked for is in the result, one with nothing ready with an empty pass`() {
        val waiting = hold("a", since = now - 5_000, stepBase = 4321, stepAt = now - 5_000, stepCheckAt = now + 55_000)
        val book = ShadowBook(mapOf("steps60" to ShadowVariantBook(listOf(waiting), dueAt = now), "activity" to ShadowVariantBook(dueAt = now)))
        val passes = shadowPasses(book, ids + "removed-variant", MotionInputs(now, steps = 4321, stepsSinceMs = now - 61_000), Fix(spot, 1f), onScreen = false)
        assertEquals((ids + "removed-variant").toSet(), passes.keys)
        for ((v, pass) in passes) assertEquals(ShadowPassResult(), pass, v)
        // Only the variants asked for.
        val full = ShadowBook(ids.associateWith { ShadowVariantBook(listOf(hold("a")), dueAt = now) })
        assertEquals(setOf("activity", "hybrid"), shadowPasses(full, listOf("hybrid", "activity"), MotionInputs(now), null, false).keys)
        assertEquals(emptyMap<String, ShadowPassResult>(), shadowPasses(full, emptyList(), MotionInputs(now), null, false))
    }

    @Test fun `each variant's pass is its own rules on its own reading, with the position only when it needs one`() {
        val windowed = hold("w", stepBase = 4300, stepAt = now - 60_000, stepCheckAt = now)
        val windowless = hold("p")
        val waiting = hold("x", since = now - 5_000, stepBase = 4320, stepAt = now - 5_000, stepCheckAt = now + 55_000)
        val past = hold("o", since = now - PENDING_MAX_MS - 1)
        val books = listOf(
            ShadowBook(ids.associateWith { ShadowVariantBook(listOf(windowed, windowless, waiting, past), dueAt = now) }),
            ShadowBook(ids.associateWith { ShadowVariantBook(listOf(windowed), dueAt = now) }),
            ShadowBook(ids.associateWith { ShadowVariantBook(listOf(waiting), dueAt = now) }),
            ShadowBook(mapOf("steps60" to ShadowVariantBook(listOf(windowed)), "hybrid" to ShadowVariantBook(listOf(windowless, past)))),
            ShadowBook(),
        )
        val counting = now - 10 * 60_000
        val read = listOf(
            MotionInputs(now, steps = 4321, stepsSinceMs = counting, transitions = act(MotionState.VEHICLE), poll = act(MotionState.WALKING)),
            MotionInputs(now, steps = 4302, stepsSinceMs = counting, transitions = act(MotionState.WALKING), poll = act(MotionState.STILL)),
            MotionInputs(now, steps = 4302, stepsSinceMs = counting),
            MotionInputs(now, steps = 4321, stepsSinceMs = counting),
            MotionInputs(now, transitions = act(MotionState.STILL), poll = act(MotionState.VEHICLE, ageS = ACTIVITY_MAX_AGE_MS / 1000 + 1)),
            MotionInputs(now),
        )
        val fixes = listOf(null, Fix(spot, 1f), Fix(spot, 6f), Fix(elsewhere, 1f))
        val wanted = ids + "removed-variant"
        val asks = mutableSetOf<Boolean>()
        for (book in books) for (i in read) for (fix in fixes) for (onScreen in listOf(false, true)) {
            val passes = shadowPasses(book, wanted, i, fix, onScreen)
            assertEquals(wanted.toSet(), passes.keys)
            for (v in wanted) {
                val what = "$v, $i, fix=${fix?.speed}, onScreen=$onScreen, ${book.holdsOf(v).map { it.group }}"
                val holds = book.holdsOf(v)
                val m = i.readingFor(v)
                val policy = motionPolicyOf(v)
                val asked = holds.filter { readyForRecheck(it, now) }.any { policy.needsPosition(it, now, m) }
                assertEquals(shadowRecheckPass(holds, policy, if (asked) fix else null, now, onScreen, m).copy(fixAsked = asked), passes[v], what)
                if (holds.any { readyForRecheck(it, now) }) asks += asked
            }
        }
        assertEquals(setOf(true, false), asks)
    }

    // ---- the line of a recheck ----

    /** Held a minute ago with the counter at 1000, at [spot]. */
    private val windowHold = hold("a", stepBase = 1000, stepAt = now - 60_000)

    /** Twelve steps since, on a counter that was on a second before the hold. */
    private val walked = MotionReading(steps = 1012, stepsSinceMs = now - 61_000)

    @Test fun `without a position asked for the line says fix skip`() {
        assertEquals("steps=1012;counting=61s;rate=12.00;fix=skip", shadowRecheckLine(walked, now, windowHold, null, fixAsked = false))
        // Not asked for is what counts, even if a position is handed over.
        assertEquals(
            "steps=1012;counting=61s;rate=12.00;fix=skip",
            shadowRecheckLine(walked, now, windowHold, Fix(spot, 6.14f, timeMs = now - 3_000, accuracyM = 8f), fixAsked = false),
        )
        assertEquals("activity=vehicle;age=5s;since=600s;fix=skip", shadowRecheckLine(act(MotionState.VEHICLE), now, windowHold, null, fixAsked = false))
    }

    @Test fun `a position asked for that did not come says fix none`() {
        assertEquals("steps=1012;counting=61s;rate=12.00;fix=none", shadowRecheckLine(walked, now, windowHold, null, fixAsked = true))
        assertEquals("activity=walking;age=5s;since=600s;fix=none", shadowRecheckLine(act(MotionState.WALKING), now, windowHold, null, fixAsked = true))
    }

    @Test fun `a position that came is written as its age, accuracy, speed and distance to the held place`() {
        val fix = Fix(spot, 6.14f, timeMs = now - 3_000, elapsedMs = 5, accuracyM = 8f)
        assertEquals("steps=1012;counting=61s;rate=12.00;fix_age=3s;acc=8;speed=6.14;dist=0m", shadowRecheckLine(walked, now, windowHold, fix, fixAsked = true))
        // 0.001 of a degree of latitude away: 111 metres.
        val near = Coords(spot.latitude + 0.001, spot.longitude)
        assertEquals(111, distanceMeters(near, spot).toInt())
        assertTrue(distanceMeters(near, spot) < 111.4)
        assertEquals(
            "steps=1012;counting=61s;rate=12.00;fix_age=10s;acc=25;speed=0.00;dist=111m",
            shadowRecheckLine(walked, now, windowHold, Fix(near, 0f, timeMs = now - 10_000, accuracyM = 25f), fixAsked = true),
        )
    }

    @Test fun `what is not known of a position is left out`() {
        val reading = act(MotionState.WALKING)
        val read = "activity=walking;age=5s;since=600s"
        assertEquals("$read;dist=0m", shadowRecheckLine(reading, now, windowHold, Fix(spot, null), fixAsked = true))
        assertEquals("$read;speed=1.50;dist=0m", shadowRecheckLine(reading, now, windowHold, Fix(spot, 1.5f), fixAsked = true))
        assertEquals("$read;fix_age=10s;dist=0m", shadowRecheckLine(reading, now, windowHold, Fix(spot, null, timeMs = now - 10_000), fixAsked = true))
        assertEquals("$read;acc=12;dist=0m", shadowRecheckLine(reading, now, windowHold, Fix(spot, null, accuracyM = 12f), fixAsked = true))
        assertEquals("$read;fix_age=0s;acc=12;dist=0m", shadowRecheckLine(reading, now, windowHold, Fix(spot, null, timeMs = now, accuracyM = 12f), fixAsked = true))
    }

    @Test fun `the rate is written only when it can be told, with two decimals`() {
        // Seven steps in 45 seconds.
        val shorter = hold("a", stepBase = 1000, stepAt = now - 45_000)
        assertEquals("steps=1007;counting=61s;rate=9.33;fix=skip", shadowRecheckLine(MotionReading(steps = 1007, stepsSinceMs = now - 61_000), now, shorter, null, false))
        // No step window on the hold.
        assertEquals("steps=1012;counting=61s;fix=none", shadowRecheckLine(walked, now, hold("b"), null, true))
        // A window too short to say anything.
        assertEquals("steps=1012;counting=61s;fix=none", shadowRecheckLine(walked, now, hold("c", stepBase = 1000, stepAt = now - 10_000), null, true))
        // Few steps on a counter that was switched on after the hold: nothing can be told.
        assertEquals("steps=1003;counting=30s;fix=none", shadowRecheckLine(MotionReading(steps = 1003, stepsSinceMs = now - 30_000), now, windowHold, null, true))
        // No steps read at all.
        assertEquals("activity=still;age=5s;since=600s;fix=skip", shadowRecheckLine(act(MotionState.STILL), now, windowHold, null, false))
    }

    @Test fun `with nothing read the line is the position part alone, with no none in front`() {
        assertEquals("fix=skip", shadowRecheckLine(MotionReading(), now, windowHold, null, fixAsked = false))
        assertEquals("fix=none", shadowRecheckLine(MotionReading(), now, windowHold, null, fixAsked = true))
        assertEquals("fix_age=3s;acc=8;speed=6.14;dist=0m", shadowRecheckLine(MotionReading(), now, windowHold, Fix(spot, 6.14f, timeMs = now - 3_000, accuracyM = 8f), fixAsked = true))
    }

    @Test fun `decimals in a recheck line keep their point on a phone whose language writes a comma`() {
        val shorter = hold("a", stepBase = 1000, stepAt = now - 45_000)
        val reading = MotionReading(steps = 1007, stepsSinceMs = now - 61_000)
        val fix = Fix(spot, 6.14f, timeMs = now - 3_000, accuracyM = 8f)
        val savedDefault = Locale.getDefault()
        val savedDisplay = Locale.getDefault(Locale.Category.DISPLAY)
        val savedFormat = Locale.getDefault(Locale.Category.FORMAT)
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("6,14", String.format("%.2f", 6.14f)) // German does write a comma, so the lines below prove something
            assertEquals("steps=1007;counting=61s;rate=9.33;fix_age=3s;acc=8;speed=6.14;dist=0m", shadowRecheckLine(reading, now, shorter, fix, fixAsked = true))
            val pass = ShadowPassResult(listOf(stay(shorter)), fixAsked = true)
            assertEquals(
                "steps=1007;counting=61s;rate=9.33;fix_age=3s;acc=8;speed=6.14;dist=0m",
                shadowPassRecords("steps60", pass, reading, now, fix, workerId = "worker", retry = 0).single().trace.motion,
            )
        } finally {
            Locale.setDefault(savedDefault)
            Locale.setDefault(Locale.Category.DISPLAY, savedDisplay)
            Locale.setDefault(Locale.Category.FORMAT, savedFormat)
        }
    }

    @Test fun `no number of a coordinate is in a recheck line`() {
        val held = hold("a", stepBase = 1000, stepAt = now - 60_000, at = elsewhere)
        val fixes = listOf(
            Fix(spot, 6.14f, timeMs = now - 3_000, elapsedMs = 5, accuracyM = 8f),
            Fix(elsewhere, null),
            Fix(Coords(elsewhere.latitude + 0.001, elsewhere.longitude), 1f, timeMs = now - 1_000, accuracyM = 30f),
        )
        for (fix in fixes) for (reading in listOf(MotionReading(), act(MotionState.WALKING))) for (asked in listOf(true, false)) {
            val line = shadowRecheckLine(reading, now, held, fix, asked)
            for (digits in coordinateDigits) assertFalse(digits in line, "$digits in $line")
        }
        // The distance is there, and it is the only thing that says where the fix was.
        assertEquals("dist=0m", shadowRecheckLine(MotionReading(), now, held, Fix(elsewhere, null), true))
        assertEquals("dist=111m", shadowRecheckLine(MotionReading(), now, held, Fix(Coords(elsewhere.latitude + 0.001, elsewhere.longitude), null), true))
    }

    // ---- the lines of a pass ----

    /** The trace of a line about a shadow hold made with [hold]. */
    private fun passTrace(p: PendingAlert, variantId: String, workerId: String?, retry: Int, motion: String? = null) = Trace(
        attemptId = "attempt-${p.group}", eventId = "event-${p.group}", regionId = p.regionId, reason = SHADOW_RECHECK_REASON,
        retry = retry, workerId = workerId, variant = variantId, motion = motion,
    )

    @Test fun `a pass is written hold by hold, the recheck first and then the alert or the drop`() {
        val a = hold("a")
        val b = hold("b", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val c = hold("c", since = now - PENDING_MAX_MS - 1)
        val d = hold("d", at = elsewhere)
        val keptB = b.copy(stepBase = 1003, stepAt = now, stepCheckAt = null)
        val pass = ShadowPassResult(listOf(alert(a), stay(b, keptB), drop(c, SHADOW_EXPIRED), drop(d, SHADOW_OUTSIDE)), fixAsked = true)
        val fix = Fix(spot, 1f, timeMs = now - 3_000, accuracyM = 8f)
        val m = MotionReading(steps = 1003, stepsSinceMs = now - 61_000)
        val records = shadowPassRecords("activity", pass, m, now, fix, workerId = "worker-1", retry = 2)

        fun recheck(p: PendingAlert, outcome: String) =
            ShadowRecord(SHADOW_RECHECK_EVENT, passTrace(p, "activity", "worker-1", 2, shadowRecheckLine(m, now, p, fix, true)), outcome)
        assertEquals(
            listOf(
                recheck(a, "alert"),
                ShadowRecord(SHADOW_ALERT_EVENT, passTrace(a, "activity", "worker-1", 2), SHADOW_WOULD_ALERT),
                recheck(b, "recheck"),
                recheck(c, "drop"),
                ShadowRecord(SHADOW_DROP_EVENT, passTrace(c, "activity", "worker-1", 2), SHADOW_EXPIRED),
                recheck(d, "drop"),
                ShadowRecord(SHADOW_DROP_EVENT, passTrace(d, "activity", "worker-1", 2), SHADOW_OUTSIDE),
            ),
            records,
        )
        // What the recheck lines say was read: each hold's own step rate, and the same position.
        assertEquals("steps=1003;counting=61s;fix_age=3s;acc=8;speed=1.00;dist=0m", records[0].trace.motion)
        assertEquals("steps=1003;counting=61s;rate=3.00;fix_age=3s;acc=8;speed=1.00;dist=0m", records[2].trace.motion)
        assertEquals(listOf("shadow_recheck", "shadow_alert", "shadow_recheck", "shadow_recheck", "shadow_drop", "shadow_recheck", "shadow_drop"), records.map { it.type })
        assertEquals(listOf("alert", "would_alert", "recheck", "drop", "expired", "drop", "outside_recheck_range"), records.map { it.outcome })
        // The variant is the one the pass was for, not the one the hold's stored trace names.
        assertTrue(records.all { it.trace.variant == "activity" && it.trace.reason == "shadow_recheck" && it.trace.workerId == "worker-1" && it.trace.retry == 2 })
        assertTrue(records.all { it.trace.location == null && it.trace.attribution == null })
        for (record in records) for (digits in coordinateDigits) assertFalse(digits in record.toString(), "$digits in $record")
    }

    @Test fun `a pass without a position asked for says fix skip on every recheck line`() {
        val a = hold("a", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val pass = ShadowPassResult(listOf(stay(a, a.copy(stepBase = 1003, stepAt = now, stepCheckAt = null))), fixAsked = false)
        val m = MotionReading(steps = 1003, stepsSinceMs = now - 61_000)
        val records = shadowPassRecords("steps60", pass, m, now, null, workerId = SHADOW_PROBE_WORKER_ID, retry = 0)
        assertEquals(
            listOf(ShadowRecord(SHADOW_RECHECK_EVENT, passTrace(a, "steps60", "speed-probe", 0, "steps=1003;counting=61s;rate=3.00;fix=skip"), "recheck")),
            records,
        )
        // Asked for and not come: none.
        val asked = shadowPassRecords("steps60", pass.copy(fixAsked = true), m, now, null, workerId = null, retry = 0)
        assertEquals("steps=1003;counting=61s;rate=3.00;fix=none", asked.single().trace.motion)
        assertNull(asked.single().trace.workerId)
    }

    @Test fun `a line takes the ids of the trace stored with the hold and nothing else of it`() {
        // A stored trace with more in it than a shadow hold's ever has: none of that may reach a line.
        val stored = Trace(
            attemptId = "attempt", eventId = "event", regionId = "b|key|7", reason = "geofence", retry = 9, workerId = "entry-worker",
            attribution = "attribution", location = LocationEvidence(spot.latitude, spot.longitude, timeMs = now, accuracyM = 9f, speedMps = 1f),
            variant = "hybrid", motion = "what the entry read",
        )
        val withTrace = hold("key", regionId = "b|key|7").copy(trace = stored)
        // A trace without a region, and no trace at all (an old entry): the region is the hold's own.
        val noRegion = hold("b").copy(trace = Trace(attemptId = "attempt-2", eventId = "event-2"))
        val noTrace = hold("c").copy(trace = null)
        val pass = ShadowPassResult(listOf(alert(withTrace), alert(noRegion), drop(noTrace)), fixAsked = false)
        val records = shadowPassRecords("hybrid", pass, MotionReading(), now, null, workerId = "worker", retry = 1)
        fun line(attemptId: String?, eventId: String?, regionId: String, motion: String? = null) = Trace(
            attemptId = attemptId, eventId = eventId, regionId = regionId, reason = SHADOW_RECHECK_REASON, retry = 1, workerId = "worker",
            variant = "hybrid", motion = motion,
        )
        assertEquals(
            listOf(
                line("attempt", "event", "b|key|7", "fix=skip"), line("attempt", "event", "b|key|7"),
                line("attempt-2", "event-2", "b", "fix=skip"), line("attempt-2", "event-2", "b"),
                line(null, null, "c", "fix=skip"), line(null, null, "c"),
            ),
            records.map { it.trace },
        )
        assertTrue(records.all { it.trace.location == null && it.trace.attribution == null })
    }

    @Test fun `a pass with no verdict writes nothing`() {
        assertEquals(emptyList<ShadowRecord>(), shadowPassRecords("steps60", ShadowPassResult(), MotionReading(), now, null, workerId = "worker", retry = 0))
        assertEquals(emptyList<ShadowRecord>(), shadowPassRecords("steps60", ShadowPassResult(fixAsked = true), walked, now, Fix(spot, 1f), workerId = "worker", retry = 0))
    }

    @Test fun `the lines of a pass that was really decided match what it decided`() {
        // Decided by the rules, then written: the outcomes on the lines are the verdicts'.
        val near = hold("a")
        val past = hold("b", since = now - PENDING_MAX_MS - 1)
        val farOff = hold("c", at = elsewhere)
        val sitting = hold("d", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val i = MotionInputs(now, steps = 1003, stepsSinceMs = now - 61_000)
        val fix = Fix(spot, 1f, timeMs = now - 2_000, accuracyM = 10f)
        val pass = shadowPasses(bookOf(listOf(near, past, farOff, sitting), dueAt = now), listOf("steps60"), i, fix, onScreen = false).getValue("steps60")
        val records = shadowPassRecords("steps60", pass, i.readingFor("steps60"), now, fix, workerId = "worker", retry = 0)
        assertEquals(
            listOf(
                "a" to "shadow_recheck/alert", "a" to "shadow_alert/would_alert",
                "b" to "shadow_recheck/drop", "b" to "shadow_drop/expired",
                "c" to "shadow_recheck/drop", "c" to "shadow_drop/outside_recheck_range",
                "d" to "shadow_recheck/recheck",
            ),
            records.map { it.trace.regionId to "${it.type}/${it.outcome}" },
        )
    }

    // ---- turning the record off ----

    @Test fun `turning the record off writes one drop for every hold of every variant`() {
        val a = hold("a")
        val b = hold("b", stepBase = 1000, stepAt = now - 60_000, stepCheckAt = now)
        val noTrace = hold("c").copy(trace = null)
        val book = ShadowBook(
            mapOf(
                "hybrid" to ShadowVariantBook(listOf(a), dueAt = now + 5),
                "steps60" to ShadowVariantBook(listOf(a, b), dueAt = now),
                "activity" to ShadowVariantBook(listOf(noTrace)),
                "activity-poll" to ShadowVariantBook(dueAt = now),
            ),
            workAt = now,
        )
        fun stopped(p: PendingAlert, variantId: String) = ShadowRecord(
            SHADOW_DROP_EVENT,
            Trace(attemptId = p.trace?.attemptId, eventId = p.trace?.eventId, regionId = p.regionId, reason = SHADOW_SWITCH_REASON, variant = variantId),
            SHADOW_SWITCHED_OFF,
        )
        val records = shadowStopRecords(book)
        assertEquals(4, records.size)
        assertEquals(
            setOf(stopped(a, "hybrid"), stopped(a, "steps60"), stopped(b, "steps60"), stopped(noTrace, "activity")),
            records.toSet(),
        )
        assertTrue(records.all { it.type == "shadow_drop" && it.outcome == "switched_off" && it.trace.reason == "shadow_switch" })
        assertTrue(records.all { it.trace.workerId == null && it.trace.motion == null && it.trace.location == null && it.trace.attribution == null })
        for (record in records) for (digits in coordinateDigits) assertFalse(digits in record.toString(), "$digits in $record")
        assertEquals(emptyList<ShadowRecord>(), shadowStopRecords(ShadowBook()))
        assertEquals(emptyList<ShadowRecord>(), shadowStopRecords(ShadowBook(mapOf("steps60" to ShadowVariantBook(dueAt = now)), workAt = now)))
    }
}

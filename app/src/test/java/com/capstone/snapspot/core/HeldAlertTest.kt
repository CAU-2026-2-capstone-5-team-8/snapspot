package com.capstone.snapspot.core

import com.capstone.snapspot.diagnostics.Trace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * [heldAlert] builds the held alert the geofence worker stores, and the shadow holds are made of it too. It was taken
 * out of `GeofenceWorker.hold()`; what it builds has to be, field by field, what that function built before.
 */
class HeldAlertTest {
    private val now = NOW
    private val latitude = 37.5
    private val longitude = 127.0
    private val branchId = "b|key|42"
    private val placeId = "place-1"

    private fun trace(regionId: String) = Trace(
        attemptId = "attempt", eventId = "event", regionId = regionId, reason = "geofence", retry = 1,
        workerId = "worker", variant = "steps60", motion = "steps=1000;counting=61s",
    )

    /**
     * The held alert as `GeofenceWorker.hold()` built it before [heldAlert] existed, without the Android around it:
     * `stepCheck` says whether the hold waits for a first step check, due `delayMs` after the entry.
     */
    private fun before(id: String, now: Long, steps: Long?, delayMs: Long, stepCheck: Boolean, trace: Trace?): PendingAlert {
        val stepAt = if (steps != null) now else null
        val checkAt = if (stepCheck) now + delayMs else null
        val p = if (isBranchRegion(id)) PendingAlert(id, brandKeyOfRegion(id), latitude, longitude, now, stepBase = steps, stepAt = stepAt, stepCheckAt = checkAt)
        else PendingAlert(id, id, latitude, longitude, now, stepBase = steps, stepAt = stepAt, stepCheckAt = checkAt)
        return p.copy(trace = trace)
    }

    @Test fun `a branch is held under its brand key, the middle of its region id`() {
        val p = heldAlert(branchId, latitude, longitude, now, steps = 1000, stepCheckInMs = STEP_CHECK_DELAY_MS, trace = trace(branchId))
        assertEquals(branchId, p.regionId)
        assertEquals("key", p.group)
        assertEquals(latitude, p.latitude)
        assertEquals(longitude, p.longitude)
        assertEquals(now, p.since)
        assertEquals(trace(branchId), p.trace)
        assertEquals(1000L, p.stepBase)
        assertEquals(now, p.stepAt)
        assertEquals(now + STEP_CHECK_DELAY_MS, p.stepCheckAt)
    }

    @Test fun `a place is held under its own id`() {
        val p = heldAlert(placeId, latitude, longitude, now, steps = null, stepCheckInMs = null, trace = trace(placeId))
        assertEquals(placeId, p.regionId)
        assertEquals(placeId, p.group)
        assertEquals(latitude, p.latitude)
        assertEquals(longitude, p.longitude)
        assertEquals(now, p.since)
        assertEquals(trace(placeId), p.trace)
        assertNull(p.stepBase)
        assertNull(p.stepAt)
        assertNull(p.stepCheckAt)
    }

    @Test fun `a step count read at the entry starts the step window at that moment`() {
        for (id in listOf(branchId, placeId)) {
            val p = heldAlert(id, latitude, longitude, now, steps = 4321, stepCheckInMs = null, trace = null)
            assertEquals(4321L, p.stepBase, id)
            assertEquals(now, p.stepAt, id)
            // A counter that reads zero (just after a restart) is a reading as well.
            val zero = heldAlert(id, latitude, longitude, now, steps = 0, stepCheckInMs = null, trace = null)
            assertEquals(0L, zero.stepBase, id)
            assertEquals(now, zero.stepAt, id)
        }
    }

    @Test fun `without a step count there is no step window`() {
        for (id in listOf(branchId, placeId)) {
            val p = heldAlert(id, latitude, longitude, now, steps = null, stepCheckInMs = STEP_CHECK_DELAY_MS, trace = null)
            assertNull(p.stepBase, id)
            assertNull(p.stepAt, id)
        }
    }

    @Test fun `a first step check is due that long after the entry`() {
        for (id in listOf(branchId, placeId)) {
            assertEquals(now + STEP_CHECK_DELAY_MS, heldAlert(id, latitude, longitude, now, 1000, STEP_CHECK_DELAY_MS, null).stepCheckAt, id)
            assertEquals(now + 15_000, heldAlert(id, latitude, longitude, now, 1000, 15_000, null).stepCheckAt, id)
            // Due at once is still a check that is waiting.
            assertEquals(now, heldAlert(id, latitude, longitude, now, 1000, 0, null).stepCheckAt, id)
        }
    }

    @Test fun `a hold by speed or by the OS state waits for no step check, steps or not`() {
        for (id in listOf(branchId, placeId)) {
            assertNull(heldAlert(id, latitude, longitude, now, steps = 1000, stepCheckInMs = null, trace = null).stepCheckAt, id)
            assertNull(heldAlert(id, latitude, longitude, now, steps = null, stepCheckInMs = null, trace = null).stepCheckAt, id)
        }
    }

    @Test fun `the hold starts at the entry and keeps the trace it is given as it is`() {
        val given = trace(placeId)
        val p = heldAlert(placeId, latitude, longitude, now, steps = null, stepCheckInMs = null, trace = given)
        assertEquals(now, p.since)
        assertEquals(given, p.trace)
        assertNull(heldAlert(placeId, latitude, longitude, now, steps = null, stepCheckInMs = null, trace = null).trace)
        // Another moment: every time in the hold moves with it.
        val later = heldAlert(branchId, latitude, longitude, now + 5_000, steps = 7, stepCheckInMs = STEP_CHECK_DELAY_MS, trace = given)
        assertEquals(now + 5_000, later.since)
        assertEquals(now + 5_000, later.stepAt)
        assertEquals(now + 5_000 + STEP_CHECK_DELAY_MS, later.stepCheckAt)
    }

    @Test fun `every kind of hold is what the geofence worker stored before`() {
        val regions = listOf(branchId, placeId, "b|other-key|7", "b|key-without-an-id")
        var cases = 0
        for (id in regions) for (steps in listOf<Long?>(null, 0L, 4321L)) for (stepCheck in listOf(false, true))
            for (delayMs in listOf(STEP_CHECK_DELAY_MS, RECHECK_DELAY_MS)) for (given in listOf(trace(id), null)) {
                val what = "$id steps=$steps stepCheck=$stepCheck delay=$delayMs trace=${given != null}"
                assertEquals(
                    before(id, now, steps, delayMs, stepCheck, given),
                    heldAlert(id, latitude, longitude, now, steps, if (stepCheck) delayMs else null, given),
                    what,
                )
                cases++
            }
        assertEquals(regions.size * 3 * 2 * 2 * 2, cases)
    }
}

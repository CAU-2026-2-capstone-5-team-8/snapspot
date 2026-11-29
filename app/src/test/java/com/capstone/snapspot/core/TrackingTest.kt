package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackingTest {
    private val sec = 1_000L
    private val min = 60_000L

    /** `m` metres north of 어니언 성수. */
    private fun at(m: Double) = Coords(37.5447 + m / 111_320.0, 127.0582)
    private fun fix(m: Double, speed: Float? = 1.4f, accuracy: Float? = 10f) = Fix(at(m), speed, accuracyM = accuracy)
    private fun target(id: String, m: Double, radius: Double = 200.0) = TrackTarget(id, at(m), radius)

    @Test
    fun `the targets are the places that have not ended and the registered branches`() {
        val places = listOf(place(id = "p"), place(id = "gone", endDate = "2026-10-01"))
        val targets = trackTargets(places, mapOf("b|k|1" to at(500.0)), NOW)
        assertEquals(listOf("p", "b|k|1"), targets.map { it.id })
        assertEquals(listOf(200.0, BRANCH_RADIUS_M), targets.map { it.radiusM })
    }

    @Test
    fun `the step rate needs 30 seconds of readings and looks at the last minute`() {
        val t0 = NOW
        assertNull(recentStepRate(emptyList(), t0))
        assertNull(recentStepRate(listOf(StepSample(t0, 100), StepSample(t0 + 25 * sec, 140)), t0))
        assertEquals(80f, recentStepRate(listOf(StepSample(t0, 100), StepSample(t0 + 30 * sec, 140)), t0))
        // 60 steps over the minute before the last reading, whatever came earlier.
        val samples = listOf(StepSample(t0, 0), StepSample(t0 + 30 * sec, 500), StepSample(t0 + 60 * sec, 520), StepSample(t0 + 90 * sec, 560))
        assertEquals(60f, recentStepRate(samples, t0))
    }

    @Test
    fun `five steps in half a minute of a full minute are not walking`() {
        val t0 = NOW
        // A jammed bus: nothing for 30 seconds, then the sensor shaken five times.
        val jam = listOf(StepSample(t0, 100), StepSample(t0 + 30 * sec, 100), StepSample(t0 + 60 * sec, 105))
        assertEquals(TrackMotion.WAITING, trackMotion(0.5f, true, recentStepRate(jam, t0)))
    }

    @Test
    fun `few steps are only believed from a counter that was on the whole time, many always`() {
        val t0 = NOW
        val still = listOf(StepSample(t0, 100), StepSample(t0 + 30 * sec, 101))
        assertEquals(2f, recentStepRate(still, t0 - sec))
        assertNull(recentStepRate(still, t0 + 10 * sec)) // switched on after the first reading
        assertNull(recentStepRate(still, null))
        val walking = listOf(StepSample(t0, 100), StepSample(t0 + 30 * sec, 150))
        assertEquals(100f, recentStepRate(walking, null))
    }

    @Test
    fun `motion is decided by the rules of an entry and its recheck`() {
        // No step readings: the speed alone, and an unknown speed is a walker.
        assertEquals(TrackMotion.WALKING, trackMotion(1.4f, stepsReadable = false, stepsPerMin = null))
        assertEquals(TrackMotion.WALKING, trackMotion(null, stepsReadable = false, stepsPerMin = null))
        assertEquals(TrackMotion.VEHICLE, trackMotion(6f, stepsReadable = false, stepsPerMin = null))
        // With them.
        assertEquals(TrackMotion.WALKING, trackMotion(1.4f, true, 80f))
        assertEquals(TrackMotion.WALKING, trackMotion(null, true, 12f))
        assertEquals(TrackMotion.VEHICLE, trackMotion(6f, true, 0f))
        assertEquals(TrackMotion.VEHICLE, trackMotion(6f, true, 40f)) // a bus shaking the sensor
        assertEquals(TrackMotion.WALKING, trackMotion(6f, true, 120f)) // clearly stepping, whatever the fix says
        assertEquals(TrackMotion.WAITING, trackMotion(0.3f, true, 2f)) // standing, or a traffic jam
        assertEquals(TrackMotion.WAITING, trackMotion(1.4f, true, null)) // not known yet
        assertEquals(TrackMotion.VEHICLE, trackMotion(6f, true, null))
    }

    @Test
    fun `inside means within the target's own radius, nearest first`() {
        val targets = listOf(target("far", 150.0), target("near", 20.0), target("out", 201.0), target("small", 60.0, radius = 50.0))
        assertEquals(listOf("near", "far"), insideTargets(fix(0.0), targets).map { it.id })
    }

    @Test
    fun `a fix worse than 50 m is not measured with, one without an accuracy is`() {
        assertTrue(trackable(fix(0.0, accuracy = 50f)))
        assertFalse(trackable(fix(0.0, accuracy = 65f)))
        assertTrue(trackable(fix(0.0, accuracy = null)))
    }

    /** Walks north from `fromM` at 1.4 m/s with 100 steps a minute, one position every 5 seconds. */
    private fun walk(s: TrackSession, targets: List<TrackTarget>, fromM: Double, seconds: Int, startAt: Long = NOW, steps0: Long = 1000): List<TrackTick> =
        (0..seconds step 5).map { t -> s.onFix(fix(fromM + 1.4 * t), steps0 + t * 100L / 60, NOW - min, targets, startAt + t * sec) }

    @Test
    fun `walking into a radius alerts as soon as 30 seconds of steps are known, and enters once`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(target("shop", 300.0))
        val ticks = walk(s, targets, fromM = 0.0, seconds = 120)
        // 100 m to the boundary: crossed after about 72 seconds, with the step rate long known.
        val crossed = ticks.indexOfFirst { it.entered.isNotEmpty() }
        assertEquals(15, crossed) // the position at 75 seconds
        assertEquals(listOf("shop"), ticks[crossed].alert.map { it.id })
        assertEquals(TrackMotion.WALKING, ticks[crossed].motion)
        assertEquals(1, ticks.count { it.entered.isNotEmpty() })
    }

    @Test
    fun `started inside a radius, the first 30 seconds wait for the steps`() {
        val s = TrackSession(NOW, manual = true)
        val ticks = walk(s, listOf(target("shop", 50.0)), fromM = 0.0, seconds = 40)
        assertEquals(listOf("shop"), ticks.first().entered.map { it.id })
        assertTrue(ticks.take(6).all { it.alert.isEmpty() && it.motion == TrackMotion.WAITING }) // 0 to 25 seconds
        assertEquals(listOf("shop"), ticks[6].alert.map { it.id }) // at 30 seconds
    }

    @Test
    fun `a settled target is not alerted again, an open one is offered at every position`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(target("shop", 50.0))
        val first = walk(s, targets, fromM = 0.0, seconds = 40)
        assertTrue(first.takeLast(3).all { it.alert.isNotEmpty() })
        s.settle("shop")
        val later = walk(s, targets, fromM = 56.0, seconds = 20, startAt = NOW + 45 * sec, steps0 = 1075)
        assertTrue(later.all { it.alert.isEmpty() })
    }

    @Test
    fun `a phone without step readings alerts a slow arrival at once and holds a fast one`() {
        val targets = listOf(target("shop", 50.0))
        val slow = TrackSession(NOW, manual = true).onFix(fix(0.0, speed = 1.2f), null, null, targets, NOW)
        assertEquals(listOf("shop"), slow.alert.map { it.id })
        val fast = TrackSession(NOW, manual = true).onFix(fix(0.0, speed = 8f), null, null, targets, NOW)
        assertTrue(fast.alert.isEmpty())
        assertEquals(listOf("shop"), fast.vehicle.map { it.id })
    }

    @Test
    fun `riding past is noted once and not alerted, getting off and walking is`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(target("shop", 0.0))
        // On the bus inside the radius for 40 seconds: fast, the counter standing still.
        val ride = (0..40 step 5).map { t -> s.onFix(fix(-150.0 + 6.0 * t, speed = 6f), 1000, NOW - min, targets, NOW + t * sec) }
        assertEquals(1, ride.count { it.vehicle.isNotEmpty() })
        assertTrue(ride.all { it.alert.isEmpty() })
        // Off the bus 90 m past it, walking on.
        val walked = walk(s, targets, fromM = 90.0, seconds = 45, startAt = NOW + 45 * sec)
        // The last minute still holds the ride: 8 steps in it are not walking yet, 16 are.
        assertTrue(walked.take(2).all { it.alert.isEmpty() && it.motion == TrackMotion.WAITING })
        assertEquals(listOf("shop"), walked[2].alert.map { it.id })
    }

    @Test
    fun `a fix that is too rough enters and alerts nothing, but its steps count`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(target("shop", 0.0))
        val rough = (0..30 step 5).map { t -> s.onFix(fix(0.0, accuracy = 80f), 1000 + t * 2L, NOW - min, targets, NOW + t * sec) }
        assertTrue(rough.all { it.entered.isEmpty() && it.alert.isEmpty() && it.nearestM == null })
        val good = s.onFix(fix(0.0), 1070, NOW - min, targets, NOW + 35 * sec)
        assertEquals(listOf("shop"), good.entered.map { it.id })
        assertEquals(listOf("shop"), good.alert.map { it.id })
    }

    @Test
    fun `a step read that fails makes the rate unknown, not the last good one`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(target("shop", 300.0))
        // A minute of walking, still 216 m from the shop.
        assertTrue(walk(s, targets, fromM = 0.0, seconds = 60).all { it.entered.isEmpty() })
        // Then standing just inside its radius, and the counter cannot be read.
        val tick = s.onFix(fix(110.0, speed = 0f), null, null, targets, NOW + 65 * sec)
        assertEquals(listOf("shop"), tick.entered.map { it.id })
        assertNull(tick.stepsPerMin)
        assertEquals(TrackMotion.WAITING, tick.motion)
        assertTrue(tick.alert.isEmpty())
    }

    @Test
    fun `a counter that restarts with the phone starts the step window again`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(target("shop", 0.0))
        walk(s, targets, fromM = 0.0, seconds = 40)
        val after = s.onFix(fix(0.0), 3, NOW + 45 * sec, targets, NOW + 45 * sec)
        assertNull(after.stepsPerMin)
        assertEquals(TrackMotion.WAITING, after.motion)
    }

    @Test
    fun `a session the user switched on ends only at its time limit`() {
        val s = TrackSession(NOW, manual = true)
        s.onFix(fix(0.0), 1000, NOW - min, emptyList(), NOW)
        assertNull(s.stopReason(NOW + 119 * min))
        assertEquals("max_time", s.stopReason(NOW + 120 * min))
    }

    @Test
    fun `an automatic session ends with nothing near, without steps, or after 30 minutes`() {
        val far = listOf(target("shop", 5_000.0))
        val alone = TrackSession(NOW, manual = false)
        walk(alone, far, fromM = 0.0, seconds = 300)
        assertEquals("nothing_near", alone.stopReason(NOW + 5 * min))

        val near = listOf(target("shop", 400.0))
        val standing = TrackSession(NOW, manual = false)
        (0..300 step 5).forEach { t -> standing.onFix(fix(0.0, speed = 0f), 1000, NOW - min, near, NOW + t * sec) }
        assertNull(standing.stopReason(NOW + 4 * min))
        assertEquals("no_steps", standing.stopReason(NOW + 5 * min))

        val busy = TrackSession(NOW, manual = false)
        (0..1800 step 5).forEach { t -> busy.onFix(fix(0.0), 1000 + t * 2L, NOW - min, near, NOW + t * sec) }
        assertNull(TrackSession(NOW, manual = false).apply { onFix(fix(0.0), 1000, NOW - min, near, NOW) }.stopReason(NOW + min))
        assertEquals("max_time", busy.stopReason(NOW + 30 * min))
    }

    @Test
    fun `without step readings an automatic session is not ended for missing steps`() {
        val s = TrackSession(NOW, manual = false)
        val near = listOf(target("shop", 400.0))
        (0..600 step 5).forEach { t -> s.onFix(fix(0.0), null, null, near, NOW + t * sec) }
        assertNull(s.stopReason(NOW + 10 * min))
    }
}

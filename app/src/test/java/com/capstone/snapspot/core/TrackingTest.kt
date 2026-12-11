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
        val targets = trackTargets(places, mapOf("b|k|1" to at(500.0)), emptyList(), NOW)
        assertEquals(listOf("p", "b|k|1"), targets.map { it.id })
        assertEquals(listOf(200.0, BRANCH_RADIUS_M), targets.map { it.radiusM })
    }

    @Test
    fun `a place alerted within its cooldown is watched as resting`() {
        val places = listOf(place(id = "fresh"), place(id = "told", lastNotifiedAt = NOW - min), place(id = "long ago", lastNotifiedAt = NOW - PLACE_COOLDOWN_MS))
        assertEquals(listOf(false, true, false), trackTargets(places, emptyMap(), emptyList(), NOW).map { it.resting })
    }

    @Test
    fun `a branch rests when its brand was alerted within its cooldown or has no gifticon to use`() {
        val star = brandKey("스타벅스"); val mega = brandKey("메가커피"); val gone = brandKey("이디야")
        val branches = mapOf("b|$star|1" to at(100.0), "b|$mega|2" to at(200.0), "b|$gone|3" to at(300.0), "b|none|4" to at(400.0))
        val coupons = listOf(
            coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"),
            coupon(id = "m", brand = "메가커피", expiresAt = "2026-12-31", lastNotifiedAt = NOW - min),
            coupon(id = "e", brand = "이디야", expiresAt = "2026-01-01"), // ran out long ago
        )
        assertEquals(listOf(false, true, true, true), trackTargets(emptyList(), branches, coupons, NOW).map { it.resting })
    }

    @Test
    fun `coming inside a place or a branch wakes the tracker, the refresh region and resting alerts do not`() {
        assertTrue(wakesTracker(enter = true, listOf("p1"), pausedUntil = null, NOW))
        assertTrue(wakesTracker(enter = true, listOf(REFRESH_ID, "b|k|1"), pausedUntil = null, NOW))
        assertFalse(wakesTracker(enter = true, listOf(REFRESH_ID), pausedUntil = null, NOW))
        assertFalse(wakesTracker(enter = false, listOf("p1"), pausedUntil = null, NOW)) // leaving
        assertFalse(wakesTracker(enter = true, listOf("p1"), pausedUntil = NOW + min, NOW)) // 알림 쉬기
        assertTrue(wakesTracker(enter = true, listOf("p1"), pausedUntil = NOW - min, NOW)) // the rest is over
    }

    @Test
    fun `only an entered place that can still alert wakes the tracker`() {
        fun wakes(ids: List<String>, targets: List<TrackTarget>?) = wakesTracker(enter = true, ids, pausedUntil = null, NOW, targets)
        val told = TrackTarget("told", at(0.0), 200.0, resting = true)
        val watched = listOf(told, target("next", 598.0), target("b|k|1", 100.0))
        // Opening the app repeats the entry of a place alerted an hour ago: nothing to track for, though another
        // place that has not been alerted is 598 m away.
        assertFalse(wakes(listOf("told"), watched))
        assertTrue(wakes(listOf("told", "next"), watched))
        assertTrue(wakes(listOf("b|k|1"), watched))
        // A muted or ended place is not watched at all.
        assertFalse(wakes(listOf("muted"), watched))
        // Nothing watched at all: everything is muted or has ended.
        assertFalse(wakes(listOf("told"), emptyList()))
        // A caller that cannot tell what is watched wakes it; the tracker ends by itself.
        assertTrue(wakes(listOf("told"), null))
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

    private fun pos(atSec: Int, m: Double, accuracy: Float = 10f) = TrackPos(NOW + atSec * sec, at(m), accuracy)

    @Test
    fun `the speed from the positions needs 30 seconds of them and looks at the last minute`() {
        assertNull(movedSpeed(emptyList()))
        assertNull(movedSpeed(listOf(pos(0, 0.0), pos(25, 150.0))))
        // 180 m in 30 seconds, less the two 10 m error radii: at least 5.3 m/s.
        assertEquals(5.3f, movedSpeed(listOf(pos(0, 0.0), pos(30, 180.0)))!!, 0.05f)
        // A ride that ended a minute ago does not count, only the walk since: (84 - 20) m in 60 seconds.
        val off = listOf(pos(0, 0.0), pos(30, 300.0), pos(60, 342.0), pos(90, 384.0))
        assertEquals(1.07f, movedSpeed(off)!!, 0.05f)
    }

    @Test
    fun `rough positions cannot make a walker look like a vehicle`() {
        // 42 m walked in 30 seconds and the second position 60 m off: 102 m apart, but each only good to 40 m.
        val rough = listOf(pos(0, 0.0, accuracy = 40f), pos(30, 102.0, accuracy = 40f))
        assertFalse(isVehicleSpeed(movedSpeed(rough)))
        // The same two positions taken as exact would read 3.4 m/s.
        assertTrue(isVehicleSpeed(movedSpeed(rough.map { it.copy(accuracyM = 0f) })))
        // Standing still with positions that wander never reads below zero.
        assertEquals(0f, movedSpeed(listOf(pos(0, 0.0, 30f), pos(40, 25.0, 30f))))
    }

    /** Rides north from `fromM` at 6 m/s, one position every 5 seconds, the counter shaken `stepsPerMin` times a minute. */
    private fun ride(s: TrackSession, targets: List<TrackTarget>, fromM: Double, seconds: Int, speed: Float?, stepsPerMin: Int): List<TrackTick> =
        (0..seconds step 5).map { t -> s.onFix(fix(fromM + 6.0 * t, speed = speed), 1000 + t * stepsPerMin.toLong() / 60, NOW - min, targets, NOW + t * sec) }

    @Test
    fun `a bus whose positions carry no speed is still a vehicle, however the counter is shaken`() {
        val s = TrackSession(NOW, manual = true)
        val ticks = ride(s, listOf(target("shop", 300.0)), fromM = 0.0, seconds = 90, speed = null, stepsPerMin = 40)
        assertTrue(ticks.all { it.alert.isEmpty() })
        // Neither the steps nor the distance say anything for the first 30 seconds; from then on both do.
        assertTrue(ticks.take(6).all { it.motion == TrackMotion.WAITING && it.movedMps == null })
        assertTrue(ticks.drop(6).all { it.motion == TrackMotion.VEHICLE })
        assertEquals(1, ticks.count { it.vehicle.isNotEmpty() })
        // By the steps alone, as it was decided before, this was a walker.
        assertEquals(TrackMotion.WALKING, trackMotion(null, true, ticks.last().stepsPerMin))
        assertEquals(0, s.fixesWithSpeed)
    }

    @Test
    fun `a bus stopped at a light stays a vehicle while the last minute holds the ride, then the steps decide`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(target("shop", 400.0))
        ride(s, targets, fromM = 0.0, seconds = 40, speed = 6f, stepsPerMin = 40)
        // Stopped 160 m from the shop: the fix reads 0 m/s, the counter is still shaken.
        val stopped = (45..90 step 5).map { t -> s.onFix(fix(240.0, speed = 0f), 1000 + t * 40L / 60, NOW - min, targets, NOW + t * sec) }
        assertTrue(stopped.take(5).all { it.motion == TrackMotion.VEHICLE && it.alert.isEmpty() }) // 25 seconds of standing
        // What the positions cannot tell: a longer stop (or a jam) with the counter shaken reads as a walker.
        assertEquals(TrackMotion.WALKING, stopped[5].motion)
    }

    @Test
    fun `a walker is never held by the distance, with or without a speed on the fix, even on rough positions`() {
        for (speed in listOf(1.4f, null)) {
            val s = TrackSession(NOW, manual = true)
            val targets = listOf(target("shop", 0.0, radius = 1000.0))
            // 70 steps a minute; positions good to 40 m that land 30 m ahead of the walker and 30 m behind in turn.
            val ticks = (0..120 step 5).map { t ->
                val off = if (t / 5 % 2 == 0) 30.0 else -30.0
                s.onFix(fix(1.4 * t + off, speed = speed, accuracy = 40f), 1000 + t * 70L / 60, NOW - min, targets, NOW + t * sec)
            }
            assertTrue(ticks.none { it.motion == TrackMotion.VEHICLE })
            assertTrue(ticks.drop(6).all { it.motion == TrackMotion.WALKING })
            // With a speed on the fix the first half minute waits for the steps; without one, the first minute for GPS.
            assertTrue(ticks.drop(if (speed == null) 12 else 6).all { it.alert.isNotEmpty() })
        }
    }

    @Test
    fun `once GPS has been seen, a fix without a speed is not measured with`() {
        val s = TrackSession(NOW, manual = true)
        val far = listOf(target("far", 650.0, radius = 100.0))
        // A minute of walking on GPS fixes, nowhere near the far shop.
        assertTrue(walk(s, far, fromM = 0.0, seconds = 60).all { it.entered.isEmpty() })
        // Then a Wi-Fi fix: no speed, said to be good to 20 m, and 560 m off, right at the far shop (what the phone did).
        val wrong = s.onFix(fix(650.0, speed = null, accuracy = 20f), 1108, NOW - min, far, NOW + 65 * sec)
        assertTrue(wrong.entered.isEmpty() && wrong.alert.isEmpty())
        assertNull(wrong.movedMps)
        // The next GPS fix goes on where the walk was, at walking pace: the wrong one left nothing behind.
        val back = s.onFix(fix(98.0), 1116, NOW - min, far, NOW + 70 * sec)
        assertEquals(TrackMotion.WALKING, back.motion)
        assertFalse(isVehicleSpeed(back.movedMps))
        assertTrue(back.entered.isEmpty())
    }

    @Test
    fun `at the start a fix without a speed waits a minute for GPS, and counts after it on a phone that gives none`() {
        // No step readings and no speed: by motion alone this is a walker at once.
        val targets = listOf(target("shop", 0.0))
        val s = TrackSession(NOW, manual = false)
        val early = (0..55 step 5).map { t -> s.onFix(fix(0.0, speed = null), null, null, targets, NOW + t * sec) }
        assertTrue(early.all { it.motion == TrackMotion.WALKING && it.entered.isEmpty() && it.alert.isEmpty() })
        val after = s.onFix(fix(0.0, speed = null), null, null, targets, NOW + 60 * sec)
        assertEquals(listOf("shop"), after.alert.map { it.id })
    }

    @Test
    fun `positions kept before the first GPS fix are dropped when it comes`() {
        val s = TrackSession(NOW, manual = true)
        // What the phone did: a Wi-Fi fix 663 m from where the user was, and the GPS fix six seconds later.
        s.onFix(fix(663.0, speed = null, accuracy = 20f), 1000, NOW - min, emptyList(), NOW)
        val ticks = (6..66 step 5).map { t -> s.onFix(fix(1.4 * t), 1000 + t * 100L / 60, NOW - min, emptyList(), NOW + t * sec) }
        // Measured from the wrong fix this would be 663 m in half a minute: a vehicle.
        assertTrue(ticks.none { it.motion == TrackMotion.VEHICLE })
        assertTrue(ticks.mapNotNull { it.movedMps }.all { it < 1.4f })
    }

    @Test
    fun `positions on another clock, or out of order, start the distance again`() {
        val s = TrackSession(NOW, manual = true)
        fun tick(elapsed: Long?, m: Double, t: Int) = s.onFix(Fix(at(m), null, elapsedMs = elapsed, accuracyM = 10f), null, null, emptyList(), NOW + t * sec)
        tick(1_000_000, 0.0, 0)
        assertEquals(5.3f, tick(1_030_000, 180.0, 30).movedMps!!, 0.05f)
        // The same fix handed over again changes nothing.
        assertEquals(5.3f, tick(1_030_000, 180.0, 31).movedMps!!, 0.05f)
        // One without its own time is put on the app's clock: not comparable with the ones before.
        assertNull(tick(null, 360.0, 60).movedMps)
        assertNull(tick(null, 500.0, 80).movedMps)
        assertEquals(1.3f, tick(null, 420.0, 90).movedMps!!, 0.05f) // (60 - 20) m in 30 seconds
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
        // The last minute still holds the ride, in the steps and in the distance covered: 35 seconds of walking later
        // the positions read under a vehicle's speed, and the steps have long been a walker's.
        assertTrue(walked.take(7).all { it.alert.isEmpty() && it.motion == TrackMotion.VEHICLE })
        assertEquals(listOf("shop"), walked[7].alert.map { it.id })
        assertEquals(TrackMotion.WALKING, walked[7].motion)
    }

    @Test
    fun `with the user's switch on, riding past alerts at the first position inside the radius`() {
        val s = TrackSession(NOW, manual = true) { true }
        val targets = listOf(target("shop", 0.0))
        // The same bus, from 352 m before the shop: outside the radius until the position at 30 seconds (172 m).
        val ride = (0..40 step 5).map { t -> s.onFix(fix(-352.0 + 6.0 * t, speed = 6f), 1000, NOW - min, targets, NOW + t * sec) }
        assertTrue(ride.take(6).all { it.alert.isEmpty() && it.entered.isEmpty() })
        assertEquals(listOf("shop"), ride[6].entered.map { it.id })
        assertEquals(listOf("shop"), ride[6].alert.map { it.id })
        // Still read as a vehicle: the switch does not change what the motion is, only that it no longer decides.
        assertEquals(TrackMotion.VEHICLE, ride[6].motion)
        assertTrue(ride.all { it.vehicle.isEmpty() })
        // Sent once, it is settled like any other alert.
        s.settle("shop")
        assertTrue(s.onFix(fix(-106.0, speed = 6f), 1000, NOW - min, targets, NOW + 45 * sec).alert.isEmpty())
    }

    @Test
    fun `with the switch on, standing inside a radius alerts too, a car at a light or someone waiting`() {
        val targets = listOf(target("shop", 50.0))
        fun standing(on: Boolean) = TrackSession(NOW, manual = true) { on }.let { s ->
            (0..40 step 5).map { t -> s.onFix(fix(0.0, speed = 0f), 1000, NOW - min, targets, NOW + t * sec) }
        }
        assertTrue(standing(on = false).all { it.alert.isEmpty() && it.motion == TrackMotion.WAITING })
        assertTrue(standing(on = true).all { it.alert.map { t -> t.id } == listOf("shop") && it.motion == TrackMotion.WAITING })
    }

    @Test
    fun `the switch is asked at every position, so it takes effect in a running session`() {
        var on = false
        val s = TrackSession(NOW, manual = true) { on }
        val targets = listOf(target("shop", 0.0))
        fun riding(t: Int) = s.onFix(fix(-150.0 + 6.0 * t, speed = 6f), 1000, NOW - min, targets, NOW + t * sec)
        val off = riding(0)
        assertTrue(off.alert.isEmpty())
        assertEquals(listOf("shop"), off.vehicle.map { it.id })
        on = true
        assertEquals(listOf("shop"), riding(5).alert.map { it.id })
        on = false
        assertTrue(riding(10).alert.isEmpty())
    }

    @Test
    fun `the switch does not alert from a position that is not measured with`() {
        val targets = listOf(target("shop", 0.0))
        // Too rough to say where the user is.
        assertTrue(TrackSession(NOW, manual = true) { true }.onFix(fix(0.0, speed = 6f, accuracy = 80f), 1000, NOW - min, targets, NOW).alert.isEmpty())
        // Without a speed in the first minute: a Wi-Fi or cell position, possibly hundreds of metres off.
        assertTrue(TrackSession(NOW, manual = true) { true }.onFix(fix(0.0, speed = null), 1000, NOW - min, targets, NOW).alert.isEmpty())
        // Outside the radius nothing alerts, switch or not.
        assertTrue(TrackSession(NOW, manual = true) { true }.onFix(fix(-260.0, speed = 6f), 1000, NOW - min, targets, NOW).alert.isEmpty())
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
    fun `the next place is the nearest one that can still alert, with its distance`() {
        val s = TrackSession(NOW, manual = true)
        val targets = listOf(TrackTarget("told", at(50.0), 200.0, resting = true), target("near", 120.0), target("far", 400.0))
        val tick = s.onFix(fix(0.0), 1000, NOW - min, targets, NOW)
        assertTrue(tick.located)
        assertEquals("near", tick.next?.id)
        assertEquals(120.0, tick.nextM!!, 1.0)
        // Its alert has gone out: the one after it is next.
        s.settle("near")
        assertEquals("far", s.onFix(fix(0.0), 1000, NOW - min, targets, NOW + 5 * sec).next?.id)
        s.settle("far")
        assertNull(s.onFix(fix(0.0), 1000, NOW - min, targets, NOW + 10 * sec).next)
        // A fix too rough to measure with says nothing about what is next.
        val rough = s.onFix(fix(0.0, accuracy = 80f), 1000, NOW - min, targets, NOW + 15 * sec)
        assertFalse(rough.located)
        assertNull(rough.next)
    }

    @Test
    fun `the notification that stays up says how far the next place is`() {
        assertEquals("120m", trackDistanceText(123.0))
        assertEquals("10m", trackDistanceText(2.0))
        assertEquals("1.0km", trackDistanceText(996.0))
        assertEquals("1.2km", trackDistanceText(1249.0))
        // Walking, switched on by hand.
        assertEquals(TrackStatus("성수 카페까지 120m", "걷다가 가까워지면 알려 드려요."),
            trackStatus(located = true, "성수 카페", 123.0, TrackMotion.WALKING, manual = true))
        // Woken by a geofence event, standing.
        assertEquals(TrackStatus("성수 카페까지 80m", "근처에 저장한 장소가 있어요."),
            trackStatus(located = true, "성수 카페", 80.0, TrackMotion.WAITING, manual = false))
        // On a bus, however it was switched on.
        assertEquals("차량으로 이동 중이에요.", trackStatus(true, "성수 카페", 300.0, TrackMotion.VEHICLE, manual = true).text)
        assertEquals("차량으로 이동 중이에요.", trackStatus(true, "성수 카페", 300.0, TrackMotion.VEHICLE, manual = false).text)
        // Nothing left to alert.
        assertEquals(TrackStatus("근처에 알릴 장소가 없어요", "알림을 곧 종료할게요."),
            trackStatus(located = true, null, null, TrackMotion.WALKING, manual = false))
        assertEquals(TrackStatus("걷기 모드가 켜져 있어요", "근처에 저장한 곳이 없어요."),
            trackStatus(located = true, null, null, TrackMotion.WALKING, manual = true))
        // No position yet: the setting's name only for one who switched it on.
        assertEquals(TrackStatus("걷기 모드가 켜져 있어요", "위치를 확인하고 있어요."),
            trackStatus(located = false, null, null, null, manual = true))
        assertEquals(TrackStatus("근처에 저장한 장소가 있어요", "위치를 확인하고 있어요."),
            trackStatus(located = false, null, null, null, manual = false))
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
    fun `an automatic session ends five minutes after the last place that can still alert, though the walk goes on`() {
        val s = TrackSession(NOW, manual = false)
        // One shop to alert, and one alerted earlier today that only rests.
        val targets = listOf(target("shop", 100.0), TrackTarget("told", at(150.0), 200.0, resting = true))
        walk(s, targets, fromM = 0.0, seconds = 60)
        s.settle("shop") // its alert went out
        // Walking on for five minutes, never further than 600 m from either.
        walk(s, targets, fromM = 84.0, seconds = 300, startAt = NOW + 65 * sec, steps0 = 1108)
        assertNull(s.stopReason(NOW + 4 * min))
        assertEquals("nothing_near", s.stopReason(NOW + 65 * sec + 5 * min))
        // The same walk with the shop still open goes on.
        val open = TrackSession(NOW, manual = false)
        walk(open, targets, fromM = 0.0, seconds = 365)
        assertNull(open.stopReason(NOW + 365 * sec))
    }

    @Test
    fun `a ride does not end an automatic session for missing steps, and a place passed on it alerts once off`() {
        val s = TrackSession(NOW, manual = false)
        val targets = listOf(target("shop", 0.0))
        // Five and a half minutes on the bus at 5 m/s, the counter standing still, stopping at the shop's door.
        val ride = (0..330 step 5).map { t -> s.onFix(fix(-1650.0 + 5.0 * t, speed = 5f), 1000, NOW - min, targets, NOW + t * sec) }
        assertEquals(1, ride.count { it.vehicle.isNotEmpty() })
        assertTrue(ride.all { it.alert.isEmpty() })
        // Without a step for more than five minutes, but riding: the session goes on.
        assertNull(s.stopReason(NOW + 330 * sec))
        // Off the bus inside the radius: no entry comes again for it, the session alerts it.
        val walked = walk(s, targets, fromM = 0.0, seconds = 60, startAt = NOW + 335 * sec)
        assertEquals(listOf("shop"), walked.first { it.alert.isNotEmpty() }.alert.map { it.id })
    }

    @Test
    fun `sitting still after a ride ends an automatic session five minutes after the vehicle last moved`() {
        val s = TrackSession(NOW, manual = false)
        val targets = listOf(target("shop", 500.0))
        ride(s, targets, fromM = 0.0, seconds = 60, speed = 6f, stepsPerMin = 0)
        // Stopped 360 m on, no step taken: still a vehicle while the last minute holds the ride, then waiting.
        (65..480 step 5).forEach { t -> s.onFix(fix(360.0, speed = 0f), 1000, NOW - min, targets, NOW + t * sec) }
        assertNull(s.stopReason(NOW + 60 * sec + 5 * min - sec))
        assertEquals("no_steps", s.stopReason(NOW + 60 * sec + 6 * min))
    }

    @Test
    fun `without step readings an automatic session is not ended for missing steps`() {
        val s = TrackSession(NOW, manual = false)
        val near = listOf(target("shop", 400.0))
        (0..600 step 5).forEach { t -> s.onFix(fix(0.0), null, null, near, NOW + t * sec) }
        assertNull(s.stopReason(NOW + 10 * min))
    }

    @Test
    fun `a target keeps a session going within 600 m, or within its own wake circle when that is wider`() {
        assertEquals(600.0, trackNearM(target("a", 0.0, radius = 100.0)))
        assertEquals(600.0, trackNearM(target("b", 0.0, radius = 300.0)))
        assertEquals(800.0, trackNearM(target("c", 0.0, radius = 500.0)))
    }

    @Test
    fun `a session woken at the edge of a wide wake circle does not end for nothing near`() {
        // Woken 780 m from a place with a 500 m radius (registered at 800 m), the user walks on the spot for five minutes.
        fun stepping(targets: List<TrackTarget>) = TrackSession(NOW, manual = false).apply {
            (0..300 step 5).forEach { t -> onFix(fix(0.0), 1000 + t * 2L, NOW - min, targets, NOW + t * sec) }
        }
        assertNull(stepping(listOf(target("wide", 780.0, radius = 500.0))).stopReason(NOW + 5 * min))
        // The same distance from a 200 m radius (registered at 500 m) is nothing near.
        assertEquals("nothing_near", stepping(listOf(target("shop", 780.0))).stopReason(NOW + 5 * min))
    }
}

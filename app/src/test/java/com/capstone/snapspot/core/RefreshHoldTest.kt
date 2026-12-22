package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RefreshHoldTest {
    private val sec = 1_000L
    private val min = 60_000L

    /** Time since boot at [NOW], for fixes that carry one. */
    private val boot = 5_000_000L

    /** `m` metres north of 어니언 성수, along the meridian so that [distanceMeters] gives back exactly `m`. */
    private fun at(m: Double) = Coords(37.5447 + Math.toDegrees(m / 6_371_000.0), 127.0582)

    private fun fix(m: Double, timeMs: Long? = NOW, elapsedMs: Long? = null, accuracy: Float? = 10f) =
        HoldFix(at(m).latitude, at(m).longitude, accuracy, timeMs, elapsedMs)

    @Test
    fun `without a plan center, a time, or half a minute since the plan the speed is unknown, and unknown re-plans`() {
        assertNull(speedSincePlan(null, NOW, fix(5000.0, NOW + 5 * min)))
        assertNull(speedSincePlan(at(0.0), NOW, fix(5000.0, timeMs = null)))
        assertNull(speedSincePlan(at(0.0), NOW, fix(5000.0, NOW + 29 * sec)))
        assertNull(speedSincePlan(at(0.0), NOW, fix(5000.0, NOW - min))) // a fix older than the plan
        assertEquals(ExitStep.REFRESH, decideAtExit(null))
    }

    @Test
    fun `the fix's accuracy is taken off the distance, 50 m when it has none`() {
        assertEquals(9.8f, speedSincePlan(at(0.0), NOW, fix(1000.0, NOW + 100 * sec, accuracy = 20f))!!, 1e-3f)
        assertEquals(9.5f, speedSincePlan(at(0.0), NOW, fix(1000.0, NOW + 100 * sec, accuracy = null))!!, 1e-3f)
        // A move inside the fix's error is no move at all.
        assertEquals(0f, speedSincePlan(at(0.0), NOW, fix(30.0, NOW + min, accuracy = 50f))!!)
        // Between two fixes both errors come off.
        assertEquals(9.7f, moveSpeed(fix(0.0, NOW, accuracy = 10f), fix(1000.0, NOW + 100 * sec, accuracy = 20f))!!, 1e-3f)
        assertEquals(9.0f, moveSpeed(fix(0.0, NOW, accuracy = null), fix(1000.0, NOW + 100 * sec, accuracy = null))!!, 1e-3f)
    }

    @Test
    fun `leaving holds from 10 km h, not below`() {
        assertEquals(2.78f, REFRESH_HOLD_SPEED_MPS, 0.01f)
        assertEquals(ExitStep.HOLD, decideAtExit(REFRESH_HOLD_SPEED_MPS))
        assertEquals(ExitStep.HOLD, decideAtExit(2.78f))
        assertEquals(ExitStep.REFRESH, decideAtExit(2.77f))
        // The same edge from positions: 277 m or 278 m beyond the 10 m error in 100 s.
        assertEquals(ExitStep.REFRESH, decideAtExit(speedSincePlan(at(0.0), NOW, fix(287.0, NOW + 100 * sec))))
        assertEquals(ExitStep.HOLD, decideAtExit(speedSincePlan(at(0.0), NOW, fix(288.0, NOW + 100 * sec))))
        assertEquals(CheckStep.REFRESH, decideCheck(2.77f, min, min))
        assertEquals(CheckStep.HOLD, decideCheck(REFRESH_HOLD_SPEED_MPS, min, min))
    }

    @Test
    fun `the 11-21 subway is held on the way and re-planned once slow`() {
        // 18:10:53 re-plan → 18:19:00 exit, 4.6 km in 487 s: held, even taking 50 m off for a fix without accuracy.
        val onTheWay = speedSincePlan(at(0.0), NOW, fix(4600.0, NOW + 487 * sec, accuracy = null))
        assertEquals(9.34f, onTheWay!!, 0.01f)
        assertEquals(ExitStep.HOLD, decideAtExit(onTheWay))
        // The 18:43:25 exit: 1.9 km in 732 s is slower than 10 km/h on average, so it re-plans.
        val slowed = speedSincePlan(at(0.0), NOW, fix(1900.0, NOW + 732 * sec, accuracy = null))
        assertEquals(2.53f, slowed!!, 0.01f)
        assertEquals(ExitStep.REFRESH, decideAtExit(slowed))
    }

    @Test
    fun `a minute at 60 km h keeps the hold, a slow minute re-plans`() {
        val a = fix(0.0, NOW, boot)
        val fast = fix(1000.0, NOW + min, boot + min)
        assertEquals(CheckStep.HOLD, decideCheck(moveSpeed(a, fast), spanMs(a, fast), 3 * min))
        val slow = fix(100.0, NOW + min, boot + min)
        assertEquals(CheckStep.REFRESH, decideCheck(moveSpeed(a, slow), spanMs(a, slow), 3 * min))
        // Unknown with enough time between the fixes counts as slow.
        assertEquals(CheckStep.REFRESH, decideCheck(null, min, 3 * min))
    }

    @Test
    fun `the same stale fix twice, or too little time between fixes, is looked at again`() {
        val a = fix(500.0, NOW, boot)
        assertEquals(CheckStep.RECHECK, decideCheck(moveSpeed(a, a), spanMs(a, a), min))
        val early = fix(800.0, NOW + 20 * sec, boot + 20 * sec)
        assertEquals(CheckStep.RECHECK, decideCheck(moveSpeed(a, early), spanMs(a, early), min))
        val noTime = fix(800.0, timeMs = null, elapsedMs = null)
        assertEquals(CheckStep.RECHECK, decideCheck(moveSpeed(a, noTime), spanMs(a, noTime), min))
    }

    @Test
    fun `an hour held re-plans however fast, and so does a clock set back`() {
        assertEquals(CheckStep.HOLD, decideCheck(20f, min, REFRESH_HOLD_MAX_MS - 1))
        assertEquals(CheckStep.REFRESH, decideCheck(20f, min, REFRESH_HOLD_MAX_MS))
        assertEquals(CheckStep.REFRESH, decideCheck(20f, null, REFRESH_HOLD_MAX_MS)) // the hour wins over looking again
        assertEquals(CheckStep.REFRESH, decideCheck(20f, min, -1))
        assertTrue(holdOver(-1))
        assertFalse(holdOver(0))
        assertTrue(holdOver(REFRESH_HOLD_MAX_MS))
    }

    @Test
    fun `time since boot is used only when it agrees with the wall times`() {
        val a = fix(0.0, NOW, boot)
        // Agrees within 10 s: the steadier clock.
        assertEquals(61_000L, spanMs(a, fix(0.0, NOW + 60_000, boot + 61_000)))
        // A reboot in between: time since boot started again.
        assertEquals(60_000L, spanMs(a, fix(0.0, NOW + 60_000, 30_000)))
        // Disagrees by more than 10 s: the wall times.
        assertEquals(120_000L, spanMs(a, fix(0.0, NOW + 120_000, boot + 40_000)))
        // Only one of the two has a time since boot: the wall times.
        assertEquals(60_000L, spanMs(a, fix(0.0, NOW + 60_000, null)))
        // Without wall times nothing can check the time since boot.
        assertNull(spanMs(fix(0.0, null, boot), fix(0.0, null, boot + min)))
    }

    @Test
    fun `a fix becomes a hold position field for field`() {
        val f = Fix(at(10.0), 1.2f, NOW, 99L, 8f)
        assertEquals(HoldFix(f.at.latitude, f.at.longitude, 8f, NOW, 99L), f.toHoldFix())
        assertEquals(f.at, f.toHoldFix().at)
        // And back, without the speed: a stored position is only used as a place to re-plan at.
        assertEquals(Fix(f.at, null, NOW, 99L, 8f), f.toHoldFix().toFix())
    }

    @Test
    fun `a re-plan blocked from the network tries once as an expedited job, then a minute apart`() {
        assertEquals(ReplanRetry.EXPEDITED, replanRetry(0))
        assertEquals(ReplanRetry.DELAYED, replanRetry(1))
        assertEquals(ReplanRetry.DELAYED, replanRetry(7))
        assertEquals(ReplanRetry.EXPEDITED, replanRetry(-1)) // never stored, but not a reason to wait
    }

    @Test
    fun `a re-plan waits for the network up to 15 minutes, then goes ahead without it`() {
        assertEquals(15 * min, REFRESH_HOLD_REPLAN_WAIT_MAX_MS)
        assertFalse(replanGivesUp(NOW, NOW))
        assertFalse(replanGivesUp(NOW, NOW + 15 * min - 1))
        assertTrue(replanGivesUp(NOW, NOW + 15 * min))
        assertTrue(replanGivesUp(NOW, NOW - sec)) // the clock was set back
    }

    @Test
    fun `the give-up safety job waits what is left of the 15 minutes, nothing once they are over`() {
        assertEquals(15 * min, replanWaitLeft(NOW, NOW))
        assertEquals(5 * min, replanWaitLeft(NOW, NOW + 10 * min))
        assertEquals(1L, replanWaitLeft(NOW, NOW + 15 * min - 1))
        assertEquals(0L, replanWaitLeft(NOW, NOW + 15 * min))
        assertEquals(0L, replanWaitLeft(NOW, NOW + 3 * 60 * min))
        assertEquals(0L, replanWaitLeft(NOW, NOW - sec)) // the clock was set back: give up, as replanGivesUp says
    }

    @Test
    fun `a waiting re-plan is dropped only for a finished newer plan near the user`() {
        val planAt = NOW - 10 * min
        // The app was opened here meanwhile: its window is newer, registered and centred 200 m away.
        assertTrue(replanSuperseded(NOW, planAt, registered = true, centerDistanceM = 200.0))
        assertTrue(replanSuperseded(NOW, planAt, registered = true, centerDistanceM = REFRESH_RADIUS_M))
        // The plan is still the one the re-plan was meant to replace.
        assertFalse(replanSuperseded(planAt, planAt, registered = true, centerDistanceM = 0.0))
        // A restart re-planned at the old center, 5 km back.
        assertFalse(replanSuperseded(NOW, planAt, registered = true, centerDistanceM = 5000.0))
        // The newer plan's registration did not finish, or there is no window at all.
        assertFalse(replanSuperseded(NOW, planAt, registered = false, centerDistanceM = 200.0))
        assertFalse(replanSuperseded(null, planAt, registered = true, centerDistanceM = null))
    }

    @Test
    fun `a waiting re-plan goes to a newer fix, and keeps the decided one otherwise`() {
        val decided = fix(0.0, NOW)
        assertEquals(decided, replanCenter(null, decided))
        // The user walked on for five minutes while the network was blocked.
        val walkedOn = fix(400.0, NOW + 5 * min)
        assertEquals(walkedOn, replanCenter(walkedOn, decided))
        // A fix from the same moment counts as new: the decided one is never preferred to an equal one.
        assertEquals(fix(30.0, NOW), replanCenter(fix(30.0, NOW), decided))
        // The phone handed back an older position than the one decided at.
        assertEquals(decided, replanCenter(fix(900.0, NOW - min), decided))
        // A fix without a wall time cannot be called newer; the decided one without one is the older.
        assertEquals(decided, replanCenter(fix(400.0, timeMs = null), decided))
        assertEquals(walkedOn, replanCenter(walkedOn, fix(0.0, timeMs = null)))
    }

    @Test
    fun `the diagnostic line shows speed, time since the last fix and time held`() {
        assertEquals("spd=3.10;span=245s;held=180s", describeHold(3.1f, 245_000, 180_000))
        assertEquals("spd=?;span=?;held=?", describeHold(null, null, null))
    }

    @Test
    fun `the check interval, the hour, the half minute, the assumed error and the clock tolerance are the documented values`() {
        assertEquals(10.0, REFRESH_HOLD_SPEED_MPS * 3.6, 1e-4)
        assertEquals(60 * sec, REFRESH_HOLD_CHECK_MS)
        assertEquals(60 * min, REFRESH_HOLD_MAX_MS)
        assertEquals(30 * sec, REFRESH_HOLD_MIN_SPAN_MS)
        assertEquals(50f, REFRESH_HOLD_ASSUMED_ACCURACY_M)
        assertEquals(10 * sec, REFRESH_HOLD_CLOCK_AGREE_MS)
        assertFalse(holdOver(REFRESH_HOLD_MAX_MS - 1))
    }

    @Test
    fun `exactly half a minute since the plan gives a speed, a millisecond less does not`() {
        // 310 m less the 10 m error in 30 s: 10 m/s.
        assertEquals(10f, speedSincePlan(at(0.0), NOW, fix(310.0, NOW + 30 * sec))!!, 1e-3f)
        assertNull(speedSincePlan(at(0.0), NOW, fix(310.0, NOW + 30 * sec - 1)))
        assertEquals(30 * sec, spanSincePlan(NOW, fix(310.0, NOW + 30 * sec)))
        assertEquals(-min, spanSincePlan(NOW, fix(310.0, NOW - min)))
        assertNull(spanSincePlan(NOW, fix(310.0, timeMs = null)))
    }

    @Test
    fun `between two fixes half a minute is enough, less or an unknown time gives no speed`() {
        val a = fix(0.0, NOW, boot)
        // 320 m less both 10 m errors in 30 s: 10 m/s.
        assertEquals(10f, moveSpeed(a, fix(320.0, NOW + 30 * sec, boot + 30 * sec))!!, 1e-3f)
        assertNull(moveSpeed(a, fix(320.0, NOW + 30 * sec - 1, boot + 30 * sec - 1)))
        assertNull(moveSpeed(a, a))
        assertNull(moveSpeed(a, fix(320.0, timeMs = null, elapsedMs = null)))
        // A position from before the last one (the phone handed back an older fix): no speed either.
        assertNull(moveSpeed(a, fix(320.0, NOW - min, boot - min)))
    }

    @Test
    fun `a check with too little time between its fixes looks again even when the speed reads fast`() {
        assertEquals(CheckStep.RECHECK, decideCheck(20f, 30 * sec - 1, min))
        assertEquals(CheckStep.HOLD, decideCheck(20f, 30 * sec, min))
        assertEquals(CheckStep.REFRESH, decideCheck(0f, 30 * sec, min))
        assertEquals(CheckStep.RECHECK, decideCheck(20f, null, min))
        assertEquals(CheckStep.RECHECK, decideCheck(null, 0L, min))
        // An older fix than the last one: the time between them runs backwards.
        assertEquals(CheckStep.RECHECK, decideCheck(null, -min, min))
    }

    @Test
    fun `time since boot counts while it is within 10 s of the wall times, either way, and not beyond`() {
        val a = fix(0.0, NOW, boot)
        assertEquals(70_000L, spanMs(a, fix(0.0, NOW + 60_000, boot + 70_000)))
        assertEquals(50_000L, spanMs(a, fix(0.0, NOW + 60_000, boot + 50_000)))
        assertEquals(60_000L, spanMs(a, fix(0.0, NOW + 60_000, boot + 70_001)))
        assertEquals(60_000L, spanMs(a, fix(0.0, NOW + 60_000, boot + 49_999)))
        // The same fix twice: no time at all, by either clock.
        assertEquals(0L, spanMs(a, a))
    }

    @Test
    fun `the speed between two fixes is measured over the time since boot when that is trusted`() {
        val a = fix(0.0, NOW, boot)
        // 630 m less both 10 m errors: 10 m/s over the 61 s since boot, not over the 60 s of wall time.
        assertEquals(10f, moveSpeed(a, fix(630.0, NOW + 60 * sec, boot + 61 * sec))!!, 1e-3f)
        // A reboot in between: the time since boot started again, so the wall times count.
        assertEquals(10f, moveSpeed(a, fix(620.0, NOW + 60 * sec, 30 * sec))!!, 1e-3f)
    }

    @Test
    fun `a move inside the two fixes' errors is no move, and a missing accuracy counts 50 m on its own side only`() {
        assertEquals(0f, moveSpeed(fix(0.0, NOW, accuracy = 10f), fix(15.0, NOW + min, accuracy = 10f))!!)
        // 1000 m less 10 m and the assumed 50 m, in 100 s.
        assertEquals(9.4f, moveSpeed(fix(0.0, NOW, accuracy = 10f), fix(1000.0, NOW + 100 * sec, accuracy = null))!!, 1e-3f)
        assertEquals(9.4f, moveSpeed(fix(0.0, NOW, accuracy = null), fix(1000.0, NOW + 100 * sec, accuracy = 10f))!!, 1e-3f)
    }

    @Test
    fun `a walker leaving the region is not held, unless a re-plan without a position just restamped the old center`() {
        // 1 km on foot in 12 minutes.
        assertEquals(ExitStep.REFRESH, decideAtExit(speedSincePlan(at(0.0), NOW, fix(1000.0, NOW + 12 * min))))
        // A restart or a quick save re-planned at the old center 40 s ago: "1 km in 40 s" holds once...
        assertEquals(ExitStep.HOLD, decideAtExit(speedSincePlan(at(0.0), NOW, fix(1000.0, NOW + 40 * sec))))
        // ...and the check a minute later, 80 m on, re-plans.
        val exit = fix(1000.0, NOW + 40 * sec, boot)
        val next = fix(1080.0, NOW + 100 * sec, boot + min)
        assertEquals(CheckStep.REFRESH, decideCheck(moveSpeed(exit, next), spanMs(exit, next), min))
        // Within half a minute of that re-plan the speed is unknown, and the exit re-plans at once.
        assertEquals(ExitStep.REFRESH, decideAtExit(speedSincePlan(at(0.0), NOW, fix(1000.0, NOW + 20 * sec))))
    }

    @Test
    fun `a newer plan just beyond the refresh radius, or one with no center, does not replace a waiting re-plan`() {
        val planAt = NOW - 10 * min
        assertFalse(replanSuperseded(NOW, planAt, registered = true, centerDistanceM = REFRESH_RADIUS_M + 0.1))
        assertFalse(replanSuperseded(NOW, planAt, registered = true, centerDistanceM = null))
        // A stamp older than the plan held (the clock was set back before the app re-planned) is still another plan.
        assertTrue(replanSuperseded(planAt - min, planAt, registered = true, centerDistanceM = 0.0))
    }

    @Test
    fun `with battery saver on a fast exit re-plans at once and a check ends the hold, however fast`() {
        // 4.6 km in 487 s (the 11-21 subway exit): held without battery saver, re-planned with it.
        val fast = speedSincePlan(at(0.0), NOW, fix(4600.0, NOW + 487 * sec))
        assertEquals(ExitStep.HOLD, decideAtExit(fast))
        assertEquals(ExitStep.REFRESH, decideAtExit(fast, powerSave = true))
        assertEquals(ExitStep.REFRESH, decideAtExit(null, powerSave = true))
        // A check: fast, too little time between the fixes, or unknown, all re-plan while the saver is on.
        assertEquals(CheckStep.HOLD, decideCheck(20f, min, min))
        assertEquals(CheckStep.REFRESH, decideCheck(20f, min, min, powerSave = true))
        assertEquals(CheckStep.REFRESH, decideCheck(20f, 10 * sec, min, powerSave = true))
        assertEquals(CheckStep.REFRESH, decideCheck(null, null, min, powerSave = true))
        assertEquals(CheckStep.RECHECK, decideCheck(20f, 10 * sec, min, powerSave = false))
    }
}

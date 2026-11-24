package com.capstone.snapspot.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

/**
 * The GPS speed an entry's decision waits for: how much of a measured speed is certain, when an entry waits at all,
 * how long the wait lasts (on the test's virtual clock, which only moves while something waits), and the line the
 * wait leaves in the record.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GpsSpeedTest {
    /** When the app received the entry, on the clock that counts from the phone's start. */
    private val received = 500_000L

    private fun speed(atMs: Long, mps: Float = 6f, accuracy: Float? = null) = GpsSpeed(atMs, mps, accuracy)

    // ---- the speed for sure ----

    @Test
    fun `the speed for sure is the measured one less the error the GPS gives for it`() {
        assertEquals(6.5f, GpsSpeed(0, 8.0f, 1.5f).atLeast(), 0.001f)
        assertEquals(2.0f, GpsSpeed(0, 3.5f, 1.5f).atLeast(), 0.001f)
        // 3.5 as measured is a vehicle's speed; with that error it may as well be a walker's.
        assertTrue(isVehicleSpeed(3.5f))
        assertFalse(isVehicleSpeed(GpsSpeed(0, 3.5f, 1.5f).atLeast()))
    }

    @Test
    fun `without an error the speed counts as it is`() {
        assertEquals(3.5f, GpsSpeed(0, 3.5f).atLeast(), 0.001f)
        assertEquals(8.0f, GpsSpeed(0, 8.0f, accuracy = null).atLeast(), 0.001f)
    }

    @Test
    fun `an error larger than the speed leaves zero, never less`() {
        assertEquals(0f, GpsSpeed(0, 1.0f, 4.0f).atLeast())
        assertEquals(0f, GpsSpeed(0, 1.5f, 1.5f).atLeast())
        assertEquals(0f, GpsSpeed(0, 0f, 0.3f).atLeast())
    }

    @Test
    fun `an error that is not a number or is below zero is not taken off`() {
        assertEquals(3.5f, GpsSpeed(0, 3.5f, Float.NaN).atLeast(), 0.001f)
        assertEquals(3.5f, GpsSpeed(0, 3.5f, -1.5f).atLeast(), 0.001f) // and not added on either
        assertEquals(3.5f, GpsSpeed(0, 3.5f, 0f).atLeast(), 0.001f)
    }

    @Test
    fun `the error can take a speed below the vehicle line`() {
        // Asked through isVehicleSpeed, as the decision does: 4.3f - 1.5f is not written exactly as 2.8f.
        assertTrue(isVehicleSpeed(GpsSpeed(0, 4.3f, 1.5f).atLeast()))  // 2.8: a vehicle for sure
        assertFalse(isVehicleSpeed(GpsSpeed(0, 4.2f, 1.5f).atLeast())) // 2.7: no longer
        assertTrue(isVehicleSpeed(GpsSpeed(0, VEHICLE_SPEED_MPS).atLeast()))        // exactly the line, no error given
        assertFalse(isVehicleSpeed(GpsSpeed(0, VEHICLE_SPEED_MPS, 0.1f).atLeast())) // the same speed with an error
    }

    // ---- whether an entry waits ----

    @Test
    fun `an entry waits for a GPS speed only when every condition holds`() {
        fun waits(entering: Boolean = true, hasTarget: Boolean = true, fixSpeed: Float? = null, probing: Boolean = true, enabled: Boolean = true) =
            waitsForGpsSpeed(entering, hasTarget, fixSpeed, probing, enabled)
        assertTrue(waits())
        assertFalse(waits(entering = false))  // not an entry
        assertFalse(waits(hasTarget = false)) // the refresh region alone
        assertFalse(waits(fixSpeed = 1.2f))   // the fix that came with the entry had a speed
        assertFalse(waits(fixSpeed = 0f))     // standing still is a speed too
        assertFalse(waits(probing = false))   // the probe was not started for this entry
        assertFalse(waits(enabled = false))   // the switch is off
    }

    @Test
    fun `of all thirty-two combinations exactly one waits`() {
        val flags = listOf(true, false)
        val waiting = buildList {
            for (entering in flags) for (hasTarget in flags) for (fixSpeed in listOf(null, 1.2f)) for (probing in flags) for (enabled in flags) {
                if (waitsForGpsSpeed(entering, hasTarget, fixSpeed, probing, enabled)) {
                    add("entering=$entering target=$hasTarget fixSpeed=$fixSpeed probing=$probing enabled=$enabled")
                }
            }
        }
        assertEquals(listOf("entering=true target=true fixSpeed=null probing=true enabled=true"), waiting)
    }

    // ---- waiting for a speed ----

    @Test
    fun `a speed measured in time is given without waiting`() = runTest {
        val feed = SpeedFeed()
        val measured = speed(atMs = received + 400)
        feed.offer(measured)
        assertEquals(measured, feed.await(notBeforeMs = received, deadlineMs = received + 10_000, nowMs = received + 500))
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a speed from before is passed over, and the first one in time is given when it comes`() = runTest {
        val feed = SpeedFeed()
        feed.offer(speed(atMs = received - 1))
        val first = speed(atMs = received + 2_900, mps = 1.1f)
        launch {
            delay(1_000); feed.offer(speed(atMs = received - 1, mps = 9f)) // an old one that comes late is passed over as well
            delay(2_000); feed.offer(first)
            delay(1_000); feed.offer(speed(atMs = received + 3_900, mps = 7f))
        }
        assertEquals(first, feed.await(notBeforeMs = received, deadlineMs = received + 10_000, nowMs = received))
        assertEquals(3_000L, currentTime)
    }

    @Test
    fun `no speed by the deadline is null, and the wait lasted until then`() = runTest {
        val feed = SpeedFeed()
        feed.offer(speed(atMs = received - 1)) // too old
        launch { delay(6_500); feed.offer(speed(atMs = received + 7_400)) } // half a second after the deadline
        assertNull(feed.await(notBeforeMs = received, deadlineMs = received + 7_000, nowMs = received + 1_000))
        assertEquals(6_000L, currentTime)
    }

    @Test
    fun `past the deadline nothing is waited for - a speed from that span is given, any other or none is null`() = runTest {
        val feed = SpeedFeed()
        val deadline = received + 10_000
        assertNull(feed.await(notBeforeMs = received, deadlineMs = deadline, nowMs = deadline)) // the deadline itself
        assertNull(feed.await(notBeforeMs = received, deadlineMs = deadline, nowMs = received + 60_000))
        feed.offer(speed(atMs = received - 1)) // measured before the span
        assertNull(feed.await(notBeforeMs = received, deadlineMs = deadline, nowMs = received + 60_000))
        val inTime = speed(atMs = received + 2_000)
        feed.offer(inTime)
        assertEquals(inTime, feed.await(notBeforeMs = received, deadlineMs = deadline, nowMs = received + 60_000))
        feed.offer(speed(atMs = received + 50_000)) // measured after it: the caller is late, and this speed is from then
        assertNull(feed.await(notBeforeMs = received, deadlineMs = deadline, nowMs = received + 60_000))
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a speed measured exactly at either end of the span counts, one just outside does not`() = runTest {
        val deadline = received + 10_000
        for ((atMs, counts) in listOf(received - 1 to false, received to true, deadline to true, deadline + 1 to false)) {
            val measured = speed(atMs)
            val feed = SpeedFeed().apply { offer(measured) }
            val got = feed.await(notBeforeMs = received, deadlineMs = deadline, nowMs = received + 60_000) // long past: no wait
            assertEquals(if (counts) measured else null, got, "measured at $atMs")
        }
        assertEquals(0L, currentTime)
    }

    @Test
    fun `the wait is never longer than ten seconds, however far away the deadline`() = runTest {
        val feed = SpeedFeed()
        assertNull(feed.await(notBeforeMs = received, deadlineMs = received + 3_600_000, nowMs = received))
        assertEquals(ENTRY_SPEED_WAIT_MS, currentTime)
        assertNull(feed.await(notBeforeMs = received, deadlineMs = Long.MAX_VALUE, nowMs = received))
        assertEquals(2 * ENTRY_SPEED_WAIT_MS, currentTime)
    }

    // ---- the speed for an entry ----

    @Test
    fun `a speed from two seconds before the entry counts as that moment's, an older one does not`() = runTest {
        val justBefore = speed(atMs = received - ENTRY_SPEED_FRESH_MS)
        val fresh = SpeedFeed().apply { offer(justBefore) }
        assertEquals(justBefore, fresh.forEntry(received, nowMs = received + 300))
        assertEquals(0L, currentTime) // it was there already

        val old = SpeedFeed().apply { offer(speed(atMs = received - ENTRY_SPEED_FRESH_MS - 1)) }
        assertNull(old.forEntry(received, nowMs = received + 300))
        assertEquals(ENTRY_SPEED_WAIT_MS - 300, currentTime) // a newer one was waited for until ten seconds after the entry
    }

    @Test
    fun `the first speed after the entry is given as soon as it comes`() = runTest {
        val feed = SpeedFeed()
        val first = speed(atMs = received + 3_100, mps = 6.14f, accuracy = 0.42f)
        launch {
            delay(3_200); feed.offer(first)
            delay(1_000); feed.offer(speed(atMs = received + 4_100, mps = 1f))
        }
        assertEquals(first, feed.forEntry(received, nowMs = received))
        assertEquals(3_200L, currentTime)
    }

    @Test
    fun `a worker that starts four seconds late waits six at most`() = runTest {
        val feed = SpeedFeed()
        launch { delay(ENTRY_SPEED_WAIT_MS - 4_000 + 500); feed.offer(speed(atMs = received + ENTRY_SPEED_WAIT_MS + 400)) } // just too late
        assertNull(feed.forEntry(received, nowMs = received + 4_000))
        assertEquals(ENTRY_SPEED_WAIT_MS - 4_000, currentTime) // until ten seconds after the entry, not after its own start
    }

    @Test
    fun `a late worker still gets a speed that comes before the ten seconds are over`() = runTest {
        val feed = SpeedFeed()
        val inTime = speed(atMs = received + 8_900)
        launch { delay(5_000); feed.offer(inTime) } // nine seconds after the entry
        assertEquals(inTime, feed.forEntry(received, nowMs = received + 4_000))
        assertEquals(5_000L, currentTime)
    }

    @Test
    fun `a worker that runs again after the ten seconds does not wait`() = runTest {
        val feed = SpeedFeed()
        assertNull(feed.forEntry(received, nowMs = received + ENTRY_SPEED_WAIT_MS))
        assertNull(feed.forEntry(received, nowMs = received + 45_000))
        val came = speed(atMs = received + 3_000)
        feed.offer(came)
        assertEquals(came, feed.forEntry(received, nowMs = received + 45_000)) // what came within the ten seconds is still given
        val lastMoment = speed(atMs = received + ENTRY_SPEED_WAIT_MS)
        feed.offer(lastMoment)
        assertEquals(lastMoment, feed.forEntry(received, nowMs = received + 45_000))
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a worker that starts minutes late does not take a speed from then for the entry's`() = runTest {
        val minutesLater = SpeedFeed().apply { offer(speed(atMs = 150_000)) } // 50 seconds after the entry, 40 after its wait ended
        assertNull(minutesLater.forEntry(receivedMs = 100_000, nowMs = 400_000))
        val justAfter = SpeedFeed().apply { offer(speed(atMs = 100_000 + ENTRY_SPEED_WAIT_MS + 1)) }
        assertNull(justAfter.forEntry(receivedMs = 100_000, nowMs = 400_000))
        assertEquals(0L, currentTime)
    }

    @Test
    fun `an entry without a time counts from now`() = runTest {
        val now = 700_000L
        val justBefore = speed(atMs = now - ENTRY_SPEED_FRESH_MS)
        val fresh = SpeedFeed().apply { offer(justBefore) }
        assertEquals(justBefore, fresh.forEntry(receivedMs = -1, nowMs = now))
        assertEquals(0L, currentTime)

        val old = SpeedFeed().apply { offer(speed(atMs = now - ENTRY_SPEED_FRESH_MS - 1)) }
        assertNull(old.forEntry(receivedMs = -1, nowMs = now))
        assertEquals(ENTRY_SPEED_WAIT_MS, currentTime) // the whole ten seconds, from now
    }

    @Test
    fun `an entry received at zero has a time like any other`() = runTest {
        assertNull(SpeedFeed().forEntry(receivedMs = 0, nowMs = 3_000))
        assertEquals(ENTRY_SPEED_WAIT_MS - 3_000, currentTime) // counted from the entry, not from now
    }

    @Test
    fun `an entry from before the phone was restarted is not waited for`() = runTest {
        val feed = SpeedFeed()
        assertNull(feed.forEntry(receivedMs = 86_400_000, nowMs = 40_000)) // its time lies ahead of now
        assertNull(feed.forEntry(receivedMs = 40_001, nowMs = 40_000))
        feed.offer(speed(atMs = 39_000)) // measured since the restart: not that entry's
        assertNull(feed.forEntry(receivedMs = 86_400_000, nowMs = 40_000))
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a caller cancelled while waiting is cancelled, not handed a null`() = runTest {
        val feed = SpeedFeed()
        var returned = false
        val job = launch {
            feed.forEntry(received, nowMs = received)
            returned = true
        }
        advanceTimeBy(1_000)
        assertTrue(job.isActive) // a second in, it is still waiting
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(returned)
        assertEquals(1_000L, currentTime) // and the rest of the ten seconds was not waited out
    }

    // ---- the record ----

    @Test
    fun `the outcome is got when a speed came and timeout when none did`() {
        assertEquals("got", speedWaitOutcome(speed(atMs = received)))
        assertEquals("got", speedWaitOutcome(GpsSpeed(0, 0f))) // standing still is a speed too
        assertEquals("timeout", speedWaitOutcome(null))
    }

    @Test
    fun `the record line gives the speed as measured, its error and the wait, and leaves out what is missing`() {
        assertEquals("speed=6.14;sacc=0.42;waited=3.2s", speedWaitLine(GpsSpeed(0, 6.14f, 0.42f), 3_200))
        assertEquals("speed=6.14;waited=3.2s", speedWaitLine(GpsSpeed(0, 6.14f), 3_200))
        assertEquals("waited=10.0s", speedWaitLine(null, 10_000))
        assertEquals("speed=8.00;sacc=1.50;waited=0.0s", speedWaitLine(GpsSpeed(0, 8.0f, 1.5f), 0)) // as measured, not less its error
    }

    @Test
    fun `a wait below zero is written as zero`() {
        assertEquals("waited=0.0s", speedWaitLine(null, -500))
        assertEquals("speed=6.14;waited=0.0s", speedWaitLine(GpsSpeed(0, 6.14f), -1))
    }

    @Test
    fun `decimals keep their point on a phone whose language writes a comma`() {
        val savedDefault = Locale.getDefault()
        val savedDisplay = Locale.getDefault(Locale.Category.DISPLAY)
        val savedFormat = Locale.getDefault(Locale.Category.FORMAT)
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("6,1", String.format("%.1f", 6.1f)) // German does write a comma, so the lines below prove something
            assertEquals("speed=6.14;sacc=0.42;waited=3.2s", speedWaitLine(GpsSpeed(0, 6.14f, 0.42f), 3_200))
            assertEquals("waited=10.0s", speedWaitLine(null, 10_000))
        } finally {
            Locale.setDefault(savedDefault)
            Locale.setDefault(Locale.Category.DISPLAY, savedDisplay)
            Locale.setDefault(Locale.Category.FORMAT, savedFormat)
        }
    }
}

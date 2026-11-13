package com.capstone.snapspot.data

import com.capstone.snapspot.core.motion.MotionState
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ActivityStateStoreTest {
    @TempDir lateinit var dir: File

    @Test fun `nothing reported reads as an empty reading`() = runTest {
        val r = ActivityStateStore(dir).reading(1_000)
        assertNull(r.activity)
        assertNull(r.freshActivity())
    }

    @Test fun `a report becomes the state, aged against now, and survives a restart`() = runTest {
        ActivityStateStore(dir).record(MotionState.VEHICLE, atMs = 10_000)
        val r = ActivityStateStore(dir).reading(70_000)
        assertEquals(MotionState.VEHICLE, r.activity)
        assertEquals(60_000L, r.activityAgeMs)
        assertEquals(60_000L, r.sinceChangeMs)
        assertNull(r.previousActivity)
    }

    @Test fun `a different state replaces it and remembers the one before`() = runTest {
        val s = ActivityStateStore(dir)
        s.record(MotionState.VEHICLE, 10_000)
        s.record(MotionState.STILL, 100_000)
        val r = s.reading(130_000)
        assertEquals(MotionState.STILL, r.activity)
        assertEquals(MotionState.VEHICLE, r.previousActivity)
        assertEquals(30_000L, r.sinceChangeMs)
    }

    @Test fun `the same state again only refreshes when it was last seen`() = runTest {
        val s = ActivityStateStore(dir)
        s.record(MotionState.STILL, 10_000)
        s.record(MotionState.STILL, 200_000)
        s.record(MotionState.STILL, 150_000) // an older report never moves it back
        val r = s.reading(210_000)
        assertEquals(10_000L, r.activityAgeMs)
        assertEquals(200_000L, r.sinceChangeMs)
    }

    @Test fun `an unknown report changes nothing`() = runTest {
        val s = ActivityStateStore(dir)
        s.record(MotionState.WALKING, 10_000)
        s.record(MotionState.UNKNOWN, 20_000)
        assertEquals(MotionState.WALKING, s.reading(30_000).activity)
    }

    @Test fun `a report from the future is not a negative age`() = runTest {
        val s = ActivityStateStore(dir)
        s.record(MotionState.WALKING, 50_000)
        assertEquals(0L, s.reading(10_000).activityAgeMs)
    }
}

package com.capstone.snapspot.data

import com.capstone.snapspot.core.motion.MotionState
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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

    // ---- two files: the state from transition reports, and the state from the one-minute reports ----

    @Test fun `without a name the file is the one for transition reports`() = runTest {
        assertEquals("motion_activity.json", ActivityStateStore.TRANSITIONS_FILE)
        ActivityStateStore(dir).record(MotionState.VEHICLE, 10_000)
        assertTrue(File(dir, "motion_activity.json").isFile)
        assertFalse(File(dir, ActivityStateStore.POLL_FILE).exists())
        // A store given that name reads what the unnamed one wrote.
        assertEquals(MotionState.VEHICLE, ActivityStateStore(dir, ActivityStateStore.TRANSITIONS_FILE).reading(20_000).activity)
    }

    @Test fun `the one-minute reports have a file of their own`() = runTest {
        assertEquals("motion_activity_poll.json", ActivityStateStore.POLL_FILE)
        ActivityStateStore(dir, ActivityStateStore.POLL_FILE).record(MotionState.WALKING, 10_000)
        assertTrue(File(dir, "motion_activity_poll.json").isFile)
        assertFalse(File(dir, ActivityStateStore.TRANSITIONS_FILE).exists())
        assertNull(ActivityStateStore(dir).reading(20_000).activity)
        assertEquals(MotionState.WALKING, ActivityStateStore(dir, ActivityStateStore.POLL_FILE).reading(20_000).activity)
    }

    @Test fun `a report kept in one file changes nothing in the other`() = runTest {
        val transitions = ActivityStateStore(dir)
        val poll = ActivityStateStore(dir, ActivityStateStore.POLL_FILE)
        transitions.record(MotionState.VEHICLE, 10_000)
        assertNull(poll.reading(20_000).activity)
        assertNull(poll.current())

        // Minute after minute of reports: the transition state is neither refreshed nor replaced.
        poll.record(MotionState.VEHICLE, 60_000)
        poll.record(MotionState.VEHICLE, 120_000)
        poll.record(MotionState.STILL, 180_000)
        val t = transitions.reading(190_000)
        assertEquals(MotionState.VEHICLE, t.activity)
        assertEquals(180_000L, t.activityAgeMs)
        assertEquals(180_000L, t.sinceChangeMs)
        assertNull(t.previousActivity)

        // And a transition report leaves the one-minute state as it was.
        val before = poll.reading(190_000)
        transitions.record(MotionState.WALKING, 185_000)
        assertEquals(before, poll.reading(190_000))
        assertEquals(MotionState.STILL, before.activity)
        assertEquals(MotionState.VEHICLE, before.previousActivity)
        assertEquals(10_000L, before.activityAgeMs)
        assertEquals(MotionState.WALKING, transitions.reading(190_000).activity)
    }

    @Test fun `both files survive a restart side by side, each with its own state`() = runTest {
        ActivityStateStore(dir).record(MotionState.VEHICLE, 10_000)
        ActivityStateStore(dir, ActivityStateStore.POLL_FILE).record(MotionState.WALKING, 40_000)
        assertEquals(setOf(ActivityStateStore.TRANSITIONS_FILE, ActivityStateStore.POLL_FILE), dir.list()!!.toSet())
        val t = ActivityStateStore(dir).reading(70_000)
        val p = ActivityStateStore(dir, ActivityStateStore.POLL_FILE).reading(70_000)
        assertEquals(MotionState.VEHICLE, t.activity)
        assertEquals(60_000L, t.activityAgeMs)
        assertEquals(MotionState.WALKING, p.activity)
        assertEquals(30_000L, p.activityAgeMs)
    }
}

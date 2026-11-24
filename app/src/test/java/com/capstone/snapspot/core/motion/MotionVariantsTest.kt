package com.capstone.snapspot.core.motion

import com.capstone.snapspot.data.ActivityStateStore
import com.capstone.snapspot.data.SettingsStore
import com.capstone.snapspot.location.StepReading
import com.capstone.snapspot.location.StepSource
import com.capstone.snapspot.location.motion.MotionVariants
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class MotionVariantsTest {
    @TempDir lateinit var dir: File

    @Test fun `ids are unique and the default is on the list`() {
        val ids = MOTION_VARIANTS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(MOTION_VARIANT_DEFAULT in ids)
    }

    @Test fun `a release build always runs the default whatever is stored`() {
        for (v in MOTION_VARIANTS) assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId(v.id, debug = false))
        assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId(null, debug = false))
    }

    @Test fun `a debug build runs the stored variant, and the default for a missing or removed one`() {
        for (v in MOTION_VARIANTS) assertEquals(v.id, effectiveVariantId(v.id, debug = true))
        assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId(null, debug = true))
        assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId("removed-variant", debug = true))
        assertEquals(MOTION_VARIANT_DEFAULT, validVariantId("removed-variant"))
    }

    @Test fun `OS activity types map to states, and doubtful or irrelevant ones to nothing`() {
        assertEquals(MotionState.VEHICLE, activityStateOf(0))
        assertEquals(MotionState.WALKING, activityStateOf(2))
        assertEquals(MotionState.WALKING, activityStateOf(7))
        assertEquals(MotionState.WALKING, activityStateOf(8))
        assertEquals(MotionState.STILL, activityStateOf(3))
        assertNull(activityStateOf(1)) // bicycle
        assertNull(activityStateOf(4)) // unknown
        assertNull(activityStateOf(5)) // tilting
        assertEquals(MotionState.VEHICLE, activityStateOf(0, confidence = 80))
        assertNull(activityStateOf(0, confidence = 50)) // 50 or less: another activity may be as likely
    }

    // ---- the variants as they are built (location/motion/MotionVariants.kt), against the record of all four ----
    // A debug build reads everything once per entry and records what each variant would have decided on it
    // (core/motion/Shadow.kt). The line of the variant that really runs is only true when that one reading gives each
    // variant exactly what it reads by itself, and when both sides decide by the same rules.

    private val fixedNow = 10_000_000L
    private val counted = StepReading(count = 4321, countingSinceMs = fixedNow - 61_000)

    /** What the clock says; a test that lets time pass moves it. */
    private var clockNow = fixedNow

    private fun stepsOf(reading: StepReading?) = object : StepSource {
        override suspend fun read(): StepReading? = reading
    }

    /** A counter that takes a while to answer: once it has, the clock says `doneAt`. */
    private fun slowSteps(doneAt: Long, reading: StepReading?) = object : StepSource {
        override suspend fun read(): StepReading? {
            clockNow = doneAt
            return reading
        }
    }

    private fun variants(steps: StepSource, transitions: ActivityStateStore, poll: ActivityStateStore) =
        MotionVariants(SettingsStore(dir), steps, transitions, poll, debug = true, clock = { clockNow })

    /** The two files with different states: transitions say vehicle (seen 30s ago), the minute reports say walking (12s ago). */
    private suspend fun twoStates(): Pair<ActivityStateStore, ActivityStateStore> {
        val transitions = ActivityStateStore(dir)
        transitions.record(MotionState.WALKING, fixedNow - 300_000)
        transitions.record(MotionState.VEHICLE, fixedNow - 90_000)
        transitions.record(MotionState.VEHICLE, fixedNow - 30_000)
        val poll = ActivityStateStore(dir, ActivityStateStore.POLL_FILE)
        poll.record(MotionState.STILL, fixedNow - 200_000)
        poll.record(MotionState.WALKING, fixedNow - 12_000)
        return transitions to poll
    }

    private val vehicleSeen = MotionReading(
        activity = MotionState.VEHICLE, activityAgeMs = 30_000, previousActivity = MotionState.WALKING, sinceChangeMs = 90_000,
    )
    private val walkingSeen = MotionReading(
        activity = MotionState.WALKING, activityAgeMs = 12_000, previousActivity = MotionState.STILL, sinceChangeMs = 12_000,
    )

    @Test fun `every variant is built with the rules the record of all four uses for it`() {
        val built = variants(stepsOf(null), ActivityStateStore(dir), ActivityStateStore(dir, ActivityStateStore.POLL_FILE))
        for (v in MOTION_VARIANTS) {
            assertEquals(v.id, built.build(v.id).id)
            assertSame(motionPolicyOf(v.id), built.build(v.id).policy, v.id)
        }
        assertSame(motionPolicyOf("removed-variant"), built.build("removed-variant").policy)
        assertEquals(MOTION_VARIANT_DEFAULT, built.build("removed-variant").id)
    }

    @Test fun `what a variant reads by itself is what the one reading of everything gives it`() = runTest {
        val (transitions, poll) = twoStates()
        val built = variants(stepsOf(counted), transitions, poll)
        val all = built.readAll()
        for (v in MOTION_VARIANTS) assertEquals(built.build(v.id).source.read(), all.readingFor(v.id), v.id)
        assertEquals(built.build("removed-variant").source.read(), all.readingFor("removed-variant"))
        // Each variant did read its own things, so the lines above compared something.
        assertEquals(MotionReading(steps = 4321, stepsSinceMs = fixedNow - 61_000), built.build("steps60").source.read())
        assertEquals(vehicleSeen, built.build("activity").source.read())
        assertEquals(walkingSeen, built.build("activity-poll").source.read())
        assertEquals(vehicleSeen.copy(steps = 4321, stepsSinceMs = fixedNow - 61_000), built.build("hybrid").source.read())
    }

    @Test fun `the same holds when the step counter cannot be read`() = runTest {
        val (transitions, poll) = twoStates()
        val built = variants(stepsOf(null), transitions, poll)
        val all = built.readAll()
        assertNull(all.steps)
        assertNull(all.stepsSinceMs)
        for (v in MOTION_VARIANTS) assertEquals(built.build(v.id).source.read(), all.readingFor(v.id), v.id)
        assertEquals(MotionReading(), built.build("steps60").source.read())
        assertEquals(vehicleSeen, built.build("hybrid").source.read())
    }

    @Test fun `the same holds when the OS has reported nothing`() = runTest {
        val built = variants(stepsOf(counted), ActivityStateStore(dir), ActivityStateStore(dir, ActivityStateStore.POLL_FILE))
        val all = built.readAll()
        for (v in MOTION_VARIANTS) assertEquals(built.build(v.id).source.read(), all.readingFor(v.id), v.id)
        assertEquals(MotionReading(), built.build("activity").source.read())
        assertEquals(MotionReading(), built.build("activity-poll").source.read())
    }

    @Test fun `the one reading keeps the time it was read at and ages both OS states against it`() = runTest {
        val (transitions, poll) = twoStates()
        val all = variants(stepsOf(counted), transitions, poll).readAll()
        assertEquals(fixedNow, all.readAtMs)
        assertEquals(4321L, all.steps)
        assertEquals(fixedNow - 61_000, all.stepsSinceMs)
        assertEquals(vehicleSeen, all.transitions)
        assertEquals(walkingSeen, all.poll)
    }

    @Test fun `the clock is read after the steps, as the hybrid variant does`() = runTest {
        val (transitions, poll) = twoStates()
        val built = variants(slowSteps(doneAt = fixedNow, reading = counted), transitions, poll)
        clockNow = fixedNow - 2_000 // the counter takes two seconds to answer
        val all = built.readAll()
        assertEquals(fixedNow, all.readAtMs)
        assertEquals(30_000L, all.transitions.activityAgeMs)
        assertEquals(12_000L, all.poll.activityAgeMs)
        clockNow = fixedNow - 2_000
        assertEquals(built.build("hybrid").source.read(), all.readingFor("hybrid"))
    }
}

package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.*
import com.capstone.snapspot.core.motion.ACTIVITY_MAX_AGE_MS
import com.capstone.snapspot.core.motion.ActivityPolicy
import com.capstone.snapspot.core.motion.HybridPolicy
import com.capstone.snapspot.core.motion.MotionPolicy
import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.core.motion.MotionState
import com.capstone.snapspot.core.motion.SHADOW_EXPIRED
import com.capstone.snapspot.core.motion.SHADOW_OUTSIDE
import com.capstone.snapspot.core.motion.StepsPolicy
import com.capstone.snapspot.core.motion.applyPass
import com.capstone.snapspot.core.motion.shadowNeedsPosition
import com.capstone.snapspot.core.motion.shadowRecheckPass
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.HistoryEvent
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.notify.AlertService
import com.capstone.snapspot.notify.AlertServiceTest.FakeNotifier
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * A shadow recheck (`core/motion/ShadowHolds.kt`) must decide what the real recheck decides. The same held alerts and
 * the same inputs go through the real [PendingRecheck] (a real `AlertService`, a real `PendingStore` in a temporary
 * folder, the record collected) and through `shadowRecheckPass` + `applyPass`; the decision for every hold, the reason
 * a hold was dropped for, and the holds that remain have to be the same.
 *
 * Nothing is stored to alert about: an alert that is not posted settles the real hold all the same, and only the
 * decisions are compared. One test at the end stores a place, to show that "alert" is where the real path posts.
 */
class ShadowPassEquivalenceTest {
    @TempDir lateinit var dir: File

    /** The moment the held alerts below are laid out around. */
    private val t = NOW

    /** Where every held place and branch is (a made-up point, as the other recheck tests use). */
    private val spot = Coords(37.5, 127.0)

    private fun trace(regionId: String) = Trace(
        attemptId = "attempt", eventId = "event-$regionId", regionId = regionId, reason = "geofence",
        workerId = "entry-worker", variant = "steps60", motion = "steps=1000",
    )

    /** Held a minute ago by speed: no step window, so it can always be looked at. */
    private val noWindow = PendingAlert("p-a", "p-a", spot.latitude, spot.longitude, since = t - 60_000, trace = trace("p-a"))

    /** Held a minute ago on a slow arrival: its first step check is due exactly at `t`. */
    private val firstCheckDue = PendingAlert(
        "b|k1|1", "k1", spot.latitude, spot.longitude, since = t - 60_000, trace = trace("b|k1|1"),
        stepBase = 1000, stepAt = t - 60_000, stepCheckAt = t,
    )

    /** Held ten minutes ago, looked at twenty seconds before `t`: its new step window is still too short. No trace (an old entry). */
    private val checkedBefore = PendingAlert(
        "b|k2|2", "k2", spot.latitude, spot.longitude, since = t - 10 * 60_000, trace = null,
        stepBase = 1000, stepAt = t - 20_000,
    )

    /** Held fifteen seconds before `t`: its first step check is 45 seconds after `t`. */
    private val heldJustNow = PendingAlert(
        "p-d", "p-d", spot.latitude, spot.longitude, since = t - 15_000, trace = trace("p-d"),
        stepBase = 1000, stepAt = t - 15_000, stepCheckAt = t + 45_000,
    )

    private val holds = listOf(noWindow, firstCheckDue, checkedBefore, heldJustNow)

    /** When the recheck looks: before anything with a step window is ready, as each becomes ready, and past the 30 minutes. */
    private val times: List<Pair<String, Long>> = listOf(
        "5s before the first check" to t - 5_000,
        "at the first check" to t,
        "10s after, the short window is 30s old" to t + 10_000,
        "50s after, everything is ready" to t + 50_000,
        "one hold past its 30 minutes, two exactly at them" to t - 60_000 + PENDING_MAX_MS,
        "every hold past its 30 minutes" to t + PENDING_MAX_MS,
    )

    /** What was read at `now`. Every policy is given every reading; a field a policy does not read is ignored by it. */
    private fun readings(now: Long): List<Pair<String, MotionReading>> {
        val keptOn = t - 20 * 60_000 // the counter has been on since long before any step window began
        fun os(state: MotionState, ageMs: Long = 3_000) =
            MotionReading(activity = state, activityAgeMs = ageMs, previousActivity = MotionState.WALKING, sinceChangeMs = ageMs)
        return listOf(
            "nothing" to MotionReading(),
            "few steps" to MotionReading(steps = 1002, stepsSinceMs = keptOn),
            "few steps on a counter switched on just now" to MotionReading(steps = 1002, stepsSinceMs = now),
            "walking steps" to MotionReading(steps = 1040, stepsSinceMs = keptOn),
            "100 steps a minute and more" to MotionReading(steps = 101_000, stepsSinceMs = keptOn),
            "a counter that went down" to MotionReading(steps = 400, stepsSinceMs = keptOn),
            "fresh vehicle" to os(MotionState.VEHICLE),
            "fresh still, few steps" to os(MotionState.STILL).copy(steps = 1002, stepsSinceMs = keptOn),
            "fresh walking, walking steps" to os(MotionState.WALKING).copy(steps = 1040, stepsSinceMs = keptOn),
            "stale vehicle, few steps" to os(MotionState.VEHICLE, ACTIVITY_MAX_AGE_MS + 1).copy(steps = 1002, stepsSinceMs = keptOn),
            "state unknown" to os(MotionState.UNKNOWN),
        )
    }

    private val fixes: List<Pair<String, Fix?>> = listOf(
        "no position" to null,
        "near and slow" to Fix(spot, 1f),
        "more than 1km away" to Fix(Coords(spot.latitude + 0.02, spot.longitude), 1f),
        "near and fast" to Fix(spot, 6f),
        "near, speed unknown" to Fix(spot, null),
    )

    private val policies: List<Pair<String, MotionPolicy>> =
        listOf("steps60" to StepsPolicy, "activity" to ActivityPolicy, "hybrid" to HybridPolicy)

    // ---- the real side ----

    private val events = mutableListOf<HistoryEvent>()
    private val history = EventHistory(EventSink { events += it })
    private val heldDir by lazy { File(dir, "held").also { it.mkdirs() } }
    private val heldJson = Json { encodeDefaults = true }

    /** Puts exactly these held alerts into the real store's file (pending.json), in one write. */
    private fun seed(list: List<PendingAlert>) =
        File(heldDir, "pending.json").writeText(heldJson.encodeToString(ListSerializer(PendingAlert.serializer()), list))

    /** What one recheck did: its decision per hold, why it dropped a hold, and what is still held. */
    private data class Seen(
        val rechecks: List<Pair<String?, String?>>,
        val drops: List<Pair<String?, String?>>,
        val left: List<PendingAlert>,
    )

    private suspend fun realRecheck(
        pending: PendingStore, alerts: AlertService, policy: MotionPolicy, fix: Fix?, now: Long, onScreen: () -> Boolean, m: MotionReading,
    ): Seen {
        events.clear()
        PendingRecheck(pending, alerts, history, onScreen = onScreen, policy = policy, variantId = "variant") { now }
            .check(fix, Trace(workerId = "worker"), motion = m, readAt = now)
        return Seen(
            rechecks = events.filter { it.type == "vehicle_recheck" }.map { it.trace.regionId to it.outcome },
            drops = events.filter { it.type == "vehicle_discarded" }.map { it.trace.regionId to it.outcome },
            left = pending.all(),
        )
    }

    /** Every time × reading × position × open app or not, for one policy. */
    private suspend fun table(name: String, policy: MotionPolicy) {
        val repo = Repository(File(dir, "data"))
        val notifier = FakeNotifier()
        val pending = PendingStore(heldDir)
        seed(holds)
        assertEquals(holds, pending.all()) // the store reads what `seed` writes
        val seen = mutableSetOf<String>()
        var cases = 0
        for ((timeName, now) in times) for ((readName, m) in readings(now)) for ((fixName, fix) in fixes) for (onScreen in listOf(false, true)) {
            val what = "$name: $timeName, $readName, $fixName, onScreen=$onScreen"
            seed(holds)
            val real = realRecheck(pending, AlertService(repo, notifier) { now }, policy, fix, now, { onScreen }, m)

            val pass = shadowRecheckPass(holds, policy, fix, now, onScreen, m)
            val shadow = Seen(
                rechecks = pass.verdicts.map { it.hold.regionId to it.decision.name.lowercase() },
                drops = pass.verdicts.filter { it.decision == PendingDecision.DROP }.map { it.hold.regionId to it.dropReason },
                left = applyPass(holds, pass),
            )
            assertEquals(real, shadow, what)

            // A verdict for every hold that was ready and for no other, in the order they are held.
            assertEquals(holds.filter { readyForRecheck(it, now) }, pass.verdicts.map { it.hold }, what)
            assertFalse(pass.fixAsked, what)
            for (v in pass.verdicts) {
                val kept = if (v.decision == PendingDecision.RECHECK) policy.afterRecheck(v.hold, now, m).copy(stepCheckAt = null) else null
                assertEquals(kept, v.kept, what)
                assertEquals(v.decision == PendingDecision.DROP, v.dropReason != null, what)
                seen += v.decision.name
                v.dropReason?.let { seen += it }
            }
            if (pass.verdicts.size < holds.size) seen += "left alone"
            cases++
        }
        // The table did reach every kind of end, so the comparisons above compared something.
        assertEquals(setOf("ALERT", "RECHECK", "DROP", SHADOW_EXPIRED, SHADOW_OUTSIDE, "left alone"), seen, name)
        assertEquals(times.size * readings(t).size * fixes.size * 2, cases)
        assertTrue(notifier.shown.isEmpty()) // nothing was stored to alert about
    }

    @Test fun `the step rules decide every shadow hold as the real recheck does`() =
        runTest(timeout = 10.minutes) { table("steps60", StepsPolicy) }

    @Test fun `the activity rules decide every shadow hold as the real recheck does`() =
        runTest(timeout = 10.minutes) { table("activity", ActivityPolicy) }

    @Test fun `the hybrid rules decide every shadow hold as the real recheck does`() =
        runTest(timeout = 10.minutes) { table("hybrid", HybridPolicy) }

    @Test fun `a hold folded in while the recheck was deciding stays, as the real store leaves it`() = runTest(timeout = 10.minutes) {
        val repo = Repository(File(dir, "data"))
        val pending = PendingStore(heldDir)
        val now = t + 50_000 // every hold is ready
        // Two entries that come in while the first hold is being decided: one of a group that is being rechecked, one new.
        val again = PendingAlert(
            "b|k1|9", "k1", spot.latitude, spot.longitude, since = now - 1_000, trace = trace("b|k1|9"),
            stepBase = 1040, stepAt = now - 1_000, stepCheckAt = now + 59_000,
        )
        val fresh = PendingAlert("p-new", "p-new", spot.latitude, spot.longitude, since = now - 1_000, trace = trace("p-new"))
        val arrived = mergePending(mergePending(holds, again), fresh)
        val folded = arrived.single { it.group == "k1" }
        assertFalse(folded in holds)

        for ((name, policy) in policies) for ((readName, m) in readings(now)) for ((fixName, fix) in fixes) {
            val what = "$name: $readName, $fixName"
            seed(holds)
            var came = false
            val real = realRecheck(pending, AlertService(repo, FakeNotifier()) { now }, policy, fix, now, {
                if (!came) {
                    came = true
                    seed(arrived)
                }
                false
            }, m)
            assertTrue(came, what)

            // The pass was decided on the holds as they were; it is applied to the holds as they are now.
            val pass = shadowRecheckPass(holds, policy, fix, now, false, m)
            assertEquals(holds, pass.verdicts.map { it.hold }, what)
            val left = applyPass(arrived, pass)
            assertEquals(real.left, left, what)
            assertTrue(folded in left, what)
            assertTrue(fresh in left, what)
        }
    }

    @Test fun `a position is asked for exactly when the real recheck asks for one`() {
        val sets = listOf(holds, holds - noWindow, listOf(firstCheckDue), listOf(checkedBefore), listOf(heldJustNow), emptyList())
        for ((name, policy) in policies) {
            val seen = mutableSetOf<Boolean>()
            for (set in sets) for ((timeName, now) in times) for ((readName, m) in readings(now)) {
                // geofence/RecheckWorker.kt, recheckHeld: `ready.any { variant.policy.needsPosition(it, readAt, motion) }`.
                val real = set.filter { readyForRecheck(it, now) }.any { policy.needsPosition(it, now, m) }
                assertEquals(real, shadowNeedsPosition(set, policy, now, m), "$name: ${set.map { it.regionId }}, $timeName, $readName")
                seen += real
            }
            assertEquals(setOf(true, false), seen, name)
        }
        // Nothing held, or nothing ready: no position, whatever was read.
        for ((name, policy) in policies) {
            assertFalse(shadowNeedsPosition(emptyList(), policy, t, MotionReading()), name)
            assertFalse(shadowNeedsPosition(listOf(heldJustNow), policy, t, MotionReading()), name)
        }
    }

    @Test fun `where the shadow says alert the real recheck posts, and the shadow itself posts nothing`() = runTest {
        val repo = Repository(dir)
        repo.upsertPlace(place(id = noWindow.regionId, name = "테스트 장소", latitude = spot.latitude, longitude = spot.longitude))
        val pending = PendingStore(dir)
        pending.add(noWindow)
        val notifier = FakeNotifier()
        val near = Fix(spot, 1f)

        val pass = shadowRecheckPass(listOf(noWindow), StepsPolicy, near, t, false, MotionReading())
        assertEquals(listOf(PendingDecision.ALERT), pass.verdicts.map { it.decision })
        assertTrue(applyPass(listOf(noWindow), pass).isEmpty())
        assertTrue(notifier.shown.isEmpty())
        assertEquals(listOf(noWindow), pending.all()) // the real hold is untouched by the shadow pass

        val real = realRecheck(pending, AlertService(repo, notifier) { t }, StepsPolicy, near, t, { false }, MotionReading())
        assertEquals(listOf<Pair<String?, String?>>(noWindow.regionId to "alert"), real.rechecks)
        assertEquals(1, notifier.shown.size)
        assertTrue(real.left.isEmpty())
    }
}

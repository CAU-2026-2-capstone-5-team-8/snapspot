package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.*
import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.notify.AlertService
import com.capstone.snapspot.notify.AlertServiceTest.FakeNotifier
import com.capstone.snapspot.notify.Notifier
import com.capstone.snapspot.notify.PostResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PendingRecheckTest {
    @TempDir lateinit var dir: File
    private val key = brandKey("스타벅스")
    private val heldId = "b|$key|42"
    private val fix = Fix(Coords(37.5, 127.0), 1f)
    private fun held() = PendingAlert(heldId, key, 37.5, 127.0, NOW - 1000,
        Trace(attemptId = "attempt", eventId = "event", regionId = heldId))

    @Test fun `simultaneous enters and real rechecks of same brand post only once`() = runTest {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c", expiresAt = "2026-12-31"))
        val pending = PendingStore(dir)
        pending.add(held())
        val notifier = FakeNotifier()
        val alerts = AlertService(repo, notifier) { NOW }
        val recheck = PendingRecheck(pending, alerts) { NOW }
        listOf(
            async { alerts.onBranchEnter("b|$key|43") },
            async { alerts.onBranchEnter("b|$key|44") },
            async { recheck.check(fix, Trace()) },
            async { recheck.check(fix, Trace()) },
        ).awaitAll()
        assertEquals(1, notifier.shown.size)
        assertTrue(pending.all().isEmpty())
        assertEquals(NOW, repo.coupons.value.single().lastNotifiedAt)
    }

    @Test fun `blocked and failed held posts settle without cooldown or repeat loop`() = runTest {
        for (result in listOf(PostResult.PERMISSION_BLOCKED, PostResult.CHANNEL_BLOCKED, PostResult.FAILED)) {
            val subdir = File(dir, result.name)
            val repo = Repository(subdir)
            repo.upsertCoupon(coupon(id = "c", expiresAt = "2026-12-31"))
            val pending = PendingStore(subdir)
            pending.add(held())
            var posts = 0
            val notifier = object : Notifier {
                override fun show(id: Int, title: String, body: String, deepLink: String): PostResult { posts++; return result }
            }
            val alerts = AlertService(repo, notifier) { NOW }
            val recheck = PendingRecheck(pending, alerts) { NOW }
            recheck.check(fix, Trace())
            recheck.check(fix, Trace())
            assertEquals(1, posts)
            assertTrue(pending.all().isEmpty())
            assertEquals(null, repo.coupons.value.single().lastNotifiedAt)
        }
    }

    @Test fun `on-screen holds wait and expired holds drop without posting`() = runTest {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c"))
        val pending = PendingStore(dir)
        pending.add(held())
        val notifier = FakeNotifier()
        val alerts = AlertService(repo, notifier) { NOW }
        val recheck = PendingRecheck(pending, alerts, onScreen = { true }) { NOW }
        recheck.check(fix, Trace())
        assertEquals(1, pending.all().size)
        val expired = PendingRecheck(pending, alerts) { NOW + PENDING_MAX_MS }
        expired.check(null, Trace())
        assertTrue(pending.all().isEmpty())
        assertTrue(notifier.shown.isEmpty())
    }

    // Steps: the hold started its step window 2 minutes ago at counter 1000.
    private fun heldWithSteps() = held().copy(stepBase = 1000, stepAt = NOW - 120_000)

    private suspend fun stepSetup(): Triple<PendingStore, FakeNotifier, PendingRecheck> {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c", expiresAt = "2026-12-31"))
        val pending = PendingStore(dir)
        pending.add(heldWithSteps())
        val notifier = FakeNotifier()
        val alerts = AlertService(repo, notifier) { NOW }
        return Triple(pending, notifier, PendingRecheck(pending, alerts) { NOW })
    }

    @Test fun `a hold whose steps say still sitting waits without a position and starts a new step window`() = runTest {
        val (pending, notifier, recheck) = stepSetup()
        recheck.check(null, Trace(), steps = 1005) // 5 steps in 2 minutes = 2.5 a minute
        assertTrue(notifier.shown.isEmpty())
        val still = pending.all().single()
        assertEquals(1005L, still.stepBase)
        assertEquals(NOW, still.stepAt)
        assertEquals(heldWithSteps().since, still.since)
    }

    @Test fun `walking steps and a slow fix near the place alert and settle the hold`() = runTest {
        val (pending, notifier, recheck) = stepSetup()
        recheck.check(fix, Trace(), steps = 1060) // 30 a minute
        assertEquals(1, notifier.shown.size)
        assertTrue(pending.all().isEmpty())
    }

    @Test fun `walking steps with a fix more than 1km away drop the hold without posting`() = runTest {
        val (pending, notifier, recheck) = stepSetup()
        recheck.check(Fix(Coords(37.52, 127.0), 1f), Trace(), steps = 1060)
        assertTrue(notifier.shown.isEmpty())
        assertTrue(pending.all().isEmpty())
    }

    @Test fun `walking steps on a fast fix wait, but clearly stepping steps are not a vehicle`() = runTest {
        val (pending, notifier, recheck) = stepSetup()
        val fast = Fix(Coords(37.5, 127.0), 6f)
        recheck.check(fast, Trace(), steps = 1060) // 30 a minute on a fast fix: still a shaking vehicle
        assertTrue(notifier.shown.isEmpty())
        assertEquals(1, pending.all().size)
        pending.replace(pending.all().single(), heldWithSteps())
        recheck.check(fast, Trace(), steps = 1000 + 2 * 120) // 120 a minute
        assertEquals(1, notifier.shown.size)
        assertTrue(pending.all().isEmpty())
    }

    @Test fun `no steps on a counter nobody kept on decide by position instead of waiting`() = runTest {
        val (pending, notifier, recheck) = stepSetup()
        // The counter still reads 1000, but it was only switched on now: "no steps" says nothing about the last two minutes.
        recheck.check(fix, Trace(), motion = MotionReading(steps = 1000, stepsSinceMs = NOW))
        assertEquals(1, notifier.shown.size)
        assertTrue(pending.all().isEmpty())
    }

    @Test fun `no steps on a counter kept on all along still mean sitting`() = runTest {
        val (pending, notifier, recheck) = stepSetup()
        recheck.check(fix, Trace(), motion = MotionReading(steps = 1000, stepsSinceMs = NOW - 121_000))
        assertTrue(notifier.shown.isEmpty())
        assertEquals(1, pending.all().size)
    }

    @Test fun `without a step reading the position decides alone, as before`() = runTest {
        val (pending, notifier, recheck) = stepSetup()
        recheck.check(fix, Trace()) // no steps: the stored window is ignored
        assertEquals(1, notifier.shown.size)
        assertTrue(pending.all().isEmpty())
    }

    @Test fun `a hold that never had a step window gets one when steps become readable`() = runTest {
        val repo = Repository(dir)
        repo.upsertCoupon(coupon(id = "c", expiresAt = "2026-12-31"))
        val pending = PendingStore(dir)
        pending.add(held())
        val alerts = AlertService(repo, FakeNotifier()) { NOW }
        val recheck = PendingRecheck(pending, alerts) { NOW }
        recheck.check(Fix(Coords(37.5, 127.0), 6f), Trace(), steps = 500) // fast fix, no window yet: stays held
        val still = pending.all().single()
        assertEquals(500L, still.stepBase)
        assertEquals(NOW, still.stepAt)
    }
}

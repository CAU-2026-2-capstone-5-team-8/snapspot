package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.*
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
}

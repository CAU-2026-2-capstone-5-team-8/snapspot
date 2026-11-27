package com.capstone.snapspot.notify

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.place
import com.capstone.snapspot.data.PendingStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.data.WindowBranch
import com.capstone.snapspot.data.WindowState
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.geofence.PendingRecheck
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Per-brand and per-branch coupon alert switch, through [AlertService]. */
class CouponMuteServiceTest {
    @TempDir
    lateinit var dir: File

    private val reasons = mutableListOf<String?>()
    private val history = EventHistory(EventSink { if (it.type == "notification_suppressed") reasons += it.outcome })
    private var mutedBrands: Set<String> = emptySet()
    private var mutedBranches: Set<String> = emptySet()

    private val star = brandKey("스타벅스")
    private val ediya = brandKey("이디야")
    private val s1 = "b|$star|1"
    private val s2 = "b|$star|2"
    private val e1 = "b|$ediya|1"

    private fun service(repo: Repository, notifier: Notifier) = AlertService(
        repo, notifier, bundleName = { "성수동" }, history = history,
        mutedBrandKeys = { mutedBrands }, mutedBranchIds = { mutedBranches },
    ) { NOW }

    private fun branch(name: String, brand: String, at: Pair<Double, Double>) = WindowBranch(name, brandKey(brand), at.first, at.second, false)

    private suspend fun window(repo: Repository, vararg branches: Pair<String, WindowBranch>) =
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), mapOf(*branches), 0))

    /** One Starbucks coupon "s", one Ediya coupon "e". */
    private suspend fun bothCoupons(repo: Repository) {
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.upsertCoupon(coupon(id = "e", brand = "이디야", expiresAt = "2026-12-31"))
    }

    private fun lastNotified(repo: Repository, id: String) = repo.coupons.value.single { it.id == id }.lastNotifiedAt

    // About 60 m apart; far is about 6 km away (outside the region radius).
    private val near1 = 37.5446 to 127.0565
    private val near2 = 37.5450 to 127.0570
    private val far = 37.60 to 127.0565

    @Test
    fun `entering a muted branch stays quiet, says branch_muted and keeps the cooldown unused`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        mutedBranches = setOf(s1)
        assertFalse(svc.onBranchEnter(s1))
        assertTrue(notifier.shown.isEmpty())
        assertEquals(listOf<String?>("branch_muted"), reasons)
        assertNull(lastNotified(repo, "s"))
    }

    @Test
    fun `a muted brand stays quiet at any of its branches`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        mutedBrands = setOf(star)
        assertFalse(svc.onBranchEnter(s1))
        assertFalse(svc.onBranchEnter(s2))
        assertTrue(notifier.shown.isEmpty())
        assertEquals(listOf<String?>("branch_muted", "branch_muted"), reasons)
        assertNull(lastNotified(repo, "s"))
    }

    @Test
    fun `unmuting a branch lets the alert go out, because the muted attempt used no cooldown`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        mutedBranches = setOf(s1)
        assertFalse(svc.onBranchEnter(s1))
        mutedBranches = emptySet()
        assertTrue(svc.onBranchEnter(s1))
        assertEquals(1, notifier.shown.size)
        assertEquals(NOW, lastNotified(repo, "s"))
    }

    @Test
    fun `unmuting a brand lets the alert go out`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        mutedBrands = setOf(star)
        assertFalse(svc.onBranchEnter(s1))
        mutedBrands = emptySet()
        assertTrue(svc.onBranchEnter(s1))
        assertEquals(NOW, lastNotified(repo, "s"))
    }

    @Test
    fun `a preview of a muted branch or brand still goes out`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        mutedBranches = setOf(s1)
        assertTrue(svc.onBranchEnter(s1, force = true))
        mutedBranches = emptySet()
        mutedBrands = setOf(star)
        assertTrue(svc.onBranchEnter(s2, force = true))
        assertEquals(2, notifier.shown.size)
        assertTrue(reasons.isEmpty())
    }

    @Test
    fun `muting one branch does not block another branch of the same brand`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        window(repo, s1 to branch("스타벅스 성수점", "스타벅스", near1), s2 to branch("스타벅스 뚝섬점", "스타벅스", near2))
        mutedBranches = setOf(s1)
        assertTrue(svc.onBranchEnter(s2))
        assertEquals(1, notifier.shown.size)
        assertTrue(reasons.isEmpty())
        assertEquals(NOW, lastNotified(repo, "s"))
    }

    @Test
    fun `another brand is not affected by a muted brand`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        mutedBrands = setOf(star)
        assertTrue(svc.onBranchEnter(e1))
        assertEquals("snapspot://coupon/e", notifier.shown.single().third)
        assertTrue(reasons.isEmpty())
    }

    @Test
    fun `a muted brand's coupon is left out of the digest when another brand's branch is entered, and not stamped`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        window(repo, s1 to branch("스타벅스 성수점", "스타벅스", near1), e1 to branch("이디야 성수점", "이디야", near2))
        mutedBrands = setOf(star)
        assertTrue(svc.onBranchEnter(e1))
        val shown = notifier.shown.single()
        assertFalse(shown.first.contains("기프티콘 2장"))
        assertEquals("snapspot://coupon/e", shown.third)
        assertNull(lastNotified(repo, "s"))
        assertEquals(NOW, lastNotified(repo, "e"))
    }

    @Test
    fun `the same setup without the mute makes a two-coupon digest and stamps both`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        window(repo, s1 to branch("스타벅스 성수점", "스타벅스", near1), e1 to branch("이디야 성수점", "이디야", near2))
        assertTrue(svc.onBranchEnter(e1))
        assertTrue(notifier.shown.single().first.contains("기프티콘 2장"))
        assertEquals(NOW, lastNotified(repo, "s"))
        assertEquals(NOW, lastNotified(repo, "e"))
    }

    @Test
    fun `a muted brand's coupon is left out of the digest when a saved place is entered, and not stamped`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        repo.upsertPlace(place(id = "near", name = "어니언 성수", latitude = 37.5446, longitude = 127.0560))
        window(repo, s1 to branch("스타벅스 성수점", "스타벅스", near1), e1 to branch("이디야 성수점", "이디야", near2))
        mutedBrands = setOf(star)
        assertTrue(svc.onPlaceEnter("near"))
        val title = notifier.shown.single().first
        assertTrue(title.contains("기프티콘 1장"))
        assertFalse(title.contains("기프티콘 2장"))
        assertNull(lastNotified(repo, "s"))
        assertEquals(NOW, lastNotified(repo, "e"))
    }

    @Test
    fun `entering a saved place with nothing muted includes both brands' coupons`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        repo.upsertPlace(place(id = "near", name = "어니언 성수", latitude = 37.5446, longitude = 127.0560))
        window(repo, s1 to branch("스타벅스 성수점", "스타벅스", near1), e1 to branch("이디야 성수점", "이디야", near2))
        assertTrue(svc.onPlaceEnter("near"))
        assertTrue(notifier.shown.single().first.contains("기프티콘 2장"))
        assertEquals(NOW, lastNotified(repo, "s"))
    }

    @Test
    fun `a brand whose only near branch is muted stays out of a digest`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        // Starbucks: muted branch 1 near, unmuted branch 2 far away (outside the region radius).
        window(repo,
            s1 to branch("스타벅스 성수점", "스타벅스", near1),
            s2 to branch("스타벅스 먼점", "스타벅스", far),
            e1 to branch("이디야 성수점", "이디야", near2))
        mutedBranches = setOf(s1)
        assertTrue(svc.onBranchEnter(e1))
        assertFalse(notifier.shown.single().first.contains("기프티콘 2장"))
        assertNull(lastNotified(repo, "s"))
    }

    @Test
    fun `a brand with a muted branch and an unmuted branch both near still joins the digest`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        window(repo,
            s1 to branch("스타벅스 성수점", "스타벅스", near1),
            s2 to branch("스타벅스 뚝섬점", "스타벅스", near1.first + 0.0005 to near1.second),
            e1 to branch("이디야 성수점", "이디야", near2))
        mutedBranches = setOf(s1)
        assertTrue(svc.onBranchEnter(e1))
        assertTrue(notifier.shown.single().first.contains("기프티콘 2장"))
        assertEquals(NOW, lastNotified(repo, "s"))
    }

    @Test
    fun `a muted branch is left out of the digest of a saved place entry`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        bothCoupons(repo)
        repo.upsertPlace(place(id = "near", name = "어니언 성수", latitude = 37.5446, longitude = 127.0560))
        window(repo, s1 to branch("스타벅스 성수점", "스타벅스", near1), e1 to branch("이디야 성수점", "이디야", near2))
        mutedBranches = setOf(s1)
        assertTrue(svc.onPlaceEnter("near"))
        assertTrue(notifier.shown.single().first.contains("기프티콘 1장"))
        assertNull(lastNotified(repo, "s"))
        assertEquals(NOW, lastNotified(repo, "e"))
    }

    @Test
    fun `a held alert of a muted branch is dropped by the recheck, nothing posted and no cooldown used`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertCoupon(coupon(id = "s", brand = "스타벅스", expiresAt = "2026-12-31"))
        val pending = PendingStore(dir)
        pending.add(PendingAlert(s1, star, 37.5, 127.0, NOW - 1000, Trace(attemptId = "attempt", eventId = "event", regionId = s1)))
        mutedBranches = setOf(s1)
        PendingRecheck(pending, svc) { NOW }.check(Fix(Coords(37.5, 127.0), 1f), Trace())
        assertTrue(notifier.shown.isEmpty())
        assertTrue(pending.all().isEmpty())
        assertNull(lastNotified(repo, "s"))
        assertEquals(listOf<String?>("branch_muted"), reasons)
    }
}

package com.capstone.snapspot.notify

import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.place
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.data.WindowBranch
import com.capstone.snapspot.data.WindowState
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Per-place alert switch: a muted place stays quiet and out of bundles and digests, through [AlertService]. */
class PlaceMuteServiceTest {
    @TempDir
    lateinit var dir: File

    private val reasons = mutableListOf<String?>()
    private val history = EventHistory(EventSink { if (it.type == "notification_suppressed") reasons += it.outcome })
    private var muted: Set<String> = emptySet()

    private fun service(repo: Repository, notifier: Notifier) =
        AlertService(repo, notifier, bundleName = { "성수동" }, history = history, mutedPlaceIds = { muted }) { NOW }

    /** Three places within walking distance of each other: a bundle. */
    private suspend fun seongsuBundle(repo: Repository) {
        repo.upsertPlace(place(id = "a", name = "어니언 성수", latitude = 37.5446, longitude = 127.0560))
        repo.upsertPlace(place(id = "b", name = "로우키", latitude = 37.5450, longitude = 127.0565))
        repo.upsertPlace(place(id = "c", name = "무비랜드", latitude = 37.5455, longitude = 127.0570))
    }

    @Test
    fun `entering a muted place stays quiet, says place_muted and keeps the cooldown unused`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(place(id = "p"))
        muted = setOf("p")
        assertFalse(svc.onPlaceEnter("p"))
        assertTrue(notifier.shown.isEmpty())
        assertEquals(listOf<String?>("place_muted"), reasons)
        assertNull(repo.places.value.single().lastNotifiedAt)
    }

    @Test
    fun `a place that is not muted still alerts while another one is muted`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(place(id = "p"))
        muted = setOf("other")
        assertTrue(svc.onPlaceEnter("p"))
        assertEquals(1, notifier.shown.size)
        assertTrue(reasons.isEmpty())
    }

    @Test
    fun `a preview of a muted place still goes out`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(place(id = "p"))
        muted = setOf("p")
        assertTrue(svc.onPlaceEnter("p", force = true))
        assertEquals("snapspot://place/p", notifier.shown.single().third)
        assertTrue(reasons.isEmpty())
    }

    @Test
    fun `unmuting lets the alert go out, because the muted attempt used no cooldown`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(place(id = "p"))
        muted = setOf("p")
        assertFalse(svc.onPlaceEnter("p"))
        muted = emptySet()
        assertTrue(svc.onPlaceEnter("p"))
        assertEquals(1, notifier.shown.size)
        assertEquals(NOW, repo.places.value.single().lastNotifiedAt)
    }

    @Test
    fun `the switch is read at every decision`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        repo.upsertPlace(place(id = "p"))
        muted = setOf("p")
        assertFalse(svc.onPlaceEnter("p"))
        assertFalse(svc.onPlaceEnter("p"))
        assertEquals(listOf<String?>("place_muted", "place_muted"), reasons)
    }

    @Test
    fun `a bundle with one muted place is no longer a bundle, the rest go out as a region digest`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        muted = setOf("c")
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals("snapspot://place/a", notifier.shown.single().third)
        assertFalse(notifier.shown.single().first.contains("가 볼 곳"))
    }

    @Test
    fun `a muted place is not stamped when its neighborhood alerts, and of the rest only the entered one is`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        repo.upsertPlace(place(id = "d", name = "서울숲", latitude = 37.5458, longitude = 127.0573))
        muted = setOf("d")
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals("snapspot://bundle/a", notifier.shown.single().third)
        assertEquals("📍 성수동에 가 볼 곳이 3곳 있어요", notifier.shown.single().first)
        assertNull(repo.places.value.single { it.id == "d" }.lastNotifiedAt)
        // b and c keep their own alert for when the user walks past them (core/WalkAlerts.kt).
        assertEquals(NOW, repo.places.value.single { it.id == "a" }.lastNotifiedAt)
        assertTrue(repo.places.value.filter { it.id in setOf("b", "c") }.all { it.lastNotifiedAt == null })
    }

    @Test
    fun `entering a muted place of a bundle sends nothing and stamps none of its neighbours`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        muted = setOf("a")
        assertFalse(svc.onPlaceEnter("a"))
        assertTrue(notifier.shown.isEmpty())
        assertEquals(listOf<String?>("place_muted"), reasons)
        assertTrue(repo.places.value.all { it.lastNotifiedAt == null })
    }

    @Test
    fun `with a neighbour muted the other two are no bundle but go out as one region digest, the muted one is untouched`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        muted = setOf("c")
        assertTrue(svc.onPlaceEnter("b"))
        // Two saved places within 1 km are one region digest (existing rule), linked to the entered place.
        assertEquals("snapspot://place/b", notifier.shown.single().third)
        assertFalse(notifier.shown.single().first.contains("가 볼 곳"))
        assertNull(repo.places.value.single { it.id == "c" }.lastNotifiedAt)
        assertEquals(NOW, repo.places.value.single { it.id == "a" }.lastNotifiedAt)
        assertEquals(NOW, repo.places.value.single { it.id == "b" }.lastNotifiedAt)
    }

    @Test
    fun `an unmuted bundle still bundles`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        muted = setOf("not-a-place")
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals("snapspot://bundle/a", notifier.shown.single().third)
    }

    private suspend fun branchWithSavedPlace(repo: Repository, region: String) {
        repo.upsertCoupon(coupon(id = "c", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.upsertPlace(place(id = "near", name = "어니언 성수", latitude = 37.5446, longitude = 127.0565))
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), mapOf(region to WindowBranch("스타벅스 성수점", brandKey("스타벅스"), 37.5446, 127.0565, false)), 0))
    }

    @Test
    fun `a digest lists a saved place nearby that is not muted`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val region = "b|${brandKey("스타벅스")}|1"
        branchWithSavedPlace(repo, region)
        assertTrue(svc.onBranchEnter(region))
        assertTrue(notifier.shown.single().first.contains("저장한 곳 1곳"))
    }

    @Test
    fun `a digest never lists a muted place, the branch gets its plain coupon alert instead`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val region = "b|${brandKey("스타벅스")}|1"
        branchWithSavedPlace(repo, region)
        muted = setOf("near")
        assertTrue(svc.onBranchEnter(region))
        val shown = notifier.shown.single()
        assertEquals("🎟️ 스타벅스 성수점 근처예요", shown.first)
        assertEquals("snapspot://coupon/c", shown.third)
        assertNull(repo.places.value.single().lastNotifiedAt)
    }

    @Test
    fun `a branch alert is not held back by a muted place`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val region = "b|${brandKey("스타벅스")}|1"
        branchWithSavedPlace(repo, region)
        muted = setOf("near")
        assertTrue(svc.onBranchEnter(region))
        assertTrue(reasons.isEmpty())
    }
}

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
        AlertService(repo, notifier, history = history, mutedPlaceIds = { muted }) { NOW }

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
    fun `a muted neighbour does not change the alert of the place entered`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        muted = setOf("c")
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals(Triple("📍 저장해 둔 카페 근처예요", "어니언 성수", "snapspot://place/a"), notifier.shown.single())
        assertNull(repo.places.value.single { it.id == "c" }.lastNotifiedAt)
    }

    @Test
    fun `entering a place stamps only that place, never a muted one next door`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        repo.upsertPlace(place(id = "d", name = "서울숲", latitude = 37.5452, longitude = 127.0567))
        muted = setOf("d")
        assertTrue(svc.onPlaceEnter("b"))
        assertEquals(NOW, repo.places.value.single { it.id == "b" }.lastNotifiedAt)
        assertTrue(repo.places.value.filter { it.id != "b" }.all { it.lastNotifiedAt == null })
    }

    @Test
    fun `entering a muted place sends nothing and stamps none of its neighbours`() = runTest {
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
    fun `with a neighbour muted the others still get their own alerts, the muted one stays quiet`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        muted = setOf("c")
        assertTrue(svc.onPlaceEnter("b"))
        assertTrue(svc.onPlaceEnter("a"))
        assertFalse(svc.onPlaceEnter("c"))
        assertEquals(listOf("snapspot://place/b", "snapspot://place/a"), notifier.shown.map { it.third })
        assertNull(repo.places.value.single { it.id == "c" }.lastNotifiedAt)
    }

    @Test
    fun `a muted place next door is left out of the alert and not stamped`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        // 10 m from 어니언 성수: at its spot.
        repo.upsertPlace(place(id = "d", name = "옆 가게", latitude = 37.5446 + 10 / 111_320.0, longitude = 127.0560))
        muted = setOf("d")
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals(Triple("📍 저장해 둔 카페 근처예요", "어니언 성수", "snapspot://place/a"), notifier.shown.single())
        assertNull(repo.places.value.single { it.id == "d" }.lastNotifiedAt)
        muted = emptySet()
        assertTrue(svc.onPlaceEnter("d", force = true))
        assertEquals("📍 저장해 둔 곳 2곳 근처예요", notifier.shown.last().first) // the preview shows both, a's cooldown or not
    }

    @Test
    fun `with nothing muted a place still gets its own alert`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        seongsuBundle(repo)
        muted = setOf("not-a-place")
        assertTrue(svc.onPlaceEnter("a"))
        assertEquals("snapspot://place/a", notifier.shown.single().third)
    }

    private suspend fun branchWithSavedPlace(repo: Repository, region: String) {
        repo.upsertCoupon(coupon(id = "c", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.upsertPlace(place(id = "near", name = "어니언 성수", latitude = 37.5446, longitude = 127.0565))
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), mapOf(region to WindowBranch("스타벅스 성수점", brandKey("스타벅스"), 37.5446, 127.0565, false)), 0))
    }

    @Test
    fun `a gifticon alert leaves a saved place nearby to its own alert, muted or not`() = runTest {
        val repo = Repository(dir)
        val notifier = AlertServiceTest.FakeNotifier()
        val svc = service(repo, notifier)
        val region = "b|${brandKey("스타벅스")}|1"
        branchWithSavedPlace(repo, region)
        assertTrue(svc.onBranchEnter(region))
        assertEquals("🎟️ 스타벅스 성수점 근처예요", notifier.shown.single().first)
        assertNull(repo.places.value.single().lastNotifiedAt)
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

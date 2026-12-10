package com.capstone.snapspot.location

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.TrackSession
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.place
import com.capstone.snapspot.core.trackTargets
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.data.WindowBranch
import com.capstone.snapspot.data.WindowState
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.HistoryEvent
import com.capstone.snapspot.notify.AlertService
import com.capstone.snapspot.notify.AlertServiceTest
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** One walk through [WalkTrack]: positions every 5 seconds, 100 steps a minute, with the real [AlertService]. */
class WalkTrackTest {
    @TempDir
    lateinit var dir: File

    private val sec = 1_000L
    private var now = NOW
    private var pausedUntil: Long? = null
    private val events = mutableListOf<HistoryEvent>()
    private val history = EventHistory(EventSink { events += it })
    private val notifier = AlertServiceTest.FakeNotifier()

    private fun at(m: Double) = Coords(37.5447 + m / 111_320.0, 127.0582)
    private suspend fun shop(repo: Repository, id: String, m: Double, lastNotifiedAt: Long? = null) =
        repo.upsertPlace(place(id = id, name = id, latitude = at(m).latitude, longitude = at(m).longitude, lastNotifiedAt = lastNotifiedAt))

    private fun service(repo: Repository) = AlertService(repo, notifier, history = history, pausedUntil = { pausedUntil }) { now }

    /** Walks north from `fromM` for `seconds`, feeding the tracker; `speed` and `stepsPerMin` as given. `fixSpeed`: what the fix says of it. */
    private suspend fun walk(
        track: WalkTrack, repo: Repository, fromM: Double, seconds: Int, speed: Float = 1.4f, stepsPerMin: Int = 100,
        fixSpeed: Float? = speed,
    ) {
        val start = now
        val branches = repo.window.value?.branches.orEmpty().mapValues { Coords(it.value.latitude, it.value.longitude) }
        for (t in 0..seconds step 5) {
            now = start + t * sec
            val fix = Fix(at(fromM + speed * t), fixSpeed, timeMs = now, accuracyM = 10f)
            track.onFix(fix, 1000 + (now - NOW) / sec * stepsPerMin / 60, NOW - 60 * sec, trackTargets(repo.places.value, branches, repo.coupons.value, now), now)
        }
        now += 5 * sec
    }

    private fun types(type: String) = events.filter { it.type == type }

    @Test
    fun `walking past two shops alerts each once, at its own boundary`() = runTest {
        val repo = Repository(dir)
        shop(repo, "first", 300.0)
        shop(repo, "second", 800.0)
        val track = WalkTrack(TrackSession(now, manual = true), service(repo), history)
        walk(track, repo, fromM = 0.0, seconds = 600)
        assertEquals(listOf("snapspot://place/first", "snapspot://place/second"), notifier.shown.map { it.third })
        assertEquals(listOf("first", "second"), types("track_enter").map { it.trace.regionId })
        // Each alert went out with the position that crossed the boundary: 100 m and 600 m into the walk.
        val sent = types("notification_request").map { (it.timeMs to it.trace.regionId) }
        assertEquals(listOf("first", "second"), sent.map { it.second })
        assertEquals(types("track_enter").map { it.trace.location?.timeMs }, types("notification_request").map { it.trace.location?.timeMs })
    }

    @Test
    fun `with the app open the alert goes out at once`() = runTest {
        val repo = Repository(dir)
        shop(repo, "shop", 60.0)
        val track = WalkTrack(TrackSession(now, manual = true), service(repo), history)
        // The same walk as the resting case below: there it waits, here it goes out on the way.
        walk(track, repo, fromM = 0.0, seconds = 60)
        assertEquals("snapspot://place/shop", notifier.shown.single().third)
    }

    @Test
    fun `while alerts rest the alert waits, and goes out at the next position after they resume`() = runTest {
        val repo = Repository(dir)
        shop(repo, "shop", 60.0)
        val track = WalkTrack(TrackSession(now, manual = true), service(repo), history)
        pausedUntil = now + 3_600_000
        walk(track, repo, fromM = 0.0, seconds = 60)
        assertTrue(notifier.shown.isEmpty())
        assertTrue(types("notification_suppressed").isEmpty()) // asking leaves no line each time
        pausedUntil = null
        walk(track, repo, fromM = 90.0, seconds = 5)
        assertEquals(1, notifier.shown.size)
    }

    @Test
    fun `alerts resting between the question and the alert leave the shop open for the next position`() = runTest {
        val repo = Repository(dir)
        shop(repo, "shop", 300.0)
        // The pause is asked about once per question and once per entry: off, then on for the first real entry.
        var asked = 0
        val alerts = AlertService(repo, notifier, history = history, pausedUntil = { if (asked++ == 1) now + 60_000 else null }) { now }
        val track = WalkTrack(TrackSession(now, manual = true), alerts, history)
        walk(track, repo, fromM = 0.0, seconds = 120)
        assertEquals(listOf("paused"), types("notification_suppressed").map { it.outcome })
        assertEquals("snapspot://place/shop", notifier.shown.single().third)
        assertTrue(types("track_skip").isEmpty())
    }

    @Test
    fun `a shop alerted earlier today is skipped with one line, not asked about at every position`() = runTest {
        val repo = Repository(dir)
        shop(repo, "shop", 60.0, lastNotifiedAt = NOW - 60 * 60 * sec)
        val track = WalkTrack(TrackSession(now, manual = true), service(repo), history)
        walk(track, repo, fromM = 0.0, seconds = 90)
        assertTrue(notifier.shown.isEmpty())
        assertEquals(listOf("place_ended_or_cooldown"), types("track_skip").map { it.outcome })
    }

    @Test
    fun `riding past sends nothing and says so once`() = runTest {
        val repo = Repository(dir)
        shop(repo, "shop", 300.0)
        val track = WalkTrack(TrackSession(now, manual = true), service(repo), history)
        walk(track, repo, fromM = 0.0, seconds = 90, speed = 7f, stepsPerMin = 0)
        assertTrue(notifier.shown.isEmpty())
        assertEquals(listOf("vehicle"), types("track_skip").map { it.outcome })
    }

    @Test
    fun `with the user's switch on, the same ride sends the alert once and skips nothing`() = runTest {
        val repo = Repository(dir)
        shop(repo, "shop", 300.0)
        val track = WalkTrack(TrackSession(now, manual = true) { true }, service(repo), history)
        walk(track, repo, fromM = 0.0, seconds = 90, speed = 7f, stepsPerMin = 0)
        assertEquals("snapspot://place/shop", notifier.shown.single().third)
        assertTrue(types("track_skip").isEmpty())
        // The record still says it was a ride.
        assertEquals("vehicle", types("track_enter").single().outcome)
    }

    @Test
    fun `a bus whose positions carry no speed sends nothing either, though its shaking counts as steps`() = runTest {
        val repo = Repository(dir)
        shop(repo, "shop", 300.0)
        val track = WalkTrack(TrackSession(now, manual = true), service(repo), history)
        walk(track, repo, fromM = 0.0, seconds = 90, speed = 7f, stepsPerMin = 40, fixSpeed = null)
        assertTrue(notifier.shown.isEmpty())
        val skip = types("track_skip").single()
        assertEquals("vehicle", skip.outcome)
        // Without a speed the first minute waits for GPS; then the record says what decided: 40 "steps" a minute, and
        // 6.7 m/s by the distance covered.
        assertEquals("track=vehicle;spm=40;moved=6.7", skip.trace.motion)
    }

    @Test
    fun `a registered branch on the way gets its gifticon alert`() = runTest {
        val repo = Repository(dir)
        val region = "b|${brandKey("스타벅스")}|7"
        repo.upsertCoupon(coupon(id = "c", brand = "스타벅스", expiresAt = "2026-12-31"))
        repo.saveWindow(WindowState(NOW, null, 90, emptyMap(), mapOf(region to WindowBranch("스타벅스 성수점", brandKey("스타벅스"), at(300.0).latitude, at(300.0).longitude, false)), 0))
        val track = WalkTrack(TrackSession(now, manual = true), service(repo), history)
        walk(track, repo, fromM = 0.0, seconds = 120)
        assertEquals("snapspot://coupon/c", notifier.shown.single().third)
    }
}

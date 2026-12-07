package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt

class NeighborhoodContentTest {
    // Seongsu: three places in a line going north, about 111m apart.
    private val a = listOf(
        place("a1", "어니언", latitude = 37.5447, longitude = 127.0582),
        place("a2", "대림창고", latitude = 37.5457, longitude = 127.0582),
        place("a3", "블루보틀", latitude = 37.5467, longitude = 127.0582),
    )

    // Hongdae, about 12km away: four places, so it comes first when the position is unknown.
    private val b = listOf(
        place("b1", "홍대 1", latitude = 37.5560, longitude = 126.9230),
        place("b2", "홍대 2", latitude = 37.5565, longitude = 126.9230),
        place("b3", "홍대 3", latitude = 37.5570, longitude = 126.9230),
        place("b4", "홍대 4", latitude = 37.5575, longitude = 126.9230),
    )
    private val places = a + b
    private val south = Coords(37.5440, 127.0582)
    private val north = Coords(37.5474, 127.0582)
    private val fresh = NOW - 60_000

    private fun at(p: com.capstone.snapspot.core.model.Place) = Coords(p.latitude, p.longitude)

    private fun content(
        here: Coords?, fixAt: Long? = fresh, coupons: List<com.capstone.snapspot.core.model.Coupon> = emptyList(),
        branches: List<KnownBranch> = emptyList(), suggestions: List<Suggestion> = emptyList(),
        regionName: (Coords) -> String? = { null },
    ) = neighborhoodContent(places, coupons, branches, suggestions, here, fixAt, NOW, regionName)

    private fun suggestion(id: String, category: String, lat: Double, lng: Double, meters: Double) =
        Suggestion(id, "가게 $id", category, "음식점 > $category", "", lat, lng, null, meters)

    @Test
    fun `no position, or one older than the stale limit, is stale and drops the parts that need it`() {
        val starbucks = KnownBranch("스타벅스 성수점", brandKey("스타벅스"), Coords(37.5450, 127.0582))
        for (c in listOf(
            content(null, branches = listOf(starbucks), coupons = listOf(coupon())),
            content(south, fixAt = null, branches = listOf(starbucks), coupons = listOf(coupon())),
            content(south, fixAt = NOW - AROUND_STALE_MS - 1, branches = listOf(starbucks), coupons = listOf(coupon()), regionName = { "성수동" }),
        )) {
            assertTrue(c.stale)
            assertNull(c.nearBranch)
            assertNull(c.region)
            // The course needs no position: the biggest bundle.
            assertEquals("b1", c.course?.bundleId)
        }
        val ok = content(south, fixAt = NOW - AROUND_STALE_MS, regionName = { "성수동" })
        assertEquals(false, ok.stale)
        assertEquals("성수동", ok.region)
    }

    @Test
    fun `a fresh position picks the nearest bundle and walks it from the user`() {
        val c = content(south).course!!
        assertEquals("a1", c.bundleId)
        assertEquals(3, c.placeCount)
        assertEquals(a.map(::at), c.stops)
        assertEquals(a.map { it.name }, c.stopNames) // the names follow the same walking order
        val meters = distanceMeters(south, at(a[0])) + distanceMeters(at(a[0]), at(a[2]))
        assertEquals(walkMinutes(meters), c.walkMinutes)

        assertEquals(a.reversed().map(::at), content(north).course!!.stops)
    }

    @Test
    fun `the title is the region's route, else the place nearest the bundle's center`() {
        assertEquals("성수동 동선", content(south, regionName = { "성수동" }).course?.title)
        assertEquals("대림창고 근처 동선", content(south).course?.title)
    }

    @Test
    fun `gifticons count when their brand has a branch near a stop`() {
        val branches = listOf(
            KnownBranch("스타벅스 성수점", brandKey("스타벅스"), Coords(37.5480, 127.0600)),
            KnownBranch("투썸 강남점", brandKey("투썸플레이스"), Coords(37.4980, 127.0276)),
        )
        val coupons = listOf(
            coupon("s1"), coupon("s2", benefit = "라떼"), coupon("s3", usedAt = 1),
            coupon("t1", brand = "투썸플레이스"),
        )
        assertEquals(2, content(south, coupons = coupons, branches = branches).course?.gifticonCount)
        assertEquals(0, content(south, branches = branches).course?.gifticonCount)
    }

    @Test
    fun `the near branch is the nearest one with an active gifticon, with the soonest-expiring one`() {
        val twosome = KnownBranch("투썸 성수점", brandKey("투썸플레이스"), Coords(37.5441, 127.0582))
        val starbucks = KnownBranch("스타벅스 성수점", brandKey("스타벅스"), Coords(37.5465, 127.0582))
        val farStarbucks = KnownBranch("스타벅스 뚝섬점", brandKey("스타벅스"), Coords(37.5500, 127.0582))
        val coupons = listOf(
            coupon("late", expiresAt = "2026-10-20"), coupon("soon", benefit = "라떼", expiresAt = "2026-10-12"),
            coupon("t", brand = "투썸플레이스", usedAt = 1),
        )
        val n = content(south, coupons = coupons, branches = listOf(farStarbucks, twosome, starbucks)).nearBranch
        assertNotNull(n)
        assertEquals("soon", n!!.couponId)
        assertEquals("스타벅스", n.brand)
        assertEquals("라떼", n.benefit)
        assertEquals("D-2", n.dDay)
        assertTrue(n.urgent)
        assertEquals("스타벅스 성수점", n.branchName)
        assertEquals(distanceMeters(south, starbucks.at).roundToInt(), n.meters)

        assertNull(content(south, coupons = listOf(coupon(usedAt = 1)), branches = listOf(starbucks)).nearBranch)
    }

    @Test
    fun `suggestions are the nearest three, with distances only from a fresh position`() {
        val list = listOf(
            suggestion("far", "카페", 37.5500, 127.0582, 10.0),
            suggestion("near", "음식점", 37.5441, 127.0582, 300.0),
            suggestion("mid", "디저트카페", 37.5460, 127.0582, 200.0),
            suggestion("next", "베이커리", 37.5470, 127.0582, 100.0),
        )
        val c = content(south, suggestions = list).suggestions
        assertEquals(listOf("near", "mid", "next"), c.map { it.kakaoId })
        assertEquals(distanceMeters(south, Coords(37.5441, 127.0582)).roundToInt(), c[0].meters)
        assertEquals("저장한 음식점과 비슷해요", c[0].reason)
        assertEquals("저장한 디저트카페와 비슷해요", c[1].reason)

        val stale = content(null, suggestions = list).suggestions
        assertEquals(listOf("far", "next", "mid"), stale.map { it.kakaoId })
        assertTrue(stale.all { it.meters == null })
    }

    @Test
    fun `the reason line reads right after any word`() {
        assertEquals("저장한 곳과 비슷해요", suggestionReason(" "))
        assertEquals("카페와", withAnd("카페"))
        assertEquals("술집과", withAnd("술집"))
    }

    @Test
    fun `a suggestion saved since it was cached leaves the widget, by Kakao id or by name and place`() {
        val kept = suggestion("k1", "카페", 37.5450, 127.0590, 80.0)
        val byId = suggestion("k2", "카페", 37.5452, 127.0590, 90.0)
        val byName = suggestion("k3", "와인바", 37.5455, 127.0590, 100.0)
        val saved = places + place("s1", "다른 이름", kakaoId = "k2", latitude = 37.5452, longitude = 127.0590) +
            place("s2", "가게 k3", latitude = 37.5455, longitude = 127.0590)
        val c = neighborhoodContent(saved, emptyList(), emptyList(), listOf(kept, byId, byName), south, fresh, NOW)
        assertEquals(listOf("k1"), c.suggestions.map { it.kakaoId })
        // Nothing saved: the cached list is shown as it is.
        assertEquals(listOf("k1", "k2", "k3"), content(south, suggestions = listOf(kept, byId, byName)).suggestions.map { it.kakaoId })
    }
}

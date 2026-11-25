package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZoneOffset

class MealsTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private fun at(hour: Int, minute: Int = 0) = (hour * 60 + minute) * 60_000L

    /** A place `meters` north of the user, who stands at (0, 0). */
    private fun spot(id: String, category: String, meters: Double) =
        place(id = id, name = id, category = category, latitude = Math.toDegrees(meters / 6_371_000.0), longitude = 0.0)

    private val here = Coords(0.0, 0.0)
    private val diner = spot("diner", "식당", 0.0)
    private val gallery = spot("gallery", "전시", 250.0)
    private val cafe = spot("cafe", "카페", 600.0)
    private val street = listOf(diner, gallery, cafe)

    @Test
    fun `a restaurant is a meal, a cafe or a bar is not`() {
        assertTrue(isMeal("식당"))
        assertTrue(isMeal("한식"))
        assertFalse(isMeal("카페"))
        assertFalse(isMeal("술집"))
        assertFalse(isMeal("호프,요리주점"))
        assertFalse(isMeal("전시"))
        assertFalse(isMeal(""))
    }

    @Test
    fun `a place found by name is a meal when Kakao files it as one`() {
        assertEquals(emptyList<String>(), KAKAO_MEALS.filterNot { isMeal(shortCategory(it)) })
        val others = KAKAO_BARS + KAKAO_CAFES + KAKAO_SNACKS + KAKAO_NOT_FOOD
        assertEquals(emptyList<String>(), others.filter { isMeal(shortCategory(it)) })
        // 간식, 술집 and 카페 are Kakao's second level; everything else under 음식점 is a meal, brand or not.
        val chains = KAKAO_BRANDS.keys.groupBy { isMeal(shortCategory(it)) }
        assertEquals(emptyList<String>(), chains.getValue(true).filter { categoryLevels(it)[1] in setOf("간식", "술집", "카페") })
        assertEquals(setOf("간식", "술집", "카페"), chains.getValue(false).map { categoryLevels(it)[1] }.toSet())
    }

    @Test
    fun `a brand saved before this is a meal when it names its dish`() {
        for (brand in listOf("한솥도시락", "명륜진사갈비", "교촌치킨", "도미노피자", "버거킹", "신전떡볶이")) assertTrue(isMeal(brand), brand)
        // No list of brands is kept: these are saved as 패스트푸드 and 샌드위치 now.
        for (brand in listOf("맥도날드", "써브웨이", "스타벅스")) assertFalse(isMeal(brand), brand)
    }

    @Test
    fun `meal times include both ends`() {
        assertNull(mealWindowAt(at(11, 29), utc))
        assertEquals("점심", mealWindowAt(at(11, 30), utc)?.name)
        assertEquals("점심", mealWindowAt(at(13, 30), utc)?.name)
        assertNull(mealWindowAt(at(13, 31), utc))
        assertEquals("저녁", mealWindowAt(at(18), utc)?.name)
        assertNull(mealWindowAt(at(21), utc))
    }

    @Test
    fun `a meal time reads as its hours`() {
        assertEquals("11:30~13:30", mealWindow("점심")?.hours)
        assertEquals("17:30~19:30", mealWindow("저녁")?.hours)
        assertNull(mealWindow("야식"))
    }

    @Test
    fun `meal times are read on the user's clock`() {
        // 03:00 UTC is noon in Seoul.
        assertEquals("점심", mealWindowAt(at(3), ZoneId.of("Asia/Seoul"))?.name)
        assertNull(mealWindowAt(at(3), utc))
    }

    @Test
    fun `leaving at 11 the restaurant next door waits for lunch`() {
        // Shortest: diner at 11:00, too early. Gallery first puts the diner at about 12:10.
        assertEquals(listOf("diner", "gallery", "cafe"), recommendRouteOrder(street, here))
        val timed = recommendTimedOrder(street, here, at(11), utc)
        assertEquals(listOf("gallery", "diner", "cafe"), timed.order)
        assertEquals(listOf(MealFit("diner", "점심")), timed.fits)
        assertTrue(timed.moved)
    }

    @Test
    fun `a restaurant found by name waits for lunch too`() {
        for (path in listOf("음식점 > 한식 > 감자탕", "음식점 > 한식 > 죽", "음식점 > 패스트푸드 > 맥도날드")) {
            val found = spot("diner", shortCategory(path), 0.0)
            val timed = recommendTimedOrder(listOf(found, gallery, cafe), here, at(11), utc)
            assertEquals(listOf("gallery", "diner", "cafe"), timed.order, path)
            assertEquals(listOf(MealFit("diner", "점심")), timed.movedFits, path)
        }
        // A snack shop is passed on the way.
        val snack = spot("diner", shortCategory("음식점 > 간식 > 토스트 > 이삭토스트"), 0.0)
        assertFalse(recommendTimedOrder(listOf(snack, gallery, cafe), here, at(11), utc).moved)
    }

    @Test
    fun `leaving at noon the shortest order already has lunch`() {
        val timed = recommendTimedOrder(street, here, at(12), utc)
        assertEquals(listOf("diner", "gallery", "cafe"), timed.order)
        assertEquals(listOf(MealFit("diner", "점심")), timed.fits)
        assertFalse(timed.moved)
    }

    @Test
    fun `when no order reaches a meal time the shortest one stays`() {
        // 14:00: lunch is over and a three-stop course ends long before dinner.
        val timed = recommendTimedOrder(street, here, at(14), utc)
        assertEquals(listOf("diner", "gallery", "cafe"), timed.order)
        assertEquals(emptyList<MealFit>(), timed.fits)
        assertFalse(timed.moved)
    }

    @Test
    fun `a course without a restaurant is left alone`() {
        val places = listOf(gallery, cafe, spot("shop", "쇼핑", 100.0))
        val timed = recommendTimedOrder(places, here, at(11), utc)
        assertEquals(recommendRouteOrder(places, here), timed.order)
        assertFalse(timed.moved)
    }

    @Test
    fun `lunch is not worth a long detour`() {
        // Every order that leaves the diner for later walks 900m back to it.
        val places = listOf(diner, spot("gallery", "전시", 900.0), spot("cafe", "카페", 910.0))
        val timed = recommendTimedOrder(places, here, at(11), utc)
        assertEquals(listOf("diner", "gallery", "cafe"), timed.order)
        assertFalse(timed.moved)
    }

    @Test
    fun `two restaurants at lunch count as one meal`() {
        val places = street + spot("noodles", "한식", 300.0)
        val timed = recommendTimedOrder(places, here, at(12), utc)
        assertEquals(listOf("점심"), timed.fits.map { it.meal })
        assertFalse(timed.moved)
    }

    @Test
    fun `only the restaurant that was moved is the reason for the detour`() {
        // Leaving at noon the diner next door is lunch in any case. The grill reaches dinner only
        // when everything else comes before it, which is not the shortest order.
        val grill = spot("grill", "한식", 100.0)
        val places = listOf(diner, grill, spot("g1", "전시", 200.0), spot("g2", "전시", 300.0), spot("g3", "전시", 400.0),
            spot("c1", "카페", 500.0), spot("g4", "전시", 600.0))
        assertEquals(listOf("diner", "grill"), recommendRouteOrder(places, here).take(2))
        val timed = recommendTimedOrder(places, here, at(12), utc)
        assertEquals(listOf(MealFit("diner", "점심"), MealFit("grill", "저녁")), timed.fits)
        assertEquals(listOf(MealFit("grill", "저녁")), timed.movedFits)
        assertEquals("grill", timed.order.last())
    }

    @Test
    fun `an order that changes nothing has no reason to give`() {
        assertEquals(emptyList<MealFit>(), recommendTimedOrder(street, here, at(12), utc).movedFits)
        assertEquals(emptyList<MealFit>(), recommendTimedOrder(street, here, at(14), utc).movedFits)
    }

    @Test
    fun `a long course of restaurants is searched without trying every pair`() {
        // 40 restaurants in a row: every pair of moves would be 40^4 orders.
        val places = (0 until 40).map { spot("r%02d".format(it), "식당", 50.0 * it) }
        val timed = recommendTimedOrder(places, here, at(11), utc)
        assertEquals(places.map { it.id }.toSet(), timed.order.toSet())
        assertTrue(timed.fits.isNotEmpty())
    }

    @Test
    fun `without a position the course starts at its first place`() {
        val timed = recommendTimedOrder(street, null, at(11), utc)
        assertEquals(setOf("diner", "gallery", "cafe"), timed.order.toSet())
        assertEquals(listOf(MealFit("diner", "점심")), timed.fits)
    }

    @Test
    fun `a long course moves only its restaurant`() {
        val shops = (1..7).map { spot("shop$it", "쇼핑", 100.0 * it) }
        val places = listOf(diner) + shops
        assertTrue(places.size > MEAL_EXACT_MAX)
        val base = recommendRouteOrder(places, here)
        assertEquals("diner", base.first())
        val timed = recommendTimedOrder(places, here, at(11), utc)
        // One 30-minute shop first is enough to reach 11:30; the other shops keep their order.
        assertEquals(base - "diner", timed.order - "diner")
        assertEquals(listOf(MealFit("diner", "점심")), timed.fits)
        assertTrue(timed.moved)
    }
}

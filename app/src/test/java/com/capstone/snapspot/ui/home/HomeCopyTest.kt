package com.capstone.snapspot.ui.home

import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.coupon
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.core.place
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HomeCopyTest {
    @Test
    fun `copula follows the last syllable`() {
        assertEquals("성수동이에요", copula("성수동"))
        assertEquals("을지로3가예요", copula("을지로3가"))
        assertEquals("성수예요", copula("성수"))
        assertEquals("명동1이에요", copula("명동1"))
        assertEquals("강남2예요", copula("강남2"))
        assertEquals("", copula(""))
    }

    @Test
    fun `places nearby are counted and the count is highlighted`() {
        val h = homeHeadline("성수동", near = 2, saved = 5, alertsOn = true)
        assertEquals("지금 성수동이에요", h.kicker)
        assertEquals("2곳", h.count)
        assertEquals("근처에 가 볼 곳이 2곳 있어요", h.text)
    }

    @Test
    fun `nothing nearby just counts the saved places`() {
        val h = homeHeadline(null, near = 0, saved = 5, alertsOn = true)
        assertNull(h.kicker)
        assertNull(h.count)
        assertEquals("저장한 곳 5곳", h.text)
    }

    @Test
    fun `alerts off is said in the headline`() {
        assertEquals("저장한 곳 5곳, 알림은 꺼져 있어요", homeHeadline(null, near = 0, saved = 5, alertsOn = false).text)
    }

    @Test
    fun `no saved places invites the first screenshot`() {
        assertEquals("가 보고 싶은 곳을 저장해 보세요", homeHeadline("성수동", near = 0, saved = 0, alertsOn = true).text)
    }

    @Test
    fun `near means inside the radius of a place that has not ended`() {
        val inside = place(id = "in")
        val far = place(id = "far", latitude = 37.5547)
        val ended = place(id = "ended", endDate = "2026-10-09")
        val here = Coords(37.5447, 127.0582)
        assertEquals(setOf("in"), nearPlaces(listOf(inside, far, ended), here, NOW))
        assertEquals(emptySet<String>(), nearPlaces(listOf(inside), null, NOW))
    }

    @Test
    fun `place meta joins category, end date and note`() {
        assertEquals("카페 · 10월 31일까지 · 창가 자리", placeMeta(place(endDate = "2026-10-31", note = "창가 자리"), ended = false))
        assertEquals("팝업 · 운영 종료", placeMeta(place(category = "팝업", endDate = "2026-10-09"), ended = true))
        assertEquals("카페", placeMeta(place(), ended = false))
    }

    @Test
    fun `coupon meta prefers the nearest branch`() {
        val c = coupon(benefit = "아메리카노 1+1")
        assertEquals("아메리카노 1+1 · 성수역점 ${formatDistance(320.0)}", couponMeta(CouponItem(c, active = true, urgent = false, nearest = "성수역점" to 320.0)))
        // The branch's name loses the brand the row already shows.
        val mega = coupon(brand = "메가MGC커피", benefit = "(ICE)메가리카노")
        assertEquals("(ICE)메가리카노 · 성수일로점 ${formatDistance(202.0)}", couponMeta(CouponItem(mega, active = true, urgent = false, nearest = "메가MGC커피 성수일로점" to 202.0)))
        assertEquals("사용한 기프티콘이에요", couponMeta(CouponItem(coupon(usedAt = 1L), active = false, urgent = false, nearest = null)))
        assertEquals("기간이 지났어요", couponMeta(CouponItem(c, active = false, urgent = false, nearest = null)))
        assertEquals("아메리카노 1+1 · 12월 31일까지", couponMeta(CouponItem(coupon(benefit = "아메리카노 1+1", expiresAt = "2026-12-31"), active = true, urgent = false, nearest = null)))
    }

    @Test
    fun `bundle titles read as a course unless already a near-name`() {
        assertEquals("성수동 코스", bundleTitle("성수동"))
        assertEquals("어니언 성수 근처", bundleTitle("어니언 성수 근처"))
    }

    @Test
    fun `list header counts the rows above the first place`() {
        assertEquals(2, listHeader(alertsOn = true, bundles = false))
        assertEquals(3, listHeader(alertsOn = true, bundles = true))
        assertEquals(4, listHeader(alertsOn = false, bundles = true))
    }

    @Test
    fun `the place alert switch has its Korean label, chip and hint`() {
        assertEquals("이 장소 알림 받기", PLACE_ALERT_SWITCH)
        assertEquals("알림 꺼짐", PLACE_ALERT_OFF_CHIP)
        assertEquals("이 장소에서는 알림이 오지 않아요", PLACE_ALERT_OFF_HINT)
    }

    @Test
    fun `the hint under the switch shows only while alerts are off`() {
        assertEquals(PLACE_ALERT_OFF_HINT, placeAlertHint(muted = true))
        assertNull(placeAlertHint(muted = false))
    }

    @Test
    fun `the coupon hint says brand off before branch off, and is empty when nothing is muted`() {
        assertEquals(COUPON_ALERT_BRAND_OFF_HINT, couponAlertHint(brandMuted = true, branchMuted = false))
        assertEquals(COUPON_ALERT_BRAND_OFF_HINT, couponAlertHint(brandMuted = true, branchMuted = true))
        assertEquals(COUPON_ALERT_BRANCH_OFF_HINT, couponAlertHint(brandMuted = false, branchMuted = true))
        assertNull(couponAlertHint(brandMuted = false, branchMuted = false))
    }

    @Test
    fun `a branch is off when its brand is off or it was turned off itself`() {
        val id = "b|k|1"
        assertEquals(true, branchAlertsOn(brandMuted = false, regionId = id, mutedBranchIds = emptySet()))
        assertEquals(false, branchAlertsOn(brandMuted = true, regionId = id, mutedBranchIds = emptySet()))
        assertEquals(false, branchAlertsOn(brandMuted = false, regionId = id, mutedBranchIds = setOf(id)))
        assertEquals(true, branchAlertsOn(brandMuted = false, regionId = id, mutedBranchIds = setOf("b|k|2")))
    }

    @Test
    fun `the brand and branch switch labels carry the name`() {
        assertEquals("스타벅스 알림 받기", couponAlertSwitch("스타벅스"))
        assertEquals("강남점 알림 받기", branchAlertLabel("강남점"))
    }

    @Test
    fun `the map chip says when alerts are resting, unless they cannot come at all`() {
        assertEquals("알림 6곳 ›", watchChipText(on = true, registered = true, watching = 6, pause = AlertMode.ON))
        assertEquals("등록 확인 필요 ›", watchChipText(on = true, registered = false, watching = 0, pause = AlertMode.ON))
        assertEquals("알림 쉬는 중 ›", watchChipText(on = true, registered = true, watching = 6, pause = AlertMode.PAUSED))
        assertEquals("알림 꺼 둠 ›", watchChipText(on = true, registered = false, watching = 0, pause = AlertMode.OFF))
        assertEquals("알림 꺼짐 ›", watchChipText(on = false, registered = true, watching = 6, pause = AlertMode.OFF))
    }

    @Test
    fun `a course with gifticon branches counts them apart from its places`() {
        assertEquals("가 볼 곳 4곳", courseStopsText(places = 4, gifticons = 0))
        assertEquals("장소 4곳 · 기프티콘 4곳", courseStopsText(places = 4, gifticons = 4))
    }

    @Test
    fun `a suggestion's card joins its category and address on one line`() {
        fun s(category: String, address: String) = Suggestion("1", "스탠드업플리즈", category, "", address, 0.0, 0.0, null, 0.0)
        assertEquals("카페 · 서울 성동구 연무장3길 14", suggestionPlaceLine(s("카페", "서울 성동구 연무장3길 14")))
        assertEquals("카페", suggestionPlaceLine(s("카페", "")))
        assertEquals("장소 · 서울 성동구 연무장3길 14", suggestionPlaceLine(s("", "서울 성동구 연무장3길 14")))
    }

    @Test
    fun `a branch drops its brand on the brand's own screen`() {
        assertEquals("성수역점", branchShortName("메가MGC커피 성수역점", "메가MGC커피"))
        assertEquals("스타벅스", branchShortName("스타벅스", "스타벅스"))
        assertEquals("메가MGC커피 성수역점", branchShortName("메가MGC커피 성수역점", "메가커피"))
    }

    @Test
    fun `ended places go last and are not counted, like used gifticons`() {
        val here = Coords(37.5447, 127.0582)
        val endedNear = place("ended", latitude = 37.5447, longitude = 127.0582, endDate = "2020-01-01")
        val mid = place("mid", latitude = 37.5457, longitude = 127.0582)
        val far = place("far", latitude = 37.5500, longitude = 127.0582)
        val list = listOf(far, endedNear, mid)
        assertEquals(listOf("mid", "far", "ended"), homePlaceOrder(list, here, NOW).map { it.id })
        // No position: saved order, ended still last.
        assertEquals(listOf("far", "mid", "ended"), homePlaceOrder(list, null, NOW).map { it.id })
        assertEquals(2, openPlaceCount(list, NOW))
        assertEquals(0, openPlaceCount(emptyList(), NOW))
    }
}

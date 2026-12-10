package com.capstone.snapspot.ui.settings

import android.content.Context
import com.capstone.snapspot.location.WalkTrackingService
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.ALERT_RESET_AT
import com.capstone.snapspot.core.AlertRest
import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.DeviceCheck
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.MutedItem
import com.capstone.snapspot.core.MutedKind
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.STAY_BAR_DEFAULT
import com.capstone.snapspot.core.STAY_CAFE_DEFAULT
import com.capstone.snapspot.core.STAY_COUPON_MIN
import com.capstone.snapspot.core.STAY_DEFAULT_MIN
import com.capstone.snapspot.core.STAY_MEAL_DEFAULT
import com.capstone.snapspot.core.STAY_SET_STEP
import com.capstone.snapspot.core.STAY_SHOW_DEFAULT
import com.capstone.snapspot.core.STAY_SIGHT_DEFAULT
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.deviceChecks
import com.capstone.snapspot.core.alertRest
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.mutedItems
import com.capstone.snapspot.data.Settings
import com.capstone.snapspot.diagnostics.Trace
import com.capstone.snapspot.location.readDeviceState
import com.capstone.snapspot.notify.MorningWorker
import com.capstone.snapspot.ui.widget.setAlertPause
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The user's settings for the screens: the first-run explanation and the settings screen share it. */
class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as SnapSpotApp).container
    private val store = c.settings
    val settings: StateFlow<Settings> = store.state

    /** Places, brands and branches whose alerts are off. */
    val muted: StateFlow<List<MutedItem>> = combine(store.state, c.repo.places, c.repo.coupons, c.repo.window) { s, places, coupons, win ->
        mutedItems(
            places, coupons, s.mutedPlaceIds, s.mutedBrandKeys, s.mutedBranchIds,
            s.mutedBranchNames, win?.branches.orEmpty().mapValues { it.value.name },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Every stored "별로예요" tap; the screen shows the ones that still count ([shownDislikes]). */
    val dislikes: StateFlow<List<TasteDislike>> = c.tasteDislikes.state

    private val _device = MutableStateFlow<List<DeviceCheck>>(emptyList())
    val device: StateFlow<List<DeviceCheck>> = _device.asStateFlow()

    /** Permissions and phone settings change outside the app: read again whenever the screen comes back. */
    fun refreshDevice() {
        _device.value = deviceChecks(readDeviceState(getApplication()))
    }

    /** When the running walk tracking ends by itself (ms), or null while it is off. */
    val walkModeUntil: StateFlow<Long?> = c.walkTrackingUntil

    private val _walkModeRefused = MutableStateFlow(false)
    /** The last try to switch walk mode on did not work (no precise location, or Android did not allow it). */
    val walkModeRefused: StateFlow<Boolean> = _walkModeRefused.asStateFlow()

    /** Walk mode: a position every few seconds while it is on (location/WalkTrackingService.kt). */
    fun setWalkMode(on: Boolean) {
        val ctx: Context = getApplication()
        if (on) _walkModeRefused.value = !WalkTrackingService.start(ctx, c.history, manual = true)
        else WalkTrackingService.stop(ctx)
    }

    /** Rests alerts until [until] (null = on again); the widgets show it too. */
    fun setPause(until: Long?) {
        viewModelScope.launch { setAlertPause(getApplication(), until) }
    }

    fun unmute(item: MutedItem) {
        viewModelScope.launch {
            when (item.kind) {
                MutedKind.PLACE -> store.setPlaceMuted(item.id, false)
                MutedKind.BRAND -> store.setBrandMuted(item.id, false)
                MutedKind.BRANCH -> store.setBranchMuted(item.id, false)
            }
        }
    }

    fun removeDislike(kakaoId: String) {
        viewModelScope.launch { c.tasteDislikes.remove(kakaoId) }
    }

    fun clearDislikes() {
        viewModelScope.launch { c.tasteDislikes.clear() }
    }

    /*
     * One stepper tap each. The step is added to the stored value inside the store's lock, not to the value on
     * screen: the screen hears of a change only after the file is written, so two quick taps on "3" would both
     * save 4. The store keeps each value in its range.
     */
    fun stepDailyCap(delta: Int) {
        viewModelScope.launch { store.update { it.copy(dailyCap = it.dailyCap + delta) } }
    }

    fun stepGapHours(delta: Int) {
        viewModelScope.launch { store.update { it.copy(gapHours = it.gapHours + delta) } }
    }

    fun stepRegionHours(delta: Int) {
        viewModelScope.launch { store.update { it.copy(regionHours = it.regionHours + delta) } }
    }

    /** One stepper tap on a stay: [delta] steps of ten minutes, added in the store's lock like the limits above. */
    fun stepStay(kind: StayKind, delta: Int) {
        viewModelScope.launch { store.update { kind.add(it, delta * STAY_SET_STEP) } }
    }

    /** Every stay back to the defaults, in one write. */
    fun resetStays() {
        viewModelScope.launch {
            store.update {
                it.copy(
                    stayBarMin = STAY_BAR_DEFAULT, stayMealMin = STAY_MEAL_DEFAULT, stayCafeMin = STAY_CAFE_DEFAULT, stayShowMin = STAY_SHOW_DEFAULT,
                    staySightMin = STAY_SIGHT_DEFAULT, stayCouponMin = STAY_COUPON_MIN, stayOtherMin = STAY_DEFAULT_MIN,
                )
            }
        }
    }

    /** All three gifticon alert limits back to the defaults, in one write. */
    fun resetLimits() {
        viewModelScope.launch {
            store.update { it.copy(dailyCap = DAILY_ALERT_CAP, gapHours = GAP_HOURS_DEFAULT, regionHours = REGION_HOURS_DEFAULT) }
        }
    }

    /** Turning it off takes the planned one away; turning it on plans the next morning's. */
    fun setMorningAlert(on: Boolean) {
        viewModelScope.launch {
            store.setMorningAlert(on)
            if (on) MorningWorker.schedule(getApplication()) else MorningWorker.cancel(getApplication())
        }
    }

    fun setShowAlertRadius(on: Boolean) {
        viewModelScope.launch { store.setShowAlertRadius(on) }
    }

    fun setAlertWhileRiding(on: Boolean) {
        viewModelScope.launch { store.setAlertWhileRiding(on) }
    }

    /** For the 관리자 section: which places and brands were alerted, and when. */
    val places: StateFlow<List<Place>> = c.repo.places
    val coupons: StateFlow<List<Coupon>> = c.repo.coupons

    private val _resetDone = MutableStateFlow<AlertRest?>(null)
    /** What rested just before the last reset, or null when none was made since the screen opened. */
    val resetDone: StateFlow<AlertRest?> = _resetDone.asStateFlow()

    /**
     * 관리자 > 알림 기록 초기화 (debug builds only): every saved place and brand can alert again, and the daily cap, the
     * gap and the region limit count from zero. Held alerts go too. A running walk mode is stopped, since its session
     * keeps what it has alerted; the next entry into a radius starts a fresh one.
     */
    fun resetAlerts() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val before = alertRest(c.repo.places.value, c.repo.coupons.value, now)
            WalkTrackingService.stop(getApplication())
            val placeIds = c.repo.places.value.filter { it.lastNotifiedAt != null }.map { it.id }.toSet()
            if (placeIds.isNotEmpty()) c.repo.markPlacesNotified(placeIds, ALERT_RESET_AT)
            val couponIds = c.repo.coupons.value.filter { it.lastNotifiedAt != null }.map { it.id }
            if (couponIds.isNotEmpty()) c.repo.updateCoupons(couponIds) { it.copy(lastNotifiedAt = null) }
            c.alertLog.clear()
            c.pending.clear()
            c.history.record("alert_reset", Trace(reason = "admin"), "cleared", regionIds = placeIds.toList())
            _resetDone.value = before
        }
    }

    /** The first-run explanation is done: keep the chosen hours and do not show it again. */
    fun finishIntro(hours: Int) {
        viewModelScope.launch { store.update { it.copy(regionHours = hours, introSeen = true) } }
    }
}

/** Every kind of stop whose stay the user sets, in the order the settings show them. */
enum class StayKind(val label: String, val meta: String) {
    MEAL(STAY_MEAL_LABEL, STAY_MEAL_META),
    CAFE(STAY_CAFE_LABEL, STAY_CAFE_META),
    BAR(STAY_BAR_LABEL, STAY_BAR_META),
    SHOW(STAY_SHOW_LABEL, STAY_SHOW_META),
    SIGHT(STAY_SIGHT_LABEL, STAY_SIGHT_META),
    COUPON(STAY_COUPON_LABEL, STAY_COUPON_META),
    OTHER(STAY_OTHER_LABEL, STAY_OTHER_META);

    fun of(s: Settings): Int = when (this) {
        MEAL -> s.stayMealMin
        CAFE -> s.stayCafeMin
        BAR -> s.stayBarMin
        SHOW -> s.stayShowMin
        SIGHT -> s.staySightMin
        COUPON -> s.stayCouponMin
        OTHER -> s.stayOtherMin
    }

    fun add(s: Settings, minutes: Int): Settings = when (this) {
        MEAL -> s.copy(stayMealMin = s.stayMealMin + minutes)
        CAFE -> s.copy(stayCafeMin = s.stayCafeMin + minutes)
        BAR -> s.copy(stayBarMin = s.stayBarMin + minutes)
        SHOW -> s.copy(stayShowMin = s.stayShowMin + minutes)
        SIGHT -> s.copy(staySightMin = s.staySightMin + minutes)
        COUPON -> s.copy(stayCouponMin = s.stayCouponMin + minutes)
        OTHER -> s.copy(stayOtherMin = s.stayOtherMin + minutes)
    }
}

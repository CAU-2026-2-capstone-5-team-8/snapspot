package com.capstone.snapspot.ui.settings

import android.content.Context
import com.capstone.snapspot.location.WalkTrackingService
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.DeviceCheck
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.MutedItem
import com.capstone.snapspot.core.MutedKind
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.deviceChecks
import com.capstone.snapspot.core.mutedItems
import com.capstone.snapspot.data.Settings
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

    fun setRegionHours(hours: Int) {
        viewModelScope.launch { store.setRegionHours(hours) }
    }

    fun resetRegionHours() = setRegionHours(REGION_HOURS_DEFAULT)

    fun setDailyCap(cap: Int) {
        viewModelScope.launch { store.setDailyCap(cap) }
    }

    fun resetDailyCap() = setDailyCap(DAILY_ALERT_CAP)

    fun setGapHours(hours: Int) {
        viewModelScope.launch { store.setGapHours(hours) }
    }

    fun resetGapHours() = setGapHours(GAP_HOURS_DEFAULT)

    /** Turning it off takes the planned one away; turning it on plans the next morning's. */
    fun setMorningAlert(on: Boolean) {
        viewModelScope.launch {
            store.setMorningAlert(on)
            if (on) MorningWorker.schedule(getApplication()) else MorningWorker.cancel(getApplication())
        }
    }

    /** The first-run explanation is done: keep the chosen hours and do not show it again. */
    fun finishIntro(hours: Int) {
        viewModelScope.launch { store.update { it.copy(regionHours = hours, introSeen = true) } }
    }
}

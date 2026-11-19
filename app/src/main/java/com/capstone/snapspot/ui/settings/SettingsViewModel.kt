package com.capstone.snapspot.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.data.Settings
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The user's settings for the screens: the first-run explanation and the settings screen share it. */
class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val store = (app as SnapSpotApp).container.settings
    val settings: StateFlow<Settings> = store.state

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

    /** The first-run explanation is done: keep the chosen hours and do not show it again. */
    fun finishIntro(hours: Int) {
        viewModelScope.launch { store.update { it.copy(regionHours = hours, introSeen = true) } }
    }
}

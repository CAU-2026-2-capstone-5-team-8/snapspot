package com.capstone.snapspot.data

import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.STAY_BAR_DEFAULT
import com.capstone.snapspot.core.STAY_CAFE_DEFAULT
import com.capstone.snapspot.core.STAY_COUPON_MIN
import com.capstone.snapspot.core.STAY_DEFAULT_MIN
import com.capstone.snapspot.core.STAY_MEAL_DEFAULT
import com.capstone.snapspot.core.STAY_SHOW_DEFAULT
import com.capstone.snapspot.core.STAY_SIGHT_DEFAULT
import com.capstone.snapspot.core.StayTimes
import com.capstone.snapspot.core.clampStay
import com.capstone.snapspot.core.clampDailyCap
import com.capstone.snapspot.core.clampGapHours
import com.capstone.snapspot.core.clampRegionHours
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File

/**
 * What the user chose in the app. `regionHours`: how long the same region stays quiet after an alert
 * (docs/feedback/피드백-수정사항-점검.md, 알림 한도). `introSeen`: the first-run explanation was shown.
 * `alertsPausedUntil`: alerts are paused until then (core/AlertPause.kt); null = on, [com.capstone.snapspot.core.ALERTS_OFF] = off.
 * `mutedPlaceIds`: places whose alerts are switched off one by one (core/PlaceMute.kt).
 */
@Serializable
data class Settings(
    val regionHours: Int = REGION_HOURS_DEFAULT,
    val introSeen: Boolean = false,
    val alertsPausedUntil: Long? = null,
    /** The map's "tap again to open the gifticon" hint was shown once. */
    val spreadHintSeen: Boolean = false,
    /** At most this many alerts per kind in 24 hours (core/AlertLimits.kt). */
    val dailyCap: Int = DAILY_ALERT_CAP,
    /** Least hours between two alerts of one kind. */
    val gapHours: Int = GAP_HOURS_DEFAULT,
    /** Ids of places whose alerts the user switched off (core/PlaceMute.kt). Old files without it read as empty. */
    val mutedPlaceIds: Set<String> = emptySet(),
    /** Brand keys (brandKey(brand)) whose coupon alerts the user switched off (core/CouponMute.kt). Old files without it read as empty. */
    val mutedBrandKeys: Set<String> = emptySet(),
    /** Geofence region ids ("b|<brandKey>|<kakaoId>") of single branches the user switched off (core/CouponMute.kt). Old files without it read as empty. */
    val mutedBranchIds: Set<String> = emptySet(),
    /** Names of the branches in [mutedBranchIds], for the settings screen; ones switched off before this was kept have none. */
    val mutedBranchNames: Map<String, String> = emptyMap(),
    /** One alert a morning about what ends soon (core/MorningAlert.kt). */
    val morningAlert: Boolean = true,
    /** Draw each saved place's alert radius on the home map. Off by default: the circles crowd the map. */
    val showAlertRadius: Boolean = false,
    /**
     * The user's choice to be alerted inside a radius however they move: in a car, on a bus or a bicycle. Off by
     * default. Only stored and shown on the settings screen so far: the walk tracker (core/Tracking.kt) does not read
     * it yet, so alerts are decided as before whichever way it is set. Old files without it read as off.
     */
    val alertWhileRiding: Boolean = false,
    /** Minutes a course stop of each kind is taken to last (core/Schedule.kt StayTimes). Old files without them read as the defaults. */
    val stayBarMin: Int = STAY_BAR_DEFAULT,
    val stayMealMin: Int = STAY_MEAL_DEFAULT,
    val stayCafeMin: Int = STAY_CAFE_DEFAULT,
    val stayShowMin: Int = STAY_SHOW_DEFAULT,
    val staySightMin: Int = STAY_SIGHT_DEFAULT,
    val stayCouponMin: Int = STAY_COUPON_MIN,
    val stayOtherMin: Int = STAY_DEFAULT_MIN,
) {
    fun stayTimes(): StayTimes = StayTimes(bar = stayBarMin, meal = stayMealMin, cafe = stayCafeMin, show = stayShowMin, sight = staySightMin,
        coupon = stayCouponMin, other = stayOtherMin,
    )
}

/**
 * The user's settings (settings.json). Kept out of [Repository] on purpose: that file is the team's data
 * contract. Loaded once at start (a missing or unreadable file reads as the defaults) and published as a
 * [StateFlow], so the screens and the background alert decisions see a change at once.
 */
class SettingsStore(dir: File) {
    private val lock = Mutex()
    private val file = JsonFile(File(dir, "settings.json"), Settings.serializer())
    private val _state = MutableStateFlow(valid(file.readNow()))
    val state: StateFlow<Settings> = _state.asStateFlow()

    /** Out-of-range values are brought back into range, whatever wrote them. */
    private fun valid(s: Settings?): Settings = (s ?: Settings()).let {
        it.copy(
            regionHours = clampRegionHours(it.regionHours),
            dailyCap = clampDailyCap(it.dailyCap),
            gapHours = clampGapHours(it.gapHours),
            stayBarMin = clampStay(it.stayBarMin),
            stayMealMin = clampStay(it.stayMealMin),
            stayCafeMin = clampStay(it.stayCafeMin),
            stayShowMin = clampStay(it.stayShowMin),
            staySightMin = clampStay(it.staySightMin),
            stayCouponMin = clampStay(it.stayCouponMin),
            stayOtherMin = clampStay(it.stayOtherMin),
        )
    }

    suspend fun update(change: (Settings) -> Settings) = lock.withLock {
        val next = valid(change(_state.value))
        file.write(next)
        _state.value = next
    }

    suspend fun setRegionHours(hours: Int) = update { it.copy(regionHours = hours) }

    suspend fun setDailyCap(cap: Int) = update { it.copy(dailyCap = cap) }

    suspend fun setGapHours(hours: Int) = update { it.copy(gapHours = hours) }

    suspend fun setMorningAlert(on: Boolean) = update { it.copy(morningAlert = on) }

    suspend fun setShowAlertRadius(on: Boolean) = update { it.copy(showAlertRadius = on) }

    suspend fun setAlertWhileRiding(on: Boolean) = update { it.copy(alertWhileRiding = on) }

    suspend fun markIntroSeen() = update { it.copy(introSeen = true) }

    /** Pauses alerts until [until]; null turns them back on. */
    suspend fun setAlertsPausedUntil(until: Long?) = update { it.copy(alertsPausedUntil = until) }

    /** Switches alerts of one place off ([muted] true) or back on. */
    suspend fun setPlaceMuted(id: String, muted: Boolean) =
        update { it.copy(mutedPlaceIds = if (muted) it.mutedPlaceIds + id else it.mutedPlaceIds - id) }

    /** Switches coupon alerts of one brand off ([muted] true) or back on; [key] is brandKey(brand). */
    suspend fun setBrandMuted(key: String, muted: Boolean) =
        update { it.copy(mutedBrandKeys = if (muted) it.mutedBrandKeys + key else it.mutedBrandKeys - key) }

    /**
     * Switches coupon alerts of one branch off ([muted] true) or back on; [regionId] is its geofence region id.
     * [name] is kept while it is off, so the settings screen can name it after it has left the alert plan.
     */
    suspend fun setBranchMuted(regionId: String, muted: Boolean, name: String? = null) = update {
        if (!muted) it.copy(mutedBranchIds = it.mutedBranchIds - regionId, mutedBranchNames = it.mutedBranchNames - regionId)
        else it.copy(
            mutedBranchIds = it.mutedBranchIds + regionId,
            mutedBranchNames = if (name.isNullOrBlank()) it.mutedBranchNames else it.mutedBranchNames + (regionId to name),
        )
    }
}

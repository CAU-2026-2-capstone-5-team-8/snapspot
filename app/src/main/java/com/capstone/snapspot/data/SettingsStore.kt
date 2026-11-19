package com.capstone.snapspot.data

import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.clampDailyCap
import com.capstone.snapspot.core.clampGapHours
import com.capstone.snapspot.core.clampRegionHours
import com.capstone.snapspot.core.motion.MOTION_VARIANT_DEFAULT
import com.capstone.snapspot.core.motion.validVariantId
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
 */
@Serializable
data class Settings(
    val regionHours: Int = REGION_HOURS_DEFAULT,
    val introSeen: Boolean = false,
    /** Debug builds only: which way of telling walking from a vehicle runs (core/motion). Release builds ignore it. */
    val motionVariant: String = MOTION_VARIANT_DEFAULT,
    val alertsPausedUntil: Long? = null,
    /** The map's "tap again to open the gifticon" hint was shown once. */
    val spreadHintSeen: Boolean = false,
    /** At most this many alerts per kind in 24 hours (core/AlertLimits.kt). */
    val dailyCap: Int = DAILY_ALERT_CAP,
    /** Least hours between two alerts of one kind. */
    val gapHours: Int = GAP_HOURS_DEFAULT,
)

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
            motionVariant = validVariantId(it.motionVariant),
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

    suspend fun markIntroSeen() = update { it.copy(introSeen = true) }

    suspend fun setMotionVariant(id: String) = update { it.copy(motionVariant = id) }

    /** Pauses alerts until [until]; null turns them back on. */
    suspend fun setAlertsPausedUntil(until: Long?) = update { it.copy(alertsPausedUntil = until) }
}

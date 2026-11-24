/**
 * Telling walking from a vehicle: what the phone reports ([MotionReading]) and what the app does with it
 * ([MotionPolicy]). A "variant" is one source of readings plus one policy, picked by id; the debug build can
 * switch variants to compare them on a real phone. Plain Kotlin: every rule is tested on the JVM.
 * How to switch variants and how to remove one: docs/motion/활동-인식-버전-관리.md.
 */
package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision

/** What the user is doing, as the OS (or a debug button) says. */
enum class MotionState { WALKING, VEHICLE, STILL, UNKNOWN }

/** An OS reading older than this says little about *now*: it counts as unknown. Tuned by measuring. */
const val ACTIVITY_MAX_AGE_MS = 10 * 60_000L

/**
 * Everything a variant may have read when a geofence is entered or a held alert is rechecked. A field a variant
 * does not read stays null. `steps`: step counter since boot. `stepsSinceMs`: since when the phone has been counting
 * steps for the app without a break (the counter stands still while no app keeps it on, so a count only means
 * something from then on). `activity*`: the last state the OS reported, how long ago it was last confirmed, the
 * state before it, and how long ago it changed.
 */
data class MotionReading(
    val steps: Long? = null,
    val stepsSinceMs: Long? = null,
    val activity: MotionState? = null,
    val activityAgeMs: Long? = null,
    val previousActivity: MotionState? = null,
    val sinceChangeMs: Long? = null,
) {
    /** The OS state, or null when there is none, it is UNKNOWN, or it is older than [ACTIVITY_MAX_AGE_MS]. */
    fun freshActivity(): MotionState? =
        activity?.takeIf { it != MotionState.UNKNOWN && (activityAgeMs ?: Long.MAX_VALUE) <= ACTIVITY_MAX_AGE_MS }

    /** The state just before a fresh one, only while that change is recent. */
    fun recentPrevious(): MotionState? =
        previousActivity?.takeIf { (sinceChangeMs ?: Long.MAX_VALUE) <= ACTIVITY_MAX_AGE_MS }

    /**
     * One line for the diagnostic record: numbers and state names only. With `now`, a step count also says for how
     * long the counter had been kept on (`counting=61s`), which is what makes two counts comparable.
     */
    fun describe(now: Long? = null): String = buildList {
        steps?.let { add("steps=$it") }
        if (steps != null && stepsSinceMs != null && now != null) add("counting=${(now - stepsSinceMs).coerceAtLeast(0) / 1000}s")
        activity?.let { add("activity=${it.name.lowercase()}") }
        activityAgeMs?.let { add("age=${it / 1000}s") }
        previousActivity?.let { add("prev=${it.name.lowercase()}") }
        sinceChangeMs?.let { add("since=${it / 1000}s") }
    }.joinToString(";").ifEmpty { "none" }
}

/** Where readings come from. Android code lives behind this (location/motion). */
interface MotionSource {
    suspend fun read(): MotionReading
}

/** What to do on entering a geofence, with the reason that goes into the record when it is held. */
data class EntryDecision(val action: EntryAction, val reason: String? = null)

interface MotionPolicy {
    /**
     * `speed`: what the phone was moving at in that moment, from the GPS: the speed of the fix that came with the
     * entry as it is or, when that fix carried none, the first one the GPS gave within a few seconds, less the error
     * the GPS states for it (`core/GpsSpeed.kt`); null when there is no such speed.
     * `trailSpeed`: the average since the previous geofence event, which is not this moment's speed (someone who just
     * got off a bus still has a fast one). A policy that lets the average stand in for a missing speed says so itself.
     */
    fun entry(speed: Float?, trailSpeed: Float?, m: MotionReading): EntryDecision

    /** A held alert is rechecked; `fix` is null when no position was asked for or none arrived. */
    fun recheck(p: PendingAlert, fix: Fix?, now: Long, onScreen: Boolean, m: MotionReading): PendingDecision

    /** False when motion alone says to keep waiting, so the recheck can skip the GPS. */
    fun needsPosition(p: PendingAlert, now: Long, m: MotionReading): Boolean

    /** The held alert as it should be stored when it stays held (for example, a new step window). */
    fun afterRecheck(p: PendingAlert, now: Long, m: MotionReading): PendingAlert = p
}

/** A variant the debug screen offers. [id] is what settings.json stores. */
data class MotionVariantInfo(val id: String, val label: String, val note: String)

const val MOTION_VARIANT_DEFAULT = "steps60"

/**
 * The list of variants. **Adding or removing a variant starts here**, then the two tables in `Shadow.kt` (what a
 * variant reads and which rules it decides by), then `location/motion/MotionVariants.kt`.
 */
val MOTION_VARIANTS = listOf(
    MotionVariantInfo("steps60", "걸음 수 60초 확인 (현재 방식)", "들어온 순간 걸음 수를 읽고 60초 뒤 다시 읽어 분당 걸음을 계산"),
    MotionVariantInfo("activity", "활동 인식: 전환 알림", "OS가 걷기·차량·정지로 바뀔 때 알려 주는 마지막 상태를 사용"),
    MotionVariantInfo("activity-poll", "활동 인식: 주기 갱신", "OS가 1분마다 알려 주는 상태를 사용"),
    MotionVariantInfo("hybrid", "활동 인식 + 걸음 수", "활동 인식이 신선하면 그것을, 아니면 걸음 수 방식을 사용"),
)

/** The variant a build actually runs: the stored choice in a debug build, always the default otherwise. */
fun effectiveVariantId(stored: String?, debug: Boolean): String =
    if (debug && MOTION_VARIANTS.any { it.id == stored }) stored!! else MOTION_VARIANT_DEFAULT

/** A stored id that is not on the list (a removed variant) reads as the default. */
fun validVariantId(id: String?): String = if (MOTION_VARIANTS.any { it.id == id }) id!! else MOTION_VARIANT_DEFAULT

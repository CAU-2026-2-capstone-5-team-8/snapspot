package com.capstone.snapspot.location.motion

import com.capstone.snapspot.core.motion.MOTION_VARIANT_DEFAULT
import com.capstone.snapspot.core.motion.MotionInputs
import com.capstone.snapspot.core.motion.MotionPolicy
import com.capstone.snapspot.core.motion.MotionSource
import com.capstone.snapspot.core.motion.effectiveVariantId
import com.capstone.snapspot.core.motion.motionPolicyOf
import com.capstone.snapspot.data.ActivityStateStore
import com.capstone.snapspot.data.SettingsStore
import com.capstone.snapspot.location.StepSource

/** One way of telling walking from a vehicle: where readings come from, how they are judged, how the OS is asked. */
class MotionVariant(val id: String, val source: MotionSource, val policy: MotionPolicy, val mode: ActivityMode)

/**
 * Builds the variant for an id. **Adding or removing a variant ends here** (after the list in `core/motion/Motion.kt`
 * and the two tables in `core/motion/Shadow.kt`): one branch per id. An id with no branch falls back to the default,
 * so a leftover stored id cannot break an alert.
 *
 * `state`: the OS state kept from transition reports (`activity`, `hybrid`). `pollState`: the one kept from the
 * one-minute reports (`activity-poll`). They are two files so that both kinds can be asked for at once without the
 * minute reports refreshing what the transition variants read.
 */
class MotionVariants(
    private val settings: SettingsStore,
    private val steps: StepSource,
    private val state: ActivityStateStore,
    private val pollState: ActivityStateStore,
    private val debug: Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun build(id: String): MotionVariant = when (id) {
        "activity" -> MotionVariant(id, ActivityMotionSource(state, clock), motionPolicyOf(id), ActivityMode.TRANSITIONS)
        "activity-poll" -> MotionVariant(id, ActivityMotionSource(pollState, clock), motionPolicyOf(id), ActivityMode.POLL)
        "hybrid" -> MotionVariant(id, BothMotionSource(steps, state, clock), motionPolicyOf(id), ActivityMode.TRANSITIONS)
        else -> MotionVariant(MOTION_VARIANT_DEFAULT, StepsMotionSource(steps), motionPolicyOf(MOTION_VARIANT_DEFAULT), ActivityMode.NONE)
    }

    /** The variant running now: the stored choice in a debug build, always the default in a release build. */
    fun current(): MotionVariant = build(effectiveVariantId(settings.state.value.motionVariant, debug))

    /**
     * Everything any variant reads, once, for recording every variant's decision on one entry
     * (`core/motion/Shadow.kt`). The steps first and the clock after them, as the `hybrid` source does: reading the
     * counter can take a moment, and the OS states are aged against the time they are read at.
     * `readAll().readingFor(id)` is what `build(id).source.read()` gives at that moment.
     *
     * `steps`: the step counter to read. The entry reads the real one; the shadow rechecks
     * (`core/motion/ShadowHolds.kt`) read their own, so that they do not keep the real one switched on.
     */
    suspend fun readAll(steps: StepSource = this.steps): MotionInputs {
        val s = steps.read()
        val now = clock()
        return MotionInputs(
            readAtMs = now, steps = s?.count, stepsSinceMs = s?.countingSinceMs,
            transitions = state.reading(now), poll = pollState.reading(now),
        )
    }
}

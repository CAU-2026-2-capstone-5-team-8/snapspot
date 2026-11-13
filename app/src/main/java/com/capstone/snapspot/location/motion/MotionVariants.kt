package com.capstone.snapspot.location.motion

import com.capstone.snapspot.core.motion.ActivityPolicy
import com.capstone.snapspot.core.motion.HybridPolicy
import com.capstone.snapspot.core.motion.MOTION_VARIANT_DEFAULT
import com.capstone.snapspot.core.motion.MotionPolicy
import com.capstone.snapspot.core.motion.MotionSource
import com.capstone.snapspot.core.motion.StepsPolicy
import com.capstone.snapspot.core.motion.effectiveVariantId
import com.capstone.snapspot.data.ActivityStateStore
import com.capstone.snapspot.data.SettingsStore
import com.capstone.snapspot.location.StepSource

/** One way of telling walking from a vehicle: where readings come from, how they are judged, how the OS is asked. */
class MotionVariant(val id: String, val source: MotionSource, val policy: MotionPolicy, val mode: ActivityMode)

/**
 * Builds the variant for an id. **Adding or removing a variant ends here** (after the list in `core/motion/Motion.kt`):
 * one branch per id. An id with no branch falls back to the default, so a leftover stored id cannot break an alert.
 */
class MotionVariants(
    private val settings: SettingsStore,
    private val steps: StepSource,
    private val state: ActivityStateStore,
    private val debug: Boolean,
) {
    fun build(id: String): MotionVariant = when (id) {
        "activity" -> MotionVariant(id, ActivityMotionSource(state), ActivityPolicy, ActivityMode.TRANSITIONS)
        "activity-poll" -> MotionVariant(id, ActivityMotionSource(state), ActivityPolicy, ActivityMode.POLL)
        "hybrid" -> MotionVariant(id, BothMotionSource(steps, state), HybridPolicy, ActivityMode.TRANSITIONS)
        else -> MotionVariant(MOTION_VARIANT_DEFAULT, StepsMotionSource(steps), StepsPolicy, ActivityMode.NONE)
    }

    /** The variant running now: the stored choice in a debug build, always the default in a release build. */
    fun current(): MotionVariant = build(effectiveVariantId(settings.state.value.motionVariant, debug))
}

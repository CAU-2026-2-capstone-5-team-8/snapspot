package com.capstone.snapspot.core.motion

/** Play services' `DetectedActivity` type numbers, copied so this file needs no Android library. */
private const val IN_VEHICLE = 0
private const val ON_FOOT = 2
private const val STILL = 3
private const val WALKING = 7
private const val RUNNING = 8

/** Below this confidence another activity may be as likely (the documented meaning of 50). */
const val ACTIVITY_MIN_CONFIDENCE = 51

/**
 * The state for a detected activity type, or null when it is not worth storing: a bicycle, a tilt, an unknown,
 * or a poll result the OS itself is unsure about. `confidence` is null for a transition (no such value there).
 */
fun activityStateOf(type: Int, confidence: Int? = null): MotionState? {
    if (confidence != null && confidence < ACTIVITY_MIN_CONFIDENCE) return null
    return when (type) {
        IN_VEHICLE -> MotionState.VEHICLE
        ON_FOOT, WALKING, RUNNING -> MotionState.WALKING
        STILL -> MotionState.STILL
        else -> null
    }
}

package com.capstone.snapspot.location.motion

import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.core.motion.MotionSource
import com.capstone.snapspot.data.ActivityStateStore
import com.capstone.snapspot.location.StepSource

/** The step counter only (variant `steps60`). */
class StepsMotionSource(private val steps: StepSource) : MotionSource {
    override suspend fun read() = MotionReading(steps = steps.counter())
}

/** The last state the OS reported, aged against the clock (variants `activity` and `activity-poll`). */
class ActivityMotionSource(
    private val store: ActivityStateStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : MotionSource {
    override suspend fun read() = store.reading(clock())
}

/** Both: the OS state and the step counter (variant `hybrid`). */
class BothMotionSource(
    private val steps: StepSource,
    private val store: ActivityStateStore,
    private val clock: () -> Long = System::currentTimeMillis,
) : MotionSource {
    override suspend fun read(): MotionReading = store.reading(clock()).copy(steps = steps.counter())
}

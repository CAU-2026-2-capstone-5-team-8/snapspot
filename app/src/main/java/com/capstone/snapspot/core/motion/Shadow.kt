/**
 * What every variant would have done at one geofence entry, recorded side by side ("shadow" decisions).
 *
 * Only one variant runs for real: it sends the alert or holds it. Comparing variants by switching between them on
 * different days never shows them on the same entry. So a debug build reads, once per entry, everything any variant
 * reads ([MotionInputs]), lets every variant's policy decide on it, and writes one line per variant into the
 * diagnostic record (`shadow_entry`). The variant that runs for real decides on the same inputs, so its line always
 * says what the app really did. A minute later one more line (`shadow_step_check`) says how many steps were counted
 * in that minute: the step-counter method decides little at the entry itself and most at its first step check.
 *
 * What happens to a hold after that (the first step check, the rechecks every three minutes, and the alert or the
 * drop they end in) is recorded as well, by `ShadowHolds.kt`: there is one real set of held alerts, the running
 * variant's, so every variant gets a set of shadow holds of its own, rechecked with its own rules. No alert is sent
 * from either file.
 *
 * Plain Kotlin. **Adding or removing a variant: the two `when`s below follow the list in `Motion.kt`.**
 */
package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.STEP_WALK_PER_MIN
import com.capstone.snapspot.core.stepRate
import java.util.Locale

/** One line per variant and entry: `trace.variant` the variant, `trace.motion` what it read, `outcome` what it decided. */
const val SHADOW_ENTRY_EVENT = "shadow_entry"

/** One line per entry, a minute after it: the steps counted in that minute. */
const val SHADOW_STEP_CHECK_EVENT = "shadow_step_check"

/** The outcome of a `shadow_step_check` whose minute was cut short (the service was stopped): nothing was counted. */
const val SHADOW_STEP_INTERRUPTED = "interrupted"

/**
 * Everything any variant reads, read once at an entry. `readAtMs`: when (the OS states are aged against it, and the
 * record's `counting=` is counted up to it). `steps`, `stepsSinceMs`: the step counter, as in [MotionReading].
 * `transitions`: the OS state kept from transition reports. `poll`: the one kept from the one-minute reports.
 */
data class MotionInputs(
    val readAtMs: Long,
    val steps: Long? = null,
    val stepsSinceMs: Long? = null,
    val transitions: MotionReading = MotionReading(),
    val poll: MotionReading = MotionReading(),
)

/**
 * What the variant would have read by itself (`location/motion/MotionVariants.kt`, `build(id).source.read()`).
 * The activity variants get no step count even though one was read: with one, a hold of theirs would start a step
 * window and be looked at at other times than it is now. An id that is not on the list reads as the default.
 */
fun MotionInputs.readingFor(variantId: String): MotionReading = when (variantId) {
    "activity" -> transitions.copy(steps = null, stepsSinceMs = null)
    "activity-poll" -> poll.copy(steps = null, stepsSinceMs = null)
    "hybrid" -> transitions.copy(steps = steps, stepsSinceMs = stepsSinceMs)
    else -> MotionReading(steps = steps, stepsSinceMs = stepsSinceMs)
}

/** The rules a variant decides by. An id that is not on the list gets the default's, so a leftover id cannot break an alert. */
fun motionPolicyOf(variantId: String): MotionPolicy = when (variantId) {
    "activity", "activity-poll" -> ActivityPolicy
    "hybrid" -> HybridPolicy
    else -> StepsPolicy
}

/** One `shadow_entry` line: the variant, what it read (and the speeds it was given), and what it decided. */
data class ShadowLine(val variant: String, val motion: String, val outcome: String)

/** `alert_now`, `check_steps` (held for the step check a minute later), or `hold:<reason>` with the hold's reason. */
fun EntryDecision.shadowOutcome(): String = when (action) {
    EntryAction.ALERT_NOW -> "alert_now"
    EntryAction.HOLD_AND_CHECK_STEPS -> "check_steps"
    EntryAction.HOLD -> "hold:${reason ?: "hold"}"
}

private fun mps(v: Float): String = String.format(Locale.US, "%.2f", v)

/**
 * What a `shadow_entry` line says its variant was given: the reading as [MotionReading.describe] writes it, then
 * `speed=` (this moment's speed, as the policy got it) and `trail=` (the average since the previous event), each
 * only when there is one. Nothing at all reads `none`. Numbers only, no position.
 */
fun shadowInputLine(reading: MotionReading, readAtMs: Long, speed: Float?, trailSpeed: Float?): String = buildList {
    reading.describe(readAtMs).takeIf { it != "none" }?.let { add(it) }
    speed?.takeIf { it.isFinite() }?.let { add("speed=${mps(it)}") }
    trailSpeed?.takeIf { it.isFinite() }?.let { add("trail=${mps(it)}") }
}.joinToString(";").ifEmpty { "none" }

/**
 * Every variant's decision on one entry, in the order of [MOTION_VARIANTS]. `speed` and `trailSpeed` are what the
 * real decision is given (`MotionPolicy.entry`). Decides nothing itself and touches nothing: the caller records the lines.
 */
fun shadowEntries(speed: Float?, trailSpeed: Float?, inputs: MotionInputs): List<ShadowLine> = MOTION_VARIANTS.map { v ->
    val reading = inputs.readingFor(v.id)
    ShadowLine(
        variant = v.id,
        motion = shadowInputLine(reading, inputs.readAtMs, speed, trailSpeed),
        outcome = motionPolicyOf(v.id).entry(speed, trailSpeed, reading).shadowOutcome(),
    )
}

/** One `shadow_step_check` line: `outcome` is `walking`, `few` or `unknown`; `motion` the numbers behind it. */
data class ShadowStepCheck(val outcome: String, val motion: String)

/**
 * The steps between two counter readings a minute apart, judged as the step-counter method's first check judges
 * them (`core/Pending.kt`, [stepRate]): `walking` at [STEP_WALK_PER_MIN] steps a minute or more, `few` below that when
 * the counter was kept on for the whole minute, `unknown` when that cannot be told (a reading is missing, the window
 * is too short or too long, the counter was not on from the first reading, or it went down).
 *
 * `first` was read at `firstAt`, `second` at `now` (wall clock, ms); `countingSince`: since when the counter has been
 * kept on, as the second reading says. The line: `counted=12;window=60s;counting=61s;rate=12.0`, each key only when
 * it is known (`window` always). After `few` the step-counter method keeps holding; after `walking` or `unknown` the
 * position decides.
 */
fun shadowStepCheck(first: Long?, firstAt: Long, second: Long?, countingSince: Long?, now: Long): ShadowStepCheck {
    val rate = stepRate(first, firstAt, second, now, countingSince)
    val outcome = when {
        rate == null -> "unknown"
        rate >= STEP_WALK_PER_MIN -> "walking"
        else -> "few"
    }
    val motion = buildList {
        if (first != null && second != null && second >= first) add("counted=${second - first}")
        add("window=${(now - firstAt).coerceAtLeast(0) / 1000}s")
        countingSince?.let { add("counting=${(now - it).coerceAtLeast(0) / 1000}s") }
        rate?.takeIf { it.isFinite() }?.let { add("rate=" + String.format(Locale.US, "%.1f", it)) }
    }.joinToString(";")
    return ShadowStepCheck(outcome, motion)
}

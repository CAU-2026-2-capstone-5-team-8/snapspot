/**
 * Shadow holds: what would have become of an entry under every variant, to the end.
 *
 * `Shadow.kt` records what each variant decides at an entry. A variant that holds the alert decides the rest later,
 * at its rechecks, and there is one real set of held alerts: the running variant's. So a debug build keeps a set of
 * shadow holds per variant ([ShadowBook]), rechecks each with that variant's own rules on the same inputs, and
 * records when the variant would have alerted or dropped. **No alert is ever sent from here.** The running variant
 * has a shadow copy as well, so that all four are compared on the same inputs at the same times.
 *
 * Limits and cooldowns are not looked at: only the motion rules are compared. Every record line is made as a new
 * [Trace] with no position in it, numbers only.
 *
 * Plain Kotlin: every rule here is tested on the JVM. The Android side is `geofence/ShadowRecheckWorker.kt`,
 * `geofence/GeofenceWorker.kt` (making the holds) and `geofence/SpeedProbeService.kt` (the first step check).
 */
package com.capstone.snapspot.core.motion

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.EntryAction
import com.capstone.snapspot.core.Fix
import com.capstone.snapspot.core.PENDING_MAX_MS
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.PendingDecision
import com.capstone.snapspot.core.RECHECK_DELAY_MS
import com.capstone.snapspot.core.REFRESH_ID
import com.capstone.snapspot.core.STEP_CHECK_DELAY_MS
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.heldAlert
import com.capstone.snapspot.core.mergePending
import com.capstone.snapspot.core.nextRecheckDelayMs
import com.capstone.snapspot.core.readyForRecheck
import com.capstone.snapspot.core.stepRateOf
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.roundToLong

/** A variant would have held this region's alert. `outcome`: the hold's reason, or [SHADOW_NO_TARGET]. */
const val SHADOW_HOLD_EVENT = "shadow_hold"

/** A variant's recheck of one shadow hold. `outcome`: `alert`, `recheck` or `drop`. */
const val SHADOW_RECHECK_EVENT = "shadow_recheck"

/** The variant would have sent the alert now. `outcome`: [SHADOW_WOULD_ALERT]. */
const val SHADOW_ALERT_EVENT = "shadow_alert"

/** The variant's shadow hold ended without an alert. `outcome`: [SHADOW_EXPIRED], [SHADOW_OUTSIDE] or [SHADOW_SWITCHED_OFF]. */
const val SHADOW_DROP_EVENT = "shadow_drop"

/** Something on the shadow path failed. `outcome`: `store`, `read`, `schedule` or `pass`. Never an exception's text. */
const val SHADOW_ERROR_EVENT = "shadow_error"

/** The region's place or branch was not found, so nothing could be held (the real path alerts at once then). */
const val SHADOW_NO_TARGET = "no_target"
const val SHADOW_WOULD_ALERT = "would_alert"
const val SHADOW_EXPIRED = "expired"
const val SHADOW_OUTSIDE = "outside_recheck_range"

/** The record switch was turned off with holds still open. */
const val SHADOW_SWITCHED_OFF = "switched_off"

/** `trace.reason` of a `shadow_recheck`, `shadow_alert` and `shadow_drop` line. */
const val SHADOW_RECHECK_REASON = "shadow_recheck"

/** `trace.reason` of the `shadow_drop` lines written when the switch is turned off. */
const val SHADOW_SWITCH_REASON = "shadow_switch"

/** `trace.workerId` of the rechecks the speed probe service did (the first step check), as `step-service` is for real ones. */
const val SHADOW_PROBE_WORKER_ID = "speed-probe"

/** The speed probe service waits at most this long, after its window, for a first step check that is not due yet. */
const val SHADOW_STEP_WAIT_MAX_MS = 20_000L

/** How long the first step check waits for the shadow lock (the worker may be waiting for a position) before it gives up. */
const val SHADOW_LOCK_WAIT_MS = 30_000L

/**
 * One first step check, from waiting for the lock (at most [SHADOW_LOCK_WAIT_MS] of it) to the last record: after
 * this it is given up and left to the worker.
 */
const val SHADOW_STEP_PASS_MAX_MS = 65_000L

/** After a failed pass the worker looks again this much later. */
const val SHADOW_RETRY_MS = 60_000L

/** Work that should have run this long ago and did not is taken for lost and enqueued again. */
const val SHADOW_WORK_STALE_MS = PENDING_MAX_MS

/**
 * One variant's shadow holds. `dueAt`: when this variant's recheck worker would run next (ms), kept the way the real
 * unique work "recheck" is kept: a new hold does not move it (KEEP), the worker's pass sets it anew
 * (APPEND_OR_REPLACE), the first step check sets it only when there is none (KEEP).
 */
@Serializable
data class ShadowVariantBook(val holds: List<PendingAlert> = emptyList(), val dueAt: Long? = null)

/**
 * All variants' shadow holds, by variant id. `workAt`: the time the one WorkManager job ("shadow_recheck") was last
 * enqueued for; null when none is. It is never later than the earliest `dueAt`, except after a failed pass
 * ([scheduledAt]): then it is the time of the retry, and an entry that comes before it enqueues the job at once.
 */
@Serializable
data class ShadowBook(val variants: Map<String, ShadowVariantBook> = emptyMap(), val workAt: Long? = null)

/** The variant's shadow holds; empty when it has none. */
fun ShadowBook.holdsOf(variantId: String): List<PendingAlert> = variants[variantId]?.holds.orEmpty()

/** The book's variant ids in the order of [MOTION_VARIANTS], then the ids that are not on the list, as the book has them. */
private fun ShadowBook.idsInListOrder(): List<String> {
    val listed = MOTION_VARIANTS.map { it.id }
    return listed.filter { it in variants } + variants.keys.filter { it !in listed }
}

/** The book with one variant's entry set anew; the other variants and `workAt` stay as they are. */
private fun ShadowBook.withVariant(variantId: String, entry: ShadowVariantBook): ShadowBook =
    copy(variants = variants + (variantId to entry))

/** How long after a hold its first look is due: [com.capstone.snapspot.core.STEP_CHECK_DELAY_MS] for `HOLD_AND_CHECK_STEPS`, else [com.capstone.snapspot.core.RECHECK_DELAY_MS]. */
fun holdDelayMs(action: EntryAction): Long =
    if (action == EntryAction.HOLD_AND_CHECK_STEPS) STEP_CHECK_DELAY_MS else RECHECK_DELAY_MS

/**
 * Adds a hold to a variant: folded into its holds with [com.capstone.snapspot.core.mergePending], and
 * `dueAt = dueAt ?: now + delayMs` (a check that is already coming stays: KEEP). Other variants are untouched.
 */
fun ShadowBook.withHold(variantId: String, p: PendingAlert, now: Long, delayMs: Long): ShadowBook {
    val old = variants[variantId] ?: ShadowVariantBook()
    return withVariant(variantId, ShadowVariantBook(mergePending(old.holds, p), old.dueAt ?: (now + delayMs)))
}

/** The variants whose `dueAt` is at or before `now`, in the order of [MOTION_VARIANTS] (ids not on the list last). */
fun ShadowBook.dueVariants(now: Long): List<String> =
    idsInListOrder().filter { id -> variants[id]?.dueAt?.let { it <= now } == true }

/** The variants with a hold whose first step check is due (`stepCheckAt != null && stepCheckAt <= now`), in list order. */
fun ShadowBook.stepCheckVariants(now: Long): List<String> =
    idsInListOrder().filter { id -> holdsOf(id).any { p -> p.stepCheckAt?.let { it <= now } == true } }

/** The earliest `dueAt` of any variant, or null. */
fun ShadowBook.nextDueAt(): Long? = variants.values.mapNotNull { it.dueAt }.minOrNull()

/** The earliest `stepCheckAt` of any hold of any variant, or null. */
fun ShadowBook.nextStepCheckAt(): Long? =
    variants.values.flatMap { it.holds }.mapNotNull { it.stepCheckAt }.minOrNull()

/**
 * Whether the job has to be enqueued (again): something is due (`nextDueAt() != null`) and no job is known
 * (`workAt == null`), or the known one is later than what is due (`nextDueAt() < workAt`), or it should have run
 * more than [SHADOW_WORK_STALE_MS] ago (`workAt < now - SHADOW_WORK_STALE_MS`).
 */
fun ShadowBook.needsEnqueue(now: Long): Boolean {
    val due = nextDueAt() ?: return false
    val at = workAt ?: return true
    return due < at || at < now - SHADOW_WORK_STALE_MS
}

/** `workAt = nextDueAt()` (null when nothing is due). */
fun ShadowBook.scheduled(): ShadowBook = copy(workAt = nextDueAt())

/** After a failed pass: `workAt = at` when anything is due, null when nothing is. The `dueAt`s stay as they are. */
fun ShadowBook.scheduledAt(at: Long): ShadowBook = copy(workAt = if (nextDueAt() != null) at else null)

/**
 * What the worker's pass leaves for a variant that was due: its holds as [applyPass] makes them, and
 * `dueAt = nextRecheckDelayMs(remaining holds, now)?.let { now + it }`: null when no hold remains, as the real worker
 * schedules no further look then. `now`: when the pass is committed. **Called for every variant that was due, also
 * with an empty result** (none of its holds was ready, or it has none): the real worker schedules its next look
 * whether or not it found anything ready, and a `dueAt` left in the past would run the job again at once.
 */
fun ShadowBook.commitWorkerPass(variantId: String, r: ShadowPassResult, now: Long): ShadowBook {
    val holds = applyPass(holdsOf(variantId), r)
    return withVariant(variantId, ShadowVariantBook(holds, nextRecheckDelayMs(holds, now)?.let { now + it }))
}

/**
 * What the first step check leaves for a variant: its holds as [applyPass] makes them, and
 * `dueAt = dueAt ?: nextRecheckDelayMs(remaining holds, now)?.let { now + it }` (KEEP: the worker's own look, already
 * coming, stays, even when no hold remains, as the real job stays enqueued and then finds nothing).
 */
fun ShadowBook.commitStepPass(variantId: String, r: ShadowPassResult, now: Long): ShadowBook {
    val old = variants[variantId] ?: ShadowVariantBook()
    val holds = applyPass(old.holds, r)
    return withVariant(variantId, ShadowVariantBook(holds, old.dueAt ?: nextRecheckDelayMs(holds, now)?.let { now + it }))
}

/** Without the variants that are no longer on the list, and without entries that have neither a hold nor a `dueAt`. */
fun ShadowBook.withoutUnknownVariants(): ShadowBook {
    val listed = MOTION_VARIANTS.map { it.id }
    return copy(variants = variants.filter { (id, entry) -> id in listed && (entry.holds.isNotEmpty() || entry.dueAt != null) })
}

/** One line for the diagnostic record. `trace.location` is always null. */
data class ShadowRecord(val type: String, val trace: Trace, val outcome: String)

/**
 * What a variant's entry decision means for one region. `hold`: the shadow hold to add, null when the place or branch
 * was not found. `delayMs`: [holdDelayMs] of the decision. `record`: its `shadow_hold` line.
 */
data class ShadowHoldPlan(val variantId: String, val hold: PendingAlert?, val delayMs: Long, val record: ShadowRecord)

/**
 * The shadow holds one entry makes: for every variant of [MOTION_VARIANTS] whose policy holds
 * (`motionPolicyOf(v).entry(speed, trailSpeed, inputs.readingFor(v))` is `HOLD` or `HOLD_AND_CHECK_STEPS`; a variant
 * that alerts now makes no plan) and every region of `regionIds` except the refresh region, in that order
 * (variants outer, regions inner).
 *
 * The hold is what the real path would store ([com.capstone.snapspot.core.heldAlert]): `steps` are the variant's own
 * reading's (`readingFor(v).steps`: null for the activity variants, kept for `hybrid`), the first step check is
 * `now + STEP_CHECK_DELAY_MS` for `HOLD_AND_CHECK_STEPS` and absent otherwise. `target`: where the region's place or
 * branch is, or null when it is not found: then `hold` is null and the line's outcome is [SHADOW_NO_TARGET].
 *
 * The line and the hold's stored trace are **new** traces, never a copy of `base` (it carries the entry's position):
 * `attemptId`, `eventId`, `retry` and `workerId` are taken from `base`, then `regionId`, `reason = "geofence"`,
 * `variant = v`, and for the line `motion = readingFor(v).describe(inputs.readAtMs)`. The outcome is the hold's
 * reason (`decision.reason ?: "hold"`).
 */
fun shadowHoldPlans(
    regionIds: List<String>, speed: Float?, trailSpeed: Float?, inputs: MotionInputs,
    now: Long, base: Trace, target: (String) -> Coords?,
): List<ShadowHoldPlan> {
    val regions = regionIds.filter { it != REFRESH_ID }
    val plans = mutableListOf<ShadowHoldPlan>()
    for (v in MOTION_VARIANTS) {
        val reading = inputs.readingFor(v.id)
        val decision = motionPolicyOf(v.id).entry(speed, trailSpeed, reading)
        if (decision.action == EntryAction.ALERT_NOW) continue
        val delayMs = holdDelayMs(decision.action)
        val stepCheckInMs = if (decision.action == EntryAction.HOLD_AND_CHECK_STEPS) STEP_CHECK_DELAY_MS else null
        val motion = reading.describe(inputs.readAtMs)
        for (regionId in regions) {
            // Two traces made from the ids alone: `base` has the entry's position, and a copy of it would keep it.
            fun trace(line: String?) = Trace(attemptId = base.attemptId, eventId = base.eventId, regionId = regionId,
                reason = "geofence", retry = base.retry, workerId = base.workerId, variant = v.id, motion = line)
            val hold = target(regionId)?.let {
                heldAlert(regionId, it.latitude, it.longitude, now, steps = reading.steps, stepCheckInMs = stepCheckInMs, trace = trace(null))
            }
            val outcome = if (hold == null) SHADOW_NO_TARGET else decision.reason ?: "hold"
            plans += ShadowHoldPlan(v.id, hold, delayMs, ShadowRecord(SHADOW_HOLD_EVENT, trace(motion), outcome))
        }
    }
    return plans
}

/**
 * What a recheck made of one hold. `kept`: the hold as it stays held (`RECHECK` only: the policy's
 * `afterRecheck(p, now, m).copy(stepCheckAt = null)`). `dropReason`: [SHADOW_EXPIRED] when
 * `now - hold.since > PENDING_MAX_MS`, else [SHADOW_OUTSIDE] (`DROP` only).
 */
data class ShadowVerdict(
    val hold: PendingAlert, val decision: PendingDecision,
    val kept: PendingAlert? = null, val dropReason: String? = null,
)

/**
 * One variant's pass over its holds: a verdict for every hold that was ready. `fixAsked`: one of those holds needed a
 * position ([shadowNeedsPosition]); when false the variant was given none and its lines say `fix=skip`.
 */
data class ShadowPassResult(val verdicts: List<ShadowVerdict> = emptyList(), val fixAsked: Boolean = false)

/**
 * The decisions of `geofence/PendingRecheck.kt`'s `check`, and nothing else (no alert, no record, no store): every
 * hold that is `readyForRecheck(p, now)` gets `policy.recheck(p, fix, now, onScreen, m)`, in the order of `holds`;
 * the others get no verdict. `fixAsked` is left false here ([shadowPasses] sets it).
 */
fun shadowRecheckPass(
    holds: List<PendingAlert>, policy: MotionPolicy, fix: Fix?, now: Long, onScreen: Boolean, m: MotionReading,
): ShadowPassResult = ShadowPassResult(
    holds.filter { readyForRecheck(it, now) }.map { p ->
        when (val decision = policy.recheck(p, fix, now, onScreen, m)) {
            PendingDecision.ALERT -> ShadowVerdict(p, decision)
            // The reason is told from the hold's age alone, whatever made the policy drop it, as the real recheck does.
            PendingDecision.DROP -> ShadowVerdict(p, decision, dropReason = dropReasonOf(p, now))
            // Still held: its first step check is done, and the policy may move its step window forward.
            PendingDecision.RECHECK -> ShadowVerdict(p, decision, kept = policy.afterRecheck(p, now, m).copy(stepCheckAt = null))
        }
    },
)

/** Why a dropped hold ended: past its 30 minutes, or else too far from the held place. */
private fun dropReasonOf(p: PendingAlert, now: Long): String =
    if (now - p.since > PENDING_MAX_MS) SHADOW_EXPIRED else SHADOW_OUTSIDE

/** Whether a position can matter: one of the holds that are ready at `now` has `policy.needsPosition(p, now, m)`. */
fun shadowNeedsPosition(holds: List<PendingAlert>, policy: MotionPolicy, now: Long, m: MotionReading): Boolean =
    holds.any { readyForRecheck(it, now) && policy.needsPosition(it, now, m) }

/**
 * The holds after a pass, applied to the holds as they are **now** (an entry may have folded a new hold in while the
 * pass was waiting for a position): a hold equal (`==`) to one that ended (`ALERT`, `DROP`) is taken out, one equal
 * to one that stays is swapped for its `kept`, and anything else (a hold merged in meanwhile) is left as it is.
 * The same as `PendingStore.replace` and `remove` do for real holds.
 */
fun applyPass(current: List<PendingAlert>, r: ShadowPassResult): List<PendingAlert> {
    // In the order the real recheck touches its store: every swap as its verdict comes, then the ended ones out at once.
    var holds = current
    for (v in r.verdicts) {
        val kept = v.kept
        if (v.decision == PendingDecision.RECHECK && kept != null && kept != v.hold) holds = holds.map { if (it == v.hold) kept else it }
    }
    val ended = r.verdicts.filter { it.decision != PendingDecision.RECHECK }.map { it.hold }
    return if (ended.isEmpty()) holds else holds.filterNot { it in ended }
}

/**
 * The pass of each of `variantIds` over its holds in `book`, on the same inputs: its own reading
 * (`inputs.readingFor(v)`), its own rules (`motionPolicyOf(v)`), `now = inputs.readAtMs`. A variant none of whose
 * ready holds needs a position ([shadowNeedsPosition]) is given no position even when `fix` is there, as the real
 * recheck asks for none then; its result says `fixAsked = false`. Every id of `variantIds` is in the result, a
 * variant with nothing ready with an empty one.
 */
fun shadowPasses(
    book: ShadowBook, variantIds: List<String>, inputs: MotionInputs, fix: Fix?, onScreen: Boolean,
): Map<String, ShadowPassResult> = variantIds.associateWith { v ->
    val m = inputs.readingFor(v)
    val policy = motionPolicyOf(v)
    val now = inputs.readAtMs
    val holds = book.holdsOf(v)
    val asked = shadowNeedsPosition(holds, policy, now, m)
    shadowRecheckPass(holds, policy, if (asked) fix else null, now, onScreen, m).copy(fixAsked = asked)
}

/**
 * `trace.motion` of a `shadow_recheck` line: the reading (`m.describe(now)`, left out when it is `none`), then
 * `rate=12.00` (steps a minute of the hold's window, `stepRateOf(p, m.steps, now, m.stepsSinceMs)`, only when it can
 * be told), then the position: `fix=skip` when none was asked for (`!fixAsked`), `fix=none` when none came, else
 * `fix_age=3s;acc=8;speed=6.14;dist=420m` (`fix_age`: `now - fix.timeMs` in whole seconds, `acc`: whole metres,
 * `speed`: m/s, `dist`: whole metres from the fix to the held place; each only when it is known).
 * `Locale.US`, two decimals for `rate` and `speed`. No coordinate ever.
 */
fun shadowRecheckLine(m: MotionReading, now: Long, p: PendingAlert, fix: Fix?, fixAsked: Boolean): String = buildList<String> {
    m.describe(now).takeIf { it != "none" }?.let { add(it) }
    stepRateOf(p, m.steps, now, m.stepsSinceMs)?.takeIf { it.isFinite() }?.let { add("rate=" + twoDecimals(it)) }
    when {
        !fixAsked -> add("fix=skip")
        fix == null -> add("fix=none")
        else -> {
            val about = fixNumbers(fix, p, now)
            // A position nothing can be said about (no time, accuracy or speed, and no distance to tell) reads as none.
            if (about.isEmpty()) add("fix=none") else addAll(about)
        }
    }
}.joinToString(";")

private fun twoDecimals(v: Float): String = String.format(Locale.US, "%.2f", v)

/** A whole number, rounded. Only called with a finite value. */
private fun whole(v: Double): String = String.format(Locale.US, "%d", v.roundToLong())

/** What a recheck line says about the position it was given: its age, accuracy, speed and how far it is from the held place. */
private fun fixNumbers(fix: Fix, p: PendingAlert, now: Long): List<String> = buildList {
    fix.timeMs?.let { add("fix_age=${(now - it).coerceAtLeast(0) / 1000}s") }
    fix.accuracyM?.takeIf { it.isFinite() }?.let { add("acc=" + whole(it.toDouble())) }
    fix.speed?.takeIf { it.isFinite() }?.let { add("speed=" + twoDecimals(it)) }
    // The distance only: the fix's own position and the held place's never go into the line.
    distanceMeters(fix.at, Coords(p.latitude, p.longitude)).takeIf { it.isFinite() }?.let { add("dist=" + whole(it) + "m") }
}

/**
 * The lines of one variant's pass, in the order `PendingRecheck` writes its own: per verdict a `shadow_recheck`
 * (outcome `alert`, `recheck` or `drop`), then for `ALERT` a `shadow_alert` ([SHADOW_WOULD_ALERT]) and for `DROP` a
 * `shadow_drop` (the verdict's `dropReason`).
 *
 * Each trace is new: `attemptId`, `eventId` and `regionId` from the hold's stored trace (`regionId` from the hold
 * itself when the trace has none), `reason` = [SHADOW_RECHECK_REASON], `retry`, `workerId`, `variant = variantId`,
 * and on the recheck line `motion = shadowRecheckLine(m, now, hold, fix, r.fixAsked)`. `fix`: what the variant was
 * given (pass null for a variant whose result says `fixAsked = false`).
 */
fun shadowPassRecords(
    variantId: String, r: ShadowPassResult, m: MotionReading, now: Long, fix: Fix?, workerId: String?, retry: Int,
): List<ShadowRecord> = buildList {
    for (v in r.verdicts) {
        fun trace(motion: String?) = recheckTrace(v.hold, SHADOW_RECHECK_REASON, retry, workerId, variantId, motion)
        add(ShadowRecord(SHADOW_RECHECK_EVENT, trace(shadowRecheckLine(m, now, v.hold, fix, r.fixAsked)), v.decision.name.lowercase()))
        when (v.decision) {
            PendingDecision.ALERT -> add(ShadowRecord(SHADOW_ALERT_EVENT, trace(null), SHADOW_WOULD_ALERT))
            PendingDecision.DROP -> add(ShadowRecord(SHADOW_DROP_EVENT, trace(null), v.dropReason ?: dropReasonOf(v.hold, now)))
            PendingDecision.RECHECK -> Unit
        }
    }
}

/**
 * A new trace for a line about a shadow hold: the ids from the trace stored with the hold, and nothing else of it
 * (so no position, whatever was stored).
 */
private fun recheckTrace(
    hold: PendingAlert, reason: String, retry: Int, workerId: String?, variantId: String, motion: String?,
): Trace = Trace(
    attemptId = hold.trace?.attemptId, eventId = hold.trace?.eventId, regionId = hold.trace?.regionId ?: hold.regionId,
    reason = reason, retry = retry, workerId = workerId, variant = variantId, motion = motion,
)

/**
 * The lines for turning the record off with holds still open: one `shadow_drop` per hold of every variant, outcome
 * [SHADOW_SWITCHED_OFF], trace as in [shadowPassRecords] but `reason` = [SHADOW_SWITCH_REASON] and no worker id.
 */
fun shadowStopRecords(book: ShadowBook): List<ShadowRecord> = book.idsInListOrder().flatMap { id ->
    book.holdsOf(id).map { hold ->
        ShadowRecord(SHADOW_DROP_EVENT, recheckTrace(hold, SHADOW_SWITCH_REASON, retry = 0, workerId = null, variantId = id, motion = null), SHADOW_SWITCHED_OFF)
    }
}

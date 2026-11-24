package com.capstone.snapspot.notify

import com.capstone.snapspot.core.AlertRecord
import com.capstone.snapspot.core.Bundle
import com.capstone.snapspot.core.alertsPaused
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.Digest
import com.capstone.snapspot.core.MIN_ALERT_GAP_MS
import com.capstone.snapspot.core.PLACE_COOLDOWN_MS
import com.capstone.snapspot.core.REGION_LIMIT_MS
import com.capstone.snapspot.core.REGION_RADIUS_M
import com.capstone.snapspot.core.brandCoolingDown
import com.capstone.snapspot.core.bundleAlertText
import com.capstone.snapspot.core.bundleOf
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.brandKeyOfRegion
import com.capstone.snapspot.core.couponAlertText
import com.capstone.snapspot.core.couponsForBrand
import com.capstone.snapspot.core.digestLink
import com.capstone.snapspot.core.digestText
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.fallbackBundleName
import com.capstone.snapspot.core.isActive
import com.capstone.snapspot.core.isBranchMuted
import com.capstone.snapspot.core.isBranchRegion
import com.capstone.snapspot.core.isPlaceUrgent
import com.capstone.snapspot.core.isMuted
import com.capstone.snapspot.core.isUrgent
import com.capstone.snapspot.core.limitEvidence
import com.capstone.snapspot.core.limitReason
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.placeAlertText
import com.capstone.snapspot.core.regionDigest
import com.capstone.snapspot.core.suppressReason
import com.capstone.snapspot.core.usesUrgentQuota
import com.capstone.snapspot.core.withoutMuted
import com.capstone.snapspot.data.AlertLogStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.LimitEvidence
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Acceptance of a post request says nothing about delivery, display or whether a human saw it. */
enum class PostResult { REQUEST_ACCEPTED, PERMISSION_BLOCKED, CHANNEL_BLOCKED, FAILED }
interface Notifier {
    fun show(id: Int, title: String, body: String, deepLink: String): PostResult
}

/** Shared by enter workers and held-alert rechecks: check → post → cooldown is one critical section. */
class AlertService(
    private val repo: Repository,
    private val notifier: Notifier,
    private val onScreen: () -> Boolean = { false },
    private val bundleName: (Bundle) -> String = ::fallbackBundleName,
    private val history: EventHistory = EventHistory(),
    private val branchName: (String, String?) -> String? = { _, _ -> null },
    /** Where and when alerts were posted, for the daily cap, minimum gap and region limit; null = no limits. */
    private val log: AlertLogStore? = null,
    /** How long a region stays quiet after an alert: the user's setting, read at every decision. */
    private val regionLimitMs: () -> Long = { REGION_LIMIT_MS },
    /** Alerts paused until then (the widgets' 알림 쉬기); null = on. Read at every decision. */
    private val pausedUntil: () -> Long? = { null },
    /** Max alerts per kind per 24h: the user's setting, read at every decision. */
    private val dailyCap: () -> Int = { DAILY_ALERT_CAP },
    /** Minimum gap between alerts of one kind: the user's setting, read at every decision. */
    private val minGapMs: () -> Long = { MIN_ALERT_GAP_MS },
    /** Places whose alerts the user switched off one by one (core/PlaceMute.kt). Read at every decision. */
    private val mutedPlaceIds: () -> Set<String> = { emptySet() },
    /** Brand keys whose coupon alerts the user switched off (core/CouponMute.kt). Read at every decision. */
    private val mutedBrandKeys: () -> Set<String> = { emptySet() },
    /** Branch region ids the user switched off one by one (core/CouponMute.kt). Read at every decision. */
    private val mutedBranchIds: () -> Set<String> = { emptySet() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /**
     * Marks a dry run of [onPlaceEnter] / [onBranchEnter]: the same checks in the same order, but nothing is
     * recorded, posted or stamped. It rides in the coroutine context, so the checks stay in one place.
     */
    private class DryRun : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<DryRun>
        /** The reason the real run would have recorded, or null when it would have posted. */
        var blocked: String? = null
    }

    /**
     * Why an alert for this region (a place id or a branch region id) could not go out right now: the reason an
     * entry would record ("brand_cooldown", "daily_cap", "app_on_screen", ...), or null when it would be posted.
     * Asked before an alert is held for a step check, so that a check which cannot end in an alert is not started.
     */
    suspend fun blockedReason(regionId: String): String? {
        val dry = DryRun()
        withContext(dry) { if (isBranchRegion(regionId)) onBranchEnter(regionId) else onPlaceEnter(regionId) }
        return dry.blocked
    }

    private suspend fun suppressed(trace: Trace, reason: String, evidence: LimitEvidence? = null): Boolean {
        currentCoroutineContext()[DryRun]?.let { it.blocked = reason; return false }
        history.record("notification_suppressed", trace, reason, limit = evidence)
        return false
    }
    private suspend fun post(id: Int, title: String, body: String, link: String, trace: Trace, force: Boolean, evidence: LimitEvidence? = null): Boolean {
        if (currentCoroutineContext()[DryRun] != null) return false
        history.record("notification_request", trace, if (force) "preview" else "geofence", limit = evidence)
        val result = try { notifier.show(id, title, body, link) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { PostResult.FAILED }
        history.record("notification_result", trace, result.name.lowercase())
        return result == PostResult.REQUEST_ACCEPTED
    }

    /** Once accepted, persist the cooldown before a worker cancellation can release the alert lock. */
    private suspend fun cooldown(update: suspend () -> Unit) {
        withContext(NonCancellable) { update() }
        currentCoroutineContext().ensureActive()
    }

    /**
     * Daily cap, minimum gap and region limit (core/AlertLimits.kt). Null = may go out. Previews and a
     * service without a log are never limited. A limited alert is dropped, not queued.
     */
    private suspend fun limited(here: Coords?, now: Long, coupons: List<Coupon>, places: List<Place>, place: Boolean): Limit {
        val store = log ?: return Limit(null)
        val urgent = coupons.any { isUrgent(it, now) } || places.any { isPlaceUrgent(it, now) }
        val records = store.all()
        val created = coupons.map { it.createdAt } + places.map { it.createdAt }
        val region = regionLimitMs()
        val cap = dailyCap()
        val gap = minGapMs()
        val reason = limitReason(records, here, now, urgent, created, place, region, dailyCap = cap, minGapMs = gap)
        val urgentQuota = reason == null && usesUrgentQuota(records, here, now, urgent, created, place, region, dailyCap = cap, minGapMs = gap)
        val evidence = limitEvidence(records, here, now, place, urgent, coupons.size, places.size, region, dailyCap = cap, minGapMs = gap).copy(urgentQuota = urgentQuota)
        return Limit(reason, urgentQuota, place, evidence)
    }

    /**
     * `reason` null = may go out; `urgentQuota` = it goes out only on the extra allowance for urgent items;
     * `place` = which kind of alert it is (a place alert or a coupon alert), counted against its own limits;
     * `evidence` = what the limits saw, for the developer diagnostics (null without a log).
     */
    private class Limit(val reason: String?, val urgentQuota: Boolean = false, val place: Boolean = false, val evidence: LimitEvidence? = null)

    /** Remembers a posted alert's position, time and kind for the limits; `urgent` when it used the urgent allowance. */
    private suspend fun record(here: Coords?, now: Long, limit: Limit) {
        log?.add(AlertRecord(now, here?.latitude, here?.longitude, limit.urgentQuota, limit.place))
    }

    /** Brands that have a registered, not muted branch within the region radius of `entry` (a muted branch does not bring its brand along). */
    private fun nearBrandKeys(entry: Coords): Set<String> {
        val brands = mutedBrandKeys()
        val branches = mutedBranchIds()
        return repo.window.value?.branches?.entries.orEmpty()
            .filter { (id, b) -> !isBranchMuted(id, brands, branches) && distanceMeters(entry, Coords(b.latitude, b.longitude)) <= REGION_RADIUS_M }
            .map { it.value.brandKey }.toSet()
    }

    /** One alert for the whole region: coupons of several brands and saved places together. */
    private suspend fun postDigest(d: Digest, entry: Coords, now: Long, t: Trace, limit: Limit): Boolean {
        val (title, body) = digestText(d, now)
        if (!post(d.coupons.firstOrNull()?.id?.hashCode() ?: d.places.first().id.hashCode(), title, body, digestLink(d, now), t, false, limit.evidence)) return false
        val couponIds = repo.coupons.value.filter { brandKey(it.brand) in d.brandKeys && isActive(it, now) }.map { it.id }
        cooldown {
            if (couponIds.isNotEmpty()) repo.updateCoupons(couponIds) { it.copy(lastNotifiedAt = now) }
            if (d.places.isNotEmpty()) repo.markPlacesNotified(d.places.map { it.id }.toSet(), now)
            record(entry, now, limit)
        }
        return true
    }

    suspend fun onPlaceEnter(placeId: String, force: Boolean = false, trace: Trace = Trace()): Boolean = lock.withLock {
        val t = trace.copy(regionId = placeId)
        if (!force && alertsPaused(pausedUntil(), clock())) return@withLock suppressed(t, "paused")
        if (!force && onScreen()) return@withLock suppressed(t, "app_on_screen")
        val all = repo.places.value
        val place = all.firstOrNull { it.id == placeId } ?: return@withLock suppressed(t, "unknown_place")
        val muted = if (force) emptySet() else mutedPlaceIds()
        if (isMuted(placeId, muted)) return@withLock suppressed(t, "place_muted")
        // Muted places neither join a bundle or digest nor get stamped as notified.
        val places = withoutMuted(all, muted)
        val now = clock()
        val here = Coords(place.latitude, place.longitude)
        val bundle = bundleOf(places, placeId, now)
        if (bundle != null) {
            if (!force && bundle.places.any { p -> p.lastNotifiedAt?.let { now - it < PLACE_COOLDOWN_MS } == true })
                return@withLock suppressed(t, "bundle_cooldown")
            // A neighborhood of saved places is a place alert: it has its own limits, apart from coupon alerts.
            val limit = if (force) Limit(null) else limited(here, now, emptyList(), bundle.places, place = true)
            limit.reason?.let { return@withLock suppressed(t, it, limit.evidence) }
            val (title, body) = bundleAlertText(bundleName(bundle), bundle, placeId, now)
            if (!post(bundle.id.hashCode(), title, body, "snapspot://bundle/$placeId", t, force, limit.evidence)) return@withLock false
            if (!force) cooldown {
                repo.markPlacesNotified(bundle.places.map { it.id }.toSet(), now)
                record(here, now, limit)
            }
            return@withLock true
        }
        if (!force && suppressReason(place, now) != null) return@withLock suppressed(t, "place_ended_or_cooldown")
        var limit = Limit(null)
        if (!force) {
            // Coupons of nearby brands and saved places around here go out together as one alert.
            val digest = regionDigest(here, places, repo.coupons.value, nearBrandKeys(here), now)
            if (digest.size >= 2) {
                // With a coupon in it, it counts as a coupon alert; places only, as a place alert.
                val digestLimit = limited(here, now, digest.coupons, digest.places, place = digest.coupons.isEmpty())
                digestLimit.reason?.let { return@withLock suppressed(t, it, digestLimit.evidence) }
                return@withLock postDigest(digest, here, now, t, digestLimit)
            }
            limit = limited(here, now, emptyList(), listOf(place), place = true)
            limit.reason?.let { return@withLock suppressed(t, it, limit.evidence) }
        }
        val (title, body) = placeAlertText(place, now)
        if (!post(place.id.hashCode(), title, body, "snapspot://place/${place.id}", t, force, limit.evidence)) return@withLock false
        if (!force) cooldown {
            repo.markPlaceNotified(place.id, now)
            record(here, now, limit)
        }
        true
    }

    suspend fun onBranchEnter(regionId: String, force: Boolean = false, trace: Trace = Trace()): Boolean = lock.withLock {
        val t = trace.copy(regionId = regionId)
        if (!force && alertsPaused(pausedUntil(), clock())) return@withLock suppressed(t, "paused")
        if (!force && onScreen()) return@withLock suppressed(t, "app_on_screen")
        if (!force && isBranchMuted(regionId, mutedBrandKeys(), mutedBranchIds())) return@withLock suppressed(t, "branch_muted")
        val key = brandKeyOfRegion(regionId)
        val now = clock()
        val coupons = repo.coupons.value
        val usable = couponsForBrand(coupons, key, now)
        if (usable.isEmpty()) return@withLock suppressed(t, "no_usable_coupon")
        if (!force && brandCoolingDown(coupons, key, now)) return@withLock suppressed(t, "brand_cooldown")
        val branch = repo.window.value?.branches?.get(regionId)
        val here = branch?.let { Coords(it.latitude, it.longitude) }
        if (!force && here != null) {
            // Other brands' coupons and saved places around this branch go out together as one alert.
            val digest = regionDigest(here, withoutMuted(repo.places.value, mutedPlaceIds()), coupons, nearBrandKeys(here) + key, now)
            if (digest.size >= 2) {
                val digestLimit = limited(here, now, digest.coupons, digest.places, place = digest.coupons.isEmpty())
                digestLimit.reason?.let { return@withLock suppressed(t, it, digestLimit.evidence) }
                return@withLock postDigest(digest, here, now, t, digestLimit)
            }
        }
        val limit = if (force) Limit(null) else limited(here, now, usable, emptyList(), place = false)
        limit.reason?.let { return@withLock suppressed(t, it, limit.evidence) }
        val name = branchName(regionId, trace.attemptId) ?: branch?.name ?: usable.first().brand
        val (title, body) = couponAlertText(name, usable, now)
        if (!post(key.hashCode(), title, body, "snapspot://coupon/${usable.first().id}", t, force, limit.evidence)) return@withLock false
        if (!force) cooldown {
            repo.updateCoupons(usable.map { it.id }) { it.copy(lastNotifiedAt = now) }
            record(here, now, limit)
        }
        true
    }
}

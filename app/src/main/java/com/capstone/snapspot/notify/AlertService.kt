package com.capstone.snapspot.notify

import com.capstone.snapspot.core.Bundle
import com.capstone.snapspot.core.PLACE_COOLDOWN_MS
import com.capstone.snapspot.core.brandCoolingDown
import com.capstone.snapspot.core.bundleAlertText
import com.capstone.snapspot.core.bundleOf
import com.capstone.snapspot.core.brandKeyOfRegion
import com.capstone.snapspot.core.couponAlertText
import com.capstone.snapspot.core.couponsForBrand
import com.capstone.snapspot.core.fallbackBundleName
import com.capstone.snapspot.core.placeAlertText
import com.capstone.snapspot.core.suppressReason
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private fun suppressed(trace: Trace, reason: String): Boolean {
        history.record("notification_suppressed", trace, reason)
        return false
    }
    private fun post(id: Int, title: String, body: String, link: String, trace: Trace, force: Boolean): Boolean {
        history.record("notification_request", trace, if (force) "preview" else "geofence")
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

    suspend fun onPlaceEnter(placeId: String, force: Boolean = false, trace: Trace = Trace()): Boolean = lock.withLock {
        val t = trace.copy(regionId = placeId)
        if (!force && onScreen()) return@withLock suppressed(t, "app_on_screen")
        val places = repo.places.value
        val place = places.firstOrNull { it.id == placeId } ?: return@withLock suppressed(t, "unknown_place")
        val now = clock()
        val bundle = bundleOf(places, placeId, now)
        if (bundle != null) {
            if (!force && bundle.places.any { p -> p.lastNotifiedAt?.let { now - it < PLACE_COOLDOWN_MS } == true })
                return@withLock suppressed(t, "bundle_cooldown")
            val (title, body) = bundleAlertText(bundleName(bundle), bundle, placeId)
            if (!post(bundle.id.hashCode(), title, body, "snapspot://bundle/$placeId", t, force)) return@withLock false
            if (!force) cooldown { repo.markPlacesNotified(bundle.places.map { it.id }.toSet(), now) }
            return@withLock true
        }
        if (!force && suppressReason(place, now) != null) return@withLock suppressed(t, "place_ended_or_cooldown")
        val (title, body) = placeAlertText(place)
        if (!post(place.id.hashCode(), title, body, "snapspot://place/${place.id}", t, force)) return@withLock false
        if (!force) cooldown { repo.markPlaceNotified(place.id, now) }
        true
    }

    suspend fun onBranchEnter(regionId: String, force: Boolean = false, trace: Trace = Trace()): Boolean = lock.withLock {
        val t = trace.copy(regionId = regionId)
        if (!force && onScreen()) return@withLock suppressed(t, "app_on_screen")
        val key = brandKeyOfRegion(regionId)
        val now = clock()
        val coupons = repo.coupons.value
        val usable = couponsForBrand(coupons, key, now)
        if (usable.isEmpty()) return@withLock suppressed(t, "no_usable_coupon")
        if (!force && brandCoolingDown(coupons, key, now)) return@withLock suppressed(t, "brand_cooldown")
        val name = branchName(regionId, trace.attemptId) ?: repo.window.value?.branches?.get(regionId)?.name ?: usable.first().brand
        val (title, body) = couponAlertText(name, usable, now)
        if (!post(key.hashCode(), title, body, "snapspot://coupon/${usable.first().id}", t, force)) return@withLock false
        if (!force) cooldown { repo.updateCoupons(usable.map { it.id }) { it.copy(lastNotifiedAt = now) } }
        true
    }
}

package com.capstone.snapspot.notify

import com.capstone.snapspot.core.alertsPaused
import com.capstone.snapspot.core.dayOf
import com.capstone.snapspot.core.digestLink
import com.capstone.snapspot.core.isMorning
import com.capstone.snapspot.core.morningDigest
import com.capstone.snapspot.core.morningText
import com.capstone.snapspot.data.MorningStore
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * Posts the morning alert (core/MorningAlert.kt), at most once a day. It is on no limit, is not recorded in the alert
 * log and starts no cooldown, so the nearby alerts of the day are the same with and without it. While alerts rest it
 * is dropped like any other alert, not kept for later.
 */
class MorningAlertService(
    private val repo: Repository,
    private val notifier: Notifier,
    private val store: MorningStore,
    private val history: EventHistory = EventHistory(),
    /** The user's switch in the settings. Read at every decision, like the rest. */
    private val enabled: () -> Boolean = { true },
    private val pausedUntil: () -> Long? = { null },
    private val mutedPlaceIds: () -> Set<String> = { emptySet() },
    private val mutedBrandKeys: () -> Set<String> = { emptySet() },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /** True when it was posted. */
    suspend fun send(trace: Trace = Trace()): Boolean = lock.withLock {
        val outcome = post()
        history.record("morning_alert", trace, outcome)
        outcome == POSTED
    }

    private suspend fun post(): String {
        val now = clock()
        val today = dayOf(now, zone()).toString()
        if (!enabled()) return "off"
        if (!isMorning(now, zone())) return "not_morning"
        if (alertsPaused(pausedUntil(), now)) return "paused"
        if (store.lastDay() == today) return "already_posted"
        val digest = morningDigest(repo.places.value, repo.coupons.value, mutedPlaceIds(), mutedBrandKeys(), now) ?: return "nothing_ends"
        val (title, body) = morningText(digest, now)
        // The same id every day: yesterday's, still unread, is replaced.
        val result = notifier.show(ID, title, body, digestLink(digest, now))
        if (result != PostResult.REQUEST_ACCEPTED) return result.name.lowercase()
        withContext(NonCancellable) { store.posted(today) }
        return POSTED
    }

    private companion object {
        const val POSTED = "posted"
        val ID = "morning-alert".hashCode()
    }
}

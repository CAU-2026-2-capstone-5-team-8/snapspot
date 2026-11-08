package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.Plan
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Thin Android adapter throws only a safe error category/code (never a network response). */
class RegistrationFailure(val reason: String, val retryable: Boolean, val code: Int? = null) : Exception(reason)
interface GeofenceGateway {
    fun permissionFailure(): RegistrationFailure?
    suspend fun remove()
    suspend fun add(plan: Plan, attemptId: String)
}

data class SyncResult(val plan: Plan, val registered: Boolean, val error: String?, val retryable: Boolean = false, val attemptId: String? = null)

enum class WorkOutcome { SUCCESS, RETRY, FAILURE }
fun registrationWorkOutcome(registered: Boolean, retryable: Boolean, retry: Int): WorkOutcome = when {
    registered -> WorkOutcome.SUCCESS
    retryable && retry < 3 -> WorkOutcome.RETRY
    else -> WorkOutcome.FAILURE
}

/** Serializes planning, saving lookup metadata and remove/add, including UI and background callers. */
class RegistrationCoordinator(
    private val store: RegistrationStore,
    private val gateway: GeofenceGateway,
    private val saveWindow: suspend (com.capstone.snapspot.data.WindowState) -> Unit,
    private val history: EventHistory = EventHistory(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    suspend fun sync(trace: Trace, build: suspend (Trace) -> WindowResult): SyncResult = lock.withLock {
        val attemptId = UUID.randomUUID().toString()
        val t = trace.copy(attemptId = attemptId)
        val r = build(t)
        var attempt = RegistrationAttempt(attemptId, trace.reason ?: "unspecified", trace.retry, clock(),
            r.plan.regions.map { it.identifier }, r.state)
        val old = store.state.value.latest
        suspend fun save() { store.save(RegistrationState(attempt, old), guardAttemptId = attemptId) }
        history.record("plan_created", t, regionIds = attempt.regionIds)
        try {
            save()
            // Metadata must be available BEFORE addGeofences can emit INITIAL_TRIGGER_ENTER.
            // previous attempt's metadata stays in the sidecar for delayed old events.
            saveWindow(r.state)
            history.record("registration_attempt", t, regionIds = attempt.regionIds)
            gateway.permissionFailure()?.let { throw it }
            if (attempt.regionIds.any { osRequestId(attemptId, it).length > 100 })
                throw RegistrationFailure("request_id_too_long", false)
            attempt = attempt.copy(phase = RegistrationPhase.REMOVING, removal = RequestOutcome.REQUESTED)
            save()
            history.record("remove_request", t)
            currentCoroutineContext().ensureActive()
            // Play Services tasks continue after await() is cancelled. Keep the replacement lock
            // until the actual task finishes, then propagate cancellation before another OS request.
            withContext(NonCancellable) { gateway.remove() }
            attempt = attempt.copy(phase = RegistrationPhase.REMOVED, removal = RequestOutcome.SUCCEEDED)
            save()
            history.record("remove_result", t, "succeeded")
            currentCoroutineContext().ensureActive()
            if (r.plan.regions.isNotEmpty()) {
                attempt = attempt.copy(phase = RegistrationPhase.ADDING, addition = RequestOutcome.REQUESTED)
                save()
                history.record("add_request", t, regionIds = attempt.regionIds)
                withContext(NonCancellable) { gateway.add(r.plan, attemptId) }
                attempt = attempt.copy(addition = RequestOutcome.SUCCEEDED, addCompletedAt = clock())
                currentCoroutineContext().ensureActive()
            }
            attempt = attempt.copy(phase = RegistrationPhase.REGISTERED, finishedAt = clock())
            save()
            history.record("registration_result", t, if (attempt.regionIds.isEmpty()) "empty_list_removed" else "succeeded", attempt.regionIds)
            SyncResult(r.plan, true, null, attemptId = attemptId)
        } catch (e: CancellationException) {
            attempt = attempt.copy(phase = RegistrationPhase.CANCELLED, error = "cancelled", finishedAt = clock())
            try { save() } catch (_: Exception) { store.invalidate("cancelled") }
            history.record("registration_result", t, "cancelled", attempt.regionIds)
            throw e
        } catch (e: Exception) {
            val failure = e as? RegistrationFailure ?: RegistrationFailure("state_or_platform_failure", true)
            val removing = attempt.phase == RegistrationPhase.REMOVING
            val adding = attempt.phase == RegistrationPhase.ADDING
            attempt = attempt.copy(phase = RegistrationPhase.FAILED, error = failure.reason, retryable = failure.retryable,
                removal = if (removing) RequestOutcome.FAILED else attempt.removal,
                addition = if (adding) RequestOutcome.FAILED else attempt.addition, finishedAt = clock())
            try { save() } catch (_: Exception) { store.invalidate("state_write_failed") }
            history.record(if (removing) "remove_result" else "registration_result", t, failure.reason, attempt.regionIds, code = failure.code)
            if (removing) history.record("registration_result", t, failure.reason, attempt.regionIds, code = failure.code)
            SyncResult(r.plan, false, failure.reason, failure.retryable, attemptId)
        }
    }
}

fun registrationErrorLabel(error: String?): String = when (error) {
    "location_permission" -> "위치 권한을 항상 허용으로 설정해 주세요"
    "location_unavailable" -> "Google 위치 정확도와 위치 설정을 확인해 주세요"
    "too_many_geofences", "too_many_pending_intents" -> "휴대폰의 지오펜스 등록 한도를 확인해 주세요"
    "boot", "app_update", "geofence_error" -> "감시 목록을 다시 등록해야 해요"
    "request_id_too_long" -> "저장 항목의 식별 정보가 너무 길어요. 항목을 확인해 주세요"
    "cancelled" -> "등록이 중단돼 현재 상태를 확인할 수 없어요"
    else -> "등록에 실패했어요. 잠시 후 다시 시도해 주세요"
}

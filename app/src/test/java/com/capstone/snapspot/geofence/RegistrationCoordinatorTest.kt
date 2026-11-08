package com.capstone.snapspot.geofence

import com.capstone.snapspot.core.Plan
import com.capstone.snapspot.core.Region
import com.capstone.snapspot.data.Repository
import com.capstone.snapspot.data.WindowBranch
import com.capstone.snapspot.data.WindowState
import com.capstone.snapspot.diagnostics.EventHistory
import com.capstone.snapspot.diagnostics.EventSink
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class RegistrationCoordinatorTest {
    @TempDir lateinit var dir: File
    private val target = "b|brand|42"
    private fun window(id: String = target) = WindowResult(
        Plan(listOf(Region(id, 37.5, 127.0, 100.0, true, false)), mapOf("brand" to 1)),
        WindowState(100, null, 90, mapOf("brand" to 1), mapOf(id to WindowBranch("지점", "brand", 37.5, 127.0, false)), 0),
    )
    private class Gateway : GeofenceGateway {
        var permission: RegistrationFailure? = null
        var removeFailure: Exception? = null
        var addFailure: Exception? = null
        var adds = 0
        var removes = 0
        var onRemove: suspend () -> Unit = {}
        var onAdd: suspend () -> Unit = {}
        override fun permissionFailure() = permission
        override suspend fun remove() { removes++; onRemove(); removeFailure?.let { throw it } }
        override suspend fun add(plan: Plan, attemptId: String) { adds++; onAdd(); addFailure?.let { throw it } }
    }
    private fun coordinator(store: RegistrationStore, gateway: Gateway, history: EventHistory = EventHistory()) =
        RegistrationCoordinator(store, gateway, Repository(dir)::saveWindow, history) { 200 }

    @Test fun `add failure after removal is persisted and cannot make worker succeed`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        val sync = coordinator(store, gateway)
        assertTrue(sync.sync(Trace(reason = "ui")) { window("old") }.registered)
        gateway.addFailure = RegistrationFailure("platform_temporary", true, 13)
        val failed = sync.sync(Trace(reason = "refresh_exit")) { window() }
        assertFalse(failed.registered)
        val latest = RegistrationStore(dir).state.value.latest!!
        assertEquals(RegistrationPhase.FAILED, latest.phase)
        assertEquals(RequestOutcome.SUCCEEDED, latest.removal)
        assertEquals(RequestOutcome.FAILED, latest.addition)
        assertEquals(listOf(target), latest.regionIds)
        assertNull(latest.addCompletedAt)
        assertFalse(latest.confirmed)
        assertTrue(store.state.value.previous!!.confirmed)
        assertEquals(WorkOutcome.RETRY, registrationWorkOutcome(failed.registered, failed.retryable, 0))
        assertEquals(WorkOutcome.FAILURE, registrationWorkOutcome(failed.registered, failed.retryable, 3))
    }

    @Test fun `remove failure does not add and marks old monitoring uncertain`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        val sync = coordinator(store, gateway)
        sync.sync(Trace()) { window("old") }
        gateway.removeFailure = RegistrationFailure("platform_temporary", true)
        val failed = sync.sync(Trace()) { window() }
        assertFalse(failed.registered)
        assertEquals(1, gateway.adds)
        assertEquals(RequestOutcome.FAILED, store.state.value.latest!!.removal)
        assertEquals(RequestOutcome.NOT_REQUESTED, store.state.value.latest!!.addition)
        assertFalse(store.state.value.latest!!.confirmed)
    }

    @Test fun `permission failure is actionable without retry or OS mutation`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway().apply { permission = RegistrationFailure("location_permission", false) }
        val failed = coordinator(store, gateway).sync(Trace()) { window() }
        assertEquals(WorkOutcome.FAILURE, registrationWorkOutcome(failed.registered, failed.retryable, 0))
        assertEquals("location_permission", store.state.value.latest!!.error)
        assertEquals(0, gateway.removes)
        assertEquals(0, gateway.adds)
    }

    @Test fun `initial enter finds metadata before add finishes and successful time is separate`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        gateway.onAdd = {
            val pending = RegistrationStore(dir).state.value.latest!!
            assertEquals(RegistrationPhase.ADDING, pending.phase)
            assertFalse(pending.confirmed)
            assertNull(pending.addCompletedAt)
            assertEquals("지점", Repository(dir).window.value!!.branches[target]!!.name)
            assertEquals(pending.id, store.resolve(target)?.id)
            assertEquals("지점", store.branchName(target, pending.id))
        }
        assertTrue(coordinator(store, gateway).sync(Trace()) { window() }.registered)
        assertEquals(100L, store.state.value.latest!!.window.at)
        assertEquals(200L, store.state.value.latest!!.addCompletedAt)
        assertTrue(RegistrationStore(dir).state.value.latest!!.confirmed)
    }

    @Test fun `old events during removal use old metadata rather than the new plan`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        val sync = coordinator(store, gateway)
        sync.sync(Trace()) { window() }
        val oldId = store.state.value.latest!!.id
        gateway.onRemove = {
            assertEquals(oldId, store.resolve(target)!!.id)
            assertEquals("지점", store.branchName(target, oldId))
        }
        sync.sync(Trace()) { window() }
        assertNotEquals(oldId, store.resolve(target)!!.id)
    }

    @Test fun `retry replaces the failed target with its own IDs and result`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway().apply { addFailure = RegistrationFailure("platform_temporary", true) }
        val sync = coordinator(store, gateway)
        val first = sync.sync(Trace(reason = "refresh_exit")) { window("first") }
        gateway.addFailure = null
        val next = sync.sync(Trace(reason = "refresh_exit", retry = 1)) { window("next") }
        assertTrue(next.registered)
        assertNotEquals(first.attemptId, next.attemptId)
        assertEquals(listOf("next"), RegistrationStore(dir).state.value.latest!!.regionIds)
        assertEquals(1, store.state.value.latest!!.retry)
        assertEquals(WorkOutcome.SUCCESS, registrationWorkOutcome(next.registered, next.retryable, 1))
    }

    @Test fun `cancellation propagates and no success survives`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway().apply { addFailure = CancellationException("stop") }
        try { coordinator(store, gateway).sync(Trace()) { window() }; fail<Unit>("expected cancellation") }
        catch (_: CancellationException) { }
        assertEquals(RegistrationPhase.CANCELLED, RegistrationStore(dir).state.value.latest!!.phase)
        assertEquals(RequestOutcome.SUCCEEDED, store.state.value.latest!!.removal)
        assertFalse(store.state.value.latest!!.confirmed)
    }

    @Test fun `history failure cannot stop remove or add`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        val history = EventHistory(EventSink { throw java.io.IOException("full") })
        assertTrue(coordinator(store, gateway, history).sync(Trace()) { window() }.registered)
        assertEquals(1, gateway.removes)
        assertEquals(1, gateway.adds)
    }

    @Test fun `incomplete state and reboot never report currently registered`() = runTest {
        val store = RegistrationStore(dir, bootCount = 1)
        val gateway = Gateway()
        coordinator(store, gateway).sync(Trace()) { window() }
        assertTrue(RegistrationStore(dir, bootCount = 1).state.value.latest!!.confirmed)
        assertFalse(RegistrationStore(dir, bootCount = 2).state.value.latest!!.confirmed)
        store.save(store.state.value.copy(latest = store.state.value.latest!!.copy(phase = RegistrationPhase.ADDING)))
        assertFalse(RegistrationStore(dir, bootCount = 1).state.value.latest!!.confirmed)
    }

    @Test fun `UI and worker replacements do not interleave remove and add`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        val sync = coordinator(store, gateway)
        val sequence = mutableListOf<String>()
        gateway.onRemove = { sequence += "remove" }
        gateway.onAdd = { kotlinx.coroutines.yield(); sequence += "add" }
        listOf(async { sync.sync(Trace()) { window("one") } }, async { sync.sync(Trace()) { window("two") } }).awaitAll()
        assertEquals(listOf("remove", "add", "remove", "add"), sequence)
    }
    @Test fun `OS request identity restores logical ID and exact generation even after later retries`() = runTest {
        val request = osRequestId("older-attempt", target)
        assertEquals(ReceivedRegion(target, "older-attempt"), receivedRegion(request))
        assertEquals(ReceivedRegion(target, null), receivedRegion(target))
        assertNotEquals(osRequestId("one", target), osRequestId("two", target))
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        val tooLong = coordinator(store, gateway).sync(Trace()) { window("x".repeat(100)) }
        assertFalse(tooLong.registered)
        assertFalse(tooLong.retryable)
        assertEquals(0, gateway.removes)
    }

    @Test fun `OS error received during add cannot be overwritten by later add completion`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        gateway.onAdd = { store.invalidate("geofence_error") }
        val result = coordinator(store, gateway).sync(Trace()) { window() }
        assertFalse(result.registered)
        assertFalse(RegistrationStore(dir).state.value.latest!!.confirmed)
        assertEquals("geofence_error", result.error)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `cancelled remove finishes before the next replacement can start`() = runTest {
        val store = RegistrationStore(dir)
        val gateway = Gateway()
        val sync = coordinator(store, gateway)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val sequence = mutableListOf<String>()
        gateway.onRemove = {
            sequence += "remove-start"
            if (gateway.removes == 1) { started.complete(Unit); finish.await() }
            sequence += "remove-end"
        }
        gateway.onAdd = { sequence += "add" }
        val first = launch { sync.sync(Trace()) { window("one") } }
        started.await()
        first.cancel()
        val second = async { sync.sync(Trace()) { window("two") } }
        runCurrent()
        val beforeCompletion = gateway.removes
        finish.complete(Unit)
        first.join()
        assertTrue(second.await().registered)
        assertEquals(1, beforeCompletion, "next remove must wait for the OS task, even after cancellation")
        assertEquals(listOf("remove-start", "remove-end", "remove-start", "remove-end", "add"), sequence)
        assertEquals(listOf("two"), store.state.value.latest!!.regionIds)
    }

}

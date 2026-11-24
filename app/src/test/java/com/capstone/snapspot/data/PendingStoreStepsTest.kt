package com.capstone.snapspot.data

import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.PendingAlert
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PendingStoreStepsTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `a pending file written before steps existed still loads, without a step window`() = runTest {
        File(dir, "pending.json").writeText("""[{"regionId":"p1","group":"p1","latitude":37.0,"longitude":127.0,"since":1000}]""")
        val p = PendingStore(dir).all().single()
        assertEquals("p1", p.regionId)
        assertNull(p.stepBase)
        assertNull(p.stepAt)
        assertNull(p.stepCheckAt)
    }

    @Test
    fun `a first step check that is waiting survives a restart`() = runTest {
        PendingStore(dir).add(PendingAlert("p1", "p1", 37.0, 127.0, NOW, stepBase = 100, stepAt = NOW, stepCheckAt = NOW + 60_000))
        assertEquals(NOW + 60_000, PendingStore(dir).all().single().stepCheckAt)
    }

    @Test
    fun `replace swaps in a new step window and survives a restart`() = runTest {
        val store = PendingStore(dir)
        val old = PendingAlert("p1", "p1", 37.0, 127.0, NOW, stepBase = 100, stepAt = NOW)
        store.add(old)
        store.replace(old, old.copy(stepBase = 400, stepAt = NOW + 60_000))
        val reloaded = PendingStore(dir).all().single()
        assertEquals(400L, reloaded.stepBase)
        assertEquals(NOW + 60_000, reloaded.stepAt)
    }

    @Test
    fun `replace leaves a hold that is gone or changed alone`() = runTest {
        val store = PendingStore(dir)
        val old = PendingAlert("p1", "p1", 37.0, 127.0, NOW, stepBase = 100, stepAt = NOW)
        store.add(old)
        store.remove(listOf(old))
        store.replace(old, old.copy(stepBase = 400))
        assertEquals(emptyList<PendingAlert>(), store.all())
    }
}

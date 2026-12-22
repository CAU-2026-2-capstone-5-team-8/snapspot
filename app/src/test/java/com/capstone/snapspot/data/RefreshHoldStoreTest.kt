package com.capstone.snapspot.data

import com.capstone.snapspot.core.HoldFix
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.PendingReplan
import com.capstone.snapspot.core.RefreshHold
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class RefreshHoldStoreTest {
    @TempDir
    lateinit var dir: File

    private val hold = RefreshHold(startedAt = NOW, planAt = NOW - 300_000, last = HoldFix(37.5447, 127.0582, 12f, NOW, 5_000_000))

    @Test
    fun `a hold is read back after a restart and gone once cleared`() = runTest {
        assertNull(RefreshHoldStore(dir).get())
        RefreshHoldStore(dir).set(hold)
        assertEquals(hold, RefreshHoldStore(dir).get())
        val later = hold.copy(last = hold.last.copy(timeMs = NOW + 60_000))
        RefreshHoldStore(dir).set(later)
        assertEquals(later, RefreshHoldStore(dir).get())
        RefreshHoldStore(dir).clear()
        assertNull(RefreshHoldStore(dir).get())
        RefreshHoldStore(dir).clear() // nothing left to clear
        assertNull(RefreshHoldStore(dir).get())
    }

    @Test
    fun `a re-plan waiting for the network is kept, and a file from before it reads as none waiting`() = runTest {
        val waiting = hold.copy(replan = PendingReplan(hold.last.copy(timeMs = NOW + 60_000), since = NOW + 60_000, tries = 1))
        RefreshHoldStore(dir).set(waiting)
        assertEquals(waiting, RefreshHoldStore(dir).get())
        // refresh_hold.json as the first version of the hold wrote it, with no "replan".
        File(dir, "refresh_hold.json").writeText(
            """{"startedAt":$NOW,"planAt":${NOW - 300_000},"last":{"latitude":37.5447,"longitude":127.0582,"accuracyM":12.0,"timeMs":$NOW,"elapsedMs":5000000}}""",
        )
        assertEquals(hold, RefreshHoldStore(dir).get())
    }

    @Test
    fun `exclusive blocks run one at a time and can read and write the hold inside`() = runTest {
        val store = RefreshHoldStore(dir)
        val order = mutableListOf<String>()
        val first = launch {
            store.exclusive {
                order.add("first in")
                delay(1_000) // the second block tries to start meanwhile
                store.set(hold)
                order.add("first out")
            }
        }
        val second = launch {
            store.exclusive {
                order.add("second in")
                order.add(if (store.get() == hold) "saw the hold" else "saw nothing")
                store.clear()
                order.add("second out")
            }
        }
        joinAll(first, second)
        assertEquals(listOf("first in", "first out", "second in", "saw the hold", "second out"), order)
        assertNull(store.get())
        assertEquals(42, store.exclusive { 42 })
    }

    @Test
    fun `an unreadable file reads as no hold, and the next hold replaces it`() = runTest {
        val file = File(dir, "refresh_hold.json")
        file.writeText("""{"startedAt":$NOW,"planAt":""") // cut off in the middle
        assertNull(RefreshHoldStore(dir).get())
        file.writeText("")
        assertNull(RefreshHoldStore(dir).get())
        file.writeText("""{"startedAt":$NOW}""") // no plan and no position: not a hold
        assertNull(RefreshHoldStore(dir).get())
        RefreshHoldStore(dir).set(hold)
        assertEquals(hold, RefreshHoldStore(dir).get())
    }

    @Test
    fun `a file with only the required fields, or with fields this version does not know, still reads`() = runTest {
        val file = File(dir, "refresh_hold.json")
        val bare = HoldFix(37.5447, 127.0582)
        // A position with no accuracy and no times, and a waiting re-plan without its count of tries.
        file.writeText(
            """{"startedAt":$NOW,"planAt":${NOW - 300_000},"last":{"latitude":37.5447,"longitude":127.0582},"replan":{"at":{"latitude":37.55,"longitude":127.06},"since":${NOW + 60_000}}}""",
        )
        assertEquals(
            RefreshHold(NOW, NOW - 300_000, bare, PendingReplan(HoldFix(37.55, 127.06), since = NOW + 60_000, tries = 0)),
            RefreshHoldStore(dir).get(),
        )
        // Nulls written out, as this version writes them, and fields a later version might add.
        file.writeText(
            """{"startedAt":$NOW,"planAt":${NOW - 300_000},"last":{"latitude":37.5447,"longitude":127.0582,"accuracyM":null,"timeMs":null,"elapsedMs":null,"provider":"gps"},"replan":null,"note":"later"}""",
        )
        assertEquals(RefreshHold(NOW, NOW - 300_000, bare), RefreshHoldStore(dir).get())
    }

    @Test
    fun `a block that throws, or is cancelled holding or waiting for the turn, leaves the turn free`() = runTest {
        val store = RefreshHoldStore(dir)
        val thrown = runCatching { store.exclusive<Unit> { throw IllegalStateException("boom") } }
        assertTrue(thrown.isFailure)
        assertEquals(1, store.exclusive { 1 })
        // A worker stopped while it holds the turn, and one stopped while it still waits for it.
        val holding = launch { store.exclusive { delay(60_000) } }
        var ran = false
        val waiting = launch { store.exclusive { ran = true } }
        delay(1_000) // both have started: one is inside its block, the other waits
        waiting.cancel()
        holding.cancel()
        joinAll(holding, waiting)
        assertFalse(ran)
        assertEquals(2, store.exclusive { 2 })
        assertNull(store.get())
    }
}

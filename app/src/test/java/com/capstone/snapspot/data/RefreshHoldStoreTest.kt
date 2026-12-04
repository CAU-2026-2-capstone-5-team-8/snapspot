package com.capstone.snapspot.data

import com.capstone.snapspot.core.HoldFix
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.RefreshHold
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
}

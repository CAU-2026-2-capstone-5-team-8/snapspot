package com.capstone.snapspot.data

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.TimedPos
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LastFixStoreTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `swap returns the previous position, also after a restart`() = runTest {
        val first = TimedPos(Coords(37.0, 127.0), NOW)
        val second = TimedPos(Coords(37.1, 127.1), NOW + 60_000)

        assertNull(LastFixStore(dir).swap(first))
        assertEquals(first, LastFixStore(dir).swap(second))
        assertEquals(second, LastFixStore(dir).swap(first))
    }
}

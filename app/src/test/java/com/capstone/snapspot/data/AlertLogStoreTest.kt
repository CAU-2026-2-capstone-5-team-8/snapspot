package com.capstone.snapspot.data

import com.capstone.snapspot.core.AlertRecord
import com.capstone.snapspot.core.DAILY_WINDOW_MS
import com.capstone.snapspot.core.NOW
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AlertLogStoreTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `a log written before the urgent allowance existed still loads, as normal alerts`() = runTest {
        File(dir, "alert_log.json").writeText("""[{"at":$NOW,"latitude":37.5,"longitude":127.0}]""")
        val record = AlertLogStore(dir).all().single()
        assertEquals(false, record.urgent)
        assertEquals(37.5, record.latitude)
    }

    @Test
    fun `a log without the kind of alert reads as coupon alerts, and the place kind is kept across a restart`() = runTest {
        File(dir, "alert_log.json").writeText("""[{"at":$NOW,"latitude":37.5,"longitude":127.0,"urgent":false}]""")
        assertEquals(false, AlertLogStore(dir).all().single().place)
        AlertLogStore(dir).add(AlertRecord(NOW + 1000, 37.5, 127.0, place = true))
        assertEquals(listOf(false, true), AlertLogStore(dir).all().map { it.place })
    }

    @Test
    fun `the urgent flag is kept across a restart`() = runTest {
        AlertLogStore(dir).add(AlertRecord(NOW, 37.5, 127.0, urgent = true))
        assertEquals(true, AlertLogStore(dir).all().single().urgent)
    }

    @Test
    fun `records survive a restart`() = runTest {
        AlertLogStore(dir).add(AlertRecord(NOW, 37.5, 127.0))
        AlertLogStore(dir).add(AlertRecord(NOW + 1000))
        val all = AlertLogStore(dir).all()
        assertEquals(listOf(NOW, NOW + 1000), all.map { it.at })
        assertEquals(37.5, all.first().latitude)
        assertEquals(null, all.last().position)
    }

    @Test
    fun `records older than a day are dropped as new ones come in`() = runTest {
        val store = AlertLogStore(dir)
        store.add(AlertRecord(NOW))
        store.add(AlertRecord(NOW + DAILY_WINDOW_MS - 1))
        assertEquals(2, store.all().size)
        store.add(AlertRecord(NOW + DAILY_WINDOW_MS))
        assertEquals(listOf(NOW + DAILY_WINDOW_MS - 1, NOW + DAILY_WINDOW_MS), store.all().map { it.at })
    }
}

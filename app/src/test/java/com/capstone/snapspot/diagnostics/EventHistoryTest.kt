package com.capstone.snapspot.diagnostics

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EventHistoryTest {
    @TempDir lateinit var dir: File

    @Test fun `concurrent writes are complete parseable records that survive reopening`() {
        val history = EventHistory(JsonlEventSink(dir), wall = { 100 }, elapsed = { 20 }, bootCount = 2)
        val pool = Executors.newFixedThreadPool(8)
        try {
            (1..200).map { n -> pool.submit { history.record("test", Trace(eventId = n.toString())) } }.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
        val records = File(dir, "events.jsonl").readLines().map { Json.decodeFromString<HistoryEvent>(it) }
        assertEquals(200, records.size)
        assertEquals(200, records.map { it.trace.eventId }.distinct().size)
        assertTrue(records.all { it.version == 1 && it.timeMs == 100L && it.elapsedMs == 20L && it.bootCount == 2 })
        EventHistory(JsonlEventSink(dir)).record("reopened")
        assertEquals(201, File(dir, "events.jsonl").readLines().size)
    }

    @Test fun `rotation bounds both files and does not split JSON lines`() {
        val limit = 1200L
        val history = EventHistory(JsonlEventSink(dir, limit))
        repeat(30) { history.record("rotation", Trace(eventId = "$it")) }
        val files = dir.listFiles()!!.toList()
        assertEquals(setOf("events.jsonl", "events.previous.jsonl"), files.map { it.name }.toSet())
        assertTrue(files.all { it.length() <= limit })
        files.flatMap { it.readLines() }.forEach { Json.decodeFromString<HistoryEvent>(it) }
        assertEquals("29", Json.decodeFromString<HistoryEvent>(File(dir, "events.jsonl").readLines().last()).trace.eventId)
    }

    @Test fun `unwritable history is best effort and disabled history creates no files`() {
        val blocker = File(dir, "not-a-directory").apply { writeText("x") }
        assertDoesNotThrow { EventHistory(JsonlEventSink(blocker)).record("event") }
        assertDoesNotThrow { EventHistory(EventSink { throw java.io.IOException("full") }).record("event") }
        EventHistory().record("release_noop")
        assertEquals(listOf("not-a-directory"), dir.listFiles()!!.map { it.name })
    }
    @Test fun `a torn last line is recovered before the next event`() {
        val history = EventHistory(JsonlEventSink(dir))
        history.record("before")
        File(dir, "events.jsonl").appendText("{unfinished")
        history.record("after")
        val records = File(dir, "events.jsonl").readLines().map { Json.decodeFromString<HistoryEvent>(it) }
        assertEquals(listOf("before", "after"), records.map { it.type })
    }

    @Test fun `malformed diagnostic location never prevents worker payload processing`() {
        assertNull(decodeLocationEvidence("broken"))
        assertNull(encodeLocationEvidence(LocationEvidence(Double.NaN, 127.0)))
        val known = LocationEvidence(37.5, 127.0, 100, 10, 5f, null)
        assertEquals(known, decodeLocationEvidence(encodeLocationEvidence(known)))
    }

}

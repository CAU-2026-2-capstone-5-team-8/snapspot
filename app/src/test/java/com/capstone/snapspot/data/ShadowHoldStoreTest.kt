package com.capstone.snapspot.data

import com.capstone.snapspot.core.NOW
import com.capstone.snapspot.core.PendingAlert
import com.capstone.snapspot.core.motion.ShadowBook
import com.capstone.snapspot.core.motion.ShadowVariantBook
import com.capstone.snapspot.diagnostics.Trace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** shadow/holds.json: every variant's shadow holds in one file, changed under one lock. */
class ShadowHoldStoreTest {
    @TempDir
    lateinit var dir: File

    private val file get() = File(File(dir, "shadow"), "holds.json")

    /** A held alert with every field set, its trace included. */
    private val full = PendingAlert(
        "b|key|7", "key", 37.5, 127.0, NOW - 1_000,
        Trace(
            attemptId = "attempt", eventId = "event", regionId = "b|key|7", reason = "geofence", retry = 2,
            workerId = "worker", variant = "hybrid", motion = "steps=4321;counting=61s",
        ),
        stepBase = 4321, stepAt = NOW - 1_000, stepCheckAt = NOW + 59_000,
    )

    /** One with nothing but what a held alert must have. */
    private val bare = PendingAlert("p1", "p1", 37.1, 127.1, NOW)

    private val book = ShadowBook(
        variants = mapOf(
            "steps60" to ShadowVariantBook(listOf(full, bare), dueAt = NOW + 59_000),
            "activity" to ShadowVariantBook(listOf(bare)),
            "hybrid" to ShadowVariantBook(dueAt = NOW),
        ),
        workAt = NOW + 59_000,
    )

    private fun held(group: String) = PendingAlert(group, group, 37.0, 127.0, NOW)

    /** The book with one more hold for a variant, written out by hand so that this test needs none of the book's rules. */
    private fun ShadowBook.plusHold(variantId: String, p: PendingAlert): ShadowBook {
        val v = variants[variantId] ?: ShadowVariantBook()
        return copy(variants = variants + (variantId to v.copy(holds = v.holds + p)))
    }

    private fun ShadowBook.count() = variants.values.sumOf { it.holds.size }

    @Test
    fun `creating the store, and reading from it, makes no file and no folder`() = runTest {
        val store = ShadowHoldStore(dir)
        assertTrue(dir.list().orEmpty().isEmpty())
        assertEquals(ShadowBook(), store.read())
        assertFalse(File(dir, "shadow").exists())
        assertTrue(dir.list().orEmpty().isEmpty())
    }

    @Test
    fun `the book is kept in shadow holds json and is still there when the store is opened again`() = runTest {
        ShadowHoldStore(dir).update { book }
        assertTrue(file.isFile)
        assertEquals(listOf("holds.json"), File(dir, "shadow").list().orEmpty().toList()) // no temporary file left behind
        assertEquals(book, ShadowHoldStore(dir).read())
    }

    @Test
    fun `a book with held alerts and their traces reads back the same`() = runTest {
        val store = ShadowHoldStore(dir)
        store.update { book }
        val read = ShadowHoldStore(dir).read()
        assertEquals(book, read)
        assertEquals(full, read.variants.getValue("steps60").holds.first())
        assertEquals(full.trace, read.variants.getValue("steps60").holds.first().trace)
        assertEquals(bare, read.variants.getValue("activity").holds.single())
        assertEquals(NOW + 59_000, read.variants.getValue("steps60").dueAt)
        assertEquals(null, read.variants.getValue("activity").dueAt)
        assertEquals(NOW, read.variants.getValue("hybrid").dueAt)
        assertEquals(NOW + 59_000, read.workAt)
    }

    @Test
    fun `an update gives the book before and after, and the next one starts from there`() = runTest {
        val store = ShadowHoldStore(dir)
        val first = store.update { it.plusHold("steps60", held("a")) }
        assertEquals(ShadowBook(), first.first)
        assertEquals(ShadowBook().plusHold("steps60", held("a")), first.second)
        assertEquals(first.second, store.read())

        val second = store.update { it.plusHold("activity", held("b")).copy(workAt = NOW) }
        assertEquals(first.second, second.first)
        assertEquals(first.second.plusHold("activity", held("b")).copy(workAt = NOW), second.second)
        assertEquals(second.second, store.read())
        assertEquals(second.second, ShadowHoldStore(dir).read())
    }

    @Test
    fun `an update that changes nothing writes nothing`() = runTest {
        val store = ShadowHoldStore(dir)
        val (before, after) = store.update { it }
        assertEquals(ShadowBook(), before)
        assertEquals(ShadowBook(), after)
        assertFalse(file.exists())

        store.update { book }
        val written = file.readText()
        val stamp = file.lastModified()
        val same = store.update { it.copy() }
        assertEquals(book, same.first)
        assertEquals(book, same.second)
        assertEquals(written, file.readText())
        assertEquals(stamp, file.lastModified())
    }

    @Test
    fun `updates made at the same time all land`() = runTest {
        val store = ShadowHoldStore(dir)
        val variants = listOf("steps60", "activity", "activity-poll", "hybrid")
        val n = 40
        val results = (0 until n).map { i ->
            async(Dispatchers.Default) { store.update { it.plusHold(variants[i % variants.size], held("g$i")) } }
        }.awaitAll()

        val read = ShadowHoldStore(dir).read()
        assertEquals(n, read.count())
        assertEquals((0 until n).map { "g$it" }.toSet(), read.variants.values.flatMap { it.holds }.map { it.group }.toSet())
        for (v in variants) assertEquals(n / variants.size, read.variants[v]?.holds?.size, v)
        // Each update started from what the one before it had written: none was lost, none saw a half-made book.
        assertEquals((0 until n).toList(), results.map { it.first.count() }.sorted())
        for ((before, after) in results) assertEquals(before.count() + 1, after.count())
    }

    @Test
    fun `a file that cannot be read is an empty book, and the next update starts over`() = runTest {
        for ((name, text) in listOf("cut" to "{\"variants\":{\"steps60\":{\"holds\":[{\"regionId\":", "empty" to "", "list" to "[]", "words" to "not json")) {
            val sub = File(dir, name)
            File(sub, "shadow").mkdirs()
            File(File(sub, "shadow"), "holds.json").writeText(text)
            val store = ShadowHoldStore(sub)
            assertEquals(ShadowBook(), store.read(), name)

            val (before, after) = store.update { it.plusHold("steps60", held("a")) }
            assertEquals(ShadowBook(), before, name)
            assertEquals(after, ShadowHoldStore(sub).read(), name)
            assertEquals(listOf("a"), ShadowHoldStore(sub).read().variants.getValue("steps60").holds.map { it.group }, name)
        }
    }

    @Test
    fun `keys in the file that this build does not know are passed over`() = runTest {
        File(dir, "shadow").mkdirs()
        file.writeText("""{"variants":{"steps60":{"holds":[],"dueAt":5,"gone":true}},"workAt":7,"alsoGone":"x"}""")
        assertEquals(ShadowBook(mapOf("steps60" to ShadowVariantBook(dueAt = 5)), workAt = 7), ShadowHoldStore(dir).read())
    }

    @Test
    fun `clearing gives back what was there and leaves an empty book`() = runTest {
        val store = ShadowHoldStore(dir)
        store.update { book }
        assertEquals(book, store.clear())
        assertEquals(ShadowBook(), store.read())
        assertEquals(ShadowBook(), ShadowHoldStore(dir).read())
        // Nothing left to give back the second time.
        assertEquals(ShadowBook(), store.clear())
        // And the store goes on working.
        store.update { it.plusHold("hybrid", held("a")) }
        assertEquals(ShadowBook().plusHold("hybrid", held("a")), ShadowHoldStore(dir).read())
    }

    @Test
    fun `clearing a store that never held anything gives an empty book`() = runTest {
        assertEquals(ShadowBook(), ShadowHoldStore(dir).clear())
        assertEquals(ShadowBook(), ShadowHoldStore(dir).read())
    }
}

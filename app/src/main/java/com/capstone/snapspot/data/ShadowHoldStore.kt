package com.capstone.snapspot.data

import com.capstone.snapspot.core.motion.ShadowBook
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * shadow/holds.json: every variant's shadow holds in one file (`core/motion/ShadowHolds.kt`), debug builds only.
 * Kept out of [Repository] on purpose (a debug record, not the data contract), and out of `pending.json`: these are
 * never alerted. Like the real holds it stores where the held place is, and nothing else about a position.
 *
 * Every change is read, change, write under one lock, so a geofence entry adding a hold and a recheck committing its
 * pass cannot overwrite each other. Creating the store touches no file.
 */
class ShadowHoldStore(dir: File) {
    private val lock = Mutex()
    private val file = JsonFile(File(File(dir, "shadow"), "holds.json"), ShadowBook.serializer())

    /** The book as stored; an empty one when there is no file or it cannot be read. */
    suspend fun read(): ShadowBook = lock.withLock { file.read() ?: ShadowBook() }

    /**
     * Applies `change` to the stored book and writes the result (nothing is written when it changes nothing).
     * Returns the book before and after. `change` must be quick and must not suspend, lock or wait for anything.
     */
    suspend fun update(change: (ShadowBook) -> ShadowBook): Pair<ShadowBook, ShadowBook> = lock.withLock {
        val before = file.read() ?: ShadowBook()
        val after = change(before)
        if (after != before) file.write(after)
        before to after
    }

    /** Empties the book and returns what was in it. */
    suspend fun clear(): ShadowBook = lock.withLock {
        val before = file.read() ?: ShadowBook()
        if (before != ShadowBook()) file.write(ShadowBook())
        before
    }
}

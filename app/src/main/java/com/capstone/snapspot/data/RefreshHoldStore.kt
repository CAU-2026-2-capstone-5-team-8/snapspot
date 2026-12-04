package com.capstone.snapspot.data

import com.capstone.snapspot.core.RefreshHold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A re-plan held while the user moves fast (refresh_hold.json), or nothing. Kept out of [Repository], like
 * [LastFixStore]: background bookkeeping, not the team's data contract.
 */
class RefreshHoldStore(dir: File) {
    /** Guards each file access; taken only briefly, never across a caller's work. */
    private val lock = Mutex()

    /**
     * Held by [exclusive] across a whole read → decide → re-plan or save → schedule. Geofence workers run side by side,
     * so a leaving event and the check could otherwise both decide on one hold. Separate from [lock], so [get], [set]
     * and [clear] work inside [exclusive].
     */
    private val turn = Mutex()
    private val path = File(dir, "refresh_hold.json")
    private val file = JsonFile(path, RefreshHold.serializer())

    suspend fun get(): RefreshHold? = lock.withLock { file.read() }

    suspend fun set(h: RefreshHold) = lock.withLock { file.write(h) }

    /** No hold: the file is removed, which reads back as null. */
    suspend fun clear() = lock.withLock { withContext(Dispatchers.IO) { path.delete(); Unit } }

    /** Runs `block` with no other [exclusive] block running. Not re-entrant: do not call it again inside `block`. */
    suspend fun <T> exclusive(block: suspend () -> T): T = turn.withLock { block() }
}

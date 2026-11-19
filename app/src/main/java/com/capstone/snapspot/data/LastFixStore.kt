package com.capstone.snapspot.data

import com.capstone.snapspot.core.TimedPos
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * The position of the last geofence event (last_fix.json). Wi-Fi and cell fixes carry no speed, so
 * the next event works one out from the distance since this one. Kept out of [Repository], like
 * [PendingStore]: background bookkeeping, not the team's data contract.
 */
class LastFixStore(dir: File) {
    private val lock = Mutex()
    private val file = JsonFile(File(dir, "last_fix.json"), TimedPos.serializer())

    /** Stores `now` and returns what was stored before. */
    suspend fun swap(now: TimedPos): TimedPos? = lock.withLock {
        val old = file.read()
        file.write(now)
        old
    }
}

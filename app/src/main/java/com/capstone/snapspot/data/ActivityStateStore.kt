package com.capstone.snapspot.data

import com.capstone.snapspot.core.motion.MotionReading
import com.capstone.snapspot.core.motion.MotionState
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File

/**
 * The last state the OS reported (or a debug button set): `sinceMs` when it began, `seenMs` when it was last
 * confirmed, and the state it replaced.
 */
@Serializable
data class ActivityState(
    val state: MotionState,
    val sinceMs: Long,
    val seenMs: Long,
    val previous: MotionState? = null,
    val source: String = "os",
)

/**
 * motion_activity.json: the OS tells the app when the state changes, so the app keeps the latest one for the
 * moment a geofence is entered. Kept out of [Repository] on purpose (background bookkeeping, not the data contract).
 *
 * `name`: the file. The state kept from transition reports is the default one; the state kept from the one-minute
 * reports has a file of its own ([POLL_FILE]), so that asking the OS for both kinds does not let a minute report
 * refresh, or replace, what the transition variants read.
 */
class ActivityStateStore(dir: File, name: String = TRANSITIONS_FILE) {
    private val lock = Mutex()
    private val file = JsonFile(File(dir, name), ActivityState.serializer())

    suspend fun current(): ActivityState? = lock.withLock { file.read() }

    /** The same state again only refreshes `seenMs`; a different one becomes current and the old one is remembered. */
    suspend fun record(state: MotionState, atMs: Long, source: String = "os") = lock.withLock {
        if (state == MotionState.UNKNOWN) return@withLock
        val cur = file.read()
        file.write(
            if (cur != null && cur.state == state) cur.copy(seenMs = maxOf(cur.seenMs, atMs), source = source)
            else ActivityState(state, sinceMs = atMs, seenMs = atMs, previous = cur?.state, source = source),
        )
    }

    /** The reading for a variant, aged against `now`; empty when nothing was ever reported. */
    suspend fun reading(now: Long): MotionReading {
        val s = current() ?: return MotionReading()
        return MotionReading(
            activity = s.state, activityAgeMs = (now - s.seenMs).coerceAtLeast(0),
            previousActivity = s.previous, sinceChangeMs = (now - s.sinceMs).coerceAtLeast(0),
        )
    }

    companion object {
        const val TRANSITIONS_FILE = "motion_activity.json"
        const val POLL_FILE = "motion_activity_poll.json"
    }
}

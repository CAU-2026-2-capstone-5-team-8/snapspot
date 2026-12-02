package com.capstone.snapspot.data

import com.capstone.snapspot.core.AlertRecord
import com.capstone.snapspot.core.pruneAlertLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * Where and when alerts were really posted (alert_log.json), for the daily cap, the minimum gap and the
 * region limit. Kept out of [Repository], like [PendingStore]: background bookkeeping, not the team's
 * data contract. Records older than a day are dropped as new ones are written.
 */
class AlertLogStore(dir: File) {
    private val lock = Mutex()
    private val file = JsonFile(File(dir, "alert_log.json"), ListSerializer(AlertRecord.serializer()))

    suspend fun all(): List<AlertRecord> = lock.withLock { file.read().orEmpty() }

    suspend fun add(record: AlertRecord) = lock.withLock {
        file.write(pruneAlertLog(file.read().orEmpty(), record.at) + record)
    }

    /** Forgets every posted alert, so the daily cap, the gap and the region limit count from zero (설정 > 관리자). */
    suspend fun clear() = lock.withLock { file.write(emptyList()) }
}

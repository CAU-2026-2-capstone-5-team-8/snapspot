package com.capstone.snapspot.data

import kotlinx.serialization.Serializable
import java.io.File

/** The last day (YYYY-MM-DD) the morning alert was posted. */
@Serializable
data class MorningRecord(val day: String)

/**
 * Keeps the morning alert to one a day (morning_alert.json), whatever runs its work twice: a restart, a clock that was
 * set back. Kept out of [Repository], like [AlertLogStore].
 */
class MorningStore(dir: File) {
    private val file = JsonFile(File(dir, "morning_alert.json"), MorningRecord.serializer())

    suspend fun lastDay(): String? = file.read()?.day

    suspend fun posted(day: String) = file.write(MorningRecord(day))
}

package com.capstone.snapspot.data

import com.capstone.snapspot.core.DISLIKE_DAYS
import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.TasteDislike
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * "별로예요" taps on taste suggestions (taste-dislikes.json), kept on the phone only. Entries older
 * than [DISLIKE_DAYS] are dropped when the next one is written. Not part of the team's data contract.
 */
class TasteDislikes(dir: File) {
    private val lock = Mutex()
    private val file = JsonFile(File(dir, "taste-dislikes.json"), ListSerializer(TasteDislike.serializer()))
    private var mem: List<TasteDislike>? = null

    private suspend fun load(): List<TasteDislike> = mem ?: file.read().orEmpty().also { mem = it }

    suspend fun all(): List<TasteDislike> = lock.withLock { load() }

    /** Records a dislike of [s]; a second tap on the same place only moves its date. */
    suspend fun add(s: Suggestion, now: Long): List<TasteDislike> = lock.withLock {
        val cutoff = now - DISLIKE_DAYS * 24L * 3600 * 1000
        val next = load().filter { it.at >= cutoff && it.kakaoId != s.kakaoId } + TasteDislike(s.kakaoId, s.path, now)
        mem = next
        file.write(next)
        next
    }
}

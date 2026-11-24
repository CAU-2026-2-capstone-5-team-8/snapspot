package com.capstone.snapspot.data

import com.capstone.snapspot.core.Suggestion
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.recentDislikes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * "별로예요" taps on taste suggestions (taste-dislikes.json), kept on the phone only. Entries older
 * than [com.capstone.snapspot.core.DISLIKE_DAYS] are dropped when the next one is written. Published as a
 * [StateFlow], so taking one back in the settings reaches the suggestions at once. Not part of the team's data contract.
 */
class TasteDislikes(dir: File) {
    private val lock = Mutex()
    private val file = JsonFile(File(dir, "taste-dislikes.json"), ListSerializer(TasteDislike.serializer()))
    private val _state = MutableStateFlow(file.readNow().orEmpty())
    val state: StateFlow<List<TasteDislike>> = _state.asStateFlow()

    fun all(): List<TasteDislike> = state.value

    private suspend fun edit(f: (List<TasteDislike>) -> List<TasteDislike>): List<TasteDislike> = lock.withLock {
        val next = f(_state.value)
        file.write(next)
        _state.value = next
        next
    }

    /** Records a dislike of [s]; a second tap on the same place only moves its date. */
    suspend fun add(s: Suggestion, now: Long): List<TasteDislike> =
        edit { list -> recentDislikes(list, now).filter { it.kakaoId != s.kakaoId } + TasteDislike(s.kakaoId, s.path, now, s.name) }

    /** Takes one place's dislike back. */
    suspend fun remove(kakaoId: String) = edit { list -> list.filter { it.kakaoId != kakaoId } }

    suspend fun clear() = edit { emptyList() }
}

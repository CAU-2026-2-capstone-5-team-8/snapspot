package com.capstone.snapspot.data

import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.Suggestion
import kotlinx.serialization.Serializable
import java.io.File

/** [Suggestion] as stored; core's type stays free of serialization. */
@Serializable
internal data class StoredSuggestion(
    val kakaoId: String,
    val name: String,
    val category: String,
    val path: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val placeUrl: String? = null,
    val meters: Double,
    val like: List<String> = emptyList(),
    val shared: String = "",
) {
    fun toSuggestion() = Suggestion(kakaoId, name, category, path, address, latitude, longitude, placeUrl, meters, like, shared)
}

internal fun Suggestion.stored() = StoredSuggestion(kakaoId, name, category, path, address, latitude, longitude, placeUrl, meters, like, shared)

@Serializable
internal data class SuggestionSnapshot(val list: List<StoredSuggestion>, val at: Coords? = null)

/**
 * The app's last taste suggestions (taste-suggestions.json), so the 동네 widget can show them without a request of its
 * own. Kept on the phone only; not part of the team's data contract.
 */
class SuggestionCache(dir: File) {
    private val file = JsonFile(File(dir, "taste-suggestions.json"), SuggestionSnapshot.serializer())

    /** [at]: where the suggestions were looked up. */
    suspend fun save(list: List<Suggestion>, at: Coords?) = file.write(SuggestionSnapshot(list.map { it.stored() }, at))

    /** Blocking read, for the widget's background work. Empty when nothing was saved or the file is unreadable. */
    fun read(): List<Suggestion> = file.readNow()?.list.orEmpty().map { it.toSuggestion() }

    /** Where the cached suggestions were looked up, when known. */
    fun readAt(): Coords? = file.readNow()?.at
}

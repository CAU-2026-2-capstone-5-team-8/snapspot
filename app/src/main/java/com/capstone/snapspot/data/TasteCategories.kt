package com.capstone.snapspot.data

import com.capstone.snapspot.core.TasteSave
import com.capstone.snapspot.core.model.Place
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Kakao category paths of saved places by place id (kakao-categories.json), for taste suggestions.
 * Looked up once per place; "" marks a place Kakao did not have, so it is not asked again.
 * Not part of the team's data contract (Place keeps its short category).
 */
class TasteCategories(dir: File) {
    private val lock = Mutex()
    private val file = JsonFile(File(dir, "kakao-categories.json"), MapSerializer(String.serializer(), String.serializer()))
    private var mem: MutableMap<String, String>? = null

    private suspend fun load(): MutableMap<String, String> = mem ?: file.read().orEmpty().toMutableMap().also { mem = it }

    /** Remembers a path already known, e.g. for a place saved from a suggestion. */
    suspend fun put(placeId: String, path: String) = lock.withLock {
        val m = load()
        m[placeId] = path
        file.write(m.toMap())
    }

    /**
     * Each place with its Kakao path, asking [lookup] for places not seen before. A failed lookup
     * (offline) is not remembered; the short category stands in until the next try.
     */
    suspend fun saves(places: List<Place>, lookup: suspend (Place) -> String?): List<TasteSave> = lock.withLock {
        val m = load()
        var changed = false
        for (p in places) {
            if (p.id in m) continue
            val path = try {
                lookup(p)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            m[p.id] = path.orEmpty()
            changed = true
        }
        val ids = places.map { it.id }.toSet()
        if (m.keys.retainAll(ids)) changed = true
        if (changed) file.write(m.toMap())
        places.map { p -> TasteSave(p, m[p.id]?.ifEmpty { null } ?: p.category) }
    }
}

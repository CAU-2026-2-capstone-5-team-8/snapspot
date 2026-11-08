package com.capstone.snapspot.data

import com.capstone.snapspot.core.TasteSave
import com.capstone.snapspot.core.model.Place
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** Kakao lookups sent together when filling in saved places' paths. */
private const val LOOKUPS_AT_ONCE = 8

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
     * Each place with its Kakao path, asking [lookup] for places not seen before (all at once). A failed
     * lookup (offline) is not remembered; the short category stands in until the next try.
     */
    suspend fun saves(places: List<Place>, lookup: suspend (Place) -> String?): List<TasteSave> = lock.withLock {
        val m = load()
        var changed = false
        // At most LOOKUPS_AT_ONCE requests in flight, so a long list does not burst Kakao.
        val found = places.filter { it.id !in m }.chunked(LOOKUPS_AT_ONCE).flatMap { chunk ->
            coroutineScope {
                chunk.map { p ->
                    async {
                        try {
                            p.id to lookup(p).orEmpty()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }
        for ((id, path) in found) {
            m[id] = path
            changed = true
        }
        val ids = places.map { it.id }.toSet()
        if (m.keys.retainAll(ids)) changed = true
        if (changed) file.write(m.toMap())
        places.map { p -> TasteSave(p, m[p.id]?.ifEmpty { null } ?: p.category) }
    }
}

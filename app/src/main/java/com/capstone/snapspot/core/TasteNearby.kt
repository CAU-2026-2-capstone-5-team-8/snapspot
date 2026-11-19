/** Nearby places that match the user's taste: Kakao search around them, ranked by category on the phone (core/TasteCategory.kt). */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Place
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Below this many saved places there is no taste to speak of. */
const val MIN_TASTE_SAVES = 3

/** How far around the user to look for suggestions. */
const val TASTE_RADIUS_M = 1000

/** Kakao category groups worth visiting: café, restaurant, culture (exhibitions, theaters), sights. */
val TASTE_CATEGORIES = listOf("CE7", "FD6", "CT1", "AT4")

/** One Kakao page per category (15 places), about the candidate count measured in docs/recommend/taste.md. */
private const val TASTE_PAGE_SIZE = 15

/**
 * At most this many suggestions of one kind (Kakao's last level) when variety is asked for. Off in
 * the app: in docs/recommend/taste-live.md it lowered the blind-judged fit (a third kind is usually a worse fit).
 */
const val TASTE_SAME_KIND = 2

/**
 * The first [limit] of [ranked], taking at most [perKind] of one kind while others are left; when
 * there are not enough other kinds, the rest fill up in order.
 */
fun <T> varied(ranked: List<T>, limit: Int, perKind: Int = TASTE_SAME_KIND, kind: (T) -> String): List<T> {
    val picked = mutableListOf<T>()
    val count = HashMap<String, Int>()
    for (x in ranked) {
        if (picked.size == limit) break
        val k = kind(x)
        if ((count[k] ?: 0) < perKind) {
            picked += x
            count[k] = (count[k] ?: 0) + 1
        }
    }
    for (x in ranked) if (picked.size < limit && x !in picked) picked += x
    return ranked.filter { it in picked }
}

/** [ranked] with places past the [perKind]-th of their kind moved to the end, so they come only when nothing else is left. */
fun <T> variedOrder(ranked: List<T>, perKind: Int = TASTE_SAME_KIND, kind: (T) -> String): List<T> {
    val count = HashMap<String, Int>()
    val (first, rest) = ranked.partition { x -> (count.merge(kind(x), 1, Int::plus) ?: 0) <= perKind }
    return first + rest
}

/** Keyword searches for the user's most saved kinds of place, on top of the category groups. */
const val TASTE_QUERIES = 3

/** A nearby place the user has not saved. [category] is Kakao's last level ("디저트카페"), [path] the whole path. */
data class Suggestion(
    val kakaoId: String,
    val name: String,
    val category: String,
    val path: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val placeUrl: String?,
    val meters: Double,
    /** The saved places it is most like (at most [LIKE_SAVES]), for the card's "저장한 찰스H, 르챔버와 같은 칵테일바예요". */
    val like: List<String> = emptyList(),
    /** The deepest Kakao level it shares with the first of [like] ("칵테일바", "한식"), or "" when only the top one. */
    val shared: String = "",
)

/** At most this many saved places are named in a suggestion's reason. */
const val LIKE_SAVES = 2

/** The saves most alike to [d] by category (all that tie for the best, the most recent first), at most [max]. */
fun likeSaves(d: KakaoDoc, saves: List<TasteSave>, max: Int = LIKE_SAVES): List<TasteSave> {
    val scored = saves.map { it to categorySimilarity(it.path, d.category_name) }.filter { it.second > 0.0 }
    val best = scored.maxOfOrNull { it.second } ?: return emptyList()
    return scored.filter { it.second >= best - 1e-9 }.sortedByDescending { it.first.place.createdAt }.take(max).map { it.first }
}

/** The deepest level two Kakao paths share from the top, past the top level: "칵테일바", "한식"; "" when they share less. */
fun sharedLevel(a: String, b: String): String {
    val x = categoryLevels(a)
    val n = x.zip(categoryLevels(b)).takeWhile { (p, q) -> p == q }.size
    return if (n >= 2) x[n - 1] else ""
}

/** Embeds texts. Only the embedding comparison in sim/ uses it; the app ranks by category on the phone. */
fun interface Embedder {
    suspend fun embed(texts: List<String>): List<FloatArray>
}

/** The text embedded for a saved place: name and short category, no memo (it did not help in docs/recommend/taste.md). */
fun savedTasteText(p: Place): String = tasteText(p.name, p.category)

/**
 * A saved place with its Kakao category path ("음식점 > 카페 > 테마카페 > 디저트카페"), or its short
 * category ("디저트") when Kakao did not have it.
 */
data class TasteSave(val place: Place, val path: String)

/** Ranks candidates against the user's saves, most alike first, with [Scored.lift] over the others. */
fun interface TasteScorer {
    suspend fun rank(saves: List<TasteSave>, candidates: List<KakaoDoc>): List<Scored<KakaoDoc>>
}

/** The app's scorer: Kakao category levels shared with the closest 3 saves, on the phone, no AI. */
val CategoryScorer = TasteScorer { saves, candidates ->
    rankByCategory(saves.map { it.path }, candidates.map { it to it.category_name })
}

/** Gemini embeddings of "name | category", closest 3 saves. Kept to compare against (docs/recommend/taste-live.md). */
class EmbeddingScorer(private val embedder: Embedder) : TasteScorer {
    override suspend fun rank(saves: List<TasteSave>, candidates: List<KakaoDoc>): List<Scored<KakaoDoc>> {
        val savedTexts = saves.map { savedTasteText(it.place) }
        val vectors = embedder.embed(savedTexts + candidates.map { tasteText(it.place_name, it.category_name) })
        return rankByNearest(vectors.take(savedTexts.size), candidates.zip(vectors.drop(savedTexts.size)), k = TASTE_NEAREST_K)
    }
}

/**
 * The deepest level of a save's category, for keyword searches ("음식점 > 술집 > 칵테일바" → "칵테일바").
 * Kakao's "제과,베이커리" searches better as "제과 베이커리".
 */
private fun searchWord(path: String): String? = categoryLevels(path).lastOrNull()?.replace(",", " ")?.takeIf { it.isNotBlank() && it != "기타" }

/**
 * The user's most saved kinds of place ("칵테일바", "디저트카페"), most frequent first, for keyword
 * searches around them. The nearest 15 restaurants rarely include a bar or a dessert shop; this
 * brings those in.
 */
fun tasteQueries(saves: List<TasteSave>, max: Int = TASTE_QUERIES): List<String> =
    saves.mapNotNull { searchWord(it.path) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(max).map { it.key }

/**
 * Kakao places around [here] worth suggesting: every [TASTE_CATEGORIES] group within [TASTE_RADIUS_M],
 * nearest first, plus keyword searches for [tasteQueries] when [byTaste], minus franchise branches and
 * places already saved. The requests go out together; results merge in the same order as one by one.
 */
suspend fun tasteCandidates(here: Coords, saves: List<TasteSave>, api: KakaoApi, byTaste: Boolean = true): List<KakaoDoc> {
    val seen = LinkedHashMap<String, KakaoDoc>()
    val around = mapOf(
        "x" to here.longitude.toString(),
        "y" to here.latitude.toString(),
        "radius" to TASTE_RADIUS_M.toString(),
        "size" to TASTE_PAGE_SIZE.toString(),
    )
    val pages = coroutineScope {
        val byCategory = TASTE_CATEGORIES.map { code -> async { api.category(around + mapOf("category_group_code" to code, "sort" to "distance")) } }
        val byKeyword = if (byTaste) tasteQueries(saves).map { q -> async { api.keyword(around + mapOf("query" to q)) } } else emptyList()
        (byCategory + byKeyword).awaitAll()
    }
    for (docs in pages) for (d in docs) seen.putIfAbsent(d.id, d)
    val saved = saves.map { it.place }
    return seen.values.filter { d -> !isFranchise(d) }.filter { d ->
        findDuplicatePlace(saved, d.place_name, d.id, Coords(d.y.toDouble(), d.x.toDouble())) == null
    }
}

/**
 * Up to [limit] nearby places that stand out against the other candidates by how alike they are to
 * one of the user's tastes (lift at least [minLift]); among equally alike places the nearer comes first.
 * Franchise saves do not count as taste; with fewer than [MIN_TASTE_SAVES] other saves there are no
 * suggestions. Each taste ([tasteGroups]) is ranked on its own saves and gets its share of the slots
 * ([tasteSlots]); [dislikes] push places and kinds down ([dislikeWeight]). No more than
 * [TASTE_SAME_KIND] of one kind when [vary] (off by default). [minSimilarity] drops places alike
 * only by a shared parent ("문화시설" for a gallery lover's theater). The default [scorer] runs on the phone.
 */
suspend fun suggestNearby(
    here: Coords,
    saves: List<TasteSave>,
    api: KakaoApi,
    scorer: TasteScorer = CategoryScorer,
    limit: Int = 3,
    minLift: Double = 0.5,
    minSimilarity: Double = 0.0,
    byTaste: Boolean = true,
    vary: Boolean = false,
    dislikes: List<TasteDislike> = emptyList(),
): List<Suggestion> {
    val own = tasteSaves(saves)
    if (own.size < MIN_TASTE_SAVES) return emptyList()
    val candidates = tasteCandidates(here, own, api, byTaste)
    return pickSuggestions(here, own, candidates, scorer, limit, minLift, minSimilarity, vary, dislikes)
}

/** The saves taste is worked out from: all but franchise branches ([isFranchiseSave]). */
fun tasteSaves(saves: List<TasteSave>): List<TasteSave> = saves.filterNot { isFranchiseSave(it) }

/**
 * [suggestNearby] after the Kakao requests: the picks from [candidates] for [saves] (already without
 * franchise saves). Runs again on its own when the user taps "별로예요", with no new request.
 */
suspend fun pickSuggestions(
    here: Coords,
    saves: List<TasteSave>,
    candidates: List<KakaoDoc>,
    scorer: TasteScorer = CategoryScorer,
    limit: Int = 3,
    minLift: Double = 0.5,
    minSimilarity: Double = 0.0,
    vary: Boolean = false,
    dislikes: List<TasteDislike> = emptyList(),
): List<Suggestion> {
    if (saves.size < MIN_TASTE_SAVES || candidates.isEmpty()) return emptyList()
    fun at(d: KakaoDoc) = Coords(d.y.toDouble(), d.x.toDouble())
    val tastes = tasteGroups(saves).take(MAX_TASTES).ifEmpty { listOf(Taste("", saves)) }
    val perTaste = tastes.map { t ->
        // Which places fit comes from the plain scores; dislikes only push places down the order.
        // A taste only takes places of its own kind: once its 한식 places run out, a bar that shares
        // just "음식점" must not fill its slot; the slot goes to another taste instead.
        val fit = scorer.rank(t.saves, candidates)
            .filter { it.lift >= minLift && it.similarity >= minSimilarity }
            .filter { t.family.isEmpty() || tasteFamily(it.item.category_name) == t.family }
            .filter { parkWeight(it.item) > 0.0 } // playgrounds and corner plazas are not suggested
            .filter { !notExhibit(it.item) } // nor kids' play rooms and studios filed as 미술관
            // A science hall or a cultural center is no stand-in for a gallery: with no culture place
            // of a saved kind near, the slot goes to another taste or stays empty.
            .filter { !looseCulture(it.item, saves) }
        val stand = reweighed(fit) { dislikeWeight(it, dislikes) * parkWeight(it) }
            // Ties: the more specific Kakao kind first ("디저트카페" before a plain "카페", which is what
            // Kakao calls any coffee shop), then the nearer place.
            .sortedWith(
                compareByDescending<Scored<KakaoDoc>> { Math.round(it.similarity * 1e6) }
                    .thenByDescending { categoryLevels(it.item.category_name).size }
                    .thenBy { distanceMeters(here, at(it.item)) },
            )
            .map { it.item }
        if (vary) variedOrder(stand) { categoryLevels(it.category_name).lastOrNull().orEmpty() } else stand
    }
    // With more than one taste a loose match does not get a slot: the other tastes take it. In the
    // teammate test (docs/recommend/taste-team.md) both people passed over the 고깃집 a 곰탕 taste got that way.
    val maxLoose = if (tastes.size > 1) 0 else MAX_LOOSE
    return pickByTaste(perTaste, limit, loose = { looseMatch(it, saves) }, maxLoose = maxLoose).map { d ->
        val like = likeSaves(d, saves)
        Suggestion(
            kakaoId = d.id,
            name = d.place_name,
            category = categoryLevels(d.category_name).lastOrNull().orEmpty(),
            path = d.category_name,
            address = d.road_address_name.ifEmpty { d.address_name },
            latitude = at(d).latitude,
            longitude = at(d).longitude,
            placeUrl = d.place_url.ifEmpty { null },
            meters = distanceMeters(here, at(d)),
            like = like.map { it.place.name },
            shared = like.firstOrNull()?.let { sharedLevel(it.path, d.category_name) }.orEmpty(),
        )
    }
}

/**
 * The Kakao category path of a saved place: a keyword search for its name around it, taking the
 * entry with its Kakao id, or else one with the same name within 50m. Null when Kakao has neither.
 */
suspend fun kakaoPathOf(p: Place, api: KakaoApi): String? {
    val docs = api.keyword(
        mapOf(
            "query" to p.name,
            "x" to p.longitude.toString(),
            "y" to p.latitude.toString(),
            "radius" to "300",
            "size" to "5",
        ),
    )
    val hit = docs.firstOrNull { p.kakaoId != null && it.id == p.kakaoId }
        ?: docs.firstOrNull { findDuplicatePlace(listOf(p), it.place_name, null, Coords(it.y.toDouble(), it.x.toDouble())) != null }
    return hit?.category_name?.takeIf { it.isNotBlank() }
}

/**
 * A franchise branch: Kakao puts the brand as the last category level ("… > 커피전문점 > 메가MGC커피")
 * and the branch name starts with it ("메가MGC커피 성수역점"). Chains are what gifticons are for; taste
 * suggestions are for places like the ones the user saved by hand.
 */
fun isFranchise(d: KakaoDoc): Boolean = isFranchise(d.place_name, d.category_name)

/** [isFranchise] by name and Kakao path, for a saved place as well as a Kakao result. */
fun isFranchise(name: String, path: String): Boolean {
    val levels = categoryLevels(path)
    val last = levels.lastOrNull()?.takeIf { levels.size >= 3 } ?: return false
    // A generic kind is not a brand: "냉면왕" under "음식점 > 한식 > 냉면" is not a chain.
    if (last in KindTable.kinds) return false
    val brand = last.replace(" ", "")
    return brand.length >= 2 && name.replace(" ", "").startsWith(brand)
}

/** The place saved from a suggestion: no screenshot, the usual 200m alert radius. */
fun placeFromSuggestion(s: Suggestion, id: String, now: Long, radius: Int = 200): Place = Place(
    id = id,
    name = s.name,
    address = s.address,
    category = s.category.ifEmpty { "기타" },
    note = "",
    endDate = null,
    latitude = s.latitude,
    longitude = s.longitude,
    radius = radius,
    imageUri = null,
    kakaoId = s.kakaoId,
    placeUrl = s.placeUrl,
    createdAt = now,
)

/**
 * Splitting the user's saves into tastes, and the "별로예요" feedback on suggestions.
 *
 * Someone who saves dessert cafés, galleries and gukbap places has three tastes. Ranking all saves
 * together let the strongest one take every slot (in docs/recommend/taste-live.md the dessert + bar user got
 * only bars in 13 of 13 neighborhoods), so each taste is ranked on its own saves and gets its share.
 */
package com.capstone.snapspot.core

import kotlinx.serialization.Serializable

/**
 * The taste a save belongs to, from its Kakao path: the second level for restaurants ("한식", "술집"),
 * with cafés and snacks (bakeries) as one "카페·디저트" taste, and the top level for the rest
 * ("문화,예술", "여행"). A short category from a save Kakao did not have maps onto the same names.
 * Null for "기타" or no category.
 */
fun tasteFamily(path: String): String? {
    val lv = categoryLevels(path)
    if (lv.isEmpty()) return null
    if (lv.size == 1 && lv[0] !in TOP_LEVELS) {
        return when (lv[0]) {
            "카페", "디저트" -> CAFE_DESSERT
            "전시" -> "문화,예술"
            "관광", "공원" -> "여행"
            "기타" -> null
            else -> lv[0]
        }
    }
    if (lv[0] == "음식점" && lv.size >= 2) return if (lv[1] in setOf("카페", "간식")) CAFE_DESSERT else lv[1]
    return lv[0]
}

private const val CAFE_DESSERT = "카페·디저트"

/** At most this many tastes share the suggestions (one slot each with three). */
const val MAX_TASTES = 3

/** One of the user's tastes: its name ([tasteFamily]) and the saves in it, most recent first. */
data class Taste(val family: String, val saves: List<TasteSave>)

/**
 * The user's tastes, most saved first (ties: the one saved most recently). A taste needs two saves,
 * so one odd save (a convenience store among bars) does not get a slot; when no taste has two,
 * every save counts as its own taste.
 */
fun tasteGroups(saves: List<TasteSave>): List<Taste> {
    val byFamily = saves.mapNotNull { s -> tasteFamily(s.path)?.let { it to s } }
        .groupBy({ it.first }, { it.second })
        .map { (f, list) -> Taste(f, list.sortedByDescending { it.place.createdAt }) }
    val real = byFamily.filter { it.saves.size >= 2 }.ifEmpty { byFamily }
    return real.sortedWith(compareByDescending<Taste> { it.saves.size }.thenByDescending { it.saves.first().place.createdAt })
}

/** How many of [limit] slots each of [count] tastes gets, the most saved first: 3 → [3], [2, 1], [1, 1, 1]. */
fun tasteSlots(count: Int, limit: Int): List<Int> {
    if (count <= 0) return emptyList()
    val n = minOf(count, limit)
    return List(n) { i -> limit / n + if (i < limit % n) 1 else 0 }
}

/** A franchise save (a Starbucks the user saved): not a taste, since chains are what gifticons are for. */
fun isFranchiseSave(s: TasteSave): Boolean = isFranchise(s.place.name, s.path)

/**
 * "별로예요" on a suggestion: the place and its Kakao path, and when. Kept on the phone for [DISLIKE_DAYS].
 * [name] is only for showing the record in the settings; ones written before it was kept read as blank.
 */
@Serializable
data class TasteDislike(val kakaoId: String, val path: String, val at: Long, val name: String = "")

/** A dislike stops counting after this many days; tastes change. */
const val DISLIKE_DAYS = 30

/** A disliked place keeps this share of its score: usually gone, back only when nothing else fits. */
const val DISLIKED_PLACE = 0.3

/** Each dislike of a kind (same Kakao path) takes this share off that kind, down to [DISLIKED_KIND_FLOOR]. */
const val DISLIKED_KIND_STEP = 0.85

/** A kind never drops below this share: disliking theaters a few times makes them rare, not banned. */
const val DISLIKED_KIND_FLOOR = 0.5

/** Dislikes younger than [DISLIKE_DAYS]. */
fun recentDislikes(all: List<TasteDislike>, now: Long): List<TasteDislike> {
    val cutoff = now - DISLIKE_DAYS * 24L * 3600 * 1000
    return all.filter { it.at >= cutoff }
}

/** Dislikes still in force: younger than [DISLIKE_DAYS], and not of a place the user has since saved. */
fun activeDislikes(all: List<TasteDislike>, saves: List<TasteSave>, now: Long): List<TasteDislike> {
    val saved = saves.mapNotNull { it.place.kakaoId }.toSet()
    return recentDislikes(all, now).filter { it.kakaoId !in saved }
}

/** The share of its score a candidate keeps after the user's [dislikes]: 1 with none. */
fun dislikeWeight(d: KakaoDoc, dislikes: List<TasteDislike>): Double {
    if (dislikes.isEmpty()) return 1.0
    val place = if (dislikes.any { it.kakaoId == d.id }) DISLIKED_PLACE else 1.0
    val sameKind = dislikes.count { it.path.isNotBlank() && it.path == d.category_name }
    var kind = 1.0
    repeat(sameKind) { kind *= DISLIKED_KIND_STEP }
    return place * maxOf(DISLIKED_KIND_FLOOR, kind)
}

/**
 * [scored] with each similarity times [weight], most similar first. The lift stays as it was: a
 * dislike orders places, it does not decide which places fit the taste. Working the lift out again
 * would let unrelated places in once the only bar nearby is disliked.
 */
fun <T> reweighed(scored: List<Scored<T>>, weight: (T) -> Double): List<Scored<T>> =
    scored.map { it.copy(similarity = it.similarity * weight(it.item)) }.sortedByDescending { it.similarity }

/**
 * At most this many [looseMatch] places among the suggestions of a user with one taste. Kakao files
 * 곰탕, 감자탕 and a barbecue place all under "음식점 > 한식", so with no 곰탕 place nearby any 한식
 * place scores as a near match; one is shown, and "별로예요" on it brings the next one. A user with
 * more than one taste gets none ([pickSuggestions]): their other tastes take the slot.
 */
const val MAX_LOOSE = 1

/** Kakao's kinds of exhibition venue, one kind for taste: a gallery lover likes a museum too. */
private val EXHIBITION = setOf("미술관", "전시관", "박물관", "기념관", "화랑", "갤러리", "전시")

/** The last level of a path, with every exhibition venue as "전시" ("문화,예술 > 문화시설 > 박물관" → "전시"). */
private fun kindOf(path: String): String? = categoryLevels(path).lastOrNull()?.let { if (it in EXHIBITION) "전시" else it }

/** A culture place (theater, cultural center) of a kind none of the user's culture saves is. */
fun looseCulture(d: KakaoDoc, saves: List<TasteSave>): Boolean {
    if (categoryLevels(d.category_name).firstOrNull() != "문화,예술") return false
    val kind = kindOf(d.category_name)
    val culture = saves.filter { tasteFamily(it.path) == "문화,예술" }
    return culture.none { kindOf(it.path) == kind } && bestCredit(d, culture) < LOOSE_CREDIT
}

/** [looseMeal] or [looseCulture]: shares only the parent kind with the user's saves. */
fun looseMatch(d: KakaoDoc, saves: List<TasteSave>): Boolean = looseMeal(d, saves) || looseCulture(d, saves)

/** Words in the names of places Kakao files as a 미술관 or 전시관 that are not shows: kids' play rooms, studios, classes. */
private val NOT_EXHIBIT_WORDS = listOf("놀자", "키즈", "어린이", "스튜디오", "학원", "체험", "공방", "교실")

/**
 * A place filed as an exhibition venue that is not one by its name: a kids' play room ("모래야놀자"),
 * a photo studio, or a 미술관 with branches ("성수미술관 연남점" is an art class), which a gallery
 * lover would not go out for. A gallery's branch stays ("롯데갤러리 잠실 에비뉴엘점").
 */
fun notExhibit(d: KakaoDoc): Boolean =
    kindOf(d.category_name) == "전시" &&
        (NOT_EXHIBIT_WORDS.any { it in d.place_name } || Regex("""미술관\s\S+점$""").containsMatchIn(d.place_name))

/** Words in the names of small parks (playgrounds, rest spots, Seoul's 마을마당 plazas), which Kakao files like 서울숲. */
private val SMALL_PARK_WORDS = listOf("어린이", "놀이터", "쉼터", "소공원", "쌈지", "마을마당")

/** A small park by its name: Kakao calls a playground and 서울숲 both "도시근린공원". */
fun smallPark(d: KakaoDoc): Boolean = "공원" in d.category_name && "대공원" !in d.place_name && SMALL_PARK_WORDS.any { it in d.place_name }

/** A small park keeps this share of its score: it comes after the real parks, and only when they run out. */
const val SMALL_PARK = 0.5

/** A kind at least this close to a saved one ([siblingCredit]) is a match, not loose: 국밥 or 해장국 for 곰탕. */
const val LOOSE_CREDIT = 0.5

/** How close [d]'s kind is to the closest of [saves]: 1 for the same path, part for alike siblings. */
private fun bestCredit(d: KakaoDoc, saves: List<TasteSave>): Double = saves.maxOfOrNull { siblingCredit(it.path, d.category_name) } ?: 0.0

/**
 * A meal place (a restaurant, not a café, bakery or bar) whose menu is unlike every saved one: not
 * the same path, and not a sibling the kind table calls alike (감자탕 or barbecue for 곰탕; 국밥 is fine).
 */
fun looseMeal(d: KakaoDoc, saves: List<TasteSave>): Boolean {
    val lv = categoryLevels(d.category_name)
    if (lv.size < 2 || lv[0] != "음식점" || lv[1] in setOf("카페", "간식", "술집")) return false
    return bestCredit(d, saves) < LOOSE_CREDIT
}

/**
 * Up to [limit] picks from per-taste rankings ([perTaste], the user's tastes in order) with the
 * slots of [tasteSlots]. A taste with too few places leaves its slots to the others in order.
 * Shown taking turns between tastes, so the first rows already show each. At most [maxLoose] picks
 * that are [loose].
 */
fun <T> pickByTaste(perTaste: List<List<T>>, limit: Int, loose: (T) -> Boolean = { false }, maxLoose: Int = MAX_LOOSE): List<T> {
    val slots = tasteSlots(perTaste.size, limit)
    val taken = perTaste.map { mutableListOf<T>() }
    val used = HashSet<T>()
    var looseTaken = 0
    fun take(i: Int): Boolean {
        val next = perTaste[i].firstOrNull { it !in used && (looseTaken < maxLoose || !loose(it)) } ?: return false
        if (loose(next)) looseTaken++
        used += next
        taken[i] += next
        return true
    }
    for (i in slots.indices) repeat(slots[i]) { take(i) }
    var progress = true
    while (used.size < limit && progress) {
        progress = false
        for (i in slots.indices) if (used.size < limit && take(i)) progress = true
    }
    val out = mutableListOf<T>()
    var row = 0
    while (out.size < used.size) {
        for (t in taken) t.getOrNull(row)?.let { out += it }
        row++
    }
    return out
}

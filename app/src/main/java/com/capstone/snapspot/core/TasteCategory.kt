/**
 * Taste from Kakao's category tree, worked out on the phone with no AI call.
 *
 * Kakao files every place under a path such as "음식점 > 카페 > 테마카페 > 디저트카페". Two places
 * are as alike as the levels they share from the top: a dessert café and another dessert café share
 * everything, a dessert café and a plain café share "음식점 > 카페", a dessert café and a bar only
 * "음식점". Compared in docs/recommend/taste.md and docs/recommend/taste-live.md against Gemini embeddings.
 */
package com.capstone.snapspot.core

/** "음식점 > 카페 > 디저트카페" → [음식점, 카페, 디저트카페]. */
fun categoryLevels(path: String): List<String> = path.split(">").map { it.trim() }.filter { it.isNotEmpty() }

/**
 * How alike two places are by category, 0 to 1. With full Kakao paths on both sides: the levels
 * they share from the top over the deeper path's length, plus part of a level for sibling kinds
 * that are alike ([kindCredit]: 국밥 for a saved 곰탕 place). When the saved side is only a short
 * category ("디저트", a place saved without a Kakao match), half credit if a candidate level
 * contains it or it contains a level ("디저트" ~ "디저트카페").
 */
fun categorySimilarity(saved: String, candidate: String): Double {
    val a = categoryLevels(saved)
    val b = categoryLevels(candidate)
    if (a.isEmpty() || b.isEmpty()) return 0.0
    if (a.size == 1 && a[0] !in TOP_LEVELS) {
        val word = a[0]
        return if (b.any { it.contains(word) || (it.length >= 2 && word.contains(it)) }) 0.5 else 0.0
    }
    val shared = a.zip(b).takeWhile { (x, y) -> x == y }.size
    // Siblings (곰탕 and 국밥 under "음식점 > 한식"): part credit for the last level by how alike
    // the kinds are (core/TasteKinds.kt), instead of none.
    val kind = if (a.size == b.size && shared == a.size - 1 && shared >= 2) kindCredit(a.dropLast(1).joinToString(" > "), a.last(), b.last()) else 0.0
    return (shared + kind) / maxOf(a.size, b.size)
}

/** Kakao's top levels, so a one-level path is told apart from a short category. */
internal val TOP_LEVELS = setOf("음식점", "문화,예술", "여행", "쇼핑", "가정,생활", "스포츠,레저", "교육,학문", "의료,건강", "서비스,산업", "교통,수송", "부동산", "금융,보험", "사회,공공기관")

/**
 * Every candidate scored by the mean category similarity to its [k] closest saved places, as
 * [rankByNearest] does with embeddings: a user who saves both dessert cafés and bars keeps both.
 */
fun <T> rankByCategory(saved: List<String>, candidates: List<Pair<T, String>>, k: Int = TASTE_NEAREST_K): List<Scored<T>> {
    if (saved.isEmpty() || candidates.isEmpty()) return emptyList()
    val take = k.coerceIn(1, saved.size)
    return ranked(candidates) { c -> saved.map { categorySimilarity(it, c) }.sortedDescending().take(take).average() }
}

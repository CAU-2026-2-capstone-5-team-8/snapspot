package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place

enum class MutedKind { PLACE, BRAND, BRANCH }

/** One thing whose alerts are off. [id]: a place id, a brand key or a branch region id ("b|<brandKey>|<kakaoId>"). */
data class MutedItem(val kind: MutedKind, val id: String, val name: String, val detail: String)

/**
 * Everything the user switched off, for the settings screen: places, then brands, then branches, by name.
 * A branch leaves the alert plan when the user moves away, so its name comes from [branchNames] (kept when it
 * was switched off) and then from [planNames] (the plan now). One switched off before names were kept, away
 * from here, is shown by its brand: it can still be switched back on.
 * An id with nothing saved behind it any more is left out: there is nothing to switch back on.
 */
fun mutedItems(
    places: List<Place>, coupons: List<Coupon>,
    mutedPlaces: Set<String>, mutedBrands: Set<String>, mutedBranches: Set<String>,
    branchNames: Map<String, String> = emptyMap(), planNames: Map<String, String> = emptyMap(),
): List<MutedItem> {
    val brands = coupons.sortedBy { it.createdAt }.associate { brandKey(it.brand) to it.brand }
    val place = places.filter { it.id in mutedPlaces }.map { MutedItem(MutedKind.PLACE, it.id, it.name, it.category) }
    val brand = mutedBrands.mapNotNull { key -> brands[key]?.let { MutedItem(MutedKind.BRAND, key, it, "기프티콘 · 모든 지점") } }
    val branch = mutedBranches.mapNotNull { id ->
        val b = brands[brandKeyOfRegion(id)] ?: return@mapNotNull null
        val name = listOf(branchNames[id], planNames[id]).firstOrNull { !it.isNullOrBlank() }
        MutedItem(MutedKind.BRANCH, id, name ?: "$b 지점", if (name != null) "기프티콘 · $b 지점" else "기프티콘 · 지점 이름을 몰라요")
    }
    return listOf(place, brand, branch).flatMap { list -> list.sortedWith(compareBy({ it.name }, { it.id })) }
}

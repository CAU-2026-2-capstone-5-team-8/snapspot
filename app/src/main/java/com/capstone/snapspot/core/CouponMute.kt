package com.capstone.snapspot.core

/** Per-brand coupon switch: a muted brand has no alerts at any of its branches (the keys are brandKey(brand), kept in Settings). */
fun isBrandMuted(brandKey: String, mutedBrands: Set<String>): Boolean = brandKey in mutedBrands

/** Per-branch coupon switch: a branch is quiet when it is muted itself or its whole brand is ([regionId] is "b|<brandKey>|<kakaoId>"). */
fun isBranchMuted(regionId: String, mutedBrands: Set<String>, mutedBranches: Set<String>): Boolean =
    regionId in mutedBranches || brandKeyOfRegion(regionId) in mutedBrands

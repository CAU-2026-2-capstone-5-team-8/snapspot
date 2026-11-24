package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MutedItemsTest {
    private val cafe = place(id = "p1")
    private val show = place(id = "p2")
    private val starbucks = coupon(brand = "스타벅스")
    private val key = brandKey("스타벅스")

    @Test
    fun `nothing switched off is an empty list`() {
        assertEquals(emptyList<MutedItem>(), mutedItems(listOf(cafe), listOf(starbucks), emptySet(), emptySet(), emptySet()))
    }

    @Test
    fun `places come first, then brands, then branches`() {
        val out = mutedItems(
            listOf(cafe, show), listOf(starbucks), setOf("p2"), setOf(key), setOf("b|$key|7"),
            branchNames = mapOf("b|$key|7" to "스타벅스 성수역점"),
        )
        assertEquals(listOf(MutedKind.PLACE, MutedKind.BRAND, MutedKind.BRANCH), out.map { it.kind })
        assertEquals(listOf("p2", key, "b|$key|7"), out.map { it.id })
        assertEquals("스타벅스", out[1].name)
        assertEquals("스타벅스 성수역점", out[2].name)
    }

    @Test
    fun `a branch that left the plan keeps the name it was switched off with`() {
        val id = "b|$key|7"
        val kept = mutedItems(emptyList(), listOf(starbucks), emptySet(), emptySet(), setOf(id), branchNames = mapOf(id to "스타벅스 성수역점"))
        assertEquals("스타벅스 성수역점", kept.single().name)
    }

    @Test
    fun `a branch switched off before names were kept is named by the plan, or else by its brand`() {
        val id = "b|$key|7"
        val planned = mutedItems(emptyList(), listOf(starbucks), emptySet(), emptySet(), setOf(id), planNames = mapOf(id to "스타벅스 뚝섬점"))
        assertEquals("스타벅스 뚝섬점", planned.single().name)
        val unknown = mutedItems(emptyList(), listOf(starbucks), emptySet(), emptySet(), setOf(id))
        assertEquals("스타벅스 지점", unknown.single().name)
        assertEquals(id, unknown.single().id, "it can still be switched back on")
    }

    @Test
    fun `an id with nothing saved behind it is left out`() {
        val out = mutedItems(listOf(cafe), listOf(starbucks), setOf("gone"), setOf("ghost"), setOf("b|ghost|1"))
        assertEquals(emptyList<MutedItem>(), out)
    }
}

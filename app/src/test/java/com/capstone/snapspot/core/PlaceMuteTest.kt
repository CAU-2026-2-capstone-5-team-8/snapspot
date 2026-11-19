package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaceMuteTest {
    private val a = place(id = "a")
    private val b = place(id = "b")
    private val c = place(id = "c")

    @Test
    fun `a place in the muted set is muted, any other is not`() {
        assertTrue(isMuted("a", setOf("a", "x")))
        assertFalse(isMuted("b", setOf("a", "x")))
    }

    @Test
    fun `nothing is muted when the set is empty`() {
        assertFalse(isMuted("a", emptySet()))
    }

    @Test
    fun `muted places are dropped and the order of the rest is kept`() {
        assertEquals(listOf("a", "c"), withoutMuted(listOf(a, b, c), setOf("b")).map { it.id })
    }

    @Test
    fun `an empty muted set returns every place`() {
        assertEquals(listOf("a", "b", "c"), withoutMuted(listOf(a, b, c), emptySet()).map { it.id })
    }

    @Test
    fun `muting every place leaves nothing, and ids that match no place change nothing`() {
        assertTrue(withoutMuted(listOf(a, b), setOf("a", "b")).isEmpty())
        assertEquals(listOf("a", "b"), withoutMuted(listOf(a, b), setOf("ghost")).map { it.id })
    }

    @Test
    fun `an empty list stays empty`() {
        assertTrue(withoutMuted(emptyList(), setOf("a")).isEmpty())
    }
}

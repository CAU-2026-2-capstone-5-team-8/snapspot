package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CouponMuteTest {
    private val star = brandKey("스타벅스")
    private val ediya = brandKey("이디야")
    private val s1 = "b|$star|1"
    private val s2 = "b|$star|2"
    private val e1 = "b|$ediya|1"

    @Test
    fun `a brand is muted only when its key is in the set`() {
        assertTrue(isBrandMuted(star, setOf(star)))
        assertFalse(isBrandMuted(ediya, setOf(star)))
    }

    @Test
    fun `a muted brand mutes every branch of it, and no branch of another brand`() {
        val brands = setOf(star)
        assertTrue(isBranchMuted(s1, brands, emptySet()))
        assertTrue(isBranchMuted(s2, brands, emptySet()))
        assertFalse(isBranchMuted(e1, brands, emptySet()))
    }

    @Test
    fun `a muted branch leaves its sibling branch and other brands alone`() {
        val branches = setOf(s1)
        assertTrue(isBranchMuted(s1, emptySet(), branches))
        assertFalse(isBranchMuted(s2, emptySet(), branches))
        assertFalse(isBranchMuted(e1, emptySet(), branches))
    }

    @Test
    fun `brand and branch mutes add up`() {
        assertTrue(isBranchMuted(s1, setOf(ediya), setOf(s1)))
        assertTrue(isBranchMuted(e1, setOf(ediya), setOf(s1)))
        assertFalse(isBranchMuted(s2, setOf(ediya), setOf(s1)))
    }

    @Test
    fun `empty sets mute nothing`() {
        assertFalse(isBrandMuted(star, emptySet()))
        assertFalse(isBranchMuted(s1, emptySet(), emptySet()))
    }
}

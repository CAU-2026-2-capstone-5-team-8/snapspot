package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BrightnessTest {
    /** What the window has when nothing overrides it (Android's `BRIGHTNESS_OVERRIDE_NONE`). */
    private val none = -1f

    @Test
    fun `one screen goes full and puts the old brightness back`() {
        val holds = BrightnessHolds()
        assertEquals(FULL_BRIGHTNESS, holds.hold(none))
        assertEquals(none, holds.release())
    }

    @Test
    fun `a coupon opened on top of another stays bright until the last one goes`() {
        val holds = BrightnessHolds()
        assertEquals(FULL_BRIGHTNESS, holds.hold(none))
        // The new screen sees the first one's full brightness; it must not keep that as the value to restore.
        assertNull(holds.hold(FULL_BRIGHTNESS))
        assertNull(holds.release()) // the screen underneath leaves: the new one stays bright
        assertEquals(none, holds.release()) // the last one leaves: back to what the window had
    }

    @Test
    fun `the order screens leave in does not matter`() {
        val holds = BrightnessHolds()
        holds.hold(0.4f)
        holds.hold(FULL_BRIGHTNESS)
        holds.hold(FULL_BRIGHTNESS)
        assertNull(holds.release())
        assertNull(holds.release())
        assertEquals(0.4f, holds.release())
    }

    @Test
    fun `a later hold saves the brightness again`() {
        val holds = BrightnessHolds()
        holds.hold(none)
        holds.release()
        assertEquals(FULL_BRIGHTNESS, holds.hold(0.4f))
        assertEquals(0.4f, holds.release())
    }

    @Test
    fun `a release without a hold changes nothing`() {
        val holds = BrightnessHolds()
        assertNull(holds.release())
        holds.hold(none)
        holds.release()
        assertNull(holds.release())
        // and the count did not go below zero: the next hold still goes full
        assertEquals(FULL_BRIGHTNESS, holds.hold(none))
    }
}

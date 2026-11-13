package com.capstone.snapspot.core.motion

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MotionVariantsTest {
    @Test fun `ids are unique and the default is on the list`() {
        val ids = MOTION_VARIANTS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(MOTION_VARIANT_DEFAULT in ids)
    }

    @Test fun `a release build always runs the default whatever is stored`() {
        for (v in MOTION_VARIANTS) assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId(v.id, debug = false))
        assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId(null, debug = false))
    }

    @Test fun `a debug build runs the stored variant, and the default for a missing or removed one`() {
        for (v in MOTION_VARIANTS) assertEquals(v.id, effectiveVariantId(v.id, debug = true))
        assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId(null, debug = true))
        assertEquals(MOTION_VARIANT_DEFAULT, effectiveVariantId("removed-variant", debug = true))
        assertEquals(MOTION_VARIANT_DEFAULT, validVariantId("removed-variant"))
    }

    @Test fun `OS activity types map to states, and doubtful or irrelevant ones to nothing`() {
        assertEquals(MotionState.VEHICLE, activityStateOf(0))
        assertEquals(MotionState.WALKING, activityStateOf(2))
        assertEquals(MotionState.WALKING, activityStateOf(7))
        assertEquals(MotionState.WALKING, activityStateOf(8))
        assertEquals(MotionState.STILL, activityStateOf(3))
        assertNull(activityStateOf(1)) // bicycle
        assertNull(activityStateOf(4)) // unknown
        assertNull(activityStateOf(5)) // tilting
        assertEquals(MotionState.VEHICLE, activityStateOf(0, confidence = 80))
        assertNull(activityStateOf(0, confidence = 50)) // 50 or less: another activity may be as likely
    }
}

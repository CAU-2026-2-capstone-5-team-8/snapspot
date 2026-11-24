package com.capstone.snapspot.data

import com.capstone.snapspot.core.motion.MOTION_VARIANT_DEFAULT
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SettingsMotionVariantTest {
    @TempDir lateinit var dir: File

    @Test fun `a new install uses the default variant`() =
        assertEquals(MOTION_VARIANT_DEFAULT, SettingsStore(dir).state.value.motionVariant)

    @Test fun `a chosen variant survives a restart`() = runTest {
        SettingsStore(dir).setMotionVariant("hybrid")
        assertEquals("hybrid", SettingsStore(dir).state.value.motionVariant)
    }

    @Test fun `a stored id of a removed variant reads as the default`() {
        File(dir, "settings.json").writeText("""{"regionHours":18,"introSeen":true,"motionVariant":"gone"}""")
        assertEquals(MOTION_VARIANT_DEFAULT, SettingsStore(dir).state.value.motionVariant)
    }

    @Test fun `an old settings file without the field still loads`() {
        File(dir, "settings.json").writeText("""{"regionHours":9,"introSeen":true}""")
        val s = SettingsStore(dir).state.value
        assertEquals(9, s.regionHours)
        assertEquals(MOTION_VARIANT_DEFAULT, s.motionVariant)
        assertEquals(true, s.stepCheckWhenBlocked)
        assertEquals(true, s.speedProbe)
        assertEquals(true, s.speedInJudgment)
    }

    @Test fun `measuring every arrival is on until it is switched off, and that survives a restart`() = runTest {
        assertEquals(true, SettingsStore(dir).state.value.stepCheckWhenBlocked)
        SettingsStore(dir).setStepCheckWhenBlocked(false)
        assertEquals(false, SettingsStore(dir).state.value.stepCheckWhenBlocked)
    }

    @Test fun `recording the speed after an arrival is on until it is switched off, and that survives a restart`() = runTest {
        assertEquals(true, SettingsStore(dir).state.value.speedProbe)
        SettingsStore(dir).setSpeedProbe(false)
        assertEquals(false, SettingsStore(dir).state.value.speedProbe)
    }

    @Test fun `using the GPS speed in the decision is on until it is switched off, and that survives a restart`() = runTest {
        assertEquals(true, SettingsStore(dir).state.value.speedInJudgment)
        SettingsStore(dir).setSpeedInJudgment(false)
        assertEquals(false, SettingsStore(dir).state.value.speedInJudgment)
    }

    @Test fun `recording all four variants is on until it is switched off, and that survives a restart`() = runTest {
        assertEquals(true, SettingsStore(dir).state.value.shadowVariants)
        SettingsStore(dir).setShadowVariants(false)
        assertEquals(false, SettingsStore(dir).state.value.shadowVariants)
    }

    @Test fun `an old settings file without the switch for all four variants reads it as on`() {
        File(dir, "settings.json").writeText("""{"regionHours":9,"introSeen":true,"motionVariant":"hybrid","speedProbe":false}""")
        val s = SettingsStore(dir).state.value
        assertEquals(true, s.shadowVariants)
        assertEquals("hybrid", s.motionVariant)
        assertEquals(false, s.speedProbe)
    }

    @Test fun `the switch for all four variants and the other debug switches do not move each other`() = runTest {
        val store = SettingsStore(dir)
        store.setShadowVariants(false)
        store.setSpeedProbe(false)
        store.setMotionVariant("activity-poll")
        var s = SettingsStore(dir).state.value
        assertEquals(false, s.shadowVariants)
        assertEquals(false, s.speedProbe)
        assertEquals(true, s.speedInJudgment)
        assertEquals(true, s.stepCheckWhenBlocked)
        assertEquals("activity-poll", s.motionVariant)

        store.setShadowVariants(true)
        assertEquals(true, store.state.value.shadowVariants) // the running app sees it at once
        s = SettingsStore(dir).state.value
        assertEquals(true, s.shadowVariants)
        assertEquals(false, s.speedProbe)
        assertEquals("activity-poll", s.motionVariant)
    }
}

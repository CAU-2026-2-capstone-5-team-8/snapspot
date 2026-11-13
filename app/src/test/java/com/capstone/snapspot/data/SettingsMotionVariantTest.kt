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
    }
}

package com.capstone.snapspot.data

import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class SettingsStoreTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `a new install starts with 18 hours and the explanation not yet seen`() {
        val s = SettingsStore(dir).state.value
        assertEquals(18, REGION_HOURS_DEFAULT)
        assertEquals(18, s.regionHours)
        assertFalse(s.introSeen)
    }

    @Test
    fun `a chosen time and the seen explanation survive a restart`() = runTest {
        SettingsStore(dir).update { it.copy(regionHours = 9, introSeen = true) }
        val reopened = SettingsStore(dir).state.value
        assertEquals(9, reopened.regionHours)
        assertTrue(reopened.introSeen)
    }

    @Test
    fun `the change is published at once to whoever watches the state`() = runTest {
        val store = SettingsStore(dir)
        store.setRegionHours(6)
        assertEquals(6, store.state.value.regionHours)
        store.markIntroSeen()
        assertTrue(store.state.value.introSeen)
        assertEquals(6, store.state.value.regionHours) // marking the explanation does not touch the time
    }

    @Test
    fun `a time outside 3 to 24 hours is brought back into range, when saved and when read`() = runTest {
        val store = SettingsStore(dir)
        store.setRegionHours(1)
        assertEquals(3, store.state.value.regionHours)
        store.setRegionHours(99)
        assertEquals(24, store.state.value.regionHours)
        File(dir, "settings.json").writeText("""{"regionHours":500,"introSeen":true}""")
        assertEquals(24, SettingsStore(dir).state.value.regionHours)
    }

    @Test
    fun `an unreadable file reads as the defaults instead of breaking the app`() {
        File(dir, "settings.json").writeText("not json {")
        val s = SettingsStore(dir).state.value
        assertEquals(18, s.regionHours)
        assertFalse(s.introSeen)
    }

    @Test
    fun `a file written before a new setting existed still loads`() {
        File(dir, "settings.json").writeText("""{"introSeen":true}""")
        val s = SettingsStore(dir).state.value
        assertTrue(s.introSeen)
        assertEquals(18, s.regionHours)
    }
}

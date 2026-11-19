package com.capstone.snapspot.data

import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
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
    fun `a new install starts with a cap of 3 alerts and a gap of 3 hours`() {
        val s = SettingsStore(dir).state.value
        assertEquals(3, DAILY_ALERT_CAP)
        assertEquals(3, GAP_HOURS_DEFAULT)
        assertEquals(3, s.dailyCap)
        assertEquals(3, s.gapHours)
    }

    @Test
    fun `a chosen cap and gap survive a restart and do not touch the other settings`() = runTest {
        val store = SettingsStore(dir)
        store.setRegionHours(9)
        store.setDailyCap(5)
        store.setGapHours(2)
        assertEquals(5, store.state.value.dailyCap) // published at once
        assertEquals(2, store.state.value.gapHours)
        val reopened = SettingsStore(dir).state.value
        assertEquals(5, reopened.dailyCap)
        assertEquals(2, reopened.gapHours)
        assertEquals(9, reopened.regionHours)
    }

    @Test
    fun `a cap outside 1 to 8 and a gap outside 1 to 6 hours are brought back into range, when saved and when read`() = runTest {
        val store = SettingsStore(dir)
        store.setDailyCap(0)
        assertEquals(1, store.state.value.dailyCap)
        store.setDailyCap(99)
        assertEquals(8, store.state.value.dailyCap)
        store.setGapHours(0)
        assertEquals(1, store.state.value.gapHours)
        store.setGapHours(99)
        assertEquals(6, store.state.value.gapHours)
        File(dir, "settings.json").writeText("""{"dailyCap":500,"gapHours":-3,"introSeen":true}""")
        val s = SettingsStore(dir).state.value
        assertEquals(8, s.dailyCap)
        assertEquals(1, s.gapHours)
        assertTrue(s.introSeen)
    }

    @Test
    fun `a file written before the cap and the gap existed loads with their defaults`() {
        File(dir, "settings.json").writeText("""{"regionHours":12,"introSeen":true,"spreadHintSeen":true}""")
        val s = SettingsStore(dir).state.value
        assertEquals(12, s.regionHours)
        assertTrue(s.introSeen)
        assertEquals(3, s.dailyCap)
        assertEquals(3, s.gapHours)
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

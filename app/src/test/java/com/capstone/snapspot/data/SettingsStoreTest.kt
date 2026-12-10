package com.capstone.snapspot.data

import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.DAILY_CAP_MAX
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.STAY_SET_MAX
import com.capstone.snapspot.core.STAY_SET_MIN
import com.capstone.snapspot.core.StayTimes
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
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
    fun `alerting while riding is off until the user switches it on, and stays on after a restart`() = runTest {
        assertFalse(SettingsStore(dir).state.value.alertWhileRiding)
        SettingsStore(dir).setAlertWhileRiding(true)
        assertTrue(SettingsStore(dir).state.value.alertWhileRiding)
    }

    @Test
    fun `stepper taps that arrive together each count, and stop at the top`() = runTest {
        // As SettingsViewModel.stepDailyCap does: the step is added to the stored value, not to the one on screen.
        val store = SettingsStore(dir)
        assertEquals(DAILY_ALERT_CAP, store.state.value.dailyCap)
        List(4) { launch { store.update { it.copy(dailyCap = it.dailyCap + 1) } } }.joinAll()
        assertEquals(DAILY_ALERT_CAP + 4, store.state.value.dailyCap)
        List(DAILY_CAP_MAX) { launch { store.update { it.copy(dailyCap = it.dailyCap + 1) } } }.joinAll()
        assertEquals(DAILY_CAP_MAX, store.state.value.dailyCap)
    }

    @Test
    fun `stays start at the defaults, survive a restart and stay in range`() = runTest {
        assertEquals(StayTimes(), SettingsStore(dir).state.value.stayTimes())
        SettingsStore(dir).update { it.copy(stayCafeMin = 60, stayBarMin = 500, stayMealMin = 5) }
        val reopened = SettingsStore(dir).state.value
        assertEquals(60, reopened.stayCafeMin)
        assertEquals(STAY_SET_MAX, reopened.stayBarMin)
        assertEquals(STAY_SET_MIN, reopened.stayMealMin)
    }

    @Test
    fun `a settings file from before the stays reads them as the defaults`() {
        File(dir, "settings.json").writeText("""{"regionHours":12,"introSeen":true}""")
        val s = SettingsStore(dir).state.value
        assertEquals(12, s.regionHours)
        assertEquals(StayTimes(), s.stayTimes())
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
    fun `the morning alert is on until it is switched off, for files from before it too`() = runTest {
        assertTrue(SettingsStore(dir).state.value.morningAlert)
        File(dir, "settings.json").writeText("""{"regionHours":9,"introSeen":true}""")
        val store = SettingsStore(dir)
        assertTrue(store.state.value.morningAlert)
        store.setMorningAlert(false)
        val reopened = SettingsStore(dir).state.value
        assertFalse(reopened.morningAlert)
        assertEquals(9, reopened.regionHours)
    }

    @Test
    fun `alert radius circles stay hidden until switched on, for files from before it too`() = runTest {
        File(dir, "settings.json").writeText("""{"regionHours":9,"introSeen":true}""")
        val store = SettingsStore(dir)
        assertFalse(store.state.value.showAlertRadius)
        store.setShowAlertRadius(true)
        val reopened = SettingsStore(dir).state.value
        assertTrue(reopened.showAlertRadius)
        assertEquals(9, reopened.regionHours)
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

    @Test
    fun `no place is muted on a new install`() {
        assertTrue(SettingsStore(dir).state.value.mutedPlaceIds.isEmpty())
    }

    @Test
    fun `a muted place survives a restart`() = runTest {
        SettingsStore(dir).setPlaceMuted("p1", true)
        assertEquals(setOf("p1"), SettingsStore(dir).state.value.mutedPlaceIds)
    }

    @Test
    fun `a file written before muting existed loads with nothing muted`() {
        File(dir, "settings.json").writeText("""{"regionHours":9,"introSeen":true}""")
        val s = SettingsStore(dir).state.value
        assertTrue(s.mutedPlaceIds.isEmpty())
        assertEquals(9, s.regionHours)
    }

    @Test
    fun `an unreadable file reads as nothing muted`() {
        File(dir, "settings.json").writeText("not json {")
        assertTrue(SettingsStore(dir).state.value.mutedPlaceIds.isEmpty())
    }

    @Test
    fun `muting then unmuting a place takes it out again, also after a restart`() = runTest {
        val store = SettingsStore(dir)
        store.setPlaceMuted("p1", true)
        store.setPlaceMuted("p2", true)
        store.setPlaceMuted("p1", false)
        assertEquals(setOf("p2"), store.state.value.mutedPlaceIds)
        assertEquals(setOf("p2"), SettingsStore(dir).state.value.mutedPlaceIds)
    }

    @Test
    fun `muting the same place twice, or unmuting one that was never muted, changes nothing`() = runTest {
        val store = SettingsStore(dir)
        store.setPlaceMuted("p1", true)
        store.setPlaceMuted("p1", true)
        assertEquals(setOf("p1"), store.state.value.mutedPlaceIds)
        store.setPlaceMuted("ghost", false)
        assertEquals(setOf("p1"), store.state.value.mutedPlaceIds)
    }

    @Test
    fun `muting a place leaves the other settings alone`() = runTest {
        val store = SettingsStore(dir)
        store.setRegionHours(6)
        store.markIntroSeen()
        store.setPlaceMuted("p1", true)
        assertEquals(6, store.state.value.regionHours)
        assertTrue(store.state.value.introSeen)
    }

    @Test
    fun `no brand and no branch is muted on a new install`() {
        val s = SettingsStore(dir).state.value
        assertTrue(s.mutedBrandKeys.isEmpty())
        assertTrue(s.mutedBranchIds.isEmpty())
    }

    @Test
    fun `muting then unmuting a brand takes it out again, also after a restart`() = runTest {
        val store = SettingsStore(dir)
        store.setBrandMuted("k1", true)
        store.setBrandMuted("k2", true)
        store.setBrandMuted("k1", false)
        assertEquals(setOf("k2"), store.state.value.mutedBrandKeys)
        assertEquals(setOf("k2"), SettingsStore(dir).state.value.mutedBrandKeys)
    }

    @Test
    fun `muting then unmuting a branch takes it out again, also after a restart`() = runTest {
        val store = SettingsStore(dir)
        store.setBranchMuted("b|k|1", true)
        store.setBranchMuted("b|k|2", true)
        store.setBranchMuted("b|k|1", false)
        assertEquals(setOf("b|k|2"), store.state.value.mutedBranchIds)
        assertEquals(setOf("b|k|2"), SettingsStore(dir).state.value.mutedBranchIds)
    }

    @Test
    fun `a muted branch keeps its name until it is unmuted, also after a restart`() = runTest {
        val store = SettingsStore(dir)
        store.setBranchMuted("b|k|1", true, "스타벅스 성수역점")
        store.setBranchMuted("b|k|2", true)
        // Muted again where the plan no longer names it: the kept name stays.
        store.setBranchMuted("b|k|1", true, null)
        assertEquals(mapOf("b|k|1" to "스타벅스 성수역점"), SettingsStore(dir).state.value.mutedBranchNames)
        store.setBranchMuted("b|k|1", false)
        assertTrue(store.state.value.mutedBranchNames.isEmpty())
        assertEquals(setOf("b|k|2"), store.state.value.mutedBranchIds)
    }

    @Test
    fun `muting the same brand or branch twice, or unmuting one never muted, changes nothing`() = runTest {
        val store = SettingsStore(dir)
        store.setBrandMuted("k1", true)
        store.setBrandMuted("k1", true)
        store.setBrandMuted("ghost", false)
        store.setBranchMuted("b|k|1", true)
        store.setBranchMuted("b|k|1", true)
        store.setBranchMuted("b|ghost|9", false)
        assertEquals(setOf("k1"), store.state.value.mutedBrandKeys)
        assertEquals(setOf("b|k|1"), store.state.value.mutedBranchIds)
    }

    @Test
    fun `a muted brand and a muted branch survive a restart together`() = runTest {
        SettingsStore(dir).setBrandMuted("k1", true)
        SettingsStore(dir).setBranchMuted("b|k2|1", true)
        val s = SettingsStore(dir).state.value
        assertEquals(setOf("k1"), s.mutedBrandKeys)
        assertEquals(setOf("b|k2|1"), s.mutedBranchIds)
    }

    @Test
    fun `places, brands and branches are muted independently`() = runTest {
        val store = SettingsStore(dir)
        store.setPlaceMuted("x", true)
        store.setBrandMuted("x", true)
        store.setBranchMuted("x", true)
        store.setBrandMuted("x", false)
        val s = SettingsStore(dir).state.value
        assertEquals(setOf("x"), s.mutedPlaceIds)
        assertTrue(s.mutedBrandKeys.isEmpty())
        assertEquals(setOf("x"), s.mutedBranchIds)
    }

    @Test
    fun `a file written before brand and branch muting existed loads with both empty`() {
        File(dir, "settings.json").writeText("""{"regionHours":9,"mutedPlaceIds":["p1"],"introSeen":true}""")
        val s = SettingsStore(dir).state.value
        assertTrue(s.mutedBrandKeys.isEmpty())
        assertTrue(s.mutedBranchIds.isEmpty())
        assertEquals(setOf("p1"), s.mutedPlaceIds)
        assertEquals(9, s.regionHours)
    }

    @Test
    fun `muting a brand or branch leaves the other settings alone`() = runTest {
        val store = SettingsStore(dir)
        store.setRegionHours(6)
        store.markIntroSeen()
        store.setBrandMuted("k1", true)
        store.setBranchMuted("b|k|1", true)
        assertEquals(6, store.state.value.regionHours)
        assertTrue(store.state.value.introSeen)
    }
}

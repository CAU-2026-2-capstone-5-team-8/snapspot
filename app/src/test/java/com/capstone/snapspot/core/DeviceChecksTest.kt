package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceChecksTest {
    private val fine = DeviceState(
        notifications = true, alertChannel = true, fineLocation = true, backgroundLocation = true, networkLocation = true,
        stepSensor = true, stepPermission = true, powerSave = false,
    )
    private fun row(s: DeviceState, label: String) = deviceChecks(s).single { it.label == label }

    @Test
    fun `all set is all OK, with nothing to fix`() {
        val checks = deviceChecks(fine)
        assertTrue(checks.all { it.level == CheckLevel.OK && it.hint == null && it.fix == null })
        assertEquals("모두 정상", deviceSummary(checks))
    }

    @Test
    fun `location says how far it is allowed`() {
        assertEquals("항상 허용", row(fine, "위치").value)
        val whileOpen = row(fine.copy(backgroundLocation = false), "위치")
        assertEquals("앱 사용 중에만", whileOpen.value)
        assertEquals(DeviceFix.APP_PERMISSIONS, whileOpen.fix)
        assertEquals("꺼짐", row(fine.copy(fineLocation = false, backgroundLocation = false), "위치").value)
    }

    @Test
    fun `what stops alerts outranks what only weakens them`() {
        val both = deviceChecks(fine.copy(networkLocation = false, powerSave = true))
        assertEquals("알림에 필요한 것 1개 꺼짐", deviceSummary(both))
        assertEquals("확인할 것 1개", deviceSummary(deviceChecks(fine.copy(powerSave = true))))
    }

    @Test
    fun `a phone without a step sensor is not told to grant a permission`() {
        val none = row(fine.copy(stepSensor = false, stepPermission = false), "걸음 수 확인")
        assertEquals("센서 없음", none.value)
        assertNull(none.fix)
        assertEquals("모두 정상", deviceSummary(deviceChecks(fine.copy(stepSensor = false, stepPermission = false))), "nothing the user can fix")
        val refused = row(fine.copy(stepPermission = false), "걸음 수 확인")
        assertEquals("꺼짐", refused.value)
        assertEquals(DeviceFix.APP_PERMISSIONS, refused.fix)
    }

    @Test
    fun `a switched off alert channel blocks alerts even with the app's notifications on`() {
        val off = fine.copy(alertChannel = false)
        val r = row(off, "알림")
        assertEquals("근처 알림 꺼짐", r.value)
        assertEquals(CheckLevel.BLOCKED, r.level)
        assertEquals(DeviceFix.NOTIFICATIONS, r.fix)
        assertEquals("알림에 필요한 것 1개 꺼짐", deviceSummary(deviceChecks(off)))
        assertEquals("꺼짐", row(off.copy(notifications = false), "알림").value, "the app's switch comes first")
    }
}

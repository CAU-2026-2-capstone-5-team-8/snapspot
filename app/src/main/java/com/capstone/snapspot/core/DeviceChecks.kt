package com.capstone.snapspot.core

/** What the phone allows right now, as the settings screen needs it (read by location/DeviceState.kt). */
data class DeviceState(
    val notifications: Boolean,
    /** The "근처 저장 장소 알림" channel; it can be off while the app's notifications are on. */
    val alertChannel: Boolean,
    val fineLocation: Boolean,
    val backgroundLocation: Boolean,
    /** Android "Google Location Accuracy"; when it is off, the OS drops every geofence. */
    val networkLocation: Boolean,
    val stepSensor: Boolean,
    /** Activity recognition; true before Android 10, which does not ask for it. */
    val stepPermission: Boolean,
    val powerSave: Boolean,
)

/** Where the user fixes a check. */
enum class DeviceFix { APP_PERMISSIONS, NOTIFICATIONS, LOCATION_SOURCE, POWER_SAVER }

enum class CheckLevel {
    OK,
    /** Alerts still come, but later or with more mistakes. */
    WEAK,
    /** No alerts with the app closed. */
    BLOCKED,
}

/** One row: [value] now, and when it is not OK what that costs ([hint]) and where to fix it ([fix]; null = it cannot be). */
data class DeviceCheck(val label: String, val value: String, val level: CheckLevel, val hint: String? = null, val fix: DeviceFix? = null)

/** The phone's state as rows, most important first. */
fun deviceChecks(s: DeviceState): List<DeviceCheck> = listOf(
    when {
        !s.notifications -> DeviceCheck("알림", "꺼짐", CheckLevel.BLOCKED, "알림을 받으려면 켜 주세요.", DeviceFix.NOTIFICATIONS)
        !s.alertChannel -> DeviceCheck("알림", "근처 알림 꺼짐", CheckLevel.BLOCKED, "알림 설정에서 \"근처 저장 장소 알림\"을 켜 주세요.", DeviceFix.NOTIFICATIONS)
        else -> DeviceCheck("알림", "허용", CheckLevel.OK)
    },
    when {
        s.fineLocation && s.backgroundLocation -> DeviceCheck("위치", "항상 허용", CheckLevel.OK)
        s.fineLocation -> DeviceCheck("위치", "앱 사용 중에만", CheckLevel.BLOCKED, "앱을 닫아도 알림을 받으려면 \"항상 허용\"이 필요해요.", DeviceFix.APP_PERMISSIONS)
        else -> DeviceCheck("위치", "꺼짐", CheckLevel.BLOCKED, "정확한 위치와 \"항상 허용\"이 필요해요.", DeviceFix.APP_PERMISSIONS)
    },
    if (s.networkLocation) DeviceCheck("Google 위치 정확도", "켜짐", CheckLevel.OK)
    else DeviceCheck("Google 위치 정확도", "꺼짐", CheckLevel.BLOCKED, "꺼져 있으면 앱을 닫았을 때 알림이 오지 않아요.", DeviceFix.LOCATION_SOURCE),
    when {
        !s.stepSensor -> DeviceCheck("걸음 수 확인", "센서 없음", CheckLevel.WEAK, "이 휴대폰은 걸음을 셀 수 없어서 이동 속도로만 판단해요.")
        s.stepPermission -> DeviceCheck("걸음 수 확인", "허용", CheckLevel.OK)
        else -> DeviceCheck("걸음 수 확인", "꺼짐", CheckLevel.WEAK, "신체 활동 권한을 켜면 버스 안에서 잘못 울리는 알림이 줄어요.", DeviceFix.APP_PERMISSIONS)
    },
    if (!s.powerSave) DeviceCheck("절전 모드", "꺼짐", CheckLevel.OK)
    else DeviceCheck("절전 모드", "켜짐", CheckLevel.WEAK, "절전 모드에서는 화면이 꺼져 있을 때 위치와 알림이 늦을 수 있어요.", DeviceFix.POWER_SAVER),
)

/** The section's one-line value: the worst the user can fix. A row with no fix (no step sensor) is not counted. */
fun deviceSummary(checks: List<DeviceCheck>): String {
    val fixable = checks.filter { it.fix != null }
    val blocked = fixable.count { it.level == CheckLevel.BLOCKED }
    val weak = fixable.count { it.level == CheckLevel.WEAK }
    return when {
        blocked > 0 -> "알림에 필요한 것 ${blocked}개 꺼짐"
        weak > 0 -> "확인할 것 ${weak}개"
        else -> "모두 정상"
    }
}

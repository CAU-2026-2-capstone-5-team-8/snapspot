package com.capstone.snapspot.core

import java.time.Instant
import java.time.ZoneId

/**
 * Alert pause ("알림 쉬기"), set from the small widgets. Stored as one value, `alertsPausedUntil`:
 * null = alerts on, a time = paused until then, [ALERTS_OFF] = off until the user turns them on again.
 * A pause that has run out reads as on, so nothing has to clear it.
 */
const val ALERTS_OFF = Long.MAX_VALUE
const val PAUSE_HOUR_MS = 60L * 60 * 1000

fun alertsPaused(pausedUntil: Long?, now: Long): Boolean = pausedUntil != null && now < pausedUntil

/** Paused for the next hour. */
fun pauseForHour(now: Long): Long = now + PAUSE_HOUR_MS

/** Paused until the next local midnight. */
fun pauseUntilEndOfToday(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

/** Local midnight that started today, for counting today's alerts. */
fun startOfToday(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

/** Alerts posted since local midnight (the 알림 widget's "오늘 받은 알림 N개"). */
fun alertsToday(records: List<AlertRecord>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
    val start = startOfToday(now, zone)
    return records.count { it.at in start..now }
}

enum class AlertMode { ON, PAUSED, OFF }

/** What the widget shows: the mode, and for a pause, until when in words ("오후 3:20까지 쉬어요"). */
data class AlertPauseState(val mode: AlertMode, val caption: String? = null)

fun alertPauseState(pausedUntil: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): AlertPauseState = when {
    !alertsPaused(pausedUntil, now) -> AlertPauseState(AlertMode.ON)
    pausedUntil == ALERTS_OFF -> AlertPauseState(AlertMode.OFF, "알림을 꺼 뒀어요")
    pausedUntil == pauseUntilEndOfToday(now, zone) -> AlertPauseState(AlertMode.PAUSED, "오늘은 쉬어요")
    else -> AlertPauseState(AlertMode.PAUSED, "${clockText(pausedUntil!!, now, zone)}까지 쉬어요")
}

/** "오후 3:20", with "내일" in front when it is not today. */
private fun clockText(at: Long, now: Long, zone: ZoneId): String {
    val t = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val half = if (t.hour < 12) "오전" else "오후"
    val hour = (t.hour % 12).let { if (it == 0) 12 else it }
    val day = when (t.toLocalDate()) {
        today -> ""
        today.plusDays(1) -> "내일 "
        else -> "${t.monthValue}월 ${t.dayOfMonth}일 "
    }
    return "$day$half $hour:${"%02d".format(t.minute)}"
}

/** The settings screen's words, without Android. */
package com.capstone.snapspot.ui.settings

import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.BRAND_COOLDOWN_MS
import com.capstone.snapspot.core.AlertPauseState
import com.capstone.snapspot.core.DISLIKE_DAYS
import com.capstone.snapspot.core.DeviceFix
import com.capstone.snapspot.core.MORNING_HOUR
import com.capstone.snapspot.core.PLACE_COOLDOWN_MS
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.URGENT_DAYS
import com.capstone.snapspot.core.recentDislikes
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal const val PAUSE_EXPLANATION =
    "쉬는 동안에는 장소와 기프티콘 알림을 보내지 않아요. 알림 위젯에서도 바꿀 수 있어요."

internal const val WALK_MODE_TITLE = "걷기 모드"
internal const val WALK_MODE_EXPLANATION =
    "저장한 곳 근처에 가면 저절로 켜져서, 걷는 동안 위치를 5초마다 확인하고 닿기 전에 알려 드려요. 근처를 벗어나거나 걷지 않으면 저절로 꺼져요. 켜져 있는 동안 알림이 하나 떠 있고 배터리를 더 써요. 직접 켜면 2시간 동안 켜져 있어요."
internal const val WALK_MODE_REFUSED = "켜지 못했어요. 아래 휴대폰 상태에서 위치 권한을 확인해 주세요."

/** The 걷기 모드 section's one-line value. `until`: when the running tracking ends by itself (ms), null while it is off. */
internal fun walkModeValue(until: Long?, now: Long): String {
    if (until == null) return "꺼짐"
    // To the nearest minute: the screen's clock ticks every half minute, and "121분" right after switching on reads wrong.
    val minutes = ((until - now + 30_000) / 60_000).coerceAtLeast(1)
    return "켜짐 · ${minutes}분 남음"
}

internal const val MORNING_TITLE = "마감 임박 아침 알림"
internal const val MORNING_EXPLANATION =
    "매일 오전 ${MORNING_HOUR}시쯤, ${URGENT_DAYS}일 안에 끝나는 기프티콘과 저장한 곳을 한 번에 알려 드려요. 하루 알림 개수에는 들어가지 않아요."

internal const val MUTED_EXPLANATION = "장소 카드와 기프티콘 화면에서 알림을 끈 곳이에요. 여기서 다시 켤 수 있어요."
internal const val MUTED_EMPTY = "알림을 끈 곳이 없어요. 장소 카드나 기프티콘 화면에서 하나씩 끌 수 있어요."

internal const val DISLIKE_EXPLANATION =
    "추천에서 \"별로예요\"를 누른 곳이에요. ${DISLIKE_DAYS}일 동안 그곳과 비슷한 종류를 덜 추천해요. 되돌리면 추천에 바로 반영돼요."
internal const val DISLIKE_EMPTY = "기록이 없어요. 추천 카드에서 \"별로예요\"를 누르면 여기에 모여요."

/** The 알림 쉬기 section's one-line value. */
internal fun pauseValue(s: AlertPauseState): String = when (s.mode) {
    AlertMode.ON -> "알림 받는 중"
    AlertMode.OFF -> "꺼 둠"
    AlertMode.PAUSED -> s.caption.orEmpty()
}

internal fun countValue(n: Int): String = if (n == 0) "없음" else "${n}곳"

/** The "별로예요" taps that still count at [now], newest first. */
internal fun shownDislikes(all: List<TasteDislike>, now: Long): List<TasteDislike> = recentDislikes(all, now).sortedByDescending { it.at }

/** The place's name; a record from before names were kept says its kind only. */
internal fun dislikeTitle(d: TasteDislike): String = d.name.ifBlank { "이름을 모르는 곳" }

/** "디저트카페 · 어제". */
internal fun dislikeMeta(d: TasteDislike, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val kind = d.path.split(">").last().trim()
    val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(d.at).atZone(zone).toLocalDate(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
    val ago = when {
        days <= 0 -> "오늘"
        days == 1L -> "어제"
        else -> "${days}일 전"
    }
    return listOf(kind, ago).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** Debug builds only: the section that lets a demo walk the same street again. */
internal const val ADMIN_TITLE = "관리자"
internal const val ADMIN_RESET_EXPLANATION =
    "보낸 알림 기록을 지워서, 이미 알린 곳도 다시 지나가면 알림이 오게 해요. 시연처럼 같은 길을 오갈 때 쓰는 개발용 기능이에요."
internal val ADMIN_RESET_DETAIL =
    "장소마다 ${PLACE_COOLDOWN_MS / 3_600_000}시간, 브랜드마다 ${BRAND_COOLDOWN_MS / 3_600_000}시간 쉬는 시간과 하루 개수·간격 기록이 지워져요. " +
        "켜져 있는 걷기 모드는 꺼지고, 지금 반경 안에 있는 곳은 한 번 벗어났다가 다시 들어가면 알려요."
internal const val ADMIN_RESET_BUTTON = "알림 기록 초기화"

internal fun fixLabel(fix: DeviceFix): String = when (fix) {
    DeviceFix.APP_PERMISSIONS -> "앱 권한 열기"
    DeviceFix.NOTIFICATIONS -> "알림 설정 열기"
    DeviceFix.LOCATION_SOURCE -> "위치 설정 열기"
    DeviceFix.POWER_SAVER -> "절전 모드 설정 열기"
}

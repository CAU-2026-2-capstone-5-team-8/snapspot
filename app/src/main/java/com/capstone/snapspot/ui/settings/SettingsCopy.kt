/** The settings screen's words, without Android. */
package com.capstone.snapspot.ui.settings

import com.capstone.snapspot.core.AlertMode
import com.capstone.snapspot.core.BRAND_COOLDOWN_MS
import com.capstone.snapspot.core.AlertPauseState
import com.capstone.snapspot.core.DAILY_ALERT_CAP
import com.capstone.snapspot.core.DISLIKE_DAYS
import com.capstone.snapspot.core.DeviceFix
import com.capstone.snapspot.core.GAP_HOURS_DEFAULT
import com.capstone.snapspot.core.MORNING_HOUR
import com.capstone.snapspot.core.PLACE_COOLDOWN_MS
import com.capstone.snapspot.core.REGION_HOURS_DEFAULT
import com.capstone.snapspot.core.REGION_RADIUS_M
import com.capstone.snapspot.core.TRACK_MANUAL_MAX_MS
import com.capstone.snapspot.core.TasteDislike
import com.capstone.snapspot.core.URGENT_DAYS
import com.capstone.snapspot.core.recentDislikes
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The headers over the screen's groups, top to bottom. The last one (걷기 모드, 휴대폰 상태, 관리자) shows in debug builds only. */
internal const val GROUP_NOW = "지금"
internal const val GROUP_RULES = "알림 규칙"
internal const val GROUP_MINE = "내가 고른 것"
internal const val GROUP_DEV = "개발용"

internal const val PAUSE_EXPLANATION =
    "쉬는 동안에는 장소와 기프티콘 알림을 보내지 않아요. 알림 위젯에서도 바꿀 수 있어요."

internal const val WALK_MODE_TITLE = "걷기 모드"
internal const val WALK_MODE_EXPLANATION =
    "저장한 곳 근처를 걷는 동안 저절로 켜져서, 닿기 전에 알려 드려요. 켜져 있으면 알림이 하나 떠 있고 배터리를 더 써요."

/** The button says how long a walk mode switched on by hand lasts, so the explanation does not have to. */
internal val WALK_MODE_ON_BUTTON = "${TRACK_MANUAL_MAX_MS / 3_600_000}시간 켜기"
internal const val WALK_MODE_REFUSED = "켜지 못했어요. 아래 휴대폰 상태에서 위치 권한을 확인해 주세요."

/** The 걷기 모드 section's one-line value. `until`: when the running tracking ends by itself (ms), null while it is off. */
internal fun walkModeValue(until: Long?, now: Long): String {
    if (until == null) return "꺼짐"
    // To the nearest minute: the screen's clock ticks every half minute, and "121분" right after switching on reads wrong.
    val minutes = ((until - now + 30_000) / 60_000).coerceAtLeast(1)
    return "켜짐 · ${minutes}분 남음"
}

/** The three gifticon alert limits, folded into one row: the row says the two that shape a day. */
internal const val LIMITS_TITLE = "기프티콘 알림"
internal const val LIMITS_EXPLANATION =
    "기프티콘 알림을 얼마나 자주 받을지 정해요. 저장한 곳은 여기에 세지 않고 지나갈 때마다 알릴게요."
internal const val LIMIT_CAP_LABEL = "하루 최대"
internal const val LIMIT_CAP_META = "하루에 받는 개수"
internal const val LIMIT_GAP_LABEL = "알림 사이 간격"
internal const val LIMIT_GAP_META = "하나 받은 뒤 쉬는 시간"
internal const val LIMIT_REGION_LABEL = "같은 지역 다시 알림"
internal val LIMIT_REGION_META = "반경 ${(REGION_RADIUS_M / 1000).toInt()}km 안에서 한 번 받은 뒤"

/** The 기프티콘 알림 row's one-line value: "하루 3개 · 3시간 간격". */
internal fun limitsValue(dailyCap: Int, gapHours: Int): String = "하루 ${dailyCap}개 · ${gapHours}시간 간격"

/** All three limits are as the app ships them, so there is nothing to put back. */
internal fun limitsAtDefault(dailyCap: Int, gapHours: Int, regionHours: Int): Boolean =
    dailyCap == DAILY_ALERT_CAP && gapHours == GAP_HOURS_DEFAULT && regionHours == REGION_HOURS_DEFAULT

internal const val GROUP_MAP = "지도"

internal const val GROUP_COURSE = "코스"
internal const val STAY_TITLE = "머무는 시간"
internal const val STAY_EXPLANATION =
    "코스 시간을 짤 때 한 곳에 머문다고 보는 시간이에요. 10분부터 3시간까지 10분씩 바꿀 수 있어요."
internal const val STAY_MEAL_LABEL = "식당"
internal const val STAY_MEAL_META = "한식·일식·양식, 패스트푸드까지"
internal const val STAY_CAFE_LABEL = "카페"
internal const val STAY_CAFE_META = "디저트·베이커리 포함"
internal const val STAY_BAR_LABEL = "술집"
internal const val STAY_BAR_META = "호프·포차·와인바"
internal const val STAY_SHOW_LABEL = "전시"
internal const val STAY_SHOW_META = "미술관·박물관·공연"
internal const val STAY_SIGHT_LABEL = "관광"
internal const val STAY_SIGHT_META = "공원·고궁·명소"
internal const val STAY_COUPON_LABEL = "기프티콘 매장"
internal const val STAY_COUPON_META = "들러서 받아 가는 곳"
internal const val STAY_OTHER_LABEL = "그 밖의 곳"
internal const val STAY_OTHER_META = "팝업·쇼핑·직접 적은 분류"

/** The row's value: every kind's minutes do not fit on the row, so only whether any was changed. */
internal fun stayValue(changed: Int): String = if (changed == 0) "기본값" else "${changed}개 바꿈"
internal const val RADIUS_TITLE = "알림 반경 보기"
internal const val RADIUS_EXPLANATION = "저장한 곳마다 알림이 울리는 범위를 지도에 원으로 그려요. 꺼 두어도 알림은 똑같이 와요."

/** The switch that lets a place alert while the user rides past it (Settings.alertWhileRiding). */
internal const val RIDING_TITLE = "차로 지나갈 때도 알림"
internal const val RIDING_EXPLANATION = "꺼 두면 걸을 때만 알려요. 켜면 차나 자전거로 저장한 곳 근처를 지날 때도 알려요."

internal const val MORNING_TITLE = "마감 임박 아침 알림"
internal const val MORNING_EXPLANATION =
    "매일 오전 ${MORNING_HOUR}시쯤, ${URGENT_DAYS}일 안에 끝나는 기프티콘과 저장한 곳을 모아서 알려 드려요."

internal const val MUTED_EXPLANATION = "장소 카드와 기프티콘 화면에서 알림을 끈 곳이에요. 여기서 다시 켤 수 있어요."
internal const val MUTED_EMPTY = "알림을 끈 곳이 없어요. 장소 카드나 기프티콘 화면에서 하나씩 끌 수 있어요."

internal const val DISLIKE_EXPLANATION =
    "추천에서 \"별로예요\"를 누른 곳이에요. ${DISLIKE_DAYS}일 동안 그곳과 비슷한 종류를 덜 추천해요. 되돌리면 추천에 바로 반영돼요."
internal const val DISLIKE_EMPTY = "기록이 없어요. 추천 카드에서 \"별로예요\"를 누르면 여기에 모여요."

/** The card at the foot of the screen: what the app is, where its records stay, and what to check when alerts are late. */
internal const val ABOUT_NAME = "SnapSpot"
internal const val ABOUT_WHAT = "스크린샷으로 저장해 둔 장소와 기프티콘을, 그 근처를 지나갈 때 알려 주는 앱이에요."
/** What is masked before a capture goes to Gemini, and what is not: docs/privacy/privacy.md "한계". */
internal const val ABOUT_WHERE =
    "따로 둔 서버 없이, 저장한 장소와 기프티콘은 이 휴대폰에만 남아요. 캡처는 휴대폰에서 먼저 읽고, 필요할 때만 Gemini에 보내요. " +
        "전화번호·카드번호·이메일은 가려서 보내지만, 이름·아이디처럼 가리지 못하는 것도 있어요."
internal const val ABOUT_NOTE = "앱이 꺼져 있어도 알려 드려요."

/** Only where 휴대폰 상태 is on the screen (debug builds, under 개발용). */
internal const val ABOUT_NOTE_DEVICE = "알림이 안 오면 위 개발용의 휴대폰 상태를 확인해 주세요."

internal fun versionLabel(name: String): String = "버전 $name"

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

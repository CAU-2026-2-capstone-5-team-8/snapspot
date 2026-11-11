/** What an alert says, and whether a place should alert right now. */
package com.capstone.snapspot.core

import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.model.Place

/** Why a place should NOT alert right now, or null if it should. */
fun suppressReason(p: Place, now: Long): String? {
    if (placeEnded(p, now)) return "운영 종료"
    val last = p.lastNotifiedAt
    if (last != null && now - last < PLACE_COOLDOWN_MS) return "최근에 알림"
    return null
}

/** Starts the title of an alert that holds an item ending within [URGENT_DAYS] days. */
const val URGENT_TAG = "⏰ 마감 임박"

/** `icon text` normally; `⏰ 마감 임박 · text` when the alert holds an urgent item. */
fun alertTitle(icon: String, text: String, urgent: Boolean): String =
    if (urgent) "$URGENT_TAG · $text" else "$icon $text"

/** "D-2", or "오늘 만료"/"오늘 종료" on the last day (`endWord` = 만료 for coupons, 종료 for places). */
fun deadlineLabel(days: Int, endWord: String): String = if (days == 0) "오늘 $endWord" else "D-$days"

/** The deadline label of an urgent coupon, or null when it is not urgent. */
fun couponDeadline(c: Coupon, now: Long): String? =
    if (isUrgent(c, now)) deadlineLabel(daysLeft(c, now) ?: 0, "만료") else null

/** The deadline label of an urgent place, or null when it is not urgent. */
fun placeDeadline(p: Place, now: Long): String? =
    if (isPlaceUrgent(p, now)) deadlineLabel(placeDaysLeft(p, now) ?: 0, "종료") else null

/** `name(D-2)`, or just `name` without a label. */
fun withDeadline(name: String, label: String?): String = if (label == null) name else "$name($label)"

fun placeAlertText(p: Place, now: Long = System.currentTimeMillis()): Pair<String, String> {
    val extra = if (p.note.isNotBlank()) " · ${p.note}" else ""
    val deadline = placeDeadline(p, now)
    return alertTitle("📍", "저장해 둔 ${p.category} 근처예요", deadline != null) to "${p.name}$extra${deadline?.let { " · $it" } ?: ""}"
}

/** "2026-10-12" → "10월 12일까지". */
fun untilLabel(date: String?): String? {
    if (date == null || !isDate(date)) return null
    val (_, m, d) = date.split("-")
    return "${m.toInt()}월 ${d.toInt()}일까지"
}

/** `coupons` = the brand's usable coupons, soonest-expiring first. */
fun couponAlertText(branchName: String, coupons: List<Coupon>, now: Long): Pair<String, String> {
    val first = coupons.first()
    val until = untilLabel(first.expiresAt)?.let { " · $it" } ?: ""
    val deadline = couponDeadline(first, now)
    val more = if (coupons.size > 1) " 외 ${coupons.size - 1}장" else ""
    return alertTitle("🎟️", "$branchName 근처예요", deadline != null) to
        "${first.brand} ${first.benefit}$until${deadline?.let { " · $it" } ?: ""}$more"
}

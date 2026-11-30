package com.capstone.snapspot.ui.add

import com.capstone.snapspot.core.ReadRoute
import com.capstone.snapspot.core.CONFIDENT
import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.CourseTimes
import com.capstone.snapspot.core.ShareRead
import com.capstone.snapspot.core.StopTime
import com.capstone.snapspot.core.hours
import com.capstone.snapspot.core.mealWindow
import com.capstone.snapspot.core.minuteText
import com.capstone.snapspot.image.RedactionFailed
import java.io.FileNotFoundException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException

/** The chip over the screenshot: how the pin was found. Scores are not probabilities, so no percentages. */
fun matchLabel(matched: Candidate?, hasCoords: Boolean): String = when {
    !hasCoords -> "위치를 못 찾았어요"
    matched == null -> "주소로 짐작한 위치예요"
    matched.score >= CONFIDENT -> "카카오맵에서 찾았어요"
    else -> "비슷한 곳을 찾았어요"
}

/** The small line above the found name. */
fun foundKicker(kind: String, isPlace: Boolean, hasPhoto: Boolean = true): String = when {
    kind == "coupon" -> "기프티콘에서 찾았어요"
    !hasPhoto -> "이름으로 찾았어요"
    isPlace -> "사진에서 찾았어요"
    else -> "장소를 찾기 어려웠어요"
}

/** What to tell the user when a SnapSpot code could not be read. */
fun shareErrorMessage(share: ShareRead): String = when (share) {
    ShareRead.TooNew -> "더 새로운 SnapSpot에서 만든 QR이에요. 앱을 업데이트한 뒤 다시 넣어 주세요."
    else -> "QR이 잘렸거나 흐려요. 화면을 밝게 하고 다시 찍거나 이미지로 받아 주세요."
}

/** Over a received course: whose times they are. */
fun receivedTimesText(t: CourseTimes): String =
    "보낸 사람의 코스는 ${minuteText(t.startMinute)}쯤 시작해서 ${minuteText(t.endMinute)}쯤 끝나요.\n머무는 시간은 어림한 값이에요."

/** A received place's time, and its meal when the course reaches it at one. */
fun receivedTimeText(startMinute: Int, t: StopTime): String =
    listOfNotNull("${minuteText(startMinute + t.after)}쯤", "${t.stay}분 머묾", t.meal?.let { "$it 시간" }).joinToString(" · ")

/** Why a received place is where it is in the order; null when nothing was changed for it. */
fun receivedMealReason(t: StopTime): String? =
    t.meal?.takeIf { t.moved }?.let(::mealWindow)?.let { "${it.name} 시간(${it.hours})에 도착하도록 순서를 조정한 곳이에요." }

/** Under the import title: what saving does and how to leave one out, or that there is nothing left to save. */
fun importHint(course: Boolean, allSaved: Boolean): String =
    (if (course) "방문 순서대로 보여 드려요. " else "") +
        if (allSaved) "모두 이미 저장한 곳이에요." else "저장하면 이 휴대폰에서도 근처 알림을 받아요. 뺄 곳은 눌러서 빼세요."

/** The import button: how many places it saves, or that there is nothing new. */
fun importButton(picked: Int, course: Boolean): String = when {
    picked > 0 -> "${picked}곳 저장"
    course -> "코스 보기"
    else -> "저장할 곳을 골라 주세요"
}

/** After an import. */
fun importSummary(added: Int): String = if (added == 0) "새로 저장한 곳이 없어요" else "받은 장소 ${added}곳을 저장했어요"

/** What to tell the user when the name search failed. */
fun searchErrorMessage(e: Throwable): String = when (e) {
    is UnknownHostException, is ConnectException -> "인터넷 연결을 확인해 주세요."
    is InterruptedIOException -> "응답이 너무 늦어요. 잠시 뒤 다시 찾아 주세요."
    else -> "장소를 찾지 못했어요. 잠시 뒤 다시 찾아 주세요."
}

/** What to tell the user when a screenshot could not be read; the raw exception goes to the log only. */
fun readErrorMessage(e: Throwable): String = when (e) {
    is SecurityException, is FileNotFoundException -> "이 사진을 열 수 없어요. 다시 찍거나 갤러리에서 골라 주세요."
    is RedactionFailed -> "개인정보를 가리지 못해서 사진을 보내지 않았어요. 직접 입력해 주세요."
    is UnknownHostException, is ConnectException -> "인터넷 연결을 확인해 주세요."
    is InterruptedIOException -> "응답이 너무 늦어요. 잠시 뒤 다시 해 보거나 직접 입력해 주세요."
    else -> "잠시 뒤 다시 해 보거나 직접 입력해 주세요."
}

/** The line under a read screenshot: what left the phone. Null when there is nothing to say. */
fun maskNote(hidden: Boolean, route: ReadRoute?): String? = when (route) {
    ReadRoute.LOCAL -> "휴대폰 안에서만 읽었어요. 밖으로 보낸 건 없어요."
    ReadRoute.TEXT -> if (hidden) "검게 가린 번호는 빼고 글자만 AI로 보냈어요." else "글자만 AI로 보냈어요."
    ReadRoute.IMAGE -> if (hidden) "검게 가린 사진을 AI로 보냈어요." else "사진을 AI로 보냈어요."
    else -> null
}

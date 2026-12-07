package com.capstone.snapspot.ui.share

import com.capstone.snapspot.ui.components.rememberStayTimes
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.core.CourseStart
import com.capstone.snapspot.core.CourseTimes
import com.capstone.snapspot.core.MAX_SHARE
import com.capstone.snapspot.core.QR_QUIET
import com.capstone.snapspot.core.QrMatrix
import com.capstone.snapspot.core.courseTimes
import com.capstone.snapspot.core.minuteText
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.placeEnded
import com.capstone.snapspot.core.placesThatFit
import com.capstone.snapspot.core.shareLink
import com.capstone.snapspot.core.shareQr
import com.capstone.snapspot.image.QrImage
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.CheckMark
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.Notice
import com.capstone.snapspot.ui.components.PrimaryButton
import com.capstone.snapspot.ui.components.Shot
import com.capstone.snapspot.ui.coupon.FullBrightness
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val SHARE_PRIVACY = "장소 정보만 담겨요. 사진, 메모, 기프티콘은 담기지 않아요."
// One sentence per line: wrapped freely, the last line was a stray "요.".
internal const val SHARE_PRIVACY_COURSE = "장소 정보와 방문 시각만 담겨요.\n사진, 메모, 기프티콘, 내 위치는 담기지 않아요."
internal const val SHARE_SEND = "QR 이미지 보내기"
// A toast shows two lines at most.
internal const val SHARE_FULL = "QR이 너무 촘촘해져서 더 담을 수 없어요. 다른 곳을 빼 주세요."
internal const val SHARE_HOW = "SnapSpot에서 찍거나 갤러리에서 고르면 저장할 수 있어요.\n앱이 없으면 휴대폰 카메라로 찍어 지도에서 볼 수 있어요."

/**
 * A QR code of the picked places. Opened from a place's card or a course ([initialIds], in that order, [start] then says
 * when it begins); more places can be added from the list while the code can still be photographed ([placesThatFit]).
 * The code is worked out on the phone and sent nowhere.
 */
@Composable
fun ShareScreen(places: List<Place>, initialIds: List<String>, start: CourseStart?, onBack: () -> Unit) {
    val course = start != null
    val ctx = LocalContext.current
    val stayTimes = rememberStayTimes()
    val scope = rememberCoroutineScope()
    val now = remember { System.currentTimeMillis() }
    val open = remember(places) { places.filter { !placeEnded(it, now) } }
    val byId = open.associateBy { it.id }
    // The street path's time is for the course as it was opened; with other places the walk is an estimate.
    fun timesFor(ps: List<Place>) = start?.let { s -> courseTimes(ps, s.startAt, s.walkSeconds.takeIf { ps.map { p -> p.id } == initialIds }, s.movedMeals, stayTimes = stayTimes) }
    fun linkFor(ps: List<Place>) = shareLink(ps, course, timesFor(ps))
    // Of the places it was opened with, as many from the first as one code holds; a longer course is cut and says so.
    val opened = remember(open) { initialIds.distinct().mapNotNull { byId[it] } }
    val fit = remember(opened) { placesThatFit(opened) { linkFor(it) } }
    // Null until places are taken out or added here.
    var edited by rememberSaveable { mutableStateOf<List<String>?>(null) }
    val chosen = edited ?: opened.take(fit).map { it.id }
    val picked = chosen.mapNotNull { byId[it] }
    val times = remember(picked, start) { timesFor(picked) }
    // Taking a stop out can make the code larger (a course back under a day carries its times again): too large shows the notice.
    val qr = remember(picked, times) { if (picked.isEmpty()) null else shareQr(shareLink(picked, course, times)) }
    val others = open.filter { it.id !in chosen }
    // Another phone's camera reads it from this screen.
    FullBrightness(qr != null)

    fun toggle(id: String) {
        if (id in chosen) {
            edited = chosen - id
            return
        }
        val p = byId[id] ?: return
        when {
            picked.size >= MAX_SHARE -> Toast.makeText(ctx, "한 번에 ${MAX_SHARE}곳까지 담을 수 있어요.", Toast.LENGTH_SHORT).show()
            shareQr(linkFor(picked + p)) == null -> Toast.makeText(ctx, SHARE_FULL, Toast.LENGTH_LONG).show()
            else -> edited = chosen + id
        }
    }
    fun send(code: QrMatrix) = scope.launch {
        try {
            QrImage.send(ctx, QrImage.write(ctx, code, shareCaption(picked.size, course)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SnapSpot", "sharing the QR picture failed", e)
            Toast.makeText(ctx, "QR 이미지를 보내지 못했어요. 화면의 QR을 찍어서 받아 주세요.", Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding()) {
        // Same header as settings: only back in the bar, the title big under it and scrolling with the list.
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onBack) }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = SnapSpace.gutter, end = SnapSpace.gutter, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
        ) {
            item(key = "title") {
                BigTitle(null, if (course) "코스 공유" else "장소 공유", Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp))
            }
            if (edited == null && fit in 1 until opened.size) item(key = "cut") { Notice(shareCutText(opened.size, fit, course)) }
            item(key = "qr") {
                Column(
                    Modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface).padding(SnapSpace.card),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when {
                        picked.isEmpty() -> Notice("공유할 장소를 아래에서 골라 주세요.")
                        qr == null -> Notice("담을 내용이 너무 길어요. 장소를 몇 곳 빼 주세요.")
                        else -> QrView(qr, "장소 ${picked.size}곳이 담긴 QR")
                    }
                    // The times are this course's own; the two lines under them are the same on every share.
                    if (times != null) Text(sharedTimesText(times), Modifier.fillMaxWidth(), style = SnapType.label.copy(color = SnapColors.ink))
                    Text(SHARE_HOW, Modifier.fillMaxWidth(), style = SnapType.meta)
                    Text(if (course) SHARE_PRIVACY_COURSE else SHARE_PRIVACY, Modifier.fillMaxWidth(), style = SnapType.meta)
                }
            }
            item(key = "head") {
                Text(sharedCountText(picked.size), style = SnapType.label, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            }
            items(picked, key = { it.id }) { p -> PickRow(p, chosen.indexOf(p.id) + 1, course) { toggle(p.id) } }
            if (others.isNotEmpty()) item(key = "others") {
                Text("저장한 다른 장소", style = SnapType.label, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            }
            items(others, key = { it.id }) { p -> PickRow(p, null, course) { toggle(p.id) } }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = SnapSpace.gutter, vertical = 12.dp)) {
            PrimaryButton(SHARE_SEND, { qr?.let(::send) }, Modifier.fillMaxWidth(), enabled = qr != null)
        }
    }
}

/** Over the list of picked places. */
internal fun sharedCountText(count: Int): String = "${count}곳을 담았어요 · QR을 찍어서 읽을 수 있는 만큼 담겨요"

/** Over the code when the course it was opened with did not all fit, by its length or by [MAX_SHARE]. */
internal fun shareCutText(total: Int, fit: Int, course: Boolean): String =
    "${if (course) "코스" else "고른 장소"} ${total}곳 중 앞의 ${fit}곳만 담았어요. 더 담으면 QR이 너무 촘촘해져서 찍어도 읽히지 않아요."

/** Under the code in the sent picture, where there is no app around it to explain. */
internal fun shareCaption(count: Int, course: Boolean): String =
    "SnapSpot ${if (course) "코스" else "장소"} ${count}곳 · 카메라로 찍거나 앱의 갤러리로 넣어 주세요"

/** The times the code carries, so the sender knows what the others will see. */
internal fun sharedTimesText(t: CourseTimes): String =
    "${minuteText(t.startMinute)}쯤 시작해서 ${minuteText(t.endMinute)}쯤 끝나는 코스로 담겨요."

@Composable
private fun QrView(qr: QrMatrix, description: String) {
    Canvas(Modifier.fillMaxWidth().aspectRatio(1f).semantics { contentDescription = description }) {
        // Whole pixels, for the squares and where they start: fractions would leave hairlines between them.
        val cells = qr.size + 2 * QR_QUIET
        val cell = (size.minDimension / cells).toInt().toFloat()
        val start = ((size.minDimension - cell * cells) / 2).toInt() + cell * QR_QUIET
        for (y in 0 until qr.size) for (x in 0 until qr.size) if (qr[x, y]) {
            drawRect(SnapColors.ink, Offset(start + x * cell, start + y * cell), Size(cell, cell))
        }
    }
}

@Composable
private fun PickRow(p: Place, number: Int?, course: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface)
            .toggleable(value = number != null, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = SnapSpace.card, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(on = number != null, number = number.takeIf { course })
        // A place found by name has no photo: no grey square for it.
        p.imageUri?.takeIf { it.isNotBlank() }?.let { Shot(it, 40.dp, 40.dp) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(p.name, style = SnapType.title.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(p.address.ifBlank { p.category }, style = SnapType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

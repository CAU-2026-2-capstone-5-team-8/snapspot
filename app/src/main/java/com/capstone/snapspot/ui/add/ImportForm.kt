package com.capstone.snapspot.ui.add

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.SharedPlace
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.core.model.Place
import com.capstone.snapspot.core.savedIn
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.CheckMark
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType

/** Places received through a QR code or a link: tap to leave one out. Ones already saved are shown but not saved again. */
@Composable
fun ImportForm(import: SharedImport, saved: List<Place>, here: Coords?, onToggle: (Int) -> Unit) {
    val already = import.places.map { it.savedIn(saved) != null }
    Column(verticalArrangement = Arrangement.spacedBy(SnapSpace.gap)) {
        BigTitle(
            if (import.course) "공유받은 코스예요" else "공유받은 장소예요", "${import.places.size}곳을 받았어요",
            Modifier.padding(start = 4.dp, top = 4.dp),
        )
        Text(importHint(import.course, allSaved = already.all { it }), style = SnapType.meta, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        import.times?.let { Text(receivedTimesText(it), style = SnapType.meta, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)) }
        import.places.forEachIndexed { i, p ->
            val time = import.times?.let { t -> t.stops.getOrNull(i)?.let { listOfNotNull(receivedTimeText(t.startMinute, it), receivedMealReason(it)) } }.orEmpty()
            ImportRow(p, i + 1, import.course, time, picked = i in import.picked, saved = already[i], here = here) { onToggle(i) }
        }
    }
}

@Composable
private fun ImportRow(p: SharedPlace, number: Int, course: Boolean, time: List<String>, picked: Boolean, saved: Boolean, here: Coords?, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface)
            .toggleable(value = picked, enabled = !saved, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = SnapSpace.card, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A saved place still shows its stop number (or a check), in grey: it is in the course, just not saved again.
        CheckMark(on = picked, number = number.takeIf { course }, done = saved)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(p.name, style = SnapType.title.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(p.category, p.address).filter { it.isNotBlank() }.joinToString(" · "), style = SnapType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
            p.endDate?.let { Text("${it}까지", style = SnapType.meta) }
            // The time itself is heavier, so it does not read as a second address line; the reason under it stays plain.
            time.forEachIndexed { i, line ->
                Text(line, style = SnapType.meta.copy(color = SnapColors.ink2, fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal))
            }
        }
        when {
            saved -> Text("저장했어요", style = SnapType.label.copy(color = SnapColors.muted))
            here != null -> Text(formatDistance(distanceMeters(here, Coords(p.latitude, p.longitude))), style = SnapType.label)
        }
    }
}

package com.capstone.snapspot.ui.add

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.core.Candidate
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Field
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.Notice
import com.capstone.snapspot.ui.components.PrimaryButton
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType

/** Type a place's name, pick it from Kakao's results, then confirm it in the add form. */
@Composable
fun SearchScreen(vm: SearchViewModel, onPick: (Candidate) -> Unit, onOpenSaved: (String) -> Unit, onBack: () -> Unit) {
    val query by vm.query.collectAsState()
    val state by vm.state.collectAsState()
    val here by vm.here.collectAsState()
    val places by vm.places.collectAsState()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        keyboard?.hide()
        vm.submit()
    }
    // Opens ready to type; coming back from the form keeps the results in view instead.
    LaunchedEffect(Unit) { if (vm.state.value == SearchState.Idle) focus.requestFocus() }

    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        // Same header as settings: only back in the bar, the title big under it.
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onBack) }
        BigTitle(null, "이름으로 찾기", Modifier.padding(horizontal = SnapSpace.gutter).padding(start = 4.dp, top = 4.dp, bottom = 16.dp))
        Column(
            Modifier.padding(horizontal = SnapSpace.gutter).clip(SnapShapes.card).background(SnapColors.surface).padding(SnapSpace.card),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Field(
                "장소 이름", query, vm::setQuery, Modifier.focusRequester(focus),
                placeholder = "예: 성수 대림창고", onSearch = ::submit,
            )
            PrimaryButton("카카오맵에서 찾기", ::submit, Modifier.fillMaxWidth(), busy = state is SearchState.Loading)
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = SnapSpace.gap)) {
            when (val s = state) {
                SearchState.Idle -> Unit
                SearchState.Loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = SnapColors.ink, strokeWidth = 2.dp)
                }
                is SearchState.Failed -> Notice(s.message, modifier = Modifier.padding(horizontal = SnapSpace.gutter))
                is SearchState.Found ->
                    if (s.results.isEmpty()) Notice("'${s.query}'(으)로 찾은 곳이 없어요. 동네 이름을 붙이거나 더 짧게 적어 보세요.", modifier = Modifier.padding(horizontal = SnapSpace.gutter))
                    else LazyColumn(
                        contentPadding = PaddingValues(start = SnapSpace.gutter, end = SnapSpace.gutter, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(SnapSpace.gap),
                    ) {
                        items(s.results, key = { it.kakaoId ?: it.name }) { r ->
                            val saved = savedAs(r, places)
                            ResultRow(r, here, saved = saved != null) { if (saved != null) onOpenSaved(saved.id) else onPick(r) }
                        }
                    }
            }
        }
    }
}

@Composable
private fun ResultRow(c: Candidate, here: Coords?, saved: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(SnapShapes.card).background(SnapColors.surface)
            .clickable(onClickLabel = if (saved) "저장한 장소 보기" else "이 장소 고르기", onClick = onClick)
            .padding(horizontal = SnapSpace.card, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(c.name, style = SnapType.title.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(c.category, c.address).filter { it.isNotBlank() }.joinToString(" · "), style = SnapType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when {
            saved -> Text("저장했어요", style = SnapType.label.copy(color = SnapColors.muted))
            here != null -> Text(formatDistance(distanceMeters(here, Coords(c.latitude, c.longitude))), style = SnapType.label)
        }
    }
}

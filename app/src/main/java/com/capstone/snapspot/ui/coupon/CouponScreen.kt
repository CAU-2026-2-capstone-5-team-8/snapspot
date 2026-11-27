package com.capstone.snapspot.ui.coupon

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.capstone.snapspot.core.BRANCH_RADIUS_M
import com.capstone.snapspot.core.Coords
import com.capstone.snapspot.core.brandKey
import com.capstone.snapspot.core.dDay
import com.capstone.snapspot.core.daysLeft
import com.capstone.snapspot.core.distanceMeters
import com.capstone.snapspot.core.formatDistance
import com.capstone.snapspot.core.isActive
import com.capstone.snapspot.core.isUrgent
import com.capstone.snapspot.core.model.Coupon
import com.capstone.snapspot.core.swipeGroup
import com.capstone.snapspot.core.untilLabel
import com.capstone.snapspot.ui.components.BigTitle
import com.capstone.snapspot.ui.components.Card
import com.capstone.snapspot.ui.components.ConfirmDelete
import com.capstone.snapspot.ui.components.Dot
import com.capstone.snapspot.ui.components.Gap
import com.capstone.snapspot.ui.components.IconTap
import com.capstone.snapspot.ui.components.LargeShot
import com.capstone.snapspot.ui.components.NearChip
import com.capstone.snapspot.ui.components.PrimaryButton
import com.capstone.snapspot.ui.components.SecondaryButton
import com.capstone.snapspot.ui.home.COUPON_ALERT_OFF_CHIP
import com.capstone.snapspot.ui.home.HomeViewModel
import com.capstone.snapspot.ui.home.branchAlertLabel
import com.capstone.snapspot.ui.home.branchAlertsOn
import com.capstone.snapspot.ui.home.branchShortName
import com.capstone.snapspot.ui.home.couponAlertHint
import com.capstone.snapspot.ui.home.couponAlertSwitch
import com.capstone.snapspot.ui.theme.SnapColors
import com.capstone.snapspot.ui.theme.SnapShapes
import com.capstone.snapspot.ui.theme.SnapSpace
import com.capstone.snapspot.ui.theme.SnapType

/**
 * The coupon `id`. When its brand has other active coupons, a swipe left and right goes through them,
 * soonest-expiring first, with a hint above the title saying which one is open ([SwipeHint]).
 */
@Composable
fun CouponScreen(vm: HomeViewModel, id: String, onClose: () -> Unit) {
    val items by vm.coupons.collectAsState()
    val all = items.map { it.coupon }
    val current = all.firstOrNull { it.id == id }
    // Settled when the screen opens, so marking one used does not reshuffle the pages under the finger.
    val group = remember(id, current != null) { current?.let { swipeGroup(all, it, System.currentTimeMillis()) }.orEmpty() }
    if (group.size < 2) {
        FullBrightness(current != null && isActive(current, System.currentTimeMillis()))
        CouponPage(vm, current, onClose)
        return
    }
    val pager = rememberPagerState(initialPage = group.indexOfFirst { it.id == id }.coerceAtLeast(0)) { group.size }
    // Decided once for the screen, not per page: two pages are on screen mid-swipe, and swiping between usable
    // coupons should keep the screen bright without a flicker.
    val shown = group[pager.currentPage].let { g -> all.firstOrNull { it.id == g.id } ?: g }
    FullBrightness(isActive(shown, System.currentTimeMillis()))
    HorizontalPager(pager, Modifier.fillMaxSize().background(SnapColors.bg), key = { group[it].id }) { page ->
        CouponPage(vm, all.firstOrNull { it.id == group[page].id } ?: group[page], onClose, page to group.size)
    }
}

/** "2장 중 1번째" with a dot per coupon: says there is more to swipe to. */
@Composable
private fun SwipeHint(index: Int, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier.clearAndSetSemantics { contentDescription = "같은 브랜드 기프티콘 ${count}장 중 ${index + 1}번째, 옆으로 넘겨 다른 기프티콘을 볼 수 있어요" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            Dot(if (i == index) SnapColors.ink else SnapColors.line, 8.dp)
            Gap(5.dp)
        }
        Gap(3.dp)
        Text("${count}장 중 ${index + 1}번째 · 옆으로 넘겨 보세요", style = SnapType.meta)
    }
}

/** The on/off switch used for alerts, styled like the one on a place's card. */
@Composable
private fun AlertSwitch(checked: Boolean, label: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label },
        colors = SwitchDefaults.colors(
            checkedThumbColor = SnapColors.lime, checkedTrackColor = SnapColors.ink, checkedBorderColor = SnapColors.ink,
            uncheckedThumbColor = SnapColors.muted, uncheckedTrackColor = SnapColors.surface, uncheckedBorderColor = SnapColors.muted,
        ),
    )
}

/** One coupon, sized for the counter: the screenshot (with its barcode) as large as the screen allows. */
@Composable
private fun CouponPage(vm: HomeViewModel, c: Coupon?, onClose: () -> Unit, position: Pair<Int, Int>? = null) {
    val win by vm.window.collectAsState()
    val here by vm.here.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val active = c != null && isActive(c, now)
    val mutedBrands by vm.mutedBrandKeys.collectAsState()
    val mutedBranches by vm.mutedBranchIds.collectAsState()
    val brandMuted = c != null && brandKey(c.brand) in mutedBrands
    // (region id, name, distance): the id is what a branch switch mutes.
    val brandBranches = if (c == null) emptyList() else win?.branches?.entries.orEmpty().filter { it.value.brandKey == brandKey(c.brand) }
    val nearBranches: List<Triple<String, String, Double>> = here?.let { at ->
        brandBranches.map { (id, b) -> Triple(id, b.name, distanceMeters(at, Coords(b.latitude, b.longitude))) }.sortedBy { it.third }.take(3)
    }.orEmpty()
    val nearest = nearBranches.firstOrNull()?.takeIf { active && it.third <= BRANCH_RADIUS_M }
    // A branch that was switched off stays in the list wherever the user is, so it can always be switched on again.
    val branches = nearBranches + brandBranches
        .filter { (id, _) -> id in mutedBranches && nearBranches.none { it.first == id } }
        .map { (id, b) -> Triple(id, b.name, Double.MAX_VALUE) }

    // Grey behind white cards, like every other screen; the top bar and the button row sit on the same grey.
    Column(Modifier.fillMaxSize().background(SnapColors.bg).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(Icons.AutoMirrored.Filled.ArrowBack, "뒤로", onClose)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                nearest?.let { (_, name, d) -> NearChip("지금 근처 · ${branchShortName(name, c?.brand.orEmpty())} ${formatDistance(d)}") }
            }
            if (c != null) Box {
                IconTap(Icons.Filled.MoreVert, "더 보기", { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = SnapColors.surface, shape = SnapShapes.card) {
                    // For demos indoors: the alert this coupon would send near a branch. Not a button on the screen.
                    if (active) DropdownMenuItem(
                        text = { Text("알림 미리 보기", style = SnapType.body) },
                        onClick = { menu = false; vm.testCoupon(c) },
                    )
                    DropdownMenuItem(
                        text = { Text("기프티콘 삭제", style = SnapType.body.copy(color = SnapColors.danger)) },
                        onClick = { menu = false; confirmDelete = true },
                    )
                }
            }
        }
        if (c == null) {
            BigTitle(null, "기프티콘을 찾지 못했어요", Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            Text("삭제했거나 다른 기기에서 추가한 기프티콘일 수 있어요.", style = SnapType.meta, modifier = Modifier.padding(horizontal = 20.dp))
            return@Column
        }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = SnapSpace.gutter),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            position?.let { (i, n) -> SwipeHint(i, n, Modifier.padding(horizontal = 4.dp)) }
            BigTitle(c.brand, c.benefit, Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (c.usedAt != null) "사용한 기프티콘이에요" else untilLabel(c.expiresAt) ?: "유효기간 없음",
                    style = SnapType.body.copy(color = SnapColors.ink2),
                    modifier = Modifier.weight(1f),
                )
                if (active) dDay(daysLeft(c, now))?.let {
                    Text(it, style = SnapType.title.copy(color = if (isUrgent(c, now)) SnapColors.urgent else SnapColors.ink))
                }
            }
            Card {
                Box(Modifier.fillMaxWidth().padding(12.dp)) { LargeShot(c.imageUri) }
            }
            if (active) Card {
                val key = brandKey(c.brand)
                val anyBranchMuted = brandBranches.any { it.key in mutedBranches }
                Column(Modifier.fillMaxWidth().padding(horizontal = SnapSpace.card, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        // Bold: the whole brand's switch, above the per-branch ones.
                        Text(couponAlertSwitch(c.brand), style = SnapType.title.copy(fontSize = 15.sp), modifier = Modifier.weight(1f))
                        AlertSwitch(!brandMuted, couponAlertSwitch(c.brand)) { vm.setBrandMuted(key, !it) }
                    }
                    couponAlertHint(brandMuted, anyBranchMuted)?.let {
                        Text(it, style = SnapType.meta, modifier = Modifier.padding(bottom = 6.dp))
                    }
                }
            }
            if (active && branches.isNotEmpty()) Card {
                Column(Modifier.fillMaxWidth().padding(horizontal = SnapSpace.card, vertical = 6.dp)) {
                    // No bottom padding: the first row's 48dp switch already leaves space above its text.
                    Text("가까운 지점 알림", style = SnapType.label, modifier = Modifier.padding(top = 12.dp))
                    branches.forEach { (regionId, name, d) ->
                        val on = branchAlertsOn(brandMuted, regionId, mutedBranches)
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                branchShortName(name, c.brand), style = SnapType.body.copy(color = if (on) SnapColors.ink else SnapColors.muted),
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Gap(8.dp)
                            if (!on) Text(COUPON_ALERT_OFF_CHIP, style = SnapType.label.copy(color = SnapColors.muted))
                            else if (d <= BRANCH_RADIUS_M) NearChip() else Text(formatDistance(d), style = SnapType.label)
                            Gap(8.dp)
                            AlertSwitch(on, branchAlertLabel(name), enabled = !brandMuted) { vm.setBranchMuted(regionId, !it) }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SnapSpace.gutter, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(SnapSpace.gap),
        ) {
            if (active) {
                PrimaryButton("사용했어요", { vm.markUsed(c); onClose() }, Modifier.fillMaxWidth())
            } else {
                SecondaryButton("기프티콘 삭제", { confirmDelete = true }, Modifier.fillMaxWidth())
            }
        }
    }

    if (confirmDelete && c != null) {
        ConfirmDelete(
            "${c.brand} 기프티콘 삭제", "이 기프티콘의 지점 알림도 함께 꺼져요.",
            onConfirm = { confirmDelete = false; onClose(); vm.deleteCoupon(c) },
            onDismiss = { confirmDelete = false },
        )
    }
}

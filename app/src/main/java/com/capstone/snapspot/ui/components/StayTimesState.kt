package com.capstone.snapspot.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import com.capstone.snapspot.SnapSpotApp
import com.capstone.snapspot.core.StayTimes

/** The stays set in 설정 > 머무는 시간, kept current while the screen is open. Previews get the defaults. */
@Composable
fun rememberStayTimes(): StayTimes {
    val app = LocalContext.current.applicationContext as? SnapSpotApp ?: return StayTimes()
    val settings by app.container.settings.state.collectAsState()
    return settings.stayTimes()
}

package com.capstone.snapspot.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The home-screen widgets' "모노 화이트" palette (`ui/widget/WidgetStyle.kt`). Separate from [SnapColors] on
 * purpose: widgets carry no app lime or brand colors, only black, greys and one red for an urgent D-day.
 * Mirrored in `res/drawable/widget_*.xml`, which cannot read Kotlin.
 */
object MonoColors {
    val surface = Color(0xFFFFFFFF)
    val ink = Color(0xFF111214)
    val muted = Color(0xFF8A8F98)
    val line = Color(0xFFEEF0F2)
    val fill = Color(0xFFF4F5F7)
    val faint = Color(0xFFD0D4DA)
    val urgent = Color(0xFFE5484D)
    val onInk = Color(0xFFFFFFFF)
}

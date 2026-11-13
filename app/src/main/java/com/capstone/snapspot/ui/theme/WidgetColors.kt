package com.capstone.snapspot.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The home-screen widgets' colors: the app's ink + lime on a white card (Figma "N2. 합친 구성 (앱 색상)").
 * Ink carries text and the selected state; lime appears only as text or icons on an ink block (selected chip,
 * today, the used check, a switched-on tile), like the app's dark buttons. No brand colors on widgets.
 * Mirrored in `res/drawable/widget_*.xml` and `ic_w_*.xml`, which cannot read Kotlin.
 */
object WidgetColors {
    val surface = SnapColors.surface
    val ink = SnapColors.ink
    val muted = SnapColors.muted
    val line = SnapColors.line
    /** Chips, buttons, the selected row, the barcode well. */
    val fill = SnapColors.bg
    /** Unchecked circle outline, inactive page dot, switched-off track: between [line] and [muted]. */
    val faint = Color(0xFFD1D6DB)
    val urgent = SnapColors.urgent
    /** Text and icons on an ink block. */
    val onInk = SnapColors.lime
}

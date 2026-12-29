package com.jetsetslow.omniterm.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Corner radii ("Console", docs/design/UI_DIRECTION.md section 4.2): small and few. Lists are
 * full-bleed rows with hairlines between them, no radius at all.
 */
object OmniShapes {
    /** A badge or a status tag. */
    val badgeRadius: Dp = 4.dp

    /** A key in the terminal's extra-keys row. */
    val keyRadius: Dp = 6.dp

    /** Chips, buttons and fields. */
    val controlRadius: Dp = 8.dp

    /** The add button, sheets and dialogs. */
    val sheetRadius: Dp = 16.dp

    val badge = RoundedCornerShape(badgeRadius)
    val key = RoundedCornerShape(keyRadius)
    val control = RoundedCornerShape(controlRadius)
    val sheet = RoundedCornerShape(sheetRadius)

    /** Material's scale on the same radii, so stock dialogs, menus, chips and fields match. */
    val material = Shapes(
        extraSmall = RoundedCornerShape(badgeRadius),
        small = control,
        medium = control,
        large = sheet,
        extraLarge = sheet,
    )
}

/**
 * Spacing on a 4 dp grid. Steps of 4, 8, 12, 16 and 24; screens keep a 16 dp gutter. Uniform padding
 * everywhere is one of the tells the redesign removes, so a step is chosen for what it separates.
 */
object OmniSpace {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 12.dp
    val l: Dp = 16.dp
    val xl: Dp = 24.dp

    /** The left and right margin of a screen's content. */
    val gutter: Dp = 16.dp

    /** The smallest touch target, even where the drawn control is smaller. */
    val minTouch: Dp = 48.dp

    /**
     * A dense bar's drawn control (an extra key, a quick action): its touch target is still
     * [minTouch], which Compose gives a smaller clickable without taking layout space.
     */
    val compactControl: Dp = 36.dp

    /** A host row's least height: name, address and metrics in two or three lines. */
    val hostRowMin: Dp = 76.dp

    /** A plain one- or two-line list row. */
    val rowMin: Dp = 56.dp
}

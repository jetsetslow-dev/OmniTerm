package com.jetsetslow.omniterm.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * The type scale ("Console", docs/design/UI_DIRECTION.md section 4.2), built from two families: a
 * UI face (Public Sans) for words, and a mono face (JetBrains Mono) only for data: addresses,
 * values, paths, commands and the terminal. Sentence case everywhere; nothing smaller than 11 sp.
 *
 * The families come in as parameters, so this file holds no Android resource and moves to the shared
 * iOS code unchanged; [OmniFonts] loads them on Android.
 */
@Immutable
class OmniTypeScale(ui: FontFamily, mono: FontFamily) {
    /** A screen's name in the top bar. */
    val screenTitle = style(ui, FontWeight.SemiBold, 20.sp, 26.sp)

    /** A row's name: a host, a container, a file. */
    val rowName = style(ui, FontWeight.SemiBold, 16.sp, 22.sp)

    /** A section heading inside a screen, sentence case, no tracking. */
    val section = style(ui, FontWeight.SemiBold, 14.sp, 20.sp)

    val body = style(ui, FontWeight.Normal, 14.sp, 20.sp)

    /** A field's label, a chip, a row's second line. */
    val label = style(ui, FontWeight.Medium, 12.sp, 16.sp)

    /** The smallest text in the app: a badge, a caption. */
    val caption = style(ui, FontWeight.Medium, FLOOR, 16.sp)

    /** A value beside its label: an address, a percentage, a path. Tabular by being mono. */
    val data = style(mono, FontWeight.Normal, 13.sp, 18.sp)

    /** Dense data: a metric inside a row, a column of numbers. */
    val dataSmall = style(mono, FontWeight.Normal, 12.sp, 16.sp)

    /** The one large number on a detail screen. */
    val bigValue = style(mono, FontWeight.Medium, 30.sp, 36.sp)

    /** Material's roles on the same scale, so every stock component speaks it too. */
    val material = Typography(
        displayLarge = style(ui, FontWeight.Normal, 57.sp, 64.sp),
        displayMedium = style(ui, FontWeight.Normal, 45.sp, 52.sp),
        displaySmall = style(ui, FontWeight.Normal, 36.sp, 44.sp),
        headlineLarge = style(ui, FontWeight.SemiBold, 32.sp, 40.sp),
        headlineMedium = style(ui, FontWeight.SemiBold, 28.sp, 36.sp),
        headlineSmall = style(ui, FontWeight.SemiBold, 24.sp, 32.sp),
        titleLarge = screenTitle,
        titleMedium = rowName,
        titleSmall = section,
        bodyLarge = style(ui, FontWeight.Normal, 16.sp, 22.sp),
        bodyMedium = body,
        bodySmall = style(ui, FontWeight.Normal, 12.sp, 16.sp),
        labelLarge = style(ui, FontWeight.Medium, 14.sp, 20.sp),
        labelMedium = label,
        labelSmall = caption,
    )

    companion object {
        /** No text in the app is smaller. */
        val FLOOR: TextUnit = 11.sp

        private fun style(family: FontFamily, weight: FontWeight, size: TextUnit, lineHeight: TextUnit) = TextStyle(
            fontFamily = family,
            fontWeight = weight,
            fontSize = size,
            lineHeight = lineHeight,
            letterSpacing = 0.sp,
        )
    }
}

/** System families until [OmniFonts] provides the bundled ones (previews, tests without resources). */
internal val LocalOmniType = staticCompositionLocalOf { OmniTypeScale(FontFamily.SansSerif, FontFamily.Monospace) }

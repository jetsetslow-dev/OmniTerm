package com.jetsetslow.omniterm.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** The Material colour scheme of [kind], from its [OmniPalette]. */
fun omniColorScheme(kind: OmniThemeKind): ColorScheme = omniPalette(kind).toColorScheme()

/**
 * The app's theme on every platform. Each platform's entry point brings what only it has: its bundled
 * fonts as [type], and on Android 12 and newer a wallpaper [colorScheme].
 */
@Composable
fun OmniMaterialTheme(
    kind: OmniThemeKind,
    type: OmniTypeScale,
    colorScheme: ColorScheme = omniColorScheme(kind),
    /** App-wide font scale multiplier from the Settings "Text size" option. */
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    // Override the density's fontScale so every `.sp` (including each screen's explicit sizes)
    // scales uniformly with the user's choice.
    val base = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(base.density, base.fontScale * fontScale),
        LocalOmniStatusColors provides omniStatusColors(kind),
        LocalOmniThemeKind provides kind,
        LocalOmniType provides type,
    ) {
        MaterialTheme(colorScheme = colorScheme, typography = type.material, shapes = OmniShapes.material, content = content)
    }
}

package com.jetsetslow.omniterm.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** The five app themes Settings offers. Dynamic colour, when on, reads as Light or Dark. */
enum class OmniThemeKind { Light, Dark, Amoled, HighContrastLight, HighContrastDark;

    val isDark: Boolean get() = this == Dark || this == Amoled || this == HighContrastDark
}

/** Which theme the settings choose: high contrast wins, AMOLED only changes a dark theme. */
fun omniThemeKind(darkTheme: Boolean, highContrast: Boolean, amoled: Boolean): OmniThemeKind = when {
    highContrast && darkTheme -> OmniThemeKind.HighContrastDark
    highContrast -> OmniThemeKind.HighContrastLight
    amoled && darkTheme -> OmniThemeKind.Amoled
    darkTheme -> OmniThemeKind.Dark
    else -> OmniThemeKind.Light
}

/**
 * Colours that mean something: a state (ok, warning, error, running/info), a neutral second ink,
 * and the marks drawn behind values (a bar in its normal range, a gauge's empty track, a chart's
 * gridlines, muted text). Each theme has its own set ([OmniPalette.toStatusColors]), so the same
 * meaning stays readable on its surfaces: text 4.5:1 or more (7:1 in High Contrast), bars and
 * marks 3:1 or more.
 *
 * Screens read them through [OmniTheme.status], never as raw colours: a fixed neon green on white
 * was 1.5:1 (`StatusColorGuardTest` keeps new code from painting one directly).
 */
@Immutable
data class OmniStatusColors(
    /** Online, passed, healthy. */
    val ok: Color,
    /** Needs attention: connecting, a threshold crossed. */
    val warn: Color,
    /** Failed, offline, critical, destructive. */
    val error: Color,
    /** Running, informational: the theme's accent. */
    val info: Color,
    /** A second, neutral ink for marks that carry no state (no colour of its own in Console). */
    val accent: Color,
    /** A milder alarm than [error]. Console spends one colour on warnings, so it equals [warn] there. */
    val caution: Color,
    /** Muted text, and a host with no reading yet ("unknown"). */
    val muted: Color,
    /** The empty part of a gauge or bar. */
    val track: Color,
    /** Chart gridlines: 3:1 on every surface, a low-chroma grey so no host's line is taken for one. */
    val grid: Color,
    /** A metric bar in its normal range: grey, so colour is left for the warning and critical ranges. */
    val bar: Color,
)

internal val DarkStatusColors = ConsoleDark.toStatusColors()
internal val LightStatusColors = ConsoleLight.toStatusColors()
internal val HighContrastLightStatusColors = HighContrastLight.toStatusColors()
internal val HighContrastDarkStatusColors = HighContrastDark.toStatusColors()

/** The status colours of [kind]. Dark and AMOLED share one set. */
fun omniStatusColors(kind: OmniThemeKind): OmniStatusColors = when (kind) {
    OmniThemeKind.Light -> LightStatusColors
    OmniThemeKind.Dark, OmniThemeKind.Amoled -> DarkStatusColors
    OmniThemeKind.HighContrastLight -> HighContrastLightStatusColors
    OmniThemeKind.HighContrastDark -> HighContrastDarkStatusColors
}

internal val LocalOmniStatusColors = staticCompositionLocalOf { DarkStatusColors }
internal val LocalOmniThemeKind = staticCompositionLocalOf { OmniThemeKind.Dark }

/** The current theme's own colours, beside `MaterialTheme.colorScheme`. */
object OmniTheme {
    val status: OmniStatusColors
        @Composable @ReadOnlyComposable get() = LocalOmniStatusColors.current

    val kind: OmniThemeKind
        @Composable @ReadOnlyComposable get() = LocalOmniThemeKind.current

    /** The type scale: screen title, row name, section, body, label, data. */
    val type: OmniTypeScale
        @Composable @ReadOnlyComposable get() = LocalOmniType.current
}

/** WCAG 2.1 contrast ratio between two opaque colours (1 to 21). */
fun contrastRatio(first: Color, second: Color): Float {
    val a = first.luminance()
    val b = second.luminance()
    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
}

/**
 * Black or white, whichever reads better on [background]: the text on a button filled with a status
 * colour. One of the two always reaches 4.58:1 or more.
 */
fun readableOn(background: Color): Color =
    if (contrastRatio(Color.Black, background) >= contrastRatio(Color.White, background)) Color.Black else Color.White

/**
 * A pane that is black in every theme, like a terminal: the log viewer, terminal-look command output
 * and the lock screen. Its text keeps the dark theme's colours, which a light theme's would not suit.
 */
object OmniBlackPane {
    val background: Color = Color.Black
    val text: Color = Color.White
    /** Timestamps, placeholders and other secondary text: 8:1 on black. */
    val muted: Color = Color(0xFF9CA3AF)
    /** Behind the [muted] text of a button that cannot be used yet; the theme's own is black on black in a light theme. */
    val disabledButton: Color = Color(0xFF2B2F36)
    val status: OmniStatusColors = DarkStatusColors
}

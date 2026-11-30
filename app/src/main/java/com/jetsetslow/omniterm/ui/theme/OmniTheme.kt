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
 * Colours that mean something: a state (ok, warning, error, running/info), the app's second accent,
 * and the neutral marks drawn behind values (a gauge's empty track, a chart's gridlines, muted text
 * and the ring of a host with no score yet). Each theme has its own set, so the same meaning stays
 * readable on its surfaces: text 4.5:1 or more, dots, rings and bars 3:1 or more.
 *
 * Screens read them through [OmniTheme.status], never from [OmniColors]: a fixed neon green on
 * white was 1.5:1 (`StatusColorGuardTest` keeps new code from painting one directly).
 */
@Immutable
data class OmniStatusColors(
    /** Online, passed, healthy. */
    val ok: Color,
    /** Needs attention: connecting, a threshold crossed. */
    val warn: Color,
    /** Failed, offline, critical, destructive. */
    val error: Color,
    /** Running, informational, the app's first accent. */
    val info: Color,
    /** The app's second accent (no state). */
    val accent: Color,
    /** A milder alarm than [error], between it and [warn]. */
    val caution: Color,
    /** Muted text, and a host with no reading yet ("unknown"). */
    val muted: Color,
    /** The empty part of a gauge or ring. */
    val track: Color,
    /** Chart gridlines: 3:1 on every surface, a low-chroma grey so no host's line is taken for one. */
    val grid: Color,
)

// Dark and AMOLED keep the neon hues. Red and purple are lifted slightly (same hue) to reach 4.5:1
// on the raised dark cards; muted, the track and the gridlines are brighter than the old border.
// Muted is text, so it is 4.5:1 on every dark surface too (#5F7B9E was 3.96:1 on a card).
internal val DarkStatusColors = OmniStatusColors(
    ok = OmniColors.green,
    warn = OmniColors.amber,
    error = Color(0xFFFF4468),
    info = OmniColors.cyan,
    accent = Color(0xFFE23AFF),
    caution = OmniColors.orange,
    muted = Color(0xFF758EAC),
    track = OmniColors.border,
    grid = Color(0xFF637187),
)

// The same hues, deep enough for white and pale grey surfaces; muted text too (#6B778A was 3.55:1
// on the deepest light surface).
internal val LightStatusColors = OmniStatusColors(
    ok = Color(0xFF00733B),
    warn = Color(0xFF885B00),
    error = Color(0xFFC3002B),
    info = Color(0xFF006F7C),
    accent = Color(0xFFAA00C7),
    caution = Color(0xFFA74700),
    muted = Color(0xFF5B6676),
    track = Color(0xFFD5DCE6),
    grid = Color(0xFF78808C),
)

// Darker again: 7:1 or more on every High Contrast Light surface.
internal val HighContrastLightStatusColors = OmniStatusColors(
    ok = Color(0xFF00572D),
    warn = Color(0xFF664400),
    error = Color(0xFF9A001E),
    info = Color(0xFF00525C),
    accent = Color(0xFF820098),
    caution = Color(0xFF7D3500),
    muted = Color(0xFF5C5C5C),
    track = Color(0xFFC4C4C4),
    grid = Color(0xFF767676),
)

// Brighter than Dark's: 7:1 or more on black, 4.5:1 or more on every raised High Contrast Dark surface.
internal val HighContrastDarkStatusColors = OmniStatusColors(
    ok = Color(0xFF4DFF9A),
    warn = Color(0xFFFFC233),
    error = Color(0xFFFF6B7F),
    info = Color(0xFF4DF0FF),
    accent = Color(0xFFEE8AFF),
    caution = Color(0xFFFF9749),
    muted = Color(0xFFA3A3A3),
    track = Color(0xFF3D3D3D),
    grid = Color(0xFF9E9E9E),
)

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
    val status: OmniStatusColors = DarkStatusColors
}

package com.jetsetslow.omniterm.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The terminal's colours for one theme. The 16 base ANSI colours come from the emulator's xterm
 * palette unless a theme replaces them: [ansiFgOverride] for text, [ansiBgOverride] for coloured
 * cell backgrounds. Each holds 16 ARGB values, indexed like the xterm palette.
 */
class TerminalPalette(
    val background: Color,
    val foreground: Color,
    val cursor: Color,
    val ansiFgOverride: IntArray? = null,
    val ansiBgOverride: IntArray? = null,
)

// ANSI-16 text colours for the light terminal theme: same hue identity as the dark palette but deep
// enough to clear contrast on the near-white background (bright yellow/white/cyan were unreadable).
internal val LIGHT_ANSI_FG = intArrayOf(
    0xFF000000.toInt(), // 0 black
    0xFFC42B1C.toInt(), // 1 red
    0xFF0E7A0B.toInt(), // 2 green
    0xFF8A6A00.toInt(), // 3 yellow → dark amber
    0xFF0451A5.toInt(), // 4 blue
    0xFFA1259E.toInt(), // 5 magenta
    0xFF067A8C.toInt(), // 6 cyan
    0xFF555F6E.toInt(), // 7 white → readable grey
    0xFF66707F.toInt(), // 8 bright black
    0xFFD13438.toInt(), // 9 bright red
    0xFF10893E.toInt(), // 10 bright green
    0xFF9A7100.toInt(), // 11 bright yellow
    0xFF2563EB.toInt(), // 12 bright blue
    0xFFB4009E.toInt(), // 13 bright magenta
    0xFF038387.toInt(), // 14 bright cyan
    0xFF24292F.toInt(), // 15 bright white → near-black
)

/**
 * Solarized's own 16 ANSI colours (Ethan Schoonover, https://ethanschoonover.com/solarized/),
 * for text and for coloured backgrounds, as Solarized terminals map them.
 */
internal val SOLARIZED_ANSI = intArrayOf(
    0xFF073642.toInt(), // 0 black: base02
    0xFFDC322F.toInt(), // 1 red
    0xFF859900.toInt(), // 2 green
    0xFFB58900.toInt(), // 3 yellow
    0xFF268BD2.toInt(), // 4 blue
    0xFFD33682.toInt(), // 5 magenta
    0xFF2AA198.toInt(), // 6 cyan
    0xFFEEE8D5.toInt(), // 7 white: base2
    0xFF002B36.toInt(), // 8 bright black: base03
    0xFFCB4B16.toInt(), // 9 bright red: orange
    0xFF586E75.toInt(), // 10 bright green: base01
    0xFF657B83.toInt(), // 11 bright yellow: base00
    0xFF839496.toInt(), // 12 bright blue: base0
    0xFF6C71C4.toInt(), // 13 bright magenta: violet
    0xFF93A1A1.toInt(), // 14 bright cyan: base1
    0xFFFDF6E3.toInt(), // 15 bright white: base3
)

// High Contrast Dark: every ANSI text colour 6.9:1 or more on black (xterm's dark red was 3.6:1,
// its bright black 2.5:1). Same hues, lifted.
internal val HIGH_CONTRAST_DARK_ANSI_FG = intArrayOf(
    0xFF000000.toInt(), // 0 black (text on black stays invisible, as everywhere)
    0xFFFF6B6B.toInt(), // 1 red
    0xFF5CFF5C.toInt(), // 2 green
    0xFFFFFF55.toInt(), // 3 yellow
    0xFF7FA7FF.toInt(), // 4 blue
    0xFFFF6BFF.toInt(), // 5 magenta
    0xFF55FFFF.toInt(), // 6 cyan
    0xFFE5E5E5.toInt(), // 7 white
    0xFF949494.toInt(), // 8 bright black
    0xFFFF8C8C.toInt(), // 9 bright red
    0xFF8CFF8C.toInt(), // 10 bright green
    0xFFFFFF8C.toInt(), // 11 bright yellow
    0xFFA6C1FF.toInt(), // 12 bright blue
    0xFFFF99FF.toInt(), // 13 bright magenta
    0xFF99FFFF.toInt(), // 14 bright cyan
    0xFFFFFFFF.toInt(), // 15 bright white
)

/**
 * The terminal theme [key] chose in Settings ("system" follows the app theme [kind]), with [scheme]
 * the app's colours. Dark and AMOLED keep xterm's ANSI colours.
 */
fun terminalPalette(key: String, kind: OmniThemeKind, scheme: ColorScheme): TerminalPalette = when (key) {
    "solarized_dark" -> TerminalPalette(Color(0xFF002B36), Color(0xFFEEE8D5), Color(0xFFB58900), SOLARIZED_ANSI, SOLARIZED_ANSI)
    "matrix" -> TerminalPalette(Color(0xFF050805), Color(0xFF8CFF9A), Color(0xFF00FF41))
    "omni_dark" -> TerminalPalette(OmniColors.bg0, OmniColors.textPrimary, OmniColors.cyan)
    "light" -> TerminalPalette(Color(0xFFFFFFFF), Color(0xFF111827), Color(0xFF005FCC), LIGHT_ANSI_FG)
    else -> when {
        !kind.isDark -> TerminalPalette(Color(0xFFFFFFFF), Color(0xFF111827), scheme.primary, LIGHT_ANSI_FG)
        kind == OmniThemeKind.HighContrastDark ->
            TerminalPalette(scheme.background, scheme.onBackground, scheme.primary, HIGH_CONTRAST_DARK_ANSI_FG)
        else -> TerminalPalette(scheme.background, scheme.onBackground, scheme.primary)
    }
}

package com.jetsetslow.omniterm.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The terminal's colours for one theme. The 16 base ANSI colours come from the emulator's xterm
 * palette unless a theme replaces them: [ansiFgOverride] for text, [ansiBgOverride] for coloured
 * cell backgrounds. Each holds 16 ARGB values, indexed like the xterm palette. Bold text keeps its
 * colour and is drawn heavier; the terminal has no selection colour (text is copied from a dialog).
 */
class TerminalPalette(
    val background: Color,
    val foreground: Color,
    val cursor: Color,
    val ansiFgOverride: IntArray? = null,
    val ansiBgOverride: IntArray? = null,
)

/**
 * A terminal colour scheme Settings offers: its stored [key] and the [label] it shows. The audit of
 * every scheme (contrast of each colour, sources and licences) is in docs/design/UI_DIRECTION.md.
 */
class TerminalScheme(val key: String, val label: String)

/** Every scheme, in Settings' order. The first follows the app's theme. */
val TERMINAL_SCHEMES: List<TerminalScheme> = listOf(
    TerminalScheme("system", "App theme"),
    TerminalScheme("omni_dark", "Omni Dark"),
    TerminalScheme("solarized_dark", "Solarized"),
    TerminalScheme("solarized_light", "Solarized Light"),
    TerminalScheme("gruvbox_dark", "Gruvbox"),
    TerminalScheme("nord", "Nord"),
    TerminalScheme("dracula", "Dracula"),
    TerminalScheme("catppuccin_mocha", "Catppuccin"),
    TerminalScheme("matrix", "Matrix"),
    TerminalScheme("light", "Light"),
)

/** [key] if it names a scheme, otherwise "system": a stored or restored value from elsewhere. */
fun knownTerminalScheme(key: String?): String =
    key?.takeIf { k -> TERMINAL_SCHEMES.any { it.key == k } } ?: TERMINAL_SCHEMES.first().key

// Dark terminals: xterm's colours (MIT/X11 licence) with the three that fell below 4.5:1 on a
// near-black background lifted, same hue: red (3.3:1), magenta (4.1:1) and bright black (2.3:1).
// Every colour 1 to 15 is 5.4:1 or more on the Dark terminal's #0B0E10.
internal val CONSOLE_DARK_ANSI_FG = intArrayOf(
    0xFF000000.toInt(), // 0 black (text on black stays invisible, as everywhere)
    0xFFF14C4C.toInt(), // 1 red
    0xFF00CD00.toInt(), // 2 green
    0xFFCDCD00.toInt(), // 3 yellow
    0xFF5C82FF.toInt(), // 4 blue (lifted in the emulator's own palette)
    0xFFD25FD2.toInt(), // 5 magenta
    0xFF00CDCD.toInt(), // 6 cyan
    0xFFE5E5E5.toInt(), // 7 white
    0xFF828D96.toInt(), // 8 bright black
    0xFFFF4444.toInt(), // 9 bright red
    0xFF4DFF4D.toInt(), // 10 bright green
    0xFFFFFF4D.toInt(), // 11 bright yellow
    0xFF8AB4FF.toInt(), // 12 bright blue
    0xFFFF4DFF.toInt(), // 13 bright magenta
    0xFF4DFFFF.toInt(), // 14 bright cyan
    0xFFFFFFFF.toInt(), // 15 bright white
)

// ANSI-16 text colours for the light terminal theme: same hue identity as the dark palette but deep
// enough to clear 4.5:1 on white (bright yellow, white and cyan were unreadable). White and bright
// white become greys, since text in them would vanish otherwise.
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
    0xFF0F823B.toInt(), // 10 bright green (was 4.50:1, rounding down to 4.497)
    0xFF916A00.toInt(), // 11 bright yellow (was 4.43:1)
    0xFF2563EB.toInt(), // 12 bright blue
    0xFFB4009E.toInt(), // 13 bright magenta
    0xFF038387.toInt(), // 14 bright cyan
    0xFF24292F.toInt(), // 15 bright white → near-black
)

// High Contrast Light: the light set deepened to 7:1 or more on white, same hues.
internal val HIGH_CONTRAST_LIGHT_ANSI_FG = intArrayOf(
    0xFF000000.toInt(), // 0 black
    0xFFAA2518.toInt(), // 1 red
    0xFF0C6709.toInt(), // 2 green
    0xFF6F5500.toInt(), // 3 yellow → dark amber
    0xFF0451A5.toInt(), // 4 blue
    0xFF972395.toInt(), // 5 magenta
    0xFF056270.toInt(), // 6 cyan
    0xFF505967.toInt(), // 7 white → grey
    0xFF515965.toInt(), // 8 bright black
    0xFFA82629.toInt(), // 9 bright red
    0xFF0C662E.toInt(), // 10 bright green
    0xFF725400.toInt(), // 11 bright yellow
    0xFF134DCE.toInt(), // 12 bright blue
    0xFFA40090.toInt(), // 13 bright magenta
    0xFF026366.toInt(), // 14 bright cyan
    0xFF24292F.toInt(), // 15 bright white → near-black
)

/**
 * Solarized's own 16 ANSI colours (Ethan Schoonover, MIT licence, https://ethanschoonover.com/solarized/),
 * for text and for coloured backgrounds, as Solarized terminals map them. Kept canonical on purpose:
 * Solarized trades contrast for its low-glare tones (red, magenta and three of the bright colours are
 * 2.8 to 3.4:1, bright black is the background itself). The renderer still lifts any text below
 * 2.5:1 on its cell, so nothing is invisible.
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

/** These colours with some replaced: a scheme's own set, with the ones too dim for text lifted. */
private fun IntArray.with(vararg lifted: Pair<Int, Int>): IntArray =
    copyOf().also { colours -> lifted.forEach { (index, colour) -> colours[index] = colour } }

// The schemes below paint coloured backgrounds in their published colours and text in the same set
// with the dim ones lifted toward white to clear 4.5:1 on the scheme's background.

// Gruvbox Dark (Pavel Pertsev / morhetz, MIT licence, https://github.com/morhetz/gruvbox).
internal val GRUVBOX_DARK_ANSI = intArrayOf(
    0xFF282828.toInt(), // 0 black
    0xFFCC241D.toInt(), // 1 red
    0xFF98971A.toInt(), // 2 green
    0xFFD79921.toInt(), // 3 yellow
    0xFF458588.toInt(), // 4 blue
    0xFFB16286.toInt(), // 5 purple
    0xFF689D6A.toInt(), // 6 aqua
    0xFFA89984.toInt(), // 7 light gray
    0xFF928374.toInt(), // 8 bright black
    0xFFFB4934.toInt(), // 9 bright red
    0xFFB8BB26.toInt(), // 10 bright green
    0xFFFABD2F.toInt(), // 11 bright yellow
    0xFF83A598.toInt(), // 12 bright blue
    0xFFD3869B.toInt(), // 13 bright purple
    0xFF8EC07C.toInt(), // 14 bright aqua
    0xFFEBDBB2.toInt(), // 15 fg
)

internal val GRUVBOX_DARK_ANSI_FG = GRUVBOX_DARK_ANSI.with(
    1 to 0xFFDD6C67.toInt(),
    4 to 0xFF61989A.toInt(),
    5 to 0xFFBD7B99.toInt(),
    8 to 0xFF9A8C7E.toInt(),
    9 to 0xFFFB533F.toInt(),
)

// Nord (Arctic Ice Studio / Sven Greb, MIT licence, https://www.nordtheme.com).
internal val NORD_ANSI = intArrayOf(
    0xFF3B4252.toInt(), // 0 nord1
    0xFFBF616A.toInt(), // 1 nord11 red
    0xFFA3BE8C.toInt(), // 2 nord14 green
    0xFFEBCB8B.toInt(), // 3 nord13 yellow
    0xFF81A1C1.toInt(), // 4 nord9 blue
    0xFFB48EAD.toInt(), // 5 nord15 purple
    0xFF88C0D0.toInt(), // 6 nord8 cyan
    0xFFE5E9F0.toInt(), // 7 nord5
    0xFF4C566A.toInt(), // 8 nord3 bright black
    0xFFBF616A.toInt(), // 9 bright red
    0xFFA3BE8C.toInt(), // 10 bright green
    0xFFEBCB8B.toInt(), // 11 bright yellow
    0xFF81A1C1.toInt(), // 12 bright blue
    0xFFB48EAD.toInt(), // 13 bright purple
    0xFF8FBCBB.toInt(), // 14 nord7
    0xFFECEFF4.toInt(), // 15 nord6
)

internal val NORD_ANSI_FG = NORD_ANSI.with(
    1 to 0xFFCF888F.toInt(),
    5 to 0xFFB590AF.toInt(),
    8 to 0xFF969CA7.toInt(),
    9 to 0xFFCF888F.toInt(),
    13 to 0xFFB590AF.toInt(),
)

// Dracula (Zeno Rocha / Dracula Theme, MIT licence, https://draculatheme.com).
internal val DRACULA_ANSI = intArrayOf(
    0xFF21222C.toInt(), // 0 black
    0xFFFF5555.toInt(), // 1 red
    0xFF50FA7B.toInt(), // 2 green
    0xFFF1FA8C.toInt(), // 3 yellow
    0xFFBD93F9.toInt(), // 4 purple
    0xFFFF79C6.toInt(), // 5 pink
    0xFF8BE9FD.toInt(), // 6 cyan
    0xFFF8F8F2.toInt(), // 7 foreground
    0xFF6272A4.toInt(), // 8 bright black (comment)
    0xFFFF6E6E.toInt(), // 9 bright red
    0xFF69FF94.toInt(), // 10 bright green
    0xFFFFFFA5.toInt(), // 11 bright yellow
    0xFFD6ACFF.toInt(), // 12 bright purple
    0xFFFF92DF.toInt(), // 13 bright pink
    0xFFA4FFFF.toInt(), // 14 bright cyan
    0xFFFFFFFF.toInt(), // 15 bright white
)

internal val DRACULA_ANSI_FG = DRACULA_ANSI.with(
    8 to 0xFF8390B7.toInt(),
)

// Catppuccin Mocha (Catppuccin, MIT licence, https://github.com/catppuccin/catppuccin).
internal val CATPPUCCIN_MOCHA_ANSI = intArrayOf(
    0xFF45475A.toInt(), // 0 surface1
    0xFFF38BA8.toInt(), // 1 red
    0xFFA6E3A1.toInt(), // 2 green
    0xFFF9E2AF.toInt(), // 3 yellow
    0xFF89B4FA.toInt(), // 4 blue
    0xFFF5C2E7.toInt(), // 5 pink
    0xFF94E2D5.toInt(), // 6 teal
    0xFFBAC2DE.toInt(), // 7 subtext1
    0xFF585B70.toInt(), // 8 bright black (surface2)
    0xFFF38BA8.toInt(), // 9 bright red
    0xFFA6E3A1.toInt(), // 10 bright green
    0xFFF9E2AF.toInt(), // 11 bright yellow
    0xFF89B4FA.toInt(), // 12 bright blue
    0xFFF5C2E7.toInt(), // 13 bright pink
    0xFF94E2D5.toInt(), // 14 bright teal
    0xFFA6ADC8.toInt(), // 15 subtext0
)

internal val CATPPUCCIN_MOCHA_ANSI_FG = CATPPUCCIN_MOCHA_ANSI.with(
    8 to 0xFF838695.toInt(),
)

// High Contrast Dark: every ANSI text colour 7:1 or more on black (xterm's dark red was 3.6:1,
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
    0xFF999999.toInt(), // 8 bright black (was #949494, 6.9:1)
    0xFFFF8C8C.toInt(), // 9 bright red
    0xFF8CFF8C.toInt(), // 10 bright green
    0xFFFFFF8C.toInt(), // 11 bright yellow
    0xFFA6C1FF.toInt(), // 12 bright blue
    0xFFFF99FF.toInt(), // 13 bright magenta
    0xFF99FFFF.toInt(), // 14 bright cyan
    0xFFFFFFFF.toInt(), // 15 bright white
)

/** The Dark theme's terminal: a step darker than the page, so the session reads as its own pane. */
internal val CONSOLE_TERMINAL_DARK = Color(0xFF0B0E10)
internal val CONSOLE_TERMINAL_DARK_TEXT = Color(0xFFD8DEE3)
internal val CONSOLE_TERMINAL_LIGHT_TEXT = Color(0xFF151A1E)

/**
 * The terminal theme [key] chose in Settings ("system" follows the app theme [kind]), with [scheme]
 * the app's colours: the cursor is the theme's accent.
 */
fun terminalPalette(key: String, kind: OmniThemeKind, scheme: ColorScheme): TerminalPalette = when (key) {
    "solarized_dark" -> TerminalPalette(Color(0xFF002B36), Color(0xFFEEE8D5), Color(0xFFB58900), SOLARIZED_ANSI, SOLARIZED_ANSI)
    "solarized_light" -> TerminalPalette(Color(0xFFFDF6E3), Color(0xFF073642), Color(0xFF586E75), SOLARIZED_ANSI, SOLARIZED_ANSI)
    "gruvbox_dark" -> TerminalPalette(Color(0xFF282828), Color(0xFFFBF1C7), Color(0xFFFBF1C7), GRUVBOX_DARK_ANSI_FG, GRUVBOX_DARK_ANSI)
    "nord" -> TerminalPalette(Color(0xFF2E3440), Color(0xFFF1F3F7), Color(0xFF88C0D0), NORD_ANSI_FG, NORD_ANSI)
    "dracula" -> TerminalPalette(Color(0xFF282A36), Color(0xFFF8F8F2), Color(0xFFF8F8F2), DRACULA_ANSI_FG, DRACULA_ANSI)
    "catppuccin_mocha" -> TerminalPalette(Color(0xFF1E1E2E), Color(0xFFD8DFF7), Color(0xFFF5E0DC), CATPPUCCIN_MOCHA_ANSI_FG, CATPPUCCIN_MOCHA_ANSI)
    "matrix" -> TerminalPalette(Color(0xFF050805), Color(0xFF8CFF9A), Color(0xFF00FF41), CONSOLE_DARK_ANSI_FG)
    // The original OmniTerm look, kept as a scheme of its own: black, pale blue-grey text, a cyan cursor.
    "omni_dark" -> TerminalPalette(Color.Black, Color(0xFFC8D4E8), Color(0xFF00E5FF), CONSOLE_DARK_ANSI_FG)
    "light" -> TerminalPalette(Color.White, Color(0xFF111827), Color(0xFF005FCC), LIGHT_ANSI_FG, LIGHT_ANSI_FG)
    else -> when (kind) {
        OmniThemeKind.Light -> TerminalPalette(Color.White, CONSOLE_TERMINAL_LIGHT_TEXT, scheme.primary, LIGHT_ANSI_FG, LIGHT_ANSI_FG)
        OmniThemeKind.HighContrastLight -> TerminalPalette(Color.White, Color.Black, scheme.primary, HIGH_CONTRAST_LIGHT_ANSI_FG, HIGH_CONTRAST_LIGHT_ANSI_FG)
        OmniThemeKind.HighContrastDark -> TerminalPalette(Color.Black, Color.White, scheme.primary, HIGH_CONTRAST_DARK_ANSI_FG)
        OmniThemeKind.Amoled -> TerminalPalette(Color.Black, CONSOLE_TERMINAL_DARK_TEXT, scheme.primary, CONSOLE_DARK_ANSI_FG)
        OmniThemeKind.Dark -> TerminalPalette(CONSOLE_TERMINAL_DARK, CONSOLE_TERMINAL_DARK_TEXT, scheme.primary, CONSOLE_DARK_ANSI_FG)
    }
}

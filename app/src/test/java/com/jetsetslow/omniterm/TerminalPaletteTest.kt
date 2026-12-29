package com.jetsetslow.omniterm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.MIN_TERMINAL_TEXT_CONTRAST
import com.jetsetslow.omniterm.ui.ensureLegibleOnBackground
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import com.jetsetslow.omniterm.ui.theme.TERMINAL_SCHEMES
import com.jetsetslow.omniterm.ui.theme.TerminalPalette
import com.jetsetslow.omniterm.ui.theme.contrastRatio
import com.jetsetslow.omniterm.ui.theme.knownTerminalScheme
import com.jetsetslow.omniterm.ui.theme.omniColorScheme
import com.jetsetslow.omniterm.ui.theme.omniStatusColors
import com.jetsetslow.omniterm.ui.theme.terminalPalette
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The terminal's colours, audited per scheme and app theme (the table is in
 * docs/design/UI_DIRECTION.md): the 16 ANSI text colours, the default text and the cursor against
 * the scheme's background. xterm's red, magenta and bright black were 3.3, 4.1 and 2.3:1 on the old
 * dark terminal; Light's bright green and yellow sat just under 4.5:1; High Contrast Light reused
 * Light's set at 4.4 to 7.2:1 instead of 7:1.
 */
class TerminalPaletteTest {

    private val solarized = longArrayOf(
        0xFF073642, 0xFFDC322F, 0xFF859900, 0xFFB58900, 0xFF268BD2, 0xFFD33682, 0xFF2AA198, 0xFFEEE8D5,
        0xFF002B36, 0xFFCB4B16, 0xFF586E75, 0xFF657B83, 0xFF839496, 0xFF6C71C4, 0xFF93A1A1, 0xFFFDF6E3,
    ).map { it.toInt() }.toIntArray()

    private val lightAnsi = longArrayOf(
        0xFF000000, 0xFFC42B1C, 0xFF0E7A0B, 0xFF8A6A00, 0xFF0451A5, 0xFFA1259E, 0xFF067A8C, 0xFF555F6E,
        0xFF66707F, 0xFFD13438, 0xFF0F823B, 0xFF916A00, 0xFF2563EB, 0xFFB4009E, 0xFF038387, 0xFF24292F,
    ).map { it.toInt() }.toIntArray()

    private val highContrastLightAnsi = longArrayOf(
        0xFF000000, 0xFFAA2518, 0xFF0C6709, 0xFF6F5500, 0xFF0451A5, 0xFF972395, 0xFF056270, 0xFF505967,
        0xFF515965, 0xFFA82629, 0xFF0C662E, 0xFF725400, 0xFF134DCE, 0xFFA40090, 0xFF026366, 0xFF24292F,
    ).map { it.toInt() }.toIntArray()

    private fun palette(key: String, kind: OmniThemeKind) = terminalPalette(key, kind, omniColorScheme(kind))

    private fun TerminalPalette.ansi(i: Int) = Color((ansiFgOverride ?: TerminalEmulator.PALETTE_256)[i])

    /** The ANSI colour the renderer actually uses for index [i]: the override, else raw xterm. */
    private fun TerminalPalette.effectiveAnsiFg(i: Int) = (ansiFgOverride ?: TerminalEmulator.PALETTE_256)[i]
    private fun TerminalPalette.effectiveAnsiBg(i: Int) = (ansiBgOverride ?: TerminalEmulator.PALETTE_256)[i]

    /** Contrast after the renderer's legibility guard, which is what ShellScreen draws. */
    private fun renderedRatio(fg: Int, bg: Int): Float =
        contrastRatio(Color(ensureLegibleOnBackground(fg, bg)), Color(bg))

    /** The minimum a scheme promises for ANSI text 1 to 15 (0 is black, drawn on coloured cells). */
    private fun ansiMinimum(key: String, kind: OmniThemeKind): Float? = when {
        key == "solarized_dark" || key == "solarized_light" -> null // canonical colours, traded for low glare by design (below)
        key == "system" && (kind == OmniThemeKind.HighContrastLight || kind == OmniThemeKind.HighContrastDark) -> 7f
        else -> 4.5f
    }

    @Test
    fun everySchemeIsReadableInEveryAppTheme() {
        val bad = TERMINAL_SCHEMES.flatMap { scheme ->
            OmniThemeKind.entries.flatMap { kind ->
                val p = palette(scheme.key, kind)
                val label = "${scheme.label} in $kind"
                val text = if (scheme.key == "system" && kind.name.startsWith("HighContrast")) 7f else 4.5f
                listOfNotNull(
                    contrastRatio(p.foreground, p.background).takeIf { it < text }?.let { "$label text: %.2f".format(it) },
                    // The cursor is a block: a non-text mark, 3:1.
                    contrastRatio(p.cursor, p.background).takeIf { it < 3f }?.let { "$label cursor: %.2f".format(it) },
                ) + (ansiMinimum(scheme.key, kind)?.let { min ->
                    (1 until 16).mapNotNull { i ->
                        contrastRatio(p.ansi(i), p.background).takeIf { it < min }?.let { "$label ANSI $i: %.2f".format(it) }
                    }
                } ?: emptyList())
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Negative control: xterm's own colours on the Dark terminal fail the same check. */
    @Test
    fun xtermsOwnColoursWouldFailOnTheDarkTerminal() {
        val p = palette("system", OmniThemeKind.Dark)
        val low = (1 until 16).filter { i -> contrastRatio(Color(TerminalEmulator.PALETTE_256[i]), p.background) < 4.5f }
        assertEquals("red, magenta and bright black", listOf(1, 5, 8), low)
    }

    @Test
    fun solarizedKeepsItsCanonicalColoursForTextAndBackgrounds() {
        for (kind in OmniThemeKind.entries) {
            for (key in listOf("solarized_dark", "solarized_light")) {
                val p = palette(key, kind)
                assertArrayEquals("$key $kind text", solarized, p.ansiFgOverride)
                assertArrayEquals("$key $kind backgrounds", solarized, p.ansiBgOverride)
            }
        }
    }

    /** A coloured block (htop, tmux, a Powerline prompt) belongs to the scheme: not xterm's red on Nord. */
    @Test
    fun communitySchemesPaintColouredBackgroundsInTheirPublishedColours() {
        val published = mapOf( // red, green, blue and bright black, as each project publishes them
            "gruvbox_dark" to listOf(0xFFCC241D, 0xFF98971A, 0xFF458588, 0xFF928374),
            "nord" to listOf(0xFFBF616A, 0xFFA3BE8C, 0xFF81A1C1, 0xFF4C566A),
            "dracula" to listOf(0xFFFF5555, 0xFF50FA7B, 0xFFBD93F9, 0xFF6272A4),
            "catppuccin_mocha" to listOf(0xFFF38BA8, 0xFFA6E3A1, 0xFF89B4FA, 0xFF585B70),
        )
        for ((key, colours) in published) {
            val p = palette(key, OmniThemeKind.Dark)
            assertEquals(key, colours.map { it.toInt() }, listOf(1, 2, 4, 8).map { p.effectiveAnsiBg(it) })
        }
    }

    /**
     * D1: the light palettes carry their ANSI list for coloured backgrounds as well as text
     * (Solarized's pattern). Before this, SGR 40-47/100-107 cells on a light terminal fell
     * back to raw xterm — bright black 0xFF4D4D4D and friends on white.
     */
    @Test
    fun lightPalettesCarryTheLightAnsiListForBackgroundsAsWellAsText() {
        for (kind in OmniThemeKind.entries) {
            val light = palette("light", kind)
            assertArrayEquals("light/$kind text", lightAnsi, light.ansiFgOverride)
            assertArrayEquals("light/$kind backgrounds", lightAnsi, light.ansiBgOverride)
        }
        val systemLight = palette("system", OmniThemeKind.Light)
        assertArrayEquals("system/Light text", lightAnsi, systemLight.ansiFgOverride)
        assertArrayEquals("system/Light backgrounds", lightAnsi, systemLight.ansiBgOverride)
        // HighContrastLight carries its own deepened list for backgrounds as well as text
        // (the same list twice, Solarized's pattern), not the lighter Light list.
        val highContrastLight = palette("system", OmniThemeKind.HighContrastLight)
        assertArrayEquals("system/HighContrastLight text", highContrastLightAnsi, highContrastLight.ansiFgOverride)
        assertArrayEquals("system/HighContrastLight backgrounds", highContrastLightAnsi, highContrastLight.ansiBgOverride)
    }

    /**
     * The D1 regression invariant over every app-theme × terminal-scheme palette: a palette
     * whose background is light must carry a non-null ANSI background override made of dark
     * colours, so coloured cells are re-themed instead of leaking raw xterm. Dark-background
     * palettes may pass the raw xterm entries through.
     */
    @Test
    fun lightBackgroundPalettesMustCarryDarkAnsiBackgroundOverrides() {
        val bad = TERMINAL_SCHEMES.flatMap { scheme ->
            OmniThemeKind.entries.flatMap { kind ->
                val p = palette(scheme.key, kind)
                val label = "${scheme.label} in $kind"
                if (p.background.luminance() <= 0.5f) {
                    emptyList()
                } else {
                    val override = p.ansiBgOverride
                    if (override == null) {
                        listOf("$label: light background without an ansiBgOverride")
                    } else {
                        // Solarized's white and bright white are its light base tones, by design.
                        val lightByDesign = if (scheme.key == "solarized_light") setOf(7, 15) else emptySet()
                        (override.indices - lightByDesign).mapNotNull { i ->
                            Color(override[i]).luminance().takeIf { it > 0.5f }
                                ?.let { "$label: ANSI bg $i is light (%.2f) on a light background".format(it) }
                        }
                    }
                }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /**
     * Every palette (each scheme in each app theme), as drawn: the renderer passes each foreground through
     * [ensureLegibleOnBackground] (minimum [MIN_TERMINAL_TEXT_CONTRAST] = 2.5:1), so default
     * text on the default background and on every effective ANSI background, every ANSI
     * foreground 0-15 on the default background, and each ANSI foreground on its paired
     * same-index background must all clear 2.5:1 after that guard. The raw (pre-guard) pairs
     * that cannot reach 2.5 by construction are pinned, with named exemptions, in
     * [rawDefaultTextClearsAnsiBackgroundsWhereThePaletteCanCarryIt] and in the existing
     * 4.5:1/7:1 assertions above (index 0 black; Solarized's canonical colours).
     */
    @Test
    fun renderedTextClearsTheMinimumContrastOnEveryEffectiveBackground() {
        val bad = TERMINAL_SCHEMES.flatMap { scheme ->
            OmniThemeKind.entries.flatMap { kind ->
                val p = palette(scheme.key, kind)
                val label = "${scheme.label} in $kind"
                val bgArgb = p.background.toArgb()
                val checks = mutableListOf<Pair<String, Float>>(
                    "default fg on default bg" to renderedRatio(p.foreground.toArgb(), bgArgb),
                )
                for (i in 0..15) {
                    checks += "default fg on ANSI bg $i" to renderedRatio(p.foreground.toArgb(), p.effectiveAnsiBg(i))
                    checks += "ANSI fg $i on default bg" to renderedRatio(p.effectiveAnsiFg(i), bgArgb)
                    checks += "ANSI fg $i on paired ANSI bg $i" to renderedRatio(p.effectiveAnsiFg(i), p.effectiveAnsiBg(i))
                }
                checks.mapNotNull { (what, ratio) ->
                    ratio.takeIf { it < MIN_TERMINAL_TEXT_CONTRAST }
                        ?.let { "$label $what: %.2f (< %.1f)".format(it, MIN_TERMINAL_TEXT_CONTRAST) }
                }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /**
     * Raw (pre-guard) default text on ANSI backgrounds, where a palette can carry it. Measured
     * exemptions, all lifted to ≥2.5:1 by the renderer's guard (asserted above):
     * - Light backgrounds: ANSI bg 0 (black) and 15 (near-black 0xFF24292F) sit under the
     *   near-black/black default text at 1.0-1.43:1; blue 4 (0xFF0451A5) is 2.27-2.30:1 under
     *   the Light schemes' near-black text (2.73:1 under HighContrastLight's pure black, so
     *   blue is not exempt there). Every other index — bright black 8 included, the D1 case
     *   that failed on the raw 0xFF4D4D4D — must clear 2.5:1 raw. HighContrastLight now carries
     *   its deepened list for backgrounds too: measured under its pure black, indices 1-14 are
     *   2.96-2.99:1 and blue (unchanged in that list) stays the palette's crit-2 minimum at
     *   2.73:1, so the exemptions above are unchanged.
     * - Dark backgrounds: the pale default text on the *bright* raw ANSI entries (2, 3, 6, 7,
     *   10-15 and friends) is 1.0-2.3:1 by luminance and cannot be fixed by a background
     *   override without recolouring the blocks themselves, so raw is asserted for the dark
     *   entries (0 black, 1 red, 8 bright black) that status lines actually pair with
     *   default text; the guard covers the rest. Solarized passes those three raw as well.
     * - Published colours kept as they are: Solarized Light's text is its own ANSI black (0) and
     *   close to its bright black and bright green (8 at 1.15:1, 10 at 2.42:1); Catppuccin's red (1)
     *   is a pastel, 1.74:1 under its pale text.
     */
    @Test
    fun rawDefaultTextClearsAnsiBackgroundsWhereThePaletteCanCarryIt() {
        val bad = TERMINAL_SCHEMES.flatMap { scheme ->
            OmniThemeKind.entries.flatMap { kind ->
                val p = palette(scheme.key, kind)
                val label = "${scheme.label} in $kind"
                val indices = when {
                    scheme.key == "solarized_light" -> (0..15) - setOf(0, 8, 10)
                    scheme.key == "catppuccin_mocha" -> listOf(0, 8)
                    p.background.luminance() > 0.5f -> (0..15).filter { i -> i != 0 && i != 15 && !(i == 4 && p.foreground != Color.Black) }
                    else -> listOf(0, 1, 8)
                }
                indices.mapNotNull { i ->
                    contrastRatio(p.foreground, Color(p.effectiveAnsiBg(i)))
                        .takeIf { it < MIN_TERMINAL_TEXT_CONTRAST }
                        ?.let { "$label default fg on ANSI bg $i: %.2f".format(it) }
                }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** The default scheme sits on its theme: dark terminals a step below the page, light ones white. */
    @Test
    fun theAppThemeSchemeMatchesTheNewSurfaces() {
        assertEquals(Color(0xFF0B0E10), palette("system", OmniThemeKind.Dark).background)
        assertEquals(Color.Black, palette("system", OmniThemeKind.Amoled).background)
        assertEquals(Color.White, palette("system", OmniThemeKind.Light).background)
        for (kind in OmniThemeKind.entries) {
            assertEquals("$kind cursor is the accent", omniColorScheme(kind).primary, palette("system", kind).cursor)
        }
    }

    /**
     * Find highlights are the warning colour at 40 % over the cell: the terminal's text stays 4.5:1
     * or more on a highlighted cell in every scheme and theme.
     */
    @Test
    fun findHighlightsKeepTextReadable() {
        val bad = TERMINAL_SCHEMES.flatMap { scheme ->
            OmniThemeKind.entries.mapNotNull { kind ->
                val p = palette(scheme.key, kind)
                val highlight = omniStatusColors(kind).warn.copy(alpha = 0.4f).compositeOver(p.background)
                contrastRatio(p.foreground, highlight).takeIf { it < 4.5f }
                    ?.let { "${scheme.label} in $kind: text on a find highlight %.2f".format(it) }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** A stored or restored scheme from another version falls back to the app theme. */
    @Test
    fun anUnknownSchemeFallsBackToTheAppTheme() {
        assertEquals("system", knownTerminalScheme(null))
        assertEquals("system", knownTerminalScheme("not_a_scheme"))
        for (scheme in TERMINAL_SCHEMES) assertEquals(scheme.key, knownTerminalScheme(scheme.key))
    }
}

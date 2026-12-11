package com.jetsetslow.omniterm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.jetsetslow.omniterm.data.term.TerminalEmulator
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

    private fun palette(key: String, kind: OmniThemeKind) = terminalPalette(key, kind, omniColorScheme(kind))

    private fun TerminalPalette.ansi(i: Int) = Color((ansiFgOverride ?: TerminalEmulator.PALETTE_256)[i])

    /** The minimum a scheme promises for ANSI text 1 to 15 (0 is black, drawn on coloured cells). */
    private fun ansiMinimum(key: String, kind: OmniThemeKind): Float? = when {
        key == "solarized_dark" -> null // canonical colours, traded for low glare by design (below)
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
            val p = palette("solarized_dark", kind)
            assertArrayEquals("$kind text", solarized, p.ansiFgOverride)
            assertArrayEquals("$kind backgrounds", solarized, p.ansiBgOverride)
        }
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
        assertEquals("system", knownTerminalScheme("dracula"))
        for (scheme in TERMINAL_SCHEMES) assertEquals(scheme.key, knownTerminalScheme(scheme.key))
    }
}

package com.jetsetslow.omniterm

import androidx.compose.ui.graphics.Color
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import com.jetsetslow.omniterm.ui.theme.contrastRatio
import com.jetsetslow.omniterm.ui.theme.omniColorScheme
import com.jetsetslow.omniterm.ui.theme.terminalPalette
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The terminal's 16 ANSI colours per theme. "Solarized Dark" only changed the background and text,
 * so `ls` and prompts kept xterm's saturated colours on Solarized's blue-green; High Contrast Dark
 * kept xterm's too, where dark red, blue and grey text fall below 4.5:1 on black.
 */
class TerminalPaletteTest {

    private val solarized = longArrayOf(
        0xFF073642, 0xFFDC322F, 0xFF859900, 0xFFB58900, 0xFF268BD2, 0xFFD33682, 0xFF2AA198, 0xFFEEE8D5,
        0xFF002B36, 0xFFCB4B16, 0xFF586E75, 0xFF657B83, 0xFF839496, 0xFF6C71C4, 0xFF93A1A1, 0xFFFDF6E3,
    ).map { it.toInt() }.toIntArray()

    private fun palette(key: String, kind: OmniThemeKind) = terminalPalette(key, kind, omniColorScheme(kind))

    @Test
    fun solarizedDarkUsesTheSolarizedAnsiColoursForTextAndBackgrounds() {
        for (kind in OmniThemeKind.entries) {
            val p = palette("solarized_dark", kind)
            assertArrayEquals("$kind text", solarized, p.ansiFgOverride)
            assertArrayEquals("$kind backgrounds", solarized, p.ansiBgOverride)
        }
    }

    @Test
    fun everyAnsiTextColourIsReadableInHighContrastDark() {
        val p = palette("system", OmniThemeKind.HighContrastDark)
        val colours = p.ansiFgOverride ?: TerminalEmulator.PALETTE_256.copyOf(16)
        val bad = (1 until 16).mapNotNull { i ->
            contrastRatio(Color(colours[i]), p.background).takeIf { it < 4.5f }?.let { "ANSI $i: %.2f".format(it) }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Positive control: the plain dark terminals keep the standard xterm colours. */
    @Test
    fun darkAndAmoledKeepTheXtermColours() {
        for (kind in listOf(OmniThemeKind.Dark, OmniThemeKind.Amoled)) {
            for (key in listOf("system", "omni_dark")) {
                val p = palette(key, kind)
                assertNull("$kind $key text", p.ansiFgOverride)
                assertNull("$kind $key backgrounds", p.ansiBgOverride)
            }
        }
    }
}

package com.jetsetslow.omniterm

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.jetsetslow.omniterm.ui.CODE_GUTTER_ALPHA
import com.jetsetslow.omniterm.ui.highlightPalette
import com.jetsetslow.omniterm.ui.theme.OmniBlackPane
import com.jetsetslow.omniterm.ui.theme.OmniPalette
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import com.jetsetslow.omniterm.ui.theme.contrastRatio
import com.jetsetslow.omniterm.ui.theme.omniColorScheme
import com.jetsetslow.omniterm.ui.theme.omniPalette
import com.jetsetslow.omniterm.ui.theme.omniStatusColors
import com.jetsetslow.omniterm.ui.theme.readableOn
import com.jetsetslow.omniterm.ui.tunnelBadgeColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Every role pair of every app theme ("Console", docs/design/UI_DIRECTION.md section 4.2): text
 * 4.5:1 or more on every surface it can sit on (main text 7:1 in High Contrast), edges, bars and
 * marks 3:1 (WCAG 1.4.11). The old palette broke these several ways: green text on white 1.5:1,
 * white on the cyan button 1.5:1, a muted grey promised 4.5:1 and measured 3.96:1 on a card, card
 * borders 1.24:1 on their own cards.
 */
class ThemeContrastTest {

    private class Pair(val name: String, val fg: Color, val bg: Color, val min: Float)

    private fun OmniPalette.surfaces(): Map<String, Color> = mapOf(
        "background" to background, "surface" to surface, "raised" to raised, "high" to high, "surfaceLow" to surfaceLow,
    )

    private fun highContrast(kind: OmniThemeKind) =
        kind == OmniThemeKind.HighContrastLight || kind == OmniThemeKind.HighContrastDark

    /** The table: every foreground role on every surface, and every "on" colour on its fill. */
    private fun pairs(kind: OmniThemeKind): List<Pair> {
        val p = omniPalette(kind)
        val mainText = if (highContrast(kind)) 7f else 4.5f
        val text = mapOf(
            "text" to (p.text to mainText),
            "textSecondary" to (p.textSecondary to mainText),
            "textMuted" to (p.textMuted to 4.5f),
            "accent" to (p.accent to 4.5f),
            "ok" to (p.ok to 4.5f), "warn" to (p.warn to 4.5f), "error" to (p.error to 4.5f),
            "info" to (p.info to 4.5f), "caution" to (p.caution to 4.5f), "statusAccent" to (p.statusAccent to 4.5f),
        )
        val marks = mapOf("outline" to p.outline, "grid" to p.grid, "bar" to p.bar)
        return p.surfaces().flatMap { (surface, bg) ->
            text.map { (name, v) -> Pair("$name on $surface", v.first, bg, v.second) } +
                marks.map { (name, color) -> Pair("$name on $surface", color, bg, 3f) }
        } + listOf(
            Pair("onAccent on accent", p.onAccent, p.accent, 4.5f),
            Pair("onAccentContainer on accentContainer", p.onAccentContainer, p.accentContainer, 4.5f),
            Pair("onSecondary on secondary", p.onSecondary, p.secondary, 4.5f),
            Pair("onSelectedContainer on selectedContainer", p.onSelectedContainer, p.selectedContainer, 4.5f),
            Pair("onError on error", p.onError, p.error, 4.5f),
            Pair("onErrorContainer on errorContainer", p.onErrorContainer, p.errorContainer, 4.5f),
            Pair("onWarnContainer on warnContainer", p.onWarnContainer, p.warnContainer, 4.5f),
            Pair("inverseOnSurface on inverseSurface", p.inverseOnSurface, p.inverseSurface, 4.5f),
            Pair("accent on accentContainer (a latched key's edge)", p.accent, p.accentContainer, 3f),
        ) + listOf("bar" to p.bar, "ok" to p.ok, "warn" to p.warn, "error" to p.error, "info" to p.info, "statusAccent" to p.statusAccent)
            .map { (name, fill) -> Pair("$name bar on its track", fill, p.track, 3f) } +
            listOf(p.ok, p.warn, p.error, p.info, p.caution, p.statusAccent)
                .map { fill -> Pair("text on a button filled $fill", readableOn(fill), fill, 4.5f) }
    }

    private fun failures(kinds: List<OmniThemeKind> = OmniThemeKind.entries): List<String> = kinds.flatMap { kind ->
        pairs(kind).mapNotNull { pair ->
            contrastRatio(pair.fg, pair.bg).takeIf { it < pair.min }?.let { "$kind ${pair.name}: %.2f (needs %.1f)".format(it, pair.min) }
        }
    }

    @Test
    fun everyRolePairOfEveryThemeIsReadable() {
        val bad = failures()
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Negative control: the table catches a palette that breaks one pair (the old muted grey on a card). */
    @Test
    fun theTableCatchesABrokenPair() {
        val broken = omniPalette(OmniThemeKind.Dark).copy(textMuted = Color(0xFF5F7B9E))
        val bad = broken.surfaces().mapNotNull { (surface, bg) ->
            contrastRatio(broken.textMuted, bg).takeIf { it < 4.5f }?.let { surface }
        }
        assertTrue("the old #5F7B9E is below 4.5:1 on the rows", "surface" in bad)
    }

    /** The scheme every Material component reads is the palette's: rows, fields, keys, text. */
    @Test
    fun materialRolesComeFromThePalette() {
        for (kind in OmniThemeKind.entries) {
            val p = omniPalette(kind)
            val s = omniColorScheme(kind)
            assertEquals("$kind bars sit on the page", s.background, s.surface)
            assertEquals("$kind rows", p.surface, s.surfaceContainer)
            assertEquals("$kind raised", p.raised, s.surfaceContainerHigh)
            assertEquals("$kind high", p.high, s.surfaceContainerHighest)
            assertEquals("$kind text", p.text, s.onSurface)
            assertEquals("$kind secondary text", p.textSecondary, s.onSurfaceVariant)
            assertEquals("$kind accent", p.accent, s.primary)
            assertEquals("$kind no tint on surfaces", Color.Transparent, s.surfaceTint)
            assertEquals("$kind status", p.toStatusColors(), omniStatusColors(kind))
        }
    }

    /** One accent: Console's secondary role is its primary, and neither is a status colour. */
    @Test
    fun consoleHasOneAccentAndItIsNotAStatusColour() {
        for (kind in listOf(OmniThemeKind.Light, OmniThemeKind.Dark, OmniThemeKind.Amoled)) {
            val s = omniColorScheme(kind)
            val status = omniStatusColors(kind)
            assertEquals("$kind secondary is the accent", s.primary, s.secondary)
            assertEquals("$kind running is the accent", s.primary, status.info)
            assertTrue("$kind bars are grey, not a status colour", status.bar !in listOf(status.ok, status.warn, status.error))
            for (state in listOf(status.ok, status.warn, status.error)) assertNotEquals("$kind accent", state, s.primary)
            val tint = with(status.bar) { maxOf(abs(red - green), abs(green - blue), abs(red - blue)) }
            assertTrue("$kind normal bars are a low-chroma grey ($tint)", tint < 0.1f)
        }
    }

    /** The tunnel badge's name reads on every surface it sits on, and says nothing about health. */
    @Test
    fun theTunnelBadgeIsReadableOnEverySurfaceAndIsNotAStatusColour() {
        val bad = OmniThemeKind.entries.flatMap { kind ->
            val scheme = omniColorScheme(kind)
            val status = omniStatusColors(kind)
            val badge = tunnelBadgeColor(scheme)
            omniPalette(kind).surfaces().mapNotNull { (surface, bg) ->
                contrastRatio(badge, bg).takeIf { it < 4.5f }?.let { "$kind tunnel badge on $surface: %.2f".format(it) }
            } + listOf(status.ok, status.warn, status.error, status.caution).mapNotNull {
                "$kind tunnel badge is a status colour".takeIf { _ -> it == badge }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /**
     * The code editor's syntax colours and its line-number gutter are text on the editor's
     * surfaceContainer (= [OmniPalette.surface]): each is 4.5:1 there in every theme. The gutter is
     * [OmniPalette.textSecondary] at [CODE_GUTTER_ALPHA], so it is blended before measuring.
     */
    @Test
    fun codeEditorHighlightPaletteAndGutterAreReadableOnTheEditor() {
        val bad = OmniThemeKind.entries.flatMap { kind ->
            val p = omniPalette(kind)
            val bg = p.surface
            val palette = highlightPalette(p.isDark)
            val tokens = mapOf(
                "comment" to palette.comment, "string" to palette.string, "number" to palette.number,
                "key" to palette.key, "keyword" to palette.keyword,
            )
            val gutter = p.textSecondary.copy(alpha = CODE_GUTTER_ALPHA).compositeOver(bg)
            tokens.mapNotNull { (name, color) ->
                contrastRatio(color, bg).takeIf { it < 4.5f }?.let { "$kind code $name on the editor: %.2f".format(it) }
            } + listOfNotNull(
                contrastRatio(gutter, bg).takeIf { it < 4.5f }?.let { "$kind line-number gutter on the editor: %.2f".format(it) },
            )
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** A track is a band: visible on a row, but light enough that an empty bar does not look full. */
    @Test
    fun tracksAreVisibleWithoutLookingFilled() {
        val bad = OmniThemeKind.entries.mapNotNull { kind ->
            val p = omniPalette(kind)
            contrastRatio(p.track, p.surface).takeIf { it < 1.05f || it > 2.5f }?.let { "$kind track on a row: %.2f".format(it) }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /**
     * A selected filter chip (and a latched key, the incoming-share card) is `secondaryContainer` with
     * `onSecondaryContainer`. Light once set neither, so its selected chips were Material's default
     * lavender, from no OmniTerm palette.
     */
    @Test
    fun selectedChipsUseTheThemesOwnColours() {
        val bad = OmniThemeKind.entries.flatMap { kind ->
            val scheme: ColorScheme = omniColorScheme(kind)
            val material = if (kind.isDark) darkColorScheme() else lightColorScheme()
            listOfNotNull(
                "$kind secondaryContainer is Material's default".takeIf { scheme.secondaryContainer == material.secondaryContainer },
                "$kind onSecondaryContainer is Material's default".takeIf { scheme.onSecondaryContainer == material.onSecondaryContainer },
            )
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun highContrastSurfacesAreNeutralGrey() {
        for (kind in listOf(OmniThemeKind.HighContrastLight, OmniThemeKind.HighContrastDark)) {
            for ((name, color) in omniPalette(kind).surfaces()) {
                val tint = maxOf(abs(color.red - color.green), abs(color.green - color.blue), abs(color.red - color.blue))
                assertTrue("$kind $name is tinted ($color)", tint < 0.01f)
            }
        }
    }

    /**
     * Dark is a very dark grey with rows a tone up; AMOLED's page and bars are black (pixels off) and
     * its rows keep a faint step, so a list is not one black void.
     */
    @Test
    fun darkIsAVeryDarkGreyAndAmoledsPageIsBlack() {
        val dark = omniColorScheme(OmniThemeKind.Dark)
        assertNotEquals("Dark's page is not pure black", Color.Black, dark.background)
        assertTrue("Dark's page is very dark", contrastRatio(dark.background, Color.Black) < 1.2f)
        // A small step by design (#0F1316 to #151A1E is 1.066:1): rows also
        // carry a hairline, so the tone only has to be visible, not to separate them alone.
        for (raised in listOf(dark.surfaceContainer, dark.surfaceContainerHigh, dark.surfaceContainerHighest)) {
            assertTrue("$raised steps up from the page", contrastRatio(raised, dark.background) >= 1.05f)
        }
        val amoled = omniColorScheme(OmniThemeKind.Amoled)
        assertEquals("AMOLED page", Color.Black, amoled.background)
        assertEquals("AMOLED bars", Color.Black, amoled.surface)
        assertEquals("AMOLED lowest", Color.Black, amoled.surfaceContainerLowest)
        for (row in listOf(amoled.surfaceContainer, amoled.surfaceContainerHigh, amoled.surfaceContainerHighest)) {
            assertTrue("AMOLED $row is near black", contrastRatio(row, Color.Black) < 1.25f)
            assertNotEquals("AMOLED rows step up", Color.Black, row)
        }
    }

    /** The lock screen is black in every theme: a light theme's disabled button was black on black there. */
    @Test
    fun aDisabledButtonOnABlackPaneCanBeSeenAndRead() {
        val button = OmniBlackPane.disabledButton
        assertTrue("its label", contrastRatio(OmniBlackPane.muted, button) >= 4.5f)
        assertTrue("its shape", contrastRatio(button, OmniBlackPane.background) >= 1.5f)
    }
}

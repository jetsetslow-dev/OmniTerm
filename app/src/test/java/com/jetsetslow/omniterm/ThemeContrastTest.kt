package com.jetsetslow.omniterm

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.jetsetslow.omniterm.ui.tunnelBadgeColor
import com.jetsetslow.omniterm.ui.theme.OmniColors
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import com.jetsetslow.omniterm.ui.theme.contrastRatio
import com.jetsetslow.omniterm.ui.theme.omniColorScheme
import com.jetsetslow.omniterm.ui.theme.omniStatusColors
import com.jetsetslow.omniterm.ui.theme.readableOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Every app theme keeps its colours readable on its own surfaces. The status colours were one neon
 * set for all five themes: green text on white was 1.5:1, white on the cyan NEW SESSION button 1.5:1,
 * gauge tracks a navy band on white, gridlines invisible on dark cards, and High Contrast left its
 * cards Material's default lavender.
 */
class ThemeContrastTest {

    private fun ColorScheme.surfaces(): Map<String, Color> = mapOf(
        "background" to background,
        "surface" to surface,
        "surfaceVariant" to surfaceVariant,
        "surfaceContainerLowest" to surfaceContainerLowest,
        "surfaceContainerLow" to surfaceContainerLow,
        "surfaceContainer" to surfaceContainer,
        "surfaceContainerHigh" to surfaceContainerHigh,
        "surfaceContainerHighest" to surfaceContainerHighest,
    )

    private fun failures(check: (OmniThemeKind) -> List<String>): List<String> = OmniThemeKind.entries.flatMap(check)

    private fun ratio(a: Color, b: Color) = contrastRatio(a, b)

    @Test
    fun statusTextIsReadableOnEverySurfaceOfItsTheme() {
        val bad = failures { kind ->
            val status = omniStatusColors(kind)
            val text = mapOf(
                "ok" to status.ok, "warn" to status.warn, "error" to status.error,
                "info" to status.info, "accent" to status.accent, "caution" to status.caution,
            )
            omniColorScheme(kind).surfaces().flatMap { (surface, bg) ->
                text.mapNotNull { (name, color) ->
                    ratio(color, bg).takeIf { it < 4.5f }?.let { "$kind $name on $surface: %.2f".format(it) }
                } + listOfNotNull(
                    // Muted is text (timestamps, hints, "Waiting for…"), so 4.5:1 as its token promises.
                    ratio(status.muted, bg).takeIf { it < 4.5f }?.let { "$kind muted on $surface: %.2f".format(it) },
                )
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /**
     * A card's border, and a text field's, is what separates it from what it sits on: 3:1 on every
     * surface (WCAG 1.4.11). Dark's was 1.24:1 on its own cards, AMOLED's 1.98:1 on black and
     * Light's 1.46:1, so a card was told apart by its tone alone.
     */
    @Test
    fun cardAndFieldBordersStandOutFromEverySurface() {
        val bad = failures { kind ->
            val scheme = omniColorScheme(kind)
            scheme.surfaces().mapNotNull { (surface, bg) ->
                ratio(scheme.outline, bg).takeIf { it < 3f }?.let { "$kind outline on $surface: %.2f".format(it) }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun textOnAFilledStatusColourIsReadable() {
        val bad = failures { kind ->
            val status = omniStatusColors(kind)
            listOf(status.ok, status.warn, status.error, status.info, status.accent, status.caution).mapNotNull { fill ->
                ratio(readableOn(fill), fill).takeIf { it < 4.5f }?.let { "$kind text on $fill: %.2f".format(it) }
            } + omniColorScheme(kind).let { scheme ->
                // A Material Button filled with the theme's primary keeps onPrimary for its text.
                listOfNotNull(ratio(scheme.onPrimary, scheme.primary).takeIf { it < 4.5f }?.let { "$kind onPrimary: %.2f".format(it) })
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theSelectedTabAccentIsReadableAndIsNotAStatusColour() {
        val bad = failures { kind ->
            val scheme = omniColorScheme(kind)
            val status = omniStatusColors(kind)
            listOf("surface" to scheme.surface, "background" to scheme.background).mapNotNull { (name, bg) ->
                ratio(scheme.primary, bg).takeIf { it < 4.5f }?.let { "$kind primary on $name: %.2f".format(it) }
            } + listOf(status.ok, status.warn, status.error).mapNotNull { if (it == scheme.primary) "$kind primary is a status colour" else null }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** The tunnel badge's name reads on every surface it sits on, and says nothing about health. */
    @Test
    fun theTunnelBadgeIsReadableOnEverySurfaceAndIsNotAStatusColour() {
        val bad = failures { kind ->
            val scheme = omniColorScheme(kind)
            val status = omniStatusColors(kind)
            val badge = tunnelBadgeColor(scheme)
            scheme.surfaces().mapNotNull { (surface, bg) ->
                ratio(badge, bg).takeIf { it < 4.5f }?.let { "$kind tunnel badge on $surface: %.2f".format(it) }
            } + listOf(status.ok, status.warn, status.error, status.caution).mapNotNull {
                if (it == badge) "$kind tunnel badge is a status colour" else null
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun tracksAndGridlinesAreVisibleWithoutLookingFilled() {
        val bad = failures { kind ->
            val status = omniStatusColors(kind)
            val scheme = omniColorScheme(kind)
            val card = scheme.surfaceContainer
            // Gridlines are thin lines, 3:1 on anything a chart sits on. A track is a band: 3:1 on a
            // light card is the dark band that made empty bars look full, so it stays light and the
            // bar's fill is 3:1 on it instead.
            scheme.surfaces().mapNotNull { (surface, bg) ->
                ratio(status.grid, bg).takeIf { it < 3f }?.let { "$kind gridlines on $surface: %.2f".format(it) }
            } + listOfNotNull(
                ratio(status.track, card).takeIf { it < 1.05f || it > 2.5f }?.let { "$kind track on a card: %.2f".format(it) },
            ) + listOf(status.ok, status.warn, status.error, status.info, status.accent).mapNotNull { fill ->
                ratio(fill, status.track).takeIf { it < 3f }?.let { "$kind bar $fill on its track: %.2f".format(it) }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /**
     * A selected filter chip (and the Term header's actions, the incoming-share card) is
     * `secondaryContainer` with `onSecondaryContainer`. Light set neither, so its selected chips
     * were Material's default lavender, from no OmniTerm palette.
     */
    @Test
    fun selectedChipsUseTheThemesOwnColoursAndAreReadable() {
        val bad = failures { kind ->
            val scheme = omniColorScheme(kind)
            val material = if (kind.isDark) darkColorScheme() else lightColorScheme()
            listOfNotNull(
                "$kind secondaryContainer is Material's default".takeIf { scheme.secondaryContainer == material.secondaryContainer },
                "$kind onSecondaryContainer is Material's default".takeIf { scheme.onSecondaryContainer == material.onSecondaryContainer },
                ratio(scheme.onSecondaryContainer, scheme.secondaryContainer).takeIf { it < 4.5f }
                    ?.let { "$kind chip text on its selected chip: %.2f".format(it) },
            )
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun highContrastCardsAreNeutralGrey() {
        for (kind in listOf(OmniThemeKind.HighContrastLight, OmniThemeKind.HighContrastDark)) {
            for ((name, color) in omniColorScheme(kind).surfaces()) {
                val tint = maxOf(abs(color.red - color.green), abs(color.green - color.blue), abs(color.red - color.blue))
                assertTrue("$kind $name is tinted ($color)", tint < 0.01f)
            }
        }
    }

    @Test
    fun darkIsAVeryDarkGreyWithSteppedSurfacesAndAmoledStaysBlack() {
        val dark = omniColorScheme(OmniThemeKind.Dark)
        assertNotEquals("Dark's background is not pure black", Color.Black, dark.background)
        assertTrue("Dark's background is very dark", ratio(dark.background, Color.Black) < 1.2f)
        for (raised in listOf(dark.surfaceContainer, dark.surfaceContainerHigh, dark.surfaceContainerHighest)) {
            assertTrue("$raised steps up from the background", ratio(raised, dark.background) >= 1.07f)
        }
        val amoled = omniColorScheme(OmniThemeKind.Amoled)
        for ((name, color) in amoled.surfaces()) assertEquals("AMOLED $name", Color.Black, color)
        assertEquals(OmniColors.bg0, Color.Black)
    }
}

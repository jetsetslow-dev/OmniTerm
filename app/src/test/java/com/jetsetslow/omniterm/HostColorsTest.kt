package com.jetsetslow.omniterm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.getServerColor
import com.jetsetslow.omniterm.ui.hostAccent
import com.jetsetslow.omniterm.ui.theme.OmniColors
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import com.jetsetslow.omniterm.ui.theme.omniColorScheme
import com.jetsetslow.omniterm.ui.theme.omniStatusColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.pow

/**
 * A host's colour is the one the user picked, else one its id picks, and it is the same on every
 * card that stands for the host. Broadcast and terminal cards hashed the host's name instead, so
 * they disagreed with the colour the host was given, and several host colours were the status
 * colours, so a host could look failed or running when it was neither. #137 brought that back
 * (Copper, Teal, Gold, Ocean); the palette keeps to the owner's Nov-1 rule again.
 */
class HostColorsTest {
    private fun host(id: Int, name: String = "host $id", color: String = "Default") =
        ServerEntity(id = id, name = name, host = "$id.invalid", username = "fixture", serverColor = color)

    @Test
    fun hostChoicesDoNotClusterAroundTheSameHue() {
        for (background in listOf(OmniColors.defaultHostSurface, Color.White)) {
            val choices = OmniColors.namedHostColors(background)
            choices.forEachIndexed { i, (name, color) ->
                choices.drop(i + 1).forEach { (otherName, other) ->
                    assertTrue("$name and $otherName are too similar", perceptualDistance(color, other) >= 0.075)
                }
            }
        }
    }

    @Test
    fun noHostColourLooksLikeAStatusColour() {
        for (kind in OmniThemeKind.entries) {
            val status = omniStatusColors(kind)
            val statuses = mapOf(
                "ok" to status.ok, "warning" to status.warn, "failed" to status.error,
                "running" to status.info, "caution" to status.caution, "unknown" to status.muted, "grey" to Color.Gray,
            )
            for ((name, color) in OmniColors.namedHostColors(omniColorScheme(kind).surface)) {
                for ((state, statusColor) in statuses) {
                    assertTrue("$kind: $name is too close to the $state colour", perceptualDistance(color, statusColor) >= 0.09)
                }
            }
        }
    }

    /** The owner's rule (2026-11-01): no host hue near a status hue. #137 put Gold 4 degrees from amber. */
    @Test
    fun everyHostHueIsThirtyDegreesFromEveryStatusHue() {
        for (kind in OmniThemeKind.entries) {
            val status = omniStatusColors(kind)
            val statusHues = listOf(status.ok, status.warn, status.error, status.info, status.caution).map(::hue)
            for ((name, color) in OmniColors.namedHostColors(omniColorScheme(kind).surface)) {
                for (statusHue in statusHues) {
                    val gap = abs(hue(color) - statusHue).let { minOf(it, 360f - it) }
                    assertTrue("$kind: $name is $gap degrees from a status hue", gap >= 30f)
                }
            }
        }
    }

    @Test
    fun hostTextHasReadableContrastOnAllSupportedAppSurfaces() {
        val backgrounds = OmniThemeKind.entries.flatMap { kind ->
            omniColorScheme(kind).run {
                listOf(
                    background, surface, surfaceVariant, surfaceContainerLowest, surfaceContainerLow,
                    surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
                )
            }
        }.distinct()
        for (background in backgrounds) {
            for ((name, color) in OmniColors.namedHostColors(background)) {
                val foregroundY = color.luminance()
                val backgroundY = background.luminance()
                val contrast = (maxOf(foregroundY, backgroundY) + 0.05f) / (minOf(foregroundY, backgroundY) + 0.05f)
                assertTrue("$name has only $contrast contrast on $background", contrast >= 4.5f)
            }
        }
    }

    @Test
    fun coloursSavedBeforeTheChangeShowTheirReplacements() {
        val expected = mapOf(
            // Before 2026-11-01: status names, mapped as the Nov-1 rule did.
            "Cyan" to "Blue", "Green" to "Indigo", "Amber" to "Violet", "Orange" to "Magenta", "Red" to "Pink",
            // The Nov-1 names are this palette's own.
            "Blue" to "Blue", "Indigo" to "Indigo", "Violet" to "Violet", "Purple" to "Purple", "Magenta" to "Magenta", "Pink" to "Pink",
            // #137's names go back to the colour each replaced; its two new ones become Lilac and Slate.
            "Teal" to "Indigo", "Gold" to "Violet", "Copper" to "Magenta", "Rose" to "Pink", "Plum" to "Purple",
            "Olive" to "Lilac", "Ocean" to "Slate",
            "pink" to "Pink", "Default" to "Default", "" to "Default", "unknown" to "Default", "Slate" to "Slate",
        )
        expected.forEach { (saved, name) -> assertEquals(saved, name, OmniColors.hostColorName(saved)) }
        for (background in listOf(OmniColors.defaultHostSurface, Color.White)) {
            val colors = OmniColors.namedHostColors(background).toMap()
            expected.filterValues { it != "Default" }.forEach { (saved, name) ->
                assertEquals(colors.getValue(name), getServerColor(host(7, color = saved), background))
            }
        }
        val nov1Choices = listOf("Blue", "Indigo", "Violet", "Purple", "Magenta", "Pink")
        assertEquals("Previously different choices stay different", 6, nov1Choices.map(OmniColors::hostColorName).toSet().size)
        val pr137Choices = listOf("Blue", "Copper", "Teal", "Rose", "Gold", "Plum", "Olive", "Ocean")
        assertEquals("Previously different choices stay different", 8, pr137Choices.map(OmniColors::hostColorName).toSet().size)
    }

    /** A host left on "Default" gets, by its id, the colour its old default colour's name maps to. */
    @Test
    fun aHostOnDefaultKeepsTheColourItsOldDefaultMapsTo() {
        val pr137Order = listOf("Blue", "Copper", "Teal", "Rose", "Gold", "Plum", "Olive", "Ocean")
        for (id in 0 until 24) {
            val mapped = OmniColors.hostColorName(pr137Order[id % pr137Order.size])
            assertEquals("host $id", OmniColors.serverAccent(mapped, id), OmniColors.hostColor(id))
        }
    }

    @Test
    fun aHostOnDefaultIsColouredByItsIdSoARenameKeepsItsColour() {
        val web = host(3, name = "web")
        for (background in listOf(OmniColors.defaultHostSurface, Color.White)) {
            assertEquals(getServerColor(web, background), getServerColor(web.copy(name = "web renamed"), background))
            assertNotEquals("neighbouring hosts differ", getServerColor(web, background), getServerColor(host(4, name = "web"), background))
            assertTrue(getServerColor(web, background) in OmniColors.namedHostColors(background).map { it.second })
        }
        assertEquals(OmniColors.namedColors.size, (0 until OmniColors.namedColors.size).map { OmniColors.hostColor(it) }.toSet().size)
        assertTrue(OmniColors.hostColor(Int.MIN_VALUE) in OmniColors.namedColors.map { it.second })
    }

    @Test
    fun cardsHoldingOnlyAHostIdShowTheHostsOwnColour() {
        val servers = listOf(host(1, color = "Pink"), host(2))
        for (background in listOf(OmniColors.defaultHostSurface, Color.White)) {
            assertEquals(OmniColors.serverAccent("Rose", 1, background), hostAccent(servers, 1, background))
            assertEquals(getServerColor(servers[1], background), hostAccent(servers, 2, background))
            assertEquals("A host no longer listed keeps its ID", OmniColors.hostColor(9, background), hostAccent(servers, 9, background))
        }
    }

    /** HSV hue in degrees. */
    private fun hue(color: Color): Float {
        val r = color.red; val g = color.green; val b = color.blue
        val max = maxOf(r, g, b); val min = minOf(r, g, b); val d = max - min
        if (d == 0f) return 0f
        val h = when (max) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        return if (h < 0f) h + 360f else h
    }

    /** Oklab's Euclidean distance, rather than RGB channel distance; a design regression guard,
     * not a claim that every hue can be distinguished with every type of colour-vision deficiency.
     * Conversion: https://bottosson.github.io/posts/oklab/ (linear sRGB matrices).
     */
    private fun perceptualDistance(first: Color, second: Color): Double {
        fun lab(color: Color): List<Double> {
            fun linear(channel: Float): Double = channel.toDouble().let {
                if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4)
            }
            val r = linear(color.red)
            val g = linear(color.green)
            val b = linear(color.blue)
            val l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
            val m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
            val s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
            return listOf(
                0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
            )
        }
        return sqrt(lab(first).zip(lab(second)).sumOf { (a, b) -> (a - b).pow(2) })
    }
}

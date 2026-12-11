package com.jetsetslow.omniterm.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * The host identity palette: the colour a host shows on its swatch, so a list of hosts can be told
 * apart at a glance. Plain [Color]s, no Android dependency, so it moves to the shared iOS code as is.
 *
 * The app's neon primitives (cyan, magenta, amber on navy, from the first React prototype) retired
 * with the "Console" redesign; themes now come from [OmniPalette].
 */
object OmniColors {
    /** The surface host colours are tuned for when none is given: Dark's rows. */
    val defaultHostSurface = ConsoleDark.surface

    private data class HostColor(val name: String, val dark: Color, val light: Color) {
        fun on(background: Color): Color = if (background.luminance() > 0.5f) light else dark
    }

    // Identity hues avoid every status hue (owner, 2026-11-01): blues, violets, purples and pinks,
    // each 30 degrees or more from green, amber, red, cyan and orange, plus a slate and a lilac (a
    // second, greyer slate sat on High Contrast's grey for "unknown"). Each has a
    // lighter tone for dark surfaces and a deeper one for light surfaces, 4.5:1 or more on all of
    // them. The order keeps a host on "Default" in the colour its old default maps to (below).
    private val hostColors = listOf(
        HostColor("Blue", Color(0xFF5A8CFF), Color(0xFF1D4FB5)),
        HostColor("Magenta", Color(0xFFF0A6F2), Color(0xFFA21DB0)),
        HostColor("Indigo", Color(0xFF9AAEFF), Color(0xFF2B2D96)),
        HostColor("Pink", Color(0xFFF060CA), Color(0xFF8E1C78)),
        HostColor("Violet", Color(0xFF9A80E8), Color(0xFF6C3FD1)),
        HostColor("Purple", Color(0xFFC96CF6), Color(0xFF532472)),
        HostColor("Lilac", Color(0xFFC293D0), Color(0xFF715193)),
        HostColor("Slate", Color(0xFFB6C2DE), Color(0xFF273357)),
    )

    /** Default dark-surface tones, also usable without composition in identity-policy tests. */
    val namedColors: List<Pair<String, Color>> = namedHostColors(defaultHostSurface)

    /** The same named choices in the tone suited to the surface hosting their text and swatches. */
    fun namedHostColors(background: Color): List<Pair<String, Color>> =
        hostColors.map { it.name to it.on(background) }

    // Read old names without rewriting stored hosts or backups, so a saved host keeps a stable colour.
    // The status names from before 2026-11-01 map as that day's rule did (cyan to Blue, green to
    // Indigo, amber to Violet, orange to Magenta, red to Pink); #137's names map back to the colour
    // they had replaced, and its two new ones to Lilac and Slate.
    private val legacyColorNames = mapOf(
        "cyan" to "Blue", "green" to "Indigo", "amber" to "Violet", "orange" to "Magenta", "red" to "Pink",
        "teal" to "Indigo", "gold" to "Violet", "copper" to "Magenta", "rose" to "Pink", "plum" to "Purple",
        "olive" to "Lilac", "ocean" to "Slate",
    )

    /** [saved] as one of [namedColors]' names, or "Default" when it names none of them. */
    fun hostColorName(saved: String): String =
        legacyColorNames[saved.lowercase()]
            ?: namedColors.firstOrNull { it.first.equals(saved, ignoreCase = true) }?.first
            ?: "Default"

    /** The colour a host on "Default" gets: picked by its id, so it stays put through a rename. */
    fun hostColor(serverId: Int, background: Color = defaultHostSurface): Color =
        hostColors[serverId.mod(hostColors.size)].on(background)

    /**
     * A server's colour from its saved [colorName]. "Default" (or any unknown value) takes the
     * colour its id picks, while explicit user choices win.
     */
    fun serverAccent(colorName: String, serverId: Int, background: Color = defaultHostSurface): Color =
        hostColors.firstOrNull { it.name == hostColorName(colorName) }?.on(background) ?: hostColor(serverId, background)
}

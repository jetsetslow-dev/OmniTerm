package com.jetsetslow.omniterm.ui.theme

import androidx.compose.ui.text.font.FontFamily

/**
 * The bundled faces, one set of files for both apps (`shared/src/androidMain/res/font`): Android
 * loads them from its resources, iOS from the app's bundle. Bundling them is what makes the two look
 * alike: a system font would be Roboto on one and San Francisco on the other.
 */
expect object OmniFonts {
    /**
     * Public Sans (SIL Open Font License 1.1, https://github.com/uswds/public-sans), three static
     * weights. A Bold request is drawn in SemiBold, the nearest heavier weight, without faking one.
     */
    val ui: FontFamily

    /**
     * JetBrains Mono (SIL Open Font License 1.1), for data and for the terminal. Its box-drawing and
     * block characters fill the line's full height, so frames join from row to row.
     */
    val mono: FontFamily

    /** The scale on the bundled faces. */
    val type: OmniTypeScale
}

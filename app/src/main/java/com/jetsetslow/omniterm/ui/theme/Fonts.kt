package com.jetsetslow.omniterm.ui.theme

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.res.ResourcesCompat
import com.jetsetslow.omniterm.R

/**
 * The bundled faces, loaded from Android resources (the one file in this package that reads them;
 * ThemePortabilityTest allows it). Bundling them is what makes Android and iOS look alike: a system
 * font would be Roboto on one and San Francisco on the other.
 *
 * - [ui]: Public Sans (SIL Open Font License 1.1, https://github.com/uswds/public-sans), three static
 *   weights. A Bold request is drawn in SemiBold, the nearest heavier weight, without faking one.
 * - [mono]: JetBrains Mono (SIL Open Font License 1.1), for data. The terminal draws with Android's
 *   monospace face.
 */
object OmniFonts {
    val ui = FontFamily(
        Font(R.font.public_sans_regular, FontWeight.Normal),
        Font(R.font.public_sans_medium, FontWeight.Medium),
        Font(R.font.public_sans_semibold, FontWeight.SemiBold),
    )

    val mono = FontFamily(
        Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
        Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
        Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
    )

    fun terminalTypeface(context: Context): Typeface =
        ResourcesCompat.getFont(context, R.font.jetbrains_mono_regular) ?: Typeface.MONOSPACE

    fun terminalBoldTypeface(context: Context): Typeface =
        ResourcesCompat.getFont(context, R.font.jetbrains_mono_bold) ?: Typeface.MONOSPACE

    /** The scale on the bundled faces. */
    val type: OmniTypeScale by lazy { OmniTypeScale(ui, mono) }
}

package com.jetsetslow.omniterm.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.jetsetslow.omniterm.shared.R

/** The bundled faces from this module's Android resources. */
actual object OmniFonts {
    actual val ui = FontFamily(
        Font(R.font.public_sans_regular, FontWeight.Normal),
        Font(R.font.public_sans_medium, FontWeight.Medium),
        Font(R.font.public_sans_semibold, FontWeight.SemiBold),
    )

    actual val mono = FontFamily(
        Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
        Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
        Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
    )

    actual val type: OmniTypeScale by lazy { OmniTypeScale(ui, mono) }
}

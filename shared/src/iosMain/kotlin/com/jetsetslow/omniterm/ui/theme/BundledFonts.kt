package com.jetsetslow.omniterm.ui.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile

/**
 * The faces Android's `OmniFonts` loads from its resources, from the same files: `iosApp/project.yml`
 * puts them in the app's bundle. A file that is missing leaves the system's face, so the app still
 * opens; `BundledFontsTests` fails for it.
 */
internal val bundledType: OmniTypeScale by lazy {
    OmniTypeScale(
        ui = family(
            "public_sans_regular" to FontWeight.Normal,
            "public_sans_medium" to FontWeight.Medium,
            "public_sans_semibold" to FontWeight.SemiBold,
        ) ?: FontFamily.SansSerif,
        mono = family(
            "jetbrains_mono_regular" to FontWeight.Normal,
            "jetbrains_mono_medium" to FontWeight.Medium,
            "jetbrains_mono_bold" to FontWeight.Bold,
        ) ?: FontFamily.Monospace,
    )
}

private fun family(vararg faces: Pair<String, FontWeight>): FontFamily? {
    val fonts = faces.map { (name, weight) -> Font(name, bundledFile(name, "ttf") ?: return null, weight) }
    return FontFamily(fonts)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun bundledFile(name: String, type: String): ByteArray? {
    val path = NSBundle.mainBundle.pathForResource(name, ofType = type) ?: return null
    val data = NSData.dataWithContentsOfFile(path) ?: return null
    return data.bytes?.readBytes(data.length.toInt())
}

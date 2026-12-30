package com.jetsetslow.omniterm.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Android's entry point to [OmniMaterialTheme]: dynamic colour and the fonts from resources. The
 * tokens and the theme itself are shared code (`shared/.../ui/theme`).
 */
@Composable
fun MyApplicationTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  // Dynamic color is available on Android 12+
  dynamicColor: Boolean = false,
  highContrast: Boolean = false,
  /** AMOLED: pure-black surfaces in dark mode. Ignored in light or high-contrast mode. */
  amoled: Boolean = false,
  /** App-wide font scale multiplier from the Settings "Text size" option. */
  fontScale: Float = 1f,
  content: @Composable () -> Unit,
) {
  val dynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
  // Dynamic colour keeps the light or dark status colours; it never chooses high contrast or AMOLED.
  val kind = if (dynamic) omniThemeKind(darkTheme, highContrast = false, amoled = false) else omniThemeKind(darkTheme, highContrast, amoled)
  val colorScheme =
    if (dynamic) {
      val context = LocalContext.current
      if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
      omniColorScheme(kind)
    }
  OmniMaterialTheme(kind, OmniFonts.type, colorScheme, fontScale, content)
}

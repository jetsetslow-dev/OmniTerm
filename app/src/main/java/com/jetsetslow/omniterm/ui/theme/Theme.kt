package com.jetsetslow.omniterm.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * The Material colour scheme of [kind], from its [OmniPalette]. The platform-neutral tokens live in
 * OmniPalette.kt, Type.kt, Shape.kt and OmniMotion.kt; this file is the Android entry point (dynamic
 * colour, fonts from resources), so it may use Android APIs (ThemePortabilityTest allows it).
 */
fun omniColorScheme(kind: OmniThemeKind): ColorScheme = omniPalette(kind).toColorScheme()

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

  // Override the density's fontScale so every `.sp` (including each screen's explicit sizes)
  // scales uniformly with the user's choice.
  val base = LocalDensity.current
  val scaled = Density(base.density, base.fontScale * fontScale)
  val type = OmniFonts.type
  CompositionLocalProvider(
    LocalDensity provides scaled,
    LocalOmniStatusColors provides omniStatusColors(kind),
    LocalOmniThemeKind provides kind,
    LocalOmniType provides type,
  ) {
    MaterialTheme(colorScheme = colorScheme, typography = type.material, shapes = OmniShapes.material, content = content)
  }
}

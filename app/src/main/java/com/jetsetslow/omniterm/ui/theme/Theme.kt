package com.jetsetslow.omniterm.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

import androidx.compose.ui.graphics.Color

// OmniTerm dark scheme — maps the design tokens onto Material 3 colour roles so every screen
// (cards, bars, chips, buttons) picks up the dark palette automatically. The background is a very
// dark grey (AMOLED is the pure-black choice); cards and raised surfaces step up from it.
private val DarkColorScheme =
  darkColorScheme(
    primary = OmniColors.cyan,
    onPrimary = OmniColors.bg0,
    primaryContainer = OmniColors.cyanDim,
    onPrimaryContainer = OmniColors.cyan,
    secondary = OmniColors.purple,
    onSecondary = OmniColors.bg0,
    secondaryContainer = OmniColors.purpleDim,
    onSecondaryContainer = OmniColors.purple,
    tertiary = OmniColors.amber,
    onTertiary = OmniColors.bg0,
    background = OmniColors.bg1,
    onBackground = OmniColors.textPrimary,
    surface = OmniColors.bg1,
    onSurface = OmniColors.textPrimary,
    surfaceVariant = OmniColors.bg3,
    // Brighter than the raw OmniTerm textSecondary token so secondary text clears AA contrast on AMOLED black.
    onSurfaceVariant = Color(0xFF8FA2BC),
    surfaceContainerLowest = OmniColors.bg0,
    surfaceContainerLow = Color(0xFF0F1520),
    surfaceContainer = Color(0xFF131B29),
    surfaceContainerHigh = Color(0xFF182133),
    surfaceContainerHighest = OmniColors.bg4,
    error = DarkStatusColors.error,
    onError = OmniColors.bg0,
    // Card and field borders: 3:1 on every surface (WCAG 1.4.11), a low-chroma grey-blue so a border
    // never reads as an accent. OmniColors.border was 1.24:1 on a card. Dividers keep the faint one.
    outline = Color(0xFF5C708F),
    outlineVariant = OmniColors.border,
  )

// OmniTerm light scheme — same accent identity (cyan/purple/amber) tuned for light surfaces. The
// primary is deep enough for its own text on white and for white text on it (4.5:1 both ways).
private val LightColorScheme =
  lightColorScheme(
    primary = LightStatusColors.info,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB3EBF2),
    onPrimaryContainer = Color(0xFF00363F),
    secondary = Color(0xFF8E24AA),
    onSecondary = Color.White,
    // A selected filter chip, the Term header's actions and the incoming-share card: the light
    // cyan of primaryContainer, not Material's default lavender.
    secondaryContainer = Color(0xFFB3EBF2),
    onSecondaryContainer = Color(0xFF00363F),
    tertiary = Color(0xFFB26A00),
    onTertiary = Color.White,
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF1A1F2B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1F2B),
    surfaceVariant = Color(0xFFE6EAF0),
    onSurfaceVariant = Color(0xFF4A5568),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F4F8),
    surfaceContainer = Color(0xFFEDF1F6),
    surfaceContainerHigh = Color(0xFFE6EAF0),
    surfaceContainerHighest = Color(0xFFDFE4EC),
    error = LightStatusColors.error,
    onError = Color.White,
    // 3:1 on every light surface, as Dark's; #C2CAD6 was 1.46:1 on a card.
    outline = Color(0xFF71829C),
    outlineVariant = Color(0xFFD7DDE6),
  )

// AMOLED variant of the OmniTerm dark scheme: every background/surface role is pure black so OLED
// pixels switch fully off. Element separation comes from the (kept, slightly brightened) borders and
// the accent colours — without them a pure-black UI collapses into a featureless void. Same accent
// identity (cyan/purple/amber) and text colours as DarkColorScheme.
private val AmoledColorScheme =
  darkColorScheme(
    primary = OmniColors.cyan,
    onPrimary = Color.Black,
    primaryContainer = OmniColors.cyanDim,
    onPrimaryContainer = OmniColors.cyan,
    secondary = OmniColors.purple,
    onSecondary = Color.Black,
    secondaryContainer = OmniColors.purpleDim,
    onSecondaryContainer = OmniColors.purple,
    tertiary = OmniColors.amber,
    onTertiary = Color.Black,
    background = Color.Black,
    onBackground = OmniColors.textPrimary,
    surface = Color.Black,
    onSurface = OmniColors.textPrimary,
    surfaceVariant = Color.Black,
    onSurfaceVariant = Color(0xFF8FA2BC),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color.Black,
    surfaceContainer = Color.Black,
    surfaceContainerHigh = Color.Black,
    surfaceContainerHighest = Color.Black,
    error = DarkStatusColors.error,
    onError = Color.Black,
    // Brighter than the standard border so cards/dividers stay visible against pure black.
    // On black, a card is only its border: 3:1 (OmniColors.borderHi was 1.98:1).
    outline = Color(0xFF4B5B75),
    outlineVariant = OmniColors.border,
  )

// High Contrast sets every role it relies on: Material's defaults for the unset ones are tinted
// (lavender cards in High Contrast Light, grey-violet in High Contrast Dark). Cards are neutral greys.
private val HighContrastDarkColorScheme =
  darkColorScheme(
    primary = Color(0xFF00FFFF),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF005555),
    onPrimaryContainer = Color(0xFF00FFFF),
    secondary = Color(0xFFFF00FF),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF333333),
    onSecondaryContainer = Color.White,
    tertiary = HighContrastDarkStatusColors.warn,
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF333333),
    onTertiaryContainer = Color.White,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF222222),
    onSurfaceVariant = Color.White,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF1C1C1C),
    surfaceContainerHighest = Color(0xFF262626),
    surfaceTint = Color.Transparent,
    error = HighContrastDarkStatusColors.error,
    onError = Color.Black,
    errorContainer = Color(0xFF333333),
    onErrorContainer = HighContrastDarkStatusColors.error,
    outline = Color.White,
    outlineVariant = Color.White,
  )

private val HighContrastLightColorScheme =
  lightColorScheme(
    primary = Color(0xFF0000EE),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDDDFF),
    onPrimaryContainer = Color.Black,
    secondary = Color(0xFF5500AA),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E0E0),
    onSecondaryContainer = Color.Black,
    tertiary = HighContrastLightStatusColors.warn,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE0E0E0),
    onTertiaryContainer = Color.Black,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFEEEEEE),
    onSurfaceVariant = Color.Black,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFF5F5F5),
    surfaceContainerHigh = Color(0xFFEEEEEE),
    surfaceContainerHighest = Color(0xFFE6E6E6),
    surfaceTint = Color.Transparent,
    error = HighContrastLightStatusColors.error,
    onError = Color.White,
    errorContainer = Color(0xFFE0E0E0),
    onErrorContainer = HighContrastLightStatusColors.error,
    outline = Color.Black,
    outlineVariant = Color.Black,
  )

/** The Material colour scheme of [kind]. */
fun omniColorScheme(kind: OmniThemeKind): ColorScheme = when (kind) {
  OmniThemeKind.Light -> LightColorScheme
  OmniThemeKind.Dark -> DarkColorScheme
  OmniThemeKind.Amoled -> AmoledColorScheme
  OmniThemeKind.HighContrastLight -> HighContrastLightColorScheme
  OmniThemeKind.HighContrastDark -> HighContrastDarkColorScheme
}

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
  val base = androidx.compose.ui.platform.LocalDensity.current
  val scaled = androidx.compose.ui.unit.Density(base.density, base.fontScale * fontScale)
  androidx.compose.runtime.CompositionLocalProvider(
    androidx.compose.ui.platform.LocalDensity provides scaled,
    LocalOmniStatusColors provides omniStatusColors(kind),
    LocalOmniThemeKind provides kind,
  ) {
    MaterialTheme(colorScheme = colorScheme, typography = Typography, content = content)
  }
}

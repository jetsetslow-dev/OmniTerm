package com.jetsetslow.omniterm.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * One app theme's colours, by role ("Console", docs/design/UI_DIRECTION.md section 4.2). Every
 * screen reads them through Material's colour scheme ([toColorScheme]) or [OmniTheme.status]
 * ([toStatusColors]); nothing paints a raw colour. Grey by default, colour for meaning: one accent
 * for selection and focus, red, amber and green only for state, a host's colour only on its swatch.
 *
 * Plain [Color]s and Material's scheme builders, nothing Android-only, so the palettes move to the
 * shared iOS code unchanged (ThemePortabilityTest keeps it that way).
 */
@Immutable
data class OmniPalette(
    /** The page, and the top and bottom bars on it. */
    val background: Color,
    /** List rows and cards: one tone step up from the page. */
    val surface: Color,
    /** Fields, menus, dialogs: a second step. */
    val raised: Color,
    /** Keys, pressed and selected rows: the third step. */
    val high: Color,
    /** Between [background] and [surface]: a bottom sheet, a quiet band. */
    val surfaceLow: Color,
    /** Dividers between rows. Decoration only, never the only edge of a control. */
    val hairline: Color,
    /** The edge of a field, a chip or an outlined button: 3:1 on every surface. */
    val outline: Color,
    val text: Color,
    /** Second line of a row, labels. */
    val textSecondary: Color,
    /** Timestamps, hints, a host with no reading yet. */
    val textMuted: Color,
    /** The one accent: the selected tab, focus, the primary action. */
    val accent: Color,
    val onAccent: Color,
    /** A selected chip, a latched key. */
    val accentContainer: Color,
    val onAccentContainer: Color,
    /** Material's secondary role. Console has one accent, so it is [accent] unless a theme says otherwise. */
    val secondary: Color = accent,
    val onSecondary: Color = onAccent,
    val selectedContainer: Color = accentContainer,
    val onSelectedContainer: Color = onAccentContainer,
    val ok: Color,
    val warn: Color,
    val error: Color,
    val onError: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
    val warnContainer: Color,
    val onWarnContainer: Color,
    /** "Running" and information: the accent, in Console. */
    val info: Color = accent,
    /** A milder alarm than [error]. Console spends one colour on warnings, so it is [warn]. */
    val caution: Color = warn,
    /** A second, neutral ink for gauges and marks that carry no state. */
    val statusAccent: Color = textSecondary,
    /** A metric bar in its normal range: grey; warning and critical colours only past 70 and 85 %. */
    val bar: Color,
    /** The empty part of a bar. */
    val track: Color,
    /** Chart gridlines: 3:1 on every surface. */
    val grid: Color = outline,
    val inverseSurface: Color,
    val inverseOnSurface: Color,
    val inverseAccent: Color,
    val isDark: Boolean,
) {
    /** Material's roles. The bars sit on the page (surface = background); rows are surfaceContainer. */
    fun toColorScheme(): ColorScheme {
        val base = if (isDark) darkColorScheme() else lightColorScheme()
        return base.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accentContainer,
            onPrimaryContainer = onAccentContainer,
            inversePrimary = inverseAccent,
            secondary = secondary,
            onSecondary = onSecondary,
            secondaryContainer = selectedContainer,
            onSecondaryContainer = onSelectedContainer,
            tertiary = warn,
            onTertiary = readableOn(warn),
            tertiaryContainer = warnContainer,
            onTertiaryContainer = onWarnContainer,
            background = background,
            onBackground = text,
            surface = background,
            onSurface = text,
            surfaceVariant = raised,
            onSurfaceVariant = textSecondary,
            surfaceTint = Color.Transparent,
            inverseSurface = inverseSurface,
            inverseOnSurface = inverseOnSurface,
            error = error,
            onError = onError,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer,
            outline = outline,
            outlineVariant = hairline,
            scrim = Color.Black,
            surfaceBright = high,
            surfaceDim = background,
            surfaceContainerLowest = background,
            surfaceContainerLow = surfaceLow,
            surfaceContainer = surface,
            surfaceContainerHigh = raised,
            surfaceContainerHighest = high,
        )
    }

    fun toStatusColors(): OmniStatusColors = OmniStatusColors(
        ok = ok,
        warn = warn,
        error = error,
        info = info,
        accent = statusAccent,
        caution = caution,
        muted = textMuted,
        track = track,
        grid = grid,
        bar = bar,
    )
}

// Dark: a very dark grey, not black, with rows one step up. Text and status colours are 4.5:1 or
// more on every surface (the muted grey and the outline are a shade lighter than the design
// record's, which measured them on three surfaces, not the fourth).
internal val ConsoleDark = OmniPalette(
    background = Color(0xFF0F1316),
    surface = Color(0xFF151A1E),
    raised = Color(0xFF1B2126),
    high = Color(0xFF222930),
    surfaceLow = Color(0xFF12161A),
    hairline = Color(0xFF252C32),
    outline = Color(0xFF67737E),
    text = Color(0xFFE4E9EC),
    textSecondary = Color(0xFF9BA6AE),
    textMuted = Color(0xFF869199),
    accent = Color(0xFF4FC1BE),
    onAccent = Color(0xFF0F1316),
    accentContainer = Color(0xFF18302F),
    onAccentContainer = Color(0xFF8FDCD9),
    ok = Color(0xFF4CCB82),
    warn = Color(0xFFE7B24A),
    error = Color(0xFFF2716F),
    onError = Color(0xFF0F1316),
    errorContainer = Color(0xFF3A1D1D),
    onErrorContainer = Color(0xFFF8B4B2),
    warnContainer = Color(0xFF392D14),
    onWarnContainer = Color(0xFFF3D28E),
    bar = Color(0xFF7F8A93),
    track = Color(0xFF2A3238),
    inverseSurface = Color(0xFFE4E9EC),
    inverseOnSurface = Color(0xFF151A1E),
    inverseAccent = Color(0xFF00716F),
    isDark = true,
)

// AMOLED: the page and the bars are black (pixels off); rows and fields keep a faint step so a list
// is not one black void. Same text, accent and status colours as Dark.
internal val ConsoleAmoled = ConsoleDark.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF0A0D0F),
    raised = Color(0xFF111518),
    high = Color(0xFF181D21),
    surfaceLow = Color(0xFF050607),
    hairline = Color(0xFF1B2126),
)

// Light: a pale grey page with white rows. The muted grey, the green and the outline are a shade
// deeper than the design record's, for the same reason as Dark's.
internal val ConsoleLight = OmniPalette(
    background = Color(0xFFF5F7F8),
    surface = Color(0xFFFFFFFF),
    raised = Color(0xFFECEFF1),
    high = Color(0xFFE3E7EA),
    surfaceLow = Color(0xFFF9FAFB),
    hairline = Color(0xFFDFE4E7),
    outline = Color(0xFF79858E),
    text = Color(0xFF151A1E),
    textSecondary = Color(0xFF4C5761),
    textMuted = Color(0xFF5E6871),
    accent = Color(0xFF00716F),
    onAccent = Color(0xFFFFFFFF),
    accentContainer = Color(0xFFD8EEED),
    onAccentContainer = Color(0xFF00403F),
    ok = Color(0xFF1C7642),
    warn = Color(0xFF8A5B00),
    error = Color(0xFFC0282E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE4E4),
    onErrorContainer = Color(0xFF7A1218),
    warnContainer = Color(0xFFF7ECD5),
    onWarnContainer = Color(0xFF573A00),
    bar = Color(0xFF6E7983),
    track = Color(0xFFDCE1E4),
    inverseSurface = Color(0xFF2A3238),
    inverseOnSurface = Color(0xFFF5F7F8),
    inverseAccent = Color(0xFF4FC1BE),
    isDark = false,
)

// High Contrast keeps its 7:1 colours (main text 7:1 or more on every surface, status colours too);
// only type, shape and spacing follow Console. Neutral grey surfaces, no tint.
internal val HighContrastDark = OmniPalette(
    background = Color.Black,
    surface = Color(0xFF121212),
    raised = Color(0xFF1C1C1C),
    high = Color(0xFF262626),
    surfaceLow = Color(0xFF0A0A0A),
    hairline = Color.White,
    outline = Color.White,
    text = Color.White,
    textSecondary = Color.White,
    textMuted = Color(0xFFA3A3A3),
    accent = Color(0xFF00FFFF),
    onAccent = Color.Black,
    accentContainer = Color(0xFF005555),
    onAccentContainer = Color(0xFF00FFFF),
    secondary = Color(0xFFFF00FF),
    onSecondary = Color.Black,
    selectedContainer = Color(0xFF333333),
    onSelectedContainer = Color.White,
    ok = Color(0xFF4DFF9A),
    warn = Color(0xFFFFC233),
    error = Color(0xFFFF6B7F),
    onError = Color.Black,
    errorContainer = Color(0xFF333333),
    onErrorContainer = Color(0xFFFF6B7F),
    warnContainer = Color(0xFF333333),
    onWarnContainer = Color.White,
    info = Color(0xFF4DF0FF),
    caution = Color(0xFFFF9749),
    statusAccent = Color(0xFFEE8AFF),
    bar = Color(0xFFBDBDBD),
    track = Color(0xFF3D3D3D),
    grid = Color(0xFF9E9E9E),
    inverseSurface = Color.White,
    inverseOnSurface = Color.Black,
    inverseAccent = Color(0xFF005555),
    isDark = true,
)

internal val HighContrastLight = OmniPalette(
    background = Color.White,
    surface = Color(0xFFF5F5F5),
    raised = Color(0xFFEEEEEE),
    high = Color(0xFFE6E6E6),
    surfaceLow = Color(0xFFFAFAFA),
    hairline = Color.Black,
    outline = Color.Black,
    text = Color.Black,
    textSecondary = Color.Black,
    textMuted = Color(0xFF5C5C5C),
    accent = Color(0xFF0000EE),
    onAccent = Color.White,
    accentContainer = Color(0xFFDDDDFF),
    onAccentContainer = Color.Black,
    secondary = Color(0xFF5500AA),
    onSecondary = Color.White,
    selectedContainer = Color(0xFFE0E0E0),
    onSelectedContainer = Color.Black,
    ok = Color(0xFF00572D),
    warn = Color(0xFF664400),
    error = Color(0xFF9A001E),
    onError = Color.White,
    errorContainer = Color(0xFFE0E0E0),
    onErrorContainer = Color(0xFF9A001E),
    warnContainer = Color(0xFFE0E0E0),
    onWarnContainer = Color.Black,
    info = Color(0xFF00525C),
    caution = Color(0xFF7D3500),
    statusAccent = Color(0xFF820098),
    bar = Color(0xFF5C5C5C),
    track = Color(0xFFC4C4C4),
    grid = Color(0xFF767676),
    inverseSurface = Color.Black,
    inverseOnSurface = Color.White,
    inverseAccent = Color(0xFF9999FF),
    isDark = false,
)

/** The palette of [kind]. */
fun omniPalette(kind: OmniThemeKind): OmniPalette = when (kind) {
    OmniThemeKind.Light -> ConsoleLight
    OmniThemeKind.Dark -> ConsoleDark
    OmniThemeKind.Amoled -> ConsoleAmoled
    OmniThemeKind.HighContrastLight -> HighContrastLight
    OmniThemeKind.HighContrastDark -> HighContrastDark
}

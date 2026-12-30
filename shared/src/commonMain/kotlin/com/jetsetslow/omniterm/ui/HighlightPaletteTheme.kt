package com.jetsetslow.omniterm.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Theme-aware highlight palette: one of two fixed palettes, picked by the luminance of the current
 * MaterialTheme's surface. Dark/AMOLED (and dark high-contrast) get bright accents on near-black;
 * light (and light high-contrast) get deeper accents readable on white; both keep a comment colour
 * with real contrast (the old fixed `OmniTheme.status.muted` was near-invisible).
 */
@androidx.compose.runtime.Composable
fun rememberHighlightPalette(): HighlightPalette {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    return androidx.compose.runtime.remember(scheme.surface, scheme.primary) { highlightPalette(dark) }
}

/** The syntax palette for a dark or light editor surface, pure so every colour's contrast can be tested. */
fun highlightPalette(dark: Boolean): HighlightPalette = if (dark) HighlightPalette(
    comment = Color(0xFF7A899F),   // readable grey-blue on dark
    string = Color(0xFF6BE39B),
    number = Color(0xFFFFC04D),
    key = Color(0xFF4DD0E1),
    keyword = Color(0xFFCE93D8),
) else HighlightPalette(
    comment = Color(0xFF616A73),
    string = Color(0xFF0A7D33),    // deep green, legible on white
    number = Color(0xFF9A5B00),    // deep amber
    key = Color(0xFF00697A),       // deep cyan
    keyword = Color(0xFF7B1FA2),   // deep purple
)

private fun Color.luminance(): Float = 0.299f * red + 0.587f * green + 0.114f * blue

/**
 * Theme-resolved colours for each [HiKind]. Built in a composable from the active MaterialTheme so
 * highlighting stays readable on dark, AMOLED, light, and high-contrast themes alike.
 */
data class HighlightPalette(
    val comment: Color,
    val string: Color,
    val number: Color,
    val key: Color,
    val keyword: Color,
) {
    fun colorFor(kind: HiKind): Color = when (kind) {
        HiKind.COMMENT -> comment
        HiKind.STRING -> string
        HiKind.NUMBER -> number
        HiKind.KEY -> key
        HiKind.KEYWORD -> keyword
    }
}

/** [text] coloured by [tokens] in [palette]: the editor's colouring, which the Markdown preview's code blocks use too. */
fun highlightedText(text: String, tokens: List<HiToken>, palette: HighlightPalette): AnnotatedString =
    AnnotatedString(text, tokens.map { AnnotatedString.Range(SpanStyle(color = palette.colorFor(it.kind)), it.start, it.end) })

/**
 * [VisualTransformation] that colours the buffer for [lang] using [palette] without changing its
 * layout (offsets map 1:1, so cursor/selection math is untouched). Highlighting is skipped when the
 * text exceeds [maxChars] (the user-configurable cap, already clamped via [clampHighlightLimit]).
 */
class CodeHighlightTransformation(
    private val lang: CodeLanguage,
    private val palette: HighlightPalette,
    private val maxChars: Int,
) : VisualTransformation {
    private val highlighter = incrementalHighlighter(lang)

    // The last result, keyed by (text, palette): filter() runs on every keystroke and
    // recomposition, and rebuilding every SpanStyle range each time allocated a fresh
    // token-sized list for a buffer that usually has not changed. The palette is a
    // constructor property, so a palette change arrives as a new transformation instance
    // (the editor remembers it by palette); the key still names it explicitly.
    private var cachedText: String? = null
    private var cachedPalette: HighlightPalette? = null
    private var cachedResult: TransformedText? = null

    override fun filter(text: AnnotatedString): TransformedText {
        if (lang == CodeLanguage.NONE || maxChars <= 0 || text.length > maxChars) {
            cachedText = null
            cachedPalette = null
            cachedResult = null
            return TransformedText(text, OffsetMapping.Identity)
        }
        val source = text.text
        val cached = cachedResult
        if (cached != null && cachedText == source && cachedPalette == palette) return cached
        val result = TransformedText(
            highlightedText(source, highlighter(source), palette),
            OffsetMapping.Identity,
        )
        cachedText = source
        cachedPalette = palette
        cachedResult = result
        return result
    }
}

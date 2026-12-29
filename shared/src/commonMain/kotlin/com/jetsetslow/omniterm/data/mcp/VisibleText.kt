package com.jetsetslow.omniterm.data.mcp

/**
 * Text shown for approval, with every character that could hide or reorder it spelled out: a
 * right-to-left override or a zero-width character would let a command read differently from what
 * runs. `[U+202E]` stands where the character was. What runs is not changed.
 */
object VisibleText {
    fun of(text: String): String {
        if (text.none { it.code >= 0x7F || it.code < 0x20 }) return text
        return buildString(text.length) {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                val codePoint: Int
                val size: Int
                if (c.isHighSurrogate() && i + 1 < text.length) {
                    val lo = text[i + 1]
                    if (lo.isLowSurrogate()) {
                        codePoint = ((c.code - 0xD800) shl 10) + (lo.code - 0xDC00) + 0x10000
                        size = 2
                    } else {
                        codePoint = c.code
                        size = 1
                    }
                } else {
                    codePoint = c.code
                    size = 1
                }
                if (hidden(codePoint)) {
                    append("[U+")
                    append(codePoint.toString(16).uppercase().padStart(4, '0'))
                    append(']')
                } else {
                    append(c)
                    if (size == 2) append(text[i + 1])
                }
                i += size
            }
        }
    }

    private fun hidden(c: Int): Boolean = when {
        c <= 0xFFFF -> {
            val category = c.toChar().category
            when (category) {
                CharCategory.CONTROL -> c != '\n'.code && c != '\t'.code
                CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
                CharCategory.SURROGATE -> true
                // Blank but not a space to the shell, or drawn as nothing at all.
                CharCategory.SPACE_SEPARATOR -> c != ' '.code
                else -> c in INVISIBLE_LETTERS || c in 0xFE00..0xFE0F
            }
        }
        FORMAT_RANGES.any { c in it } -> true
        c in 0xE0100..0xE01EF -> true
        else -> false
    }

    // Hangul fillers and the braille blank: letters by category, drawn empty. The combining joiner.
    private val INVISIBLE_LETTERS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800, 0x034F)

    // FORMAT (Cf) code points above 0xFFFF.
    private val FORMAT_RANGES = listOf(
        0x110BD..0x110BD,
        0x110CD..0x110CD,
        0x13430..0x1343F,
        0x1BCA0..0x1BCA3,
        0x1D173..0x1D17A,
        0xE0001..0xE0001,
        0xE0020..0xE007F,
    )
}

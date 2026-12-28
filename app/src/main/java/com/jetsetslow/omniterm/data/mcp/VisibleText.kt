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
                val c = text.codePointAt(i)
                if (hidden(c)) append("[U+%04X]".format(java.util.Locale.ROOT, c)) else appendCodePoint(c)
                i += Character.charCount(c)
            }
        }
    }

    private fun hidden(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.CONTROL -> c != '\n'.code && c != '\t'.code
        Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> true
        // Blank but not a space to the shell, or drawn as nothing at all.
        Character.SPACE_SEPARATOR -> c != ' '.code
        else -> c in INVISIBLE_LETTERS || c in 0xFE00..0xFE0F || c in 0xE0100..0xE01EF
    }

    // Hangul fillers and the braille blank: letters by category, drawn empty. The combining joiner.
    private val INVISIBLE_LETTERS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800, 0x034F)
}

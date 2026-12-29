package com.jetsetslow.omniterm.data.mcp

import org.junit.Assert.assertEquals
import org.junit.Test

class VisibleTextTest {
    @Test
    fun ordinaryTextIsLeftAlone() {
        listOf("ls -la /srv\n\techo ok", "größe 日本語 🚀", "").forEach { assertEquals(it, VisibleText.of(it)) }
    }

    @Test
    fun charactersThatHideOrReorderTextAreSpelledOut() {
        assertEquals("rm [U+202E]txt", VisibleText.of("rm \u202Etxt"))
        assertEquals("a[U+200B]b[U+2066]c[U+FEFF]", VisibleText.of("a\u200Bb\u2066c\uFEFF"))
        assertEquals("a[U+000D]b[U+001B][U+2028][U+00A0]", VisibleText.of("a\rb\u001B\u2028\u00A0"))
        assertEquals("x[U+E0041][U+3164]", VisibleText.of("x\uDB40\uDC41\u3164"))
    }

    @Test
    fun loneSurrogatesAreSpelledOut() {
        assertEquals("[U+D800]", VisibleText.of("\uD800"))
        assertEquals("[U+DFFF]", VisibleText.of("\uDFFF"))
        assertEquals("a[U+D800]b", VisibleText.of("a\uD800b"))
    }

    @Test
    fun allCodePointsMatchTheOldCode() {
        for (c in 0..0x10FFFF) {
            val text = String(intArrayOf(c), 0, 1)
            // Java 17 knows Unicode 13 only: U+13439..U+1343F are format characters since 15.
            if (c in 0x13439..0x1343F && Character.getType(c).toByte() == Character.UNASSIGNED) {
                assertEquals("[U+${c.toString(16).uppercase()}]", VisibleText.of(text))
                continue
            }
            assertEquals("code point U+${c.toString(16).uppercase()}", oldOf(text), VisibleText.of(text))
        }
    }

    private fun oldOf(text: String): String {
        if (text.none { it.code >= 0x7F || it.code < 0x20 }) return text
        return buildString(text.length) {
            var i = 0
            while (i < text.length) {
                val c = text.codePointAt(i)
                if (oldHidden(c)) append("[U+%04X]".format(java.util.Locale.ROOT, c)) else appendCodePoint(c)
                i += Character.charCount(c)
            }
        }
    }

    private fun oldHidden(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.CONTROL -> c != '\n'.code && c != '\t'.code
        Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> true
        // Blank but not a space to the shell, or drawn as nothing at all.
        Character.SPACE_SEPARATOR -> c != ' '.code
        else -> c in OLD_INVISIBLE_LETTERS || c in 0xFE00..0xFE0F || c in 0xE0100..0xE01EF
    }

    private val OLD_INVISIBLE_LETTERS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800, 0x034F)
}

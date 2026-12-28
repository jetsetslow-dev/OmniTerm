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
}

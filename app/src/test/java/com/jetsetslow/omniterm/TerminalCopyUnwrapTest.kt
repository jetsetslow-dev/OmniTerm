package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.unwrapCopiedTerminalText
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalCopyUnwrapTest {

    @Test
    fun wrappedPathJoinsWithoutSpaceOrNewline() {
        val input = "Open /home/user/very/long/valida\n  tion/report.txt for details"
        assertEquals("Open /home/user/very/long/validation/report.txt for details", unwrapCopiedTerminalText(input))
    }

    @Test
    fun wrappedUrlJoinsWithoutSpace() {
        val input = "Docs: https://example.com/guides/getting-\n  started/index.html now"
        assertEquals("Docs: https://example.com/guides/getting-started/index.html now", unwrapCopiedTerminalText(input))
    }

    @Test
    fun wrappedProseJoinsWithSpace() {
        val input = "The quick brown fox jumps over the\n  lazy dog today."
        assertEquals("The quick brown fox jumps over the lazy dog today.", unwrapCopiedTerminalText(input))
    }

    @Test
    fun blankLinesStayParagraphBreaks() {
        val input = "First para line one\n  continues here.\n\nSecond para starts\n  and continues."
        assertEquals("First para line one continues here.\n\nSecond para starts and continues.", unwrapCopiedTerminalText(input))
    }

    @Test
    fun bulletListKeepsItsNewlines() {
        val input = "- first item\n- second item\n  - nested item\n- third item"
        assertEquals(input, unwrapCopiedTerminalText(input))
    }

    @Test
    fun wrappedBulletContinuationJoinsItsBullet() {
        val input = "- first item that wraps\n  onto a second row\n- second item"
        assertEquals("- first item that wraps onto a second row\n- second item", unwrapCopiedTerminalText(input))
    }

    @Test
    fun codeIndentedFourSpacesKeepsItsNewlines() {
        val input = "Run this:\n    val x = computeValue(a, b)\n    val y = x + 1\nDone."
        assertEquals(input, unwrapCopiedTerminalText(input))
    }

    @Test
    fun plainLinesWithoutContinuationIndentAreUnchanged() {
        assertEquals("one\ntwo\nthree", unwrapCopiedTerminalText("one\ntwo\nthree"))
    }
}

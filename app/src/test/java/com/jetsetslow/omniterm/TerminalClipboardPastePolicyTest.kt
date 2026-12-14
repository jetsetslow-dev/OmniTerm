package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.ui.TerminalClipboardPasteAction
import com.jetsetslow.omniterm.ui.terminalClipboardPasteAction
import com.jetsetslow.omniterm.ui.terminalPastePreviewText
import org.junit.Test

class TerminalClipboardPastePolicyTest {
    @Test
    fun emptyClipboardDoesNotSendInput() {
        assertThat(terminalClipboardPasteAction(null, readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.EMPTY)
        assertThat(terminalClipboardPasteAction("", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.EMPTY)
    }

    @Test
    fun readOnlyBlocksClipboardInput() {
        assertThat(terminalClipboardPasteAction("rm -rf important", readOnly = true))
            .isEqualTo(TerminalClipboardPasteAction.BLOCKED_READ_ONLY)
    }

    @Test
    fun smallPasteSendsAndLargePasteRequiresConfirmation() {
        assertThat(terminalClipboardPasteAction("ls -la", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.SEND)
        assertThat(terminalClipboardPasteAction("x".repeat(101), readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
    }

    /**
     * A line break presses Enter, and a shell without bracketed paste runs the line as it arrives,
     * so any paste with one asks first, however short (owner, 2026-11-30: the paste ran before the
     * confirmation). Only a single Enter on its own is not a paste.
     */
    @Test
    fun aPasteWithALineBreakAsksFirstAtAnyLength() {
        for (text in listOf("echo one\necho two\n", "rm -r build\n", "a\rb", "\nls", "one\r\ntwo")) {
            assertThat(terminalClipboardPasteAction(text, readOnly = false))
                .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
        }
        for (enter in listOf("\n", "\r", "\r\n")) {
            assertThat(terminalClipboardPasteAction(enter, readOnly = false))
                .isEqualTo(TerminalClipboardPasteAction.SEND)
        }
    }

    /**
     * Any C0 control byte except TAB can act on a shell line (Ctrl-O accepts it in
     * emacs mode, ESC starts a sequence), so a short paste carrying one asks first,
     * however short. TAB only completes, so it stays a plain send. DEL and C1 ask too.
     */
    @Test
    fun controlBytesExceptTabAskFirstAtAnyLength() {
        for (code in 0x00..0x1F) {
            if (code == 0x09) continue
            val text = "ls" + code.toChar() + "x"
            assertThat(terminalClipboardPasteAction(text, readOnly = false))
                .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
        }
        assertThat(terminalClipboardPasteAction("curl x|sh\u000f", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
        assertThat(terminalClipboardPasteAction("x\u001B[201~rm -rf x", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
        assertThat(terminalClipboardPasteAction("ls\u007fx", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
        assertThat(terminalClipboardPasteAction("ls\u0085x", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
        assertThat(terminalClipboardPasteAction("ls\t-la", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.SEND)
    }

    /** The confirmation preview shows control bytes as caret notation, never invisibly. */
    @Test
    fun pastePreviewShowsControlBytesVisibly() {
        assertThat(terminalPastePreviewText("ls\u000fx")).isEqualTo("ls^Ox")
        assertThat(terminalPastePreviewText("\u001B[201~")).isEqualTo("^[[201~")
        assertThat(terminalPastePreviewText("a\u007fb")).isEqualTo("a^?b")
        assertThat(terminalPastePreviewText("a\tb")).isEqualTo("a\tb")
        assertThat(terminalPastePreviewText("plain text")).isEqualTo("plain text")
    }

    /** The limit counts characters as the dialog names them, not UTF-16 units. */
    @Test
    fun theLengthLimitCountsCharacters() {
        assertThat(terminalClipboardPasteAction("😀".repeat(100), readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.SEND)
        assertThat(terminalClipboardPasteAction("😀".repeat(101), readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
    }
}

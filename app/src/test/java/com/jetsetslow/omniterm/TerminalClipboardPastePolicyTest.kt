package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.ui.TerminalClipboardPasteAction
import com.jetsetslow.omniterm.ui.TerminalPasteConfirmReason
import com.jetsetslow.omniterm.ui.terminalClipboardPasteAction
import com.jetsetslow.omniterm.ui.terminalImeCommitNeedsConfirmation
import com.jetsetslow.omniterm.ui.terminalPasteConfirmReason
import com.jetsetslow.omniterm.ui.terminalPasteNeedsConfirmation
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
     * A keyboard committing a suggestion plus Enter in one edit ("/context\n") is typing, not a
     * paste: its only newline is the trailing Enter, so it never asks.
     */
    @Test
    fun imeCommitWithOnlyATrailingEnterDoesNotAsk() {
        for (commit in listOf("/context\n", "ls\n", "ls\r", "ls\r\n", "\n")) {
            assertThat(terminalImeCommitNeedsConfirmation(commit)).isFalse()
        }
    }

    @Test
    fun imeCommitWithAnInteriorNewlineStillAsks() {
        for (commit in listOf("a\nb", "a\nb\n", "\nls")) {
            assertThat(terminalImeCommitNeedsConfirmation(commit)).isTrue()
        }
    }

    /** The control-character rule covers keyboard commits too, with or without the trailing Enter. */
    @Test
    fun imeCommitWithAControlCharacterStillAsks() {
        for (commit in listOf("ls\u000f", "ls\u000f\n", "x\u001B[201~\n", "ls\u007fx", "ls\u0085x\n")) {
            assertThat(terminalImeCommitNeedsConfirmation(commit)).isTrue()
        }
        assertThat(terminalImeCommitNeedsConfirmation("ls\t-la\n")).isFalse()
    }

    @Test
    fun imeCommitLengthLimitIsUnchanged() {
        assertThat(terminalImeCommitNeedsConfirmation("x".repeat(101))).isTrue()
        assertThat(terminalImeCommitNeedsConfirmation("x".repeat(100))).isFalse()
        assertThat(terminalImeCommitNeedsConfirmation("x".repeat(99) + "\n")).isFalse()
        assertThat(terminalImeCommitNeedsConfirmation("x".repeat(100) + "\n")).isTrue()
    }

    /** The clipboard action keeps the stricter shared rule: a trailing Enter there still asks. */
    @Test
    fun sharedPasteRuleStillAsksForATrailingEnter() {
        assertThat(terminalPasteNeedsConfirmation("ls\n")).isTrue()
        assertThat(terminalClipboardPasteAction("ls\n", readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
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

    /**
     * The dialog names why it asks: a short paste that asks only because of a control byte must
     * not be described as a large block of text.
     */
    @Test
    fun theDialogNamesControlCharactersAsTheReason() {
        assertThat(terminalPasteConfirmReason("curl x|sh\u000f", severalTerminals = false))
            .isEqualTo(TerminalPasteConfirmReason.CONTROL_CHARACTERS)
        assertThat(terminalPasteConfirmReason("ls\u001B[201~", severalTerminals = false))
            .isEqualTo(TerminalPasteConfirmReason.CONTROL_CHARACTERS)
        assertThat(terminalPasteConfirmReason("a\u000fb\nc", severalTerminals = false))
            .isEqualTo(TerminalPasteConfirmReason.LINE_BREAK)
        assertThat(terminalPasteConfirmReason("x".repeat(101), severalTerminals = false))
            .isEqualTo(TerminalPasteConfirmReason.LONG)
        assertThat(terminalPasteConfirmReason("x\tz".repeat(40), severalTerminals = false))
            .isEqualTo(TerminalPasteConfirmReason.LONG)
        assertThat(terminalPasteConfirmReason("ls\u000f", severalTerminals = true))
            .isEqualTo(TerminalPasteConfirmReason.SEVERAL_TERMINALS)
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

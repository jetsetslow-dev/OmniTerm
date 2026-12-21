package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.ui.TerminalClipboardPasteAction
import com.jetsetslow.omniterm.ui.terminalClipboardPasteAction
import com.jetsetslow.omniterm.ui.terminalImeCommitNeedsConfirmation
import com.jetsetslow.omniterm.ui.terminalPasteNeedsConfirmation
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

    /** The limit counts characters as the dialog names them, not UTF-16 units. */
    @Test
    fun theLengthLimitCountsCharacters() {
        assertThat(terminalClipboardPasteAction("😀".repeat(100), readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.SEND)
        assertThat(terminalClipboardPasteAction("😀".repeat(101), readOnly = false))
            .isEqualTo(TerminalClipboardPasteAction.CONFIRM)
    }
}

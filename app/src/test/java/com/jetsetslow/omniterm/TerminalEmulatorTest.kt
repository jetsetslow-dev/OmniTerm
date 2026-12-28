package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.term.MouseButtonSequences
import com.jetsetslow.omniterm.data.term.MouseWheelSequences
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Deterministic unit tests for the pure-Kotlin ANSI emulator. No Android/network deps. */
class TerminalEmulatorTest {
    @Test(timeout = 15_000)
    fun largeMostlyAsciiHistoryReplaysWithinAUsefulBound() {
        val emulator = TerminalEmulator(100, 30, scrollbackLimit = 5_000)
        val payload = buildString(500_000) {
            var line = 0
            while (length < 500_000) {
                append("row=")
                append(line++)
                append(" abcdefghijklmnopqrstuvwxyz 0123456789 café-東京-🙂\r\n")
            }
        }.toByteArray()

        emulator.feed(payload)

        assertTrue(emulator.scrollbackRowCount() > 1_000)
        assertTrue(emulator.rowCount() <= 5_030)
    }


    private val esc = "\u001B"

    private fun TerminalEmulator.feedStr(s: String) = feed(s.toByteArray(Charsets.UTF_8))

    private fun rowText(e: TerminalEmulator, row: Int): String =
        e.snapshot().rows[row].spans.joinToString("") { it.text }

    private fun snapshotTexts(e: TerminalEmulator): List<String> =
        e.snapshot().rows.map { it.spans.joinToString("") { span -> span.text }.trimEnd() }

    /** fish stalls 10 seconds at every login when its device attributes query goes unanswered. */
    @Test
    fun answersDeviceQueriesOnceEach() {
        val e = TerminalEmulator(80, 24)
        assertEquals(null, e.takeReplies())
        e.feedStr("${esc}[c${esc}[0c")
        assertEquals("${esc}[?1;2c${esc}[?1;2c", e.takeReplies()?.decodeToString())
        assertEquals(null, e.takeReplies())
        e.feedStr("ab\r\nxyz${esc}[6n${esc}[5n")
        assertEquals("${esc}[2;4R${esc}[0n", e.takeReplies()?.decodeToString())
        // Secondary attributes, private status reports and SGR are not questions this terminal answers.
        e.feedStr("${esc}[>c${esc}[?6n${esc}[?15n${esc}[1m")
        assertEquals(null, e.takeReplies())
        assertEquals("xyz", rowText(e, 1).trimEnd())
    }

    /**
     * The default-colour sentinels carry alpha 0x00, which no SGR path emits (palette and
     * truecolour are always 0xFF), so explicit ANSI black / an RGB-identical truecolour stay
     * distinct from "default" (SGR 49/39, reset) instead of colliding with it.
     */
    @Test
    fun explicitBlackBackgroundAndTruecolourForegroundAreNotTheDefaults() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("${esc}[40mX${esc}[49mY${esc}[0mZ")
        val spans = e.snapshot().rows[0].spans
        val x = spans.first { it.text.contains("X") }
        val yz = spans.first { it.text.contains("Y") }
        assertEquals(TerminalEmulator.PALETTE_256[0], x.bg)
        assertTrue("explicit SGR 40 black must differ from the DEFAULT_BG sentinel",
            x.bg != TerminalEmulator.DEFAULT_BG)
        assertEquals(TerminalEmulator.DEFAULT_BG, yz.bg) // SGR 49, and reset keeps it
        assertEquals(TerminalEmulator.DEFAULT_FG, yz.fg)
        // Truecolour with the default fg's exact RGB (C8 D4 E8) is still not the default.
        e.feedStr("\r${esc}[38;2;200;212;232mW")
        val w = e.snapshot().rows[0].spans.first { it.text.contains("W") }
        assertEquals(0xFFC8D4E8.toInt(), w.fg)
        assertTrue(w.fg != TerminalEmulator.DEFAULT_FG)
        assertEquals(TerminalEmulator.DEFAULT_BG, w.bg)
    }

    /** OSC 10/11 queries are answered only through the responder, in xterm's reply format. */
    @Test
    fun answersOscColourQueriesThroughTheResponder() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        // No responder: unanswered, as before.
        e.feedStr("${esc}]11;?$bel")
        assertEquals(null, e.takeReplies())
        e.colorQueryResponder = { background -> if (background) 0xFF112233.toInt() else 0xFF445566.toInt() }
        e.feedStr("${esc}]11;?$bel")
        assertEquals("${esc}]11;rgb:11/22/33$bel", e.takeReplies()?.decodeToString())
        // The no-semicolon query form, ST-terminated, split across feed chunks.
        e.feedStr("${esc}]10")
        assertEquals(null, e.takeReplies())
        e.feedStr("?${esc}\\")
        assertEquals("${esc}]10;rgb:44/55/66$bel", e.takeReplies()?.decodeToString())
        // Set operations, other OSC codes and malformed queries stay unanswered and unprinted.
        e.feedStr("${esc}]11;rgb:ff/00/00$bel${esc}]2;title$bel${esc}]11;?junk$bel${esc}]52;c;AAAA$bel")
        assertEquals(null, e.takeReplies())
        assertEquals("", rowText(e, 0))
        e.colorQueryResponder = null
        e.feedStr("${esc}]10;?$bel")
        assertEquals(null, e.takeReplies())
    }

    private fun b64(text: String): String =
        java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    /**
     * OSC 52 sets (any selection, BEL- or ST-terminated, split across chunks) hand the decoded
     * text to the responder and never produce a reply. These feeds are plain byte streams:
     * the emulator dispatch is transport-agnostic, so a tmux pane and a plain SSH shell feed
     * it identically.
     */
    @Test
    fun osc52MalformedUtf8UsesReplacement() {
        val e = TerminalEmulator(cols = 20, rows = 2)
        val seen = mutableListOf<String>()
        e.clipboardSetResponder = { seen += it }
        // 0x80 and 0xFF are not valid UTF-8.
        val payload = java.util.Base64.getEncoder().encodeToString(byteArrayOf('A'.code.toByte(), 0x80.toByte(), 0xFF.toByte(), 'B'.code.toByte()))
        e.feedStr("\u001b]52;c;$payload\u0007")
        assertEquals(listOf("A\uFFFD\uFFFDB"), seen)
    }

    @Test
    fun osc52SetInvokesResponderOnBelAndSt() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        val received = mutableListOf<String>()
        // No responder: the set is dropped silently, nothing printed, no reply.
        e.feedStr("${esc}]52;c;${b64("dropped")}$bel")
        assertEquals(null, e.takeReplies())
        e.clipboardSetResponder = { received.add(it) }
        e.feedStr("${esc}]52;c;${b64("bel-text")}$bel")
        e.feedStr("${esc}]52;p;${b64("héllo 🙂")}${esc}\\")
        val splitEncoded = b64("split-text")
        e.feedStr("${esc}]52;s;${splitEncoded.substring(0, 4)}")
        e.feedStr("${splitEncoded.substring(4)}${esc}\\")
        assertEquals(listOf("bel-text", "héllo 🙂", "split-text"), received)
        assertEquals(null, e.takeReplies())
        assertEquals("", rowText(e, 0))
    }

    /** Accepted selections: c/p/s/q, 0..7, empty (three-part), and the two-part form. */
    @Test
    fun osc52SelectionVariantsInvokeResponder() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        val cases = listOf(
            "52;c;${b64("one")}",
            "52;p;${b64("two")}",
            "52;s;${b64("three")}",
            "52;q;${b64("four")}",
            "52;0;${b64("five")}",
            "52;7;${b64("six")}",
            "52;;${b64("seven")}",
            "52;${b64("eight")}",
        )
        cases.forEach { e.feedStr("${esc}]$it$bel") }
        assertEquals(
            listOf("one", "two", "three", "four", "five", "six", "seven", "eight"),
            received,
        )
        assertEquals(null, e.takeReplies())
    }

    /** Queries, empty sets, invalid base64 and unaccepted selections never invoke or reply. */
    @Test
    fun osc52QueryEmptyAndInvalidNeverInvoke() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        val valid = b64("hello")
        val payloads = listOf(
            "52;c;?", "52;p;?", "52;0;?", "52;;?", "52;?", // queries: never answered
            "52;c;", "52;;", "52;", // empty sets: never clear the phone clipboard
            "52;c;!!!not-base64!!!", "52;c;A", // invalid base64
            "52;x;$valid", "52;8;$valid", "52;cc;$valid", // unaccepted selections
        )
        payloads.forEach { e.feedStr("${esc}]$it$bel") }
        assertEquals(emptyList<String>(), received)
        assertEquals(null, e.takeReplies())
        assertEquals("", rowText(e, 0))
    }

    /** Base64 wrapped with spaces/newlines (as line-wrapping senders emit) still decodes. */
    @Test
    fun osc52WhitespaceWrappedDataIsTolerated() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        val wrapped = b64("line-wrapped payload").chunked(4).joinToString("\n ")
        e.feedStr("${esc}]52;c;$wrapped$bel")
        assertEquals(listOf("line-wrapped payload"), received)
    }

    /** CAN/SUB cancel the OSC string with no dispatch, exactly as for colour queries. */
    @Test
    fun osc52CancelledByCanAndSubNeverInvokes() {
        val e = TerminalEmulator(80, 24)
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        e.feedStr("${esc}]52;c;${b64("cancelled")}\u0018")
        e.feedStr("${esc}]52;c;${b64("subbed")}\u001Aafter")
        assertEquals(emptyList<String>(), received)
        assertEquals("after", rowText(e, 0))
    }

    /**
     * An OSC 52 payload past the 1024-char control-sequence cap still works, a non-52 OSC
     * past it stays malformed and unanswered, and a colour query still answers afterwards.
     */
    @Test
    fun osc52PayloadBeyond1024WorksOtherOscStaysMalformed() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        e.colorQueryResponder = { 0xFF112233.toInt() }
        val bigText = "a".repeat(2048)
        e.feedStr("${esc}]52;c;${b64(bigText)}$bel")
        assertEquals(listOf(bigText), received)
        // Non-52 OSC well past 1024 chars: malformed, unanswered, unprinted.
        e.feedStr("${esc}]11;?" + "x".repeat(2000) + bel)
        assertEquals(null, e.takeReplies())
        // ...and the colour query still answers after the oversized OSC 52.
        e.feedStr("${esc}]11;?$bel")
        assertEquals("${esc}]11;rgb:11/22/33$bel", e.takeReplies()?.decodeToString())
        assertEquals("", rowText(e, 0))
    }

    /**
     * The remote-initiated cap is exactly 256,000 decoded bytes: at the cap the responder
     * fires, one byte over it the whole set is ignored, never truncated-invoked. (A user's
     * own copies keep the separate 900,000-byte Binder cap in the UI layer.)
     */
    @Test
    fun osc52DecodedCapBoundaryIs256000Bytes() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        val atCap = "a".repeat(256_000)
        e.feedStr("${esc}]52;c;${b64(atCap)}$bel")
        assertEquals(listOf(atCap), received)
        received.clear()
        e.feedStr("${esc}]52;c;${b64("a".repeat(256_001))}$bel")
        assertEquals(emptyList<String>(), received)
        assertEquals(null, e.takeReplies())
    }

    /** More than 341,336 encoded chars (256,000 bytes in base64) is ignored whole. */
    @Test
    fun osc52OversizedDecodedPayloadNeverInvokes() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        // Two-part form; 341,338 encoded chars exceeds the 341,336 cap for 256,000 bytes.
        e.feedStr("${esc}]52;" + "A".repeat(341_338) + bel + "ok")
        assertEquals(emptyList<String>(), received)
        assertEquals(null, e.takeReplies())
        assertEquals("ok", rowText(e, 0))
    }

    /** An unterminated oversized OSC 52 stream is discarded boundedly; the parser recovers. */
    @Test
    fun osc52UnterminatedOversizedStreamIsDiscardedAndParserRecovers() {
        val e = TerminalEmulator(80, 24)
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        e.feedStr("${esc}]52;c;" + "A".repeat(400_000))
        e.feedStr("\u0018alive") // CAN ends the runaway sequence with no dispatch
        assertEquals(emptyList<String>(), received)
        assertEquals("alive", rowText(e, 0))
    }

    /** A throwing responder is swallowed: later text (and later sets) still process. */
    @Test
    fun osc52ResponderThrowingDoesNotBreakParser() {
        val e = TerminalEmulator(80, 24)
        val bel = "\u0007"
        e.clipboardSetResponder = { throw RuntimeException("clipboard boom") }
        e.feedStr("${esc}]52;c;${b64("hello")}${bel}after")
        assertEquals("after", rowText(e, 0))
        assertEquals(null, e.takeReplies())
        val received = mutableListOf<String>()
        e.clipboardSetResponder = { received.add(it) }
        e.feedStr("${esc}]52;c;${b64("again")}$bel")
        assertEquals(listOf("again"), received)
    }

    /**
     * The OSC 52 responder installed from TerminalSessionManager is process-scoped: it
     * needs no composition, activity or screen scope to land a write (this plain JVM test
     * has none of those). Disabled, the factory is null and the emulator drops the set
     * synchronously with no write at all.
     */
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun osc52ResponderIsProcessScopedAndGateable() {
        // The responder launches its write on Dispatchers.Main (Toast needs a Looper
        // thread); a plain JVM test has no Main, so lend it a single thread for this test.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val written = CopyOnWriteArrayList<String>()
        val landed = CountDownLatch(1)
        val previous = TerminalSessionManager.hostClipboardWriter
        TerminalSessionManager.hostClipboardWriter = { text ->
            written.add(text)
            landed.countDown()
            true
        }
        try {
            val e = TerminalEmulator(80, 24)
            val bel = "\u0007"
            e.clipboardSetResponder = TerminalSessionManager.osc52Responder(enabled = false)
            assertNull(e.clipboardSetResponder)
            e.feedStr("${esc}]52;c;${b64("blocked")}$bel")
            assertEquals(emptyList<String>(), written.toList())
            e.clipboardSetResponder = TerminalSessionManager.osc52Responder(enabled = true)
            e.feedStr("${esc}]52;c;${b64("from-background-session")}$bel")
            assertTrue(
                "the process-scoped writer landed the set with no composition alive",
                landed.await(5, TimeUnit.SECONDS),
            )
            assertEquals(listOf("from-background-session"), written.toList())
        } finally {
            TerminalSessionManager.hostClipboardWriter = previous
            Dispatchers.resetMain()
            main.close()
        }
    }

    @Test
    fun unreadRepliesStayBounded() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("${esc}[c".repeat(10_000))
        assertTrue(e.takeReplies()!!.size <= 1024)
        e.feedStr("${esc}[c${esc}c${esc}[c")
        assertEquals("${esc}[?1;2c", e.takeReplies()?.decodeToString())
    }

    @Test
    fun plainTextAndCursorAdvance() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("hello")
        assertEquals("hello", rowText(e, 0))
        assertEquals(5, e.snapshot().cursorCol)
        assertEquals(0, e.snapshot().cursorRow)
    }

    @Test
    fun carriageReturnOverwrites() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("abc\rX")
        assertEquals("Xbc", rowText(e, 0))
    }

    @Test
    fun lineFeedMovesDown() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("one\r\ntwo")
        assertEquals("one", rowText(e, 0))
        assertEquals("two", rowText(e, 1))
        assertEquals(1, e.snapshot().cursorRow)
    }

    @Test
    fun cursorPositionCsi() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("$esc[2;3HX") // row 2, col 3 (1-based) → screen[1][2]
        assertEquals("  X", rowText(e, 1))
        assertEquals(1, e.snapshot().cursorRow)
        assertEquals(3, e.snapshot().cursorCol)
    }

    @Test
    fun eraseLine() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("abcdef")
        e.feedStr("\r$esc[2K") // CR then erase whole line
        assertEquals("", rowText(e, 0))
    }

    @Test
    fun sgrColorProducesDistinctSpan() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("$esc[31mRED$esc[0mX")
        val spans = e.snapshot().rows[0].spans
        val red = spans.first { it.text.startsWith("RED") }
        assertEquals(TerminalEmulator.PALETTE_256[1], red.fg) // ANSI red
        assertTrue(spans.any { it.text.contains("X") && it.fg == TerminalEmulator.DEFAULT_FG })
    }

    @Test
    fun backspaceMovesCursorLeft() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("ab\bX") // a,b then BS over b, write X
        assertEquals("aX", rowText(e, 0))
    }

    @Test
    fun lineWrapAtRightEdge() {
        val e = TerminalEmulator(3, 4)
        e.feedStr("abcd") // 3 cols → "abc" then wrap "d"
        assertEquals("abc", rowText(e, 0))
        assertEquals("d", rowText(e, 1))
    }

    @Test
    fun scrollbackGrowsOnOverflow() {
        val e = TerminalEmulator(10, 2)
        e.feedStr("L0\r\nL1\r\nL2") // third line forces scroll; "L0" goes to scrollback
        val rows = e.snapshot().rows
        assertEquals(3, rows.size) // 1 scrollback + 2 screen
        assertEquals("L0", rows[0].spans.joinToString("") { it.text })
        assertEquals("L2", rows[2].spans.joinToString("") { it.text })
    }

    @Test
    fun snapshotRangeReturnsAbsoluteViewportRows() {
        val e = TerminalEmulator(10, 2)
        e.feedStr("L0\r\nL1\r\nL2\r\nL3")
        val snap = e.snapshotRange(firstRow = 1, count = 2)
        assertEquals(1, snap.firstRow)
        assertEquals(4, snap.totalRows)
        assertEquals(2, snap.rows.size)
        assertEquals("L1", snap.rows[0].spans.joinToString("") { it.text })
        assertEquals("L2", snap.rows[1].spans.joinToString("") { it.text })
    }

    @Test
    fun scrollbackLimitTrimsOldRows() {
        val e = TerminalEmulator(10, 2, scrollbackLimit = 2)
        e.feedStr("L0\r\nL1\r\nL2\r\nL3\r\nL4")
        val rows = e.snapshot().rows
        assertEquals(4, rows.size) // 2 scrollback + 2 visible rows
        assertEquals("L1", rows[0].spans.joinToString("") { it.text })
        assertEquals("L4", rows[3].spans.joinToString("") { it.text })
    }

    @Test
    fun trimmedRowCountTracksOnlyLinearHeadEvictions() {
        val e = TerminalEmulator(10, 2, scrollbackLimit = 2)
        assertEquals(0L, e.trimmedRowCount)
        // 5 lines through a 2-row screen with a 2-row cap: 1 head row evicted while streaming.
        e.feedStr("L0\r\nL1\r\nL2\r\nL3\r\nL4")
        assertEquals(1L, e.trimmedRowCount)
        // Shrinking the user limit drops head rows in the same coordinate space: counted.
        e.setScrollbackLimit(1)
        assertEquals(2L, e.trimmedRowCount)
        // Reflow rebuilds coordinates and re-anchors separately: not counted.
        e.resize(8, 2)
        val afterResize = e.trimmedRowCount
        assertEquals(2L, afterResize)
        // History adoption reports its own row delta to the viewport: not counted.
        val scratch = TerminalEmulator(8, 2, scrollbackLimit = 1)
        scratch.feedStr("H0\r\nH1\r\nH2\r\nH3")
        e.adoptScrollbackFrom(scratch)
        assertEquals(afterResize, e.trimmedRowCount)
    }

    @Test
    fun changingScrollbackLimitTrimsExistingRows() {
        val e = TerminalEmulator(10, 2, scrollbackLimit = 10)
        e.feedStr("L0\r\nL1\r\nL2\r\nL3\r\nL4")

        e.setScrollbackLimit(1)

        val rows = e.snapshot().rows
        assertEquals(3, rows.size) // 1 scrollback + 2 visible rows
        assertEquals("L2", rows[0].spans.joinToString("") { it.text })
        assertEquals("L4", rows[2].spans.joinToString("") { it.text })
    }

    @Test
    fun alternateScreenDoesNotCaptureScrollbackByDefault() {
        val e = TerminalEmulator(10, 2)
        e.feedStr("${esc}[?1049h")
        e.feedStr("A\r\nB\r\nC")

        assertEquals(2, e.snapshot().rows.size)
    }

    @Test
    fun alternateScreenCanCaptureScrollbackForTmuxSessions() {
        val e = TerminalEmulator(10, 2)
        e.setCaptureAlternateScreenScrollback(true)
        e.feedStr("${esc}[?1049h")
        e.feedStr("A\r\nB\r\nC")

        val rows = e.snapshot().rows
        assertEquals(3, rows.size)
        assertEquals("A", rows[0].spans.joinToString("") { it.text })
        assertEquals("C", rows[2].spans.joinToString("") { it.text })
    }

    @Test
    fun alternateScreenResizePreservesNormalScreenAndCursor() {
        val e = TerminalEmulator(12, 4)
        e.feedStr("shell-line\r\nprompt> ")
        e.feedStr("${esc}[?1049h")
        e.feedStr("TUI${esc}[s${esc}[4;10H")

        e.resize(20, 6)
        e.feedStr("${esc}[?1049l")
        e.feedStr("x")

        val text = e.snapshot().rows.joinToString("\n") { row ->
            row.spans.joinToString("") { it.text }.trimEnd()
        }
        assertTrue(text.contains("shell-line"))
        assertTrue(text.contains("prompt> x"))
        assertFalse(text.contains("TUI"))
    }

    @Test
    fun alternateScreenShrinkReflowsHiddenNormalScreenWithoutTruncation() {
        val e = TerminalEmulator(12, 4)
        e.feedStr("ABCDEFGHIJKL")
        e.feedStr("${esc}[?1049h")
        e.feedStr("TUI")

        e.resize(6, 4)
        e.feedStr("${esc}[?1049l")

        assertEquals("ABCDEF", rowText(e, 0))
        assertEquals("GHIJKL", rowText(e, 1))
        assertFalse(e.snapshot().rows.any { row -> row.spans.any { it.text.contains("TUI") } })
    }

    @Test
    fun heightShrinkKeepsHighCursorLineVisible() {
        val e = TerminalEmulator(10, 4)
        e.feedStr("prompt> ")

        e.resize(10, 2)

        val snapshot = e.snapshot()
        assertEquals("prompt>", snapshot.rows[0].spans.joinToString("") { it.text })
        assertEquals(0, snapshot.cursorRow)
        assertEquals(8, snapshot.cursorCol)
    }

    @Test
    fun alternateScreenHeightShrinkKeepsHiddenNormalCursorLineVisible() {
        val e = TerminalEmulator(10, 4)
        e.feedStr("prompt> ")
        e.feedStr("${esc}[?1049h")
        e.feedStr("TUI")

        e.resize(10, 2)
        e.feedStr("${esc}[?1049l")

        val snapshot = e.snapshot()
        assertEquals("prompt>", snapshot.rows[0].spans.joinToString("") { it.text })
        assertEquals(0, snapshot.cursorRow)
        assertEquals(8, snapshot.cursorCol)
    }

    @Test
    fun heightShrinkDropsBlankRowsBelowCursorAndGrowRestoresShortContent() {
        val e = TerminalEmulator(10, 40)
        e.feedStr((0..9).joinToString("\r\n") { "L$it" })
        val before = snapshotTexts(e)

        e.resize(10, 20)

        assertEquals(0, e.scrollbackRowCount())
        assertEquals((0..9).map { "L$it" } + List(10) { "" }, snapshotTexts(e))
        assertEquals(9, e.snapshot().cursorRow)
        assertEquals(2, e.snapshot().cursorCol)

        e.resize(10, 40)

        assertEquals(0, e.scrollbackRowCount())
        assertEquals(before, snapshotTexts(e))
        assertEquals(9, e.snapshot().cursorRow)
    }

    @Test
    fun heightShrinkMovesTopRowsOnlyAfterBlankTailBelowCursor() {
        val e = TerminalEmulator(10, 40)
        e.feedStr((0..29).joinToString("\r\n") { "L$it" })
        e.feedStr("${esc}[21;1H") // cursor on L20; L21..L29 below it, blank rows after them

        e.resize(10, 20)

        assertEquals(10, e.scrollbackRowCount())
        assertEquals((0..29).map { "L$it" }, snapshotTexts(e))
        assertEquals(20, e.snapshot().cursorRow)
    }

    @Test
    fun heightShrinkKeepsCursorRowWhenNonBlankBelowDoesNotFit() {
        val e = TerminalEmulator(10, 40)
        e.feedStr((0..39).joinToString("\r\n") { "L$it" })
        e.feedStr("${esc}[H")

        e.resize(10, 20)

        assertEquals(0, e.scrollbackRowCount())
        assertEquals((0..19).map { "L$it" }, snapshotTexts(e))
        assertEquals(0, e.snapshot().cursorRow)
    }

    @Test
    fun heightShrinkGrowRoundTripFullScreen() {
        val e = TerminalEmulator(10, 40)
        e.feedStr((0..39).joinToString("\r\n") { "L$it" })
        val before = snapshotTexts(e)

        e.resize(10, 20)
        assertEquals(20, e.scrollbackRowCount())
        assertEquals(before, snapshotTexts(e))
        assertEquals(39, e.snapshot().cursorRow)

        e.resize(10, 40)
        assertEquals(0, e.scrollbackRowCount())
        assertEquals(before, snapshotTexts(e))
        assertEquals(39, e.snapshot().cursorRow)
    }

    @Test
    fun resizeAfterClearNeverPullsScrollbackBack() {
        val e = TerminalEmulator(10, 10)
        e.feedStr((0..19).joinToString("\r\n") { "L$it" })
        e.feedStr("${esc}[2J${esc}[H")
        val before = snapshotTexts(e)
        assertEquals(10, e.scrollbackRowCount())

        e.resize(10, 20)
        assertEquals(10, e.scrollbackRowCount())
        assertEquals(before + List(10) { "" }, snapshotTexts(e))
        assertEquals(10, e.snapshot().cursorRow)

        e.resize(10, 5)
        assertEquals(10, e.scrollbackRowCount())
        assertEquals(List(5) { "" }, snapshotTexts(e).drop(10))
        assertEquals(10, e.snapshot().cursorRow)

        e.resize(10, 10)
        assertEquals(10, e.scrollbackRowCount())
        assertEquals(before, snapshotTexts(e))
        assertEquals(10, e.snapshot().cursorRow)
    }

    @Test
    fun heightShrinkGrowRoundTripLongScrollbackShortScreen() {
        val e = TerminalEmulator(10, 10)
        e.feedStr((0..29).joinToString("\r\n") { "L$it" })
        e.feedStr("${esc}[3;10H${esc}[J") // cursor on L22, blank rows below it
        val before = snapshotTexts(e)
        val beforeCursor = e.snapshot().cursorRow to e.snapshot().cursorCol
        assertEquals(20, e.scrollbackRowCount())

        e.resize(10, 5)
        assertEquals(20, e.scrollbackRowCount())
        assertEquals(listOf("L20", "L21", "L22", "", ""), snapshotTexts(e).drop(20))
        assertEquals(beforeCursor.first, e.snapshot().cursorRow)

        e.resize(10, 10)
        assertEquals(20, e.scrollbackRowCount())
        assertEquals(before, snapshotTexts(e))
        assertEquals(beforeCursor, e.snapshot().cursorRow to e.snapshot().cursorCol)
    }

    @Test
    fun widthShrinkUsesMappedOldScreenFirstRowAfterRewrap() {
        val e = TerminalEmulator(6, 4)
        e.feedStr("ABCDEFGHIJKL")
        e.feedStr("\r\nBBBB")
        e.feedStr("\r\n\r\n") // GHIJKL/BBBB first on screen; ABCDEF in scrollback
        e.feedStr("${esc}[2;1H")

        e.resize(3, 4)

        assertEquals(2, e.scrollbackRowCount())
        assertEquals(listOf("ABC", "DEF", "GHI", "JKL", "BBB", "B"), snapshotTexts(e))
        assertEquals(4, e.snapshot().cursorRow)
        assertEquals(0, e.snapshot().cursorCol)
    }

    @Test
    fun widenWithBlankBelowCursorDoesNotPullScrollback() {
        val e = TerminalEmulator(6, 4)
        e.feedStr("AAAAAAAAAAAA\r\nBBBBBBBBBBBB\r\n\r\n")
        e.feedStr("${esc}[3;1HDD") // cursor on DD; a blank row below it
        assertEquals(2, e.scrollbackRowCount())

        e.resize(12, 4)

        assertEquals(1, e.scrollbackRowCount())
        assertEquals(listOf("AAAAAAAAAAAA", "BBBBBBBBBBBB", "DD", "", ""), snapshotTexts(e))
        assertEquals(2, e.snapshot().cursorRow)
    }

    @Test
    fun growWithColouredRowBelowCursorPullsScrollbackBack() {
        val e = TerminalEmulator(10, 4)
        e.feedStr("old0\r\nold1\r\nprompt\r\ntail\r\nmore")
        e.feedStr("${esc}[3;1H${esc}[41m          ${esc}[0m${esc}[2;1H")
        assertEquals(1, e.scrollbackRowCount())

        e.resize(10, 5)

        assertEquals(0, e.scrollbackRowCount())
        assertEquals(listOf("old0", "old1", "prompt"), snapshotTexts(e).take(3))
        assertEquals("more", snapshotTexts(e)[4])
        assertTrue(e.snapshot().rows[3].spans.any { it.bg != TerminalEmulator.DEFAULT_BG })
        assertEquals(2, e.snapshot().cursorRow)
    }

    @Test
    fun alternateScreenHeightShrinkDropsBlankRowsBelowHiddenCursor() {
        val e = TerminalEmulator(10, 40)
        e.feedStr((0..9).joinToString("\r\n") { "L$it" })
        e.feedStr("${esc}[?1049hTUI")

        e.resize(10, 20)
        e.feedStr("${esc}[?1049l")

        assertEquals(0, e.scrollbackRowCount())
        assertEquals((0..9).map { "L$it" } + List(10) { "" }, snapshotTexts(e))
        assertEquals(9, e.snapshot().cursorRow)
    }

    @Test
    fun seededRandomResizesPreserveNonBlankRowsAndCursorCharacter() {
        fun logicalLinesOf(e: TerminalEmulator): List<String> {
            // Spaces are dropped: snapshot trims trailing blanks per row, so spaces at a rewrap
            // boundary are not observable here (the height-only branch below checks exact text).
            val out = mutableListOf<String>()
            var current = ""
            val snap = e.snapshot()
            for (i in snap.rows.indices) {
                current += snap.rows[i].spans.joinToString("") { it.text }
                if (!e.rowSoftWrap(i)) {
                    out.add(current.filterNot { it == ' ' })
                    current = ""
                }
            }
            if (current.isNotEmpty()) out.add(current.filterNot { it == ' ' })
            while (out.isNotEmpty() && out.last().isEmpty()) out.removeAt(out.lastIndex)
            return out
        }

        for (seed in 0 until 300) {
            val random = kotlin.random.Random(1000L + seed)
            var cols = listOf(8, 10, 12)[random.nextInt(3)]
            var rows = listOf(6, 8, 10)[random.nextInt(3)]
            val e = TerminalEmulator(cols, rows, scrollbackLimit = 10_000)

            repeat(60) {
                when (random.nextInt(10)) {
                    0, 1, 2 -> e.feedStr(buildString {
                        repeat(1 + random.nextInt(4)) { append("abcXYZ019"[random.nextInt(9)]) }
                    })
                    3 -> e.feedStr("\r\n")
                    4 -> e.feedStr("${esc}[2J${esc}[H")
                    5 -> e.feedStr(
                        listOf(
                            "${esc}[A", "${esc}[B", "${esc}[C", "${esc}[D", "${esc}[H",
                            "${esc}[${1 + random.nextInt(rows)};${1 + random.nextInt(cols)}H",
                        )[random.nextInt(6)],
                    )
                    6 -> e.feedStr(if (random.nextBoolean()) "\b" else "\r")
                    7 -> {
                        val before = e.snapshot()
                        val beforeTexts = before.rows.map {
                            it.spans.joinToString("") { span -> span.text }.trimEnd()
                        }
                        val cursorRow = before.cursorRow
                        val cursorCol = before.cursorCol
                        val cursorText = beforeTexts[cursorRow].padEnd(cols)
                        val cursorAtChunkStart = cursorCol == 0 && cursorRow > 0 && e.rowSoftWrap(cursorRow - 1)
                        val newRows = 1 + random.nextInt(12)

                        e.resize(cols, newRows)
                        rows = newRows

                        val after = e.snapshot()
                        assertEquals(cols, after.cols)
                        assertTrue(after.cursorRow in e.scrollbackRowCount() until after.totalRows)
                        assertTrue(after.cursorCol in 0 until cols)
                        val afterCursorText = after.rows[after.cursorRow]
                            .spans.joinToString("") { it.text }.trimEnd().padEnd(cols)
                        if (cursorAtChunkStart) {
                            // A cursor at a chunk start may be rebuilt as the previous chunk's
                            // last column with wrap pending: same logical offset, either column.
                            assertTrue(
                                "seed=$seed it=$it cols=$cols newRows=$newRows before=$cursorRow,$cursorCol after=${after.cursorRow},${after.cursorCol}",
                                after.cursorCol == 0 || after.cursorCol == cols - 1,
                            )
                        } else {
                            assertEquals(cursorCol, after.cursorCol)
                            assertEquals(cursorText.take(cursorCol), afterCursorText.take(cursorCol))
                            assertEquals(cursorText[cursorCol], afterCursorText[cursorCol])
                        }
                        val beforeIndexed = beforeTexts.withIndex().filter { it.value.isNotEmpty() }
                        val lastNonBlank = beforeIndexed.lastOrNull()?.index ?: -1
                        val keepThrough = if (lastNonBlank - cursorRow < newRows) {
                            Int.MAX_VALUE
                        } else {
                            cursorRow + newRows - 1
                        }
                        assertEquals(
                            beforeIndexed.filter { it.index <= keepThrough }.map { it.value },
                            after.rows.map {
                                it.spans.joinToString("") { span -> span.text }.trimEnd()
                            }.filter { it.isNotEmpty() },
                        )
                    }
                    8 -> {
                        e.feedStr("${esc}[999;999H")
                        val before = logicalLinesOf(e)
                        val newCols = 5 + random.nextInt(12)
                        val newRows = 1 + random.nextInt(12)

                        e.resize(newCols, newRows)
                        cols = newCols
                        rows = newRows

                        val after = e.snapshot()
                        assertEquals(cols, after.cols)
                        assertTrue(after.cursorRow in e.scrollbackRowCount() until after.totalRows)
                        assertTrue(after.rows.all {
                            it.spans.joinToString("") { span -> span.text }.length <= cols
                        })
                        assertEquals(before, logicalLinesOf(e))
                    }
                    else -> e.feedStr("x\r\n")
                }
                val snap = e.snapshot()
                assertTrue(snap.cursorRow in e.scrollbackRowCount() until snap.totalRows)
                assertTrue(snap.cursorCol in 0 until snap.cols)
                assertTrue(snap.rows.all {
                    it.spans.joinToString("") { span -> span.text }.length <= snap.cols
                })
            }
        }
    }

    @Test
    fun tracksBracketedPasteMode() {
        val e = TerminalEmulator(20, 4)
        assertFalse(e.bracketedPasteMode)
        e.feedStr("${esc}[?2004h")
        assertTrue(e.bracketedPasteMode)
        e.feedStr("${esc}[?2004l")
        assertFalse(e.bracketedPasteMode)
    }

    @Test
    fun unsupportedControlStringsAreDiscardedUntilStringTerminator() {
        val e = TerminalEmulator(40, 4)
        e.feedStr("before${esc}PqSIXEL-GARBAGE${esc}\\after")
        assertEquals("beforeafter", rowText(e, 0))
    }

    @Test
    fun clearScrollbackKeepsVisibleScreen() {
        val e = TerminalEmulator(10, 2)
        e.feedStr("L0\r\nL1\r\nL2")
        assertEquals(3, e.snapshot().rows.size)
        e.clearScrollback()
        val rows = e.snapshot().rows
        assertEquals(2, rows.size)
        assertEquals("L1", rows[0].spans.joinToString("") { it.text })
        assertEquals("L2", rows[1].spans.joinToString("") { it.text })
    }

    @Test
    fun adoptScrollbackReplacesHistoryButKeepsScreen() {
        // tmux re-sync: the live emulator's gappy locally-captured scrollback is swapped for the
        // pane's real history (parsed through a scratch emulator); the visible screen is untouched.
        val live = TerminalEmulator(10, 2, scrollbackLimit = 100)
        live.feedStr("junk\r\nS0\r\nS1") // "junk" lands in scrollback; S0/S1 on screen
        val scratch = TerminalEmulator(10, 2, scrollbackLimit = 100)
        scratch.feedStr("H0\r\nH1\r\nH2")
        scratch.feedStr("\r\n\r\n") // screen-height of LFs pushes everything into scrollback
        assertEquals(3, scratch.scrollbackRowCount())

        live.adoptScrollbackFrom(scratch)

        val rows = live.snapshot().rows
        assertEquals(5, rows.size) // 3 adopted history rows + 2 screen rows
        assertEquals("H0", rows[0].spans.joinToString("") { it.text })
        assertEquals("H2", rows[2].spans.joinToString("") { it.text })
        assertEquals("S0", rows[3].spans.joinToString("") { it.text })
        assertEquals("S1", rows[4].spans.joinToString("") { it.text })
    }

    @Test
    fun adoptScrollbackCarriesSoftWrapFlagsForCopyJoining() {
        // A 12-char logical line wrapped at 6 cols in the scratch emulator must still copy as one
        // logical line after adoption (the soft-wrap flag travels with the row).
        val scratch = TerminalEmulator(6, 2, scrollbackLimit = 100)
        scratch.feedStr("ABCDEFGHIJKL")
        scratch.feedStr("\r\n\r\n")
        val live = TerminalEmulator(6, 2, scrollbackLimit = 100)
        live.adoptScrollbackFrom(scratch)
        val rows = live.snapshot().rows
        assertTrue("adopted wrapped row must keep its softWrap flag", rows[0].softWrap)
    }

    @Test
    fun historyResyncPathKeepsLongSequencesContinuous() {
        // Replicates resyncTmuxScrollbackFor's scratch+adopt steps with a seq-1-5000-style
        // capture (the field-reported failure): every number must survive, in order, with no
        // gaps and no interleaved blank rows. The capture side was verified separately against
        // real tmux 3.3a; this pins the client half of the pipeline.
        val capture = (1..5000).joinToString("\n")
        val live = TerminalEmulator(80, 24, scrollbackLimit = 10_000)
        live.feedStr("gappy live-captured junk\r\nmore junk\r\n")
        val scratch = TerminalEmulator(80, 24, scrollbackLimit = 10_000)
        scratch.feed(capture.replace("\n", "\r\n").toByteArray(Charsets.UTF_8))
        scratch.feed("\r\n".repeat(24).toByteArray(Charsets.UTF_8))

        live.adoptScrollbackFrom(scratch)

        val texts = live.snapshot().rows.map { r -> r.spans.joinToString("") { it.text }.trimEnd() }
        val nums = texts.mapNotNull { it.toIntOrNull() }
        assertEquals(5000, nums.size)
        assertEquals((1..5000).toList(), nums)
        // No junk row survives in SCROLLBACK (the last 24 rows are the live screen, which adopt
        // deliberately leaves untouched — in the real flow it mirrors the current pane).
        assertTrue(texts.dropLast(24).none { it.contains("junk") })
    }

    @Test
    fun adoptScrollbackIsNoOpOnWidthMismatch() {
        val live = TerminalEmulator(10, 2)
        live.feedStr("keep\r\nS0\r\nS1")
        val scratch = TerminalEmulator(8, 2)
        scratch.feedStr("H0\r\n\r\n\r\n")
        live.adoptScrollbackFrom(scratch)
        val rows = live.snapshot().rows
        assertEquals("keep", rows[0].spans.joinToString("") { it.text })
    }

    @Test
    fun resizeNarrowerReflowsLongLineByWrapping() {
        // A 12-char line on a 12-wide terminal: shrinking to 6 cols must wrap, not truncate.
        val e = TerminalEmulator(12, 4)
        e.feedStr("ABCDEFGHIJKL")
        e.resize(6, 4)
        val rows = e.snapshot().rows
        assertEquals("ABCDEF", rows[0].spans.joinToString("") { it.text })
        assertEquals("GHIJKL", rows[1].spans.joinToString("") { it.text })
    }

    @Test
    fun resizeWiderRejoinsSoftWrappedLine() {
        // Wrap a long line at 6 cols, then widen to 12: it should rejoin into one logical line.
        val e = TerminalEmulator(6, 4)
        e.feedStr("ABCDEFGHIJKL") // wraps to ABCDEF / GHIJKL
        e.resize(12, 4)
        assertEquals("ABCDEFGHIJKL", rowText(e, 0))
    }

    @Test
    fun resizePreservesHardNewlines() {
        // Two distinct lines (explicit CRLF) must remain two lines after a width change, never merged.
        val e = TerminalEmulator(12, 4)
        e.feedStr("ABC\r\nDEF")
        e.resize(6, 4)
        val rows = e.snapshot().rows
        assertEquals("ABC", rows[0].spans.joinToString("") { it.text })
        assertEquals("DEF", rows[1].spans.joinToString("") { it.text })
    }

    @Test
    fun resizeRoundTripRestoresContent() {
        val e = TerminalEmulator(20, 5)
        e.feedStr("the quick brown fox jumps over") // one logical line, wraps at 20
        e.resize(8, 5)
        // Widen past the line length so the whole logical line fits on one row again.
        e.resize(40, 5)
        assertEquals("the quick brown fox jumps over", rowText(e, 0))
    }

    @Test
    fun heightChurnPreservesScrollback() {
        // Backgrounding the app bounces the IME, so a pane's row count grows and shrinks without a
        // width change. Rows must shuttle between screen and scrollback losslessly through the churn.
        val e = TerminalEmulator(20, 10, scrollbackLimit = 1000)
        for (i in 1..200) e.feedStr("line-$i\r\n")
        e.resize(20, 40)
        e.resize(20, 10)
        e.resize(20, 1)
        e.resize(20, 10)
        val text = (0 until e.rowCount()).joinToString("\n") { r ->
            e.snapshot().rows[r].spans.joinToString("") { it.text }.trimEnd()
        }
        for (i in 1..200) assertTrue("line-$i missing after height churn", text.contains("line-$i"))
    }

    @Test
    fun utf8SplitAcrossChunks() {
        val e = TerminalEmulator(80, 24)
        val euro = "€".toByteArray(Charsets.UTF_8) // 3 bytes: E2 82 AC
        e.feed(euro.copyOfRange(0, 2)) // partial
        e.feed(euro.copyOfRange(2, 3)) // completes it
        assertEquals("€", rowText(e, 0))
    }

    @Test
    fun combiningMarkOccupiesNoExtraCell() {
        val e = TerminalEmulator(8, 2)
        e.feedStr("e\u0301x")
        assertEquals("e\u0301x", rowText(e, 0))
        assertEquals(2, e.snapshot().cursorCol)
    }

    @Test
    fun cjkAndEmojiUseTwoTerminalColumns() {
        val e = TerminalEmulator(10, 2)
        e.feedStr("界👩‍💻X")
        assertEquals("界👩‍💻X", rowText(e, 0))
        assertEquals(5, e.snapshot().cursorCol)
    }

    @Test
    fun wideGlyphWrapsAtomicallyAtRightEdge() {
        val e = TerminalEmulator(4, 3)
        e.feedStr("ab界X")
        assertEquals("ab界", rowText(e, 0))
        assertEquals("X", rowText(e, 1))
        assertEquals(1, e.snapshot().cursorCol)
    }

    @Test
    fun erasingHalfOfWideGlyphClearsWholeGlyph() {
        val e = TerminalEmulator(6, 2)
        e.feedStr("界")
        e.feedStr("\r$esc[X")
        assertEquals("", rowText(e, 0))
    }

    @Test
    fun erasingContinuationHalfClearsWholeWideGlyph() {
        val e = TerminalEmulator(6, 2)
        e.feedStr("界")
        e.feedStr("$esc[2G$esc[X")
        assertEquals("", rowText(e, 0))
    }

    @Test
    fun prewrappedWideGlyphDoesNotCreateARealSpaceOnResize() {
        val e = TerminalEmulator(4, 3)
        e.feedStr("abc界")
        e.resize(8, 3)
        assertEquals("abc界", rowText(e, 0))
    }

    @Test
    fun oneColumnResizeDoesNotPermanentlyNarrowWideGlyphs() {
        val e = TerminalEmulator(6, 4)
        e.feedStr("界X")
        e.resize(1, 4)
        e.resize(6, 4)
        assertEquals("界X", rowText(e, 0))
        assertEquals(3, e.snapshot().cursorCol)
    }

    @Test
    fun finalWideGlyphKeepsCursorAfterOneColumnRoundTrip() {
        val e = TerminalEmulator(6, 4)
        e.feedStr("界")

        e.resize(1, 4)
        e.resize(6, 4)

        assertEquals("界", rowText(e, 0))
        assertEquals(2, e.snapshot().cursorCol)
    }

    @Test
    fun flagsKeycapsAndEmojiPresentationUseTwoColumns() {
        val e = TerminalEmulator(20, 2)
        e.feedStr("🇮🇳1️⃣❤️X")
        assertEquals("🇮🇳1️⃣❤️X", rowText(e, 0))
        assertEquals(7, e.snapshot().cursorCol)
    }

    @Test
    fun leadingCombiningMarkIsNotSilentlyLost() {
        val e = TerminalEmulator(6, 2)
        e.feedStr("\u0301X")
        assertEquals("◌\u0301X", rowText(e, 0))
        assertEquals(2, e.snapshot().cursorCol)
    }

    @Test
    fun deterministicArbitraryByteAndResizeCorpusStaysBounded() {
        val random = java.util.Random(0x4f4d4e49L)
        val scrollbackLimit = 64
        var columns = 80
        var rows = 24
        val e = TerminalEmulator(columns, rows, scrollbackLimit)

        repeat(2_000) { iteration ->
            val chunk = ByteArray(1 + random.nextInt(32))
            random.nextBytes(chunk)
            e.feed(chunk)
            if (iteration % 25 == 0) {
                columns = 1 + random.nextInt(100)
                rows = 1 + random.nextInt(40)
                e.resize(columns, rows)
            }

            if (iteration % 20 == 0) {
                val snapshot = e.snapshot()
                assertTrue(snapshot.cursorRow in 0 until snapshot.totalRows)
                assertTrue(snapshot.cursorCol in 0 until columns)
                assertTrue(snapshot.totalRows <= scrollbackLimit + rows)
                assertEquals(columns, snapshot.cols)
            }
        }
    }

    /** DECSET/DECRST ?1000/?1002/?1003/?1006/?1007 are tracked; reset and DECSTR clear them. */
    @Test
    fun mouseModesTrackDecSetDecRstResetAndSoftReset() {
        val e = TerminalEmulator(80, 24)
        assertFalse(e.mouseReportingActive)
        assertFalse(e.mouseSgrEncoding)
        assertFalse(e.alternateScrollMode)
        e.feedStr("${esc}[?1000h")
        assertTrue(e.mouseNormalTracking)
        assertTrue(e.mouseReportingActive)
        assertFalse(e.mouseButtonEventTracking)
        e.feedStr("${esc}[?1002;1006h")
        assertTrue(e.mouseButtonEventTracking)
        assertTrue(e.mouseSgrEncoding)
        e.feedStr("${esc}[?1007h")
        assertTrue(e.alternateScrollMode)
        e.feedStr("${esc}[?1000l")
        assertFalse(e.mouseNormalTracking)
        assertTrue(e.mouseReportingActive) // 1002 still on
        e.feedStr("${esc}[?1002;1003l")
        assertFalse(e.mouseReportingActive)
        assertFalse(e.mouseButtonEventTracking)
        assertFalse(e.mouseAnyEventTracking)
        assertTrue(e.mouseSgrEncoding) // unchanged by other modes' resets
        e.feedStr("${esc}[?1003h")
        assertTrue(e.mouseAnyEventTracking)
        assertTrue(e.mouseReportingActive)
        e.feedStr("${esc}[!p") // DECSTR soft reset
        assertFalse(e.mouseReportingActive)
        assertFalse(e.mouseSgrEncoding)
        assertFalse(e.alternateScrollMode)
        e.feedStr("${esc}[?1000;1006;1007h")
        assertTrue(e.mouseReportingActive)
        e.reset()
        assertFalse(e.mouseReportingActive)
        assertFalse(e.mouseSgrEncoding)
        assertFalse(e.alternateScrollMode)
    }

    /** SGR wheel encoding carries real 1-based coordinates and one press per tick. */
    @Test
    fun mouseWheelSequencesEncodeSgrWithCoordinatesAndTicks() {
        val up = MouseWheelSequences.encode(wheelUp = true, ticks = 2, col = 5, row = 3, sgrEncoding = true)
        assertEquals("${esc}[<64;5;3M${esc}[<64;5;3M", up.decodeToString())
        val down = MouseWheelSequences.encode(wheelUp = false, ticks = 1, col = 1, row = 24, sgrEncoding = true)
        assertEquals("${esc}[<65;1;24M", down.decodeToString())
        assertEquals(0, MouseWheelSequences.encode(true, 0, 5, 3, sgrEncoding = true).size)
    }

    /** Without ?1006 the X10 fallback is ESC[M plus button/col/row bytes offset by 32. */
    @Test
    fun mouseWheelSequencesFallBackToX10WithoutSgr() {
        val bytes = MouseWheelSequences.encode(wheelUp = true, ticks = 1, col = 5, row = 3, sgrEncoding = false)
        assertEquals(listOf(0x1B, '['.code, 'M'.code, 64 + 32, 5 + 32, 3 + 32), bytes.map { it.toInt() and 0xFF })
        val clamped = MouseWheelSequences.encode(wheelUp = false, ticks = 1, col = 300, row = 999, sgrEncoding = false)
        assertEquals(listOf(0x1B, '['.code, 'M'.code, 65 + 32, 223 + 32, 223 + 32), clamped.map { it.toInt() and 0xFF })
    }

    /** Alternate scroll (?1007): one cursor key per tick, SS3 form under DECCKM, CSI otherwise. */
    @Test
    fun alternateScrollSequencesAreCursorKeysPerTick() {
        assertEquals(
            "${esc}[A${esc}[A",
            MouseWheelSequences.encodeAlternateScroll(true, 2, applicationCursorKeys = false).decodeToString(),
        )
        assertEquals(
            "${esc}OB",
            MouseWheelSequences.encodeAlternateScroll(false, 1, applicationCursorKeys = true).decodeToString(),
        )
        assertEquals(0, MouseWheelSequences.encodeAlternateScroll(true, 0, false).size)
    }

    /** Kitty keyboard query (`CSI ? 0 u`): answered with our flags (none pushed, so 0). */
    @Test
    fun kittyKeyboardQueryIsAnsweredWithZeroFlags() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("ab${esc}[?0u")
        assertEquals("${esc}[?0u", e.takeReplies()?.decodeToString())
        assertEquals("ab", rowText(e, 0).trimEnd())
    }

    /** DECSTR (soft reset) returns bracketed paste to off, like the other tracked modes. */
    @Test
    fun softResetClearsBracketedPasteMode() {
        val e = TerminalEmulator(80, 24)
        e.feedStr("${esc}[?2004h")
        assertTrue(e.bracketedPasteMode)
        e.feedStr("${esc}[!p")
        assertFalse(e.bracketedPasteMode)
    }

    /** SGR mouse buttons: press ends M, release ends m, motion carries the 32 bit. */
    @Test
    fun mouseButtonSequencesEncodeSgrPressReleaseAndMotion() {
        assertEquals(
            "${esc}[<0;5;3M",
            MouseButtonSequences.encode(button = 0, pressed = true, motion = false, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
        assertEquals(
            "${esc}[<0;5;3m",
            MouseButtonSequences.encode(button = 0, pressed = false, motion = false, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
        assertEquals(
            "${esc}[<32;5;3M",
            MouseButtonSequences.encode(button = 0, pressed = true, motion = true, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
        assertEquals(
            "${esc}[<0;5;3M${esc}[<0;5;3m",
            MouseButtonSequences.encodeClick(button = 0, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
    }

    /** X10 fallback: press is button+32, release is button 3, motion is 32+button, all +32. */
    @Test
    fun mouseButtonSequencesFallBackToX10WithoutSgr() {
        fun bytesOf(b: ByteArray) = b.map { it.toInt() and 0xFF }
        assertEquals(
            listOf(0x1B, '['.code, 'M'.code, 0 + 32, 5 + 32, 3 + 32),
            bytesOf(MouseButtonSequences.encode(0, pressed = true, motion = false, 5, 3, sgrEncoding = false)),
        )
        assertEquals(
            listOf(0x1B, '['.code, 'M'.code, 3 + 32, 5 + 32, 3 + 32),
            bytesOf(MouseButtonSequences.encode(0, pressed = false, motion = false, 5, 3, sgrEncoding = false)),
        )
        assertEquals(
            listOf(0x1B, '['.code, 'M'.code, 32 + 32, 5 + 32, 3 + 32),
            bytesOf(MouseButtonSequences.encode(0, pressed = true, motion = true, 5, 3, sgrEncoding = false)),
        )
    }
}

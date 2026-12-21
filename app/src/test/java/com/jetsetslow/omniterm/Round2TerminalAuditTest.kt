package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.MouseButtonSequences
import com.jetsetslow.omniterm.data.term.TermRow
import com.jetsetslow.omniterm.data.term.TermSpan
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.data.term.TerminalSnapshot
import com.jetsetslow.omniterm.ui.TerminalMatch
import com.jetsetslow.omniterm.ui.captureFullTerminalBuffer
import com.jetsetslow.omniterm.ui.findDeltaNeedsFullRescan
import com.jetsetslow.omniterm.ui.findInTerminal
import com.jetsetslow.omniterm.ui.heldMouseButtonCode
import com.jetsetslow.omniterm.ui.logicalLineStartRow
import com.jetsetslow.omniterm.ui.mergeDeltaFindMatches
import com.jetsetslow.omniterm.ui.terminalClipboardTooLargeMessage
import com.jetsetslow.omniterm.data.ServerSecretDecryptCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-2 Servers/Terminal audit regressions that are plain-JVM testable: capped chunked
 * full-buffer capture (N5), real mouse button identity (N7), the find delta boundary (N9),
 * and cached server-secret decrypts for the servers flow (N10).
 */
class Round2TerminalAuditTest {

    // ── N5: full-buffer capture is chunked and capped ──

    private fun captureFixture(): TerminalEmulator {
        val emulator = TerminalEmulator(20, 3)
        val out = StringBuilder()
        repeat(30) { out.append("line-%02d needle\r\n".format(it)) }
        emulator.feed(out.toString().toByteArray())
        return emulator
    }

    @Test
    fun fullCaptureKeepsEverythingUnderTheCap() {
        val emulator = captureFixture()
        val total = emulator.rowCount()
        val capture = captureFullTerminalBuffer(
            scrollbackRowsAtStart = emulator.scrollbackRowCount(),
            maxBytes = 1_000_000,
            chunkRows = 4,
        ) { start, count -> emulator.snapshotRange(start, count) }

        assertFalse(capture.truncated)
        assertEquals(total, capture.totalRows)
        assertEquals(total, capture.capturedRows)
        assertTrue(capture.text.contains("line-00 needle"))
        assertTrue(capture.text.contains("line-29 needle"))
    }

    @Test
    fun fullCaptureKeepsGenuinelyRepeatedLinesAcrossTheScrollbackBoundary() {
        val emulator = TerminalEmulator(20, 3)
        emulator.feed("same line\r\n".repeat(30).toByteArray())
        val expected = emulator.snapshot().rows.count { it.spans.joinToString("") { span -> span.text }.trimEnd() == "same line" }
        val capture = captureFullTerminalBuffer(
            scrollbackRowsAtStart = emulator.scrollbackRowCount(),
            maxBytes = 1_000_000,
            chunkRows = 4,
        ) { start, count -> emulator.snapshotRange(start, count) }

        assertFalse(capture.truncated)
        assertEquals(emulator.rowCount(), capture.capturedRows)
        assertEquals(expected, capture.text.lines().count { it == "same line" })
    }

    @Test
    fun fullCaptureStopsAtTheByteCapAndSaysItTruncated() {
        val emulator = captureFixture()
        val capture = captureFullTerminalBuffer(
            scrollbackRowsAtStart = emulator.scrollbackRowCount(),
            maxBytes = 40,
            chunkRows = 4,
        ) { start, count -> emulator.snapshotRange(start, count) }

        assertTrue("capture must report truncation", capture.truncated)
        assertTrue("captured ${capture.capturedRows} of ${capture.totalRows} rows", capture.capturedRows < capture.totalRows)
        assertTrue(
            "captured text is ${capture.text.toByteArray(Charsets.UTF_8).size} bytes over the 40-byte cap",
            capture.text.toByteArray(Charsets.UTF_8).size <= 40,
        )
        assertTrue(capture.text.contains("line-00"))
    }

    // ── Piecemeal N7: trim mid-capture restarts instead of duplicating/skipping ranges ──

    private fun rowOf(text: String) = TermRow(listOf(TermSpan(text, fg = 0, bg = 0, bold = false, inverse = false)))

    private fun snapshotOf(backing: List<TermRow>, trimmed: Long, start: Int, count: Int): TerminalSnapshot {
        val from = start.coerceAtMost(backing.size)
        val to = (start + count).coerceAtMost(backing.size)
        return TerminalSnapshot(
            rows = backing.subList(from, to).toList(),
            cursorRow = 0, cursorCol = 0, cursorVisible = true, cols = 12,
            firstRow = start, totalRows = backing.size, trimmedRows = trimmed,
        )
    }

    @Test
    fun captureRestartsOnTrimWithoutDuplicatingRows() {
        val backing = (0 until 20).map { rowOf("line-%02d".format(it)) }.toMutableList()
        var trimmed = 0L
        var fetchCount = 0
        val capture = captureFullTerminalBuffer(
            scrollbackRowsAtStart = 17,
            maxBytes = 1_000_000,
            chunkRows = 4,
        ) { start, count ->
            fetchCount++
            if (fetchCount == 2) {
                repeat(3) { backing.removeAt(0) }
                trimmed += 3
            }
            snapshotOf(backing, trimmed, start, count)
        }

        assertFalse("restarted capture completes untruncated", capture.truncated)
        val expected = backing.joinToString("\n") { it.spans.joinToString("") { span -> span.text } }
        assertEquals(expected, capture.text)
        val lines = capture.text.lines()
        assertEquals("no duplicated ranges", lines.size, lines.toSet().size)
    }

    @Test
    fun captureTruncatesHonestlyWhenTrimNeverSettles() {
        val backing = (0 until 30).map { rowOf("line-%02d".format(it)) }.toMutableList()
        var trimmed = 0L
        var fetchCount = 0
        val capture = captureFullTerminalBuffer(
            scrollbackRowsAtStart = 27,
            maxBytes = 1_000_000,
            chunkRows = 4,
            maxRestarts = 3,
        ) { start, count ->
            fetchCount++
            if (fetchCount % 2 == 0 && backing.isNotEmpty()) {
                backing.removeAt(0)
                trimmed++
            }
            snapshotOf(backing, trimmed, start, count)
        }

        assertTrue("exhausted restarts must report truncation", capture.truncated)
        val lines = capture.text.lines().filter { it.isNotEmpty() }
        assertEquals("prefix has no duplicated ranges", lines.size, lines.toSet().size)
        assertTrue("prefix is the head rows", lines.first().startsWith("line-"))
    }

    @Test
    fun clipboardSizeMessageNamesTheSizeWhenOverTheLimit() {
        val message = terminalClipboardTooLargeMessage("x".repeat(101), maxBytes = 100)
        assertTrue("message must name the size: $message", message.orEmpty().contains("101"))
        assertNull(terminalClipboardTooLargeMessage("small", maxBytes = 100))
    }

    // ── N7: real button identity (right/middle), hover motion with no button held ──

    @Test
    fun heldButtonFollowsTheButtonsActuallyHeld() {
        assertEquals(0, heldMouseButtonCode(primaryHeld = true, secondaryHeld = false, tertiaryHeld = false, fallback = 2))
        assertEquals(2, heldMouseButtonCode(primaryHeld = false, secondaryHeld = true, tertiaryHeld = false, fallback = 0))
        assertEquals(1, heldMouseButtonCode(primaryHeld = false, secondaryHeld = false, tertiaryHeld = true, fallback = 0))
        assertEquals(2, heldMouseButtonCode(primaryHeld = false, secondaryHeld = false, tertiaryHeld = false, fallback = 2))
        assertEquals(3, heldMouseButtonCode(primaryHeld = false, secondaryHeld = false, tertiaryHeld = false, fallback = 3))
    }

    @Test
    fun rightAndMiddleButtonsEncodeWithTheirOwnCodes() {
        assertEquals(
            "\u001B[<2;5;3M",
            MouseButtonSequences.encode(button = 2, pressed = true, motion = false, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
        assertEquals(
            "\u001B[<2;5;3m",
            MouseButtonSequences.encode(button = 2, pressed = false, motion = false, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
        assertEquals(
            "\u001B[<34;5;3M",
            MouseButtonSequences.encode(button = 2, pressed = true, motion = true, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
        assertEquals(
            "\u001B[<33;5;3M",
            MouseButtonSequences.encode(button = 1, pressed = true, motion = true, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
        // Hover (?1003 unpressed): motion bit over button 3 ("no button").
        assertEquals(
            "\u001B[<35;5;3M",
            MouseButtonSequences.encode(button = 3, pressed = false, motion = true, col = 5, row = 3, sgrEncoding = true).decodeToString(),
        )
    }

    // ── N9: find delta boundary backs up to the logical line start, no duplicate ──

    @Test
    fun findDeltaBacksFromRowToTheLogicalLineStartSoAWrapStraddlingMatchIsFoundOnce() {
        val emulator = TerminalEmulator(10, 4)
        emulator.feed("0123456789abc\r\nxyz needle\r\n".toByteArray())
        val rows = emulator.snapshot().rows
        // Row 0 soft-wraps into row 1; a delta window starting at row 1 is mid-logical-line.
        val adjusted = logicalLineStartRow(fromRow = 1, totalRows = rows.size) { rows[it].softWrap }
        assertEquals(0, adjusted)

        val kept = emptyList<TerminalMatch>() // old kept split kept nothing with endRow >= fromRow
        val fresh = findInTerminal(rows.subList(adjusted, rows.size), "89ab", firstRow = adjusted)
        val merged = mergeDeltaFindMatches(kept, fresh)
        assertEquals(listOf(TerminalMatch(0, 8, 1, 2)), merged)
    }

    @Test
    fun findDeltaFallsBackToFullRescanAfterAdoptionAndReflowButNotAfterAppends() {
        val live = TerminalEmulator(10, 3)
        live.feed("ERROR one\r\nERROR two\r\nERROR three\r\n".toByteArray())
        val before = live.snapshot()
        val scratch = TerminalEmulator(10, 3)
        scratch.feed(("filler\r\n".repeat(6) + "ERROR adopted\r\n").toByteArray())
        live.adoptScrollbackFrom(scratch)
        val adopted = live.snapshot()

        // Adoption rebuilt the scrollback without counting trims and without
        // shrinking the total: the old delta arithmetic would keep stale rows.
        assertEquals(before.trimmedRows, adopted.trimmedRows)
        assertTrue(adopted.totalRows >= before.totalRows)
        assertTrue("adoption forces a full rescan", findDeltaNeedsFullRescan(before, adopted))

        live.feed("ERROR appended\r\n".toByteArray())
        assertFalse("plain appends stay on the delta path", findDeltaNeedsFullRescan(adopted, live.snapshot()))

        val appended = live.snapshot()
        live.resize(5, 3)
        assertTrue("reflow forces a full rescan", findDeltaNeedsFullRescan(appended, live.snapshot()))
    }

    @Test
    fun findDeltaFallsBackToFullRescanAfterAFullReset() {
        val live = TerminalEmulator(10, 3)
        live.feed("ERROR 1\r\nERROR 2\r\nERROR 3\r\nERROR 4\r\n".toByteArray())
        val before = live.snapshot()
        // ESC c (RIS) wipes scrollback and screen; refilling past the old height leaves trims
        // and the total unshrunk, so only the generation tells the delta path the rows moved.
        live.feed("\u001Bcalpha\r\nbeta\r\ngamma\r\ndelta\r\nomega\r\n".toByteArray())
        val after = live.snapshot()
        assertEquals(before.trimmedRows, after.trimmedRows)
        assertTrue("${after.totalRows} >= ${before.totalRows}", after.totalRows >= before.totalRows)
        assertTrue("a full reset forces a full rescan", findDeltaNeedsFullRescan(before, after))
    }

    @Test
    fun findDeltaMergeDeduplicatesOverlapAndSorts() {
        val a = TerminalMatch(2, 0, 2, 3)
        val b = TerminalMatch(5, 1, 6, 2)
        assertEquals(listOf(a, b), mergeDeltaFindMatches(listOf(b), listOf(a, b)))
    }

    // ── N10: servers-flow decrypts are cached by ciphertext ──

    @Test
    fun serverDecryptCacheDoesNotRedecryptUnchangedRowsOnLaterEmissions() {
        var decrypts = 0
        val cache = ServerSecretDecryptCache(decrypt = { cipher ->
            decrypts++
            when {
                cipher.isNullOrEmpty() -> cipher
                cipher == "enc:bad" -> null
                else -> "plain:$cipher"
            }
        })
        val rows = (1..500).map { i ->
            ServerEntity(
                id = i, name = "h$i", host = "h$i.invalid", username = "u",
                authPassword = "enc:a$i", sudoPassword = "enc:s$i", proxyPassword = "enc:p$i",
            )
        }
        val first = rows.map(cache::decryptServer)
        assertEquals(1500, decrypts)
        assertEquals("plain:enc:a1", first[0].authPassword)
        assertEquals("plain:enc:s500", first[499].sudoPassword)

        // A status-only emission (telemetry touched every row's status/health, secrets unchanged):
        // no row needs a fresh decrypt, so the count must not move.
        val statusOnly = rows.map { it.copy(status = "online", healthScore = 42) }
        val second = statusOnly.map(cache::decryptServer)
        assertEquals("status-only emission re-decrypted secrets", 1500, decrypts)
        assertEquals("online", second[4].status)
        assertEquals(42, second[4].healthScore)
        assertEquals("plain:enc:a5", second[4].authPassword)

        // One rotated secret re-decrypts exactly that field; an unreadable one still flags.
        val rotated = statusOnly.mapIndexed { i, row ->
            if (i == 7) row.copy(authPassword = "enc:new") else row
        }
        val third = rotated.map(cache::decryptServer)
        assertEquals(1501, decrypts)
        assertEquals("plain:enc:new", third[7].authPassword)
        assertEquals("plain:enc:a9", third[8].authPassword)

        val bad = cache.decryptServer(rows[0].copy(authPassword = "enc:bad"))
        assertTrue("unreadable ciphertext must still flag", bad.authPasswordUnreadable)
        assertEquals(1502, decrypts)
    }
}

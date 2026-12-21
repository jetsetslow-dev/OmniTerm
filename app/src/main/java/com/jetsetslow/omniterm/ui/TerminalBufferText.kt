package com.jetsetslow.omniterm.ui

/**
 * Pure helpers for turning a terminal snapshot into copyable text. Kept free of Android/JSch deps so
 * the de-duplication logic is unit-testable in plain JVM tests.
 */

/**
 * Remove the longest run at the end of the captured-scrollback region (`lines[0 until boundary]`)
 * that exactly matches the run at the start of the live-screen region (`lines[boundary until end]`).
 *
 * Why: tmux and other full-screen apps we capture scrollback from often replay the visible pane
 * right after a scroll, so the tail of captured scrollback repeats the head of the live screen
 * verbatim — which made the "Full buffer" copy show duplicated content. This collapses only that
 * exact overlap at the scrollback↔screen boundary; genuinely repeated output elsewhere is untouched.
 *
 * The overlap must contain at least one non-blank line to count, so runs of blank padding (which are
 * legitimately part of both regions) are never collapsed.
 */
fun dropBoundaryDuplication(lines: List<String>, boundary: Int): List<String> =
    dropBoundaryDuplication(lines, boundary) { it }

/**
 * Generic variant: rows of any type, compared via [text]. Lets the caller de-duplicate a list of
 * rendered terminal rows (keeping per-row metadata like soft-wrap flags) with the same textual
 * overlap rule as the plain-string version above.
 */
fun <T> dropBoundaryDuplication(rows: List<T>, boundary: Int, text: (T) -> String): List<T> {
    val lines = rows.map(text)
    if (boundary <= 0 || boundary >= lines.size) return rows

    // tmux repaints often leave a run of blank pane-padding lines between the replayed copy and the
    // live screen, so the duplicate isn't always flush against the boundary. Treat that trailing
    // blank run as part of the screen region for matching purposes: anchor the comparison at the
    // last non-blank scrollback row (`scrollEnd`) rather than at `boundary` itself. The blank gap
    // is preserved in the output — only the duplicated *content* block is dropped.
    var scrollEnd = boundary
    while (scrollEnd > 0 && lines[scrollEnd - 1].isBlank()) scrollEnd--
    if (scrollEnd <= 0) return rows

    val maxOverlap = minOf(scrollEnd, lines.size - boundary)
    var best = 0
    for (len in maxOverlap downTo 1) {
        var match = true
        for (i in 0 until len) {
            if (lines[scrollEnd - len + i] != lines[boundary + i]) { match = false; break }
        }
        // The overlap must carry real content (not just blank padding) to count, so legitimate
        // runs of blank lines that appear in both regions are never collapsed.
        if (match && (scrollEnd - len until scrollEnd).any { lines[it].isNotBlank() }) { best = len; break }
    }
    if (best == 0) return rows
    // Drop the duplicated block but keep any blank gap (rows[scrollEnd until boundary]) intact.
    return rows.subList(0, scrollEnd - best) + rows.subList(scrollEnd, rows.size)
}

/**
 * Join rendered terminal rows back into copyable text. Rows flagged [TermRow.softWrap] continue on
 * the next row (the text only broke because it hit the right edge), so they're concatenated without
 * a line break — copying a long word-wrapped command yields one logical line, not one line per
 * visual row. Hard line breaks (unflagged rows) still become newlines; each logical line is
 * right-trimmed since grid padding cells aren't real content.
 */
/**
 * The logical line containing visual row [rowIdx], rebuilt by joining the run of soft-wrapped
 * rows around it, plus the offset of [rowIdx]'s column 0 within that joined text. Lets tap-to-open
 * resolve a URL that wraps across visual rows: match against the logical line, tap column =
 * offset + column. Best effort — a wrap run cut off by the snapshot's edge joins only the rows
 * that are present. Returns null when [rowIdx] is out of bounds.
 *
 * With [cols] > 0, a row that fills the last column with a URL run and is followed by a row
 * starting with URL characters joins too: full-screen apps hard-wrap their own output with an
 * explicit newline, so no soft-wrap flag marks the join.
 */
fun logicalLineAt(
    rows: List<com.jetsetslow.omniterm.data.term.TermRow>,
    rowIdx: Int,
    cols: Int = 0,
): Pair<String, Int>? {
    if (rowIdx !in rows.indices) return null
    var start = rowIdx
    while (start > 0 && (rows[start - 1].softWrap || hardJoinsUrl(rows[start - 1], rows[start], cols))) start--
    var end = rowIdx
    while (end < rows.size - 1 && (rows[end].softWrap || hardJoinsUrl(rows[end], rows[end + 1], cols))) end++
    val sb = StringBuilder()
    var offset = 0
    for (i in start..end) {
        if (i == rowIdx) offset = sb.length
        sb.append(rows[i].spans.joinToString("") { it.text })
    }
    return sb.toString() to offset
}

/** True when [previous] fills the last of [cols] columns with a URL run and [next] continues it. */
private fun hardJoinsUrl(
    previous: com.jetsetslow.omniterm.data.term.TermRow,
    next: com.jetsetslow.omniterm.data.term.TermRow,
    cols: Int,
): Boolean {
    if (cols <= 0) return false
    val previousText = previous.spans.joinToString("") { it.text }
    if (previousText.isEmpty() || previousText.endsWith(' ')) return false
    val width = previous.spans.sumOf { span -> span.cellLayout().second.sumOf { it.coerceIn(1, 2) } }
    if (width < cols) return false
    val token = previousText.substringAfterLast(' ').substringAfterLast('\t')
    if (!token.contains("://") && !token.startsWith("www.")) return false
    val first = next.spans.joinToString("") { it.text }.firstOrNull() ?: return false
    val urlChars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~:/?#@!$&'()*+,;=%"
    return first in urlChars
}

/**
 * The OSC 8 URI covering terminal column [col] of [row], or null when that cell is no hyperlink or
 * the URI is not http(s): a remote host must not make a tap fire intent:/file:/content:/tel: etc.
 */
fun terminalOsc8LinkAt(row: com.jetsetslow.omniterm.data.term.TermRow, col: Int): String? {
    if (col < 0) return null
    var column = 0
    for (span in row.spans) {
        val spanWidth = span.cellLayout().second.sumOf { it.coerceIn(1, 2) }
        if (col < column + spanWidth) return span.link?.takeIf(::isSafeTerminalLinkUri)
        column += spanWidth
    }
    return null
}

internal fun isSafeTerminalLinkUri(uri: String): Boolean =
    uri.startsWith("http://", ignoreCase = true) || uri.startsWith("https://", ignoreCase = true)

/** Map a visual terminal column to a UTF-16 text index, accounting for wide/combined glyphs. */
fun terminalColumnToTextIndex(
    row: com.jetsetslow.omniterm.data.term.TermRow,
    targetColumn: Int,
): Int {
    if (targetColumn <= 0) return 0
    var terminalColumn = 0
    var textIndex = 0
    for (span in row.spans) {
        val (glyphs, widths) = span.cellLayout()
        for (index in glyphs.indices) {
            val nextColumn = terminalColumn + widths[index].coerceIn(1, 2)
            if (targetColumn < nextColumn) return textIndex
            terminalColumn = nextColumn
            textIndex += glyphs[index].length
        }
    }
    return textIndex
}

/**
 * The result of a full-buffer capture: the joined [text], whether the byte cap cut it short
 * ([truncated] — the caller must say so where the capture was asked for, never silently), how
 * many rows existed and how many were captured, and the captured size in UTF-8 bytes.
 */
data class TerminalBufferCapture(
    val text: String,
    val truncated: Boolean,
    val totalRows: Int,
    val capturedRows: Int,
    val capturedBytes: Int,
)

/**
 * Byte cap for a full-scrollback capture and, separately, the largest text handed to the
 * clipboard in one write: Android's Binder transaction buffer is about 1 MB per process, and a
 * [android.content.ClipData] past it fails with TransactionTooLarge. Keeping one capture (and
 * one clipboard write) under a round 900 KB leaves headroom for the rest of the transaction.
 */
internal const val TERMINAL_FULL_CAPTURE_MAX_BYTES = 900_000

/** Rows per emulator-lock acquisition while capturing: the lock is released between chunks. */
internal const val TERMINAL_CAPTURE_CHUNK_ROWS = 256

/** The longest prefix of [text] whose UTF-8 encoding fits in [maxBytes] (never splits a scalar). */
internal fun takeUtf8Prefix(text: String, maxBytes: Int): String {
    if (maxBytes <= 0) return ""
    var bytes = 0
    var end = 0
    while (end < text.length) {
        val cp = text.codePointAt(end)
        bytes += when {
            cp < 0x80 -> 1
            cp < 0x800 -> 2
            cp < 0x10000 -> 3
            else -> 4
        }
        if (bytes > maxBytes) break
        end += Character.charCount(cp)
    }
    return text.substring(0, end)
}

/**
 * Honest clipboard-size failure for the copy dialog: null when [text] fits, else a message
 * naming its exact byte size and the limit. Callers must refuse the write (keeping the dialog
 * open) rather than letting the clipboard transaction fail with a bare exception.
 */
internal fun terminalClipboardTooLargeMessage(
    text: String,
    maxBytes: Int = TERMINAL_FULL_CAPTURE_MAX_BYTES,
): String? {
    val bytes = text.toByteArray(Charsets.UTF_8).size
    return if (bytes > maxBytes) {
        "That text is $bytes bytes, over the $maxBytes-byte limit Android allows in one clipboard " +
            "write. Copy a smaller range, for example the visible screen."
    } else {
        null
    }
}

/**
 * Captures the whole buffer (scrollback + live screen) in [chunkRows]-row chunks through
 * [fetchChunk], so the emulator lock is held for one chunk at a time instead of for a whole-
 * scrollback snapshot, and stops at [maxBytes] of UTF-8 text with [TerminalBufferCapture.truncated]
 * set. [scrollbackRowsAtStart] is where the live screen began when the capture started (the
 * boundary de-duplication's anchor); [fetchChunk] returns absolute-range snapshots whose
 * trimmed-row counters expose head trims mid-capture — observed trim restarts the capture from
 * the new head (bounded by [maxRestarts], then a truncated prefix), never appending a stale
 * chunk that would skip or duplicate ranges (piecemeal N7).
 */
internal fun captureFullTerminalBuffer(
    scrollbackRowsAtStart: Int,
    maxBytes: Int = TERMINAL_FULL_CAPTURE_MAX_BYTES,
    chunkRows: Int = TERMINAL_CAPTURE_CHUNK_ROWS,
    maxRestarts: Int = 3,
    fetchChunk: (firstRow: Int, count: Int) -> com.jetsetslow.omniterm.data.term.TerminalSnapshot,
): TerminalBufferCapture {
    val rows = ArrayList<com.jetsetslow.omniterm.data.term.TermRow>()
    var totalRows = 0
    var truncated = false
    var boundary = scrollbackRowsAtStart.coerceAtLeast(0)
    var baselineTrimmed: Long? = null
    var restarts = 0
    attempt@ while (true) {
        rows.clear()
        var capturedBytes = 0
        var nextAbsolute = 0
        var trimmedAtLastFetch: Long? = null
        truncated = false
        while (true) {
            val snap = fetchChunk(nextAbsolute.coerceAtLeast(0), chunkRows.coerceAtLeast(1))
            totalRows = snap.totalRows
            if (baselineTrimmed == null) baselineTrimmed = snap.trimmedRows
            val trimmedDelta = trimmedAtLastFetch?.let { (snap.trimmedRows - it).toInt().coerceAtLeast(0) } ?: 0
            trimmedAtLastFetch = snap.trimmedRows
            if (trimmedDelta > 0 && rows.isNotEmpty()) {
                // Head rows were trimmed under us mid-capture (piecemeal N7): this chunk was
                // fetched at a stale absolute start, so appending it would skip or duplicate
                // ranges. Restart from the new head (bounded); on exhaustion keep the valid
                // prefix collected in this attempt and report truncation honestly.
                if (restarts >= maxRestarts) {
                    truncated = true
                    break@attempt
                }
                restarts++
                continue@attempt
            }
            boundary = (scrollbackRowsAtStart - (snap.trimmedRows - baselineTrimmed).toInt()).coerceAtLeast(0)
            if (snap.rows.isEmpty()) break@attempt
            var stop = false
            for (row in snap.rows) {
                val rowBytes = row.spans.sumOf { it.text.toByteArray(Charsets.UTF_8).size } + 1
                if (capturedBytes + rowBytes > maxBytes && rows.isNotEmpty()) {
                    truncated = true
                    stop = true
                    break
                }
                rows += row
                capturedBytes += rowBytes
                nextAbsolute++
                if (capturedBytes > maxBytes) {
                    // A single row larger than the cap: kept whole above, cut to it below.
                    truncated = true
                    stop = true
                    break
                }
            }
            if (stop || nextAbsolute >= totalRows) break@attempt
        }
    }
    val deduped = if (!truncated) {
        dropBoundaryDuplication(rows, boundary.coerceAtMost(rows.size)) { row ->
            row.spans.joinToString("") { it.text }.trimEnd()
        }
    } else {
        rows
    }
    var text = joinRowsRespectingWraps(deduped)
    if (text.toByteArray(Charsets.UTF_8).size > maxBytes) {
        text = takeUtf8Prefix(text, maxBytes)
    }
    return TerminalBufferCapture(
        text = text,
        truncated = truncated,
        totalRows = totalRows,
        capturedRows = deduped.size,
        capturedBytes = text.toByteArray(Charsets.UTF_8).size,
    )
}

fun joinRowsRespectingWraps(rows: List<com.jetsetslow.omniterm.data.term.TermRow>): String {
    val lines = ArrayList<String>(rows.size)
    val current = StringBuilder()
    for (row in rows) {
        current.append(row.spans.joinToString("") { it.text })
        if (!row.softWrap) {
            lines.add(current.toString().trimEnd(' '))
            current.setLength(0)
        }
    }
    if (current.isNotEmpty()) lines.add(current.toString().trimEnd(' '))
    return lines.joinToString("\n").trimEnd('\n')
}

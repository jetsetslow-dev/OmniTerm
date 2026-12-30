package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jetsetslow.omniterm.data.term.TermRow
import com.jetsetslow.omniterm.data.term.TermSpan
import com.jetsetslow.omniterm.data.term.TerminalSnapshot
import com.jetsetslow.omniterm.data.term.codePointToString
import com.jetsetslow.omniterm.data.term.codePoints

/**
 * One occurrence of a search in the terminal, from cell [startCol] of absolute [row] (scrollback
 * first) to cell [endCol] of [endRow], end exclusive. [endRow] is later than [row] only for a match
 * that runs across a soft wrap.
 */
data class TerminalMatch(val row: Int, val startCol: Int, val endRow: Int, val endCol: Int) {
    /** The cells this match covers on absolute [row], end exclusive, or null if none. */
    fun colsOn(row: Int, cols: Int): IntRange? = when {
        row < this.row || row > endRow -> null
        else -> (if (row == this.row) startCol else 0) until (if (row == endRow) endCol else cols)
    }
}

/**
 * Every occurrence of [query] in [rows], top to bottom, ignoring case. [firstRow] is the absolute
 * index of `rows[0]`.
 *
 * Columns are terminal cells, not characters: a wide glyph (CJK, most emoji) takes two cells, so a
 * match after one would otherwise be highlighted a cell too far left. A row that soft-wraps into the
 * next is searched joined to it, so a long command that broke at the right edge is still found.
 */
fun findInTerminal(rows: List<TermRow>, query: String, firstRow: Int = 0): List<TerminalMatch> {
    if (query.isEmpty()) return emptyList()
    val needle = query.lowercase()
    val matches = ArrayList<TerminalMatch>()
    var i = 0
    while (i < rows.size) {
        // One logical line: this row and every row it soft-wraps into. Only the line's text and
        // one segment per span are kept — the old per-character boxed index lists (cell/width/
        // row per char) allocated several boxed Ints for every glyph of the whole scrollback on
        // every rescan. Character→cell offsets are now resolved from span glyph widths around
        // matches only, walking forward through the segments as match positions increase.
        val text = StringBuilder()
        val segments = ArrayList<Segment>()
        while (true) {
            var col = 0
            for (span in rows[i].spans) {
                segments += Segment(textStart = text.length, rowIndex = i, cellStart = col, span = span)
                val glyphs = glyphsOf(span)
                val widths = if (span.glyphWidths.size == glyphs.size) span.glyphWidths else null
                for (g in glyphs.indices) {
                    text.append(glyphs[g])
                    col += (widths?.getOrNull(g) ?: 1).coerceIn(1, 2)
                }
            }
            if (!rows[i].softWrap || i + 1 >= rows.size) break
            i++
        }
        val haystack = text.toString().lowercase()
        // lowercase() keeps the length for almost all text; where it does not, skip rather than misplace.
        if (haystack.length == text.length) {
            var segmentPos = 0
            fun resolve(at: Int): Triple<Int, Int, Int> {
                while (segmentPos + 1 < segments.size && segments[segmentPos + 1].textStart <= at) segmentPos++
                val seg = segments[segmentPos]
                var offset = at - seg.textStart
                val glyphs = glyphsOf(seg.span)
                val widths = if (seg.span.glyphWidths.size == glyphs.size) seg.span.glyphWidths else null
                var cell = seg.cellStart
                for (g in glyphs.indices) {
                    val width = (widths?.getOrNull(g) ?: 1).coerceIn(1, 2)
                    if (offset < glyphs[g].length) return Triple(seg.rowIndex, cell, width)
                    offset -= glyphs[g].length
                    cell += width
                }
                // Past the segment's last glyph (trailing empty span): the next segment's start.
                return Triple(seg.rowIndex, cell, 1)
            }
            var from = 0
            while (true) {
                val at = haystack.indexOf(needle, from)
                if (at < 0) break
                val last = at + needle.length - 1
                val (startRow, startCol, _) = resolve(at)
                val (endRow, endColCell, endWidth) = resolve(last)
                matches += TerminalMatch(
                    row = firstRow + startRow,
                    startCol = startCol,
                    endRow = firstRow + endRow,
                    endCol = endColCell + endWidth,
                )
                from = at + needle.length
            }
        }
        i++
    }
    return matches
}

/** One span's run within a logical line: where its text starts and the cell it begins at. */
private class Segment(val textStart: Int, val rowIndex: Int, val cellStart: Int, val span: TermSpan)

/**
 * The first row of the logical line containing [fromRow] (round-2 N9): walk back while the row
 * above soft-wraps into the next. A delta rescan that starts mid-logical-line cannot find a
 * match straddling its boundary — the kept half is excluded by the split and the fresh half
 * starts too late — so the window must start at the logical line's first row. [rowSoftWrap]
 * answers for an absolute row index; out-of-range rows answer false.
 */
fun logicalLineStartRow(fromRow: Int, totalRows: Int, rowSoftWrap: (Int) -> Boolean): Int {
    var start = fromRow.coerceIn(0, totalRows.coerceAtLeast(0))
    while (start > 0 && rowSoftWrap(start - 1)) start--
    return start
}

/**
 * Whether a find delta rescan from [previous] to [now] must become a full rescan. The delta
 * keeps matches above the live window shifted only by head trims, which assumes nothing else
 * moved absolute rows: scrollback adoption, a resize reflow and a clear rebuild the row space
 * ([TerminalSnapshot.generation] changes, no trim counted), and a shrink beyond the trim
 * likewise invalidates every kept row. Appends and counted trims stay on the delta path.
 */
fun findDeltaNeedsFullRescan(previous: TerminalSnapshot, now: TerminalSnapshot): Boolean {
    val trimmed = (now.trimmedRows - previous.trimmedRows).toInt()
    return previous.generation != now.generation ||
        trimmed < 0 ||
        now.totalRows < previous.totalRows - trimmed
}

/**
 * Joins a delta rescan's kept (above the window) and fresh (in the window) matches: duplicates
 * at the overlap (a match both halves can see once the window backs up to a logical-line start)
 * collapse to one, and the result is in reading order — [TerminalFindState.refresh] locates the
 * current match by identity, so a duplicate would make stepping visit it twice.
 */
fun mergeDeltaFindMatches(
    kept: List<TerminalMatch>,
    fresh: List<TerminalMatch>,
): List<TerminalMatch> =
    (kept + fresh).distinct().sortedWith(compareBy({ it.row }, { it.startCol }, { it.endRow }, { it.endCol }))

/**
 * The terminal find bar's matches and which one is current. A plain class, like
 * [TerminalViewportState], so its rules are unit-tested: a new search starts at the newest match at
 * or above the bottom of the screen, as the most recent output is what the user just saw; fresh
 * results for the same search keep the same match; stepping wraps around.
 */
@Stable
class TerminalFindState {
    var matches by mutableStateOf<List<TerminalMatch>>(emptyList())
        private set
    var current by mutableIntStateOf(-1)
        private set
    /**
     * A search (or refresh) for the current query is still running: [matches] are the previous
     * query's, so the bar must not present their count as current — it says it is searching
     * instead, mirroring the code editor's stale-key rule.
     */
    var searching by mutableStateOf(false)
        private set
    val currentMatch: TerminalMatch? get() = matches.getOrNull(current)

    fun beginSearch() {
        searching = true
    }

    /** Results of a new search. The current match is the newest one at or above [bottomRow]. */
    fun showResults(found: List<TerminalMatch>, bottomRow: Int) {
        matches = found
        searching = false
        current = found.indexOfLast { it.row <= bottomRow }.takeIf { it >= 0 } ?: if (found.isEmpty()) -1 else 0
    }

    /**
     * Results of the same search after output changed. Rows trimmed off the top of the scrollback
     * since the last results move every match [shift] rows up; the current match stays current
     * while it is still there, and otherwise the nearest one at or above it takes over.
     */
    fun refresh(found: List<TerminalMatch>, shift: Int) {
        val before = currentMatch?.let { it.copy(row = it.row - shift, endRow = it.endRow - shift) }
        matches = found
        searching = false
        current = when {
            found.isEmpty() -> -1
            before == null -> current.coerceIn(0, found.lastIndex)
            else -> found.indexOf(before).takeIf { it >= 0 }
                ?: found.indexOfLast { it.row <= before.row }.takeIf { it >= 0 }
                ?: 0
        }
    }

    /** Steps to the match above the current one, wrapping to the newest. */
    fun older(): TerminalMatch? = step(-1)

    /** Steps to the match below the current one, wrapping to the oldest. */
    fun newer(): TerminalMatch? = step(1)

    private fun step(by: Int): TerminalMatch? {
        if (matches.isEmpty()) return null
        current = if (current < 0) (if (by < 0) matches.lastIndex else 0) else (current + by).mod(matches.size)
        return currentMatch
    }

    fun clear() {
        matches = emptyList()
        current = -1
        searching = false
    }
}

/** [span]'s characters, one for each cell or pair of cells it fills. */
private fun glyphsOf(span: TermSpan): List<String> = span.glyphs.ifEmpty { codePoints(span.text).map(::codePointToString) }

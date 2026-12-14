package com.jetsetslow.omniterm.ui

import kotlin.math.roundToInt
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The terminal viewport's scroll state machine, extracted from [ShellScreen] so the one part of
 * the terminal UI that has repeatedly regressed (drag/fling anchoring, tail-follow, jump, scroll
 * re-anchoring after a history swap) is a plain testable class instead of remembered state
 * scattered through a composable.
 *
 * Invariants it owns:
 *  - While [followTail] is true the viewport pins to the newest rows on every content change.
 *  - Scrolling up detaches from the tail; scrolling back to the very bottom re-attaches.
 *  - Sub-row drag deltas accumulate in [scrollOffsetPx] (published as Compose state) so the
 *    canvas can translate content pixel-for-pixel under the finger; the offset snaps to the
 *    nearest row via [snapScrollOffset] when the gesture settles.
 *  - Fling consumption is honest: at either boundary the delta is reported unconsumed (0) so a
 *    fling decays and stops instead of appearing to scroll forever (the old "jump to oldest on
 *    short swipe" bug came from unconditional consumption).
 *  - A scrollback swap (tmux history re-sync) shifts the anchor by the row delta so the content
 *    under the user's finger stays stationary.
 */
@Stable
class TerminalViewportState {
    var firstVisibleRow by mutableStateOf(0)
        private set
    var followTail by mutableStateOf(true)
        private set
    /**
     * Fractional drag offset in pixels, in (-cellHeight, cellHeight): the sub-row remainder of
     * the last [consumeScroll]. Positive = content pushed up (toward newer rows), negative =
     * pulled down (toward older rows), matching the remainder sign of the row math. The canvas
     * draws translated by `-scrollOffsetPx` so content tracks the finger before a full row of
     * drag has accumulated; [snapScrollOffset] folds it into [firstVisibleRow] on settle.
     */
    var scrollOffsetPx by mutableStateOf(0f)
        private set

    /** True once the user has scrolled up off the live tail (drives the jump-to-bottom control). */
    val scrolledUp: Boolean get() = !followTail

    /**
     * Seed from a previously published position (the session's stored viewport) so an activity
     * recreation does not snap a scrolled-up reader back to the live tail. [onContentChanged]
     * clamps the row into the currently valid range on the next snapshot.
     */
    fun restore(firstRow: Int, followTail: Boolean) {
        this.followTail = followTail
        this.firstVisibleRow = firstRow.coerceAtLeast(0)
        scrollOffsetPx = 0f
    }

    private fun maxFirst(totalRows: Int, visibleRows: Int) = (totalRows - visibleRows).coerceAtLeast(0)

    /**
     * Re-anchor after the snapshot or the visible row count changed: keep pinning the tail while
     * following it, otherwise clamp the current position into the new valid range.
     */
    fun onContentChanged(totalRows: Int, visibleRows: Int) {
        val max = maxFirst(totalRows, visibleRows)
        firstVisibleRow = if (followTail) max else firstVisibleRow.coerceIn(0, max)
        // A fractional offset only makes sense against the row it was dragged from: pinning to
        // the tail (or clamping onto a boundary the offset pushes past) must not leave the
        // canvas translated away from the rows actually published.
        if (followTail) scrollOffsetPx = 0f
        else if (firstVisibleRow >= max && scrollOffsetPx > 0f) scrollOffsetPx = 0f
        else if (firstVisibleRow <= 0 && scrollOffsetPx < 0f) scrollOffsetPx = 0f
    }

    /**
     * Consume a scroll delta (px). deltaPx > 0 = content pulled down = revealing older rows.
     * Returns the consumed amount for the scrollable: the full delta when movement is possible,
     * 0 at a boundary so flings decay honestly. [onRowsScrolled] fires only when the viewport
     * actually moved by at least one row (used to publish the viewport without waiting a frame).
     */
    fun consumeScroll(
        deltaPx: Float,
        cellHeightPx: Float,
        totalRows: Int,
        visibleRows: Int,
        onRowsScrolled: () -> Unit = {},
    ): Float {
        val max = maxFirst(totalRows, visibleRows)
        val atOldest = firstVisibleRow <= 0
        val atTail = firstVisibleRow >= max
        if ((deltaPx > 0 && atOldest) || (deltaPx < 0 && atTail)) return 0f
        val cell = cellHeightPx.coerceAtLeast(1f)
        val rawRows = (scrollOffsetPx - deltaPx) / cell
        val rowDelta = rawRows.toInt()
        scrollOffsetPx = (rawRows - rowDelta) * cell
        if (rowDelta != 0) {
            firstVisibleRow = (firstVisibleRow + rowDelta).coerceIn(0, max)
            followTail = firstVisibleRow == max
            // Clamping onto a boundary swallows the overshoot rows; the matching-sign
            // fractional remainder would translate past the boundary, so drop it.
            if (firstVisibleRow >= max && scrollOffsetPx > 0f) scrollOffsetPx = 0f
            if (firstVisibleRow <= 0 && scrollOffsetPx < 0f) scrollOffsetPx = 0f
            onRowsScrolled()
        }
        return deltaPx
    }

    /**
     * Settle a fractional drag: fold [scrollOffsetPx] into the nearest whole row and clear it.
     * Called when the gesture/fling stops moving so the published snapshot and the canvas agree
     * on a row boundary again. Returns the (possibly new) first visible row for publishing.
     */
    fun snapScrollOffset(totalRows: Int, visibleRows: Int, cellHeightPx: Float): Int {
        val cell = cellHeightPx.coerceAtLeast(1f)
        val rows = (scrollOffsetPx / cell).roundToInt()
        scrollOffsetPx = 0f
        if (rows != 0) {
            val max = maxFirst(totalRows, visibleRows)
            firstVisibleRow = (firstVisibleRow + rows).coerceIn(0, max)
            followTail = firstVisibleRow == max
        }
        return firstVisibleRow
    }

    /**
     * Snap to the live tail (jump-to-bottom). The caller must stop any in-flight fling first —
     * its remaining deltas would otherwise land after the jump and drag the viewport back off
     * the tail. Returns the new first visible row for immediate publishing.
     */
    fun jumpToTail(totalRows: Int, visibleRows: Int): Int {
        scrollOffsetPx = 0f
        followTail = true
        firstVisibleRow = maxFirst(totalRows, visibleRows)
        return firstVisibleRow
    }

    /**
     * Bring absolute [row] into view for the find bar, a third of the way down, unless it is
     * already in view below the [coveredTopRows] the bar is laid over. Returns the new first
     * visible row for immediate publishing.
     */
    fun reveal(row: Int, totalRows: Int, visibleRows: Int, coveredTopRows: Int = 0): Int {
        val max = maxFirst(totalRows, visibleRows)
        if (row < firstVisibleRow + coveredTopRows || row >= firstVisibleRow + visibleRows) {
            scrollOffsetPx = 0f
            firstVisibleRow = (row - maxOf(visibleRows / 3, coveredTopRows)).coerceIn(0, max)
            followTail = firstVisibleRow == max
        }
        return firstVisibleRow
    }

    /**
     * Shift the anchor after a scrollback swap changed the total row count (tmux history
     * re-sync), keeping the rows in view stationary. Only meaningful while scrolled up.
     */
    fun applyRowDelta(delta: Int) {
        if (delta != 0) firstVisibleRow = (firstVisibleRow + delta).coerceAtLeast(0)
    }
}

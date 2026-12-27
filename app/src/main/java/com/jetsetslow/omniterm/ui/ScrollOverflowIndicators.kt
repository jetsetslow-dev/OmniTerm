package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import kotlin.math.roundToInt

/**
 * A scroll state for streamed output: it stays at the end as output arrives, stops following while
 * the user has scrolled up to read, and follows again once they scroll back to the end. Keyed on
 * the laid-out extent rather than the text, which a LaunchedEffect sees before the new text is
 * measured, so a scroll-to-end there landed one chunk short.
 */
@Composable
fun rememberTailFollowingScrollState(): ScrollState {
    val scroll = rememberScrollState()
    // Saved with the position: someone reading further up who leaves and comes back is still there.
    var following by rememberSaveable { mutableStateOf(true) }
    // Where this last scrolled to by itself. Arriving there is not the user scrolling away, even when
    // the extent has moved on: unknown before the first layout, or grown again by newer output. Read
    // as the user's, either stopped following at the top, where nothing moved the box again.
    var followedTo by rememberSaveable { mutableIntStateOf(0) }
    SafeLaunchedEffect(scroll) {
        snapshotFlow { scroll.value }.collect { position ->
            following = position >= scroll.maxValue || (following && position == followedTo)
        }
    }
    SafeLaunchedEffect(scroll.maxValue) {
        val end = scroll.maxValue
        if (end == Int.MAX_VALUE) return@SafeLaunchedEffect // Not laid out yet.
        // Output that fits (a host's card cleared for a new run) has nothing to scroll back from.
        if (following || scroll.value >= end) {
            following = true
            followedTo = end
            scroll.scrollTo(end)
        }
    }
    return scroll
}

/**
 * The list form of [rememberTailFollowingScrollState], for output that arrives as [items]: each new
 * list shows its end if the user was at the end of the previous one, so a refreshed log window
 * stays on the newest entries while someone reading further up is left where they are.
 */
@Composable
fun rememberTailFollowingLazyListState(items: List<*>): LazyListState {
    val state = rememberLazyListState()
    // Saved with the list's position: a screen coming back to the same list (Back, or its tab
    // tapped again) has nothing new to follow and stays where the user was reading.
    var previousCount by rememberSaveable { mutableIntStateOf(0) }
    val returning = remember { booleanArrayOf(previousCount > 0) }
    // Where this last scrolled to by itself: still there means the user has not scrolled since.
    val followedTo = remember { arrayOfNulls<Pair<Int, Int>>(1) }
    fun position() = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
    suspend fun showEnd(last: Int) {
        state.scrollToItem(last)
        followedTo[0] = position()
    }
    SafeLaunchedEffect(items) {
        val unchangedSinceLeft = returning[0] && items.size == previousCount
        returning[0] = false
        if (unchangedSinceLeft) return@SafeLaunchedEffect
        // The layout still describes the previous list here, which is the one the user was reading.
        val lastVisible = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        val wasAtEnd = previousCount == 0 || lastVisible == null || lastVisible >= previousCount - 1
        if (wasAtEnd && items.isNotEmpty()) showEnd(items.size - 1)
        previousCount = items.size
    }
    // A list that gets shorter afterwards (the strip for its labels, the keyboard) keeps its top
    // line, which pushes the newest one out of sight: show the end again, unless the user moved.
    SafeLaunchedEffect(state) {
        snapshotFlow { state.layoutInfo.viewportSize.height }.collect {
            val last = state.layoutInfo.totalItemsCount - 1
            if (last >= 0 && followedTo[0] == position()) showEnd(last)
        }
    }
    return state
}

/**
 * List state for items shown in a chosen order, such as the Hosts list. A keyed LazyColumn keeps
 * its first visible item in view when the items move, so after a re-sort, or after a refresh moved
 * hosts online, the list sat wherever the old top item had gone. A new [order] (the sort, search or
 * filter) always shows the top; a reorder from new data keeps the list at the top if it was there.
 */
@Composable
fun rememberTopAnchoredLazyListState(order: Any?, keys: List<Any>): LazyListState {
    val state = rememberLazyListState()
    val shown = remember { arrayOf(order, keys) }
    // Asked here, in the composition that hands the list its new items, so it applies to the very
    // layout that would otherwise re-anchor on the moved item.
    val orderChanged = shown[0] != order
    if (orderChanged || shown[1] != keys) {
        // The layout still describes the previous list, which is the one the user was reading.
        // Not observed: following every scroll would recompose the whole screen.
        val atTop = Snapshot.withoutReadObservation { state.firstVisibleItemIndex == 0 }
        if (orderChanged || atTop) state.requestScrollToItem(0)
        shown[0] = order
        shown[1] = keys
    }
    return state
}

/**
 * Shows the top of [state] each time [key] (a folder path) changes. Only a change does: a screen
 * that comes back with its saved position (Back, or its tab tapped again) composes once more with
 * the same [key], and that must leave the list where the user left it.
 */
@Composable
fun ScrollToTopOnChange(state: LazyListState, key: String) {
    var shownFor by rememberSaveable { mutableStateOf(key) }
    SafeLaunchedEffect(state, key) {
        if (shownFor != key) {
            state.scrollToItem(0)
            shownFor = key
        }
    }
}

/** Persistent viewport-edge cues, including before the first drag and after content changes. */
fun Modifier.verticalScrollWithIndicators(state: ScrollState, enabled: Boolean = true): Modifier =
    if (enabled) scrollOverflowIndicators(state).verticalScroll(state) else this.verticalScroll(state)

/**
 * The highest a part above a list may get on a screen too low for both: [share] of the height on offer,
 * or all but [leaving] where that is more. Otherwise it is as high as its content.
 */
internal fun Modifier.heightAtMost(share: Float, leaving: Dp = Dp.Infinity): Modifier = layout { measurable, constraints ->
    val height = constraints.maxHeight
    val limit = if (constraints.hasBoundedHeight) maxOf((height * share).toInt(), if (leaving == Dp.Infinity) 0 else height - leaving.roundToPx()) else height
    val placeable = measurable.measure(constraints.copy(minHeight = minOf(constraints.minHeight, limit), maxHeight = limit))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** Scrolls to the end once what has just been added there is laid out. */
internal suspend fun ScrollState.showEndOnceLaidOut() {
    repeat(2) { withFrameNanos { } }
    scrollTo(maxValue)
}

/**
 * The form or notes above a list or a result, for a Column that does not scroll. On a low screen or
 * with large text it scrolls, so none of its controls is out of reach, and with [listBelow] it leaves
 * the list room. Each new [endShownFor] (a run that starts, its error) brings its end into view, where
 * the button is that stops the run.
 */
@Composable
internal fun ColumnAboveList(
    listBelow: Boolean = true,
    spacing: Dp = 0.dp,
    endShownFor: Any? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    SafeLaunchedEffect(endShownFor) {
        if (endShownFor != null) scroll.showEndOnceLaidOut()
    }
    Column(
        modifier = Modifier
            .heightAtMost(if (listBelow) 0.6f else 1f, leaving = if (listBelow) 240.dp else Dp.Infinity)
            .verticalScrollWithIndicators(scroll),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * [arrowStrip] gives the cue a narrow strip of its own after the content (see [scrollOverflowIndicators]). A row of
 * buttons or chips asks for it: an arrow drawn over a button hides it and takes its taps. A line of text does not need it.
 */
fun Modifier.horizontalScrollWithIndicators(state: ScrollState, arrowStrip: Boolean = false): Modifier =
    scrollOverflowIndicators(state, horizontal = true, arrowStrip = arrowStrip).horizontalScroll(state)

/**
 * A dialog's body: it scrolls with the edge hints when it does not fit, so large text or a low
 * screen cuts nothing off. The dialog's buttons stay outside, in its action slots.
 */
@Composable
fun OverflowDialogBody(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.verticalScrollWithIndicators(rememberScrollState()),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/** [scrollOverflowIndicators] for a [ScrollState], whose end is unknown (not "more below") until its first layout. */
internal fun Modifier.scrollOverflowIndicators(
    state: ScrollState,
    horizontal: Boolean = false,
    arrowStrip: Boolean = false,
): Modifier = scrollOverflowIndicators(
    edges = ScrollStateEdges(state),
    aboveVisible = { state.canScrollBackward },
    belowVisible = { state.maxValue != Int.MAX_VALUE && state.canScrollForward },
    horizontal = horizontal,
    arrowStrip = arrowStrip,
    // The content's own length, so the strip goes again as soon as the content fits without it.
    overflows = { available -> state.maxValue != Int.MAX_VALUE && state.maxValue + state.viewportSize > available },
)

/**
 * Says at the edge of a scroller what lies out of sight. A vertical scroller that overflows keeps
 * a strip under its content for the labels, so they never cover it. The strip depends on whether
 * the content overflows, not on where it is scrolled to: the visible area keeps its size and place
 * while the user scrolls. An area under three strips high has no room to give, and gets only the
 * arrows, drawn over its edges.
 *
 * A tap on a label goes all the way to the end it points at, found by [edges]; TalkBack offers the same as actions.
 *
 * Sideways the words are too wide to give up that much of a row, so they are drawn over its edges;
 * with [arrowStrip] a row keeps a narrow strip after its content that holds only the arrows. Such a row may be as
 * narrow as two strips, and its arrows stop growing with the text at 24 dp, so that large text leaves room for both.
 * [overflows] says whether the content is longer than the pixels it is given.
 */
private fun Modifier.scrollOverflowIndicators(
    edges: ScrollEdges,
    aboveVisible: () -> Boolean,
    belowVisible: () -> Boolean,
    horizontal: Boolean = false,
    arrowStrip: Boolean = false,
    overflows: (available: Int) -> Boolean = { aboveVisible() || belowVisible() },
): Modifier = composed {
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val style = TextStyle(color = colors.onSecondaryContainer, fontSize = 12.sp)
    val beforeLabel = stringResource(if (horizontal) R.string.scroll_more_left else R.string.scroll_more_above)
    val afterLabel = stringResource(if (horizontal) R.string.scroll_more_right else R.string.scroll_more_below)
    val before = remember(measurer, beforeLabel, style) { measurer.measure(beforeLabel, style) }
    val after = remember(measurer, afterLabel, style) { measurer.measure(afterLabel, style) }
    val arrowStyle = if (arrowStrip) with(LocalDensity.current) { style.copy(fontSize = minOf(12.sp.toDp(), 24.dp).toSp()) } else style
    val beforeArrow = remember(measurer, beforeLabel.take(1), arrowStyle) { measurer.measure(beforeLabel.take(1), arrowStyle) }
    val afterArrow = remember(measurer, afterLabel.take(1), arrowStyle) { measurer.measure(afterLabel.take(1), arrowStyle) }
    // Sideways, "before" is the left: in a right-to-left row that is where the content goes on.
    val endIsBefore = horizontal && LocalLayoutDirection.current == LayoutDirection.Rtl
    val beforeVisible = if (endIsBefore) belowVisible else aboveVisible
    val afterVisible = if (endIsBefore) aboveVisible else belowVisible
    // The labels as last drawn, which is where a tap finds them. Not state: only a tap reads it.
    val drawn = remember { mutableListOf<ScrollHint>() }
    val mover = rememberScrollHintMover(edges)
    val jumpBefore = stringResource(if (horizontal) R.string.jump_to_left_end else R.string.jump_to_top)
    val jumpAfter = stringResource(if (horizontal) R.string.jump_to_right_end else R.string.jump_to_bottom)
    val pad = with(LocalDensity.current) { 4.dp.roundToPx() }
    val strip = when {
        !horizontal -> maxOf(before.size.height, after.size.height) + pad * 2
        arrowStrip -> beforeArrow.size.width + afterArrow.size.width + pad * 4
        else -> 0
    }
    val stripsNeeded = if (horizontal) 2 else 3
    val room = { available: Int ->
        if (strip > 0 && available != Constraints.Infinity && available >= strip * stripsNeeded && overflows(available)) strip else 0
    }
    // The strip the last measure kept, tried first by the next one. Not state: changing it must not ask for another measure.
    val keptBefore = remember { intArrayOf(0) }
    val given = remember { mutableIntStateOf(0) }
    val measureAgain = remember { mutableIntStateOf(0) }
    val roomNow by rememberUpdatedState(room)
    // A tab row's content can grow without the row around it being measured again; everything else is settled below.
    SafeLaunchedEffect(Unit) {
        snapshotFlow { roomNow(given.intValue) }.collect { if (it != keptBefore[0]) measureAgain.intValue++ }
    }
    this.semantics {
        val description = listOfNotNull(
            beforeLabel.drop(2).takeIf { beforeVisible() },
            afterLabel.drop(2).takeIf { afterVisible() },
        ).joinToString(", ")
        if (description.isNotEmpty()) stateDescription = description
        fun jump(name: String, toEnd: Boolean) = CustomAccessibilityAction(name) { mover.jump(toEnd); true }
        val jumps = listOfNotNull(
            jump(jumpBefore, toEnd = endIsBefore).takeIf { beforeVisible() },
            jump(jumpAfter, toEnd = !endIsBefore).takeIf { afterVisible() },
        )
        if (jumps.isNotEmpty()) customActions = jumps
    }.scrollHintTaps(mover, horizontal, reversed = endIsBefore, drawn).drawWithContent {
        drawContent()
        drawn.clear()
        val above = aboveVisible()
        val below = belowVisible()
        fun hint(text: TextLayoutResult, x: Float, y: Float, ownStrip: Boolean = false) {
            val box = Rect(Offset(x, y), Size(text.size.width + pad * 2f, text.size.height + pad * 2f))
            drawn += ScrollHint(toEnd = (text === before || text === beforeArrow) == endIsBefore, box, ownStrip)
            drawRect(colors.secondaryContainer, box.topLeft, box.size)
            drawText(text, topLeft = Offset(x + pad, y + pad))
        }
        fun right(text: TextLayoutResult) = (size.width - text.size.width - pad * 2).coerceAtLeast(0f)
        fun bottom(text: TextLayoutResult) = (size.height - text.size.height - pad * 2).coerceAtLeast(0f)
        val inStrip = room((if (horizontal) size.width else size.height).roundToInt()) > 0
        if (inStrip && horizontal) {
            // After the content, which in a right-to-left row is on the left; "more" lies the other way there too.
            val rtl = layoutDirection == LayoutDirection.Rtl
            val start = if (rtl) 0f else size.width - strip
            val moreLeft = if (rtl) below else above
            val moreRight = if (rtl) above else below
            if (moreLeft) hint(beforeArrow, start, bottom(beforeArrow) / 2, ownStrip = true)
            if (moreRight) hint(afterArrow, start + beforeArrow.size.width + pad * 2, bottom(afterArrow) / 2, ownStrip = true)
        } else if (inStrip) {
            // Both labels share the strip; only the arrows do where the words do not fit.
            val words = when {
                above && below -> before.size.width + after.size.width + pad * 4 <= size.width
                above -> before.size.width + pad * 2 <= size.width
                below -> after.size.width + pad * 2 <= size.width
                else -> true
            }
            if (above) (if (words) before else beforeArrow).let { hint(it, 0f, bottom(it), ownStrip = true) }
            if (below) (if (words) after else afterArrow).let { hint(it, right(it), bottom(it), ownStrip = true) }
        } else if (horizontal) {
            // Sideways there is no strip: the words would cover the row's content, so only the arrows.
            if (beforeVisible()) hint(beforeArrow, 0f, bottom(beforeArrow))
            if (afterVisible()) hint(afterArrow, right(afterArrow), bottom(afterArrow))
        } else {
            // The words would lie over half of what little there is, and take the taps meant for its buttons.
            if (above) hint(beforeArrow, right(beforeArrow), 0f)
            if (below) hint(afterArrow, right(afterArrow), bottom(afterArrow))
        }
    }.layout { measurable, constraints ->
        measureAgain.intValue
        val available = if (horizontal) constraints.maxWidth else constraints.maxHeight
        given.intValue = available
        fun measured(kept: Int) =
            measurable.measure(if (horizontal) constraints.offset(horizontal = -kept) else constraints.offset(vertical = -kept))
        var kept = keptBefore[0]
        var content = measured(kept)
        // Asked after this measure and without observing it. A dialog is measured at several widths in every frame and
        // the content's length differs between them: an answer left by the previous width would be the wrong one, and
        // observing the length would ask for another measure each time, without end.
        val needed = Snapshot.withoutReadObservation { room(available) }
        if (needed != kept) {
            kept = needed
            keptBefore[0] = kept
            content = measured(kept)
        }
        layout(content.width + if (horizontal) kept else 0, content.height + if (horizontal) 0 else kept) {
            content.placeRelative(0, 0)
        }
    }
}

@Composable
fun OverflowLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = modifier.scrollOverflowIndicators(scrollEdges(state), { state.canScrollBackward }, { state.canScrollForward }),
        state = state,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}

@Composable
fun OverflowLazyRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: LazyListScope.() -> Unit,
) {
    LazyRow(
        modifier = modifier.scrollOverflowIndicators(
            scrollEdges(state),
            { state.canScrollBackward },
            { state.canScrollForward },
            horizontal = true,
            arrowStrip = true,
        ),
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = verticalAlignment,
        content = content,
    )
}

@Composable
fun OverflowLazyVerticalGrid(
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    columns: GridCells,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyGridScope.() -> Unit,
) {
    LazyVerticalGrid(
        modifier = modifier.scrollOverflowIndicators(scrollEdges(state), { state.canScrollBackward }, { state.canScrollForward }),
        state = state,
        columns = columns,
        contentPadding = contentPadding,
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

@Composable
fun OverflowLazyHorizontalGrid(
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    rows: GridCells,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyGridScope.() -> Unit,
) {
    LazyHorizontalGrid(
        modifier = modifier.scrollOverflowIndicators(
            scrollEdges(state),
            { state.canScrollBackward },
            { state.canScrollForward },
            horizontal = true,
        ),
        state = state,
        rows = rows,
        contentPadding = contentPadding,
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

@Composable
fun OverflowDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.scrollOverflowIndicators(scroll),
        scrollState = scroll,
        content = content,
    )
}

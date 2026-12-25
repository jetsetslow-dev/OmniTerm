package com.jetsetslow.omniterm

import android.graphics.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import com.jetsetslow.omniterm.ui.OverflowLazyColumn
import com.jetsetslow.omniterm.ui.OverflowLazyRow
import com.jetsetslow.omniterm.ui.OverflowLazyVerticalGrid
import com.jetsetslow.omniterm.ui.horizontalScrollWithIndicators
import com.jetsetslow.omniterm.ui.rememberTailFollowingLazyListState
import com.jetsetslow.omniterm.ui.rememberTailFollowingScrollState
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.jetsetslow.omniterm.ui.verticalScrollWithIndicators
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A tap on "More below" goes all the way to the end and one on "More above" to the very top. The
 * labels are drawn, not laid out, so each test touches the screen where the label is.
 */
@OptIn(ExperimentalFoundationApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class ScrollHintJumpRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    // The middle of an arrow or the first letters of a label, 10 dp in from the edges it is drawn at.
    private val TouchInjectionScope.inset get() = 10.dp.toPx()
    private val TouchInjectionScope.bottomRight get() = Offset(width - inset, height - inset)
    private val TouchInjectionScope.bottomLeft get() = Offset(inset, height - inset)
    private val TouchInjectionScope.topRight get() = Offset(width - inset, inset)

    /**
     * Puts the window on screen. Robolectric lays out but does not draw by itself, and a label can only be
     * tapped where it was drawn, so this comes before every touch.
     */
    private fun draw(tag: String) {
        val view = (compose.onNodeWithTag(tag).fetchSemanticsNode().root as ViewRootForTest).view
        compose.runOnUiThread { view.draw(Canvas(createBitmap(view.width, view.height))) }
    }

    private fun touchOnly(tag: String = "frame", block: TouchInjectionScope.() -> Unit) {
        draw(tag)
        compose.onNodeWithTag(tag).performTouchInput(block)
    }

    private fun touch(tag: String = "frame", block: TouchInjectionScope.() -> Unit) {
        touchOnly(tag, block)
        compose.waitForIdle()
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { MyApplicationTheme { content() } }
        compose.waitForIdle()
    }

    private fun ScrollState.goTo(position: Int) {
        compose.runOnUiThread { runBlocking { scrollTo(position) } }
        compose.waitForIdle()
    }

    private fun showColumn(scroll: ScrollState, rows: Int = 200) = show {
        Column(Modifier.size(300.dp, 400.dp).testTag("frame").verticalScrollWithIndicators(scroll)) {
            repeat(rows) { Text("row $it", Modifier.height(48.dp)) }
        }
    }

    @Test
    fun aColumnGoesToItsEndAndBackToItsTop() {
        val scroll = ScrollState(0)
        showColumn(scroll)
        touch { click(bottomRight) }
        assertTrue(scroll.maxValue > 0)
        assertEquals("More below", scroll.maxValue, scroll.value)
        touch { click(bottomLeft) }
        assertEquals("More above", 0, scroll.value)
        // Both labels are there in the middle; each goes its own way.
        scroll.goTo(3000)
        touch { click(bottomLeft) }
        assertEquals("More above from the middle", 0, scroll.value)
        scroll.goTo(3000)
        touch { click(bottomRight) }
        assertEquals("More below from the middle", scroll.maxValue, scroll.value)
    }

    @Test
    fun aListOfUnevenItemsGoesToItsVeryEndAndTop() {
        val list = LazyListState()
        show {
            OverflowLazyColumn(Modifier.size(300.dp, 400.dp).testTag("frame"), state = list, contentPadding = PaddingValues(vertical = 30.dp)) {
                // The last one alone is taller than the list.
                items(301) { Text("row $it", Modifier.height(if (it == 300) 900.dp else (20 + it * 37 % 400).dp)) }
            }
        }
        fun assertAtEnd() {
            val layout = list.layoutInfo
            val last = layout.visibleItemsInfo.last()
            assertEquals(300, last.index)
            assertEquals("the last row's bottom", layout.viewportEndOffset - layout.afterContentPadding, last.offset + last.size)
            assertFalse(list.canScrollForward)
        }
        fun assertAtTop() {
            assertEquals(0 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
            assertFalse(list.canScrollBackward)
        }
        touch { click(bottomRight) }
        assertAtEnd()
        touch { click(bottomLeft) }
        assertAtTop()
        // Close to an edge, where it glides all the way instead of starting nearer.
        touch { swipe(center, center - Offset(0f, 150f), 400) }
        assertTrue("the drag did not scroll", list.canScrollBackward)
        touch { click(bottomLeft) }
        assertAtTop()
        touch { click(bottomRight) }
        touch { swipe(center, center + Offset(0f, 150f), 400) }
        assertTrue("the drag did not scroll", list.canScrollForward)
        touch { click(bottomRight) }
        assertAtEnd()
    }

    @Test
    fun aGridGoesToItsEndAndTop() {
        val grid = LazyGridState()
        show {
            OverflowLazyVerticalGrid(Modifier.size(300.dp, 400.dp).testTag("frame"), state = grid, columns = GridCells.Fixed(3)) {
                items(500) { Text("cell $it", Modifier.height((30 + it * 13 % 90).dp)) }
            }
        }
        touch { click(bottomRight) }
        assertFalse(grid.canScrollForward)
        assertEquals(499, grid.layoutInfo.visibleItemsInfo.last().index)
        touch { click(bottomLeft) }
        assertFalse(grid.canScrollBackward)
    }

    private var pressed = 0
    private var held = 0

    /** Too low for a strip, so the label lies over the button that fills it. */
    private fun showLabelOverAButton(scroll: ScrollState) = show {
        Box(Modifier.size(300.dp, 60.dp).testTag("frame").verticalScrollWithIndicators(scroll)) {
            Box(Modifier.fillMaxWidth().height(400.dp).combinedClickable(onLongClick = { held++ }) { pressed++ })
        }
    }

    @Test
    fun aLabelOverAButtonDoesNotPressTheButton() {
        val scroll = ScrollState(0)
        showLabelOverAButton(scroll)
        touch { click(bottomRight) }
        assertEquals("the button under the label was pressed", 0, pressed)
        assertEquals(scroll.maxValue, scroll.value)
        touch { click(topRight) }
        assertEquals("the button under the label was pressed", 0, pressed)
        assertEquals(0, scroll.value)
    }

    /** The words covered half the width of a list hardly higher than a row, and with it the button at the end of each row. */
    @Test
    fun aListTooLowForAStripLeavesTheButtonsOfItsRowsFree() {
        val scroll = ScrollState(0)
        show {
            Column(Modifier.testTag("frame").fillMaxWidth().height(48.dp).verticalScrollWithIndicators(scroll)) {
                repeat(20) { row ->
                    Box(Modifier.fillMaxWidth().height(48.dp).padding(end = 12.dp), contentAlignment = Alignment.CenterEnd) {
                        Box(Modifier.size(48.dp).testTag("more $row").clickable { pressed++ })
                    }
                }
            }
        }
        touch("more 0") { click() }
        assertEquals("beside More below", 1, pressed)
        compose.onNodeWithTag("more 5").performScrollTo()
        touch("more 5") { click() }
        assertEquals("beside More above and More below", 2, pressed)
        touch { click(bottomRight) }
        assertEquals("the arrow still goes to the end", scroll.maxValue, scroll.value)
    }

    @Test
    fun aTapBesideTheLabelAndALongPressOnItReachTheContent() {
        val scroll = ScrollState(0)
        showLabelOverAButton(scroll)
        touch { click(bottomLeft) }
        // No "More above" is shown at the top, so its place is the button's.
        touch { click(topRight) }
        assertEquals(2, pressed)
        touch { longClick(bottomRight) }
        assertEquals(1, held)
        assertEquals("only a tap on the label jumps", 0, scroll.value)
    }

    /** Drags [by] px from [from] and holds still at the end, so that no fling adds to it. */
    private fun TouchInjectionScope.drag(from: Offset, by: Float) {
        down(from)
        repeat(10) { moveBy(Offset(0f, by / 10)) }
        repeat(10) { advanceEventTime(50); move() }
        up()
    }

    @Test
    fun aDragFromALabelScrollsAsFarAsTheFingerGoes() {
        val scroll = ScrollState(0)
        showColumn(scroll)
        // Low on the label and high on it, where the list itself still takes some of the touches.
        for (up in listOf(4f, 10f, 20f, 24f)) {
            scroll.goTo(0)
            var slop = 0f
            touch { slop = viewConfiguration.touchSlop; drag(Offset(width - 10f, height - up), -200f) }
            assertEquals("from $up px above the bottom", 200f - slop, scroll.value.toFloat(), 2f)
            touch { drag(Offset(width - 10f, height - up), 100f) }
            assertEquals("and back", 100f, scroll.value.toFloat(), 2f)
        }
    }

    /** The strip is the label's whole width, not just the words: a drag from beside them scrolls too. */
    @Test
    fun aDragFromTheStripBesideTheLabelScrolls() {
        val scroll = ScrollState(0)
        showColumn(scroll)
        var slop = 0f
        touch { slop = viewConfiguration.touchSlop; drag(Offset(centerX, height - 2f), -200f) }
        assertEquals(200f - slop, scroll.value.toFloat(), 2f)
    }

    @Test
    fun aFlingFromALabelRunsOn() {
        val scroll = ScrollState(0)
        showColumn(scroll)
        for (up in listOf(4f, 10f, 20f, 24f)) {
            scroll.goTo(0)
            touch { Offset(width - 10f, height - up).let { swipe(it, it - Offset(0f, 200f), 150) } }
            assertTrue("stopped with the finger, at ${scroll.value}, from $up", scroll.value > 250)
            assertTrue("jumped to the end", scroll.value < scroll.maxValue)
        }
    }

    @Test
    fun aDragFromALabelOverContentScrolls() {
        val scroll = ScrollState(0)
        showLabelOverAButton(scroll)
        touch { swipe(bottomRight, bottomRight - Offset(0f, 45f), 500) }
        assertTrue("did not scroll", scroll.value > 0)
        assertTrue("jumped to the end", scroll.value < scroll.maxValue)
        assertEquals(0, pressed)
    }

    @Test
    fun onlyTheScrollerWhoseLabelWasTappedMoves() {
        val outer = ScrollState(0)
        val inner = ScrollState(0)
        show {
            Column(Modifier.size(300.dp, 600.dp).testTag("outer").verticalScrollWithIndicators(outer)) {
                Column(Modifier.size(300.dp, 300.dp).testTag("inner").verticalScrollWithIndicators(inner)) {
                    repeat(100) { Text("row $it", Modifier.height(48.dp)) }
                }
                repeat(100) { Text("more $it", Modifier.height(48.dp)) }
            }
        }
        touch("inner") { click(bottomRight) }
        assertEquals(inner.maxValue, inner.value)
        assertEquals(0, outer.value)
        inner.goTo(500)
        touch("outer") { click(bottomRight) }
        assertEquals(outer.maxValue, outer.value)
        assertEquals(500, inner.value)
    }

    @Test
    fun aFingerStopsItOnTheWay() {
        val scroll = ScrollState(0)
        showColumn(scroll)
        compose.mainClock.autoAdvance = false
        touchOnly { click(bottomRight) }
        repeat(6) { compose.mainClock.advanceTimeByFrame() }
        touchOnly { down(center) }
        compose.mainClock.advanceTimeByFrame()
        val stopped = scroll.value
        assertTrue("it was not under way: $stopped", stopped in 1 until scroll.maxValue)
        compose.mainClock.advanceTimeBy(1000)
        assertEquals(stopped, scroll.value)
        touchOnly { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(stopped, scroll.value)
    }

    @Test
    fun followedOutputFollowsAgainFromMoreBelowAndStopsAtMoreAbove() {
        lateinit var scroll: ScrollState
        var lines by mutableStateOf(100)
        show {
            scroll = rememberTailFollowingScrollState()
            Column(Modifier.size(300.dp, 400.dp).testTag("frame").verticalScrollWithIndicators(scroll)) {
                Text((1..lines).joinToString("\n") { "line $it" })
            }
        }
        // A chunk in every frame from the tap on, as a fast command streams.
        fun tapWhileStreaming(where: TouchInjectionScope.() -> Offset) {
            compose.mainClock.autoAdvance = false
            touchOnly { click(where()) }
            repeat(60) { lines += 3; compose.mainClock.advanceTimeByFrame() }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            lines += 50
            compose.waitForIdle()
        }
        assertEquals("it follows to begin with", scroll.maxValue, scroll.value)
        tapWhileStreaming { bottomLeft }
        assertEquals("More above stays at the top", 0, scroll.value)
        tapWhileStreaming { bottomRight }
        assertEquals("More below follows again", scroll.maxValue, scroll.value)
    }

    @Test
    fun aFollowedListFollowsAgainFromMoreBelowAndStopsAtMoreAbove() {
        lateinit var list: LazyListState
        var rows by mutableStateOf((1..100).toList())
        show {
            list = rememberTailFollowingLazyListState(rows)
            OverflowLazyColumn(Modifier.size(300.dp, 400.dp).testTag("frame"), state = list) {
                items(rows) { Text("line $it", Modifier.height((20 + it * 7 % 60).dp)) }
            }
        }
        fun arrive() {
            repeat(5) {
                rows = rows + (rows.size + 1..rows.size + 10)
                compose.waitForIdle()
            }
        }
        assertFalse("it follows to begin with", list.canScrollForward)
        touch { click(bottomLeft) }
        arrive()
        assertFalse("More above stays at the top", list.canScrollBackward)
        touch { click(bottomRight) }
        assertFalse(list.canScrollForward)
        arrive()
        assertFalse("More below follows again", list.canScrollForward)
    }

    private fun showRow(scroll: ScrollState, direction: LayoutDirection) = show {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            Row(Modifier.size(300.dp, 48.dp).testTag("frame").horizontalScrollWithIndicators(scroll)) {
                repeat(60) { Box(Modifier.size(80.dp, 48.dp).clickable { pressed++ }) { Text("tab $it") } }
            }
        }
    }

    private fun assertRowGoes(direction: LayoutDirection, end: TouchInjectionScope.() -> Offset, start: TouchInjectionScope.() -> Offset) {
        val scroll = ScrollState(0)
        showRow(scroll, direction)
        touch { click(end()) }
        assertEquals("to the end", scroll.maxValue, scroll.value)
        touch { click(start()) }
        assertEquals("to the start", 0, scroll.value)
        assertEquals("a tab under the label was pressed", 0, pressed)
    }

    @Test
    fun aRowGoesToItsRightEndAndBack() = assertRowGoes(LayoutDirection.Ltr, { bottomRight }, { bottomLeft })

    @Test
    fun aRightToLeftRowGoesToItsLeftEndAndBack() = assertRowGoes(LayoutDirection.Rtl, { bottomLeft }, { bottomRight })

    /** The two arrows stand side by side in the strip after the content: left arrow, right arrow. */
    @Test
    fun theArrowsOfATabRowWorkInBothDirections() {
        var direction by mutableStateOf(LayoutDirection.Ltr)
        val scroll = ScrollState(0)
        show {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Row(Modifier.size(300.dp, 48.dp).testTag("frame").horizontalScrollWithIndicators(scroll, arrowStrip = true)) {
                    repeat(60) { Box(Modifier.size(80.dp, 48.dp)) }
                }
            }
        }
        // Near the top of the strip: its whole height is the arrow's.
        touch { click(Offset(width - 8.dp.toPx(), 4.dp.toPx())) }
        assertEquals("right arrow, to the end", scroll.maxValue, scroll.value)
        touch { click(Offset(width - 30.dp.toPx(), centerY)) }
        assertEquals("left arrow, to the start", 0, scroll.value)
        direction = LayoutDirection.Rtl
        compose.waitForIdle()
        touch { click(Offset(8.dp.toPx(), centerY)) }
        assertEquals("left arrow, to the end", scroll.maxValue, scroll.value)
        touch { click(Offset(30.dp.toPx(), centerY)) }
        assertEquals("right arrow, to the start", 0, scroll.value)
    }

    @Test
    fun aLazyRowGoesToItsEnd() {
        val list = LazyListState()
        show {
            OverflowLazyRow(Modifier.size(300.dp, 48.dp).testTag("frame"), state = list) {
                items(200) { Text("$it", Modifier.width((20 + it * 11 % 200).dp)) }
            }
        }
        touch { click(centerRight - Offset(inset, 0f)) }
        assertFalse(list.canScrollForward)
        // Both arrows are in the strip after the content, the left one first.
        touch { click(centerRight - Offset(30.dp.toPx(), 0f)) }
        assertFalse(list.canScrollBackward)
    }

    /** waitForIdle does not return while a screen keeps drawing. */
    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun aDialogComesToRestAfterTheTap() {
        val scroll = ScrollState(0)
        show {
            AlertDialog(
                onDismissRequest = {},
                confirmButton = {},
                text = {
                    Column(Modifier.testTag("frame").verticalScrollWithIndicators(scroll)) {
                        repeat(20) { Text("A line long enough to wrap differently at each width. ".repeat(4)) }
                    }
                },
            )
        }
        touch { click(bottomRight) }
        assertTrue(scroll.maxValue > 0)
        assertEquals(scroll.maxValue, scroll.value)
        compose.mainClock.autoAdvance = false
        repeat(30) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(scroll.maxValue, scroll.value)
    }

    @Test
    fun talkBackGetsActionsOnlyForWhatIsThereAndNoButton() {
        val scroll = ScrollState(0)
        showColumn(scroll)
        fun config() = compose.onNodeWithTag("frame").fetchSemanticsNode().config
        fun actions() = config().getOrNull(SemanticsActions.CustomActions).orEmpty()
        fun run(name: String) {
            compose.runOnUiThread { actions().single { it.label == name }.action() }
            compose.waitForIdle()
        }
        assertFalse("the list reads as a button", SemanticsActions.OnClick in config())
        assertEquals(listOf("Jump to bottom"), actions().map { it.label })
        run("Jump to bottom")
        assertEquals(scroll.maxValue, scroll.value)
        assertEquals(listOf("Jump to top"), actions().map { it.label })
        run("Jump to top")
        assertEquals(0, scroll.value)
    }

    @Test
    fun aListThatFitsHasNoActions() {
        val list = LazyListState()
        show {
            OverflowLazyColumn(Modifier.size(300.dp, 400.dp).testTag("frame"), state = list) { items(3) { Text("row $it") } }
        }
        val config = compose.onNodeWithTag("frame").fetchSemanticsNode().config
        assertFalse(SemanticsActions.CustomActions in config)
    }
}

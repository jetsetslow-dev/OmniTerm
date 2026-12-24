package com.jetsetslow.omniterm

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.OverflowLazyColumn
import com.jetsetslow.omniterm.ui.horizontalScrollWithIndicators
import com.jetsetslow.omniterm.ui.rememberTailFollowingLazyListState
import com.jetsetslow.omniterm.ui.scrollOverflowIndicators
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
 * The "More below / More above / More right" labels are drawn over a scrollable's edge. They used to
 * cover the content under them (a stack's Created date, its Edit and More buttons at font 1.8), so
 * they must take a strip of their own and leave the rest to the content.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class ScrollOverflowIndicatorsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /**
     * Measures what follows at each of [widths] in turn, as a dialog's window does in every frame, and
     * fails a screen that never stops asking for another measure: waiting for it to be idle would not end.
     */
    private fun Modifier.measuredAt(widths: List<Dp> = emptyList()): Modifier {
        var passes = 0
        return layout { measurable, constraints ->
            check(++passes < 200) { "the scroller asks for another measure without end" }
            val sizes = widths.map { constraints.copy(minWidth = 0, maxWidth = it.roundToPx()) }.ifEmpty { listOf(constraints) }
            val content = sizes.map(measurable::measure).last()
            layout(content.width, content.height) { content.place(0, 0) }
        }
    }

    /** What the list keeps for itself out of [frame] px: 0 when it fits, the label's strip when it scrolls. */
    private fun inset(frame: Int, viewportStart: Int, viewportEnd: Int) = frame - (viewportEnd - viewportStart)

    @Test
    fun theMoreBelowLabelTakesItsOwnSpace() {
        val list = LazyListState()
        var rows by mutableIntStateOf(20)
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.height(200.dp).testTag("frame")) {
                    OverflowLazyColumn(Modifier.fillMaxSize().testTag("list"), state = list) {
                        items(rows) { Text("row $it", Modifier.height(48.dp)) }
                    }
                }
            }
        }
        compose.waitForIdle()
        val frame = compose.onNodeWithTag("frame").fetchSemanticsNode().size.height
        val below = inset(frame, list.layoutInfo.viewportStartOffset, list.layoutInfo.viewportEndOffset)
        assertTrue("the More below label covers the list's content", below > 0)
        assertTrue("the list gave up more than the label needs: $below px", below < frame / 2)
        // Content that fits has no label to make room for.
        rows = 2
        compose.waitForIdle()
        assertEquals(frame, list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset)
    }

    /** The strip is there from the start and stays, so the rows neither jump nor resize under the finger. */
    @Test
    fun theVisibleAreaKeepsItsSizeAndPlaceWhileScrolling() {
        val list = LazyListState()
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.height(200.dp).testTag("frame")) {
                    OverflowLazyColumn(Modifier.fillMaxSize().testTag("list"), state = list) {
                        items(20) { Text("row $it", Modifier.height(48.dp).testTag("row$it")) }
                    }
                }
            }
        }
        compose.waitForIdle()
        val frame = compose.onNodeWithTag("frame").fetchSemanticsNode().size.height
        val atTop = list.layoutInfo.viewportSize.height
        assertTrue("the labels have no strip of their own", atTop < frame)
        compose.onNodeWithTag("list").performScrollToIndex(10)
        compose.waitForIdle()
        assertEquals("the area changed size in the middle", atTop, list.layoutInfo.viewportSize.height)
        assertEquals("the area moved in the middle", 0.dp, compose.onNodeWithTag("row10").getUnclippedBoundsInRoot().top)
        compose.onNodeWithTag("list").performScrollToIndex(19)
        compose.waitForIdle()
        assertFalse(list.canScrollForward)
        assertEquals("the area changed size at the end", atTop, list.layoutInfo.viewportSize.height)
    }

    /** Content just short of the frame, which a strip would make overflow, gets none, not even before its first layout. */
    @Test
    fun aColumnThatJustFitsNeverGetsAStrip() {
        lateinit var scroll: ScrollState
        val heights = mutableListOf<Int>()
        var content by mutableIntStateOf(190)
        compose.setContent {
            scroll = rememberScrollState()
            MyApplicationTheme {
                Box(Modifier.heightIn(max = 200.dp)) {
                    Column(Modifier.onSizeChanged { heights += it.height }.verticalScrollWithIndicators(scroll).testTag("column")) {
                        Box(Modifier.size(100.dp, content.dp))
                    }
                }
            }
        }
        compose.waitForIdle()
        val fits = heights.last()
        assertEquals("it changed size after the first layout", listOf(fits), heights.distinct())
        assertEquals("a strip was taken from content that fits", 0, scroll.maxValue)
        // Longer content gets the strip; the same content again must lose it, not keep it because of it.
        content = 400
        compose.waitForIdle()
        assertTrue(scroll.viewportSize < fits * 200 / 190)
        content = 190
        compose.waitForIdle()
        assertEquals("the strip stayed although the content fits again", 0, scroll.maxValue)
        assertEquals(fits, heights.last())
    }

    /** Content that fits has nothing to scroll: it announces no scroll state, not an empty one. */
    @Test
    fun contentThatFitsAnnouncesNoScrollState() {
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.height(200.dp)) {
                    Column(Modifier.verticalScrollWithIndicators(rememberScrollState()).testTag("column")) {
                        Text("one line")
                    }
                }
            }
        }
        compose.waitForIdle()
        val node = compose.onNodeWithTag("column").fetchSemanticsNode()
        assertFalse(
            "a fitting column announces a scroll state",
            node.config.contains(SemanticsProperties.StateDescription),
        )
    }

    /** A box too small to give up a strip keeps its size; the labels go over its edges. */
    @Test
    fun aSmallBoxKeepsItsWholeHeight() {
        val list = LazyListState()
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.height(48.dp).testTag("frame")) {
                    OverflowLazyColumn(Modifier.fillMaxSize(), state = list) { items(20) { Text("row $it", Modifier.height(24.dp)) } }
                }
            }
        }
        compose.waitForIdle()
        assertTrue(list.canScrollForward)
        assertEquals(compose.onNodeWithTag("frame").fetchSemanticsNode().size.height, list.layoutInfo.viewportSize.height)
    }

    /** The strip takes room only after the list has overflowed; the newest line must still be the one shown. */
    @Test
    fun aFollowedListStillShowsItsLastLineOnceTheStripIsThere() {
        lateinit var list: LazyListState
        var lines by mutableStateOf(List(3) { "line $it" })
        compose.setContent {
            list = rememberTailFollowingLazyListState(lines)
            MyApplicationTheme {
                Box(Modifier.height(200.dp).testTag("frame")) {
                    OverflowLazyColumn(Modifier.fillMaxSize(), state = list) {
                        items(lines) { Text(it, Modifier.height(20.dp)) }
                    }
                }
            }
        }
        for (count in listOf(30, 31, 60)) {
            lines = List(count) { "line $it" }
            compose.waitForIdle()
            assertTrue(list.layoutInfo.viewportSize.height < compose.onNodeWithTag("frame").fetchSemanticsNode().size.height)
            assertFalse("the last of $count lines is out of sight", list.canScrollForward)
        }
    }

    /** Words would take half of a narrow row: a plain row keeps its width, one that asks for it gets a narrow strip. */
    @Test
    fun aRowGivesUpRoomOnlyForTheArrowStrip() {
        lateinit var plain: ScrollState
        lateinit var withStrip: ScrollState
        compose.setContent {
            plain = rememberScrollState()
            withStrip = rememberScrollState()
            MyApplicationTheme {
                Column(Modifier.width(200.dp).testTag("frame")) {
                    Row(Modifier.fillMaxWidth().horizontalScrollWithIndicators(plain)) { Box(Modifier.size(600.dp, 48.dp)) }
                    Row(Modifier.fillMaxWidth().horizontalScrollWithIndicators(withStrip, arrowStrip = true)) { Box(Modifier.size(600.dp, 48.dp)) }
                }
            }
        }
        compose.waitForIdle()
        val frame = compose.onNodeWithTag("frame").fetchSemanticsNode().size.width
        assertEquals(frame, plain.viewportSize)
        val atStart = withStrip.viewportSize
        assertTrue("the arrows cover the row's content", atStart < frame)
        assertTrue("the arrows take ${frame - atStart} of $frame px", (frame - atStart) * 4 < frame)
        compose.runOnUiThread { runBlocking { withStrip.scrollTo(withStrip.maxValue / 2) } }
        compose.waitForIdle()
        assertEquals("the row changed size in the middle", atStart, withStrip.viewportSize)
    }

    /** The two widths want different answers; the one shown, measured last, is the one that counts. */
    @Test
    fun aScrollerMeasuredAtTwoWidthsEveryFrameComesToRest() {
        lateinit var scroll: ScrollState
        var atFullWidth by mutableIntStateOf(190)
        compose.setContent {
            scroll = rememberScrollState()
            MyApplicationTheme {
                Box(Modifier.heightIn(max = 200.dp)) {
                    Column(remember { Modifier.measuredAt(listOf(150.dp, 300.dp)) }.verticalScrollWithIndicators(scroll)) {
                        Box(
                            Modifier.layout { measurable, constraints ->
                                val height = if (constraints.maxWidth < 300.dp.roundToPx()) 600.dp else atFullWidth.dp
                                val box = measurable.measure(Constraints.fixed(100.dp.roundToPx(), height.roundToPx()))
                                layout(box.width, box.height) { box.place(0, 0) }
                            },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val fits = scroll.viewportSize
        assertEquals("a strip was taken from content that fits at the width shown", 0, scroll.maxValue)
        atFullWidth = 400
        compose.waitForIdle()
        assertTrue("content that scrolls has no strip", scroll.maxValue > 0 && scroll.viewportSize < fits)
        atFullWidth = 190
        compose.waitForIdle()
        assertEquals("the strip stayed although the content fits again", 0, scroll.maxValue)
    }

    /** In a real dialog it kept the screen drawing, and the battery draining, for as long as the dialog was open. */
    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun aDialogThatScrollsComesToRest() {
        lateinit var scroll: ScrollState
        compose.setContent {
            scroll = rememberScrollState()
            MyApplicationTheme {
                AlertDialog(
                    onDismissRequest = {},
                    confirmButton = {},
                    text = {
                        Column(remember { Modifier.measuredAt() }.verticalScrollWithIndicators(scroll)) {
                            repeat(20) { Text("A line long enough to wrap differently at each width. ".repeat(4)) }
                        }
                    },
                )
            }
        }
        compose.waitForIdle()
        assertTrue("the dialog's text does not scroll, so this shows nothing", scroll.maxValue > 0)
    }

    /** A tab row scrolls inside its own frame, which is not measured again when a tab's name grows. */
    @Test
    fun contentThatGrowsInsideAFrameOfFixedSizeGetsItsStrip() {
        lateinit var scroll: ScrollState
        var width by mutableIntStateOf(190)
        compose.setContent {
            scroll = rememberScrollState()
            MyApplicationTheme {
                Box(Modifier.size(200.dp, 48.dp).scrollOverflowIndicators(scroll, horizontal = true, arrowStrip = true)) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(scroll)) { Box(Modifier.size(width.dp, 48.dp)) }
                }
            }
        }
        compose.waitForIdle()
        val whole = scroll.viewportSize
        width = 600
        compose.waitForIdle()
        assertTrue("the arrows cover the content", scroll.viewportSize < whole)
        width = 190
        compose.waitForIdle()
        assertEquals("the strip stayed although the content fits again", whole, scroll.viewportSize)
    }
}

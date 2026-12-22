package com.jetsetslow.omniterm

import androidx.compose.foundation.ScrollState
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
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.OverflowLazyColumn
import com.jetsetslow.omniterm.ui.horizontalScrollWithIndicators
import com.jetsetslow.omniterm.ui.rememberTailFollowingLazyListState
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
}

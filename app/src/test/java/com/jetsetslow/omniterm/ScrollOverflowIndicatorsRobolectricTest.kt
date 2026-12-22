package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.OverflowLazyColumn
import com.jetsetslow.omniterm.ui.OverflowLazyRow
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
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

    @Test
    fun theMoreAboveLabelTakesItsOwnSpace() {
        val list = LazyListState()
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.height(200.dp)) {
                    OverflowLazyColumn(Modifier.fillMaxSize().testTag("list"), state = list) {
                        items(20) { Text("row $it", Modifier.height(48.dp).testTag("row$it")) }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals("nothing is above the top yet", 0.dp, compose.onNodeWithTag("row0").getUnclippedBoundsInRoot().top)
        compose.onNodeWithTag("list").performScrollToIndex(10)
        compose.waitForIdle()
        val top = compose.onNodeWithTag("row10").getUnclippedBoundsInRoot().top
        assertTrue("the More above label covers the list's content", top > 0.dp)
    }

    @Test
    fun theMoreRightLabelTakesItsOwnSpace() {
        val row = LazyListState()
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.width(200.dp).height(80.dp).testTag("frame")) {
                    OverflowLazyRow(Modifier.fillMaxSize().testTag("row"), state = row) {
                        items(10) { Text("chip $it", Modifier.width(80.dp).testTag("chip$it")) }
                    }
                }
            }
        }
        compose.waitForIdle()
        val frame = compose.onNodeWithTag("frame").fetchSemanticsNode().size.width
        val right = inset(frame, row.layoutInfo.viewportStartOffset, row.layoutInfo.viewportEndOffset)
        assertTrue("the More right label covers the row's content", right > 0)
        assertTrue("the row gave up more than the label needs: $right px", right < frame / 2)
        compose.onNodeWithTag("row").performScrollToIndex(5)
        compose.waitForIdle()
        val left = compose.onNodeWithTag("chip5").getUnclippedBoundsInRoot().left
        assertTrue("the More left label covers the row's content", left > 0.dp)
    }
}

package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.EditorPager
import com.jetsetslow.omniterm.ui.EditorTabRow
import com.jetsetslow.omniterm.ui.LocalSwipeMotion
import com.jetsetslow.omniterm.ui.SubtabPager
import com.jetsetslow.omniterm.ui.rememberEditorPages
import com.jetsetslow.omniterm.ui.rememberSubtabPages
import com.jetsetslow.omniterm.ui.rememberSwipeMotion
import com.jetsetslow.omniterm.ui.swipeTabs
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
import kotlin.math.abs

/** An editor's tabs slide on a tap as a screen's do, and leave the swipe to the screen they are shown over. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
class EditorPagesRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private var editorOpen by mutableStateOf(true)
    private var editorTab by mutableIntStateOf(0)
    private var screenTab by mutableIntStateOf(0)

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** A screen with two subtabs; its first page holds an editor whose tabs are 300 dp and 100 dp tall. */
    private fun show() {
        compose.setContent {
            MyApplicationTheme {
                val swipe = rememberSwipeMotion()
                Box(Modifier.fillMaxSize().swipeTabs(swipe).testTag("area")) {
                    CompositionLocalProvider(LocalSwipeMotion provides swipe) {
                        val screen = rememberSubtabPages(screenTab, 2) { screenTab = it }
                        SubtabPager(screen, Modifier.fillMaxSize()) { page -> if (page == 0 && editorOpen) Editor() else Text("Page $page") }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun Editor() {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            val pages = rememberEditorPages(editorTab, 2) { editorTab = it }
            EditorTabRow(pages, labels = listOf("One", "Two"), flagged = emptySet(), tags = listOf("tab0", "tab1"))
            EditorPager(pages, spacing = 0.dp) { tab ->
                Box(Modifier.fillMaxWidth().height(if (tab == 0) 300.dp else 100.dp).testTag("page$tab"))
            }
            Box(Modifier.fillMaxWidth().height(20.dp).testTag("below"))
        }
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun aTappedTabSlidesInAndTheFormShrinksWithoutAJump() {
        show()
        val start = bounds("below").top
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("tab1").performClick()
        val left = mutableListOf<Float>()
        val below = mutableListOf(start)
        repeat(60) {
            compose.mainClock.advanceTimeBy(16)
            if (it < 15) {
                compose.onAllNodes(hasTestTag("page1")).fetchSemanticsNodes().firstOrNull()?.let { page -> left += page.positionInRoot.x }
            }
            below += bounds("below").top
        }
        assertTrue("the second page slides in from the right: $left", left.size >= 5 && left.zipWithNext().all { (a, b) -> b <= a } && left.first() > left.last())
        val end = start - with(compose.density) { 200.dp.toPx() }
        assertEquals("the form ends as tall as its second tab: $below", end, below.last(), 1f)
        val step = below.zipWithNext().maxOf { (a, b) -> abs(a - b) }
        assertTrue("no jump of $step px in one frame: $below", step < (start - end) / 2)
    }

    @Test
    fun aSwipeOverTheEditorMovesTheScreenAndNotTheEditor() {
        show()
        swipeLeft()
        assertEquals("the editor's tab", 0, editorTab)
        assertEquals("the screen's page", 1, screenTab)
    }

    @Test
    fun theScreenStillSwipesOnceTheEditorIsClosed() {
        show()
        compose.runOnIdle { editorOpen = false }
        compose.waitForIdle()
        swipeLeft()
        assertEquals("the screen's page", 1, screenTab)
    }

    private fun swipeLeft() {
        compose.onNodeWithTag("area").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(-width / 14f, 0f), delayMillis = 16) }
            up()
        }
        compose.waitForIdle()
    }
}

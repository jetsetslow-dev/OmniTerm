package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import com.jetsetslow.omniterm.ui.LocalSwipeMotion
import com.jetsetslow.omniterm.ui.SUBTAB_INDICATOR_TAG
import com.jetsetslow.omniterm.ui.ScreenSwipeHost
import com.jetsetslow.omniterm.ui.SubtabLabel
import com.jetsetslow.omniterm.ui.SubtabPager
import com.jetsetslow.omniterm.ui.SubtabPages
import com.jetsetslow.omniterm.ui.SubtabRow
import com.jetsetslow.omniterm.ui.SwipeMotion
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

/**
 * Swiping between tabs moves with the finger and settles, on every screen (they share these
 * components). The old gesture waited for 96 dp and switched in one frame: nothing moved while the
 * finger did, and a tapped tab's page cut in as abruptly. The page curves are the motion table's: a
 * release settles fast-then-slow (emphasized decelerate), a tap slides on the standard curve, and a
 * jump across tabs fades through instead of sliding past every page.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
class SwipePagesRobolectricTest {
    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private enum class Place { Tabs, Next }

    private var place by mutableStateOf(Place.Tabs)
    private var selected by mutableIntStateOf(0)
    private lateinit var pages: SubtabPages
    private lateinit var motion: SwipeMotion

    private val position get() = pages.pager.currentPage + pages.pager.currentPageOffsetFraction

    private fun show(start: Int = 0, rtl: Boolean = false) {
        selected = start
        composeRule.setContent {
            MyApplicationTheme {
              CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                val swipe = rememberSwipeMotion()
                motion = swipe
                swipe.screenTarget = { forward -> if (forward && place == Place.Tabs) Place.Next else if (!forward && place == Place.Next) Place.Tabs else null }
                swipe.leaveScreen = { forward -> place = if (forward) Place.Next else Place.Tabs }
                Box(Modifier.fillMaxSize().swipeTabs(swipe).testTag("area")) {
                    CompositionLocalProvider(LocalSwipeMotion provides swipe) {
                        ScreenSwipeHost(place, swipe) { shown ->
                            if (shown == Place.Tabs) {
                                val tabPages = rememberSubtabPages(selected, PAGES) { selected = it }
                                pages = tabPages
                                Column(Modifier.fillMaxSize().testTag("screen.tabs")) {
                                    SubtabRow(tabPages) {
                                        repeat(PAGES) { index ->
                                            Tab(selected = selected == index, onClick = { selected = index }, modifier = Modifier.testTag("tab$index")) {
                                                Text("Tab $index")
                                            }
                                        }
                                    }
                                    SubtabPager(tabPages, Modifier.fillMaxSize()) { index -> Box(Modifier.fillMaxSize().testTag("page$index")) }
                                }
                            } else {
                                Box(Modifier.fillMaxSize().testTag("screen.next"))
                            }
                        }
                    }
                }
              }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
    }

    /** Drags the finger [steps] times by [dx] px, [gapMs] apart (a long gap leaves no fling). */
    private fun drag(dx: Float, steps: Int, gapMs: Long, lift: Boolean = true) {
        composeRule.onNodeWithTag("area").performTouchInput {
            down(center)
            repeat(steps) { moveBy(Offset(dx, 0f), delayMillis = gapMs) }
            if (lift) up()
        }
    }

    private fun frames(ms: Long) = composeRule.mainClock.advanceTimeBy(ms)

    private fun bounds(tag: String) = composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** The line under the tabs is centred under tab [index]. */
    private fun assertIndicatorUnder(index: Int) {
        val line = bounds(SUBTAB_INDICATOR_TAG)
        val tab = bounds("tab$index")
        assertTrue("the line ($line) is under tab $index ($tab)", abs(line.center.x - tab.center.x) < 2f)
    }

    /**
     * Steps frame by frame while the pages move from [from] to [to]; returns the share of the way
     * covered at each frame from the first that moved, until they arrive.
     */
    private fun travel(from: Float, to: Float): List<Float> {
        val shares = mutableListOf<Float>()
        repeat(60) {
            frames(16)
            val share = (position - from) / (to - from)
            if (share > 0.0001f || shares.isNotEmpty()) shares += share
            if (share > 0.9999f) return shares
        }
        return shares
    }

    /** Two long names at a large font: the row scrolls and each keeps its one line; short names share the width. */
    @Test
    fun aRowWhoseNamesDoNotFitScrollsInsteadOfSplittingThem() {
        var names by mutableStateOf(listOf("Quick scripts", "Fleet commands"))
        composeRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(240.dp)) {
                        SubtabRow(rememberSubtabPages(selected, 2) { selected = it }, scrollableWhenOverflow = true) {
                            names.forEachIndexed { index, name ->
                                Tab(selected = selected == index, onClick = { selected = index }) { SubtabLabel(name) }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)

        names = listOf("One", "Two")
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(0)
    }

    @Test
    fun theNextPageFollowsTheFingerAndSettlesFastThenSlowWhenLetGo() {
        show()
        drag(dx = -30f, steps = 4, gapMs = 16, lift = false)
        frames(16)
        val held = position
        assertTrue("the page moves with the finger, not after it: at $held", held in 0.15f..0.45f)
        assertTrue("the next page is already in view", composeRule.onAllNodesWithTag("page1").fetchSemanticsNodes().isNotEmpty())
        assertEquals("the indicator is under the pages", held, pages.indicatorPosition, 0.001f)
        assertEquals("nothing is chosen while the finger is down", 0, selected)

        composeRule.onNodeWithTag("area").performTouchInput { up() }
        assertEquals("a fling chooses the next page as soon as the finger lifts", 1, selected)
        val settle = travel(held, 1f)
        // One frame (16 ms) in, emphasized decelerate has covered 46% of the way; the standard curve 3%.
        assertTrue("it settles fast, then slows: $settle", settle.first() in 0.3f..0.7f)
        assertTrue("in 300 ms: ${settle.size} frames", settle.size in 17..20)
        assertEquals(1f, position, 0.001f)
    }

    @Test
    fun aShortSlowSwipeGoesBackSmoothly() {
        show()
        drag(dx = -25f, steps = 3, gapMs = 200)
        val released = position
        assertTrue("moved at all: $released", released > 0.1f)
        frames(48)
        assertTrue("on its way back, not snapped: ${position}", position in 0.001f..released - 0.01f)
        frames(400)
        assertEquals(0f, position, 0.001f)
        assertEquals(0, selected)
    }

    @Test
    fun aTappedTabSlidesItsPageInAndTheIndicatorMovesWithIt() {
        show()
        composeRule.onNodeWithTag("tab1").performClick()
        frames(16)
        val slide = mutableListOf<Float>()
        var indicatorFollows = true
        repeat(40) {
            frames(16)
            if (position > 0.0001f && position < 0.9999f && abs(pages.indicatorPosition - position) > 0.001f) indicatorFollows = false
            if (position > 0.0001f && (slide.isEmpty() || slide.last() < 0.9999f)) slide += position
        }
        // One frame in, the standard curve has covered 3% of the way (a release's curve 46%); not a cut.
        assertTrue("the page slides on the standard curve: $slide", slide.first() in 0.005f..0.2f)
        assertTrue("in 300 ms: ${slide.size} frames", slide.size in 17..20)
        assertTrue("the indicator travels with the page", indicatorFollows)
        assertEquals(1f, position, 0.001f)
        assertIndicatorUnder(1)
    }

    @Test
    fun aJumpAcrossSeveralTabsFadesThroughWithoutSlidingPastThePagesBetween() {
        show()
        var faded = false
        var slidPast = false
        composeRule.onNodeWithTag("tab3").performClick()
        repeat(30) {
            frames(16)
            if (pages.alpha < 0.1f) faded = true
            if (position > 0.01f && position < 2.99f) slidPast = true
            if (composeRule.onAllNodesWithTag("page1").fetchSemanticsNodes().isNotEmpty()) slidPast = true
        }
        assertTrue("the pages fade out before the jump", faded)
        assertTrue("no page between was shown on the way", !slidPast)
        assertEquals(3f, position, 0.001f)
        assertEquals(1f, pages.alpha, 0.001f)
        assertEquals(3f, pages.indicatorPosition, 0.001f)
    }

    @Test
    fun pastTheLastSubtabTheWholeScreenFollowsTheFingerAndAFlingMovesToTheNextScreen() {
        show(start = PAGES - 1)
        drag(dx = -30f, steps = 4, gapMs = 16, lift = false)
        frames(16)
        assertEquals("the last page stays", (PAGES - 1).toFloat(), position, 0.001f)
        assertTrue("the screen moves with the finger: ${motion.screenOffset}", motion.screenOffset < -60f)

        composeRule.onNodeWithTag("area").performTouchInput { up() }
        // Robolectric's paused main looper delivers the screen change to the composition only when it
        // runs; a phone does it within the frame.
        Snapshot.sendApplyNotifications()
        frames(80)
        val next = composeRule.onNodeWithTag("screen.next").fetchSemanticsNode().boundsInRoot.left
        val width = composeRule.onNodeWithTag("area").fetchSemanticsNode().boundsInRoot.width
        assertTrue("the next screen slides in from the side: at $next of $width", next > 0f && next < width * 0.5f)
        frames(400)
        assertEquals(Place.Next, place)
        assertEquals(0f, composeRule.onNodeWithTag("screen.next").fetchSemanticsNode().boundsInRoot.left, 0.5f)
    }

    @Test
    fun aScreenPulledOnlyALittleComesBack() {
        show(start = PAGES - 1)
        drag(dx = -25f, steps = 3, gapMs = 200)
        val released = motion.screenOffset
        assertTrue("it moved: $released", released < -20f)
        frames(48)
        assertTrue("on its way back: ${motion.screenOffset}", motion.screenOffset > released && motion.screenOffset < 0f)
        frames(400)
        assertEquals(0f, motion.screenOffset, 0.5f)
        assertEquals(Place.Tabs, place)
        assertTrue(abs(position - (PAGES - 1)) < 0.001f)
    }

    @Test
    fun rightToLeftTheNextPageIsOnTheLeftAndFollowsAFingerMovingRight() {
        show(rtl = true)
        assertTrue("tab 1 is left of tab 0", bounds("tab1").right <= bounds("tab0").left + 1f)
        drag(dx = 30f, steps = 4, gapMs = 16, lift = false)
        frames(16)
        val held = position
        assertTrue("the next page comes in as the finger moves right: at $held", held in 0.15f..0.45f)
        assertTrue("the page moves right with the finger: ${bounds("page0").left}", bounds("page0").left > 30f)
        assertTrue("the next page comes in from the left", bounds("page1").right <= bounds("page0").left + 1f)
        composeRule.onNodeWithTag("area").performTouchInput { up() }
        assertEquals("a fling chooses the next page", 1, selected)
        frames(400)
        assertEquals(1f, position, 0.001f)
        assertIndicatorUnder(1)
    }

    @Test
    fun rightToLeftPastTheLastSubtabTheScreenMovesRightAndTheNextComesInFromTheLeft() {
        show(start = PAGES - 1, rtl = true)
        drag(dx = 30f, steps = 4, gapMs = 16, lift = false)
        frames(16)
        assertEquals("the last page stays", (PAGES - 1).toFloat(), position, 0.001f)
        assertTrue("the screen moves right with the finger: ${bounds("screen.tabs").left}", bounds("screen.tabs").left > 60f)

        composeRule.onNodeWithTag("area").performTouchInput { up() }
        Snapshot.sendApplyNotifications()
        frames(80)
        // Its position, not its bounds: those stop at the screen's edge.
        val next = composeRule.onNodeWithTag("screen.next").fetchSemanticsNode().positionInRoot.x
        val width = bounds("area").width
        assertTrue("the next screen slides in from the left: at $next of $width", next < 0f && next > -width * 0.5f)
        frames(400)
        assertEquals(Place.Next, place)
        assertEquals(0f, bounds("screen.next").left, 0.5f)
    }

    private companion object {
        const val PAGES = 4
    }
}

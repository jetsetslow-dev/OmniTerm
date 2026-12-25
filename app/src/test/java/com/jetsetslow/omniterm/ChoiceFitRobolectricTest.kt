package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.ChoiceRow
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.FleetTargetPicker
import com.jetsetslow.omniterm.ui.FleetTargets
import com.jetsetslow.omniterm.ui.MenuAction
import com.jetsetslow.omniterm.ui.MenuGroup
import com.jetsetslow.omniterm.ui.SelectionBar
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

/** A choice and its name stay readable on a narrow screen and with large text: no word is split over two lines. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ChoiceFitRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aChoiceGoesUnderItsNameWhenLargeTextLeavesNoRoomBesideIt() {
        show(widthDp = 260, fontScale = 2f) {
            ChoiceRow("Notifications", "Running and failure", emptyList(), testTag = "choice")
        }
        assertNoSplitWord()
        val name = compose.onNodeWithText("Notifications").fetchSemanticsNode().boundsInRoot
        val choice = compose.onNodeWithTag("choice").fetchSemanticsNode().boundsInRoot
        assertTrue("the choice ($choice) overlaps its name ($name)", choice.top >= name.bottom)
    }

    @Test
    fun aChoiceStaysBesideItsNameWhereBothFit() {
        show(widthDp = 380, fontScale = 1f) {
            ChoiceRow("Notifications", "Failure", emptyList(), testTag = "choice")
        }
        assertNoSplitWord()
        val name = compose.onNodeWithText("Notifications").fetchSemanticsNode().boundsInRoot
        val choice = compose.onNodeWithTag("choice").fetchSemanticsNode().boundsInRoot
        assertTrue("the choice ($choice) is not beside its name ($name)", choice.left >= name.right && choice.top < name.bottom)
    }

    @Test
    fun theTargetPickerShowsAllThreeKindsWhole() {
        show(widthDp = 280, fontScale = 1f) {
            FleetTargetPicker(
                targets = FleetTargets(FleetTargetMode.Servers),
                onTargetsChange = {},
                srvList = emptyList(),
                profiles = emptyList(),
                groups = emptyList(),
                tags = emptyList(),
                offlinePicks = emptyList(),
                pickable = { true },
                onlineHosts = { it },
            )
        }
        assertNoSplitWord()
        val heights = listOf("servers", "groups", "tags").map {
            compose.onNodeWithTag("broadcast.targets.$it").fetchSemanticsNode().size.height
        }
        assertEquals("one kind is squeezed: $heights", 1, heights.distinct().size)
    }

    @Test
    fun theSelectionBarKeepsItsCountWholeWithLargeText() {
        show(widthDp = 260, fontScale = 2f) {
            SelectionBar(
                "1 selected",
                onClear = {},
                moreTag = "more",
                groups = listOf(MenuGroup(null, List(3) { MenuAction("Action $it", "action.$it", icon = Icons.Filled.Home) {} })),
            )
        }
        assertNoSplitWord()
        repeat(3) { compose.onNodeWithTag("action.$it").assertTouchWidthIsEqualTo(48.dp).assertIsDisplayed() }
    }

    private fun show(widthDp: Int, fontScale: Float, content: @Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = fontScale)) {
                    Box(Modifier.width(widthDp.dp).testTag("shown")) { content() }
                }
            }
        }
    }

    private fun assertNoSplitWord() {
        val texts = compose.onNodeWithTag("shown", useUnmergedTree = true).fetchSemanticsNode().textLayouts()
        assertTrue("no text was laid out", texts.isNotEmpty())
        val split = texts.filter { it.splitsAWord() || it.runsPastItsWidth() }.map { it.layoutInput.text.text }
        assertTrue("cut or split: $split", split.isEmpty())
    }
}

package com.jetsetslow.omniterm

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.EditorTabRow
import com.jetsetslow.omniterm.ui.OverflowDialogBody
import com.jetsetslow.omniterm.ui.OverflowLazyRow
import com.jetsetslow.omniterm.ui.horizontalScrollWithIndicators
import com.jetsetslow.omniterm.ui.rememberEditorPages
import com.jetsetslow.omniterm.ui.verticalScrollWithIndicators
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** At 320x470 dp with text at 1.8x: a dialog body and a tab row scroll, and the rail keeps its hint. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h470dp")
class LargeTextScrollRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun largeText() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        RuntimeEnvironment.setFontScale(1.8f)
    }

    /** The shared dialog body scrolls its content, and the hint is a state description, not a text node. */
    @Test
    fun theSharedDialogBodyScrollsToItsEnd() {
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.width(320.dp).height(200.dp)) {
                    OverflowDialogBody {
                        repeat(40) { Text("dialog row $it") }
                    }
                }
            }
        }

        compose.onNode(hasStateDescription("More below")).assertExists()
        compose.onNodeWithText("More below").assertDoesNotExist()
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        compose.onNode(hasStateDescription("More above")).assertExists()
    }

    /** The host editor's tab row scrolls when a name does not fit, instead of splitting the name. */
    @Test
    fun theEditorTabRowScrollsWhenANameDoesNotFit() {
        compose.setContent {
            MyApplicationTheme {
                EditorTabRow(
                    rememberEditorPages(selected = 0, pageCount = 4) {},
                    labels = listOf("Connection", "Credentials", "Terminal", "Advanced"),
                    flagged = emptySet(),
                    tags = listOf("editor.tab.0", "editor.tab.1", "editor.tab.2", "editor.tab.3"),
                )
            }
        }

        compose.onNode(hasStateDescription("More right")).assertExists()
        compose.onNodeWithTag("editor.tab.3").performScrollTo().assertIsDisplayed()
    }

    /** In the 82 dp rail "More below" is wider than the rail: only its arrow is drawn, the hint stays announced. */
    @Test
    fun theNarrowRailDrawsOnlyTheArrow() {
        var hintColor = Color.Unspecified
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                hintColor = MaterialTheme.colorScheme.secondaryContainer
                Box(
                    Modifier
                        .width(82.dp)
                        .height(240.dp)
                        .testTag("rail")
                        .verticalScrollWithIndicators(rememberScrollState()),
                ) {
                    Column { repeat(60) { Text("row $it") } }
                }
            }
        }

        compose.onNode(hasStateDescription("More below")).assertExists()
        val pixels = compose.onNodeWithTag("rail").captureToImage().toPixelMap()
        val row = pixels.height - 2
        val hint = (0 until pixels.width).filter { x -> near(pixels[x, row], hintColor) }
        val hintWidth = if (hint.isEmpty()) 0 else hint.max() - hint.min() + 1
        val limit = with(compose.density) { 40.dp.roundToPx() }
        assertTrue("the hint is $hintWidth px wide, wider than an arrow", hintWidth in 1..limit)
    }

    /** Sideways the words take most of a row: only the arrow is drawn, over the edge it points from. */
    @Test
    fun aSidewaysLabelDrawsOnlyItsArrow() {
        var hintColor = Color.Unspecified
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                hintColor = MaterialTheme.colorScheme.secondaryContainer
                Row(
                    Modifier
                        .width(200.dp)
                        .height(48.dp)
                        .testTag("row")
                        .horizontalScrollWithIndicators(rememberScrollState()),
                ) {
                    Box(Modifier.size(600.dp, 48.dp))
                }
            }
        }

        compose.onNode(hasStateDescription("More right")).assertExists()
        val pixels = compose.onNodeWithTag("row").captureToImage().toPixelMap()
        val row = pixels.height - 2
        val hint = (0 until pixels.width).filter { x -> near(pixels[x, row], hintColor) }
        val hintWidth = if (hint.isEmpty()) 0 else hint.max() - hint.min() + 1
        val limit = with(compose.density) { 40.dp.roundToPx() }
        assertTrue("the hint is $hintWidth px wide, wider than an arrow", hintWidth in 1..limit)
    }

    /** A chip under the arrow cannot be read or tapped: a lazy row keeps the arrows beside its chips. */
    @Test
    fun noChipOfALazyRowLiesUnderTheArrow() {
        var arrowColor = Color.Unspecified
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                arrowColor = MaterialTheme.colorScheme.secondaryContainer
                OverflowLazyRow(Modifier.width(320.dp).height(48.dp).testTag("chips")) {
                    items(20) { Box(Modifier.size(70.dp, 48.dp).clickable {}) }
                }
            }
        }
        val (arrow, covered) = compose.buttonsUnderScrollArrows(hasTestTag("chips"), arrowColor)
        assertTrue("no arrow is drawn, so this shows nothing", arrow != null)
        assertTrue("the arrow at $arrow lies on $covered", covered.isEmpty())
    }
}

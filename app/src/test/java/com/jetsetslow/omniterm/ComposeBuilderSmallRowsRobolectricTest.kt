package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.ComposeServiceDraft
import com.jetsetslow.omniterm.ui.ComposeStackDraft
import com.jetsetslow.omniterm.ui.TopLevelNetworkDraft
import com.jetsetslow.omniterm.ui.TopLevelVolumeDraft
import com.jetsetslow.omniterm.ui.ConfirmController
import com.jetsetslow.omniterm.ui.PodmanModifiersEditor
import com.jetsetslow.omniterm.ui.VisualEditor
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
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

/** The Compose Builder's rows on a 320 dp phone at text 2.0: text beside a control keeps room for both. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class ComposeBuilderSmallRowsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun largeText() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        RuntimeEnvironment.setFontScale(2.0f)
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { MyApplicationTheme { Box(Modifier.width(320.dp)) { content() } } }
        compose.waitForIdle()
    }

    /** The line count the text matching [what] is laid out with. */
    private fun linesOf(what: SemanticsMatcher): Int {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().forEach { node ->
            runCatching { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) }
        }
        return layouts.single().lineCount
    }

    @Test
    fun theCommentOutLabelKeepsItsRoomBesideTheSwitch() {
        show {
            VisualEditor(
                draft = ComposeStackDraft(services = mutableListOf(ComposeServiceDraft(serviceName = "web", image = "nginx", isExpanded = true))),
                confirm = ConfirmController(),
                onChange = {},
            )
        }
        val text = compose.onNodeWithText("Comment out", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val toggle = compose.onAllNodes(isToggleable(), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
        val needed = with(compose.density) { 6.dp.roundToPx() }
        assertTrue(
            "the switch at $toggle is ${(toggle.left - text.right) / compose.density.density} dp from the text at $text",
            toggle.left - text.right >= needed,
        )
        assertEquals("the label is one line", 1, linesOf(hasText("Comment out")))
    }

    @Test
    fun theKeepIdSwitchIsNotSqueezedByItsLabel() {
        show {
            PodmanModifiersEditor(
                draft = ComposeStackDraft(runtime = "podman", services = mutableListOf(ComposeServiceDraft(usernsMode = "keep-id"))),
                onChange = {},
            )
        }
        val text = compose.onNodeWithText("Rootless keep-ID mapping", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val toggle = compose.onAllNodes(isToggleable(), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        val needed = with(compose.density) { 48.dp.roundToPx() }
        assertTrue("the keep-ID switch is ${toggle.width / compose.density.density} dp wide, beside a $text", toggle.width >= needed)
    }

    /** Every text in the visual editor at 320 dp and text 2.0 keeps its words whole: none is cut or split. */
    @Test
    fun noTextInTheVisualEditorIsCutOrSplit() {
        val draft = ComposeStackDraft(
            runtime = "podman",
            services = mutableListOf(
                ComposeServiceDraft(
                    serviceName = "web",
                    image = "nginx",
                    isExpanded = true,
                    ports = mutableListOf("8080:80"),
                    environment = mutableListOf("NODE_ENV=production"),
                ),
            ),
            topVolumes = mutableListOf(TopLevelVolumeDraft(name = "data-volume", isCommentedOut = true)),
            topNetworks = mutableListOf(TopLevelNetworkDraft(name = "frontend-net", external = true)),
        )
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.width(320.dp).height(800.dp)) {
                    androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) {
                        VisualEditor(draft = draft, confirm = ConfirmController(), onChange = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        val layouts = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().textLayouts()
        assertTrue("no text was laid out", layouts.isNotEmpty())
        val bad = layouts.filter { it.splitsAWord() || it.isCut() || it.runsPastItsWidth() }
            .map { "'${it.layoutInput.text.text}' lines=${it.lineCount} split=${it.splitsAWord()} cut=${it.isCut()} pastWidth=${it.runsPastItsWidth()} size=${it.size} maxWidth=${it.layoutInput.constraints.maxWidth}" }
        assertTrue("cut or split texts: $bad", bad.isEmpty())
    }
}

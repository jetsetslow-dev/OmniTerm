package com.jetsetslow.omniterm

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.data.ServerEntity
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/**
 * Owner, 2026-12-21: "when long pressing a host selects it pressing the back button should unselect
 * it but currently it prompts to exit the app". Back with hosts selected clears the selection and
 * does not start the press-back-again-to-exit flow.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
class HostSelectionBackRobolectricTest {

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
    fun backClearsTheSelectionAndNeverStartsTheExitFlow() = withTheHostSelected {
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertFalse("selection mode is still on", model.isMultiSelectMode)
        assertTrue("hosts are still selected", model.selectedServerIdsForBulk.isEmpty())
        assertNull("Back showed the press-again-to-exit toast", ShadowToast.getLatestToast())
        assertEquals("exit dialog shown", 0, compose.onAllNodesWithText("Exit OmniTerm?").fetchSemanticsNodes().size)
    }

    /** Beside the count, the actions squeezed Group into a sliver with no room for its label. */
    @Test
    fun theSelectionBarGivesEveryActionRoomForItsLabel() = withTheHostSelected {
        listOf("bulk.edit", "bulk.test", "bulk.group").forEach { tag ->
            val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue("$tag is ${bounds.width} x ${bounds.height}", bounds.width > bounds.height)
        }
    }

    /**
     * In both flavours: the free Play build adds its plan banner, the ad and the limit note around this bar.
     * 320 dp wide: on a wider screen a dialog with a full-width text field never idles in Robolectric
     * (robolectric/robolectric#8460), with or without a scroll hint in it.
     */
    @Test
    @Config(qualifiers = "w320dp-h800dp")
    fun aTapOnBulkEditOpensItsDialog() = withTheHostSelected {
        compose.onNodeWithTag("bulk.edit").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("bulk.apply").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun withTheHostSelected(body: suspend HostsScreen.() -> Unit) = withHostsScreen(
        compose,
        ServerEntity(name = "select-me", host = "sel.invalid", username = "fixture"),
        RecordingShellTransport(),
    ) {
        withContext(main) {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.add(hostId)
        }
        compose.waitForIdle()
        body()
    }
}

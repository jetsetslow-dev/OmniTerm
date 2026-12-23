package com.jetsetslow.omniterm

import androidx.compose.ui.test.onRoot
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.ui.ImageCard
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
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
 * A row the runtime could not tag was shown as "<none>:<none>". It must read "Untagged" with the
 * short image ID, while the actions keep using the image's full ID.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class UntaggedImageCardRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private companion object {
        const val SHORT_ID = "6fec27c1b735"
        val FULL_ID = SHORT_ID + "0".repeat(52)
    }

    @Test
    fun anUntaggedImageIsNamedUntaggedWithItsShortId() {
        val image = SimDockerImage(id = FULL_ID, repository = "<none>", tag = "<none>", size = "12.8MB", created = "2 days ago")
        compose.setContent {
            MyApplicationTheme { ImageCard(image, updates = null, picked = null, onPick = {}, removeEnabled = true, onRemove = {}) }
        }
        compose.waitForIdle()
        val texts = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().textLayouts().map { it.layoutInput.text.text }
        assertTrue("named: $texts", texts.any { it == "Untagged · $SHORT_ID" })
        assertFalse("the raw placeholder is shown: $texts", texts.any { "<none>" in it })
        assertEquals("actions still target the full image ID", FULL_ID, RemoteCommands.dockerImageRemoveTarget(image))
    }

    /** An image whose tag moved on to a newer pull can still know its repository, which says more than an ID. */
    @Test
    fun anUntaggedImageOfAKnownRepositoryKeepsItsName() {
        val image = SimDockerImage(id = FULL_ID, repository = "nginx", tag = "<none>", size = "12.8MB", created = "2 days ago")
        compose.setContent {
            MyApplicationTheme { ImageCard(image, updates = null, picked = null, onPick = {}, removeEnabled = true, onRemove = {}) }
        }
        compose.waitForIdle()
        val texts = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().textLayouts().map { it.layoutInput.text.text }
        assertTrue("named: $texts", texts.any { it == "Untagged · nginx" })
    }
}

package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.INFO_HINT_TAG
import com.jetsetslow.omniterm.ui.InfoHint
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Owner, 2026-12-01: "attach in control mode has a little i next to it tapping it does nothing
 * ideally it should give the expansion of what it does". The "i" opened its text only on a long
 * press, as a tooltip; a tap now opens it, on a target a finger can hit.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class InfoHintRobolectricTest {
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
    fun aTapOpensTheExplanationAndCloseClosesIt() {
        compose.setContent { MyApplicationTheme(darkTheme = false) { InfoHint(title = TITLE, text = TEXT) } }
        check(compose.onAllNodesWithText(TEXT).fetchSemanticsNodes().isEmpty()) { "the text shows before the tap" }

        compose.onNodeWithTag(INFO_HINT_TAG).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(TEXT).assertExists()
        compose.onNodeWithText(TITLE).assertExists()

        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        check(compose.onAllNodesWithText(TEXT).fetchSemanticsNodes().isEmpty()) { "Close left the text open" }
    }

    private companion object {
        const val TITLE = "Attach in control mode"
        const val TEXT = "Keeps every line of output, so you can scroll back, search and copy all of it in OmniTerm."
    }
}

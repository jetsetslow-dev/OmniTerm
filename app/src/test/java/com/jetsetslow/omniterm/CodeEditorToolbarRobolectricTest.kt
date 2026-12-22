package com.jetsetslow.omniterm

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.ui.CodeEditor
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.io.File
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
 * The editor toolbar while find is open: wrap and go-to-line leave the screen, and the find
 * toggle no longer turns into a second Close beside the find bar's own.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CodeEditorToolbarRobolectricTest {

    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun wrapAndGoToLineHideWhileFindIsOpen() {
        composeRule.setContent {
            MyApplicationTheme { CodeEditor(value = "one\ntwo", onValueChange = {}) }
        }
        composeRule.onNodeWithContentDescription("Word wrap: off").assertExists()
        composeRule.onNodeWithText("Go").assertExists()

        composeRule.onNodeWithContentDescription("Find / replace").performClick()

        composeRule.onNodeWithContentDescription("Word wrap: off").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Hide find").assertDoesNotExist()
        composeRule.onNodeWithText("Line").assertDoesNotExist()
        composeRule.onNodeWithText("Go").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Close find").assertExists()
        composeRule.onNodeWithText("Replace").assertExists()
        composeRule.onNodeWithText("All").assertExists()
        composeRule.onNodeWithText("Aa").assertExists()
        composeRule.onNodeWithText(".*").assertExists()

        composeRule.onNodeWithContentDescription("Close find").performClick()
        composeRule.onNodeWithContentDescription("Word wrap: off").assertExists()
    }

    @Test
    fun theReplaceHintComesFromAStringResource() {
        val source = File("src/main/java/com/jetsetslow/omniterm/ui/CodeEditor.kt").readText()
        assertTrue(
            "the replace field's hint is hard-coded instead of stringResource(R.string.replace_with)",
            source.contains("stringResource(R.string.replace_with)"),
        )
    }
}

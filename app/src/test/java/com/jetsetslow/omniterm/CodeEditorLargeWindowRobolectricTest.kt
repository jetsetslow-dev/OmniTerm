package com.jetsetslow.omniterm

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.performTextInput
import com.jetsetslow.omniterm.ui.CodeEditor
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assume.assumeFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The >200k-char native editor shows one 4,096-char window at a time. A selection the user
 * did not make by paging (find next, typing at the page end) must move that window to the
 * selection: the clamped cursor at the old page edge is not the match.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CodeEditorLargeWindowRobolectricTest {

    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private var rootView: View? = null

    private fun nativeEditor(): EditText? {
        fun find(view: View): EditText? {
            if (view.tag == "code-editor-native") return view as EditText
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    find(view.getChildAt(i))?.let { return it }
                }
            }
            return null
        }
        return rootView?.let { find(it) }
    }

    private fun nativeEditorText(): String = nativeEditor()?.text?.toString() ?: ""

    @Test
    fun findNextMovesTheWindowToAMatchPastTheFirstPage() {
        val text = "x".repeat(150_000) + "NEEDLE" + "y".repeat(150_000)
        composeRule.setContent {
            rootView = LocalView.current
            MyApplicationTheme {
                var value by remember { mutableStateOf(text) }
                CodeEditor(value = value, onValueChange = { value = it })
            }
        }
        composeRule.onNodeWithContentDescription("Find / replace").performClick()
        composeRule.onNode(hasSetTextAction() and hasAnySibling(hasText("Find"))).performTextInput("NEEDLE")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithContentDescription("Next match").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithContentDescription("Next match").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { nativeEditorText().contains("NEEDLE") }
        assertTrue(nativeEditorText().contains("NEEDLE"))
    }

    @Test
    fun typingAtTheEndOfAPageKeepsTheTypedCharacterVisible() {
        val text = "x".repeat(210_000)
        var value by mutableStateOf(text)
        composeRule.setContent {
            rootView = LocalView.current
            MyApplicationTheme {
                CodeEditor(value = value, onValueChange = { value = it })
            }
        }
        composeRule.waitForIdle()
        val editor = checkNotNull(nativeEditor())
        assertEquals(4_096, editor.length())
        composeRule.runOnUiThread {
            editor.setSelection(editor.length())
            editor.append("Q")
        }
        // Settle first: the recomposition after the append is what used to truncate the
        // 4,097th character back out of the window before the follow effect could run.
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 10_000) { nativeEditorText().contains("Q") }
        assertEquals(210_001, value.length)
        assertEquals('Q', value[4_096])
        assertTrue(nativeEditorText().contains("Q"))
    }
}

package com.jetsetslow.omniterm

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.CodeEditor
import com.jetsetslow.omniterm.ui.CodeFindWorker
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

/**
 * Replace-all computes its result off Main from the text at tap time. If the text changes
 * while that computation is still running, the stale result must be dropped, not spliced
 * over the change.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CodeEditorReplaceAllRobolectricTest {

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
    fun replaceAllResultFromOldTextIsDroppedWhenTheTextChangesWhileItRuns() {
        // Hold the replace lane's single worker with a latch task submitted straight to its
        // executor, so the replace-all the All button submits waits queued, gate held,
        // until released below (the find-lane shape CodeEditorTest choreographs).
        val occupied = CountDownLatch(1)
        val release = CountDownLatch(1)
        CodeFindWorker.replace.executor.execute {
            occupied.countDown()
            release.await(15, TimeUnit.SECONDS)
        }
        try {
            assertTrue("latch task reached the worker", occupied.await(5, TimeUnit.SECONDS))
            var value by mutableStateOf("foo bar foo")
            composeRule.setContent {
                MyApplicationTheme { CodeEditor(value = value, onValueChange = { value = it }) }
            }
            composeRule.onNodeWithContentDescription("Find / replace").performClick()
            composeRule.onNode(hasSetTextAction() and hasAnySibling(hasText("Find"))).performTextInput("foo")
            composeRule.onNode(hasSetTextAction() and hasAnySibling(hasText("Replace with"))).performTextInput("baz")
            composeRule.waitUntil(timeoutMillis = 10_000) {
                runCatching {
                    composeRule.onNode(hasText("All") and hasClickAction()).assertIsEnabled()
                }.isSuccess
            }
            composeRule.onNode(hasText("All") and hasClickAction()).performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                CodeFindWorker.replace.gate.availablePermits() == 0
            }
            // The text changes while the replace-all is still queued on the held lane.
            // Let that change compose (as a keystroke does) before ungating the lane.
            composeRule.runOnUiThread { value = "foo edited foo" }
            composeRule.waitForIdle()
            release.countDown()
            // Terminal either way: the All button re-enables on the edited text (result
            // dropped), or the stale result lands and replaces the edit.
            composeRule.waitUntil(timeoutMillis = 10_000) {
                CodeFindWorker.replace.gate.availablePermits() == 1 &&
                    (runCatching {
                        composeRule.onNode(hasText("All") and hasClickAction()).assertIsEnabled()
                    }.isSuccess || value == "baz bar baz")
            }
            composeRule.waitForIdle()
            assertEquals("foo edited foo", value)
            // The 2 s replace-all timeout is real: a run that ended in it also leaves the edit
            // standing, on the old guard too. Fail on a timeout instead of passing vacuously.
            val timedOut = ApplicationProvider.getApplicationContext<Context>().getString(R.string.code_find_timed_out)
            composeRule.onAllNodesWithText(timedOut).assertCountEquals(0)
        } finally {
            release.countDown()
        }
    }
}

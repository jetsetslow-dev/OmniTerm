package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.ui.ConfirmController
import com.jetsetslow.omniterm.ui.ContainerActionConfirmHost
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The container confirmation completes through its controller, so a second tap landing before
 * the dialog recomposes runs the container action once and never reports a cancellation.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ContainerActionConfirmHostTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun aDoubleTapRunsTheActionOnceAndNeverReportsACancel() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val controller = ConfirmController()
        var runs = 0
        var cancels = 0
        controller.ask("Remove web?", "Only this container.", confirmLabel = "Remove", onCancel = { cancels++ }) { runs++ }
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            MyApplicationTheme { ContainerActionConfirmHost(controller) }
        }
        composeTestRule.mainClock.advanceTimeByFrame()
        // Two taps before the dialog can recompose away: the second sees the same request.
        composeTestRule.onNodeWithText("Remove").performClick()
        composeTestRule.onNodeWithText("Remove").performClick()
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.runOnIdle {
            assertEquals("one tap runs the action", 1, runs)
            assertEquals("confirm is not a cancel", 0, cancels)
        }
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)
}

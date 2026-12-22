package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.ui.AlertMetricPicker
import com.jetsetslow.omniterm.ui.AlertWindowPicker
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
 * BT-33: the alert rule editor's metric and trigger-window choices are dropdowns, not a wall of
 * chips, and the metric menu is grouped by where the metric comes from. The rows are the ones the
 * editor composes; the editor's own dialog cannot be driven here because a text field inside an
 * AlertDialog never lets Compose go idle under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
class AlertRuleEditorChoicesRobolectricTest {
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
    fun theMetricChoicesAreAGroupedDropdown() {
        composeRule.setContent {
            MyApplicationTheme {
                var selected by remember { mutableStateOf("CPU Usage") }
                AlertMetricPicker(
                    selected = selected,
                    hostMetrics = listOf("CPU Usage", "Memory Usage"),
                    endpointMetrics = listOf("URL Check"),
                    deviceMetrics = emptyList(),
                    onSelect = { selected = it },
                )
            }
        }

        composeRule.onNodeWithTag("alertRule.metric").assertTextEquals("CPU Usage")
        check(composeRule.onAllNodesWithText("Memory Usage").fetchSemanticsNodes().isEmpty()) {
            "the metric choices are still a row of chips"
        }
        composeRule.onNodeWithTag("alertRule.metric").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("alertRule.metric.option.Memory Usage")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Host").assertExists()
        composeRule.onNodeWithText("Endpoint").assertExists()
        composeRule.onNodeWithText("Device").assertDoesNotExist()
        composeRule.onNodeWithTag("alertRule.metric.option.Memory Usage").performClick()
        composeRule.onNodeWithTag("alertRule.metric").assertTextEquals("Memory Usage")
    }

    @Test
    fun theTriggerWindowIsADropdown() {
        composeRule.setContent {
            MyApplicationTheme {
                var selected by remember { mutableStateOf("5m") }
                AlertWindowPicker(selected = selected, onSelect = { selected = it })
            }
        }

        composeRule.onNodeWithTag("alertRule.window").assertTextEquals("5m")
        check(composeRule.onAllNodesWithText("10m").fetchSemanticsNodes().isEmpty()) {
            "the window choices are still a row of chips"
        }
        composeRule.onNodeWithTag("alertRule.window").performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("10m").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("10m").performClick()
        composeRule.onNodeWithTag("alertRule.window").assertTextEquals("10m")
    }
}

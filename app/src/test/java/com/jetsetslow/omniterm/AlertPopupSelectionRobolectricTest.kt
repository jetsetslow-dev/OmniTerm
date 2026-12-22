package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.ui.AlertPopupIncidentList
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Alerts pop-up scrolls to the incident its notification named, once, and only then. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AlertPopupSelectionRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()

    private var active by mutableStateOf((1..20).map(::incident))

    @Before
    fun skipOnAarch64() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

    @Test
    fun withoutASelectionTheListStartsAtTheTop() {
        show(selectedId = null)

        composeTestRule.onNodeWithText("Incident 1").assertIsDisplayed()
    }

    @Test
    fun theSelectedIncidentIsShownOnceAndAListChangeDoesNotScrollBackToIt() {
        show(selectedId = 15)
        composeTestRule.onNodeWithText("Incident 15").assertIsDisplayed()

        composeTestRule.onNodeWithTag("alerts-popup-list").performScrollToIndex(5)
        composeTestRule.onNodeWithText("Incident 6").assertIsDisplayed()
        composeTestRule.runOnIdle { active = active + incident(21) }

        composeTestRule.onNodeWithText("Incident 6").assertIsDisplayed()
    }

    private fun show(selectedId: Int?) = composeTestRule.setContent {
        MyApplicationTheme {
            AlertPopupIncidentList(
                active = active,
                muted = listOf(incident(99)),
                servers = emptyList(),
                onAcknowledge = {},
                onMute = {},
                onUnmute = {},
                onRefresh = {},
                modifier = Modifier.height(400.dp),
                selectedId = selectedId,
            )
        }
    }

    private fun incident(id: Int) = ActiveAlertEntity(
        id = id, ruleId = id, serverId = 1, metricName = "Incident $id",
        currentValue = 91f, thresholdValue = 80f, severity = "WARNING", triggeredTime = 1L,
    )
}

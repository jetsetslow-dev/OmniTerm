package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class GlobalAlertsPopupTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun clearActiveAlerts() = runBlocking {
        // The app database is shared across the whole instrumentation package: incidents an
        // earlier test opened would otherwise leak into this test's empty-state assertion
        // (it passed alone and failed once in the full package). Start from none, as a
        // fresh install would. App Lock state is cleared too, including the process-wide
        // grace window: a preceding lock-lifecycle test can leave the app locked in this
        // process, which would cover the popup this test asserts on.
        val repo = AppRepository(AppDatabase.getDatabase(InstrumentationRegistry.getInstrumentation().targetContext))
        repo.getActiveAlerts().forEach { repo.deleteAlert(it.id) }
        repo.deleteSetting("app_pin")
        repo.deleteSetting("app_lock_enabled")
        com.jetsetslow.omniterm.ui.AppLockGrace.replaceForTests(null)
    }

    @Test
    fun popupOverlaysEveryTabWithoutChangingNavigation() {
        val viewModel = ViewModelProvider(composeTestRule.activity)[AppViewModel::class.java]

        listOf(Screen.Servers, Screen.Infra, Screen.Shell).forEach { screen ->
            composeTestRule.runOnUiThread {
                viewModel.navigateTo(screen)
                // On Shell this makes ordinary navigation enter the disconnect gate, proving the
                // popup intent takes the navigation-free path even during a connect attempt.
                viewModel.isTerminalConnecting = screen == Screen.Shell
                viewModel.openAlertsPopup()
            }

            // The popup renders only once security settings have loaded (a spinner stands in
            // before that); under package load that first frame can lag the open call.
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("Active alerts")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("Active alerts").assertIsDisplayed()
            composeTestRule.waitUntil(5_000) {
                composeTestRule.onAllNodesWithText("No active alert incidents.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("No active alert incidents.").assertIsDisplayed()
            assertEquals(screen, viewModel.currentScreen)
            assertFalse(viewModel.showDisconnectTerminalDialog)

            composeTestRule.onNodeWithContentDescription("Close alerts popup").performClick()
            composeTestRule.waitForIdle()
            assertFalse(viewModel.showAlertsPopup)
            assertEquals(screen, viewModel.currentScreen)
        }

        composeTestRule.runOnUiThread { viewModel.isTerminalConnecting = false }
    }
}

package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AlertRuleEditorDialog
import com.jetsetslow.omniterm.ui.AlertsPopup
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The alerts popup keeps incidents, but a host's rules are reachable from it too: a Rules tab
 * with the same list and editor as the Alerts & rules screen, so Add can start on the host.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class AlertsPopupRulesRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun thePopupOffersARulesTabThatOpensTheRuleEditor() = withPopup { _ ->
        composeTestRule.onNodeWithTag("alerts.popup.tab.rules").performClick()
        composeTestRule.onNodeWithText("Add rule").performClick()
        composeTestRule.onNodeWithText("Add Alert Rule Trigger").assertExists()
    }

    @Test
    fun theRulesTabListsTheHostsRulesAndAddStartsOnIt() = withPopup(host = "alpha") { model ->
        composeTestRule.onNodeWithTag("alerts.popup.tab.rules").performClick()
        composeTestRule.waitUntil(10_000) { model.alertRules.value.size == 3 }
        val disk = model.alertRules.value.first { it.metricName == "Disk Usage" }
        composeTestRule.onNodeWithText("CPU Usage").assertExists()
        composeTestRule.onNodeWithText("Memory Usage").assertDoesNotExist()
        composeTestRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("alertRule.enabled.${disk.id}"))
        composeTestRule.onNodeWithText("Disk Usage").assertExists()
        composeTestRule.onNodeWithText("Add rule").performClick()
        composeTestRule.onNodeWithText("1 selected: alpha").assertExists()
    }

    /** Two rules may watch the same metric, so each row says its host and limit, as the Alerts screen does. */
    @Test
    fun aRuleSaysWhichHostItWatchesAndWhen() = withPopup { model ->
        composeTestRule.onNodeWithTag("alerts.popup.tab.rules").performClick()
        composeTestRule.waitUntil(10_000) { model.alertRules.value.size == 3 }
        composeTestRule.onNodeWithText("beta · Threshold > 90", substring = true).assertExists()
    }

    @Test
    fun anUntouchedPreselectedRuleClosesWithoutADiscardQuestion() = withPopup(host = "alpha") { _ ->
        composeTestRule.onNodeWithTag("alerts.popup.tab.rules").performClick()
        composeTestRule.onNodeWithText("Add rule").performClick()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.onNodeWithText("Add Alert Rule Trigger").assertDoesNotExist()
    }

    /** The host's popup lists and acknowledges that host's incidents; the others are one tap away and untouched. */
    @Test
    fun aHostsPopupHoldsOnlyItsOwnIncidents() = withPopup(host = "alpha") { model ->
        composeTestRule.onNodeWithText("Alerts on alpha").assertExists()
        composeTestRule.onNodeWithText("CPU Usage").assertExists()
        composeTestRule.onNodeWithText("Memory Usage").assertDoesNotExist()

        composeTestRule.onNodeWithText("ACKNOWLEDGE ALL").performClick()
        composeTestRule.waitUntil(10_000) { model.activeAlerts.value.any { it.metricName == "CPU Usage" && it.acknowledged } }
        assertFalse(model.activeAlerts.value.first { it.metricName == "Memory Usage" }.acknowledged)

        composeTestRule.onNodeWithTag("alerts.popup.allHosts").performClick()
        composeTestRule.onNodeWithText("Active alerts").assertExists()
        composeTestRule.onNodeWithText("Memory Usage").assertExists()
    }

    @Test
    fun anAdHocSessionOpensTheUnfilteredRules() = withPopup { model ->
        model.openAlertsPopup(-5)
        assertNull(model.alertsPopupServerId)
    }

    /**
     * Two hosts with one rule each and one rule for every host, then the alerts popup, opened for
     * [host] when given (else with no host).
     */
    private fun withPopup(host: String? = null, block: (AppViewModel) -> Unit) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val popupOpen = mutableStateOf(true)
        try {
            val model = runBlocking {
                val repo = AppRepository(db)
                withContext(Dispatchers.IO) {
                    db.clearAllTables()
                    repo.insertServer(ServerEntity(name = "alpha", host = "alpha.invalid", username = "fixture"))
                    repo.insertServer(ServerEntity(name = "beta", host = "beta.invalid", username = "fixture"))
                }
                val servers = withContext(Dispatchers.IO) { repo.getAllServers() }
                val alpha = servers.first { it.name == "alpha" }.id
                val beta = servers.first { it.name == "beta" }.id
                withContext(Dispatchers.IO) {
                    // beta's rule first: unfiltered it is the first row, so a list that ignores the
                    // host filter shows it where the test can see it.
                    repo.insertRule(AlertRuleEntity(serverId = beta, metricName = "Memory Usage", thresholdValue = 90f, severity = "CRITICAL"))
                    repo.insertRule(AlertRuleEntity(serverId = alpha, metricName = "CPU Usage", thresholdValue = 90f, severity = "CRITICAL"))
                    listOf(alpha to "CPU Usage", beta to "Memory Usage").forEachIndexed { i, (host, metric) ->
                        repo.insertAlert(
                            ActiveAlertEntity(
                                ruleId = i + 1, serverId = host, metricName = metric, currentValue = 95f,
                                thresholdValue = 90f, severity = "CRITICAL", triggeredTime = 1L,
                            ),
                        )
                    }
                    repo.insertRule(AlertRuleEntity(serverId = 0, metricName = "Disk Usage", thresholdValue = 90f, severity = "CRITICAL"))
                }
                withContext(main) {
                    AppViewModel(application, QuietHosts()).also {
                        if (host == null) it.openAlertsPopup() else it.openAlertsPopup(alpha)
                    }.also { store.put("test", it) }
                }
            }
            runBlocking { waitWhileOnMain(main, 10_000) { model.servers.value.none { it.name == "alpha" } } }
            composeTestRule.setContent {
                MyApplicationTheme {
                    OnAnyThreadLifecycle {
                        if (popupOpen.value) AlertsPopup(model, onDismiss = {})
                        AlertRuleEditorDialog(model)
                    }
                }
            }
            composeTestRule.waitUntil(10_000) { model.servers.value.any { it.name == "alpha" } }
            // The incidents add a row above the tabs: a click before they are drawn would miss its tab.
            composeTestRule.waitUntil(10_000) { model.activeAlerts.value.size == 2 }
            composeTestRule.waitForIdle()
            block(model)
        } finally {
            if (popupOpen.value) {
                popupOpen.value = false
                composeTestRule.waitForIdle()
            }
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }
}

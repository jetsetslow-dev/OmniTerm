package com.jetsetslow.omniterm

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The history period's Save button, in a host's history card and in Settings: a shorter period warns
 * first, and neither cancelling nor recreating the screen saves it or deletes anything. The card's
 * range buttons (1, 7, 30 days) stay where they are when one is picked. Run with
 * `./scripts/test-hosts.sh suite E2eHistoryRetentionTest omniterm_e2e_history_retention=yes host user pass second_port`.
 */
class E2eHistoryRetentionTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun aShorterPeriodIsSavedOnlyAfterItsWarningIsConfirmed() = withHost(keptDays = 10) { vm, repository, host ->
        fun assertStillKeeps(days: Int) {
            composeRule.waitForIdle()
            assertEquals(days, vm.metricsRetentionDays)
            composeRule.waitUntil(5_000) { runBlocking { repository.getSetting("metrics_retention") } == "$days" }
        }
        val old = System.currentTimeMillis() - 9 * DAY_MS
        repository.insertMetrics(hourly(host, old, 24))
        suspend fun oldRows() = repository.getMetricsForServer(host.id).count { it.timestamp < old + DAY_MS }

        openMonitor(vm, host)
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("history.retention"))
        composeRule.saveScreen("retention-1-history-card-light")
        composeRule.onNodeWithTag("history.retention").performClick()
        composeRule.onNodeWithTag("history.pruningSave").assertIsNotEnabled()
        choose("metrics.pruning.slider", 4)
        composeRule.saveScreen("retention-2-popup-light")
        composeRule.onNodeWithTag("history.pruningSave").performClick()
        composeRule.onNodeWithText("Keep only 4 days of history?").assertExists()
        composeRule.saveScreen("retention-3-popup-warning-light")
        composeRule.onNodeWithTag("confirm.cancel").performClick()
        assertStillKeeps(10)
        composeRule.onNodeWithText("Retention Window: 4 days").assertExists()

        // The system can rebuild the screen with the warning open: it is not an answer.
        composeRule.onNodeWithTag("history.pruningSave").performClick()
        composeRule.onNodeWithText("Keep only 4 days of history?").assertExists()
        composeRule.activityRule.scenario.recreate()
        composeRule.blockE2eScreenshots(vm, false)
        composeRule.waitUntil(15_000) { composeRule.onAllNodes(hasText("Retention Window: 4 days")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Keep only 4 days of history?").assertDoesNotExist()
        assertStillKeeps(10)
        assertEquals("nothing is deleted before a yes", 24, oldRows())

        composeRule.onNodeWithTag("history.pruningSave").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("confirm.ok").performClick()
        assertStillKeeps(4)
        composeRule.onNodeWithTag("history.pruningPopup.close").performClick()
        composeRule.waitForIdle()
        composeRule.saveScreen("retention-4-card-after-save-light")

        composeRule.runOnUiThread { vm.saveDarkModeToggle(true); vm.navigateTo(Screen.Settings) }
        composeRule.waitUntil(15_000) { composeRule.onAllNodes(hasTestTag("metrics.pruning.slider")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("metrics.pruning.slider").performScrollTo()
        choose("metrics.pruning.slider", 2)
        composeRule.onNodeWithTag("alert.history.slider").performScrollTo()
        choose("alert.history.slider", 10)
        composeRule.onNodeWithText("Save changes").performClick()
        composeRule.onNodeWithText("Keep only 2 days of history?").assertExists()
        composeRule.saveScreen("retention-5-settings-warning-dark")
        composeRule.onNodeWithTag("confirm.cancel").performClick()
        assertStillKeeps(4)
        composeRule.runOnUiThread { vm.discardSettingsAndLeave() }
    }

    /** Before the fix the charts were gone while the next range loaded: the page got shorter, moved and stayed there. */
    @Test fun choosingAnotherRangeLeavesThePageWhereItIs() = withHost(keptDays = 30) { vm, repository, host ->
        repository.insertMetrics(hourly(host, System.currentTimeMillis() - 29 * DAY_MS, 29 * 24))
        openMonitor(vm, host)
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("history.range.30"))
        rangesStayPut("history-monitor")

        composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
        composeRule.waitUntil(15_000) { composeRule.onAllNodes(hasTestTag("hosts.list")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("hosts.list").performScrollToNode(hasTestTag("server.actions.${host.id}"))
        composeRule.onNodeWithTag("server.actions.${host.id}").performClick()
        composeRule.onNodeWithTag("hosts.history").performScrollTo().performClick()
        rangesStayPut("history-hosts")
        composeRule.onNodeWithText("Close").performClick()
    }

    /** Brings the range buttons to the top of their page, then picks ranges: the buttons must not move. */
    private fun rangesStayPut(picture: String) {
        awaitFooter(not = "")
        val page = composeRule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag("history.range.30")),
        ).onLast()
        // Measured from the page's own top: the header above it is not what this test is about.
        fun chipTop() = composeRule.onNodeWithTag("history.range.30").fetchSemanticsNode().positionInRoot.y -
            page.fetchSemanticsNode().positionInRoot.y
        val distance = chipTop()
        page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, distance) }
        composeRule.waitForIdle()
        val before = chipTop()
        composeRule.saveScreen("$picture-before")
        for (days in listOf(30, 7, 30, 1, 30)) {
            val shown = footer()
            composeRule.onNodeWithTag("history.range.$days").performClick()
            awaitFooter(not = shown)
            composeRule.waitForIdle()
            assertEquals("the page moved on choosing $days days", before, chipTop(), 1f)
        }
        composeRule.saveScreen("$picture-after")
    }

    private fun footer() = composeRule.onAllNodes(hasTestTag("history.footer")).fetchSemanticsNodes()
        .firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString().orEmpty()

    /** Each range has its own number of hours, so its charts are on screen once the footer has changed. */
    private fun awaitFooter(not: String) = composeRule.waitUntil(15_000) { footer().let { it.isNotEmpty() && it != not } }

    private fun openMonitor(vm: AppViewModel, host: ServerEntity) {
        composeRule.runOnUiThread { vm.refreshServer(host.id) }
        composeRule.waitUntil(60_000) { vm.currentMetricsForServer(host.id) != null }
        composeRule.runOnUiThread { vm.selectedServerId = host.id; vm.navigateTo(Screen.Monitor) }
        composeRule.waitUntil(15_000) { composeRule.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun hourly(host: ServerEntity, from: Long, hours: Int) = List(hours) { hour ->
        MetricHistoryEntity(
            serverId = host.id, timestamp = from + hour * 3_600_000L, cpuUsage = 20f + hour % 24, ramUsage = 40f, diskUsage = 55f,
            latency = 12, networkIn = 5f, networkOut = 3f,
        )
    }

    /** Runs [block] with a connected fixture host and [keptDays] of history kept, then puts everything back. */
    private fun withHost(keptDays: Int, block: suspend (AppViewModel, AppRepository, ServerEntity) -> Unit) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_history_retention") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val repository = AppRepository(AppDatabase.getDatabase(composeRule.activity))
        val (retention, dark) = vm.metricsRetentionDays to vm.isDarkModeEnabled
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            composeRule.runOnUiThread { vm.saveRetentionSetting(keptDays); vm.saveDarkModeToggle(false) }
            val host = E2eLabHosts.add(
                vm, HOST, E2eArgs.require("host"), E2eArgs.require("second_port").toInt(), E2eArgs.require("user"), E2eArgs.require("pass"),
            ).also { E2eLabHosts.connectOnce(vm, it) }
            block(vm, repository, host)
        } finally {
            E2eLabHosts.remove(vm, HOST)
            composeRule.runOnUiThread { vm.saveRetentionSetting(retention); dark?.let(vm::saveDarkModeToggle) }
            composeRule.blockE2eScreenshots(vm, screenshotsBlocked)
        }
    }

    private fun choose(tag: String, value: Int) {
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
        composeRule.waitForIdle()
    }

    private companion object {
        const val HOST = "E2E Retention"
        const val DAY_MS = 86_400_000L
    }
}

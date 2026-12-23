package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * A host's Auto refresh, turned off and on from its menu, as the phone shows it: the sync mark on
 * every row and in the host bar, a known-down host whose errors go quiet, no checks of either paused
 * host over several polling rounds while the host beside them keeps being checked, a connect by
 * hand that still works, and checking again once it is back on. Run with
 * `./scripts/test-hosts.sh suite E2eAutoRefreshTest omniterm_e2e_autorefresh=yes host port user pass second_port`.
 * Pictures in Light and Dark.
 */
class E2eAutoRefreshTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private fun has(text: String) = composeRule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun toggleFromMenu(vm: AppViewModel, host: ServerEntity, label: String, on: Boolean) {
        composeRule.onNodeWithTag("server.actions.${host.id}").performClick()
        composeRule.waitUntil(5_000) { has(label) }
        composeRule.onNodeWithTag("hosts.auto_refresh").performScrollTo().performClick()
        composeRule.waitUntil(10_000) { vm.servers.value.single { it.id == host.id }.autoRefresh == on }
    }

    private fun assertMark(host: ServerEntity, description: String) =
        composeRule.onNodeWithTag("server.autoRefresh.${host.id}", useUnmergedTree = true).assertContentDescriptionEquals(description)

    @Test fun aHostWithAutoRefreshOffIsLeftAloneUntilTheUserReachesItAndCheckedAgainWhenOn() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_autorefresh") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val repository = AppRepository(AppDatabase.getDatabase(composeRule.activity))
        val address = E2eArgs.require("host")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val dark = vm.isDarkModeEnabled
        val search = vm.serverSearchText
        val intervalSeconds = (vm.telemetryIntervalMs / 1000L).toInt()
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            val on = E2eLabHosts.add(vm, ON, address, E2eArgs.require("port").toInt(), user, pass).also { E2eLabHosts.connectOnce(vm, it) }
            val off = E2eLabHosts.add(vm, OFF, address, E2eArgs.require("second_port").toInt(), user, pass).also { E2eLabHosts.connectOnce(vm, it) }
            val down = E2eLabHosts.save(vm, ServerEntity(name = DOWN, host = address, port = CLOSED_PORT, username = user))
            composeRule.runOnUiThread {
                vm.saveTelemetryInterval(5)
                vm.saveDarkModeToggle(false)
                vm.serverSearchText = "E2E Refresh"
                vm.navigateTo(Screen.Servers)
            }
            composeRule.waitUntil(120_000) { listOf(on, off).all { vm.currentMetricsForServer(it.id) != null } }
            composeRule.waitUntil(60_000) { vm.probedServerIds.containsKey(down.id) && vm.servers.value.single { it.id == down.id }.status == "offline" }
            composeRule.waitUntil(10_000) { has("Automatic SSH check failed") }
            composeRule.saveScreen("1-all-on-down-shows-errors-light")
            listOf(on, off, down).forEach { assertMark(it, "Auto refresh on") }

            toggleFromMenu(vm, off, "Turn off auto refresh", on = false)
            // Samples taken before this instant may still be buffered in the VM's coalesced
            // metric inserts and flush during the rounds below (lean-gate flake): their
            // timestamps legitimately precede the toggle. The contract asserted later is
            // therefore timestamp-bound, not snapshot-equality.
            val offToggledAtMs = System.currentTimeMillis()
            toggleFromMenu(vm, down, "Turn off auto refresh", on = false)
            composeRule.waitUntil(10_000) { !has("Automatic SSH check failed") }
            assertMark(on, "Auto refresh on")
            assertMark(off, "Auto refresh off")
            assertMark(down, "Auto refresh off")
            composeRule.onNodeWithTag("server.paused.${down.id}", useUnmergedTree = true).assertExists()
            composeRule.saveScreen("2-two-off-indicators-light")
            composeRule.runOnUiThread { vm.saveDarkModeToggle(true) }
            composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == true }
            composeRule.saveScreen("2-two-off-indicators-dark")
            composeRule.runOnUiThread { vm.saveDarkModeToggle(false) }

            // Several polling rounds: the host beside them is checked each time, they are not.
            val onSampleBefore = repository.latestMetric(on.id)?.timestamp ?: 0L
            val startedRound = vm.lastTelemetryStartMs
            var rounds = 0
            var lastRound = startedRound
            val statuses = mutableSetOf<String>()
            val deadline = System.currentTimeMillis() + 90_000
            while (rounds < ROUNDS && System.currentTimeMillis() < deadline) {
                Thread.sleep(200)
                vm.servers.value.filter { it.id == off.id || it.id == down.id }.forEach { statuses.add(it.status) }
                val round = vm.lastTelemetryStartMs
                if (round != lastRound) { rounds++; lastRound = round }
            }
            assertEquals("polling rounds seen", ROUNDS, rounds)
            composeRule.waitUntil(30_000) { runBlocking { (repository.latestMetric(on.id)?.timestamp ?: 0L) > onSampleBefore } }
            // No reading TAKEN after toggle-off may appear (buffered pre-toggle samples with
            // pre-toggle timestamps flushing late are legitimate history, not new readings).
            val offLatest = repository.latestMetric(off.id)?.timestamp
            assertTrue(
                "the paused host gained a reading taken after toggle-off: latest=$offLatest toggledAt=$offToggledAtMs",
                offLatest != null && offLatest <= offToggledAtMs,
            )
            assertFalse("neither paused host was shown being checked: $statuses", "connecting" in statuses)
            assertFalse("the down host shows no error", has("Automatic SSH check failed"))
            composeRule.saveScreen("3-after-$ROUNDS-rounds-light")

            // The host bar says so too.
            composeRule.runOnUiThread {
                vm.selectedServerId = off.id
                vm.navigateTo(Screen.Monitor)
            }
            composeRule.waitUntil(10_000) { composeRule.onAllNodes(hasTestTag("hostbar.autoRefresh"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag("hostbar.autoRefresh", useUnmergedTree = true).assertContentDescriptionEquals("Auto refresh off")
            composeRule.saveScreen("4-host-bar-off-light")
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }

            // Connecting by hand still works.
            composeRule.waitUntil(10_000) { has(OFF) }
            composeRule.onNodeWithTag("server.actions.${off.id}").performClick()
            composeRule.waitUntil(5_000) { has("Open Terminal Console") }
            composeRule.onNodeWithText("Open Terminal Console").performClick()
            composeRule.waitUntil(60_000) { vm.activeSessions.any { it.serverId == off.id && it.isConnected } }
            composeRule.saveScreen("5-connected-by-hand-light")
            vm.activeSessions.filter { it.serverId == off.id }.map { it.id }.forEach { id -> composeRule.runOnUiThread { vm.disconnectSession(id) } }
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }

            // On again: checked at once, and with the others from then on.
            composeRule.waitUntil(10_000) { has(OFF) }
            val offSampleNow = repository.latestMetric(off.id)?.timestamp ?: 0L
            toggleFromMenu(vm, off, "Turn on auto refresh", on = true)
            composeRule.waitUntil(60_000) { runBlocking { (repository.latestMetric(off.id)?.timestamp ?: 0L) > offSampleNow } }
            assertMark(off, "Auto refresh on")
            composeRule.saveScreen("6-on-again-light")
        } finally {
            composeRule.runOnUiThread {
                vm.saveTelemetryInterval(intervalSeconds)
                vm.saveDarkModeToggle(dark)
                vm.serverSearchText = search
            }
            listOf(ON, OFF, DOWN).forEach { runCatching { E2eLabHosts.remove(vm, it) } }
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
        }
    }

    private companion object {
        const val ON = "E2E Refresh On"
        const val OFF = "E2E Refresh Off"
        const val DOWN = "E2E Refresh Down"
        /** Polling rounds watched with two hosts paused. */
        const val ROUNDS = 4
        /** Nothing listens here: the fixtures' ports are 2201 to 2207 and 2299. */
        const val CLOSED_PORT = 2298
    }
}

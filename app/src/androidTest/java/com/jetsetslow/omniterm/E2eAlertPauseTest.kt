package com.jetsetslow.omniterm

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.OpenAlerts
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.alertNotificationId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * An open alert pauses with its host's auto refresh, as the phone shows it: two lab hosts with a
 * Memory Usage rule that always fires; auto refresh turned off on one from its menu. Its alert stays
 * in the Active list, marked "Paused: auto refresh off", sends nothing and is left out of the counts,
 * while the other host's alert is still counted and notifies. Turned back on, the next check opens
 * it again, and the history says when it was paused and resumed. Run with
 * `./scripts/test-hosts.sh suite E2eAlertPauseTest omniterm_e2e_alert_pause=yes host port user pass second_port`.
 * Pictures in Light and Dark.
 */
class E2eAlertPauseTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private fun has(text: String) = composeRule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(tag: String) = composeRule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun toggleFromMenu(vm: AppViewModel, host: ServerEntity, label: String, on: Boolean) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
        composeRule.waitUntil(10_000) { hasTag("server.actions.${host.id}") }
        composeRule.onNodeWithTag("server.actions.${host.id}").performClick()
        composeRule.waitUntil(5_000) { has(label) }
        composeRule.onNodeWithTag("hosts.auto_refresh").performScrollTo().performClick()
        composeRule.waitUntil(10_000) { vm.servers.value.single { it.id == host.id }.autoRefresh == on }
    }

    private fun alertOf(vm: AppViewModel, host: ServerEntity): ActiveAlertEntity? = vm.activeAlerts.value.singleOrNull { it.serverId == host.id }

    private fun notifies(alert: ActiveAlertEntity) = TestNotifications.posted(alertNotificationId(alert.ruleId, alert.serverId)) != null

    private fun showAlerts(vm: AppViewModel, tab: Int) = composeRule.runOnUiThread {
        vm.activeAlertsTab = tab
        vm.navigateTo(Screen.Alerts)
    }

    @Test fun anAlertPausesWithItsHostStaysListedAndOpensAgainWhenItIsBackOn() = runBlocking {
        assumeTrue(E2eArgs.on("omniterm_e2e_alert_pause"))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val repository = AppRepository(AppDatabase.getDatabase(composeRule.activity))
        val address = E2eArgs.require("host")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val dark = vm.isDarkModeEnabled
        val search = vm.serverSearchText
        val alertsOn = vm.alertsEnabled
        val intervalSeconds = (vm.telemetryIntervalMs / 1000L).toInt()
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            TestNotifications.allow()
            vm.alertRules.value.filter { it.notes == NOTE }.forEach(vm::deleteAlertRule)
            composeRule.waitUntil(10_000) { vm.alertRules.value.none { it.notes == NOTE } }
            val firing = E2eLabHosts.add(vm, FIRING, address, E2eArgs.require("port").toInt(), user, pass).also { E2eLabHosts.connectOnce(vm, it) }
            val paused = E2eLabHosts.add(vm, PAUSED, address, E2eArgs.require("second_port").toInt(), user, pass).also { E2eLabHosts.connectOnce(vm, it) }
            composeRule.runOnUiThread {
                vm.saveAlertsEnabled(true)
                vm.saveTelemetryInterval(5)
                vm.saveDarkModeToggle(false)
                vm.serverSearchText = "E2E Pause"
                // Memory in use is always above 0 %: both rules fire on the first reading.
                listOf(firing, paused).forEach { vm.addAlertRule(it.id, "Memory Usage", "/", 0f, "WARNING", "0m", notes = NOTE) }
            }
            composeRule.waitUntil(120_000) { listOf(firing, paused).all { alertOf(vm, it) != null } }
            composeRule.waitUntil(20_000) { listOf(firing, paused).all { notifies(alertOf(vm, it)!!) } }

            // Off from the host's menu: its alert pauses.
            toggleFromMenu(vm, paused, "Turn off auto refresh", on = false)
            composeRule.waitUntil(10_000) { alertOf(vm, paused)?.let(OpenAlerts::isPaused) == true }
            val pausedAlert = alertOf(vm, paused)!!
            composeRule.waitUntil(10_000) { !notifies(pausedAlert) }

            // Several polling rounds, which also lets the phone's heads-up banners go before the
            // pictures: the other host's alert is still open and notifying, the paused one sends
            // nothing and stays paused.
            var lastRound = vm.lastTelemetryStartMs
            var rounds = 0
            val deadline = System.currentTimeMillis() + 60_000
            while (rounds < ROUNDS && System.currentTimeMillis() < deadline) {
                Thread.sleep(200)
                assertNull("the paused alert sends nothing", TestNotifications.posted(alertNotificationId(pausedAlert.ruleId, paused.id)))
                if (vm.lastTelemetryStartMs != lastRound) { rounds++; lastRound = vm.lastTelemetryStartMs }
            }
            assertEquals("polling rounds seen", ROUNDS, rounds)
            assertTrue("still paused", alertOf(vm, paused)?.let(OpenAlerts::isPaused) == true)
            assertTrue("the other one still notifies", notifies(alertOf(vm, firing)!!))
            assertEquals("the paused one counts nowhere", 1, vm.activeAlerts.value.count { OpenAlerts.isFiring(it, System.currentTimeMillis()) })

            // Listed, marked paused, and left out of the tab's count.
            showAlerts(vm, 0)
            composeRule.waitUntil(10_000) { hasTag("alert.paused.${pausedAlert.id}") }
            assertTrue("marked paused", has("Paused: auto refresh off"))
            assertTrue("the tab counts only the other host's alert", has("Active (1)"))
            composeRule.saveScreen("1-paused-alert-light")
            composeRule.runOnUiThread { vm.saveDarkModeToggle(true) }
            composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == true }
            composeRule.saveScreen("1-paused-alert-dark")
            composeRule.runOnUiThread { vm.saveDarkModeToggle(false) }

            // The bell counts the other host's alert only.
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
            composeRule.waitUntil(10_000) { has(PAUSED) }
            composeRule.saveScreen("2-bell-counts-one-light")

            // On again: the next check finds it still failing and opens it again, notifying.
            toggleFromMenu(vm, paused, "Turn on auto refresh", on = true)
            composeRule.waitUntil(60_000) { alertOf(vm, paused)?.let { OpenAlerts.isFiring(it, System.currentTimeMillis()) } == true }
            composeRule.waitUntil(20_000) { notifies(pausedAlert) }
            assertEquals("the same incident", pausedAlert.id, alertOf(vm, paused)!!.id)
            showAlerts(vm, 0)
            composeRule.waitUntil(10_000) { has("Active (2)") }
            assertTrue("no longer paused", !hasTag("alert.paused.${pausedAlert.id}"))
            composeRule.saveScreen("3-open-again-light")
            val history = repository.getAlertHistory().single { it.activeAlertId == pausedAlert.id }
            assertEquals("reopened", history.status)
            assertEquals(pausedAlert.pausedAt, history.pausedAt)
            assertTrue(history.resumedAt >= history.pausedAt)
            showAlerts(vm, 2)
            composeRule.waitUntil(10_000) { hasTag("alertHistory.paused.${pausedAlert.id}") }
            assertTrue("the history says when", has("resumed"))
            composeRule.saveScreen("4-history-paused-resumed-light")
        } finally {
            composeRule.runOnUiThread {
                vm.saveTelemetryInterval(intervalSeconds)
                vm.saveDarkModeToggle(dark)
                vm.saveAlertsEnabled(alertsOn)
                vm.serverSearchText = search
                vm.activeAlertsTab = 0
            }
            vm.alertRules.value.filter { it.notes == NOTE }.forEach(vm::deleteAlertRule)
            listOf(FIRING, PAUSED).forEach { runCatching { E2eLabHosts.remove(vm, it) } }
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
        }
    }

    private companion object {
        const val FIRING = "E2E Pause Firing"
        const val PAUSED = "E2E Pause Paused"
        const val NOTE = "E2E alert pause"
        /** Polling rounds watched with one alert paused. */
        const val ROUNDS = 3
    }
}

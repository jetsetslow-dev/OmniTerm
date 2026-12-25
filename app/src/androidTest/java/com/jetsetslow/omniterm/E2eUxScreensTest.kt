package com.jetsetslow.omniterm

import android.app.UiAutomation
import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MonitorTab
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * The screens the owner's 2026-12-08 asks changed, opened on a device in the light and dark themes
 * and, for the popups, turned to landscape: the server form's Include in Fleet and Auto refresh,
 * Fleet without a host left out of it, an alert's runbook and VPN tunnels in popups over the screen
 * they were asked from, SNMP's Find devices popup, the Files sort menu and the Processes sort chips.
 * Screenshots `ux-*` in the app's files folder. Needs the lab host ("E2E Foreground Demo"), which
 * scripts/device-sweep.sh provisions. Everything it adds is removed again.
 */
class E2eUxScreensTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private fun shows(tag: String) = composeRule.showsNode(hasTestTag(tag))

    /** A popup's window fades in on the system's clock, not the test's: the picture waits for it. */
    private fun savePopup(name: String) {
        SystemClock.sleep(POPUP_FADE_MS)
        composeRule.saveScreen(name)
    }

    @Test fun theChangedScreensOpenInPlaceInBothThemesAndInLandscape() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_ux_screens") == "yes")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST } }
        val host = vm.servers.value.single { it.name == HOST }
        val originalDark = vm.isDarkModeEnabled
        val originalScreen = vm.currentScreen
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        val (leftOutId, scriptId) = runBlocking {
            repository.getAllServers().filter { it.name == LEFT_OUT }.forEach { repository.deleteServerAndDependents(it.id) }
            repository.getAllScripts().filter { it.name == SCRIPT }.forEach { repository.deleteScript(it) }
            val leftOut = repository.insertServer(host.copy(id = 0, name = LEFT_OUT, inFleet = false, status = "online")).toInt()
            repository.insertScript(QuickScriptEntity(emoji = "", name = SCRIPT, command = "echo ux-runbook", color = "cyan"))
            leftOut to repository.getAllScripts().single { it.name == SCRIPT }.id
        }
        composeRule.runOnUiThread {
            vm.isAppLocked = false
            vm.addAlertRule(host.id, HostChecks.FAILED_SERVICES, "/", 0f, "WARNING", "0m", notes = NOTE, runbookScriptId = scriptId)
        }
        val ruleId = run {
            composeRule.waitUntil(10_000) { runBlocking { repository.getAllRules().any { it.notes == NOTE } } }
            runBlocking { repository.getAllRules().single { it.notes == NOTE }.id }
        }
        try {
            for (dark in listOf(false, true)) {
                composeRule.runOnUiThread { vm.saveDarkModeToggle(dark) }
                composeRule.waitUntil(5_000) { vm.isDarkModeEnabled == dark }
                val theme = if (dark) "dark" else "light"

                // The server form: Include in Fleet and Auto refresh, each toggled by its words.
                composeRule.runOnUiThread { vm.navigateTo(Screen.Servers); vm.addServerSheetRequested = true }
                composeRule.waitUntil(10_000) { shows("server.inFleet") }
                composeRule.onNodeWithTag("server.autoRefresh").performScrollTo()
                composeRule.onNodeWithTag("server.inFleet").assertIsOn()
                composeRule.saveScreen("ux-server-form-$theme")
                composeRule.onNodeWithText("Include in Fleet").performClick()
                composeRule.onNodeWithTag("server.inFleet").assertIsOff()
                Espresso.pressBack()
                composeRule.waitUntil(10_000) { !shows("server.inFleet") }

                // Fleet: the host left out of it is in none of its lists.
                composeRule.runOnUiThread { vm.navigateTo(Screen.Fleet) }
                composeRule.waitUntil(10_000) { vm.currentScreen == Screen.Fleet }
                composeRule.waitForIdle()
                composeRule.onAllNodesWithText(LEFT_OUT, substring = true, useUnmergedTree = true).assertCountEquals(0)
                composeRule.saveScreen("ux-fleet-$theme")

                popups(vm, host.id, ruleId, theme)

                // Files: one entry per field, an arrow on the one in use.
                composeRule.runOnUiThread { vm.selectedServerId = host.id; vm.activeSftpTab = 1; vm.navigateTo(Screen.SFTP) }
                composeRule.waitUntil(60_000) {
                    composeRule.runOnUiThread { if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true) }
                    runCatching { composeRule.onNodeWithTag("sftp.toolbar.more").assertExists() }.isSuccess
                }
                // Its own button where the screen is wide enough for it, else in the More menu.
                composeRule.onNodeWithTag(if (shows("sftp.toolbar.sort")) "sftp.toolbar.sort" else "sftp.toolbar.more").performClick()
                composeRule.waitUntil(5_000) { shows("sftp.sort.name.up") }
                composeRule.saveScreen("ux-files-sort-$theme")
                Espresso.pressBack()

                // Processes: the chips, CPU busiest first with its down arrow.
                composeRule.runOnUiThread { vm.activeMonitorTab = MonitorTab.Processes.ordinal; vm.navigateTo(Screen.Monitor) }
                composeRule.waitUntil(60_000) { shows("processes.sort.cpu.down") }
                composeRule.saveScreen("ux-processes-$theme")
            }

            // The popups in landscape.
            val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
            turnScreen(Configuration.ORIENTATION_LANDSCAPE) { ui.setRotation(UiAutomation.ROTATION_FREEZE_90) }
            popups(vm, host.id, ruleId, "land")
            turnScreen(Configuration.ORIENTATION_PORTRAIT) { ui.setRotation(UiAutomation.ROTATION_FREEZE_0) }
        } finally {
            InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
            composeRule.runOnUiThread {
                vm.closeRunbook()
                vm.tunnelsPopupOpen = false
                vm.saveDarkModeToggle(originalDark)
                vm.navigateTo(originalScreen)
            }
            runBlocking { repository.getAllRules().filter { it.notes == NOTE } }.forEach { rule -> composeRule.runOnUiThread { vm.deleteAlertRule(rule) } }
            runBlocking {
                repository.deleteServerAndDependents(leftOutId)
                repository.getAllScripts().filter { it.name == SCRIPT }.forEach { repository.deleteScript(it) }
            }
            if (screenshotsBlocked) composeRule.blockE2eScreenshots(vm, true)
        }
    }

    /** An alert's runbook, VPN tunnels and SNMP's Find devices, each in a popup over its screen. */
    private fun popups(vm: AppViewModel, hostId: Int, ruleId: Int, suffix: String) {
        composeRule.runOnUiThread { vm.navigateTo(Screen.Alerts) }
        composeRule.runOnUiThread { vm.openRunbook(ruleId, hostId) }
        composeRule.waitUntil(10_000) { shows("alert.runbookPopup") }
        composeRule.waitForIdle()
        savePopup("ux-runbook-popup-$suffix")
        assertEquals("it stays on Alerts", Screen.Alerts, vm.currentScreen)
        // Its Run confirmation, when the host is online: nothing runs without it.
        if (composeRule.showsNode(hasText("Cancel"))) composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithTag("alert.runbookPopup.close").performClick()
        composeRule.waitUntil(5_000) { !shows("alert.runbookPopup") }

        composeRule.runOnUiThread { vm.navigateTo(Screen.Servers); vm.tunnelsPopupOpen = true }
        composeRule.waitUntil(10_000) { shows("vpn.popup") }
        savePopup("ux-vpn-popup-$suffix")
        assertEquals(Screen.Servers, vm.currentScreen)
        composeRule.onNodeWithTag("vpn.popup.close").performClick()
        composeRule.waitUntil(5_000) { !shows("vpn.popup") }

        composeRule.runOnUiThread { vm.navigateTo(Screen.Snmp) }
        composeRule.waitUntil(10_000) { shows("snmp.find") }
        composeRule.onNodeWithTag("snmp.find").performClick()
        composeRule.waitUntil(10_000) { shows("snmp.findPopup") }
        savePopup("ux-snmp-find-$suffix")
        assertEquals(Screen.Snmp, vm.currentScreen)
        composeRule.onNodeWithTag("snmp.findPopup.close").performClick()
        composeRule.waitUntil(5_000) { !shows("snmp.findPopup") }
    }

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val LEFT_OUT = "UX left out of Fleet"
        const val SCRIPT = "UX runbook"
        const val NOTE = "e2e-ux-screens"
        const val POPUP_FADE_MS = 700L
    }
}

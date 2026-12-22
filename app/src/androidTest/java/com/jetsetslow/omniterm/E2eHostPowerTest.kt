package com.jetsetslow.omniterm

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Monitor's Reboot and Shut down on real hosts: the bastion fixture is the one acted on, the direct
 * fixture is the one beside it that must stay up.
 *
 * [cancellingOrARefusedPasswordLeavesTheHostRunning] sends nothing the host can carry out:
 * `./scripts/test-hosts.sh suite 'E2eHostPowerTest#cancellingOrARefusedPasswordLeavesTheHostRunning'
 * omniterm_e2e_host_power=yes host user pass second_port`.
 *
 * [theNamedHostShutsDownAndNothingFollows] turns the bastion container off for good, so no sweep runs
 * it: add `omniterm_e2e_power_off=yes network_host` (adb's own mapping accepts connections for a host
 * that is off, so it would never look offline), then compare `docker inspect` of the two containers (bastion
 * exited, direct still running since before) and bring it back with `./scripts/test-hosts.sh up`.
 */
class E2eHostPowerTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun cancellingOrARefusedPasswordLeavesTheHostRunning() = withHosts { vm, repository, target, other ->
        // Two actions a thumb must not confuse: each its own 48 dp of touch, side by side without
        // overlapping. The icons are drawn smaller, so this measures where a touch lands.
        val reboot = composeRule.onNodeWithContentDescription("Reboot host")
        val shutDown = composeRule.onNodeWithContentDescription("Shut down host")
        val (left, right) = listOf(reboot, shutDown).map { it.fetchSemanticsNode().touchBoundsInRoot }
        val finger = with(composeRule.density) { 48.dp.toPx() }
        for (area in listOf(left, right)) assertTrue("$area is under 48 dp ($finger px)", area.width >= finger - 1 && area.height >= finger - 1)
        assertTrue("Reboot $left and Shut down $right overlap", left.right <= right.left)
        composeRule.saveScreen("shutdown-1-host-bar-light")

        openDialog(vm, "Reboot host", "Reboot $TARGET?")
        composeRule.saveScreen("shutdown-2-reboot-dialog-light")
        composeRule.onNodeWithText("Cancel").performClick()
        openDialog(vm, "Shut down host", "Shut down $TARGET?")
        composeRule.saveScreen("shutdown-3-dialog-light")
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertNull("cancelling asks for nothing more", vm.pendingSudoAction)
        assertFalse("cancelling runs nothing", vm.actionStreamRunning || vm.actionStreamOutput.isNotBlank())

        // Turning down the sudo question sends nothing either.
        askToShutDown(vm)
        composeRule.runOnUiThread { vm.cancelPendingSudoAction(vm.pendingSudoAction!!) }
        composeRule.waitForIdle()
        assertFalse("declining sudo runs nothing", vm.actionStreamRunning || vm.actionStreamOutput.isNotBlank())

        saveSudoPassword(vm, repository, target.id, "")
        val missing = shutDownAndRead(vm)
        assertTrue(missing, missing.startsWith("$TARGET was not shut down."))
        composeRule.saveScreen("shutdown-4-no-sudo-password-light")
        composeRule.runOnUiThread { vm.closeActionStream() }

        saveSudoPassword(vm, repository, target.id, "not-the-password")
        val wrong = shutDownAndRead(vm)
        assertTrue(wrong, wrong.startsWith("$TARGET was not shut down."))
        assertFalse("each says its own reason", wrong == missing)
        composeRule.saveScreen("shutdown-5-wrong-sudo-password-light")
        composeRule.runOnUiThread { vm.closeActionStream() }

        for (host in listOf(target, other)) E2eLabHosts.connectOnce(vm, host)
    }

    @Test fun theNamedHostShutsDownAndNothingFollows() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_power_off") == "yes")
        withHosts("network_host") { vm, repository, target, other ->
            saveSudoPassword(vm, repository, target.id, E2eArgs.require("pass"))
            composeRule.runOnUiThread {
                vm.addAlertRule(target.id, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
                vm.connectTerminalTo(target.id)
            }
            composeRule.waitUntil(60_000) { vm.activeSessions.any { it.serverId == target.id && it.isConnected } }
            composeRule.waitUntil(10_000) { runBlocking { repository.getAllRules().any { it.metricName == HostChecks.HOST_OFFLINE } } }
            openMonitor(vm, target)

            // The selection moves to the other host while the question is up: it still means the first.
            openDialog(vm, "Shut down host", "Shut down $TARGET?")
            composeRule.runOnUiThread { vm.selectedServerId = other.id }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Shut down $TARGET?").assertExists()
            composeRule.saveScreen("shutdown-6-dialog-after-selection-moved-light")
            composeRule.onNodeWithText("Shut down").performClick()
            waitForText("Shut down $TARGET with sudo?")
            composeRule.saveScreen("shutdown-7-sudo-question-light")
            composeRule.onNodeWithTag("sudo.confirm.continue").performClick()
            val said = readPanel(vm)
            assertTrue(said, said.startsWith("$TARGET accepted the command") || said.startsWith("The connection to $TARGET closed"))
            composeRule.saveScreen("shutdown-8-result-light")
            composeRule.runOnUiThread { vm.closeActionStream() }

            composeRule.waitUntil(60_000) { recheck(vm, target) == "offline" }
            val session = vm.activeSessions.single { it.serverId == target.id }
            composeRule.waitUntil(60_000) { session.disconnectError.orEmpty().startsWith("Connection lost: this host was shut down from OmniTerm") }
            // Longer than the first reconnect tries and several checks take.
            repeat(6) {
                Thread.sleep(3_000)
                recheck(vm, target)
                assertFalse("the terminal reconnects by itself", session.isConnected || session.reconnecting)
            }
            assertEquals("no Host Offline incident", emptyList<Any>(), repository.getActiveAlerts())
            E2eLabHosts.connectOnce(vm, other)
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
            composeRule.waitForIdle()
            composeRule.saveScreen("shutdown-9-hosts-after-light")
            composeRule.runOnUiThread { vm.selectedServerId = target.id; vm.navigateTo(Screen.Shell) }
            composeRule.waitForIdle()
            composeRule.saveScreen("shutdown-10-terminal-waits-light")
            composeRule.runOnUiThread { vm.connectTerminalTo(other.id) }
            composeRule.waitUntil(60_000) { vm.activeSessions.any { it.serverId == other.id && it.isConnected } }
        }
    }

    private fun has(text: String) = composeRule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String) = composeRule.waitUntil(15_000) { has(text) }

    /** Taps the target's [button] once it can be tapped (it is off while the host is being checked). */
    private fun openDialog(vm: AppViewModel, button: String, title: String) {
        composeRule.waitUntil(30_000) {
            vm.servers.value.any { it.id == vm.selectedServerId && it.name == TARGET } &&
                composeRule.onAllNodes(hasContentDescription(button) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription(button).performClick()
        try {
            waitForText(title)
        } catch (e: ComposeTimeoutException) {
            composeRule.saveScreen("shutdown-failed-no-dialog")
            throw AssertionError("\"$title\" did not open", e)
        }
    }

    /** Confirms the dialog and stops at the sudo question, which names the host too. */
    private fun askToShutDown(vm: AppViewModel) {
        openDialog(vm, "Shut down host", "Shut down $TARGET?")
        composeRule.onNodeWithText("Shut down").performClick()
        composeRule.waitUntil(15_000) { vm.pendingSudoAction != null }
        waitForText("Shut down $TARGET with sudo?")
    }

    private fun shutDownAndRead(vm: AppViewModel): String {
        askToShutDown(vm)
        composeRule.onNodeWithTag("sudo.confirm.continue").performClick()
        return readPanel(vm)
    }

    private fun readPanel(vm: AppViewModel): String {
        composeRule.waitUntil(60_000) { !vm.actionStreamRunning && vm.actionStreamOutput.isNotBlank() }
        return vm.actionStreamOutput
    }

    private suspend fun saveSudoPassword(vm: AppViewModel, repository: AppRepository, id: Int, password: String) {
        val row = repository.getServerById(id)!!
        var saved: String? = "pending"
        composeRule.runOnUiThread { vm.updateServer(row.copy(sudoPassword = password)) { saved = it } }
        composeRule.waitUntil(15_000) { saved != "pending" }
        assertNull(saved)
        openMonitor(vm, vm.servers.value.single { it.id == id })
    }

    /** Checks [host] once and returns the status it ends with. */
    private fun recheck(vm: AppViewModel, host: ServerEntity): String {
        composeRule.runOnUiThread { vm.refreshServer(host.id) }
        composeRule.waitForIdle()
        composeRule.waitUntil(60_000) { status(vm, host).let { it == "online" || it == "offline" } }
        return status(vm, host)
    }

    private fun status(vm: AppViewModel, host: ServerEntity) = vm.servers.value.single { it.id == host.id }.status

    /**
     * Waits until both hosts have stayed online for a while: a first automatic check that began while
     * a new host was still offline marks it as being checked again, and Monitor then shows the other.
     */
    private fun settle(vm: AppViewModel, vararg hosts: ServerEntity) {
        hosts.forEach { host -> composeRule.runOnUiThread { vm.refreshServer(host.id) } }
        var since = 0L
        composeRule.waitUntil(90_000) {
            val now = System.currentTimeMillis()
            if (hosts.any { status(vm, it) != "online" }) since = 0L else if (since == 0L) since = now
            since != 0L && now - since > 5_000
        }
    }

    private fun openMonitor(vm: AppViewModel, host: ServerEntity) {
        // A host already online is not checked again: that check would switch the buttons off mid-tap.
        if (status(vm, host) != "online") composeRule.runOnUiThread { vm.refreshServer(host.id) }
        composeRule.waitUntil(60_000) { status(vm, host) == "online" }
        composeRule.runOnUiThread { vm.selectedServerId = host.id; vm.navigateTo(Screen.Monitor) }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodes(hasContentDescription("Shut down host")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun withHosts(addressArg: String = "host", block: suspend (AppViewModel, AppRepository, ServerEntity, ServerEntity) -> Unit) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_host_power") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val repository = AppRepository(AppDatabase.getDatabase(composeRule.activity))
        val (address, user, pass) = listOf(addressArg, "user", "pass").map { E2eArgs.require(it) }
        val dark = vm.isDarkModeEnabled
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            val target = E2eLabHosts.add(vm, TARGET, address, BASTION_PORT, user, pass).also { E2eLabHosts.connectOnce(vm, it) }
            val other = E2eLabHosts.add(vm, OTHER, address, E2eArgs.require("second_port").toInt(), user, pass).also { E2eLabHosts.connectOnce(vm, it) }
            composeRule.runOnUiThread { vm.saveDarkModeToggle(false) }
            settle(vm, target, other)
            openMonitor(vm, target)
            block(vm, repository, target, other)
        } finally {
            repository.getAllRules().filter { it.metricName == HostChecks.HOST_OFFLINE }.forEach { rule ->
                composeRule.runOnUiThread { vm.deleteAlertRule(rule) }
            }
            E2eLabHosts.remove(vm, TARGET)
            E2eLabHosts.remove(vm, OTHER)
            composeRule.runOnUiThread { dark?.let(vm::saveDarkModeToggle) }
            composeRule.blockE2eScreenshots(vm, screenshotsBlocked)
        }
    }

    private companion object {
        const val TARGET = "E2E Power Bastion"
        const val OTHER = "E2E Power Direct"
        const val BASTION_PORT = 2203
    }
}

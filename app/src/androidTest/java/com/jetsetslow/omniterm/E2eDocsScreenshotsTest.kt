package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Opt-in tool that captures the screenshots on the documentation site (`docs/assets/`).
 *
 * It uses only the repository's disposable Docker fleet: the Docker-runtime host (port 2205), which
 * [E2eLabHostProvisioner] seeds as `E2E Foreground Demo`, plus two more rows for the other fixture
 * ports. The rows are renamed for the shots and restored afterwards, and a small Compose stack runs
 * on the Docker-runtime host for the Containers shot. Run it on a clean install (every saved host
 * shows in the host list) with the fleet up, its ports reversed to the emulator, and the same `user`
 * and `pass` as the provisioner:
 *
 * ```
 * ./scripts/test-hosts.sh suite E2eDocsScreenshotsTest omniterm_e2e_docs_screenshots=yes user pass
 * ```
 *
 * PNGs land in the app's external files dir under `docs-screenshots/` for `adb pull`; nothing is
 * committed from the device. FLAG_SECURE is turned off for the run and restored in cleanup; the
 * status bar shows Android's demo clock and icons meanwhile.
 */
class E2eDocsScreenshotsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun captureDocumentationScreenshots() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_docs_screenshots") == "yes")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        File(context.getExternalFilesDir(null), SHOTS).mkdirs()

        await("lab host row") { vm.servers.value.any { it.name == LAB_HOST } }
        val original = vm.servers.value.single { it.name == LAB_HOST }
        val settings = listOf("dark_mode", "background_keep_alive")
            .associateWith { repository.getSetting(it) }
        val extraNames = listOf("lab-podman", "lab-direct")
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            demoStatusBar(on = true)
            composeRule.runOnUiThread { vm.isAppLocked = false }
            repository.insertSetting("dark_mode", "true")
            repository.insertSetting("background_keep_alive", "false")
            repository.updateServer(original.copy(name = "lab-docker", groupName = "Lab"))
            vm.servers.value.filter { it.name in extraNames }.forEach { repository.deleteServerAndDependents(it.id) }
            addHost(vm, "lab-podman", 2206, user, pass)
            addHost(vm, "lab-direct", 2201, user, pass)
            await("renamed rows") { extraNames.all { n -> vm.servers.value.any { it.name == n } } }
            val docker = vm.servers.value.single { it.name == "lab-docker" }
            val podman = vm.servers.value.single { it.name == "lab-podman" }

            // Fleet Broadcast first: it also trusts both host keys for the rest of the run. Both
            // fixtures share one kernel, so `uname` and `uptime` alone read the same on each and
            // Fleet shows them as one "same result" card; the host name keeps a card per host.
            val command = "uname -sr; uptime; hostname"
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Fleet)
                vm.fleetTabIndex = 1
                vm.broadcastTargetMode = FleetTargetMode.Servers
                vm.broadcastTargetServerIds.clear()
                vm.broadcastTargetServerIds.addAll(listOf(docker.id, podman.id))
                vm.broadcastCommandText = command
                vm.runFleetBroadcast(command, listOf(docker.id, podman.id))
            }
            await("broadcast settles", 90_000) {
                approveHostKey(vm)
                !vm.isBroadcastExecuting && vm.broadcastResults.size == 2
            }
            // Fleet counts only the hosts that are online, so its button and header wait for all three.
            val shown = listOf("lab-docker", "lab-podman", "lab-direct")
            await("hosts online", 60_000) {
                approveHostKey(vm)
                vm.servers.value.filter { it.name in shown }.let { rows -> rows.size == 3 && rows.all { it.status == "online" } }
            }
            composeRule.onNodeWithText("lab-docker").performClick()
            composeRule.onNodeWithText("lab-podman").performClick()
            shoot("fleet-broadcast")

            // Host list.
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
            shoot("host-list")

            // Terminal.
            TerminalSessionManager.clearAll()
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Shell)
                vm.selectedServerId = docker.id
                vm.connectTerminal()
            }
            await("terminal session", 40_000) {
                approveHostKey(vm)
                if (vm.offlineConnectPromptServer != null) composeRule.runOnUiThread { vm.connectTerminalConfirmedOffline() }
                !vm.isTerminalConnecting && vm.currentSession != null
            }
            val session = requireNotNull(vm.currentSession)
            await("prompt", 15_000) { vm.terminalBufferTextFor(session, full = true).isNotBlank() }
            vm.pasteText("uname -srm; uptime\n")
            await("command output", 15_000) { vm.terminalBufferTextFor(session, full = true).contains("load average") }
            hideIme(instrumentation)
            // The view publishes the rows it shows only while the test lets it draw.
            await("output on screen", 15_000) {
                composeRule.waitForIdle()
                composeRule.runOnUiThread {
                    session.terminalScreen.rows.any { row -> row.spans.joinToString("") { it.text }.contains("load average") }
                }
            }
            androidx.core.app.NotificationManagerCompat.from(context).cancelAll()
            shoot("terminal")

            // Files: the fixture folder on the Docker-runtime host.
            composeRule.runOnUiThread {
                vm.selectedServerId = docker.id
                vm.activeSftpTab = 1
                vm.navigateTo(Screen.SFTP)
            }
            composeRule.waitForIdle()
            if (vm.showDisconnectTerminalDialog) composeRule.runOnUiThread { vm.completeTerminalNavigation(disconnect = false) }
            composeRule.runOnUiThread { vm.loadSftp("/home/$user/omniterm-e2e") }
            await("files listing", 30_000) {
                vm.sftpPath == "/home/$user/omniterm-e2e" && !vm.sftpLoading && vm.sftpEntries.isNotEmpty()
            }
            shoot("files")

            // Monitor.
            composeRule.runOnUiThread {
                vm.selectedServerId = docker.id
                vm.activeMonitorTab = 0
                vm.navigateTo(Screen.Monitor)
            }
            delay(15_000)
            shoot("monitor")

            // Containers, with a stack of two running services.
            vm.executeSshCommand(docker, "mkdir -p $STACK_DIR && cat > $STACK_DIR/compose.yml", stdin = STACK)
            vm.executeSshCommand(docker, "cd $STACK_DIR && docker compose up -d")
            composeRule.runOnUiThread {
                vm.selectedServerId = docker.id
                vm.activeInfraTab = 0
                vm.navigateTo(Screen.Infra)
                vm.loadDocker()
            }
            await("stack listed", 30_000) { vm.dockerContainers.count { it.name.startsWith("lab-web-") } == 2 }
            shoot("containers")
        } finally {
            runCatching {
                val host = vm.servers.value.single { it.id == original.id }
                vm.executeSshCommand(host, "cd $STACK_DIR && docker compose down -t 1; rm -r $STACK_DIR")
            }
            runCatching { demoStatusBar(on = false) }
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
            runCatching { vm.activeSessions.toList().forEach { vm.disconnectSession(it.id) } }
            runCatching {
                vm.servers.value.filter { it.name in extraNames }.forEach { repository.deleteServerAndDependents(it.id) }
                repository.updateServer(original)
                settings.forEach { (key, value) ->
                    if (value == null) repository.deleteSetting(key) else repository.insertSetting(key, value)
                }
            }
            TerminalSessionManager.clearAll()
        }
    }

    private fun addHost(vm: AppViewModel, name: String, port: Int, user: String, pass: String) {
        composeRule.runOnUiThread {
            vm.addServer(
                name = name, host = "127.0.0.1", port = port, username = user, group = "Lab",
                authType = "password", notes = "", keepAlive = 0, compression = false, proxy = "",
                password = pass,
            ) { error -> assertTrue("addServer reported: $error", error == null) }
        }
    }

    private fun approveHostKey(vm: AppViewModel) {
        composeRule.runOnUiThread { if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true) }
    }

    /**
     * The terminal asks for the keyboard once it is drawn, so this waits for the keyboard before it
     * closes it; Back closes just the keyboard while it is showing.
     */
    private suspend fun hideIme(instrumentation: android.app.Instrumentation) {
        val imeShown = { DeviceShell.run("dumpsys input_method").contains("mInputShown=true") }
        await("keyboard opens", 10_000, soft = true) {
            composeRule.waitForIdle()
            imeShown()
        }
        if (imeShown()) {
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        }
        await("keyboard closes") {
            composeRule.waitForIdle()
            !imeShown()
        }
        // Without this the later pictures can show a focus highlight on the app title.
        instrumentation.setInTouchMode(true)
    }

    private suspend fun shoot(name: String) {
        // What the first draw starts (a row count, a scroll position) is drawn by the next one.
        repeat(3) {
            composeRule.waitForIdle()
            delay(400)
        }
        composeRule.saveScreen("$SHOTS/$name")
    }

    /** Android's demo status bar: a fixed clock, full signal and battery, no notification icons. */
    private fun demoStatusBar(on: Boolean) {
        val demo = "am broadcast -a com.android.systemui.demo -e command"
        if (!on) {
            DeviceShell.run("$demo exit")
            return
        }
        DeviceShell.run("settings put global sysui_demo_allowed 1")
        DeviceShell.run("$demo enter")
        DeviceShell.run("$demo clock -e hhmm 0941")
        DeviceShell.run("$demo notifications -e visible false")
        DeviceShell.run("$demo network -e wifi show -e level 4 -e fully true")
        DeviceShell.run("$demo network -e mobile hide")
        DeviceShell.run("$demo battery -e level 100 -e plugged false")
    }

    private suspend fun await(label: String, timeoutMs: Long = 10_000, soft: Boolean = false, predicate: () -> Boolean) {
        try {
            withTimeout(timeoutMs) { while (!predicate()) delay(150) }
        } catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
            if (!soft) throw AssertionError("$label did not finish within ${timeoutMs}ms", failure)
        }
    }

    private companion object {
        const val LAB_HOST = "E2E Foreground Demo"
        const val SHOTS = "docs-screenshots"
        const val STACK_DIR = "\$HOME/omniterm-e2e/lab-web"
        val STACK = """
            name: lab-web
            services:
              web:
                image: alpine:3.22
                command: ["sleep", "3600"]
                ports: ["8080:80"]
              cache:
                image: alpine:3.22
                command: ["sleep", "3600"]
        """.trimIndent() + "\n"
    }
}

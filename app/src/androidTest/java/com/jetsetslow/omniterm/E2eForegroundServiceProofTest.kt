package com.jetsetslow.omniterm

import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.KEEP_ALIVE_PROMPT_SETTING
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in, sanitized Play-review recording flow for the connected-device foreground service. */
class E2eForegroundServiceProofTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun recordsDisclosurePermissionAndForegroundNotificationWithoutEndpointDetails() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_foreground_proof") == "yes")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = E2eAccessibility(instrumentation)
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val previousKeepAlive = vm.isBackgroundKeepAlive
        val previousFlagSecure = vm.isFlagSecureEnabled
        TerminalSessionManager.clearAll()
        makeKeepAlivePermissionMissing()
        try {
            // Keep endpoint setup completely black in screenrecord. Only the endpoint-free About
            // screen is allowed to become capturable below.
            composeRule.blockE2eScreenshots(vm, true)
            await("sanitized fixture host", 15_000) {
                vm.servers.value.any { it.name == SAFE_HOST_LABEL }
            }
            val host = requireNotNull(vm.servers.value.find { it.name == SAFE_HOST_LABEL })
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Shell)
                vm.selectedServerId = host.id
                vm.connectTerminal()
            }
            await("proof SSH session", 25_000) { !vm.isTerminalConnecting && vm.currentSession != null }
            val sessionId = requireNotNull(vm.currentSession).id
            composeRule.runOnUiThread {
                vm.saveBackgroundKeepAliveToggle(true)
                vm.sendSessionToBackground(sessionId)
                vm.navigateTo(Screen.About)
            }
            await("background keep-alive setting", 5_000) { vm.isBackgroundKeepAlive }
            askKeepAliveQuestionAgain(vm)
            composeRule.blockE2eScreenshots(vm, false)
            composeRule.waitForIdle()
            DeviceShell.run("input keyevent KEYCODE_WAKEUP")
            DeviceShell.run("wm dismiss-keyguard")
            await("foreground-service disclosure", 10_000) {
                device.hasText("Keep sessions active in background?")
            }
            grantKeepAlivePermissions(device)
            val notificationManager = composeRule.activity.getSystemService(NotificationManager::class.java)
            await("foreground service notification post", 10_000) {
                notificationManager.activeNotifications.any { status ->
                    val title = status.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    title == "OmniTerm Service" || title.startsWith("Terminal: $SAFE_HOST_LABEL")
                }
            }
            DeviceShell.run("input keyevent KEYCODE_HOME")
            delay(2_000)
            DeviceShell.run("cmd statusbar expand-notifications")
            await("foreground service notification", 10_000) {
                device.hasText("OmniTerm Service") || device.hasText("Background SSH session", contains = true)
            }
            delay(5_000)
        } finally {
            DeviceShell.run("cmd statusbar collapse")
            composeRule.runOnUiThread {
                vm.closeAllSessions()
                vm.saveBackgroundKeepAliveToggle(previousKeepAlive)
            }
            runCatching { restoreBatteryWhitelist() }
            runCatching { composeRule.blockE2eScreenshots(vm, previousFlagSecure) }
        }
    }

    /**
     * Extends the proof above to demonstrate the service is ESSENTIAL, in the same single
     * foregrounded Activity (a separate prepare/record split cannot reliably bring the record
     * Activity to front). A live SSH session streams a monotonic heartbeat on camera; enabling
     * keep-alive raises the in-app disclosure and system permission prompt; Home backgrounds the
     * app; the foreground-service notification appears; returning shows the SAME session's counter
     * still advancing — continuity that is only possible because the service held the connection.
     *
     * Everything on camera is synthetic: a demo SSH container (hostname `atlas-prod`, user `demo`)
     * on the disposable lab, addressed through a documentation IP the driver NATs to the lab, so
     * no real endpoint renders. The demo container is created and torn down while FLAG_SECURE is
     * on (off camera), mirroring the proof flow's black setup window.
     */
    @Test
    fun recordsForegroundServiceKeepingASessionAliveAcrossBackgrounding() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_foreground_essential") == "yes")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = E2eAccessibility(instrumentation)
        val context = instrumentation.targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val previousKeepAlive = vm.isBackgroundKeepAlive
        val previousFlagSecure = vm.isFlagSecureEnabled
        var demoId: Int? = null
        TerminalSessionManager.clearAll()
        makeKeepAlivePermissionMissing()
        try {
            // ---- Off-camera setup under FLAG_SECURE: point at the demo fixture. ----
            //
            // This used to SSH into whichever host was seeded and `docker run` an alpine sshd there,
            // which made the whole flow depend on that host having a Docker daemon -- the seeded
            // `omniterm-test-direct` has tmux but no docker, so the case simply could not run. The
            // demo endpoint is now a first-class fixture (`omniterm-test-demo`, hostname
            // `atlas-prod`, user `demo`, published on 2299); see scripts/test-hosts/docker-compose.yml.
            //
            // The row is created against the endpoint that actually answers and is only relabelled
            // to the sanitized address once the session is live. Inserting `192.0.2.10` up front and
            // connecting to it could never work off a lab where that TEST-NET-1 address is routed;
            // this is the same connect-then-relabel order E2ePlayStoreScreenshotFixture already uses.
            composeRule.blockE2eScreenshots(vm, true)

            val args = InstrumentationRegistry.getArguments()
            val demoHost = args.getString("omniterm_e2e_demo_host") ?: "127.0.0.1"
            val demoPort = args.getString("omniterm_e2e_demo_port")?.toIntOrNull() ?: 2299
            // The generated fixture password from scripts/test-hosts/.env, deliberately not
            // hard-coded here: omniterm_e2e_demo_password=@OMNITERM_TEST_PASSWORD.
            val demoPassword = E2eArgs.require("omniterm_e2e_demo_password")

            repository.getAllServers().filter { it.name == "atlas-prod" }.forEach { repository.deleteServerAndDependents(it.id) }
            val id = repository.insertServer(
                ServerEntity(
                    name = "atlas-prod", host = demoHost, port = demoPort, username = "demo",
                    authPassword = demoPassword, groupName = "Production", status = "online", lastLatency = 12,
                ),
            ).toInt()
            demoId = id
            composeRule.runOnUiThread { vm.removeKnownHost("$demoHost:$demoPort") }
            await("demo row visible", 10_000) { vm.servers.value.any { it.id == id } }
            composeRule.runOnUiThread { vm.closeAllSessions() }
            await("setup session closed", 20_000) { vm.activeSessions.isEmpty() }
            TerminalSessionManager.clearAll()

            // ---- On-camera: connect the demo host and stream a heartbeat. ----
            composeRule.runOnUiThread {
                vm.navigateTo(Screen.Shell)
                vm.selectedServerId = id
                vm.connectTerminal()
            }
            await("demo session", 45_000) {
                if (vm.offlineConnectPromptServer != null) composeRule.runOnUiThread { vm.connectTerminalConfirmedOffline() }
                if (vm.pendingHostKeyApproval != null) composeRule.runOnUiThread { vm.approveHostKey(true) }
                !vm.isTerminalConnecting && vm.currentSession != null
            }
            assertNull(vm.terminalConnectError)
            val session = requireNotNull(vm.currentSession)
            val sessionId = session.id
            await("demo prompt", 15_000) { vm.terminalBufferTextFor(session, full = true).contains("atlas-prod") }
            vm.pasteText("clear; i=0; while true; do i=\$((i+1)); printf 'session heartbeat %04d\\n' \"\$i\"; sleep 1; done\n")
            await("heartbeat stream", 15_000) { vm.terminalBufferTextFor(session, full = true).contains("session heartbeat 0003") }

            // Only now, with the session established and the screen still private, swap the visible
            // address for the sanitized one. Nothing reconnects, so the live session is unaffected.
            repository.getServerById(id)?.let { repository.updateServer(it.copy(host = "192.0.2.10")) }
            await("sanitized address on screen", 10_000) {
                vm.servers.value.find { it.id == id }?.host == "192.0.2.10"
            }

            // ---- Disclosure + permission, exactly as the proof flow (background to About). ----
            composeRule.runOnUiThread {
                vm.saveBackgroundKeepAliveToggle(true)
                vm.sendSessionToBackground(sessionId)
                vm.navigateTo(Screen.About)
            }
            await("background keep-alive setting", 5_000) { vm.isBackgroundKeepAlive }
            askKeepAliveQuestionAgain(vm)
            composeRule.blockE2eScreenshots(vm, false)
            composeRule.waitForIdle()
            DeviceShell.run("input keyevent KEYCODE_WAKEUP")
            DeviceShell.run("wm dismiss-keyguard")
            await("foreground-service disclosure", 10_000) { device.hasText("Keep sessions active in background?") }
            grantKeepAlivePermissions(device)
            val notificationManager = composeRule.activity.getSystemService(NotificationManager::class.java)
            await("foreground service notification post", 10_000) {
                notificationManager.activeNotifications.any { status ->
                    val title = status.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    title == "OmniTerm Service" || title.startsWith("Terminal: atlas-prod")
                }
            }

            // ---- Essentiality: re-attach so the heartbeat is on screen, then Home + return. ----
            composeRule.runOnUiThread {
                vm.attachSession(sessionId)
                vm.navigateTo(Screen.Shell)
            }
            await("heartbeat on screen", 15_000) {
                vm.currentSession?.id == sessionId && vm.terminalBufferTextFor(session, full = true).contains("session heartbeat 00")
            }
            delay(3_000)
            DeviceShell.run("input keyevent KEYCODE_HOME")
            delay(3_000)
            DeviceShell.run("cmd statusbar expand-notifications")
            await("shade shows service", 10_000) {
                device.hasText("OmniTerm Service") || device.hasText("atlas-prod", contains = true)
            }
            delay(4_000)
            DeviceShell.run("cmd statusbar collapse")
            delay(1_000)
            // Return to the SAME task (resume, not a fresh Activity) via the launcher intent, so the
            // compose rule's Activity handle stays valid for teardown. A bare component `am start`
            // could start a new task instance and null out the rule's handle at close().
            DeviceShell.run(
                "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                    "-n ${context.packageName}/com.jetsetslow.omniterm.MainActivity " +
                    "-f 0x10200000", // FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
            await("session still live after return", 15_000) {
                vm.currentSession?.id == sessionId && vm.terminalBufferTextFor(session, full = true).contains("session heartbeat 00")
            }
            val countBefore = latestHeartbeat(vm.terminalBufferTextFor(session, full = true))
            delay(6_000)
            val countAfter = latestHeartbeat(vm.terminalBufferTextFor(session, full = true))
            assertTrue("heartbeat did not keep advancing ($countBefore -> $countAfter)", countAfter > countBefore)
            delay(3_000)
        } finally {
            DeviceShell.run("cmd statusbar collapse")
            // Teardown runs on the main-thread executor directly (not composeRule.runOnUiThread),
            // because the on-camera Home+return may have left the rule's Activity handle stale — a
            // runOnUiThread against it can NPE. The ViewModel and repository work regardless.
            val mainExecutor = androidx.core.content.ContextCompat.getMainExecutor(
                InstrumentationRegistry.getInstrumentation().targetContext,
            )
            fun onMain(block: () -> Unit) {
                val done = java.util.concurrent.CountDownLatch(1)
                mainExecutor.execute { runCatching(block); done.countDown() }
                done.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            // Stop the heartbeat loop and remove the demo container off camera.
            runCatching {
                val live = vm.currentSession ?: vm.activeSessions.firstOrNull { it.serverId == demoId }
                if (live != null) {
                    onMain { vm.attachSession(live.id) }
                    onMain { vm.isCtrlPressed = true; vm.typeText("c") }
                    delay(500)
                    vm.pasteText("docker rm -f omniterm-demo >/dev/null 2>&1; printf '%s%s\\n' 'DEMO-' 'GONE'\n")
                    runCatching { await("demo removed", 60_000) { vm.terminalBufferTextFor(live, full = true).contains("DEMO-GONE") } }
                }
            }
            onMain {
                vm.closeAllSessions()
                vm.saveBackgroundKeepAliveToggle(previousKeepAlive)
            }
            runCatching { restoreBatteryWhitelist() }
            runCatching { composeRule.blockE2eScreenshots(vm, previousFlagSecure) }
            runCatching {
                demoId?.let { repository.getAllServers().filter { s -> s.id == it }.forEach { s -> repository.deleteServerAndDependents(s.id) } }
            }
            TerminalSessionManager.clearAll()
        }
    }

    /**
     * The disclosure dialog only appears while a keep-alive permission is missing
     * (`keepAlivePermissionsMissing`): it is correctly suppressed once POST_NOTIFICATIONS is
     * granted and the app is battery-whitelisted. A first run on a fresh install starts
     * denied, but the Allow this suite clicks, and earlier sweep suites granting the
     * permission, leave it granted for the next test -- which then waits forever for a
     * dialog the product rightly does not show. Removing the battery exemption before each
     * test re-establishes the missing-permission precondition without revoking the runtime
     * permission (a `pm revoke` mid-run kills the instrumentation process: "permissions
     * revoked"). Wait until the exemption is actually gone; [restoreBatteryWhitelist]
     * puts it back in teardown for the suites that follow.
     */
    private fun makeKeepAlivePermissionMissing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val powerManager = context.getSystemService(PowerManager::class.java)
        fun exempt() = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        if (!exempt()) return
        instrumentation.uiAutomation.executeShellCommand(
            "dumpsys deviceidle whitelist -${context.packageName}",
        ).close()
        val until = SystemClock.uptimeMillis() + 5_000
        while (exempt()) {
            check(SystemClock.uptimeMillis() < until) { "the battery optimization exemption was not removed" }
            Thread.sleep(100)
        }
    }

    private fun restoreBatteryWhitelist() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.executeShellCommand(
            "dumpsys deviceidle whitelist +${instrumentation.targetContext.packageName}",
        ).close()
    }

    /**
     * Grant Permissions on the disclosure dialog, then return from Android's screens. When
     * POST_NOTIFICATIONS is still missing the system permission dialog comes first; when an
     * earlier test or suite already granted it, the product goes straight to the neutral
     * battery-optimization list. Wait for either screen, click Allow only in the first
     * case, and always return immediately from the battery list (the recording pipeline
     * removes that transition so other app names are never in the uploadable proof).
     */
    private suspend fun grantKeepAlivePermissions(device: E2eAccessibility) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        delay(4_000)
        device.clickText("Grant Permissions")
        await("Android notification permission or battery settings", 10_000) {
            device.hasText("Allow") || batterySettingsForeground(instrumentation)
        }
        if (device.hasText("Allow")) {
            delay(4_000)
            device.clickText("Allow")
            delay(1_000)
        }
        DeviceShell.run("input keyevent KEYCODE_BACK")
        delay(3_000)
    }

    private fun batterySettingsForeground(instrumentation: Instrumentation): Boolean =
        instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"

    private fun latestHeartbeat(buffer: String): Int =
        Regex("session heartbeat (\\d{4})").findAll(buffer).lastOrNull()?.groupValues?.get(1)?.toIntOrNull() ?: -1

    /**
     * "Keep sessions active in background?" is asked once and its answer kept (owner, 2026-11-22).
     * A recording shows it being asked, so forget an answer from an earlier run first.
     */
    private suspend fun askKeepAliveQuestionAgain(vm: AppViewModel) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        AppRepository(AppDatabase.getDatabase(context)).deleteSetting(KEEP_ALIVE_PROMPT_SETTING)
        await("keep-alive question unanswered", 5_000) { !vm.keepAlivePromptAnswered }
    }

    private suspend fun await(label: String, timeoutMs: Long, predicate: () -> Boolean) {
        try {
            withTimeout(timeoutMs) { while (!predicate()) delay(100) }
        } catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$label did not finish within ${timeoutMs}ms", failure)
        }
    }

    private companion object { const val SAFE_HOST_LABEL = "E2E Foreground Demo" }
}

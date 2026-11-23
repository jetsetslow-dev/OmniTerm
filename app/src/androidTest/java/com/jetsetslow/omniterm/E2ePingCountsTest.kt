package com.jetsetslow.omniterm

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HostCheck
import com.jetsetslow.omniterm.ui.NetworkTab
import com.jetsetslow.omniterm.ui.PingEnd
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Every ping surface's count on the API 35 emulator (owner, 2026-11-23, item 2), pinging the
 * phone's own loopback, so it needs no host on the computer:
 * - Tools → Ping and a host's Ping pop-up: an empty count is refused (digits only can be typed),
 *   3 sends three, 0 runs until stopped, and leaving the screen or sending OmniTerm to the
 *   background stops it: Android's `ping` is gone from `ps -A` within a few seconds, and the
 *   screen says why it stopped;
 * - a ping alert check takes 1 to 10: 0, 11 and nothing are refused with the reason, and 3 shows
 *   its loss.
 * Run with `./scripts/test-hosts.sh suite E2ePingCountsTest omniterm_e2e_ping=yes`. Screenshots
 * `ping-*`, `host-ping-*` and `alert-ping-*` land in the app's files folder. Everything it adds is
 * removed again.
 */
class E2ePingCountsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun everyPingSurfaceTakesACountAndStopsWhenLeft() {
        assumeTrue(E2eArgs.on("omniterm_e2e_ping"))
        val context = instrumentation.targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        fun has(tag: String) = composeRule.showsNode(hasTestTag(tag))
        fun shows(text: String) = composeRule.showsNode(hasText(text, substring = true))
        val originalAlerts = vm.alertsEnabled
        val host = runBlocking {
            // Pings need no SSH: nothing listens on the port, so no sign-in or host key prompt opens.
            repository.insertServer(ServerEntity(name = HOST, host = LOOPBACK, port = NO_SSH_PORT, username = "e2e", authType = "password")).toInt()
        }
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.id == host } }
        val saved = vm.servers.value.single { it.id == host }
        // Each surface remembers its count, also from an earlier run: start as a new install does.
        val savedCounts = COUNT_KEYS.associateWith { runBlocking { repository.getSetting(it) } }
        runBlocking { COUNT_KEYS.forEach { repository.deleteSetting(it) } }
        composeRule.runOnUiThread { vm.toolPingCount = "4"; vm.hostPingCount = "4" }
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            composeRule.runOnUiThread {
                vm.isAppLocked = false
                vm.portScannerTarget = LOOPBACK
                vm.activeNetworkTab = NetworkTab.PING
                vm.navigateTo(Screen.Network)
            }
            composeRule.waitUntil(15_000) { has("ping.count") }

            // Only digits go in, and no count is no ping.
            composeRule.onNodeWithTag("ping.count").performTextReplacement("x3")
            composeRule.runOnIdle { assertEquals("3", vm.toolPingCount) }
            composeRule.onNodeWithTag("ping.count").performTextReplacement("")
            composeRule.onNodeWithTag("ping.start").assertIsNotEnabled()
            composeRule.waitUntil(5_000) { shows("Required") }
            composeRule.saveScreen("ping-tab-invalid")

            // Three, and the tab says how it went.
            composeRule.onNodeWithTag("ping.count").performTextReplacement("3")
            composeRule.onNodeWithTag("ping.start").assertIsEnabled().performClick()
            composeRule.waitUntil(20_000) { vm.toolPing.end == PingEnd.Done }
            composeRule.waitUntil(5_000) { shows("Done: 3 sent, 3 received, 0% lost") }
            composeRule.saveScreen("ping-tab-count-3")

            // Until stopped, then away from the tab: the ping process ends.
            composeRule.onNodeWithTag("ping.count").performTextReplacement("0")
            composeRule.onNodeWithTag("ping.start").performClick()
            composeRule.waitUntil(20_000) { (vm.toolPing.tally?.received ?: 0) >= 3 }
            composeRule.waitUntil(5_000) { shows("until you stop it") }
            assertTrue("ping runs on the phone", pingProcesses().isNotEmpty())
            composeRule.saveScreen("ping-tab-until-stopped")
            // The test's clock draws a frame only when asked: waitForIdle is the frame that leaves the
            // tab, which on the phone comes at once. The time counts from the tap.
            val left = System.nanoTime()
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
            composeRule.waitForIdle()
            report("Ping tab, left the screen", waitForNoPing(left))
            composeRule.runOnUiThread { vm.navigateTo(Screen.Network) }
            composeRule.waitUntil(10_000) { shows("Stopped: you left the screen.") }
            composeRule.saveScreen("ping-tab-stopped-left-screen")

            // Until stopped, then OmniTerm to the background.
            composeRule.onNodeWithTag("ping.start").performClick()
            composeRule.waitUntil(20_000) { (vm.toolPing.tally?.received ?: 0) >= 2 }
            toBackground()
            report("Ping tab, app in the background", waitForNoPing())
            bringBack()
            composeRule.waitUntil(15_000) { shows("Stopped: OmniTerm went to the background.") }
            composeRule.saveScreen("ping-tab-stopped-background")
            assertEquals("the tab keeps its count", "0", runBlocking { repository.getSetting("ping_count_tools") })

            // A host's Ping: its own count, 4 at first.
            composeRule.runOnUiThread { vm.navigateTo(Screen.Servers); vm.runHostCheck(saved, HostCheck.Ping) }
            composeRule.waitUntil(20_000) { vm.hostPing.end == PingEnd.Done }
            composeRule.waitUntil(5_000) { shows("Done: 4 sent, 4 received, 0% lost") }
            composeRule.onNodeWithTag("ping.count").performTextReplacement("")
            composeRule.onNodeWithTag("hostCheck.again").assertIsNotEnabled()
            composeRule.waitUntil(5_000) { shows("Required") }
            composeRule.saveScreen("host-ping-invalid")
            composeRule.onNodeWithTag("ping.count").performTextReplacement("3")
            composeRule.onNodeWithTag("hostCheck.again").performClick()
            composeRule.waitUntil(20_000) { vm.hostPing.end == PingEnd.Done && vm.hostPing.tally?.count == 3 }
            composeRule.waitUntil(5_000) { shows("Done: 3 sent, 3 received, 0% lost") }
            composeRule.saveScreen("host-ping-count-3")
            composeRule.onNodeWithTag("ping.count").performTextReplacement("0")
            composeRule.onNodeWithTag("hostCheck.again").performClick()
            composeRule.waitUntil(20_000) { (vm.hostPing.tally?.received ?: 0) >= 3 && vm.hostPing.running }
            composeRule.waitUntil(5_000) { shows("until you stop it") }
            composeRule.saveScreen("host-ping-until-stopped")
            assertTrue("ping runs on the phone", pingProcesses().isNotEmpty())
            // The count field left the keyboard up, and a first Back would only hide it.
            Espresso.closeSoftKeyboard()
            val closed = System.nanoTime()
            Espresso.pressBack()
            report("Host Ping, pop-up closed", waitForNoPing(closed))
            composeRule.runOnIdle { assertEquals(null, vm.hostCheck) }

            composeRule.runOnUiThread { vm.runHostCheck(saved, HostCheck.Ping) }
            composeRule.waitUntil(20_000) { (vm.hostPing.tally?.received ?: 0) >= 2 && vm.hostPing.running }
            toBackground()
            report("Host Ping, app in the background", waitForNoPing())
            bringBack()
            composeRule.waitUntil(15_000) { shows("Stopped: OmniTerm went to the background.") }
            composeRule.saveScreen("host-ping-stopped-background")
            composeRule.runOnUiThread { vm.closeHostCheck() }
            assertEquals("the pop-up keeps its count", "0", runBlocking { repository.getSetting("ping_count_host") })

            // A ping check: 1 to 10, and 0 says why not.
            TestNotifications.allow()
            vm.saveAlertsEnabled(true)
            composeRule.runOnUiThread { vm.activeAlertsTab = 1; vm.navigateTo(Screen.Alerts) }
            composeRule.waitUntil(15_000) { composeRule.showsNode(hasContentDescription("Add")) }
            composeRule.onNodeWithContentDescription("Add").performClick()
            composeRule.waitUntil(10_000) { shows("Add Alert Rule Trigger") }
            composeRule.onNodeWithContentDescription("Choose hosts").performClick()
            composeRule.onNodeWithText(HOST).performClick()
            composeRule.onNodeWithText("Done").performClick()
            composeRule.onNodeWithText(EndpointChecks.PING).performScrollTo().performClick()
            composeRule.onNodeWithTag("alertRule.target").performScrollTo().performTextReplacement(LOOPBACK)
            composeRule.waitUntil(5_000) { has("alertRule.pingCount") }
            composeRule.onNodeWithTag("alertRule.pingCount").performScrollTo().performTextReplacement("0")
            composeRule.waitUntil(5_000) { shows("A check runs by itself, so it cannot ping until stopped: pick 1 to 10.") }
            composeRule.onNodeWithText("Confirm").assertIsNotEnabled()
            composeRule.saveScreen("alert-ping-count-0")
            for (bad in listOf("11", "")) {
                composeRule.onNodeWithTag("alertRule.pingCount").performTextReplacement(bad)
                composeRule.waitUntil(5_000) { shows("Pick 1 to 10 pings.") }
                composeRule.onNodeWithText("Confirm").assertIsNotEnabled()
            }
            composeRule.onNodeWithTag("alertRule.pingCount").performTextReplacement("3")
            val fields = composeRule.onAllNodes(hasSetTextAction())
            fields[fields.fetchSemanticsNodes().size - 1].performScrollTo().performTextReplacement(NOTE)
            composeRule.onNodeWithText("Confirm").assertIsEnabled().performClick()
            composeRule.waitUntil(10_000) { vm.alertRules.value.any { it.notes == NOTE } }
            val rule = vm.alertRules.value.single { it.notes == NOTE }
            assertEquals(3, rule.pingCount)
            composeRule.waitUntil(45_000) { vm.endpointCheckResults[rule.id to host] != null }
            val summary = vm.endpointCheckResults.getValue(rule.id to host).summary
            assertTrue(summary, summary.endsWith("average, 0% lost (3 of 3 replied)"))
            composeRule.waitUntil(10_000) { shows("3 of 3 replied") }
            composeRule.saveScreen("alert-ping-count-3")
        } catch (e: Throwable) {
            saveE2eScreen("ping-failure")
            android.util.Log.i("E2ePingCounts", "at failure: ${composeRule.runOnIdle { "screen ${vm.currentScreen}, check ${vm.hostCheck}, host ping ${vm.hostPing.running} ${vm.hostPing.end} ${vm.hostPing.lines}, tab ping ${vm.toolPing.running} ${vm.toolPing.end}" }}")
            throw e
        } finally {
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
            vm.alertRules.value.filter { it.notes == NOTE }.forEach(vm::deleteAlertRule)
            runCatching { composeRule.waitUntil(10_000) { vm.alertRules.value.none { it.notes == NOTE } } }
            vm.saveAlertsEnabled(originalAlerts)
            composeRule.runOnUiThread {
                vm.stopPing()
                vm.closeHostCheck()
                vm.servers.value.find { it.id == host }?.let { vm.deleteServer(it) }
            }
            composeRule.waitUntil(15_000) { vm.servers.value.none { it.id == host } }
            runBlocking {
                savedCounts.forEach { (key, value) -> if (value == null) repository.deleteSetting(key) else repository.insertSetting(key, value) }
            }
        }
    }

    private fun shell(command: String): String {
        val out = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(out).bufferedReader().use { it.readText() }
    }

    /** Android's `ping` processes now, as `adb shell ps -A` lists them (with their state: Z is a zombie). */
    private fun pingProcesses(): List<String> =
        shell("ps -A -o PID,S,NAME").lines().map(String::trim).filter { it.endsWith(" ping") }

    /** What a left-over ping is: its command, its parent, and the signals it blocks and ignores. */
    private fun describe(line: String): String {
        val pid = line.substringBefore(' ')
        val ps = shell("ps -o PID,PPID,ARGS -p $pid").lines().drop(1).joinToString(" ").trim()
        val signals = shell("cat /proc/$pid/status").lines().filter { it.startsWith("Sig") }.joinToString(" ")
        return "$ps; $signals"
    }

    /** Milliseconds from [started] until no `ping` runs; fails after ten seconds, listing what it saw. */
    private fun waitForNoPing(started: Long = System.nanoTime()): Long {
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        val seen = mutableListOf<String>()
        while (true) {
            val now = pingProcesses()
            seen += "${elapsed()} ms: $now"
            if (now.isEmpty()) break
            check(elapsed() < 10_000) { "ping still running (${now.joinToString(transform = ::describe)}): ${seen.take(3)}…" }
            Thread.sleep(100)
        }
        android.util.Log.i("E2ePingCounts", "ps: $seen")
        return elapsed()
    }

    private fun report(what: String, ms: Long) {
        android.util.Log.i("E2ePingCounts", "$what: no ping process after $ms ms")
        println("E2ePingCounts: $what: no ping process after $ms ms")
    }

    /** Another app over OmniTerm, as the App Lock suites send it to the background: OmniTerm stops. */
    private fun toBackground() {
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    }

    private fun bringBack() {
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        instrumentation.waitForIdleSync()
    }

    private companion object {
        const val HOST = "E2E Ping loopback"
        const val NOTE = "E2E ping counts"
        const val LOOPBACK = "127.0.0.1"
        const val NO_SSH_PORT = 9
        val COUNT_KEYS = listOf("ping_count_tools", "ping_count_host")
    }
}

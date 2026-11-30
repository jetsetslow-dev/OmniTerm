package com.jetsetslow.omniterm

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.CONTROL_MODE_ROW_TAG
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Term on the repository's fixture hosts (owner, 2026-11-23, Unit A's leftovers): A, the `direct`
 * host; B, the `keyauth` host, which answers but refuses the password; C, a port nothing listens
 * on, so a host that is down.
 * - a tap on the words "Attach in control mode" ticks its box;
 * - B's failed connect stays with B: A does not show it, and B shows it again on return;
 * - C's failed connect shows on C's own card, though C is offline and Term lists online hosts;
 * - a split pane's picker offers the choice for each tmux host.
 * Run with `./scripts/test-hosts.sh suite E2eTermHostErrorsTest omniterm_e2e_term_hosts=yes user pass`.
 * Screenshots `term-*` land in the app's files folder. Everything it adds is removed again.
 */
class E2eTermHostErrorsTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun aFailedConnectStaysWithItsHostAndTheTmuxChoiceIsEverywhere() {
        assumeTrue(E2eArgs.on("omniterm_e2e_term_hosts"))
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        fun shows(text: String) = composeRule.showsNode(hasText(text, substring = true))
        fun host(name: String, port: Int) = runBlocking {
            repository.insertServer(
                ServerEntity(
                    name = name, host = LOOPBACK, port = port, username = user, authType = "password",
                    authPassword = pass, persistentSession = true,
                ),
            ).toInt()
        }
        val a = host(HOST_A, 2201)
        val b = host(HOST_B, 2202)
        val c = host(HOST_C, NOTHING_LISTENS)
        val ours = setOf(a, b, c)
        composeRule.waitUntil(15_000) { vm.servers.value.count { it.id in ours } == 3 }
        fun server(id: Int) = vm.servers.value.single { it.id == id }
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            runBlocking {
                // The fixtures' keys are new to a fresh phone: trust them, as the user would.
                E2eLabHosts.approvingHostKeys(vm, listOf(LOOPBACK)) {
                    composeRule.runOnUiThread { vm.isAppLocked = false }
                    // Their first check: A and B answer (B then refuses the password), C does not.
                    composeRule.waitUntil(90_000) {
                        composeRule.runOnIdle { vm.isPickableHost(server(a)) && vm.isPickableHost(server(b)) && vm.probedServerIds[c] == true }
                    }

                    // The words tick the box, on A's connect card.
                    composeRule.runOnUiThread { vm.selectedServerId = a; vm.navigateTo(Screen.Shell) }
                    composeRule.waitUntil(15_000) { composeRule.showsNode(hasTestTag(CONTROL_MODE_ROW_TAG)) }
                    val before = composeRule.runOnIdle { vm.tmuxControlModeFor(server(a)) }
                    composeRule.onNodeWithText(CHOICE).performClick()
                    composeRule.waitUntil(5_000) { composeRule.runOnIdle { vm.tmuxControlModeFor(server(a)) } != before }
                    composeRule.saveScreen("term-control-mode-label-ticks")
                    composeRule.onNodeWithText(CHOICE).performClick()
                    composeRule.waitUntil(5_000) { composeRule.runOnIdle { vm.tmuxControlModeFor(server(a)) } == before }

                    // B's connect fails, and the error is B's.
                    val error = failedConnect(vm, b)
                    val shown = error.lineSequence().first().take(40)
                    composeRule.waitUntil(10_000) { shows(shown) && shows(HOST_B) }
                    composeRule.saveScreen("term-error-on-its-host")

                    composeRule.runOnUiThread { vm.selectedServerId = a }
                    composeRule.waitUntil(10_000) { composeRule.runOnIdle { vm.terminalConnectError } == null && shows(HOST_A) }
                    composeRule.waitForIdle()
                    assertFalse("B's error is not A's", shows(shown))
                    composeRule.saveScreen("term-other-host-no-error")

                    composeRule.runOnUiThread { vm.selectedServerId = b }
                    composeRule.waitUntil(10_000) { shows(shown) }
                    assertEquals(error, composeRule.runOnIdle { vm.terminalConnectError })
                    composeRule.saveScreen("term-error-back-on-its-host")
                    composeRule.runOnUiThread { vm.dismissTerminalConnectError() }

                    // C is down: its connect, from the Hosts tab past the offline question, fails on
                    // C's own card, not on A's in its place.
                    composeRule.runOnUiThread { vm.navigateTo(Screen.Servers) }
                    val down = failedConnect(vm, c)
                    composeRule.waitUntil(10_000) { shows(down.lineSequence().first().take(40)) }
                    composeRule.waitForIdle()
                    assertTrue("C's own card", shows(HOST_C))
                    assertFalse("not A's card", shows(HOST_A))
                    composeRule.saveScreen("term-offline-host-error-on-its-card")
                    composeRule.runOnUiThread { vm.dismissTerminalConnectError() }

                    // A split pane's picker: the choice for each tmux host under New session.
                    composeRule.runOnUiThread { vm.selectedServerId = a; vm.enterMultiSsh() }
                    composeRule.waitUntil(15_000) { shows(PANE_PICKER) }
                    composeRule.onAllNodesWithText(PANE_PICKER)[0].performClick()
                    composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText(CHOICE).fetchSemanticsNodes().size >= 2 }
                    composeRule.saveScreen("term-split-pane-tmux-choice")
                    Espresso.pressBack()
                }
            }
        } catch (e: Throwable) {
            saveE2eScreen("term-failure")
            throw e
        } finally {
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
            composeRule.runOnUiThread {
                vm.exitMultiSsh()
                vm.servers.value.filter { it.id in ours }.forEach { vm.deleteServer(it) }
            }
            composeRule.waitUntil(15_000) { vm.servers.value.none { it.id in ours } }
        }
    }

    /** Connects to [host] as its Connect does, past the offline question, and returns how it failed. */
    private fun failedConnect(vm: AppViewModel, host: Int): String {
        composeRule.runOnUiThread { vm.selectedServerId = host; vm.connectTerminal() }
        composeRule.waitUntil(60_000) {
            var failed = false
            composeRule.runOnUiThread {
                if (vm.offlineConnectPromptServer != null) vm.connectTerminalConfirmedOffline()
                failed = vm.selectedServerId == host && vm.terminalConnectError != null && !vm.isTerminalConnecting
            }
            failed
        }
        return composeRule.runOnIdle { checkNotNull(vm.terminalConnectError) }
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val NOTHING_LISTENS = 9
        const val HOST_A = "E2E Term A"
        const val HOST_B = "E2E Term B"
        const val HOST_C = "E2E Term C"
        const val CHOICE = "Attach in control mode"
        const val PANE_PICKER = "Choose session or host"
    }
}

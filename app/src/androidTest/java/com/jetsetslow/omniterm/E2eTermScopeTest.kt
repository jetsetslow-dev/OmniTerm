package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.INFO_HINT_TAG
import com.jetsetslow.omniterm.ui.INFO_HINT_TEXT_TAG
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TermSessionScope
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Term, against the repository's SSH fixture (owner, 2026-12-01):
 * - "add an option all to see all connected and backgrounded terminals which should be the
 *   default": a session open on the fixture host is listed on another host's Term, under All
 *   hosts; This host shows that host's connect card, and the choice is saved;
 * - "attach in control mode has a little i next to it tapping it does nothing": a tap on the "i"
 *   opens what control mode does, on a 48 dp target, and Close closes it.
 *
 * Run with `./scripts/test-hosts.sh suite E2eTermScopeTest omniterm_e2e_term_scope=yes`, after
 * [E2eLabHostProvisioner]. `keep_copy=yes` leaves its second host behind (a layout dump from
 * outside cannot run while a suite does). Screenshots `term-scope-*` in the app's files folder. Everything it adds is
 * removed again.
 */
class E2eTermScopeTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test fun anotherHostsTermListsTheSessionAndTheInfoOpensOnATap() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_term_scope") == "yes")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST } }
        val host = vm.servers.value.single { it.name == HOST }
        val originalScope = vm.termSessionScope
        val originalScreen = vm.currentScreen
        val originalSelected = vm.selectedServerId
        repository.getAllServers().filter { it.name == COPY }.forEach { repository.deleteServerAndDependents(it.id) }
        // A second host with no session, kept with tmux so its new-session options show. Online, as
        // the fixture is: Term shows an offline host only while it has a session.
        val copyId = repository.insertServer(host.copy(id = 0, name = COPY, persistentSession = true, status = "online")).toInt()
        TerminalSessionManager.clearAll()
        val screenshotsBlocked = composeRule.allowE2eScreenshots(vm)
        try {
            composeRule.waitUntil(15_000) { vm.servers.value.any { it.id == copyId } }
            composeRule.runOnUiThread { vm.updateTermSessionScope(TermSessionScope.All) }
            // A plain session on the fixture host, then off to the background as OPEN's list does.
            composeRule.runOnUiThread {
                vm.isAppLocked = false
                vm.selectedServerId = host.id
                vm.navigateTo(Screen.Shell)
                vm.connectTerminal()
            }
            composeRule.waitUntil(30_000) {
                composeRule.runOnUiThread {
                    if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true)
                    if (vm.offlineConnectPromptServer != null) vm.connectTerminalConfirmedOffline()
                }
                !vm.isTerminalConnecting && vm.currentSession?.isConnected == true
            }
            composeRule.runOnUiThread {
                vm.currentSessionId = null
                vm.selectedServerId = copyId
            }
            // The terminal's keyboard would cover the new-session button below the list.
            androidx.test.espresso.Espresso.closeSoftKeyboard()

            // All hosts, the default: the other host's Term lists the fixture host's session.
            composeRule.waitUntil(10_000) { composeRule.showsNode(hasTestTag("term.scope.${TermSessionScope.All.settingValue}")) }
            composeRule.onNodeWithTag("term.scope.${TermSessionScope.All.settingValue}").assertIsSelected()
            composeRule.waitUntil(10_000) { composeRule.showsNode(hasText(HOST)) }
            composeRule.waitUntil(10_000) { composeRule.showsNode(hasText("New session…", substring = true)) }
            composeRule.saveScreen("term-scope-1-all-hosts")

            // The "i" next to Attach in control mode: a tap opens what it does; Close closes it.
            // The choice itself now lives in the new-session host picker (per persistent host).
            // Both the provisioned Split Persistent host and this suite's copy are persistent,
            // so the picker shows two hints; the copy's is last in saved-host order, and it
            // sits below the picker's fold, so scroll it in first.
            composeRule.onNodeWithText("New session…").performClick()
            composeRule.waitUntil(5_000) { composeRule.showsNode(hasTestTag(INFO_HINT_TAG)) }
            val hintCount = composeRule.onAllNodesWithTag(INFO_HINT_TAG).fetchSemanticsNodes().size
            composeRule.onAllNodesWithTag(INFO_HINT_TAG)[hintCount - 1].performScrollTo()
            composeRule.onAllNodesWithTag(INFO_HINT_TAG)[hintCount - 1]
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            composeRule.onAllNodesWithTag(INFO_HINT_TAG)[hintCount - 1].performClick()
            composeRule.waitUntil(5_000) { composeRule.showsNode(hasTestTag(INFO_HINT_TEXT_TAG)) }
            // The title is the checkbox's own words, so the dialog is told apart by its text.
            composeRule.onNodeWithTag(INFO_HINT_TEXT_TAG).assertTextContains("Keeps every line of output", substring = true)
            composeRule.saveScreen("term-scope-2-control-mode-explained")
            composeRule.onNodeWithText("Close").performClick()
            composeRule.waitUntil(5_000) { !composeRule.showsNode(hasTestTag(INFO_HINT_TEXT_TAG)) }
            // Dismiss the host picker too, so the scope chips below are reachable again.
            composeRule.onNodeWithText("Cancel").performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodesWithTag("term.newSession.host.$copyId").fetchSemanticsNodes().isEmpty()
            }

            // This host: the other host has no session of its own, so the same list, empty, with
            // the way back to every host's sessions (owner, 2026-12-08); it was the connect card.
            composeRule.onNodeWithTag("term.scope.${TermSessionScope.ThisHost.settingValue}").performClick()
            composeRule.waitUntil(10_000) { !composeRule.showsNode(hasText(HOST)) }
            composeRule.waitUntil(10_000) { composeRule.showsNode(hasTestTag("term.sessions.empty")) }
            composeRule.onNodeWithTag("term.scope.${TermSessionScope.ThisHost.settingValue}").assertIsSelected()
            composeRule.saveScreen("term-scope-3-this-host")
            composeRule.waitUntil(10_000) { runBlocking { repository.getSetting("term_session_scope") } == TermSessionScope.ThisHost.settingValue }

            composeRule.onNodeWithTag("term.scope.${TermSessionScope.All.settingValue}").performClick()
            composeRule.waitUntil(10_000) { composeRule.showsNode(hasText(HOST)) }
            assertEquals(TermSessionScope.All, vm.termSessionScope)
        } finally {
            composeRule.runOnUiThread {
                vm.closeAllSessions()
                vm.updateTermSessionScope(originalScope)
                vm.selectedServerId = originalSelected
                vm.navigateTo(originalScreen)
            }
            // keep_copy=yes leaves the second host, to look at its connect card by hand afterwards.
            if (args.getString("keep_copy") != "yes") repository.deleteServerAndDependents(copyId)
            runCatching { composeRule.blockE2eScreenshots(vm, screenshotsBlocked) }
        }
    }

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val COPY = "E2E Term Scope Copy"
    }
}

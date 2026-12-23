package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.MonitorScreen
import com.jetsetslow.omniterm.ui.OfflineConnectDialog
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TermSessionScope
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * Under This host, the Term screen shows the selected host's own sessions. All hosts, the default
 * since 2026-12-01, lists every host's sessions. No control-mode row appears on the session list
 * or in the new-session picker: whether a new session starts in control mode is the host's
 * setting, with a one-off opposite choice in the picker's menu for a host.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TermHostViewRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /**
     * Host A has a saved tmux session; host B, persistent too, has none: under This host, B shows
     * the same session list as All hosts, empty (owner, 2026-12-08: "should be replicated when
     * selecting this host"). It showed the connect card. Neither the list nor the picker opened
     * from it carries a control-mode row.
     */
    @Test
    fun aSecondHostShowsNoControlModeRowOnTheListOrInThePicker() = withTerm(savedOnB = false, scope = TermSessionScope.ThisHost) { model, main, _, b ->
        show(model, main, b)
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithTag("term.sessions.empty").fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onNodeWithText("New session…").assertExists()
        composeTestRule.onNodeWithTag("term.scope.${TermSessionScope.ThisHost.settingValue}").assertIsSelected()
        assertTrue("no control-mode row on the session list", nodes(CHOICE).isEmpty())
        composeTestRule.onNodeWithText("New session…").performClick()
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithTag("term.newSession.host.$b").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("no control-mode row in the picker", nodes(CHOICE).isEmpty())
        assertTrue("A's saved session is not B's to show", nodes(A_SESSION).isEmpty())
    }

    /** Under All hosts, B lists A's saved session, with no control-mode row on the list or in the picker. */
    @Test
    fun underAllHostsASecondHostListsTheFirstsSessionWithNoControlModeRow() = withTerm(savedOnB = false) { model, main, _, b ->
        show(model, main, b)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        composeTestRule.onNodeWithText("New session…").assertExists()
        assertTrue("no control-mode row on the session list", nodes(CHOICE).isEmpty())
        composeTestRule.onNodeWithText("New session…").performClick()
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithTag("term.newSession.host.$b").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("no control-mode row in the picker", nodes(CHOICE).isEmpty())
    }

    /** Under This host, a host with saved sessions lists only its own, with no control-mode row beside New session. */
    @Test
    fun theSessionListShowsNoControlModeRowBesideNewSession() = withTerm(savedOnB = true, scope = TermSessionScope.ThisHost) { model, main, a, _ ->
        show(model, main, a)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        composeTestRule.onNodeWithText("New session…").assertExists()
        assertTrue("no control-mode row on the session list", nodes(CHOICE).isEmpty())
        composeTestRule.onNodeWithText("New session…").performClick()
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithTag("term.newSession.host.$a").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("no control-mode row in the picker", nodes(CHOICE).isEmpty())
        assertTrue("B's saved session is not A's to show", nodes(B_SESSION).isEmpty())
    }

    /** A saved session card resumes on tap; removal sits in its menu and queues the removal dialog. */
    @Test
    fun aSavedSessionCardHasNoResumeIconAndRemovesFromItsMenu() = withTerm(savedOnB = false, scope = TermSessionScope.ThisHost) { model, main, a, _ ->
        show(model, main, a)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        assertTrue(
            "no duplicate resume icon beside the tappable card",
            composeTestRule.onAllNodesWithContentDescription("Resume").fetchSemanticsNodes().isEmpty(),
        )
        val actionsTag = "term.savedSession.actions.$a.${tmuxName(A_SESSION)}"
        composeTestRule.onNodeWithTag(actionsTag).assertExists()
        composeTestRule.onNodeWithTag(actionsTag).performClick()
        composeTestRule.waitUntil(10_000) { nodes("Remove saved session").isNotEmpty() }
        composeTestRule.onNodeWithText("Remove saved session").performClick()
        waitWhileOnMain(main, 10_000) { model.savedSessionPendingRemoval == null }
        assertEquals(
            "removal queued for the removal dialog",
            tmuxName(A_SESSION),
            withContext(main) { model.savedSessionPendingRemoval?.tmuxName },
        )
    }

    /**
     * A failed connect on a host with no sessions shows its connect card with the error: one Retry,
     * in the card, which also offers Dismiss. The row above the screen said the same again, with a
     * second Retry (item 10b).
     */
    @Test
    fun aFailedConnectShowsOneRetryAndCanBeDismissed() = withTerm(savedOnB = false, savedOnA = false) { model, main, _, b ->
        failOn(model, main, b)
        show(model, main, b)
        composeTestRule.onNodeWithText(FAILURE).assertExists()
        assertEquals("one Retry", 1, nodes("Retry").size)
        composeTestRule.onNodeWithTag("terminal.connectCard.connect").assertExists()
        assertEquals(
            "Retry is a button",
            Role.Button,
            composeTestRule.onNodeWithTag("terminal.connectCard.connect").fetchSemanticsNode().config[SemanticsProperties.Role],
        )
        composeTestRule.onNodeWithText("Dismiss").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue("dismissed", nodes(FAILURE).isEmpty() && nodes("Retry").isEmpty())
        assertNull(withContext(main) { model.terminalConnectError })
    }

    /** Where no connect card shows, here a host's session list, the error row above stays. */
    @Test
    fun theErrorRowStaysWhereThereIsNoConnectCard() = withTerm(savedOnB = false) { model, main, a, _ ->
        failOn(model, main, a)
        show(model, main, a)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        composeTestRule.onNodeWithText(FAILURE).assertExists()
        assertEquals(1, nodes("Retry").size)
        assertEquals(1, nodes("Dismiss").size)
    }

    /**
     * A failed connect belongs to its host (owner, 2026-11-23): another host does not show it, and
     * its own shows it again on return. It was one message for the whole screen, so B's connect
     * card said A's connect had failed.
     */
    @Test
    fun aFailedConnectStaysWithItsHost() = withTerm(savedOnB = false) { model, main, a, b ->
        failOn(model, main, b)
        show(model, main, b)
        composeTestRule.onNodeWithText(FAILURE).assertExists()
        select(model, main, a)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        assertTrue("B's failed connect is not A's", nodes(FAILURE).isEmpty())
        assertNull(withContext(main) { model.terminalConnectError })
        select(model, main, b)
        composeTestRule.waitUntil(10_000) { nodes(FAILURE).isNotEmpty() }
        assertEquals("B's own Retry, once", 1, nodes("Retry").size)
    }

    /**
     * Found on the emulator (2026-11-23): a host whose connect fails is often offline, and Term then
     * showed the first online host in its place, so B's failure sat on A's view, under A's name.
     */
    @Test
    fun anOfflineHostsFailedConnectShowsOnItsOwnCard() = withTerm(savedOnB = false, offlineB = true, scope = TermSessionScope.ThisHost) { model, main, a, b ->
        failOn(model, main, b)
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
            }
        }
        // Either host's view: B's card, or A's sessions in its place.
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).isNotEmpty() || nodes(A_SESSION).isNotEmpty() }
        assertTrue("B's own card, not A's view in its place", nodes(A_SESSION).isEmpty() && nodes(HOST_B).isNotEmpty())
        assertTrue("B's failure on it", nodes(FAILURE).isNotEmpty())
        select(model, main, a)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        assertTrue("B's failed connect is not A's", nodes(FAILURE).isEmpty())
        select(model, main, b)
        composeTestRule.waitUntil(10_000) { nodes(FAILURE).isNotEmpty() && nodes(HOST_B).isNotEmpty() }
    }

    /**
     * The picker's trailing menu for a host offers a new session in the other mode once:
     * B's stored choice is plain, so the menu offers control mode, the session starts in
     * control mode, and B's stored choice stays plain.
     */
    @Test
    fun thePickerMenuStartsASessionInTheOtherModeWithoutChangingTheStoredChoice() = withTerm(savedOnB = false) { model, main, _, b ->
        show(model, main, b)
        composeTestRule.onNodeWithText("New session…").performClick()
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithTag("term.newSession.hostActions.$b").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("term.newSession.hostActions.$b").performClick()
        composeTestRule.waitUntil(10_000) { nodes("New session in control mode").isNotEmpty() }
        composeTestRule.onNodeWithText("New session in control mode").performClick()
        waitWhileOnMain(main, 10_000) {
            model.currentSession?.serverId != b || model.currentSession?.controlMode != true
        }
        assertEquals("the one-off session runs in control mode", true, withContext(main) { model.currentSession?.controlMode })
        assertEquals(
            "B's stored choice is unchanged",
            false to null,
            withContext(main) {
                val stored = model.servers.value.first { it.id == b }
                model.tmuxControlModeFor(stored) to stored.tmuxControlMode
            },
        )
    }

    /** A split pane's New session carries no control-mode row for any host. */
    @Test
    fun aSplitPaneShowsNoControlModeRowForANewSession() = withTerm(savedOnB = false) { model, main, _, b ->
        withContext(main) { model.enterMultiSsh() }
        show(model, main, b)
        composeTestRule.onAllNodesWithText(PANE_PICKER)[0].performClick()
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).size > 1 }
        assertEquals("no control-mode row in the split pane picker", 0, nodes(CHOICE).size)
    }

    /**
     * A host the user picked stays on Term while it is offline: its own card, marked offline,
     * whose Connect offers the existing "Connect anyway" for that same host.
     */
    @Test
    fun aPickedOfflineHostStaysAndConnectOffersToConnectAnyway() = withTerm(savedOnA = false, savedOnB = false, offlineB = true, scope = TermSessionScope.ThisHost) { model, main, _, b ->
        withContext(main) { model.selectedServerId = b }
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    ShellScreen(model)
                    OfflineConnectDialog(model)
                }
            }
        }
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithTag("terminal.connectCard.connect").fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onAllNodesWithText(HOST_B)[0].assertExists()
        composeTestRule.onNodeWithText("Offline").assertExists()
        composeTestRule.onNodeWithTag("terminal.connectCard.connect").performClick()
        composeTestRule.waitUntil(10_000) { nodes("Connect anyway").isNotEmpty() }
        assertEquals("the prompt is for the host on the card", b, withContext(main) { model.offlineConnectPromptServer?.id })
    }

    /** A selection the app made itself - not the user's - still moves to the first online host. */
    @Test
    fun anAppMadeSelectionStillGoesToTheFirstOnlineHost() = withTerm(savedOnB = false, offlineB = true) { model, main, a, b ->
        withContext(main) { model.selectServerAutomatically(b) }
        composeTerm(model)
        composeTestRule.waitUntil(10_000) { nodes(HOST_A).isNotEmpty() }
        assertTrue("B's name is not shown", nodes(HOST_B).isEmpty())
        waitWhileOnMain(main, 10_000) { model.selectedServerId != a }
    }

    /** Opening Monitor and coming back keeps the pick: Monitor's fallback to an online host is the app's, not the user's. */
    @Test
    fun openingMonitorAndComingBackKeepsThePick() = withTerm(savedOnB = false, offlineB = true) { model, main, _, b ->
        val monitor = mutableStateOf(false)
        withContext(main) { model.selectedServerId = b }
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    if (monitor.value) MonitorScreen(model) else ShellScreen(model)
                }
            }
        }
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).isNotEmpty() }
        composeTestRule.runOnUiThread { monitor.value = true }
        composeTestRule.waitUntil(10_000) { nodes(HOST_A).isNotEmpty() }
        composeTestRule.waitForIdle()
        composeTestRule.runOnUiThread { monitor.value = false }
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).isNotEmpty() }
    }

    /** The host shown stays when a check finds it offline. */
    @Test
    fun aShownHostThatGoesOfflineStays() = withTerm(savedOnB = false) { model, main, _, b ->
        show(model, main, b)
        withContext(main) { model.setTelemetryProbingStopped(true) }
        val repo = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext()))
        withContext(Dispatchers.IO) { repo.updateReachability(b, "offline", 0) }
        composeTestRule.waitUntil(10_000) { model.servers.value.first { it.id == b }.status == "offline" }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(HOST_B).assertExists()
    }

    /** A pick whose host is deleted is forgotten, and Term falls back to an online host. */
    @Test
    fun aDeletedPickIsForgotten() = withTerm(savedOnB = false) { model, main, _, b ->
        show(model, main, b)
        val host = withContext(main) { model.servers.value.first { it.id == b } }
        withContext(main) { model.deleteServer(host) }
        waitWhileOnMain(main, 10_000) { model.servers.value.any { it.id == b } }
        composeTestRule.waitUntil(10_000) { nodes(HOST_A).isNotEmpty() }
        assertNull(withContext(main) { model.userPickedServerId })
    }

    /**
     * A launcher shortcut to B while A is the user's pick: B's failed connect shows on B's own
     * card, not on A's view in its place.
     */
    @Test
    fun aShortcutConnectThatFailsShowsThatHostWithItsError() = withTerm(savedOnA = false, savedOnB = false, offlineB = true, scope = TermSessionScope.ThisHost) { model, main, a, b ->
        withContext(main) { model.selectedServerId = a }
        withContext(main) { model.connectTerminalByServerId(b) }
        waitWhileOnMain(main, 10_000) { !model.hasOwnConnectError(b) }
        assertEquals("the shortcut's host becomes the pick", b, withContext(main) { model.userPickedServerId })
        composeTerm(model)
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).isNotEmpty() }
        assertTrue("the previous pick is not shown in its place", nodes(HOST_A).isEmpty())
        val error = withContext(main) { model.terminalConnectError }
        assertTrue("its error is on the card: $error", error != null && nodes(error).isNotEmpty())
    }

    /** A launcher shortcut's session, once ended, leaves its own host on Term, not the previous pick. */
    @Test
    fun aShortcutSessionThatEndsLeavesItsHostOnTerm() = withTerm(savedOnA = false, savedOnB = false, scope = TermSessionScope.ThisHost) { model, main, a, b ->
        withContext(main) { model.selectedServerId = a }
        withContext(main) { model.connectTerminalByServerId(b) }
        waitWhileOnMain(main, 10_000) { model.currentSession?.serverId != b }
        assertEquals("the shortcut's host becomes the pick", b, withContext(main) { model.userPickedServerId })
        val sessionId = withContext(main) { checkNotNull(model.currentSession).id }
        withContext(main) { model.disconnectSession(sessionId) }
        waitWhileOnMain(main, 10_000) { model.currentSession != null }
        composeTerm(model)
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).isNotEmpty() }
        assertTrue("the previous pick is not shown in its place", nodes(HOST_A).isEmpty())
    }

    /**
     * Split view focused on pane B, then left: the tab shows pane B's host, as the session in
     * front, and still shows it once that session has ended.
     */
    @Test
    fun leavingSplitViewShowsTheFocusedPanesHost() = withTerm(savedOnA = false, savedOnB = false, scope = TermSessionScope.ThisHost) { model, main, a, b ->
        withContext(main) { model.selectedServerId = a }
        val sessionA = ShellSession(a, HOST_A, IdleShell(), TerminalEmulator())
        val sessionB = ShellSession(b, HOST_B, IdleShell(), TerminalEmulator())
        withContext(main) {
            TerminalSessionManager.addSession(sessionA)
            TerminalSessionManager.addSession(sessionB)
            model.currentSessionId = sessionA.id
            model.enterMultiSsh()
            model.assignMultiSshPane(2, sessionB.id)
            model.setMultiSshFocus(2)
            model.exitMultiSsh()
        }
        composeTerm(model)
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).isNotEmpty() }
        assertEquals("leaving split makes the front session's host the pick", b, withContext(main) { model.userPickedServerId })

        withContext(main) { model.disconnectSession(sessionB.id) }
        waitWhileOnMain(main, 10_000) { model.currentSession != null }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(HOST_B).assertExists()
        assertTrue("the host before split is not shown in its place", nodes(HOST_A).isEmpty())
    }

    private fun nodes(text: String) = composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes()

    /** Host [host]'s connect failed with [FAILURE]. */
    private suspend fun failOn(model: AppViewModel, main: CoroutineDispatcher, host: Int) = withContext(main) {
        model.selectedServerId = host
        model.terminalConnectError = FAILURE
    }

    /** Picks [host] in the shown Term screen's host bar, as its menu does. */
    private suspend fun select(model: AppViewModel, main: CoroutineDispatcher, host: Int) {
        withContext(main) { model.selectedServerId = host }
        composeTestRule.waitForIdle()
    }

    /** Renders Term as it is, without selecting a host first. */
    private fun composeTerm(model: AppViewModel) {
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
            }
        }
    }

    /** Selects [host] and renders the Term screen until it names that host. */
    private suspend fun show(model: AppViewModel, main: CoroutineDispatcher, host: Int) {
        withContext(main) { model.selectedServerId = host }
        val name = withContext(main) { checkNotNull(model.selectedServer).name }
        composeTerm(model)
        composeTestRule.waitUntil(10_000) { nodes(name).isNotEmpty() }
        composeTestRule.waitForIdle()
    }

    private fun withTerm(
        savedOnB: Boolean,
        savedOnA: Boolean = true,
        offlineB: Boolean = false,
        scope: TermSessionScope = TermSessionScope.All,
        body: suspend (AppViewModel, CoroutineDispatcher, Int, Int) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val a = repo.insertServer(tmuxHost(HOST_A)).toInt()
            val b = repo.insertServer(tmuxHost(HOST_B)).toInt()
            if (savedOnA) {
                repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = tmuxName(A_SESSION), serverId = a, serverName = HOST_A))
            }
            if (savedOnB) {
                repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = tmuxName(B_SESSION), serverId = b, serverName = HOST_B))
            }
            val down = if (offlineB) setOf(tmuxHost(HOST_B).host) else emptySet()
            val model = withContext(main) { AppViewModel(application, TmuxFixtureHost(unreachable = down)) }
            store.put("term", model)
            waitWhileOnMain(main, 10_000) {
                model.servers.value.size < 2 ||
                    model.resumableSavedSessions.size < (if (savedOnA) 1 else 0) + (if (savedOnB) 1 else 0)
            }
            // The model marks every host offline as it starts and its first check brings each back
            // online in turn. Term shows, and selects, an online host in place of a selected one that
            // is not, so a screen drawn in between showed the other host. Start once both are back.
            waitWhileOnMain(main, 10_000) {
                listOf(a, b).any { id ->
                    val online = model.servers.value.any { it.id == id && it.status == "online" }
                    model.probedServerIds[id] != true || online == (offlineB && id == b)
                }
            }
            withContext(main) { model.updateTermSessionScope(scope) }
            body(model, main, a, b)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /** The tmux name OmniTerm would give a session the list shows as [shown]. */
    private fun tmuxName(shown: String) = "omniterm-" + shown.replace(' ', '-')

    private fun tmuxHost(name: String) =
        ServerEntity(name = name, host = "${name.lowercase().replace(' ', '-')}.invalid", username = "fixture", persistentSession = true)

    private companion object {
        const val HOST_A = "Tmux A"
        const val HOST_B = "Tmux B"
        const val A_SESSION = "calm otter"
        const val B_SESSION = "brave heron"
        const val CHOICE = "Attach in control mode"
        const val PANE_PICKER = "Choose session or host"
        const val FAILURE = "Authentication failed: the fixture refused the password."
    }
}

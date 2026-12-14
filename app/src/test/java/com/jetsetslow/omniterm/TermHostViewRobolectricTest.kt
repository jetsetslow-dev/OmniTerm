package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellScreen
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
 * Under This host, the Term screen shows the selected host's own sessions, and wherever a new tmux
 * session can be started on a persistent host, it offers the control-mode choice (owner,
 * 2026-11-22). A saved session on one host used to put a picker of every host's sessions over every
 * host, with no choice, and the connect card with the choice could not be reached on any host.
 * All hosts, the default since 2026-12-01, lists every host's sessions and still offers the choice
 * for the host shown.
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
     * the same session list as All hosts, empty, with its New session and the choice (owner,
     * 2026-12-08: "should be replicated when selecting this host"). It showed the connect card.
     */
    @Test
    fun aSecondHostOffersTheChoiceWhileTheFirstHasASavedSession() = withTerm(savedOnB = false, scope = TermSessionScope.ThisHost) { model, main, _, b ->
        show(model, main, b)
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithTag("term.sessions.empty").fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onNodeWithText("New session…").assertExists()
        composeTestRule.onNodeWithTag("term.scope.${TermSessionScope.ThisHost.settingValue}").assertIsSelected()
        composeTestRule.onNodeWithText("New session…").performClick()
        composeTestRule.waitUntil(10_000) { nodes(CHOICE).isNotEmpty() }
        assertTrue("A's saved session is not B's to show", nodes(A_SESSION).isEmpty())
    }

    /** Under All hosts, B lists A's saved session, and its New session still offers the choice for B. */
    @Test
    fun underAllHostsASecondHostListsTheFirstsSessionAndOffersTheChoice() = withTerm(savedOnB = false) { model, main, _, b ->
        show(model, main, b)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        composeTestRule.onNodeWithText("New session…").assertExists()
        composeTestRule.onNodeWithText("New session…").performClick()
        composeTestRule.waitUntil(10_000) { nodes(CHOICE).isNotEmpty() }
    }

    /** Under This host, a host with saved sessions lists only its own, and offers the choice beside New session. */
    @Test
    fun theSessionListOffersTheChoiceBesideNewSession() = withTerm(savedOnB = true, scope = TermSessionScope.ThisHost) { model, main, a, _ ->
        show(model, main, a)
        composeTestRule.waitUntil(10_000) { nodes(A_SESSION).isNotEmpty() }
        composeTestRule.onNodeWithText("New session…").assertExists()
        composeTestRule.onNodeWithText("New session…").performClick()
        composeTestRule.waitUntil(10_000) { nodes(CHOICE).isNotEmpty() }
        assertTrue("B's saved session is not A's to show", nodes(B_SESSION).isEmpty())
    }

    /**
     * A failed connect on a host with no sessions shows its connect card with the error: one Retry,
     * in the card, which also offers Dismiss. The row above the screen said the same again, with a
     * second Retry (item 10b).
     */
    @Test
    fun aFailedConnectShowsOneRetryAndCanBeDismissed() = withTerm(savedOnB = false) { model, main, _, b ->
        failOn(model, main, b)
        show(model, main, b)
        composeTestRule.onNodeWithText(FAILURE).assertExists()
        assertEquals("one Retry", 1, nodes("Retry").size)
        composeTestRule.onNodeWithText("Dismiss").performClick()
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

    /** "Attach in control mode" is one checkbox: a tap on its words ticks it, as a tap on its box does. */
    @Test
    fun theControlModeLabelTogglesItsCheckbox() = withTerm(savedOnB = false) { model, main, _, b ->
        show(model, main, b)
        val before = withContext(main) { model.tmuxControlModeFor(checkNotNull(model.selectedServer)) }
        // The choice now lives in the new-session host picker (one row per persistent host,
        // in saved order: A's row first, then B's), not beside the session list.
        composeTestRule.onNodeWithContentDescription("Open or switch terminal session").performClick()
        // Two "New session…" nodes exist while the menu is open: the session list's button
        // underneath and this menu item, composed later — take the menu item (index 1).
        composeTestRule.onAllNodesWithText("New session…")[1].performClick()
        // The choice now also lives in the session list itself (for the shown host), so a
        // bare index over every CHOICE node is ambiguous: scope to the new-session host
        // picker's own rows (siblings of its tagged name field), where B's row follows A's
        // in saved order — index 1, as before.
        fun pickerChoices() =
            composeTestRule.onAllNodes(hasTestTag("term.controlMode") and hasAnySibling(hasTestTag("term.newSession.nameField")))
        composeTestRule.waitUntil(10_000) { pickerChoices().fetchSemanticsNodes().size >= 2 }
        pickerChoices()[1].performClick()
        composeTestRule.waitForIdle()
        val after = withContext(main) { model.tmuxControlModeFor(checkNotNull(model.selectedServer)) }
        assertEquals("tapping the words toggles the choice", !before, after)
    }

    /** A split pane's New session offers each tmux host's control-mode choice, as the connect card does. */
    @Test
    fun aSplitPaneOffersTheTmuxChoiceForANewSession() = withTerm(savedOnB = false) { model, main, _, b ->
        withContext(main) { model.enterMultiSsh() }
        show(model, main, b)
        composeTestRule.onAllNodesWithText(PANE_PICKER)[0].performClick()
        composeTestRule.waitUntil(10_000) { nodes(HOST_B).size > 1 }
        assertEquals("one choice per tmux host", 2, nodes(CHOICE).size)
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

    /** Selects [host] and renders the Term screen until it names that host. */
    private suspend fun show(model: AppViewModel, main: CoroutineDispatcher, host: Int) {
        withContext(main) { model.selectedServerId = host }
        val name = withContext(main) { checkNotNull(model.selectedServer).name }
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
            }
        }
        composeTestRule.waitUntil(10_000) { nodes(name).isNotEmpty() }
        composeTestRule.waitForIdle()
    }

    private fun withTerm(
        savedOnB: Boolean,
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
            repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = tmuxName(A_SESSION), serverId = a, serverName = HOST_A))
            if (savedOnB) {
                repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = tmuxName(B_SESSION), serverId = b, serverName = HOST_B))
            }
            val down = if (offlineB) setOf(tmuxHost(HOST_B).host) else emptySet()
            val model = withContext(main) { AppViewModel(application, TmuxFixtureHost(unreachable = down)) }
            store.put("term", model)
            waitWhileOnMain(main, 10_000) {
                model.servers.value.size < 2 || model.resumableSavedSessions.size < if (savedOnB) 2 else 1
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

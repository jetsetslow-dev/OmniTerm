package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalInputQueue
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
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The session menu has a Scripts entry that opens Monitor's Scripts tab (the same
 * [com.jetsetslow.omniterm.ui.QuickScriptsMonitorTab]) in a popup for the host on screen, so a
 * snippet runs from the open session without leaving it (PL-7).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class SessionMenuScriptsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun theSessionMenuOpensScriptsForTheShownHost() = withShell(
        prepare = { model, repo, main ->
            val id = repo
                .insertServer(ServerEntity(name = "Scripts fixture", host = "scripts.invalid", username = "fixture"))
                .toInt()
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id && it.status == "online" } }
            withContext(main) {
                ShellSession(id, "Scripts fixture", IdleShell(), TerminalEmulator()).apply {
                    terminalInputQueue = TerminalInputQueue()
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = this.id
                }
                model.selectedServerId = id
            }
        },
    ) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Scripts fixture").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("term.quick.more").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("term.quick.scripts").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("term.quick.scripts").performClick()

        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("term.scriptsPopup").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("term.scriptsPopup").assertExists()
        compose.onNodeWithText("Custom command").assertExists()
        // Close the popup while Main is still the real looper: its observers must be
        // removed on the main thread.
        compose.onNodeWithTag("term.scriptsPopup.close").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("term.scriptsPopup").fetchSemanticsNodes().isEmpty()
        }
    }

    /** The header can show a session's host while another is selected: a run goes to the one shown. */
    @Test
    fun aRunGoesToTheShownHostWhenAnotherIsSelected() {
        val transport = RecordingShellTransport()
        withShell(
            transport = transport,
            prepare = { model, repo, main ->
                val shown = repo
                    .insertServer(ServerEntity(name = "Shown fixture", host = "shown.invalid", username = "fixture"))
                    .toInt()
                val other = repo
                    .insertServer(ServerEntity(name = "Other fixture", host = "other.invalid", username = "fixture"))
                    .toInt()
                model.refreshAllServers().join()
                waitWhileOnMain(main, 10_000) {
                    model.servers.value.count { it.id in setOf(shown, other) && it.status == "online" } != 2
                }
                withContext(main) {
                    ShellSession(shown, "Shown fixture", IdleShell(), TerminalEmulator()).apply {
                        terminalInputQueue = TerminalInputQueue()
                        TerminalSessionManager.addSession(this)
                        model.currentSessionId = id
                    }
                    model.selectedServerId = other
                }
            },
        ) {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Shown fixture").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("term.quick.more").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("term.quick.scripts").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("term.quick.scripts").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("term.scriptsPopup").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("term.scripts.command").performTextInput("true # from-scripts")
            compose.onNodeWithText("Run").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("confirm.ok").fetchSemanticsNodes().isNotEmpty()
            }
            transport.commands.clear()
            compose.onNodeWithTag("confirm.ok").performClick()
            compose.waitForIdle()
            compose.waitUntil(10_000) { transport.commands.any { "from-scripts" in it.second } }
            assertEquals("shown.invalid", transport.commands.first { "from-scripts" in it.second }.first.host)
            compose.onNodeWithTag("term.scriptsPopup.close").performClick()
        }
    }

    /**
     * A Quick connect, Telnet or serial session is no saved host (negative id), and the Scripts
     * tab's runs go through the selected host: offering it there could run a snippet on a
     * different machine than the one named.
     */
    @Test
    fun anAdHocSessionHasNoScriptsEntry() = withShell(
        prepare = { model, _, main ->
            withContext(main) {
                ShellSession(-1, "Ad-hoc host", IdleShell(), TerminalEmulator()).apply {
                    unsavedHost = ServerEntity(id = -1, name = "Ad-hoc host", host = "adhoc.invalid", username = "fixture")
                    terminalInputQueue = TerminalInputQueue()
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = id
                }
            }
        },
    ) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Ad-hoc host").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("term.quick.more").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("term.quick.alerts").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("term.quick.scripts").assertDoesNotExist()
        compose.onNodeWithTag("term.quick.portForwards").assertDoesNotExist()
    }

    private fun withShell(
        transport: RecordingShellTransport = RecordingShellTransport(),
        prepare: suspend (AppViewModel, AppRepository, CoroutineDispatcher) -> Unit = { _, _, _ -> },
        body: suspend () -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("scripts", model)
            prepare(model, AppRepository(db), main)

            // Popup content (the session menu, the tool popup) observes the activity's
            // lifecycle, which enforces observer removal on the real main thread; with the
            // test's Main executor still installed, teardown removes them off-thread.
            Dispatchers.resetMain()

            compose.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
                }
            }
            body()
        } finally {
            try {
                // Back to the executor for the ViewModel's own jobs: Main work during their
                // cancellation cannot wait on the (paused) looper, so run what the compose
                // phase left queued there first.
                Dispatchers.setMain(main)
                shadowOf(Looper.getMainLooper()).idle()
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}

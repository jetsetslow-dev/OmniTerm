package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The terminal options popup carries the per-host tmux control-mode choice (PL-8): it reads the
 * host field the host editor writes, says when the host follows Settings' default, and stores an
 * explicit choice back on that same host.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@OptIn(ExperimentalCoroutinesApi::class)
class SessionTmuxOptionsRobolectricTest {

    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun theTmuxRowShowsTheSettingsDefaultAndWritesTheHostsChoice() =
        withTerminalOptions(hostMode = null) { model, repo, hostId, main ->
            composeRule.onNodeWithText("Start new sessions in control mode").assertExists()
            composeRule.onNodeWithText("Follows default (Settings)").assertExists()

            composeRule.onNodeWithTag("terminal.tmuxControlMode").performScrollTo().assertIsOff().performClick()
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText("Follows default (Settings)").fetchSemanticsNodes().isEmpty()
            }
            composeRule.onNodeWithTag("terminal.tmuxControlMode").assertIsOn()
            waitWhileOnMain(main, 10_000) { model.servers.value.first { it.id == hostId }.tmuxControlMode != true }
            assertEquals(true, withContext(Dispatchers.IO) { repo.getServerById(hostId) }?.tmuxControlMode)

            // Back to following the default: the row says so again and shows the default's state.
            withContext(Dispatchers.IO) { repo.updateTmuxControlMode(hostId, null) }
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText("Follows default (Settings)").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("terminal.tmuxControlMode").assertIsOff()
        }

    @Test
    fun anExplicitHostChoiceIsShownWithoutTheFollowsDefaultLine() =
        withTerminalOptions(hostMode = true) { _, _, _, _ ->
            composeRule.onNodeWithTag("terminal.tmuxControlMode").assertIsOn()
            check(composeRule.onAllNodesWithText("Follows default (Settings)").fetchSemanticsNodes().isEmpty()) {
                "a host with its own choice says it follows the default"
            }
        }

    private fun withTerminalOptions(
        hostMode: Boolean?,
        body: suspend (AppViewModel, AppRepository, Int, CoroutineDispatcher) -> Unit,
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
            val hostId = withContext(Dispatchers.IO) {
                repo.insertServer(
                    ServerEntity(
                        name = HOST, host = "session-tmux.invalid", username = "fixture",
                        persistentSession = true, tmuxControlMode = hostMode,
                    ),
                ).toInt()
            }
            val model = withContext(main) { AppViewModel(application) }
            store.put("tmux", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == hostId } }
            withContext(main) {
                ShellSession(hostId, HOST, IdleShell(), TerminalEmulator()).apply {
                    persistent = true
                    terminalInputQueue = TerminalInputQueue()
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = id
                    copyOptionsOpen = true
                }
            }
            composeRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
                }
            }
            composeRule.waitForIdle()
            body(model, repo, hostId, main)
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

    private companion object {
        const val HOST = "Session tmux fixture"
    }
}

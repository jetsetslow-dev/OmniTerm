package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * A saved tmux session resumes in the mode it was started in, whatever Settings' default or its
 * host's choice is by then. Resuming used the default, so a control-mode session came back as a
 * plain attach (and the other way round).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TmuxSessionModeRobolectricTest {

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aSessionStartedInControlModeResumesInControlMode() = withHost { model, main, repo, id ->
        storeMode(model, main, repo, id, true)
        withContext(main) {
            model.selectedServerId = id
            model.connectTerminal()
        }
        val started = connected(model, main)
        assertEquals("started in control mode, as chosen for the host", true, started.second)
        waitWhileOnMain(main, 10_000) { model.restorablePersistentSessions.isEmpty() }
        assertEquals("and saved so", true, repo.getPersistentSessions().single().controlMode)

        // The host's choice and the default both say plain by the time it is resumed.
        storeMode(model, main, repo, id, false)
        withContext(main) {
            model.leaveSessionResumable(model.currentSessionId!!)
        }
        waitWhileOnMain(main, 10_000) { model.activeSessions.isNotEmpty() || model.resumableSavedSessions.isEmpty() }
        withContext(main) { model.resumePersistentSession(id, started.first) }
        assertEquals(started.first to true, connected(model, main))
    }

    @Test
    fun aSessionSavedBeforeModesWereRecordedResumesInItsHostsMode() = withHost(
        saved = { repo, id -> repo.upsertPersistentSession(PersistentSessionEntity(tmuxName = "omniterm-calm-otter", serverId = id, serverName = HOST)) },
    ) { model, main, repo, id ->
        waitWhileOnMain(main, 10_000) { model.resumableSavedSessions.isEmpty() }
        storeMode(model, main, repo, id, true)
        withContext(main) {
            model.resumePersistentSession(id, "omniterm-calm-otter")
        }
        assertEquals("omniterm-calm-otter" to true, connected(model, main))
    }

    /** Stores [enabled] as the host's own choice and waits for the hosts list to carry it. */
    private suspend fun storeMode(model: AppViewModel, main: CoroutineDispatcher, repo: AppRepository, id: Int, enabled: Boolean) {
        repo.updateTmuxControlMode(id, enabled)
        waitWhileOnMain(main, 10_000) { model.servers.value.first { it.id == id }.tmuxControlMode != enabled }
    }

    /** Waits for the terminal to show a connected session; its tmux name and mode. */
    private suspend fun connected(model: AppViewModel, main: CoroutineDispatcher): Pair<String, Boolean> {
        val done = clearsOnMainWithin(main, 10_000) {
            if (model.offlineConnectPromptServer != null) model.connectTerminalConfirmedOffline()
            check(model.terminalConnectError == null) { "connect failed: ${model.terminalConnectError}" }
            model.isTerminalConnecting || model.currentSession?.isConnected != true
        }
        if (!done) {
            fail(withContext(main) {
                "not connected: connecting=${model.isTerminalConnecting} phase=${model.terminalConnectionPhase} " +
                    "session=${model.currentSession?.isConnected} sessions=${model.activeSessions.size} " +
                    "tmuxInstall=${model.tmuxInstallPromptServer?.name} hostKey=${model.pendingHostKeyApproval != null}"
            })
        }
        return withContext(main) { model.currentSession!!.let { it.tmuxName to it.controlMode } }
    }

    /** A persistent host and a model over it; [saved] writes saved sessions before OmniTerm starts. */
    private fun withHost(
        saved: suspend (AppRepository, Int) -> Unit = { _, _ -> },
        body: suspend (AppViewModel, CoroutineDispatcher, AppRepository, Int) -> Unit,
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
            val id = repo.insertServer(
                ServerEntity(name = HOST, host = "tmux-mode.invalid", username = "fixture", persistentSession = true),
            ).toInt()
            saved(repo, id)
            val model = withContext(main) { AppViewModel(application, TmuxFixtureHost()) }
            store.put("mode", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            withContext(main) { model.saveTmuxControlMode(false) }
            body(model, main, repo, id)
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
        const val HOST = "Tmux mode"
    }
}

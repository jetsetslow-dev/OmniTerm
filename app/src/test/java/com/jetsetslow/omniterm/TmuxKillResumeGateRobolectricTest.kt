package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The disconnect-kill/resume race (#12): a disconnect launches a remote tmux kill whose exec is
 * blocking I/O — cancelling its coroutine cannot recall a command already sent. A resume that
 * merely cancels the job and runs its presence check can attach to a session the kill is about
 * to destroy. The resume must JOIN the kill (bounded) before the presence check, so no
 * has-session probe runs while the kill is still in flight.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TmuxKillResumeGateRobolectricTest {

    @Test
    fun resumeWaitsForInFlightKillBeforeCheckingPresence() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = KillGateTransport()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            val id = repository.insertServer(
                ServerEntity(
                    name = "Killgate fixture", host = "fixture.invalid", username = "fixture",
                    persistentSession = true,
                ),
            ).toInt()
            repository.upsertPersistentSession(PersistentSessionEntity(NAME, id, "Killgate fixture"))
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) {
                model.servers.value.none { it.id == id } || model.restorablePersistentSessions.isEmpty()
            }
            withContext(main) {
                model.saveTmuxControlMode(false)
                model.resumePersistentSession(id, NAME)
            }
            // Settled: session registered AND the phase-1 attempt fully finished (a resume
            // attempted while connecting is refused, by design, and would void the scenario).
            waitWhileOnMain(main, 10_000) {
                model.isTerminalConnecting || model.activeSessions.none { it.tmuxName == NAME }
            }

            // Disconnect: cleanup is immediate, the remote kill stays in flight on the gate.
            transport.events.clear()
            transport.blockKill = true
            val liveId = model.activeSessions.single { it.tmuxName == NAME }.id
            withContext(main) { model.disconnectSession(liveId) }
            withTimeout(5_000) { transport.killStarted.await() }

            // Resume: the presence check must not run while the kill is still in flight.
            withContext(main) { model.resumePersistentSession(id, NAME) }
            delay(500)
            assertFalse(
                "presence check ran while the kill was in flight: ${transport.events}",
                transport.events.contains("has"),
            )

            transport.killRelease.complete(Unit)
            waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }

            val killEnd = transport.events.indexOf("kill-end")
            val firstHas = transport.events.indexOf("has")
            assertTrue("kill never landed: ${transport.events}", killEnd >= 0)
            assertTrue(
                "presence must run only after the kill finished: ${transport.events}",
                firstHas > killEnd,
            )
            // The kill landed, so the honest outcome is "no longer exists", no replacement shell.
            // (The missing branch flips connecting off before publishing the error, so poll.)
            waitWhileOnMain(main, 10_000) { model.terminalConnectError == null }
            assertTrue(
                "error was: ${model.terminalConnectError}",
                model.terminalConnectError.orEmpty().contains("no longer exists"),
            )
            assertTrue(model.activeSessions.none { it.tmuxName == NAME })
            assertTrue(
                repository.getPersistentSessions().none { it.serverId == id && it.tmuxName == NAME },
            )
        } finally {
            transport.killRelease.complete(Unit)
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private class KillGateTransport : SshTransport {
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val killStarted = CompletableDeferred<Unit>()
        val killRelease = CompletableDeferred<Unit>()
        @Volatile var blockKill = false
        @Volatile private var killLanded = false
        private val shell = FakeShell()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = when {
            command == RemoteCommands.tmuxKillCommand(NAME) -> {
                events += "kill-start"
                killStarted.complete(Unit)
                if (blockKill) {
                    // Blocking I/O that cancellation cannot recall: the command is already sent.
                    withContext(NonCancellable) { killRelease.await() }
                }
                killLanded = true
                events += "kill-end"
                ""
            }
            command == RemoteCommands.tmuxHasSessionCommand(NAME) -> {
                events += "has"
                if (killLanded) "no" else "yes"
            }
            // The killed user session is gone but the server lives on (its keepalive session is
            // still listed), so the resume takes the single-forget path this test asserts.
            command == RemoteCommands.TMUX_LIST_SESSIONS ->
                "1700000000 0 1 ${RemoteCommands.TMUX_KEEPALIVE_SESSION}\n"
            else -> ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession {
            onPhaseChange?.invoke("Opening channel…")
            return shell
        }
    }

    private class FakeShell : TerminalSession {
        override val output = MutableSharedFlow<ByteArray>(replay = 1)
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow<Int?>(null)
        override val remoteExited = MutableStateFlow(false)
        override suspend fun write(bytes: ByteArray) = Unit
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() {
            closed.value = true
        }
    }

    private companion object {
        const val NAME = "omniterm-killgate-fixture"
    }
}

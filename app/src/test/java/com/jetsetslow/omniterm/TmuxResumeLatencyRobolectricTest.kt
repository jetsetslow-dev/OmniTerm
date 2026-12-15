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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TmuxResumeLatencyRobolectricTest {
    @Test
    fun slowOptionalCaptureDoesNotHoldAReadyShellAtOpeningChannel() = checkResume(controlMode = false)

    @Test
    fun slowHistoryDoesNotBlockControlScreenOrInput() = checkResume(controlMode = true)

    @Test
    fun newTmuxDoesNotWaitForHistoryBeforeItsSessionExists() = checkResume(controlMode = false, fresh = true)

    @Test
    fun selectingAnOpenTmuxChecksTheHostSilentlyAndKeepsRecoveryOnFailure() =
        checkResume(controlMode = false, reselect = true)

    @Test
    fun aConfirmedMissingOpenTmuxRemovesOnlyItsRecoveryWithoutCreatingAReplacement() =
        checkResume(controlMode = false, reselect = true, missing = true)

    /**
     * A background probe that started while the host was up and answers only after the tmux check
     * found it unreachable. Its "online" is older evidence, so the check's "offline" must land
     * last. It did not: main's CodeQL run failed the test above when the startup probe ran late.
     */
    @Test
    fun aProbeAnsweringAfterAFailedCheckDoesNotPutTheHostBackOnline() =
        checkResume(controlMode = false, reselect = true, probeAcrossCheck = true)

    private fun checkResume(
        controlMode: Boolean,
        fresh: Boolean = false,
        reselect: Boolean = false,
        missing: Boolean = false,
        probeAcrossCheck: Boolean = false,
    ) = runBlocking {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = CaptureBlockedTransport(controlMode)
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            // The mode is the host's and the saved session's own, never the app-wide setting. The
            // database outlives each test, so that setting can still hold "false" from an earlier
            // class; the model's first settings read could then land between a save here and its
            // write's overlay (this test's main dispatcher has no immediate dispatch, unlike the
            // app's), and the tmux attached in normal mode: the control-mode case failed 3 of 3
            // one-processor CI jobs that way.
            val id = repository.insertServer(ServerEntity(
                name = "Resume fixture", host = "fixture.invalid", username = "fixture", persistentSession = true,
                tmuxControlMode = controlMode,
            )).toInt()
            repository.upsertPersistentSession(
                PersistentSessionEntity("omniterm-latency-fixture", id, "Resume fixture", controlMode = controlMode),
            )
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) {
                model.servers.value.none { it.id == id } || model.restorablePersistentSessions.isEmpty()
            }
            withContext(main) {
                if (fresh) {
                    model.selectedServerId = id
                    model.connectTerminal()
                } else model.resumePersistentSession(id, "omniterm-latency-fixture")
            }
            withTimeout(5_000) { transport.opened.await() }
            val usable = clearsOnMainWithin(main, 5_000) { model.currentSessionId == null || model.isTerminalConnecting }
            assertTrue("A ready SSH channel must attach without waiting for an optional screen/history capture", usable)
            // A wrong mode is a broken fixture, not the latency regression: say so.
            assertTrue("The fixture must attach in the mode it saved", withContext(main) { model.currentSession?.controlMode } == controlMode)
            assertTrue(transport.shell.writes.any {
                it.contains(if (fresh) "new-session" else "attach-session -t omniterm-latency-fixture")
            })
            if (reselect) {
                if (probeAcrossCheck) {
                    transport.holdProbe = true
                    withContext(main) { model.refreshServer(id, markChecking = false) }
                    withTimeout(10_000) { transport.probeHeld.await() }
                }
                transport.blockPresence = true
                transport.presenceReply = if (missing) "no" else "SSH Error: connection refused"
                withContext(main) { model.resumePersistentSession(id, "omniterm-latency-fixture") }
                // The session is already on screen, so the check runs silently: it must not flip
                // the whole body to the full-screen Connecting view while it is in flight.
                assertFalse("Selecting an existing tmux must not replace the showing terminal while checking", model.isTerminalConnecting)
                assertTrue("The selected terminal stays showing during the check", model.currentSession != null)
                withTimeout(5_000) { transport.presenceStarted.await() }
                transport.presenceRelease.complete(Unit)
                // Completion is observable as the failure surfacing with the session marked down
                // (both outcomes set both, the offline status landing before the session flag).
                waitWhileOnMain(main) { model.terminalConnectError == null || model.currentSession?.isConnected == true }
                // The held probe's verdict, so its write has landed before the status is read.
                if (probeAcrossCheck) waitWhileOnMain(main, 10_000) { model.manualRefreshError == null }
                assertTrue("Failed host check must be visible", !model.terminalConnectError.isNullOrBlank())
                // Saved sessions are keyed by host and name, and the database outlives each test, so
                // only this host's entry counts: an earlier test's host may still have one by this name.
                if (missing) {
                    assertTrue("Confirmed missing work must not leave a recovery pointer", repository.getPersistentSessions().none { it.serverId == id && it.tmuxName == "omniterm-latency-fixture" })
                    assertTrue(checkNotNull(model.currentSession).tmuxSessionMissing)
                    assertTrue("The terminal buffer remains available", model.activeSessions.size == 1)
                } else {
                    assertTrue("An unreachable host must not erase tmux recovery", repository.getPersistentSessions().any { it.serverId == id && it.tmuxName == "omniterm-latency-fixture" })
                    assertTrue("Old open flags must not pin a rebooted host online", repository.getServerById(id)?.status == "offline")
                    assertTrue("The selected terminal must also acknowledge connection loss", model.currentSession?.isConnected == false)
                }
                assertTrue("Failed session checks must invalidate health", checkNotNull(repository.getServerById(id)).healthScore < 0)
            }
            if (controlMode) {
                withTimeout(5_000) { transport.captureStarted.await() }
                // Ordering, not elapsed time, is the property: ready must arrive while the
                // history capture is still blocked. The bound matches this test's other
                // synchronization waits (5s, the waitWhileOnMain default); a 2s bound
                // failed once on a loaded hosted runner (main's CodeQL build, run
                // 48808165895) while the same code passed on the PR and #201.
                val ready = clearsOnMainWithin(main, 5_000) { model.currentSession?.controlReady != true }
                assertTrue("Control mode must paint and enable input without waiting for full history (${controlState(model, main)})", ready)
                assertTrue("Control mode became ready only after history released", !transport.captureRelease.isCompleted)
                val session = checkNotNull(model.currentSession)
                val beforeHistory = synchronized(session.emulator) { session.emulator.snapshot().rows.toString() }
                assertTrue("Quiet pane must already be visible", beforeHistory.contains("VISIBLE_FIXTURE"))
                withContext(main) { model.pasteText("input-fixture") }
                withTimeout(2_000) {
                    while (transport.shell.writes.none { it.contains("send-keys -t %1") }) delay(10)
                }
                transport.captureRelease.complete(Unit)
                withTimeout(5_000) { session.historyHydrationJob?.join() }
                val afterHistory = synchronized(session.emulator) { session.emulator.snapshot().rows.toString() }
                assertTrue("History hydration must preserve the visible pane", afterHistory.contains("VISIBLE_FIXTURE"))
                assertTrue("Full history must still load", afterHistory.contains("HISTORY_FIXTURE"))
            }
        } finally {
            transport.captureRelease.complete(Unit)
            transport.presenceRelease.complete(Unit)
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private suspend fun controlState(model: AppViewModel, main: CoroutineDispatcher): String = withContext(main) {
        val session = model.currentSession
        "controlMode=${session?.controlMode} controlReady=${session?.controlReady} pane=${session?.activePaneId} " +
            "initFailed=${session?.controlInitFailed} paneRevision=${session?.controlPaneChangeRevision?.get()}"
    }

    private class CaptureBlockedTransport(private val controlMode: Boolean) : SshTransport {
        val opened = CompletableDeferred<Unit>()
        val captureStarted = CompletableDeferred<Unit>()
        val captureRelease = CompletableDeferred<Unit>()
        val shell = FakeShell(controlMode)
        @Volatile var blockPresence = false
        @Volatile var presenceReply = "SSH Error: connection refused"
        val presenceStarted = CompletableDeferred<Unit>()
        val presenceRelease = CompletableDeferred<Unit>()
        /** Holds the next probe's OS check until the presence check is released, then answers it. */
        @Volatile var holdProbe = false
        val probeHeld = CompletableDeferred<Unit>()
        private val unavailable get() = blockPresence && presenceReply.startsWith("SSH Error:")
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (command == RemoteCommands.OS_PROBE && holdProbe && !probeHeld.isCompleted) {
                probeHeld.complete(Unit)
                presenceRelease.await()
                // After the check's verdict, as a slow runner had it: without ordering, this
                // answer's "online" was written last.
                delay(100)
                return ""
            }
            if (command == RemoteCommands.TMUX_CHECK) return "yes"
            if (command == RemoteCommands.tmuxHasSessionCommand("omniterm-latency-fixture")) {
                if (blockPresence) {
                    presenceStarted.complete(Unit)
                    presenceRelease.await()
                    return presenceReply
                }
                return "yes"
            }
            // The unavailable host refuses every other command too, background probes included.
            if (unavailable) return presenceReply
            if (controlMode) {
                if (command.contains("pane_id")) return "%1"
                if (command.contains("cursor_x")) return "0 0"
                if (command.contains("capture-pane")) return "VISIBLE_FIXTURE"
            } else if (command.contains("capture-pane")) captureRelease.await()
            return ""
        }
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String {
            if (command.contains("capture-pane")) {
                captureStarted.complete(Unit)
                captureRelease.await()
                onChunk("HISTORY_FIXTURE\n")
            }
            return ""
        }
        override suspend fun testConnection(creds: SshCredentials): String? =
            if (unavailable) "connection refused" else null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession {
            // The unavailable-host scenario must refuse every SSH path, including background
            // authentication and automatic reconnect; a successful fake probe is fresh evidence.
            if (unavailable) error("connection refused")
            onPhaseChange?.invoke("Opening channel…")
            opened.complete(Unit)
            return shell
        }
    }

    private class FakeShell(private val controlMode: Boolean) : TerminalSession {
        // As the real session: a bounded channel with one reader. A replaying shared flow dropped
        // all but the newest reply sent before the reader subscribed and held each write until
        // the reader took the previous reply, neither of which the app's transport does.
        private val outputChannel = Channel<ByteArray>(64) // the SSH session's OUTPUT_BUFFER_CHUNKS
        override val output = outputChannel.receiveAsFlow()
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow<Int?>(null)
        override val remoteExited = MutableStateFlow(false)
        val writes = java.util.concurrent.CopyOnWriteArrayList<String>()
        override suspend fun write(bytes: ByteArray) {
            val command = bytes.decodeToString()
            writes.add(command)
            if (controlMode) {
                val reply = if (command.contains("attach-session")) {
                    "%begin 1 1 0\n%end 1 1 0\n%session-changed $0 omniterm-latency-fixture\n"
                } else "%begin 1 2 1\n%end 1 2 1\n"
                outputChannel.send(reply.toByteArray())
            }
        }
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() { closed.value = true }
    }
}

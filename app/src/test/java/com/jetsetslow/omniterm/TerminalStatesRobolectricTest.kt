package com.jetsetslow.omniterm

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.InteractiveAuth
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * The terminal screen's states: what it shows while a connect runs, after one failed, and for a
 * session whose tmux session is gone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalStatesRobolectricTest {

    @get:Rule val compose = createComposeRule()

    private lateinit var main: kotlinx.coroutines.ExecutorCoroutineDispatcher

    /**
     * ST-TE-1: Cancel only hid the picker. A name check still running then completed and started
     * the connection, and its busy state disabled every host when the picker was reopened.
     */
    @Test
    fun dismissingTheNewSessionPickerDropsItsPendingNameCheck() = withShell { model, transport, hosts ->
        val host = hosts.first()
        show(model)
        openNewSessionPicker()
        compose.onNodeWithTag("term.newSession.nameField").performTextInput("checkme")
        transport.presenceGate = CompletableDeferred()
        compose.onNodeWithTag("term.newSession.host.$host").performClick()
        val checkStarted = withTimeoutOrNull(10_000) { transport.presenceAsked.await() } != null
        assertTrue(
            "the typed-name check must reach the host; execs=${transport.execCommands} " +
                "connecting=${withContext(main) { model.isTerminalConnecting }}",
            checkStarted,
        )

        compose.onNodeWithText("Cancel").performClick()
        val busyAfterCancel = withContext(main) { model.tmuxNameCheckBusy }

        transport.presenceGate?.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.tmuxNameCheckBusy || model.isTerminalConnecting }
        compose.waitForIdle()

        assertTrue(
            "a dismissed picker must not connect; opened ${transport.openedHosts}",
            transport.openedHosts.isEmpty(),
        )
        assertFalse("the dismissed check must not stay busy", busyAfterCancel)
    }

    /**
     * U5-1: leaving composition (rotation) disposes the picker without touching Cancel. Its
     * pending name check must be voided there too, or a late Available answer still connects.
     */
    @Test
    fun disposingTheNewSessionPickerDropsItsPendingNameCheck() = withShell { model, transport, hosts ->
        val host = hosts.first()
        val screenShown = mutableStateOf(true)
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    if (screenShown.value) ShellScreen(model)
                }
            }
        }
        compose.waitForIdle()
        openNewSessionPicker()
        compose.onNodeWithTag("term.newSession.nameField").performTextInput("checkme")
        transport.presenceGate = CompletableDeferred()
        compose.onNodeWithTag("term.newSession.host.$host").performClick()
        val checkStarted = withTimeoutOrNull(10_000) { transport.presenceAsked.await() } != null
        assertTrue("the typed-name check must reach the host; execs=${transport.execCommands}", checkStarted)

        compose.runOnUiThread { screenShown.value = false }
        compose.waitForIdle()
        val busyAfterDispose = withContext(main) { model.tmuxNameCheckBusy }

        transport.presenceGate?.complete(Unit)
        waitWhileOnMain(main, 10_000) { model.tmuxNameCheckBusy || model.isTerminalConnecting }
        compose.waitForIdle()

        assertTrue(
            "a disposed picker must not connect; opened ${transport.openedHosts}",
            transport.openedHosts.isEmpty(),
        )
        assertFalse("the disposed check must not stay busy", busyAfterDispose)
    }

    /**
     * ST-TE-2: the host bar stays live during a connect, but with no session its handler did
     * nothing: the header named the picked host while the connect kept its original target, and a
     * failure was kept under the old host, so the shown host's card said nothing and had no Retry.
     */
    @Test
    fun pickingAnotherHostDuringAConnectRetargetsIt() = withShell { model, transport, hosts ->
        val second = hosts.last()
        show(model)
        transport.shellGate = CompletableDeferred()
        compose.onNodeWithTag("terminal.connectCard.connect").performClick()
        assertEquals(
            "the first host connects",
            "states-a.invalid",
            withTimeoutOrNull(10_000) { transport.shellRequests.receive() },
        )

        compose.onNodeWithContentDescription("Switch host").performClick()
        compose.onNodeWithText("States B", substring = true).performClick()

        val retargeted = withTimeoutOrNull(10_000) { transport.shellRequests.receive() }
        transport.shellGate?.complete(Unit)
        assertEquals(
            "the picked host is the one connecting, not the header only",
            withContext(main) { model.servers.value.single { it.id == second }.host },
            retargeted,
        )
    }

    /**
     * ST-TE-3: the connecting spinner, phase and Cancel, and the connect error, were drawn only
     * in the focused pane; tapping the other pane moved focus and the connecting pane fell back
     * to "Empty pane", losing its Cancel.
     */
    @Test
    fun theConnectingPaneKeepsItsProgressWhenFocusMoves() = withShell { model, transport, hosts ->
        show(model)
        withContext(main) { model.enterMultiSsh() }
        compose.waitForIdle()
        transport.shellGate = CompletableDeferred()
        withContext(main) {
            model.setMultiSshFocus(1)
            model.selectedServerId = hosts.first()
            model.connectTerminal()
        }
        withTimeout(10_000) { transport.shellRequests.receive() }

        withContext(main) { model.setMultiSshFocus(2) }
        compose.waitForIdle()
        fun cancelsInPane(pane: Int) = compose.onAllNodes(
            hasText("Cancel") and hasAnyAncestor(hasContentDescription("Terminal pane $pane", substring = true)),
        ).fetchSemanticsNodes().size
        val cancelsInPane1 = cancelsInPane(1)
        val cancelsInPane2 = cancelsInPane(2)
        transport.shellGate?.complete(Unit)
        assertEquals("the connecting pane keeps its Cancel", 1, cancelsInPane1)
        assertEquals("the other pane does not show it", 0, cancelsInPane2)
    }

    /**
     * ST-TE-5: assigning a session to a pane while a connect targets it was silently overwritten
     * when the connect landed; the picker had no connecting guard.
     */
    @Test
    fun assigningASessionToAConnectingPaneIsRefused() = withShell { model, transport, hosts ->
        show(model)
        withContext(main) { model.enterMultiSsh() }
        compose.waitForIdle()
        transport.shellGate = CompletableDeferred()
        withContext(main) {
            model.setMultiSshFocus(1)
            model.selectedServerId = hosts.first()
            model.connectTerminal()
        }
        withTimeout(10_000) { transport.shellRequests.receive() }

        val background = withContext(main) {
            ShellSession(99, "Background", IdleShell(), TerminalEmulator()).also { TerminalSessionManager.addSession(it) }
        }
        withContext(main) { model.assignMultiSshPane(1, background.id) }
        compose.waitForIdle()
        val assigned = withContext(main) { model.multiSshSessionId1 }
        val toast = withTimeoutOrNull(5_000) {
            while (ShadowToast.getTextOfLatestToast() == null) kotlinx.coroutines.delay(10)
            ShadowToast.getTextOfLatestToast()
        }
        transport.shellGate?.complete(Unit)
        assertNull("the connect keeps the pane; the assignment must not fill it", assigned)
        assertTrue("the refusal is explained: $toast", toast?.contains("already connecting") == true)
    }

    /**
     * ST-TE-4: Retry and Reconnect were offered for a session whose tmux session is confirmed
     * gone, but reconnecting returns at once in that state: the button did nothing.
     */
    @Test
    fun aTmuxSessionConfirmedGoneOffersNoRetryOrReconnect() = withShell { model, _, hosts ->
        val missingError = "tmux confirmed that this session no longer exists."
        withContext(main) {
            ShellSession(hosts.first(), "States A", IdleShell(), TerminalEmulator()).apply {
                isConnected = false
                tmuxSessionMissing = true
                disconnectError = missingError
                TerminalSessionManager.addSession(this)
                model.currentSessionId = id
            }
        }
        show(model)
        compose.waitForIdle()
        assertEquals(
            "the banner shows the reason",
            1,
            compose.onAllNodesWithText(missingError).fetchSemanticsNodes().size,
        )
        assertTrue(
            "no Retry in the banner",
            compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isEmpty(),
        )
        // The banner is not a dead end: with nothing left to end on the host, Dismiss asks nothing.
        compose.onNodeWithTag("shell.dismiss").assertExists()
        assertTrue(
            "no quick Reconnect",
            compose.onAllNodesWithContentDescription("Reconnect current session").fetchSemanticsNodes().isEmpty(),
        )

        withContext(main) { model.currentSessionId = null }
        compose.waitForIdle()
        assertTrue(
            "no Reconnect on the session row",
            compose.onAllNodesWithContentDescription("Reconnect").fetchSemanticsNodes().isEmpty(),
        )
        withContext(main) { model.requestDisconnectSession(model.activeSessions.single().id) }
        assertTrue("dismissed", withContext(main) { model.activeSessions.isEmpty() })
        assertNull("without asking to end it", withContext(main) { model.pendingDisconnectSessionId })
    }

    /**
     * ST-TE-6: a keep-alive foreground service Android refused was only logged: the sessions
     * stayed, the service that protects them did not run, and nothing said so. The terminal now
     * says once that the session may stop in the background, and can dismiss it.
     */
    @Test
    fun aRefusedKeepAliveServiceIsSaidOnceOnTheTerminal() = withShell { model, _, hosts ->
        withContext(main) {
            ShellSession(hosts.first(), "States A", IdleShell(), TerminalEmulator()).apply {
                isConnected = true
                TerminalSessionManager.addSession(this)
                model.currentSessionId = id
            }
        }
        show(model)
        compose.waitForIdle()
        assertTrue(
            "nothing is said before a failure",
            compose.onAllNodesWithText(KEEP_ALIVE_REFUSED).fetchSemanticsNodes().isEmpty(),
        )

        val application = ApplicationProvider.getApplicationContext<Application>()
        val service = Robolectric.buildService(SessionService::class.java).create().get()
        shadowOf(service).setThrowInStartForeground(
            android.app.ForegroundServiceStartNotAllowedException("fixture refusal"),
        )
        fun update() {
            service.onStartCommand(
                Intent(application, SessionService::class.java)
                    .setAction(SessionService.ACTION_UPDATE_SESSIONS)
                    .putStringArrayListExtra(SessionService.EXTRA_SESSIONS, arrayListOf("fixture-id\nStates A")),
                0,
                1,
            )
            compose.waitForIdle()
        }
        update()

        assertEquals(
            "the refusal is said once",
            1,
            compose.onAllNodesWithText(KEEP_ALIVE_REFUSED).fetchSemanticsNodes().size,
        )
        compose.onNodeWithText("Dismiss").performClick()
        compose.waitForIdle()
        assertTrue(
            "dismissed",
            compose.onAllNodesWithText(KEEP_ALIVE_REFUSED).fetchSemanticsNodes().isEmpty(),
        )
        // Every session change asks for the service again: the same refusal is not news.
        update()
        assertTrue(
            "still dismissed after the next refusal",
            compose.onAllNodesWithText(KEEP_ALIVE_REFUSED).fetchSemanticsNodes().isEmpty(),
        )
    }

    /**
     * ST-TE-7: the split pane's BG/LEAVE chip stayed enabled while the header's identical action
     * was disabled unless the session was persistent or connected. On a dead non-persistent
     * session it confirmed that the SSH session would stay active in the background, which it
     * would not.
     */
    @Test
    fun aDeadNonPersistentPaneOffersNoBackgroundAction() = withShell { model, _, hosts ->
        withContext(main) {
            ShellSession(hosts.first(), "States A", IdleShell(), TerminalEmulator()).apply {
                isConnected = false
                persistent = false
                TerminalSessionManager.addSession(this)
                model.currentSessionId = id
            }
            model.enterMultiSsh()
        }
        show(model)
        compose.waitForIdle()
        compose.onNodeWithText("BG").performClick()
        compose.waitForIdle()
        assertTrue(
            "no confirmation for a session that cannot go to the background",
            compose.onAllNodesWithText("Send Session to Background?").fetchSemanticsNodes().isEmpty(),
        )
    }

    /**
     * The per-session disconnect dialog is composed inside AppCoreScaffold, which has no
     * isolated entry point to render it from a test, so its moved text is checked at the
     * resource: the same sentences the literals had.
     */
    @Test
    fun theSingleSessionDisconnectTextsAreResources() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(
            "Disconnect States A and stop anything running in that terminal? Use Background in the terminal session menu to keep it connected.",
            app.getString(R.string.terminal_disconnect_session_body, "States A"),
        )
        assertEquals(
            "This disconnects the local SSH session and terminates its remote tmux session, stopping anything running inside it. Use Leave in the terminal session menu when you want to resume it later.",
            app.getString(R.string.terminal_disconnect_persistent_session_body),
        )
    }

    /**
     * BT-13: an empty pane's label is the string resource, and the pane header separates the
     * disconnect chip from the Leave/Background action.
     */
    @Test
    fun thePaneHeaderSeparatesDisconnectAndNamesAnEmptyPaneFromResources() = withShell { model, _, hosts ->
        withContext(main) {
            ShellSession(hosts.first(), "States A", IdleShell(), TerminalEmulator()).apply {
                isConnected = true
                persistent = true
                TerminalSessionManager.addSession(this)
                model.currentSessionId = id
            }
            model.enterMultiSsh()
        }
        show(model)
        compose.waitForIdle()

        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(
            "an empty pane is labelled",
            compose.onAllNodesWithText(app.getString(R.string.empty_pane)).fetchSemanticsNodes().isNotEmpty(),
        )
        val leave = compose.onNodeWithText(app.getString(R.string.leave), useUnmergedTree = true).getUnclippedBoundsInRoot()
        val divider = compose.onNodeWithTag("term.paneHeader.divider", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val disconnect = compose.onNodeWithText("✕", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the divider comes after Leave", divider.left >= leave.right)
        assertTrue("Disconnect comes after the divider", disconnect.left >= divider.right)
    }

    private fun openNewSessionPicker() {
        compose.onNodeWithContentDescription("Open or switch terminal session").performClick()
        compose.onNodeWithText("New session…").performClick()
    }

    private fun show(model: AppViewModel) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
            }
        }
        compose.waitForIdle()
    }

    private fun withShell(
        block: suspend (AppViewModel, TerminalStatesTransport, List<Int>) -> Unit,
    ) = runBlocking {
        // A Looper on the test Main thread: notices posted there (Toast) need one, as on a phone.
        main = Executors.newSingleThreadExecutor { runnable ->
            Thread {
                android.os.Looper.prepare()
                runnable.run()
            }
        }.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val hosts = listOf("States A" to "states-a.invalid", "States B" to "states-b.invalid").map { (name, host) ->
                repo.insertServer(
                    ServerEntity(name = name, host = host, username = "fixture", persistentSession = true),
                ).toInt()
            }
            val transport = TerminalStatesTransport()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("states", model)
            waitWhileOnMain(main, 10_000) {
                hosts.any { id ->
                    val server = model.servers.value.firstOrNull { it.id == id }
                    server == null || server.status != "online"
                }
            }
            withContext(main) {
                model.saveTmuxControlMode(false)
                model.selectedServerId = hosts.first()
            }
            block(model, transport, hosts)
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

    /**
     * A Linux host with tmux. Its tmux presence check waits on [presenceGate] when one is set, so a
     * test can act while a name check is still running.
     */
    private class TerminalStatesTransport : SshTransport {
        @Volatile var presenceGate: CompletableDeferred<Unit>? = null
        val presenceAsked = CompletableDeferred<Unit>()
        @Volatile var shellGate: CompletableDeferred<Unit>? = null
        val shellRequests = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val openedHosts = CopyOnWriteArrayList<String>()
        val execCommands = CopyOnWriteArrayList<String>()

        override suspend fun signIn(creds: SshCredentials, interactiveAuth: InteractiveAuth): String? = null

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            execCommands += command
            return when {
                command == RemoteCommands.OS_PROBE -> "Linux\n/bin/sh"
                command == RemoteCommands.TMUX_CHECK -> "yes"
                "tmux list-sessions" in command && "echo yes || echo no" in command -> {
                    presenceAsked.complete(Unit)
                    presenceGate?.await()
                    "no"
                }
                // A typed name that is free is created by side exec before the shell opens.
                "new-session" in command -> RemoteCommands.TMUX_SESSION_CREATED_MARKER
                else -> ""
            }
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession {
            openedHosts += creds.host
            shellRequests.send(creds.host)
            shellGate?.await()
            return QuietShell()
        }
    }

    private class QuietShell : TerminalSession {
        override val output = MutableSharedFlow<ByteArray>()
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow<Int?>(null)
        override val remoteExited = MutableStateFlow(false)
        override suspend fun write(bytes: ByteArray) = Unit
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() { closed.value = true }
    }

    private companion object {
        const val KEEP_ALIVE_REFUSED =
            "Background protection could not start: the session may stop in the background."
    }
}

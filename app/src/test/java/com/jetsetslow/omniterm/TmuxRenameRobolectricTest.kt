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
import com.jetsetslow.omniterm.ui.TmuxNameAvailability
import com.jetsetslow.omniterm.ui.TmuxRenameResult
import com.jetsetslow.omniterm.ui.shouldPollTmuxPaneDead
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Host-side tmux session naming: renaming a session the user picked (including one another tmux
 * client created) and creating a new session under a typed name, against a fake transport whose
 * "host" keeps a set of session names. A rename lands locally only when tmux confirms the new
 * name; a refused name never reaches the host.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TmuxRenameRobolectricTest {

    @Test
    fun renameSuccessRekeysTheSavedRowAndTheLiveSession() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        val result = rename(model, a, "main", "job1")
        assertEquals(TmuxRenameResult.Renamed, result)

        assertEquals("job1", live.tmuxName)
        val saved = repository.getPersistentSessions().single()
        assertEquals(a to "job1", saved.serverId to saved.tmuxName)
        assertTrue("the model follows", model.isTmuxSessionOpen(a, "job1"))
        assertFalse(model.isTmuxSessionOpen(a, "main"))
        assertTrue(
            "collision check ran before the rename: ${transport.execCommands}",
            transport.execCommands.indexOf(RemoteCommands.tmuxHasSessionCommand("job1")) in
                0 until transport.execCommands.indexOf(RemoteCommands.tmuxRenameSessionCommand("main", "job1")),
        )
    }

    @Test
    fun renameOntoAnExistingNameIsRefusedBeforeAnyRenameRuns() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        transport.execCommands.clear()
        val result = rename(model, a, "main", "taken")
        assertEquals(TmuxRenameResult.NameTaken, result)

        assertFalse(
            "no rename may reach the host: ${transport.execCommands}",
            transport.execCommands.any { it.contains("rename-session") },
        )
        assertEquals("main", live.tmuxName)
        assertEquals(listOf("main"), repository.getPersistentSessions().map { it.tmuxName })
    }

    @Test
    fun aRenameTmuxDoesNotConfirmLeavesLocalStateUntouched() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        transport.renameBehavior = RenameTransport.Behavior.SshError
        assertTrue(rename(model, a, "main", "job1") is TmuxRenameResult.NotConfirmed)
        transport.renameBehavior = RenameTransport.Behavior.SilentNoOp
        assertTrue(rename(model, a, "main", "job1") is TmuxRenameResult.NotConfirmed)

        assertEquals("main", live.tmuxName)
        assertEquals(listOf("main"), repository.getPersistentSessions().map { it.tmuxName })
        assertTrue(model.isTmuxSessionOpen(a, "main"))
    }

    @Test
    fun sameNameAndInvalidNamesNeverReachTheHost() = withHost { model, _, transport, a ->
        // The ViewModel's start-up telemetry probes the host in the background (the OS probe
        // below) on IO, whenever it gets scheduled — that exec is setup noise, not the rename.
        // Wait for it to have run, snapshot the record, and judge only what execs after: the
        // rename calls themselves must not run anything (validation refuses synchronously).
        awaitTrue { transport.execCommands.any { it.contains("uname -s") } }
        val snapshot = transport.execCommands.size
        assertEquals(TmuxRenameResult.AlreadyNamed, rename(model, a, "main", "main"))
        assertEquals(
            TmuxRenameResult.Invalid(RemoteCommands.TmuxSessionNameProblem.InvalidCharacter),
            rename(model, a, "main", "a.b"),
        )
        assertEquals(
            TmuxRenameResult.Invalid(RemoteCommands.TmuxSessionNameProblem.LeadingDash),
            rename(model, a, "main", "-x"),
        )
        val ran = transport.execCommands.drop(snapshot)
        assertTrue(
            "nothing ran for the renames: $ran",
            ran.none { it.contains("rename-session") || it.contains("list-sessions") },
        )
        assertFalse(transport.shellOpened)
    }

    /** The rename's answer was lost (timeout) after it landed: listing must still converge locals. */
    @Test
    fun aRenameWhoseAnswerWasLostStillConvergesByListing() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        transport.renameBehavior = RenameTransport.Behavior.TimedOutAfterLanding
        assertEquals(TmuxRenameResult.Renamed, rename(model, a, "main", "job1"))

        assertEquals("job1", live.tmuxName)
        assertEquals(listOf("job1"), repository.getPersistentSessions().map { it.tmuxName })
    }

    /**
     * U1-6: the new name taken and the old session gone, with NO rename this VM ever sent,
     * is a name the user picked that belongs to somebody else — NameTaken, and nothing
     * local may be re-keyed onto it (the real `play` row must survive).
     */
    @Test
    fun takenNameWithOldSessionGoneAndNoPriorAttemptIsNotRekeyed() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        repository.upsertPersistentSession(PersistentSessionEntity("work", a, "a", adopted = true))
        repository.upsertPersistentSession(PersistentSessionEntity("play", a, "a", adopted = true))
        // "work" ended on the host for unrelated reasons; "play" is another client's session.
        transport.sessionsOnHost += "play"
        transport.execCommands.clear()

        assertEquals(TmuxRenameResult.NameTaken, rename(model, a, "work", "play"))

        assertFalse(
            "no rename may reach the host: ${transport.execCommands}",
            transport.execCommands.any { it.contains("rename-session") },
        )
        assertEquals("main", live.tmuxName)
        assertEquals(
            setOf("main", "work", "play"),
            repository.getPersistentSessions().map { it.tmuxName }.toSet(),
        )
        assertTrue(transport.sessionsOnHost.containsAll(listOf("main", "play")))
    }

    /**
     * U1-6: an earlier attempt that provably did not land (the old name still there, listed)
     * spends the pending record — if the old session then ends and the new name appears as
     * somebody else's, a retry must not re-key onto it.
     */
    @Test
    fun renameThatProvablyDidNotLandDoesNotReconcileOnARetry() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        transport.renameBehavior = RenameTransport.Behavior.SilentNoOp
        assertTrue(rename(model, a, "main", "job1") is TmuxRenameResult.NotConfirmed)
        assertEquals("main", live.tmuxName)

        transport.sessionsOnHost.remove("main")
        transport.sessionsOnHost += "job1"
        transport.execCommands.clear()
        assertEquals(TmuxRenameResult.NameTaken, rename(model, a, "main", "job1"))

        assertFalse(
            "no rename may reach the host on the retry: ${transport.execCommands}",
            transport.execCommands.any { it.contains("rename-session") },
        )
        assertEquals("main", live.tmuxName)
        assertEquals(listOf("main"), repository.getPersistentSessions().map { it.tmuxName })
    }

    /**
     * U1-6's legitimate reconcile, across calls: the rename landed but its answer and the
     * first listing were both lost, so the retry reconciles from the pending record this VM
     * set before sending that exact rename — without sending a second rename.
     */
    @Test
    fun aLostAnswerReconcilesOnRetryFromThePendingRename() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        transport.renameBehavior = RenameTransport.Behavior.TimedOutAfterLanding
        transport.listSessionsFails = true
        assertTrue(rename(model, a, "main", "job1") is TmuxRenameResult.NotConfirmed)
        assertEquals("main", live.tmuxName)

        transport.listSessionsFails = false
        transport.execCommands.clear()
        assertEquals(TmuxRenameResult.Renamed, rename(model, a, "main", "job1"))

        assertFalse(
            "the retry reconciles, it must not rename again: ${transport.execCommands}",
            transport.execCommands.any { it.contains("rename-session") },
        )
        assertEquals("job1", live.tmuxName)
        assertEquals(listOf("job1"), repository.getPersistentSessions().map { it.tmuxName })
    }

    /** A stale saved row for the new name must lose to the confirmed rename, not block it. */
    @Test
    fun renameOntoAStaleSavedRowSucceedsWithExactlyOneRow() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        repository.upsertPersistentSession(PersistentSessionEntity("job1", a, "a", adopted = true))
        assertEquals(TmuxRenameResult.Renamed, rename(model, a, "main", "job1"))

        assertEquals("job1", live.tmuxName)
        assertEquals(listOf("job1"), repository.getPersistentSessions().map { it.tmuxName })
    }

    @Test
    fun aNewSessionCanBeCreatedUnderATypedName() = withHost { model, repository, transport, a ->
        onMain { model.connectTerminalTo(a, "work") }
        waitWhileOnMain(main, 10_000) { model.activeSessions.none { it.tmuxName == "work" } }

        val live = model.activeSessions.single { it.tmuxName == "work" }
        assertTrue(live.persistent)
        assertTrue(
            "created by side exec under the typed name: ${transport.execCommands}",
            transport.execCommands.any { it.contains("new-session -d -s work") },
        )
        assertTrue(
            // "work" itself was created by the side exec, so the shell only attaches it; the
            // keepalive ensure segment legitimately creates omniterm-keepalive in the same write.
            "then attached, not created again in the shell: ${transport.shell.writes}",
            transport.shell.writes.any { it.contains("attach-session -t work") } &&
                transport.shell.writes.none { it.contains("new-session -d -s work") },
        )
        awaitTrue { repository.getPersistentSessions().any { it.serverId == a && it.tmuxName == "work" } }
    }

    /** The shell channel fails after the side-exec creation: the orphan must be killed. */
    @Test
    fun aPreCreatedSessionIsKilledWhenTheShellCannotOpen() = withHost { model, _, transport, a ->
        transport.failNextShellOpen = true
        onMain { model.connectTerminalTo(a, "work") }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }

        assertTrue(
            "the pre-created session was killed, not orphaned: host=${transport.sessionsOnHost}",
            "work" !in transport.sessionsOnHost,
        )
        assertTrue(
            "cleanup ran the exact kill: ${transport.execCommands}",
            transport.execCommands.contains(RemoteCommands.tmuxKillCommand("work")),
        )
        assertTrue(model.activeSessions.none { it.tmuxName == "work" })
    }

    /** Another client grabs the typed name between the availability check and the creation. */
    @Test
    fun creatingUnderANameGrabbedInBetweenIsRefusedWithoutAShell() = withHost { model, repository, transport, a ->
        transport.grabWorkOnPresenceCheck = true
        onMain { model.connectTerminalTo(a, "work") }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }

        assertFalse("no shell may open", transport.shellOpened)
        assertTrue(model.activeSessions.none { it.tmuxName == "work" })
        assertTrue(repository.getPersistentSessions().none { it.tmuxName == "work" })
        val error = model.terminalConnectError.orEmpty()
        assertTrue("the refusal names the collision: $error", error.contains("already exists"))
    }

    /**
     * A kill that starts while a rename is in flight: the rename moves the kill's registry entry
     * to the new name's key, and the kill's finally must still remove it (by job identity), or
     * the moved entry leaks. The saved row for the new name must also survive the kill's
     * bookkeeping, which targeted the old name.
     */
    @Test
    fun aKillStartedDuringARenameLeavesNoRegistryEntryBehind() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        transport.renameGate = CompletableDeferred()
        transport.killGate = CompletableDeferred()
        val result = CompletableDeferred<TmuxRenameResult>()
        val srv = model.servers.value.single { it.id == a }
        onMain { model.renameTmuxSession(srv, "main", "job1") { result.complete(it) } }
        withTimeout(10_000) { transport.renameStarted.await() }

        onMain { model.disconnectSession(live.id) }
        withTimeout(10_000) { transport.killStarted.await() }

        transport.renameGate?.complete(Unit)
        assertEquals(TmuxRenameResult.Renamed, withTimeout(20_000) { result.await() })
        awaitTrue {
            synchronized(TerminalSessionManager.inFlightTmuxKills) {
                TerminalSessionManager.inFlightTmuxKills.keys.map { it.tmuxName }
            } == listOf("job1")
        }

        transport.killGate?.complete(Unit)
        awaitTrue {
            synchronized(TerminalSessionManager.inFlightTmuxKills) {
                TerminalSessionManager.inFlightTmuxKills.isEmpty()
            }
        }
        assertEquals(listOf("job1"), repository.getPersistentSessions().map { it.tmuxName })
    }

    @Test
    fun aBlankNameKeepsTheAutomaticUniqueName() = withHost { model, _, transport, a ->
        onMain { model.connectTerminalTo(a) }
        waitWhileOnMain(main, 10_000) { model.activeSessions.isEmpty() || model.isTerminalConnecting }

        val live = model.activeSessions.single()
        assertTrue("automatic name: ${live.tmuxName}", live.tmuxName.startsWith("omniterm-"))
        assertTrue(RemoteCommands.isAttachableTmuxName(live.tmuxName))
        assertFalse(transport.execCommands.any { it == RemoteCommands.tmuxHasSessionCommand(live.tmuxName) })
    }

    @Test
    fun creatingUnderATakenNameIsRefusedAndCreatesNothing() = withHost { model, repository, transport, a ->
        val availability = CompletableDeferred<TmuxNameAvailability>()
        val srv = model.servers.value.single { it.id == a }
        onMain { model.checkTmuxNameAvailable(srv, "taken") { availability.complete(it) } }
        assertEquals(TmuxNameAvailability.Taken, withTimeout(10_000) { availability.await() })

        onMain { model.connectTerminalTo(a, "taken") }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
        assertFalse("no shell may open", transport.shellOpened)
        assertTrue(model.activeSessions.none { it.tmuxName == "taken" })
        assertTrue(repository.getPersistentSessions().none { it.tmuxName == "taken" })
        val error = model.terminalConnectError.orEmpty()
        assertTrue("the refusal is explained: $error", error.contains("already exists"))
    }

    private lateinit var main: ExecutorCoroutineDispatcher

    private suspend fun onMain(block: () -> Unit) = withContext(main) { block() }

    /** U1-1: a live pane is left connected; only a dead-kept-visible pane ends its session. */
    @Test
    fun aLivePaneIsLeftConnectedByTheDeadPaneCheck() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        assertFalse(model.endTmuxSessionIfPaneDead(live))
        assertTrue(live.isConnected)
        assertEquals(listOf("main"), repository.getPersistentSessions().map { it.tmuxName })
    }

    /** U1-1: a crashed pane (status 3) ends the session with that status and forgets its row. */
    @Test
    fun aDeadCrashedPaneEndsTheSessionWithItsStatus() = withHost { model, repository, transport, a ->
        val live = attachMain(model, a)
        transport.deadPaneStatus["main"] = 3
        assertTrue(model.endTmuxSessionIfPaneDead(live))

        assertFalse(live.isConnected)
        assertEquals(3, live.endedExitStatus)
        assertTrue(
            "the recovery row is forgotten, so Resume cannot reattach to the dead pane",
            repository.getPersistentSessions().none { it.tmuxName == "main" },
        )
        assertTrue(
            "the user attached main from the host's list, so it stays there: no kill is started",
            synchronized(TerminalSessionManager.inFlightTmuxKills) { TerminalSessionManager.inFlightTmuxKills.isEmpty() },
        )
        transport.shellOpened = false
        onMain { model.retrySession(live.id) }
        assertFalse("an ended session is never reopened", transport.shellOpened)
        assertTrue(
            "no kill reaches the host: ${transport.execCommands}",
            transport.execCommands.none { it.contains("kill-session") },
        )
        assertTrue("main" in transport.sessionsOnHost)
    }

    /**
     * U1-1 poll cost: the dead-pane watch spends a side exec (through a jump host, a full SSH
     * handshake) only while the app is on screen and the session is still live.
     */
    @Test
    fun theDeadPaneWatchPollsOnlyInTheForeground() {
        assertTrue(shouldPollTmuxPaneDead(appInForeground = true, connected = true, ended = false))
        assertFalse("in the background: no exec", shouldPollTmuxPaneDead(appInForeground = false, connected = true, ended = false))
        assertFalse(shouldPollTmuxPaneDead(appInForeground = true, connected = false, ended = false))
        assertFalse(shouldPollTmuxPaneDead(appInForeground = true, connected = true, ended = true))
    }

    /**
     * U1-1: OmniTerm's own session whose panes are all dead is closed on the host too, through
     * the tracked kill a disconnect uses. Left there, the keepalive keeps it for good and Attach
     * existing tmux keeps offering it, where attaching shows only "Pane is dead".
     */
    @Test
    fun aDeadPaneInAnAppCreatedSessionIsKilledOnTheHostOnce() = withHost { model, repository, transport, a ->
        onMain { model.connectTerminalTo(a, "work") }
        waitWhileOnMain(main, 10_000) { model.activeSessions.none { it.tmuxName == "work" } || model.isTerminalConnecting }
        val live = model.activeSessions.single { it.tmuxName == "work" }
        assertFalse("created by OmniTerm, not adopted", live.adopted)
        awaitTrue { repository.getPersistentSessions().any { it.tmuxName == "work" } }
        transport.deadPaneStatus["work"] = 1
        transport.execCommands.clear()

        assertTrue(model.endTmuxSessionIfPaneDead(live))
        assertEquals(1, live.endedExitStatus)
        awaitTrue {
            "work" !in transport.sessionsOnHost &&
                synchronized(TerminalSessionManager.inFlightTmuxKills) { TerminalSessionManager.inFlightTmuxKills.isEmpty() }
        }
        assertEquals(
            "exactly one kill, for this session: ${transport.execCommands}",
            listOf(RemoteCommands.tmuxKillCommand("work")),
            transport.execCommands.filter { it.contains("kill-session") },
        )
        assertTrue(repository.getPersistentSessions().none { it.tmuxName == "work" })
    }

    private suspend fun awaitTrue(condition: suspend () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }

    /** Attaches the host's "main" session the way the dialog does; returns the live shell. */
    private suspend fun attachMain(model: AppViewModel, a: Int) =
        withContext(main) {
            model.openAttachTmux(model.servers.value.single { it.id == a })
            awaitListing(model)
            val session = checkNotNull(model.tmuxAttachListing.sessions).single { it.name == "main" }
            model.attachHostTmuxSession(session)
            waitWhileOnMain(main, 10_000) { model.currentSession?.tmuxName != "main" || model.isTerminalConnecting }
            checkNotNull(model.currentSession)
        }

    private suspend fun awaitListing(model: AppViewModel) {
        waitWhileOnMain(main, 10_000) { model.tmuxAttachListing.loading }
    }

    private suspend fun rename(
        model: AppViewModel,
        serverId: Int,
        oldName: String,
        newName: String,
    ): TmuxRenameResult {
        val result = CompletableDeferred<TmuxRenameResult>()
        val srv = model.servers.value.single { it.id == serverId }
        onMain { model.renameTmuxSession(srv, oldName, newName) { result.complete(it) } }
        return withTimeout(10_000) { result.await() }
    }

    private fun withHost(
        block: suspend (AppViewModel, AppRepository, RenameTransport, Int) -> Unit,
    ) = runBlocking {
        // Real time: AppViewModel does its database work on Dispatchers.IO.
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RenameTransport()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val a = repository.insertServer(
                ServerEntity(name = "a", host = "a.invalid", username = "fixture", persistentSession = true),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == a } }
            onMain { model.saveTmuxControlMode(false) }
            block(model, repository, transport, a)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /** A Linux host with tmux sessions "main" and "taken"; a rename may land, no-op, or error. */
    private class RenameTransport : SshTransport {
        enum class Behavior { Lands, SilentNoOp, SshError, TimedOutAfterLanding }

        val sessionsOnHost = mutableSetOf("main", "taken")
        /** When true, TMUX_LIST_SESSIONS answers like a lost reply (U1-6 retry test). */
        @Volatile var listSessionsFails = false
        @Volatile var renameBehavior = Behavior.Lands
        val execCommands = CopyOnWriteArrayList<String>()
        val shell = RecordingShell()
        @Volatile var shellOpened = false
        /** When set, the next presence check for "work" answers "no" but grabs it host-side. */
        @Volatile var grabWorkOnPresenceCheck = false
        /** Pane-dead answer per session name (U1-1): absent means the pane lives. */
        val deadPaneStatus = mutableMapOf<String, Int>()
        @Volatile var failNextShellOpen = false
        @Volatile var renameGate: CompletableDeferred<Unit>? = null
        @Volatile var killGate: CompletableDeferred<Unit>? = null
        val renameStarted = CompletableDeferred<Unit>()
        val killStarted = CompletableDeferred<Unit>()

        private val knownNames = listOf("main", "job1", "taken", "work", "play")

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            execCommands += command
            return when {
                command == RemoteCommands.OS_PROBE -> "Linux"
                command == RemoteCommands.TMUX_CHECK -> "yes"
                command == RemoteCommands.TMUX_LIST_SESSIONS ->
                    if (listSessionsFails) "SSH Error: list timed out"
                    else sessionsOnHost.joinToString("\n") { "1700000000 0 1 $it" }
                command == RemoteCommands.tmuxRenameSessionCommand("main", "job1") -> {
                    renameStarted.complete(Unit)
                    renameGate?.let { withContext(NonCancellable) { it.await() } }
                    when (renameBehavior) {
                        Behavior.Lands -> {
                            sessionsOnHost.remove("main")
                            sessionsOnHost += "job1"
                            ""
                        }
                        Behavior.SilentNoOp -> ""
                        Behavior.SshError -> "SSH Error: boom"
                        Behavior.TimedOutAfterLanding -> {
                            sessionsOnHost.remove("main")
                            sessionsOnHost += "job1"
                            "SSH Error: command timed out"
                        }
                    }
                }
                command == RemoteCommands.tmuxKillCommand("work") -> {
                    sessionsOnHost.remove("work")
                    ""
                }
                command == RemoteCommands.tmuxKillCommand("main") -> {
                    killStarted.complete(Unit)
                    killGate?.let { withContext(NonCancellable) { it.await() } }
                    sessionsOnHost.remove("main")
                    ""
                }
                knownNames.any { command == RemoteCommands.tmuxKillCommand(it) } -> {
                    sessionsOnHost.removeAll { command == RemoteCommands.tmuxKillCommand(it) }
                    ""
                }
                command.contains("new-session -d -s work") &&
                    command.contains(RemoteCommands.TMUX_SESSION_CREATED_MARKER) ->
                    if ("work" in sessionsOnHost) {
                        // duplicate session: no marker, as on a real host
                        ""
                    } else {
                        sessionsOnHost += "work"
                        RemoteCommands.TMUX_SESSION_CREATED_MARKER
                    }
                command.contains("#{pane_dead}") -> knownNames
                    .firstOrNull { command == RemoteCommands.tmuxPaneDeadQuery(it) }
                    ?.let { name -> deadPaneStatus[name]?.let { status -> "1 $status" } ?: "0 " }
                    ?: ""
                else -> knownNames
                    .firstOrNull { command == RemoteCommands.tmuxHasSessionCommand(it) }
                    ?.let { name ->
                        val present = name in sessionsOnHost
                        if (name == "work" && !present && grabWorkOnPresenceCheck) {
                            grabWorkOnPresenceCheck = false
                            sessionsOnHost += "work"
                        }
                        if (present) "yes" else "no"
                    }
                    ?: ""
            }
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
            shellOpened = true
            if (failNextShellOpen) {
                failNextShellOpen = false
                throw RuntimeException("shell open failed fixture")
            }
            return shell
        }
    }

    private class RecordingShell : TerminalSession {
        override val output = MutableSharedFlow<ByteArray>(replay = 1)
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow<Int?>(null)
        override val remoteExited = MutableStateFlow(false)
        val writes = CopyOnWriteArrayList<String>()
        override suspend fun write(bytes: ByteArray) {
            writes.add(bytes.decodeToString())
        }
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() { closed.value = true }
    }
}

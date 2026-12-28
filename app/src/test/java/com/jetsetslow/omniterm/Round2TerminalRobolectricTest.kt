package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.billing.UnlockState
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshConfigHost
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BulkHostEdit
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Round-2 Servers/Terminal audit regressions (N1 address move, N3 notification-kill durability,
 * N4 bulk group bypass, N6–N8 mouse drag, N11 x capture cancellation, N12 pane lock, N13
 * host-limit import + tmux install dismiss) against a fake transport.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class Round2TerminalRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    // ── N1: address edits close live sessions; name-only edits keep them ──

    @Test
    fun addressEditClosesTheLiveSessionAndNamesOldToNew() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "Mover", host = "old.invalid", port = 22, username = "fixture"),
        ) { model, repo, id, main, _ ->
            val (shell, session) = connectShell(model, transport, id, main)
            assertNull(updateServerAwait(model, repo, id, main) { it.copy(host = "new.invalid", port = 2222) })
            waitWhileOnMain(main, 10_000) { model.activeSessions.any { it.serverId == id } }
            awaitTrue { shell.closed.value }
            delay(300)
            assertTrue(
                "no fresh shell may auto-open onto the new address",
                transport.shells.tryReceive().isFailure,
            )
            val notice = withContext(main) { model.consumeHostEditNotice() }
            assertTrue("notice must name old->new: $notice",
                notice.orEmpty().contains("old.invalid:22") && notice.orEmpty().contains("new.invalid:2222"))
            assertTrue("notice must say the terminal closed: $notice", notice.orEmpty().contains("closed"))
            // Input after the edit cannot reach the old machine: the session is gone.
            val writesBefore = shell.writes.size
            withContext(main) { model.typeText("secret") }
            delay(300)
            assertEquals(writesBefore, shell.writes.size)
            assertFalse(model.activeSessions.contains(session))
        }
    }

    @Test
    fun nameOnlyEditKeepsTheLiveSession() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "Keeper", host = "keep.invalid", port = 22, username = "fixture"),
        ) { model, repo, id, main, _ ->
            val (shell, session) = connectShell(model, transport, id, main)
            assertNull(updateServerAwait(model, repo, id, main) { it.copy(name = "Keeper Renamed") })
            delay(300)
            withContext(main) {
                assertTrue("session kept", model.activeSessions.contains(session))
                assertEquals("Keeper Renamed", session.serverName)
            }
            assertFalse("shell must stay open", shell.closed.value)
            assertNull(withContext(main) { model.consumeHostEditNotice() })
        }
    }

    // ── N3: notification kill durability ──

    @Test
    fun killLandsEvenWhenTheViewModelIsClearedMidKill() = runBlocking {
        val transport = gatedKillTransport(lands = true)
        withHarness(
            transport,
            ServerEntity(name = "Kill fixture", host = "kill.invalid", username = "fixture", persistentSession = true),
            setup = { repo, id -> repo.upsertPersistentSession(PersistentSessionEntity(KILL_NAME, id, "Kill fixture")) },
        ) { model, repo, id, main, store ->
            resumeAndStartKill(model, transport, id, main)
            try {
                // Sanctioned teardown (RealMainPollingPolicyTest): clear through the helper in
                // async, release the kill gate once the VM scope is actually cancelled, then
                // await both the landed kill and the teardown. The kill's verify+bookkeep runs
                // NonCancellable in production, so the helper's teardown joins cannot lose it.
                coroutineScope {
                    val clearing = async { clearViewModelsAndAwaitTerminalJobs(store, main) }
                    waitWhileOnMain(main, 10_000) { model.viewModelScope.coroutineContext[Job]?.isActive == true }
                    transport.killRelease.complete(Unit)
                    awaitTrue(10_000) { repo.getPersistentSessions().none { it.serverId == id && it.tmuxName == KILL_NAME } }
                    assertTrue("kill never landed: ${transport.events}", transport.events.contains("kill-end"))
                    clearing.await()
                }
            } finally {
                transport.killRelease.complete(Unit)
            }
        }
    }

    @Test
    fun unconfirmedKillAfterClearSurfacesOnTheNextViewModel() = runBlocking {
        val transport = gatedKillTransport(lands = false)
        withHarness(
            transport,
            ServerEntity(name = "Kill2 fixture", host = "kill2.invalid", username = "fixture", persistentSession = true),
            setup = { repo, id -> repo.upsertPersistentSession(PersistentSessionEntity(KILL_NAME, id, "Kill2 fixture")) },
        ) { model, repo, id, main, store ->
            resumeAndStartKill(model, transport, id, main)
            val secondStore = ViewModelStore()
            try {
                // Same sanctioned async-clear pattern as the landed-kill test: clear via the
                // helper, release the gate once the VM scope is cancelled, await teardown —
                // by then the unconfirmed kill has recorded its notice (NonCancellable
                // bookkeep), and a recreated ViewModel surfaces it on the connect-error path.
                coroutineScope {
                    val clearing = async { clearViewModelsAndAwaitTerminalJobs(store, main) }
                    waitWhileOnMain(main, 10_000) { model.viewModelScope.coroutineContext[Job]?.isActive == true }
                    transport.killRelease.complete(Unit)
                    clearing.await()
                }
                val application = ApplicationProvider.getApplicationContext<Application>()
                val recreated = withContext(main) { AppViewModel(application, transport) }
                secondStore.put("test", recreated)
                withContext(main) { recreated.selectedServerId = id }
                waitWhileOnMain(main, 10_000) { !recreated.hasOwnConnectError(id) }
                val error = withContext(main) { recreated.terminalConnectError }
                assertTrue("error was: $error", error.orEmpty().contains("could not be confirmed stopped"))
                assertTrue(
                    "recovery entry kept for an unconfirmed kill",
                    repo.getPersistentSessions().any { it.serverId == id && it.tmuxName == KILL_NAME },
                )
            } finally {
                transport.killRelease.complete(Unit)
                clearViewModelsAndAwaitTerminalJobs(secondStore, main)
            }
        }
    }

    // ── N4: assignGroupToBulk goes through the bulk-edit discipline ──

    @Test
    fun assignGroupToBulkReportsFailuresAndKeepsSelection() = runBlocking {
        val transport = Round2Transport()
        var goodId = -1
        withHarness(
            transport,
            ServerEntity(
                name = "Dangling", host = "dangling.invalid", username = "fixture",
                groupName = "Old", authType = "key", authKeyAlias = "gonekey",
            ),
            setup = { repo, _ ->
                goodId = repo.insertServer(
                    ServerEntity(
                        name = "Good", host = "good.invalid", username = "fixture",
                        groupName = "Old", authPassword = "fixturepass123", // gitleaks:allow -- fake test fixture password, not a real credential
                    ),
                ).toInt()
            },
        ) { model, repo, danglingId, main, _ ->
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == goodId } }
            withContext(main) {
                model.selectedServerIdsForBulk.addAll(listOf(danglingId, goodId))
                model.assignGroupToBulk("Work")
            }
            waitWhileOnMain(main, 10_000) { model.bulkEditRunning || model.bulkEditSkippedNames.isEmpty() }
            assertEquals("Work", repo.getServerById(goodId)?.groupName)
            assertEquals("Old", repo.getServerById(danglingId)?.groupName)
            withContext(main) {
                assertTrue("skipped names the dangling host: ${model.bulkEditSkippedNames}",
                    model.bulkEditSkippedNames.contains("Dangling"))
                assertEquals(setOf(danglingId, goodId), model.selectedServerIdsForBulk.toSet())
            }
        }
    }

    // ── Piecemeal N6: group-assign refusal/completion surface (no silent no-op) ──

    @Test
    fun assignGroupWhileBulkEditRunningRefusesVisibly() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "Grouped", host = "grouped.invalid", username = "fixture", groupName = "Old"),
        ) { model, repo, id, main, _ ->
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val fakeScope = CoroutineScope(Dispatchers.IO)
            try {
                withContext(main) {
                    model.selectedServerIdsForBulk.add(id)
                    model.applyBulkEditToSelected(
                        BulkHostEdit(groupName = "First"),
                        updateTimeoutMs = 30_000,
                        launchUpdate = { candidate, onResult, onSavedCommit ->
                            fakeScope.launch {
                                entered.complete(Unit); gate.await()
                                repo.updateServer(candidate); onSavedCommit(); onResult(null)
                            }
                        },
                    )
                }
                withTimeout(5_000) { entered.await() }
                val started = withContext(main) { model.assignGroupToBulk("Work") }
                assertFalse("second assign must refuse while the first edit runs", started)
                withContext(main) {
                    assertTrue(model.bulkEditRefusedMessage.orEmpty().contains("already being applied"))
                    val notice = model.consumeHostEditNotice()
                    assertTrue("refusal must surface on the notice channel: $notice",
                        notice.orEmpty().contains("already being applied"))
                }
                assertEquals("Old", repo.getServerById(id)?.groupName)
            } finally {
                gate.complete(Unit)
            }
        }
    }

    @Test
    fun assignGroupIdleCompletesClearsSelectionAndNotices() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "Grouped", host = "grouped.invalid", username = "fixture", groupName = "Old"),
        ) { model, repo, id, main, _ ->
            val started = withContext(main) {
                model.selectedServerIdsForBulk.add(id)
                model.assignGroupToBulk("Work")
            }
            assertTrue(started)
            waitWhileOnMain(main, 10_000) { model.bulkEditRunning }
            assertEquals("Work", repo.getServerById(id)?.groupName)
            withContext(main) {
                assertTrue("selection cleared on full success", model.selectedServerIdsForBulk.isEmpty())
                val notice = model.consumeHostEditNotice()
                assertTrue("completion must surface: $notice", notice.orEmpty().contains("assigned"))
            }
        }
    }

    // ── N6–N8 + N12: mouse drag state, buttons, lock, page keys ──

    @Test
    fun mouseDragRightButtonLockReleaseHoverAndReconnectReset() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "Mouse", host = "mouse.invalid", username = "fixture"),
        ) { model, _, id, main, _ ->
            val (shell, session) = connectShell(model, transport, id, main)
            withContext(main) {
                synchronized(session.emulator) {
                    session.emulator.feed("\u001B[?1002h\u001B[?1003h\u001B[?1006h".toByteArray())
                }
                assertTrue(model.terminalMouseReportsFor(session))
            }

            // Right-button press (2), then pressed motion: SGR M for press, 32+2 motion.
            withContext(main) {
                assertTrue(model.terminalMouseButtonFor(session, pressed = true, col = 5, row = 3, button = 2))
            }
            awaitTrue { shell.writtenText().contains("\u001B[<2;5;3M") }
            withContext(main) {
                assertTrue(model.terminalMouseMotionFor(session, pressed = true, col = 6, row = 3))
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            awaitTrue { shell.writtenText().contains("\u001B[<34;6;3M") }
            // Dedup: the same motion again sends nothing.
            val writesAfterMotion = shell.writes.size
            withContext(main) {
                assertFalse(model.terminalMouseMotionFor(session, pressed = true, col = 6, row = 3))
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(200)
            assertEquals(writesAfterMotion, shell.writes.size)

            // Locking mid-drag releases the held (right) button at the last cell.
            withContext(main) { model.updateTerminalReadOnly(true) }
            awaitTrue { shell.writtenText().contains("\u001B[<2;6;3m") }
            assertFalse(session.mouseButtonDown)
            withContext(main) {
                assertFalse("locked motion is refused", model.terminalMouseMotionFor(session, pressed = true, col = 7, row = 3))
            }

            // Page keys respect the pane lock except the explicit read-only navigation path.
            val writesAtLock = shell.writes.size
            withContext(main) {
                model.terminalSendPageKeysFor(session, up = true, count = 1)
                delay(200)
                assertEquals(writesAtLock, shell.writes.size)
                model.terminalSendPageKeysFor(session, up = true, count = 1, allowWhenLocked = true)
            }
            awaitTrue { shell.writtenText().contains("\u001B[5~") }

            // Unlock: ?1003 hover motion dispatches unpressed with button 3.
            withContext(main) { model.updateTerminalReadOnly(false) }
            withContext(main) {
                assertTrue(model.terminalMouseMotionFor(session, pressed = false, col = 4, row = 4, button = 99))
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            awaitTrue { shell.writtenText().contains("\u001B[<35;4;4M") }

            // Press again, then drop: the reconnect adoption must forget the held button, so
            // no motion can report a press nobody made on the new channel.
            withContext(main) {
                assertTrue(model.terminalMouseButtonFor(session, pressed = true, col = 2, row = 2, button = 0))
            }
            awaitTrue { session.mouseButtonDown }
            shell.drop()
            val (secondCreds, secondShell) = withTimeout(15_000) { transport.shells.receive() }
            assertEquals("mouse.invalid", secondCreds.host)
            awaitTrue(10_000) { session.isConnected && !session.reconnecting }
            // Await the reset itself on Main (not just isConnected): production now resets
            // atomically at adoption, before isConnected is published (PR #205 CI flake).
            waitWhileOnMain(main, 10_000) { session.mouseButtonDown }
            assertFalse("drag state reset on reconnect adoption", session.mouseButtonDown)
            assertTrue("no motion bytes on the new channel before a new press", secondShell.writes.isEmpty())
        }
    }

    // ── Piecemeal N4: enqueue failure leaves held=false; stale pending motions dropped ──

    @Test
    fun mousePressWithClosedInputQueueLeavesHeldFalse() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "MouseQ", host = "mouseq.invalid", username = "fixture"),
        ) { model, _, id, main, _ ->
            val (shell, session) = connectShell(model, transport, id, main)
            withContext(main) {
                synchronized(session.emulator) {
                    session.emulator.feed("\u001B[?1002h\u001B[?1006h".toByteArray())
                }
                assertTrue(model.terminalMouseReportsFor(session))
                // Close the wire queue: every enqueue now fails.
                session.terminalInputQueue?.close()
                assertFalse(
                    "press whose bytes never queued must report failure",
                    model.terminalMouseButtonFor(session, pressed = true, col = 5, row = 3, button = 0),
                )
            }
            assertFalse("enqueue failure leaves held=false", session.mouseButtonDown)
            delay(200)
            assertTrue("no bytes reached the transport", shell.writes.isEmpty())
        }
    }

    @Test
    fun coalescedMotionFromBeforeReconnectNeverFlushesOnNewChannel() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "MouseStale", host = "mousestale.invalid", username = "fixture"),
        ) { model, _, id, main, _ ->
            val (shell, session) = connectShell(model, transport, id, main)
            withContext(main) {
                synchronized(session.emulator) {
                    session.emulator.feed("\u001B[?1002h\u001B[?1003h\u001B[?1006h".toByteArray())
                }
                assertTrue(model.terminalMouseButtonFor(session, pressed = true, col = 2, row = 2, button = 0))
                // Coalesce a pressed motion but do NOT flush it (no looper idle yet).
                assertTrue(model.terminalMouseMotionFor(session, pressed = true, col = 3, row = 2))
            }
            assertTrue(session.mouseButtonDown)
            shell.drop()
            val (secondCreds, secondShell) = withTimeout(15_000) { transport.shells.receive() }
            assertEquals("mousestale.invalid", secondCreds.host)
            awaitTrue(10_000) { session.isConnected && !session.reconnecting }
            waitWhileOnMain(main, 10_000) { session.mouseButtonDown }
            // The pre-reconnect handler post now runs its flush: generation-stale, dropped.
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(300)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse("held state forgotten at adoption", session.mouseButtonDown)
            assertTrue(
                "no held-button motion reaches the new transport without a press: ${secondShell.writtenText()}",
                secondShell.writes.isEmpty(),
            )
        }
    }

    @Test
    fun pressedMotionWithoutAPressIsRefusedUnderTheLock() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "MouseNoPress", host = "mousenopress.invalid", username = "fixture"),
        ) { model, _, id, main, _ ->
            val (shell, session) = connectShell(model, transport, id, main)
            withContext(main) {
                synchronized(session.emulator) {
                    session.emulator.feed("\u001B[?1002h\u001B[?1003h\u001B[?1006h".toByteArray())
                }
                assertTrue(model.terminalMouseReportsFor(session))
                assertFalse(session.mouseButtonDown)
                assertFalse(
                    "pressed motion with no held button must be refused",
                    model.terminalMouseMotionFor(session, pressed = true, col = 6, row = 3, button = 0),
                )
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(200)
            assertTrue(
                "no motion bytes may reach the channel without a press: ${shell.writtenText()}",
                shell.writes.isEmpty(),
            )
        }
    }

    // ── N11: a cancelled history capture re-arms the dirty flag ──

    @Test
    fun cancelledHistoryCaptureRearmsTheDirtyFlag() = runBlocking {
        val transport = Round2Transport()
        transport.execStreamImpl = { _, command, _, _ ->
            if (command.contains("capture-pane")) {
                transport.captureStarted.complete(Unit)
                awaitCancellation()
            } else {
                ""
            }
        }
        withHarness(
            transport,
            ServerEntity(name = "Capture", host = "capture.invalid", username = "fixture"),
        ) { model, _, id, _, _ ->
            val manual = ShellSession(id, "Capture", Round2Shell(), TerminalEmulator(80, 24))
            manual.persistent = true
            manual.creds = SshCredentials(host = "capture.invalid", port = 22, username = "fixture")
            manual.scrollbackDirty = true
            TerminalSessionManager.addSession(manual)
            coroutineScope {
                val job = async { model.resyncTmuxScrollbackFor(manual) }
                withTimeout(10_000) { transport.captureStarted.await() }
                job.cancel()
                try {
                    job.await()
                    fail("cancelled capture must throw CancellationException")
                } catch (_: CancellationException) {
                }
            }
            assertTrue("dirty flag re-armed after cancellation", manual.scrollbackDirty)
        }
    }

    // ── N13: host-limit import recheck + dismiss cancels the tmux install ──

    @Test
    fun controlModeOutputDuringAHistoryCaptureReadsTheHistoryAgain() = runBlocking {
        val transport = gatedKillTransport(lands = true)
        val releaseCapture = CompletableDeferred<Unit>()
        transport.execStreamImpl = { _, command, _, onChunk ->
            if (command.contains("capture-pane")) {
                transport.captureStarted.complete(Unit)
                releaseCapture.await()
                onChunk("before the capture\n")
            }
            ""
        }
        withHarness(
            transport,
            ServerEntity(name = "Control", host = "control.invalid", username = "fixture", persistentSession = true),
            setup = { repo, id ->
                repo.upsertPersistentSession(PersistentSessionEntity(KILL_NAME, id, "Control", controlMode = true))
            },
        ) { model, _, id, main, _ ->
            waitWhileOnMain(main, 10_000) { model.restorablePersistentSessions.none { it.tmuxName == KILL_NAME } }
            withContext(main) { model.resumePersistentSession(id, KILL_NAME) }
            val (_, shell) = withTimeout(10_000) { transport.shells.receive() }
            withTimeout(10_000) { shell.reading.await() }
            waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
            val session = withContext(main) { model.activeSessions.single { it.tmuxName == KILL_NAME } }
            assertTrue(session.controlMode)
            session.activePaneId = "%1"

            // Without a capture under way every byte arrives, so nothing has to be read again.
            session.scrollbackDirty = false
            shell.emit("%output %1 first\\015\\012\n")
            awaitTrue { model.terminalBufferTextFor(session, full = true).contains("first") }
            assertFalse(session.scrollbackDirty)

            session.scrollbackDirty = true
            coroutineScope {
                val sync = async { model.resyncTmuxScrollbackFor(session) }
                withTimeout(10_000) { transport.captureStarted.await() }
                assertFalse(session.scrollbackDirty)
                shell.emit("%output %1 meanwhile\\015\\012\n")
                awaitTrue { model.terminalBufferTextFor(session, full = true).contains("meanwhile") }
                releaseCapture.complete(Unit)
                sync.await()
            }
            assertTrue("adopted", model.terminalBufferTextFor(session, full = true).contains("before the capture"))
            assertTrue("the older capture is not the last word", session.scrollbackDirty)
        }
    }

    @Test
    fun importStopsAtTheHostLimit() = runBlocking {
        val transport = Round2Transport()
        withHarness(
            transport,
            ServerEntity(name = "Only", host = "only.invalid", username = "fixture"),
        ) { model, repo, id, main, _ ->
            withContext(main) { model.updateLicenseEntitlement(enabled = true, unlock = UnlockState.CONFIRMED_NONE) }
            fun host(alias: String) = SshConfigHost(
                alias = alias, hostName = "imported.invalid", port = 22, user = "deploy",
                identityFile = null, jump = null, forwardAgent = false, compression = false,
                keepAliveSeconds = null, notes = emptyList(),
            )
            val summary = CompletableDeferred<String>()
            withContext(main) {
                model.importSshConfigHosts(listOf(host("first"), host("second")), defaultUser = "admin") {
                    summary.complete(it)
                }
            }
            val text = withTimeout(10_000) { summary.await() }
            assertTrue(text, text.contains("Imported 0 hosts."))
            assertTrue(text, text.contains("first"))
            assertTrue(text, text.contains("second"))
            assertEquals(listOf(id), repo.getAllServers().map { it.id })
        }
    }

    @Test
    fun dismissingTheTmuxInstallPromptCancelsTheInstall() = runBlocking {
        val transport = Round2Transport()
        transport.execImpl = { _, command -> if (command == RemoteCommands.TMUX_CHECK) "no" else "" }
        transport.execStreamImpl = { _, _, _, _ ->
            transport.streamStarted.complete(Unit)
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                transport.streamCancelled = true
                throw e
            }
        }
        withHarness(
            transport,
            ServerEntity(name = "NoTmux", host = "notmux.invalid", username = "fixture", persistentSession = true),
        ) { model, _, id, main, _ ->
            withContext(main) {
                model.selectedServerId = id
                model.connectTerminal()
            }
            waitWhileOnMain(main, 10_000) { model.tmuxInstallPromptServer == null }
            withContext(main) {
                assertEquals(id, model.tmuxInstallPromptServer?.id)
                model.installTmuxAndConnect()
                model.confirmPendingSudoAction()
            }
            withTimeout(10_000) { transport.streamStarted.await() }
            withContext(main) { model.dismissTmuxInstallPrompt() }
            awaitTrue(10_000) { transport.streamCancelled }
            assertFalse(withContext(main) { model.tmuxInstalling })
            assertTrue("no shell may open from a dismissed install", transport.shells.tryReceive().isFailure)
        }
    }

    // ── harness ──

    private suspend fun <T> withHarness(
        transport: Round2Transport,
        server: ServerEntity,
        setup: suspend (AppRepository, Int) -> Unit = { _, _ -> },
        block: suspend (AppViewModel, AppRepository, Int, CoroutineDispatcher, ViewModelStore) -> T,
    ): T {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val id = repo.insertServer(server).toInt()
            setup(repo, id)
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            return block(model, repo, id, main, store)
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

    private suspend fun connectShell(
        model: AppViewModel,
        transport: Round2Transport,
        id: Int,
        main: CoroutineDispatcher,
    ): Pair<Round2Shell, ShellSession> {
        withContext(main) {
            model.selectedServerId = id
            model.connectTerminal()
        }
        val (_, shell) = withTimeout(10_000) { transport.shells.receive() }
        withTimeout(10_000) { shell.reading.await() }
        val session = checkNotNull(withContext(main) { model.currentSession }) { "no current session after connect" }
        return shell to session
    }

    private suspend fun updateServerAwait(
        model: AppViewModel,
        repo: AppRepository,
        id: Int,
        main: CoroutineDispatcher,
        transform: (ServerEntity) -> ServerEntity,
    ): String? {
        val row = repo.getServerById(id)!!
        val saved = CompletableDeferred<String?>()
        withContext(main) { model.updateServer(transform(row)) { saved.complete(it) } }
        return withTimeout(10_000) { saved.await() }
    }

    /** Resumes the saved tmux session and disconnects it, leaving its remote kill gated. */
    private suspend fun resumeAndStartKill(
        model: AppViewModel,
        transport: Round2Transport,
        id: Int,
        main: CoroutineDispatcher,
    ) {
        // The recovery entry loads asynchronously at VM init; resuming before it lands is
        // refused ("no longer available"), so wait for the list to hold it first.
        waitWhileOnMain(main, 10_000) { model.restorablePersistentSessions.none { it.tmuxName == KILL_NAME } }
        withContext(main) {
            model.saveTmuxControlMode(false)
            model.resumePersistentSession(id, KILL_NAME)
        }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting || model.activeSessions.none { it.tmuxName == KILL_NAME } }
        val liveId = withContext(main) { model.activeSessions.single { it.tmuxName == KILL_NAME }.id }
        withContext(main) { model.disconnectSession(liveId) }
        withTimeout(5_000) { transport.killStarted.await() }
    }

    /** A transport whose tmux kill blocks on [Round2Transport.killRelease] until released. */
    private fun gatedKillTransport(lands: Boolean): Round2Transport =
        Round2Transport().apply {
            execImpl = { _, command ->
                when (command) {
                    RemoteCommands.tmuxKillCommand(KILL_NAME) -> {
                        events += "kill-start"
                        killStarted.complete(Unit)
                        withContext(NonCancellable) { killRelease.await() }
                        if (lands) {
                            killLanded = true
                            events += "kill-end"
                        }
                        ""
                    }
                    RemoteCommands.tmuxHasSessionCommand(KILL_NAME) -> if (killLanded) "no" else "yes"
                    else -> ""
                }
            }
        }

    private suspend fun awaitTrue(timeoutMs: Long = 10_000, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) { while (!condition()) delay(10) }
    }

    private class Round2Transport : SshTransport {
        val shells = Channel<Pair<SshCredentials, Round2Shell>>(Channel.UNLIMITED)
        val events = CopyOnWriteArrayList<String>()
        val killStarted = CompletableDeferred<Unit>()
        val killRelease = CompletableDeferred<Unit>()
        val captureStarted = CompletableDeferred<Unit>()
        val streamStarted = CompletableDeferred<Unit>()
        @Volatile var killLanded = false
        @Volatile var streamCancelled = false
        var execImpl: suspend (SshCredentials, String) -> String = { _, _ -> "" }
        var execStreamImpl: suspend (SshCredentials, String, String?, suspend (String) -> Unit) -> String =
            { _, _, _, _ -> "" }

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String =
            execImpl(creds, command)

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = execStreamImpl(creds, command, stdin, onChunk)

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession {
            onPhaseChange?.invoke("Opening channel…")
            return Round2Shell().also { shells.send(creds to it) }
        }
    }

    private class Round2Shell : TerminalSession {
        private val bytes = Channel<ByteArray>()
        val reading = CompletableDeferred<Unit>()
        val writes = CopyOnWriteArrayList<ByteArray>()
        override val output: Flow<ByteArray> = flow {
            reading.complete(Unit)
            for (chunk in bytes) emit(chunk)
        }
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow<Int?>(null)
        override val remoteExited = MutableStateFlow(false)
        override suspend fun write(bytes: ByteArray) {
            writes += bytes.copyOf()
        }
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() {
            closed.value = true
            bytes.close()
        }
        suspend fun emit(text: String) = bytes.send(text.toByteArray())
        fun drop() {
            closed.value = true
            bytes.close(IOException("Connection reset"))
        }
        fun writtenText(): String = writes.joinToString("") { it.decodeToString() }
    }

    private companion object {
        const val KILL_NAME = "omniterm-round2-kill-fixture"
    }
}

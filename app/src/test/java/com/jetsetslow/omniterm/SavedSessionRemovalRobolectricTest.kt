package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.ssh.SshConnectException
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BulkHostEdit
import org.junit.Assert.assertFalse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A saved tmux session can be removed even when its server is gone, and deleting a host only
 * touches the server when the user asks it to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SavedSessionRemovalRobolectricTest {

    // Seeding a key encrypts it through the Android Keystore; install the fake provider.
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun forgetDropsTheEntryWithoutTouchingTheServer() = withSavedSession { model, repository, transport, id ->
        onMain { model.requestRemoveSavedSession(id, NAME) }
        assertEquals(NAME, model.savedSessionPendingRemoval?.tmuxName)
        onMain { model.forgetSavedSession(id, NAME) }
        awaitTrue { repository.getPersistentSessions().isEmpty() && model.restorablePersistentSessions.isEmpty() }
        assertNull(model.savedSessionPendingRemoval)
        assertTrue("Forget must not end anything on the server", transport.kills.isEmpty())
    }

    @Test
    fun anUnreachableServerKeepsTheEntryAndStillOffersForget() = withSavedSession { model, repository, transport, id ->
        transport.reachable = false
        onMain {
            model.requestRemoveSavedSession(id, NAME)
            model.endSavedSession(id, NAME)
        }
        awaitTrue { !model.isEndingSavedSession && model.savedSessionRemovalError != null }
        assertTrue(checkNotNull(model.savedSessionRemovalError).startsWith("Couldn't reach Saved fixture"))
        assertNotNull("The dialog stays open with Forget", model.savedSessionPendingRemoval)
        assertTrue(repository.getPersistentSessions().any { it.tmuxName == NAME })

        onMain { model.forgetSavedSession(id, NAME) }
        awaitTrue { repository.getPersistentSessions().isEmpty() }
    }

    @Test
    fun endingDropsTheEntryOnceTmuxConfirmsItIsGone() = withSavedSession { model, repository, transport, id ->
        onMain {
            model.requestRemoveSavedSession(id, NAME)
            model.endSavedSession(id, NAME)
        }
        awaitTrue { repository.getPersistentSessions().isEmpty() && model.savedSessionPendingRemoval == null }
        assertEquals(listOf(NAME), transport.kills)
        assertNull(model.savedSessionRemovalError)
    }

    @Test
    fun deletingAHostLeavesItsTmuxRunningUnlessAsked() = withSavedSession { model, repository, transport, id ->
        val server = checkNotNull(repository.getServerById(id))
        onMain { model.deleteServer(server) }
        awaitTrue { repository.getServerById(id) == null }
        assertTrue("The dialog promises the remote machine is untouched", transport.kills.isEmpty())
        assertTrue(repository.getPersistentSessions().isEmpty())
    }

    @Test
    fun deletingAHostWithTheBoxTickedEndsItsSavedSessions() = withSavedSession { model, repository, transport, id ->
        val server = checkNotNull(repository.getServerById(id))
        assertEquals(1, model.tmuxSessionsOnHosts(setOf(id)).size)
        onMain { model.deleteServer(server, endTmuxSessions = true) }
        awaitTrue { repository.getServerById(id) == null }
        assertEquals(listOf(NAME), transport.kills)
    }

    @Test
    fun deletingSelectedHostsEndsTheirSessionsWhenAsked() = withSavedSession(
        before = { repository ->
            val second = repository.insertServer(ServerEntity(
                name = "Second fixture", host = "second.invalid", username = "fixture", persistentSession = true,
            )).toInt()
            repository.upsertPersistentSession(PersistentSessionEntity(SECOND, second, "Second fixture"))
        },
    ) { model, repository, transport, id ->
        val second = repository.getAllServers().single { it.name == "Second fixture" }.id
        awaitTrue { model.tmuxSessionsOnHosts(setOf(id, second)).size == 2 }
        onMain {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.addAll(listOf(id, second))
            model.deleteSelectedServers(endTmuxSessions = true)
        }
        awaitTrue { repository.getServerById(id) == null && repository.getServerById(second) == null }
        awaitTrue { transport.kills.size == 2 }
        assertEquals(setOf(NAME, SECOND), transport.kills.toSet())
        assertTrue(repository.getPersistentSessions().isEmpty())
        assertFalse(model.isMultiSelectMode)
        assertTrue(model.selectedServerIdsForBulk.isEmpty())
    }

    @Test
    fun selectAllSelectsOnlyTheHostsTheGroupFilterShows() = withSavedSession(
        before = { repository ->
            repository.insertServer(ServerEntity(
                name = "Work fixture", host = "work.invalid", username = "fixture", groupName = "Work", tags = "db",
            ))
            repository.insertServer(ServerEntity(
                name = "Lab fixture", host = "lab.invalid", username = "fixture", groupName = "Lab", tags = "web",
            ))
        },
    ) { model, repository, _, _ ->
        awaitTrue { model.servers.value.size == 3 }
        val workId = repository.getAllServers().single { it.groupName == "Work" }.id
        onMain {
            model.selectedGroupChips = setOf("Work")
            model.selectAllServers()
        }
        // Owner, 2026-12-12: with a group filter showing, Select All selected hosts the
        // filter hid. It must select exactly the visible hosts.
        assertEquals(setOf(workId), model.selectedServerIdsForBulk.toSet())
        onMain {
            model.selectedGroupChips = emptySet()
            model.selectedTagChips = setOf("db")
            model.selectAllServers()
        }
        assertEquals("a tag filter narrows Select All too", setOf(workId), model.selectedServerIdsForBulk.toSet())
        onMain {
            model.clearServerFilters()
            model.selectAllServers()
        }
        assertEquals(3, model.selectedServerIdsForBulk.size)
    }

    @Test
    fun bulkEditAppliesToTheSelectedHostsOnly() = withSavedSession(
        before = { repository ->
            repository.insertServer(ServerEntity(
                name = "Second fixture", host = "second.invalid", username = "fixture",
                groupName = "Lab", tags = "db",
            ))
            // The edit below switches the fixture to this key; a dangling alias is refused now.
            repository.insertKey(SshKeyEntity(
                alias = "main-key", keyType = "ED25519", privateKey = "fixture-private",
                publicKey = "fixture-public", fingerprint = "SHA256:fixture",
            ))
        },
    ) { model, repository, _, id ->
        awaitTrue { model.servers.value.size == 2 }
        val second = repository.getAllServers().single { it.name == "Second fixture" }.id
        onMain {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.addAll(listOf(id))
            model.applyBulkEditToSelected(
                BulkHostEdit(
                    groupName = "Work",
                    serverColor = "Ocean",
                    addTags = "prod",
                    inFleet = false,
                    autoRefresh = false,
                    credentialKeyAlias = "main-key",
                ),
            )
        }
        awaitTrue {
            val saved = repository.getServerById(id)
            saved != null && saved.groupName == "Work" && saved.serverColor == "Ocean" &&
                saved.tags == "prod" && !saved.inFleet && !saved.autoRefresh &&
                saved.authType == "key" && saved.authKeyAlias == "main-key" &&
                model.selectedServerIdsForBulk.isEmpty()
        }
        val untouched = checkNotNull(repository.getServerById(second))
        assertEquals("Lab", untouched.groupName)
        assertEquals("db", untouched.tags)
        assertTrue(untouched.inFleet)
        assertEquals("password", untouched.authType)
        assertTrue(model.bulkEditSkippedNames.isEmpty())
    }

    @Test
    fun bulkTestReportsEachSelectedHost() = withSavedSession(
        before = { repository ->
            repository.insertServer(ServerEntity(
                name = "Second fixture", host = "second.invalid", username = "fixture",
            ))
        },
    ) { model, _, _, id ->
        awaitTrue { model.servers.value.size == 2 }
        val second = model.servers.value.single { it.name == "Second fixture" }.id
        onMain {
            model.selectedServerIdsForBulk.addAll(listOf(id, second))
            model.testSelectedHosts()
        }
        awaitTrue { !model.bulkTestRunning && model.bulkTestResults.size == 2 }
        // Testing verifies hosts; it does not consume the selection.
        assertEquals(setOf(id, second), model.selectedServerIdsForBulk.toSet())
        val byName = model.bulkTestResults.associateBy { it.serverName }
        assertEquals(null, byName.getValue("Saved fixture").error)
        assertTrue(byName.getValue("Second fixture").error?.contains("timed out") == true)
        onMain { model.dismissBulkTestResults() }
        assertTrue(model.bulkTestResults.isEmpty())
    }

    @Test
    fun bulkEditSkipsTheCollidingTwinWithoutTouchingItsAutoRefreshOrSelection() = withSavedSession(
        before = { repository ->
            // A twin of the saved fixture (same endpoint + login) reached through tunnel 7,
            // seeded directly: the bulk edit below would retarget the fixture onto that same
            // tunnel, newly colliding with the twin, so the save must be refused.
            repository.insertServer(ServerEntity(
                name = "Twin fixture", host = "saved.invalid", username = "fixture", tunnelId = 7,
            ))
        },
    ) { model, repository, _, id ->
        awaitTrue { model.servers.value.size == 2 }
        onMain {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.add(id)
            model.applyBulkEditToSelected(
                BulkHostEdit(groupName = "Work", autoRefresh = false, tunnelTouched = true, tunnelId = 7),
            )
        }
        awaitTrue { model.bulkEditSkippedNames == listOf("Saved fixture") }
        val saved = checkNotNull(repository.getServerById(id))
        // A skipped host is left entirely unchanged, auto-refresh included ...
        assertTrue("skipped host keeps its auto-refresh", saved.autoRefresh)
        assertNull(saved.tunnelId)
        assertEquals("Default", saved.groupName)
        // ... and the selection (with multi-select mode) stays so the user can fix and retry.
        assertEquals(setOf(id), model.selectedServerIdsForBulk.toSet())
        assertTrue(model.isMultiSelectMode)
    }

    @Test
    fun bulkEditThatTimesOutBeforeLandingIsSkippedAndNeverLandsAfterwards() =
        withSavedSession { model, repository, _, id ->
            val gate = CompletableDeferred<Unit>()
            val fakeScope = CoroutineScope(Dispatchers.IO)
            onMain {
                model.isMultiSelectMode = true
                model.selectedServerIdsForBulk.add(id)
                model.applyBulkEditToSelected(
                    BulkHostEdit(groupName = "Work", autoRefresh = false),
                    updateTimeoutMs = 500,
                    launchUpdate = { _, _, _ -> fakeScope.launch { gate.await() } },
                )
            }
            awaitTrue { model.bulkEditSkippedNames == listOf("Saved fixture") }
            val saved = checkNotNull(repository.getServerById(id))
            assertEquals("timed-out edit did not land", "Default", saved.groupName)
            assertTrue("timed-out host keeps its auto-refresh", saved.autoRefresh)
            assertEquals(setOf(id), model.selectedServerIdsForBulk.toSet())
            assertTrue(model.isMultiSelectMode)
            // Releasing the abandoned save must not let it land after the classification.
            gate.complete(Unit)
            delay(300)
            val after = checkNotNull(repository.getServerById(id))
            assertEquals("Default", after.groupName)
            assertTrue(after.autoRefresh)
        }

    @Test
    fun bulkEditThatTimedOutAfterLandingCountsAsSaved() = withSavedSession { model, repository, _, id ->
        val gate = CompletableDeferred<Unit>()
        val fakeScope = CoroutineScope(Dispatchers.IO)
        onMain {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.add(id)
            model.applyBulkEditToSelected(
                BulkHostEdit(groupName = "Work", autoRefresh = false),
                updateTimeoutMs = 1_000,
                launchUpdate = { candidate, _, onSavedCommit ->
                    fakeScope.launch {
                        repository.updateServer(candidate)
                        onSavedCommit()
                        gate.await()
                    }
                },
            )
        }
        // The save landed before the timeout classification, so it counts as saved: its
        // auto-refresh change applies and the selection clears like any full success.
        awaitTrue {
            val saved = repository.getServerById(id)
            saved != null && saved.groupName == "Work" && !saved.autoRefresh
        }
        awaitTrue { !model.isMultiSelectMode && model.selectedServerIdsForBulk.isEmpty() }
        assertTrue(model.bulkEditSkippedNames.isEmpty())
    }

    /**
     * A cancellation-ignoring save that lands AFTER its host was classified skipped (past the
     * bounded join and the grace re-read) is corrected by the loop-end reconcile: re-reading
     * the skipped hosts moves the landed one to saved — with its auto-refresh applied —
     * instead of leaving a report that says skipped for an edit that is in the database.
     */
    @Test
    fun bulkEditSaveLandingAfterItsSkippedClassificationIsReconciledToSaved() = withSavedSession(
        before = { repository ->
            repository.insertServer(ServerEntity(
                name = "Second fixture", host = "second.invalid", username = "fixture",
            ))
        },
    ) { model, repository, _, id ->
        awaitTrue { model.servers.value.size == 2 }
        val second = repository.getAllServers().single { it.name == "Second fixture" }.id
        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<Unit>()
        val fakeScope = CoroutineScope(Dispatchers.IO)
        onMain {
            model.isMultiSelectMode = true
            // Name order puts the fixture first, so it is classified (timeout 500ms + the
            // bounded 5s join on its stuck save + grace) while the second host then runs.
            model.selectedServerIdsForBulk.addAll(listOf(id, second))
            model.applyBulkEditToSelected(
                BulkHostEdit(groupName = "Work", autoRefresh = false),
                updateTimeoutMs = 500,
                launchUpdate = { candidate, onResult, onSavedCommit ->
                    fakeScope.launch {
                        if (candidate.id == id) {
                            // Ignores cancellation (NonCancellable, landing included — a
                            // cancelled job would throw at the Room call) and lands when released.
                            withContext(NonCancellable) {
                                gateA.await()
                                repository.updateServer(candidate)
                            }
                            onSavedCommit()
                            // Never reports: the bulk timeout path owns this host's outcome.
                        } else {
                            // Also cancellation-ignoring: it lands when released, whether
                            // that is inside the join window or past classification.
                            withContext(NonCancellable) {
                                gateB.await()
                                repository.updateServer(candidate)
                            }
                            onSavedCommit()
                            onResult(null)
                        }
                    }
                },
            )
        }
        // The first host has been classified (processed == 1, second now gated in flight):
        // awaited on Main, where bulkEditDone is written (off-Main polling races the writes
        // around it — see RealMainPollingPolicyTest).
        waitWhileOnMain(main, 20_000) { model.bulkEditDone < 1 }
        val classified = checkNotNull(repository.getServerById(id))
        assertEquals("first host not landed yet", "Default", classified.groupName)
        // Now let the first save land — after its classification — while the second runs.
        gateA.complete(Unit)
        withTimeout(5_000) {
            while (repository.getServerById(id)?.groupName != "Work") delay(20)
        }
        gateB.complete(Unit)
        awaitTrue {
            val savedFirst = repository.getServerById(id)
            val savedSecond = repository.getServerById(second)
            savedFirst != null && savedSecond != null &&
                savedFirst.groupName == "Work" && !savedFirst.autoRefresh &&
                savedSecond.groupName == "Work" && !savedSecond.autoRefresh &&
                model.bulkEditSkippedNames.isEmpty() && model.selectedServerIdsForBulk.isEmpty()
        }
    }

    @Test
    fun aSecondBulkEditApplyIsRefusedWhileOneIsRunning() = withSavedSession { model, repository, _, id ->
        val gate = CompletableDeferred<Unit>()
        val fakeScope = CoroutineScope(Dispatchers.IO)
        onMain {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.add(id)
            model.applyBulkEditToSelected(
                BulkHostEdit(groupName = "Work"),
                updateTimeoutMs = 30_000,
                launchUpdate = { candidate, onResult, onSavedCommit ->
                    fakeScope.launch {
                        gate.await()
                        repository.updateServer(candidate)
                        onSavedCommit()
                        onResult(null)
                    }
                },
            )
        }
        awaitTrue { model.bulkEditRunning && model.bulkEditTotal == 1 }
        onMain {
            model.applyBulkEditToSelected(
                BulkHostEdit(groupName = "Other"),
                launchUpdate = { _, _, _ -> fakeScope.launch { } },
            )
        }
        assertTrue(
            "second Apply must be refused with a message: ${model.bulkEditRefusedMessage}",
            model.bulkEditRefusedMessage != null,
        )
        gate.complete(Unit)
        awaitTrue {
            val saved = repository.getServerById(id)
            saved != null && saved.groupName == "Work" && !model.bulkEditRunning &&
                model.selectedServerIdsForBulk.isEmpty()
        }
        assertTrue(model.bulkEditSkippedNames.isEmpty())
    }

    @Test
    fun bulkEditDoesNotRevertAHandEditMadeWhileItWasApplying() = withSavedSession(
        before = { repository ->
            repository.insertServer(ServerEntity(
                name = "Second fixture", host = "second.invalid", username = "fixture",
            ))
        },
    ) { model, repository, _, id ->
        awaitTrue { model.servers.value.size == 2 }
        val second = repository.getAllServers().single { it.name == "Second fixture" }.id
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val fakeScope = CoroutineScope(Dispatchers.IO)
        onMain {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.addAll(listOf(id, second))
            model.applyBulkEditToSelected(
                BulkHostEdit(groupName = "Work"),
                updateTimeoutMs = 30_000,
                launchUpdate = { candidate, onResult, onSavedCommit ->
                    fakeScope.launch {
                        if (candidate.id == id) {
                            entered.complete(Unit)
                            gate.await()
                        }
                        repository.updateServer(candidate)
                        onSavedCommit()
                        onResult(null)
                    }
                },
            )
        }
        withTimeout(5_000) { entered.await() }
        // A manual edit to the second host lands while the first is still applying. The bulk
        // edit re-reads each row before applying, so this edit's other fields survive.
        val manual = checkNotNull(repository.getServerById(second)).copy(notes = "hand edit", groupName = "Manual")
        repository.updateServer(manual)
        gate.complete(Unit)
        awaitTrue {
            val saved = repository.getServerById(second)
            saved != null && saved.groupName == "Work" && saved.notes == "hand edit"
        }
        assertTrue(model.bulkEditSkippedNames.isEmpty())
    }

    @Test
    fun aDismissedBulkTestCannotRestartWhileItsBlockedConnectIsStillAlive() = withSavedSession(
        before = { repository ->
            repository.insertServer(ServerEntity(
                name = "Second fixture", host = "second.invalid", username = "fixture",
            ))
        },
    ) { model, _, transport, id ->
        awaitTrue { model.servers.value.size == 2 }
        val second = model.servers.value.single { it.name == "Second fixture" }.id
        transport.blockTestConnections = true
        onMain {
            model.selectedServerIdsForBulk.addAll(listOf(id, second))
            model.testSelectedHosts()
        }
        // Await the latch-blocked signal (inside the IO block), not mere entry: only then is
        // the connect provably in flight on an IO thread, so dismissal cannot complete the
        // loop by cancelling a still-queued child (PR #205 CI flake, full-suite load).
        withTimeout(5_000) { transport.testConnectionLatchEntered.await() }
        try {
            // Dismissing cancels the loop and clears its results, but the blocked connect below
            // ignores cancellation and keeps the loop alive: starting again must be a no-op.
            onMain { model.dismissBulkTestResults() }
            assertTrue(model.bulkTestResults.isEmpty())
            onMain { model.testSelectedHosts() }
            delay(300)
            assertEquals("still one loop", 1, transport.testConnectionCalls)
            transport.blockTestConnections = false
            transport.testConnectionRelease.countDown()
            // Once the dismissed loop has unwound, a fresh test starts and finishes both hosts.
            var restarted = false
            awaitTrue {
                if (model.bulkTestResults.size == 2) {
                    true
                } else if (!restarted) {
                    onMain { model.testSelectedHosts() }
                    restarted = model.bulkTestRunning
                    model.bulkTestResults.size == 2
                } else {
                    false
                }
            }
            assertEquals(3, transport.testConnectionCalls)
        } finally {
            // Never leave the blocked loop holding the ViewModel's cleanup hostage.
            transport.testConnectionRelease.countDown()
        }
    }

    @Test
    fun resumingBeforeTheDisconnectKillLandsKeepsTheSessionAlive() =
        withSavedSession { model, repository, transport, id ->
            val original = ShellSession(id, "Saved fixture", IdleShell(), TerminalEmulator(80, 24)).apply {
                persistent = true
                tmuxName = NAME
                creds = SshCredentials("saved.invalid", 22, "fixture")
                isConnected = true
            }
            onMain { TerminalSessionManager.addSession(original) }
            transport.killGate = CompletableDeferred()
            transport.openShellSucceeds = true
            onMain { model.disconnectSession(original.id) }
            withTimeout(5_000) { transport.killStarted.await() }
            // Resume while the disconnect's remote kill is still gated in flight.
            onMain { model.resumePersistentSession(id, NAME) }
            awaitTrue {
                model.activeSessions.any {
                    it.id != original.id && it.persistent && it.tmuxName == NAME && !it.userClosed
                }
            }
            checkNotNull(transport.killGate).complete(Unit)
            delay(500)
            val resumed = model.activeSessions.singleOrNull { it.persistent && it.tmuxName == NAME }
            assertNotNull("resumed session is still there", resumed)
            assertTrue(checkNotNull(resumed).isConnected)
            assertTrue("the kill never landed", transport.kills.isEmpty())
            assertTrue(
                "recovery entry still present",
                repository.getPersistentSessions().any { it.tmuxName == NAME },
            )
            assertTrue(model.restorablePersistentSessions.any { it.tmuxName == NAME })
        }

    /** Seeds a second saved session on the fixture host and one on another host. */
    private suspend fun AppRepository.seedExtraAndOtherHost(extraName: String = "omniterm-extra-fixture") {
        val fixtureId = getAllServers().single { it.name == "Saved fixture" }.id
        upsertPersistentSession(PersistentSessionEntity(extraName, fixtureId, "Saved fixture"))
        val other = insertServer(ServerEntity(
            name = "Other fixture", host = "other.invalid", username = "fixture",
        )).toInt()
        upsertPersistentSession(PersistentSessionEntity(SECOND, other, "Other fixture"))
    }

    @Test
    fun resumingWhenTheWholeTmuxServerIsGoneForgetsEverySavedSessionForThatHost() = withSavedSession(
        before = { it.seedExtraAndOtherHost() },
    ) { model, repository, transport, id ->
        awaitTrue { model.restorablePersistentSessions.size == 3 }
        transport.absentName = NAME
        transport.listSessionsReply = ""
        onMain { model.resumePersistentSession(id, NAME) }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
        val error = withContext(main) { model.terminalConnectError.orEmpty() }
        assertTrue(error, error.contains("The tmux server on Saved fixture is gone, so its sessions were lost."))
        assertTrue(error, error.contains("2 saved sessions removed from recovery:"))
        assertTrue(error, error.contains(NAME))
        assertTrue(error, error.contains("omniterm-extra-fixture"))
        assertFalse("neighbour host's entry is neither listed nor touched: $error", error.contains(SECOND))
        assertTrue("all of this host's entries are gone", repository.getPersistentSessions().none { it.serverId == id })
        assertEquals(listOf(SECOND), repository.getPersistentSessions().map { it.tmuxName })
        assertTrue(withContext(main) { model.activeSessions.none { it.tmuxName == NAME } })
    }

    @Test
    fun resumingWhenAnotherSessionStillRunsForgetsOnlyTheMissingOne() = withSavedSession(
        before = { it.seedExtraAndOtherHost() },
    ) { model, repository, transport, id ->
        awaitTrue { model.restorablePersistentSessions.size == 3 }
        transport.absentName = NAME
        transport.listSessionsReply = "1700000000 0 1 omniterm-extra-fixture\n"
        onMain { model.resumePersistentSession(id, NAME) }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
        val error = withContext(main) { model.terminalConnectError.orEmpty() }
        assertTrue(error, error.contains("tmux confirmed that \"$NAME\" no longer exists"))
        assertTrue(error, error.contains("Its recovery entry was removed; no empty replacement was created."))
        assertFalse(error, error.contains("tmux server on"))
        val remaining = repository.getPersistentSessions().map { it.tmuxName }.toSet()
        assertEquals("only the missing entry is forgotten", setOf("omniterm-extra-fixture", SECOND), remaining)
    }

    /**
     * A keepalive-only server is ALIVE (the Dec 2026 pane-scope OOM shape: the user pane died,
     * server + keepalive did not) — so this is the single-forget path, never the batch.
     */
    @Test
    fun aKeepaliveOnlyServerIsAliveSoOnlyTheMissingSessionIsForgotten() = withSavedSession(
        before = { it.seedExtraAndOtherHost() },
    ) { model, repository, transport, id ->
        awaitTrue { model.restorablePersistentSessions.size == 3 }
        transport.absentName = NAME
        transport.listSessionsReply = "1700000000 0 1 ${RemoteCommands.TMUX_KEEPALIVE_SESSION}\n"
        onMain { model.resumePersistentSession(id, NAME) }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
        val error = withContext(main) { model.terminalConnectError.orEmpty() }
        assertTrue(error, error.contains("tmux confirmed that \"$NAME\" no longer exists"))
        assertFalse("keepalive-only must not read as server-gone: $error", error.contains("tmux server on"))
        val remaining = repository.getPersistentSessions().map { it.tmuxName }.toSet()
        assertEquals(setOf("omniterm-extra-fixture", SECOND), remaining)
    }

    @Test
    fun anUnverifiableSessionListOnResumeFallsBackToForgettingOnlyTheMissingEntry() = withSavedSession(
        before = { it.seedExtraAndOtherHost() },
    ) { model, repository, transport, id ->
        awaitTrue { model.restorablePersistentSessions.size == 3 }
        transport.absentName = NAME
        transport.listSessionsReply = "SSH Error: list boom"
        onMain { model.resumePersistentSession(id, NAME) }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
        val error = withContext(main) { model.terminalConnectError.orEmpty() }
        assertTrue(error, error.contains("tmux confirmed that \"$NAME\" no longer exists"))
        assertFalse(error, error.contains("tmux server on"))
        val remaining = repository.getPersistentSessions().map { it.tmuxName }.toSet()
        assertEquals("an ambiguous list must not batch-forget", setOf("omniterm-extra-fixture", SECOND), remaining)
    }

    @Test
    fun aMissingTmuxBinaryForgetsEverySavedSessionForThatHostWithItsOwnWording() = withSavedSession(
        before = { repository ->
            repository.seedExtraAndOtherHost()
            val fixtureId = repository.getAllServers().single { it.name == "Saved fixture" }.id
            listOf("omniterm-cap-1", "omniterm-cap-2", "omniterm-cap-3", "omniterm-cap-4")
                .forEach { repository.upsertPersistentSession(PersistentSessionEntity(it, fixtureId, "Saved fixture")) }
        },
    ) { model, repository, transport, id ->
        // NAME + extra + cap-1..4 on this host (6), SECOND on the neighbour host.
        awaitTrue { model.restorablePersistentSessions.size == 7 }
        transport.absentName = NAME
        transport.listSessionsReply = RemoteCommands.TMUX_MISSING_MARKER + "\n"
        onMain { model.resumePersistentSession(id, NAME) }
        waitWhileOnMain(main, 10_000) { model.isTerminalConnecting }
        val error = withContext(main) { model.terminalConnectError.orEmpty() }
        assertTrue(error, error.contains("tmux is no longer installed on Saved fixture"))
        assertTrue(error, error.contains("6 saved sessions removed from recovery:"))
        assertTrue("the listing is capped at five, with the rest counted: $error", error.contains("and 1 more"))
        val hostNames = listOf(NAME, "omniterm-extra-fixture", "omniterm-cap-1", "omniterm-cap-2", "omniterm-cap-3", "omniterm-cap-4")
        assertEquals("exactly five names are listed", 5, hostNames.count { error.contains(it) })
        assertTrue(repository.getPersistentSessions().none { it.serverId == id })
        assertEquals(listOf(SECOND), repository.getPersistentSessions().map { it.tmuxName })
    }

    @Test
    fun reconnectAdoptionWhenTheServerIsGoneForgetsEverySavedSessionForThatHost() = withSavedSession(
        before = { it.seedExtraAndOtherHost() },
    ) { model, repository, transport, id ->
        val shell = ShellSession(id, "Saved fixture", IdleShell(), TerminalEmulator(80, 24)).apply {
            persistent = true
            tmuxName = NAME
            creds = SshCredentials("saved.invalid", 22, "fixture")
            isConnected = false
        }
        onMain { TerminalSessionManager.addSession(shell) }
        transport.openShellSucceeds = true
        transport.absentName = NAME
        transport.listSessionsReply = ""
        onMain { model.retrySession(shell.id) }
        withTimeout(10_000) {
            while (repository.getPersistentSessions().any { it.serverId == id }) delay(20)
        }
        waitWhileOnMain(main, 10_000) { shell.disconnectError == null }
        val disconnectError = withContext(main) { shell.disconnectError.orEmpty() }
        assertTrue(disconnectError, disconnectError.contains("The tmux server on Saved fixture is gone"))
        assertTrue(disconnectError, disconnectError.contains("2 saved sessions removed from recovery:"))
        onMain { model.selectedServerId = id }
        val connectError = withContext(main) { model.terminalConnectError.orEmpty() }
        assertTrue(connectError, connectError.contains("The tmux server on Saved fixture is gone"))
        assertEquals(listOf(SECOND), repository.getPersistentSessions().map { it.tmuxName })
    }

    @Test
    fun aFailedFirstSplitPaneDoesNotAbandonTheSecond() = withSavedSession(
        before = { repository ->
            repository.insertServer(ServerEntity(
                name = "Pane one fixture", host = "pane1.invalid", username = "fixture",
            ))
            repository.insertServer(ServerEntity(
                name = "Pane two fixture", host = "pane2.invalid", username = "fixture",
            ))
        },
    ) { model, repository, transport, _ ->
        awaitTrue { model.servers.value.size == 3 }
        val pane1 = repository.getAllServers().single { it.name == "Pane one fixture" }.id
        val pane2 = repository.getAllServers().single { it.name == "Pane two fixture" }.id
        transport.openShellSucceeds = true
        transport.shellFailureHosts.add("pane1.invalid")
        onMain { model.openMultiSshForServers(listOf(pane1, pane2)) }
        awaitTrue { model.multiSshSession2?.serverId == pane2 && !model.isTerminalConnecting }
        assertNull("failed pane stays empty", model.multiSshSession1)
        assertEquals(pane2, model.multiSshSession2?.serverId)
        // The failed pane's own error is kept for its host.
        onMain { model.selectedServerId = pane1 }
        assertTrue(model.hasOwnConnectError(pane1))
        assertTrue(model.terminalConnectError?.contains("refused", ignoreCase = true) == true)
    }

    @Test
    fun editingATokensScopeKeepsTheTokenAndItsScript() = withSavedSession(
        before = { repository ->
            // The grant starts on the fixture host itself, so the edit below renames it on the
            // same hosts and applies at once; moving it to a host it does not have is a widening
            // and now waits for re-authentication (AutomationGrantScopeReauthRobolectricTest).
            // (A hard-coded "1" only meant this host while the fixture id happened to be 1.)
            val fixtureId = repository.getAllServers().single().id
            repository.insertAutomationGrant(
                AutomationGrantEntity(
                    scriptId = 9, serverIds = fixtureId.toString(), tokenHash = "hash", label = "Old name", createdAt = 5,
                ),
            )
        },
    ) { model, repository, _, id ->
        val grant = repository.getAutomationGrants().single()
        onMain { model.updateAutomationGrantScope(grant.id, listOf(id), " New name ") }
        awaitTrue {
            val saved = repository.automationGrantById(grant.id)
            saved != null && saved.label == "New name" && saved.serverIds == id.toString()
        }
        val saved = checkNotNull(repository.automationGrantById(grant.id))
        assertEquals("hash", saved.tokenHash)
        assertEquals(9, saved.scriptId)
        assertEquals(5L, saved.createdAt)
        assertEquals(null, saved.lastUsedAt)
    }

    @Test
    fun aManualImageCheckAlwaysChecksAfresh() = withSavedSession { model, _, _, id ->
        // Owner, 2026-12-12: after checking, the button stayed disabled with no say-so.
        // A manual tap is deliberate: it checks again despite a fresh report (the button
        // being busy while a check runs is the only throttle).
        val before = System.currentTimeMillis() - 1_000
        onMain {
            model.selectedServerId = id
            model.imageUpdateReports[id] = ImageUpdates.Report(before, emptyList(), null)
            model.checkImageUpdates()
        }
        awaitTrue { (model.imageUpdateReports[id]?.checkedAt ?: 0) > before }
        awaitTrue { id !in model.imageUpdatesChecking }
    }

    @Test
    fun renamingAHostRenamesItsSessionsInTheLists() = withSavedSession { model, repository, _, id ->
        val shell = ShellSession(id, "Saved fixture", IdleShell(), TerminalEmulator(80, 24))
        onMain { TerminalSessionManager.addSession(shell) }
        val server = checkNotNull(repository.getServerById(id))
        val saved = CompletableDeferred<String?>()
        onMain { model.updateServer(server.copy(name = "Renamed fixture")) { saved.complete(it) } }
        assertNull(withTimeout(5_000) { saved.await() })
        assertEquals("Renamed fixture", shell.serverName)
        assertEquals("Renamed fixture", repository.getPersistentSessions().single().serverName)
        assertEquals("Renamed fixture", model.restorablePersistentSessions.single().serverName)
        // The tmux session on the server keeps its name; other devices reattach by it.
        assertEquals(NAME, model.restorablePersistentSessions.single().tmuxName)
    }

    @Test
    fun aReconnectAfterAnEditUsesTheHostsCurrentAddress() = withSavedSession { model, repository, transport, id ->
        val shell = ShellSession(id, "Saved fixture", IdleShell(), TerminalEmulator(80, 24)).apply {
            creds = SshCredentials("saved.invalid", 22, "fixture")
            isConnected = false
        }
        onMain { TerminalSessionManager.addSession(shell) }
        val server = checkNotNull(repository.getServerById(id))
        val saved = CompletableDeferred<String?>()
        onMain { model.updateServer(server.copy(host = "moved.invalid")) { saved.complete(it) } }
        assertNull(withTimeout(5_000) { saved.await() })
        // The live channel's side requests stay with the machine it is connected to.
        assertEquals("saved.invalid", shell.creds?.host)
        try {
            onMain { model.retrySession(shell.id) }
            awaitTrue { transport.shellHosts.isNotEmpty() }
            assertEquals("moved.invalid", transport.shellHosts.first())
        } finally {
            shell.userClosed = true
            shell.reconnectJob?.cancel()
        }
    }

    /** Forgetting from IO leaves the saved-session list alone until Main is free again. */
    @Test
    fun forgettingFromIoLeavesTheStateAloneWhileMainIsHeld() = withSavedSession { model, repository, _, id ->
        val releaseMain = holdMain()
        try {
            val forget = CoroutineScope(Dispatchers.IO).async { model.forgetPersistentSession(id, NAME) }
            awaitTrue { repository.getPersistentSessions().isEmpty() }
            val changedWhileHeld = changedWithin(2_000) { model.restorablePersistentSessions.isEmpty() }
            releaseMain.countDown()
            forget.await()
            awaitTrue { model.restorablePersistentSessions.isEmpty() }
            assertFalse("The saved-session list was written while Main was held", changedWhileHeld)
        } finally {
            releaseMain.countDown()
        }
    }

    /** A tunnel that cannot start shows its failure on Main, not from the IO thread starting it. */
    @Test
    fun aFailedTunnelStartShowsItsMessageOnMain() = withSavedSession { model, _, _, _ ->
        val releaseMain = holdMain()
        try {
            model.connectTunnel(99999)
            val shownWhileHeld = changedWithin(2_000) { model.actionStreamTitle == "Tunnel start failed" }
            releaseMain.countDown()
            awaitTrue { model.actionStreamTitle == "Tunnel start failed" }
            assertFalse("The tunnel failure was shown while Main was held", shownWhileHeld)
        } finally {
            releaseMain.countDown()
        }
    }

    /** Image preview progress reaches the preview on Main, not on the downloading thread. */
    @Test
    fun imagePreviewProgressIsWrittenOnMain() = withSavedSession { model, _, _, _ ->
        val downloadEntered = CompletableDeferred<Unit>()
        val releaseProgress = CompletableDeferred<Unit>()
        val progressCalled = CompletableDeferred<Unit>()
        val releaseDownload = CompletableDeferred<Unit>()
        onMain {
            model.loadImagePreview("fixture.png", 100) { _, onProgress ->
                downloadEntered.complete(Unit)
                releaseProgress.await()
                onProgress(50, 100)
                progressCalled.complete(Unit)
                releaseDownload.await()
            }
        }
        downloadEntered.await()
        val releaseMain = holdMain()
        try {
            releaseProgress.complete(Unit)
            progressCalled.await()
            assertNull("Preview progress landed while Main was held", model.imagePreview?.progress)
            releaseMain.countDown()
            awaitTrue { model.imagePreview?.progress == 0.5f }
            releaseDownload.complete(Unit)
            awaitTrue {
                val preview = model.imagePreview
                preview != null && preview.progress == null && (preview.error != null || preview.bitmap != null)
            }
        } finally {
            releaseMain.countDown()
            releaseProgress.complete(Unit)
            releaseDownload.complete(Unit)
        }
    }

    private lateinit var main: ExecutorCoroutineDispatcher

    /** Occupies the test's Main thread until the returned latch opens. */
    private fun holdMain(): CountDownLatch {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        main.dispatch(EmptyCoroutineContext, java.lang.Runnable {
            entered.countDown()
            release.await(30, TimeUnit.SECONDS)
        })
        check(entered.await(10, TimeUnit.SECONDS)) { "The test's Main could not be held" }
        return release
    }

    /** Whether [changed] holds within [millis], checked on a short poll. */
    private suspend fun changedWithin(millis: Long, changed: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        while (System.nanoTime() < deadline) {
            if (changed()) return true
            delay(10)
        }
        return changed()
    }

    private suspend fun onMain(block: () -> Unit) = withContext(main) { block() }

    private suspend fun awaitTrue(condition: suspend () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    private fun withSavedSession(
        before: suspend (AppRepository) -> Unit = {},
        block: suspend (AppViewModel, AppRepository, RecordingTransport, Int) -> Unit,
    ) = runBlocking {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingTransport()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            // The database outlives a test, and an earlier test's host would make a rename look
            // like a duplicate of it.
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val id = repository.insertServer(ServerEntity(
                name = "Saved fixture", host = "saved.invalid", username = "fixture", persistentSession = true,
            )).toInt()
            repository.upsertPersistentSession(PersistentSessionEntity(NAME, id, "Saved fixture"))
            before(repository)
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            awaitTrue { model.servers.value.any { it.id == id } && model.restorablePersistentSessions.isNotEmpty() }
            block(model, repository, transport, id)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /** Answers like a server running tmux sessions, or like one that cannot be reached. */
    private class RecordingTransport : SshTransport {
        val kills = CopyOnWriteArrayList<String>()
        /** Hosts a shell was asked for, in order. */
        val shellHosts = CopyOnWriteArrayList<String>()
        @Volatile var reachable = true
        /** When set, has-session for this name answers "no" (the session is gone on the host). */
        @Volatile var absentName: String? = null
        /** What TMUX_LIST_SESSIONS answers; the server-gone tests drive every shape through it. */
        @Volatile var listSessionsReply = ""
        /** When set, a kill command waits on it (cancellably) before it lands. */
        @Volatile var killGate: CompletableDeferred<Unit>? = null
        val killStarted = CompletableDeferred<Unit>()
        /** When true, shells open as [HoldingShell]s instead of failing. */
        @Volatile var openShellSucceeds = false
        /** Hosts whose shell open fails as connection-refused. */
        val shellFailureHosts = CopyOnWriteArrayList<String>()
        /** When true, a connection test blocks ignoring cancellation until released. */
        @Volatile var blockTestConnections = false
        val testConnectionEntered = CompletableDeferred<Unit>()
        /** Completed from inside the IO block, just before blocking on [testConnectionRelease]. */
        val testConnectionLatchEntered = CompletableDeferred<Unit>()
        val testConnectionRelease = CountDownLatch(1)
        @Volatile var testConnectionCalls = 0
            private set

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (!reachable) return "SSH Error: connect timed out"
            if (command.contains("kill-session")) {
                killStarted.complete(Unit)
                killGate?.await()
                // The kill target is tmux's exact `='name'` form (U1-3); the fixture names
                // hold no quotes or spaces, so stripping the `=` and the shell quotes is exact.
                kills.add(command.substringAfter("-t ").substringBefore(' ').removePrefix("=").trim('\''))
                return ""
            }
            if (command == RemoteCommands.TMUX_LIST_SESSIONS) return listSessionsReply
            listOf(NAME, SECOND).firstOrNull { command == RemoteCommands.tmuxHasSessionCommand(it) }?.let { name ->
                return if (name in kills || name == absentName) "no" else "yes"
            }
            return ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? {
            testConnectionCalls++
            if (blockTestConnections) {
                testConnectionEntered.complete(Unit)
                withContext(Dispatchers.IO) {
                    // Signal only once actually running on the IO thread and about to block
                    // on the latch (PR #205 CI fix): signalling at entry proved only that the
                    // call began — under full-suite load the IO child could still be queued
                    // when dismissal cancelled it, completing instantly, ending the loop, and
                    // legitimately allowing a restart the test asserts must be refused.
                    testConnectionLatchEntered.complete(Unit)
                    testConnectionRelease.await()
                }
            }
            return if (creds.host == "second.invalid" || !reachable) "connect timed out" else null
        }

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession {
            shellHosts.add(creds.host)
            if (creds.host in shellFailureHosts) throw SshConnectException("Connection refused")
            if (openShellSucceeds) return HoldingShell()
            error("No shell is opened in these tests")
        }
    }

    /** A shell that stays open and silent until closed. */
    private class HoldingShell : TerminalSession {
        private val bytes = Channel<ByteArray>()
        override val output: Flow<ByteArray> = flow {
            for (chunk in bytes) emit(chunk)
        }
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow<Int?>(null)
        override val remoteExited = MutableStateFlow(false)
        override suspend fun write(bytes: ByteArray) = Unit
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() {
            closed.value = true
            bytes.close()
        }
    }

    private class IdleShell : TerminalSession {
        override val output = emptyFlow<ByteArray>()
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow<Int?>(null)
        override val remoteExited = MutableStateFlow(false)
        override suspend fun write(bytes: ByteArray) = Unit
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() { closed.value = true }
    }

    private companion object {
        const val NAME = "omniterm-saved-fixture"
        const val SECOND = "omniterm-second-fixture"
    }
}

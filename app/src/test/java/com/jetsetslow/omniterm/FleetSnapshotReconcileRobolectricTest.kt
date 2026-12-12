package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.shares.RemoteFsClient
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

/**
 * The push dialog's frozen target list, a host's disappearance between snapshot and
 * execution, and what a previous process left in the fleet run history: a run saved as
 * running when it starts, and ended as interrupted when the next process starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class FleetSnapshotReconcileRobolectricTest {

    @Test
    fun aHostDeletedAfterThePushListWasFrozenIsReportedNotDropped() {
        val a = MemoryHost("/home/a", listOf("/", "/home", "/home/a", "/home/a/conf"))
        val b = MemoryHost("/home/b", listOf("/", "/home", "/home/b", "/home/b/conf"))
        val hosts = mapOf("a" to a, "b" to b)
        withModel(fleetFiles = { srv -> hosts.getValue(srv.name) }) { model, main, repository ->
            val application = ApplicationProvider.getApplicationContext<Application>()
            val ids = listOf("a", "b").map { name ->
                repository.insertServer(ServerEntity(name = name, host = "$name.invalid", username = "u", status = "online")).toInt()
            }
            waitWhileOnMain(main, 10_000) { model.servers.value.size < 2 }

            val source = File(application.filesDir, "app.conf").apply { writeText(CONTENT) }
            withContext(main) { model.pickFleetPushFile(Uri.fromFile(source)) }
            waitWhileOnMain(main, 10_000) { model.fleetPushReading || model.fleetPushPick == null && model.fleetPushError == null }
            assertNotNull(model.fleetPushError, model.fleetPushPick)

            // The dialog opened on [a, b] and froze their names. b is deleted before the
            // confirmation runs: execution must say so on b's own card, not drop b silently.
            val frozenNames = mapOf(ids[0] to "a", ids[1] to "b")
            repository.deleteServerAndDependents(ids[1])
            withContext(main) {
                model.fleetPushDestination = "~/conf"
                model.runFleetPush(ids, frozenNames)
                model.clearFleetPushPick()
            }
            waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }

            val cards = withContext(main) { model.broadcastResults.associateBy { it.serverName } }
            assertEquals(BroadcastStatus.Success, cards.getValue("a").status)
            assertEquals(CONTENT, String(a.files.getValue("/home/a/conf/app.conf")))
            assertTrue("b is reported, not vanished: ${cards.keys}", "b" in cards)
            assertEquals(BroadcastStatus.NotRun, cards.getValue("b").status)
            assertTrue(cards.getValue("b").note.orEmpty(), cards.getValue("b").note.orEmpty().contains("removed"))
            assertTrue("b was never contacted", b.files.isEmpty())

            val summary = withTimeout(10_000) {
                repository.fleetRunsFlow.first { runs -> runs.any { it.run.pushedFile == "app.conf" && it.running == 0 } }
            }.single()
            val rows = repository.fleetRunHosts(summary.run.id).associateBy { it.serverName }
            assertEquals("Success", rows.getValue("a").status)
            assertEquals("NotRun", rows.getValue("b").status)
            assertTrue(rows.getValue("b").note.orEmpty(), rows.getValue("b").note.orEmpty().contains("removed"))
        }
    }

    @Test
    fun aRunIsInTheHistoryWhileItRunsAndFinishedWhenItEnds() {
        val held = HeldTransport()
        var serverId = 0
        withModel(
            transport = held,
            seed = { repository ->
                serverId = repository.insertServer(ServerEntity(name = "nas", host = "nas.invalid", username = "fixture", status = "online")).toInt()
            },
        ) { model, main, repository ->
            withContext(main) {
                model.updateBroadcastInTmux(false)
                model.runFleetBroadcast("uptime", listOf(serverId))
            }
            // Saved at its start, one host running, before the host has answered anything.
            val running = withTimeout(10_000) {
                repository.fleetRunsFlow.first { runs -> runs.any { it.running == 1 } }
            }
            assertEquals(1, running.single().hosts)
            assertTrue(withContext(main) { model.isBroadcastExecuting })

            held.gate.complete(Unit)
            waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }
            val done = withTimeout(10_000) {
                repository.fleetRunsFlow.first { runs -> runs.singleOrNull()?.succeeded == 1 && runs.single().running == 0 }
            }.single()
            val host = repository.fleetRunHosts(done.run.id).single()
            assertEquals("Success", host.status)
            assertEquals("up\n", host.output)
        }
    }

    @Test
    fun aStillRunningFleetRowFromAPreviousProcessIsInterruptedAtStart() {
        withModel(
            seed = { repository ->
                repository.recordFleetRun(
                    FleetRunEntity(
                        runKey = "dead-fleet", startedAt = 1_000, finishedAt = 1_000,
                        command = "uptime", source = FleetRunHistory.SOURCE_FLEET,
                    ),
                    listOf(
                        FleetRunHistory.host(901, "done-host", BroadcastStatus.Success.name, null, "ok\n", truncated = false),
                        FleetRunHistory.host(902, "running-host", BroadcastStatus.Running.name, null, "", truncated = false),
                    ),
                )
                repository.recordFleetRun(
                    FleetRunEntity(
                        runKey = "dead-live", startedAt = 1_000, finishedAt = 1_000,
                        command = "uptime", source = FleetRunHistory.SOURCE_AUTOMATION,
                    ),
                    listOf(FleetRunHistory.host(903, "live-host", BroadcastStatus.Running.name, null, "", truncated = false)),
                )
            },
        ) { _, _, repository ->
            // The ViewModel was created after seeding, as a new process creates it: its start
            // reconcile ends the fleet run's running host, report only.
            val fleetRun = withTimeout(10_000) {
                repository.fleetRunsFlow.first { runs -> runs.any { it.run.runKey == "dead-fleet" } }
            }.single { it.run.runKey == "dead-fleet" }
            withTimeout(10_000) {
                while (repository.fleetRunHosts(fleetRun.run.id).none { it.serverId == 902 && it.status == BroadcastStatus.Failure.name }) {
                    delay(20)
                }
            }
            val rows = repository.fleetRunHosts(fleetRun.run.id).associateBy { it.serverId }
            assertEquals("Success", rows.getValue(901).status)
            assertEquals(BroadcastStatus.Failure.name, rows.getValue(902).status)
            assertTrue(rows.getValue(902).note.orEmpty(), rows.getValue(902).note.orEmpty().contains("tmux"))

            // Another app's live-source run is not this reconcile's to end.
            val live = withTimeout(10_000) {
                repository.fleetRunsFlow.first { runs -> runs.any { it.run.runKey == "dead-live" } }
            }.single { it.run.runKey == "dead-live" }
            assertEquals(BroadcastStatus.Running.name, repository.fleetRunHosts(live.run.id).single().status)
        }
    }

    private fun withModel(
        transport: SshTransport = QuietHosts(),
        fleetFiles: (suspend (ServerEntity) -> RemoteFsClient)? = null,
        seed: suspend (AppRepository) -> Unit = {},
        block: suspend (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repository = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            seed(repository)
            val model = withContext(main) { AppViewModel(application, transport, fleetFiles) }
            store.put("test", model)
            block(model, main, repository)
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

    /** Holds every stream until released, then answers "up". */
    private class HeldTransport : SshTransport {
        val gate = CompletableDeferred<Unit>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            gate.await()
            onChunk("up\n")
            return "up\n"
        }

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }

    private companion object {
        const val CONTENT = "listen 8080\n"
    }
}

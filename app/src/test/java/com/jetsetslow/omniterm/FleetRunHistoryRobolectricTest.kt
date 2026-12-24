package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.FleetRunHostEntity
import com.jetsetslow.omniterm.data.FleetRunSummary
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.FleetTargetMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Fleet's run history: each Broadcast run is kept once it ends, with each host's result, so a run
 * can be looked at again after its cards are cleared or the app restarts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FleetRunHistoryRobolectricTest {

    @Test
    fun aFinishedRunIsKeptWithEachHostsResult() = withFleet { model, main, transport ->
        transport.replies[NAS] = "up 3 days\n"
        transport.replies[PI] = "SSH Error: command failed (2): nope\n"
        withContext(main) {
            model.updateBroadcastInTmux(false)
            model.runFleetBroadcast("uptime", listOf(nasId, piId))
        }
        val run = awaitRuns(1).single()
        assertEquals("uptime", run.run.command)
        assertEquals(FleetRunHistory.SOURCE_FLEET, run.run.source)
        assertNull("no saved script picked", run.run.scriptName)
        assertEquals(2, run.hosts)
        assertEquals(1, run.succeeded)
        assertTrue(run.run.finishedAt >= run.run.startedAt)

        val hosts = model.fleetRunResults(run.run.id).associateBy { it.serverName }
        assertEquals(BroadcastStatus.Success, hosts.getValue("nas").status)
        assertEquals("up 3 days\n", hosts.getValue("nas").output)
        assertEquals(BroadcastStatus.Failure, hosts.getValue("pi").status)
        assertEquals("Exited with status 2.", hosts.getValue("pi").note)

        // The cards go; the run stays.
        withContext(main) { model.clearBroadcastOutputs() }
        assertTrue(withContext(main) { model.broadcastResults.isEmpty() })
        assertEquals(1, repository.fleetRunsFlow.first().size)
    }

    @Test
    fun hostsThatEndedTheSameWayShareOneSectionOfTheReportLiveAndInTheHistory() = withFleet { model, main, transport ->
        transport.replies[NAS] = "nginx is running\n"
        transport.replies[PI] = "nginx is running\n"
        withContext(main) {
            model.updateBroadcastInTmux(false)
            model.runFleetBroadcast("systemctl is-active nginx", listOf(nasId, piId))
        }
        val run = awaitRuns(1).single()
        waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }
        val shared = "$ systemctl is-active nginx\n\n== nas, pi · complete\nnginx is running\n"
        assertEquals(shared, withContext(main) { model.broadcastReport() })
        assertEquals("the history's report reads the same", shared, model.fleetRunReport(run.run, model.fleetRunResults(run.run.id)))

        // One host differs: each has its own section again.
        transport.replies[PI] = "nginx is stopped\n"
        withContext(main) { model.runFleetBroadcast("systemctl is-active nginx", listOf(nasId, piId)) }
        awaitRuns(2)
        waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }
        val report = withContext(main) { model.broadcastReport() }
        assertTrue(report, report.contains("== nas · complete\nnginx is running\n\n== pi · complete\nnginx is stopped\n"))
    }

    /**
     * Owner, 2026-12-04: "in fleet mode when a command execution fails add an option to retry". A
     * retry is the run's next attempt on the hosts it runs again, in the same run in the history,
     * which keeps the first attempt's result too; it was a run of its own.
     */
    @Test
    fun aRetryIsTheNextAttemptInTheSameRunAndKeepsTheFirstResult() = withFleet { model, main, transport ->
        transport.replies[NAS] = "ok\n"
        transport.replies[PI] = "SSH Error: command failed (1): busy\n"
        withContext(main) {
            model.updateBroadcastInTmux(false)
            model.runFleetBroadcast("apt-get update", listOf(nasId, piId))
        }
        val first = awaitRuns(1).single()
        waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }
        transport.replies[PI] = "done\n"
        withContext(main) { model.retryFailedBroadcastHosts() }
        waitWhileOnMain(main, 10_000) {
            model.isBroadcastExecuting || model.broadcastResults.single { it.serverId == piId }.status != BroadcastStatus.Success
        }
        // Saved: once as a second run, now as the run's second attempt on pi. Persist-at-start
        // lands the attempt-2 row as Running before the retry executes, and the final save
        // launches after `isBroadcastExecuting` flips off — so await pi's last attempt reaching
        // its persisted Success, not merely a second row existing (attempt 2 Running read
        // [Failure, Running] under load).
        withTimeout(10_000) {
            while (repository.fleetRunHosts(first.run.id).filter { it.serverId == piId }.maxByOrNull { it.attempt }?.status != BroadcastStatus.Success.name) {
                kotlinx.coroutines.delay(20)
            }
        }
        val runs = repository.fleetRunsFlow.first()
        assertEquals("the retry is not a run of its own", listOf(first.run.runKey), runs.map { it.run.runKey })
        assertEquals(FleetRunHistory.SOURCE_FLEET, runs.single().run.source)
        val pi = repository.fleetRunHosts(first.run.id).filter { it.serverId == piId }
        assertEquals("the first attempt's failure stays, then the retry's result", listOf("Failure", "Success"), pi.map { it.status })
        assertEquals(listOf(1, 2), pi.map { it.attempt })
        assertEquals("the card says which attempt it is", 2, withContext(main) { model.broadcastResults.single { it.serverId == piId }.attempt })
        val report = model.fleetRunReport(runs.single().run, model.fleetRunResults(first.run.id))
        assertTrue(report, report.contains("== pi · failed · Exited with status 1.\n") && report.contains("== pi · Attempt 2 · complete\ndone\n"))
        assertEquals("the run counts each host once, by its last attempt", 2, runs.single().hosts)
        assertEquals(2, runs.single().succeeded)
        assertEquals("nas keeps its one result", 1, repository.fleetRunHosts(first.run.id).count { it.serverId == nasId })
    }

    /**
     * A retry runs as its run did (owner: "re-runs same command with same options"): not in tmux,
     * one host at a time stopping at a failure, though Broadcast's switches say otherwise by then.
     */
    @Test
    fun aRetryRunsTheWayItsRunRanWhateverTheSwitchesSayNow() = withFleet { model, main, transport ->
        transport.replies[NAS] = "SSH Error: command failed (1): busy\n"
        transport.replies[PI] = "ok\n"
        try {
            withContext(main) {
                model.updateBroadcastInTmux(false)
                model.updateBroadcastBatchSize(1)
                model.updateBroadcastStopOnFailure(true)
                model.updateBroadcastFailurePercent(0)
                model.runFleetBroadcast("apt-get update", listOf(nasId, piId))
            }
            waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }
            fun statuses() = listOf(nasId, piId).map { id -> model.broadcastResults.single { it.serverId == id }.status }
            assertEquals(listOf(BroadcastStatus.Failure, BroadcastStatus.NotRun), withContext(main) { statuses() })

            withContext(main) {
                model.updateBroadcastInTmux(true)
                model.updateBroadcastBatchSize(0)
                model.updateBroadcastStopOnFailure(false)
            }
            val before = transport.commands.size
            withContext(main) { model.retryFailedBroadcastHosts() }
            waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }
            val retried = transport.commands.drop(before)
            assertTrue("the retry ran in tmux: $retried", retried.none { it.contains("omniterm-bc-") })
            assertEquals(
                "one host at a time, stopping at nas's failure again: pi waits",
                listOf(BroadcastStatus.Failure, BroadcastStatus.NotRun),
                withContext(main) { statuses() },
            )
        } finally {
            withContext(main) {
                model.updateBroadcastBatchSize(0)
                model.updateBroadcastStopOnFailure(false)
                model.updateBroadcastInTmux(false)
            }
        }
    }

    /**
     * A run Tasker started, from the history (owner: "offered for Tasker/MCP-started runs in History
     * too"): its failed host is retried as the run's second attempt there, in the same run, which
     * comes onto the cards; the host that succeeded is not run again.
     */
    @Test
    fun aRunAnotherAppStartedRetriesItsFailedHostFromTheHistory() = withFleet { model, main, transport ->
        repository.recordFleetRun(
            FleetRunEntity(runKey = "tasker-run", startedAt = 1_000, finishedAt = 2_000, command = "uptime", source = FleetRunHistory.SOURCE_AUTOMATION),
            listOf(
                FleetRunHistory.host(nasId, "nas", BroadcastStatus.Success.name, null, "up\n", truncated = false),
                FleetRunHistory.host(piId, "pi", BroadcastStatus.Failure.name, "Exited with status 1.", "", truncated = false),
            ),
        )
        val run = awaitRuns(1).single().run
        transport.replies[PI] = "up 2 days\n"
        withContext(main) { model.retryFleetRunHosts(run, listOf(piId)) }
        withTimeout(10_000) {
            while (repository.fleetRunHosts(run.id).count { it.serverId == piId } < 2) kotlinx.coroutines.delay(20)
        }
        waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting }
        // The run's final save launches after `isBroadcastExecuting` flips off
        // (saveFleetRunHistory is async by design), so the persisted summary can still
        // read succeeded=1 (attempt 2 Running) at this instant under load: await the
        // persisted state itself, as the rows==2 wait above awaits persist-at-start.
        withTimeout(10_000) {
            while (repository.fleetRunsFlow.first().singleOrNull()?.succeeded != 2) kotlinx.coroutines.delay(20)
        }
        val runs = repository.fleetRunsFlow.first()
        assertEquals("Tasker's run, not a new one", listOf("tasker-run"), runs.map { it.run.runKey })
        assertEquals(FleetRunHistory.SOURCE_AUTOMATION, runs.single().run.source)
        assertEquals(2, runs.single().succeeded)
        assertEquals(
            listOf("Failure" to 1, "Success" to 2),
            repository.fleetRunHosts(run.id).filter { it.serverId == piId }.map { it.status to it.attempt },
        )
        assertEquals("nas, which succeeded, was not run again", 1, transport.commands.count { it == "uptime" })
        assertEquals(
            "the run is on the cards",
            listOf(Triple("nas", BroadcastStatus.Success, 1), Triple("pi", BroadcastStatus.Success, 2)),
            withContext(main) { model.broadcastResults.map { Triple(it.serverName, it.status, it.attempt) } },
        )
    }

    /** A run whose command took values nobody kept is not run again from the history with others. */
    @Test
    fun aRunWhoseValuesAreNotKeptIsNotRetriedFromTheHistory() = withFleet { model, main, transport ->
        repository.recordFleetRun(
            FleetRunEntity(runKey = "assistant-run", startedAt = 1_000, finishedAt = 2_000, command = "ping -c 1 {{target}}", source = FleetRunHistory.SOURCE_MCP),
            listOf(FleetRunHistory.host(piId, "pi", BroadcastStatus.Failure.name, "Exited with status 1.", "", truncated = false)),
        )
        val run = awaitRuns(1).single().run
        withContext(main) { model.retryFleetRunHosts(run, listOf(piId)) }
        kotlinx.coroutines.delay(500)
        assertTrue("nothing ran", transport.commands.isEmpty())
        assertEquals(1, repository.fleetRunHosts(run.id).size)
    }

    /**
     * The host's own run ends before the call that started it returns: nothing it waits for has to
     * wait. Its result showed on the card and never reached the history.
     */
    @Test
    fun aHostThatFinishesAtOnceUpdatesItsOwnRunToo() {
        InstantDatabase(ApplicationProvider.getApplicationContext()).use { finishLaterAndCheckTheHistory() }
    }

    @Test
    fun aHostThatFinishesLaterUpdatesItsOwnRun() = finishLaterAndCheckTheHistory()

    private fun finishLaterAndCheckTheHistory() = withFleet { model, main, transport ->
        transport.execReplies[NAS] = RemoteCommands.BROADCAST_NO_TMUX + "\n"
        withContext(main) {
            model.updateBroadcastInTmux(true)
            model.runFleetBroadcast("uptime", listOf(nasId))
        }
        val waiting = awaitRuns(1).single()
        assertEquals(BroadcastStatus.NeedsTmux, model.fleetRunResults(waiting.run.id).single().status)

        transport.replies[NAS] = "up\n"
        withContext(main) { model.runBroadcastHostWithoutTmux(nasId) }
        waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting || model.broadcastResults.single().status != BroadcastStatus.Success }
        withTimeout(10_000) {
            while (repository.fleetRunHosts(waiting.run.id).single().status != BroadcastStatus.Success.name) kotlinx.coroutines.delay(20)
        }
        val runs = repository.fleetRunsFlow.first()
        assertEquals("the same run, not a second one", 1, runs.size)
        assertEquals(waiting.run.startedAt, runs.single().run.startedAt)
        assertEquals("up\n", model.fleetRunResults(waiting.run.id).single().output)
    }

    @Test
    fun aRunKeepsTheEndOfALongOutputAndNotThePlaceholderValues() = withFleet { model, main, transport ->
        val long = "x".repeat(FleetRunHistory.OUTPUT_CHARS + 500) + "THE END\n"
        transport.replies[NAS] = long
        withContext(main) {
            model.updateBroadcastInTmux(false)
            model.runFleetBroadcast("echo {{token}}", listOf(nasId), mapOf("token" to "s3cret-value"))
        }
        val run = awaitRuns(1).single()
        assertEquals("the command as written", "echo {{token}}", run.run.command)
        assertFalse(run.run.command.contains("s3cret-value"))
        assertTrue("the transport was given the value", transport.commands.any { it.contains("s3cret-value") })
        val host = model.fleetRunResults(run.run.id).single()
        assertEquals(FleetRunHistory.OUTPUT_CHARS, host.output.length)
        assertTrue(host.output.endsWith("THE END\n"))
        assertTrue(host.truncated)
        assertTrue(model.fleetRunReport(run.run, listOf(host)).startsWith("$ echo {{token}}\n"))
    }

    @Test
    fun useAgainFillsBroadcastWithTheScriptAndHostsWithoutRunning() = withFleet { model, main, transport ->
        repository.insertScript(
            QuickScriptEntity(emoji = "UP", name = "Uptime check", command = "uptime -p", color = "cyan", category = "Fleet", availableForFleet = true),
        )
        val script = repository.getAllScripts().last { it.name == "Uptime check" }
        val scriptId = script.id
        transport.replies[NAS] = "up\n"
        transport.replies[PI] = "up\n"
        withContext(main) {
            model.updateBroadcastInTmux(false)
            model.broadcastPreset = script
            model.broadcastCommandText = script.command
            model.runFleetBroadcast(script.command, listOf(nasId, piId))
        }
        val run = awaitRuns(1).single()
        assertEquals("Uptime check", run.run.scriptName)
        repository.deleteServerAndDependents(piId)
        val ran = transport.commands.size

        withContext(main) {
            model.broadcastPreset = null
            model.broadcastCommandText = ""
            model.broadcastTargetMode = FleetTargetMode.Groups
            model.loadFleetRunIntoBroadcast(run.run, model.fleetRunResults(run.run.id).map { it.serverId })
        }
        waitWhileOnMain(main, 10_000) { model.broadcastCommandText.isEmpty() }
        withContext(main) {
            assertEquals("uptime -p", model.broadcastCommandText)
            assertEquals(scriptId, model.broadcastPreset?.id)
            assertEquals(FleetTargetMode.Servers, model.broadcastTargetMode)
            assertEquals("a deleted host is left out", listOf(nasId), model.broadcastTargetServerIds.toList())
            assertFalse(model.isBroadcastExecuting)
        }
        assertEquals("nothing ran", ran, transport.commands.size)
    }

    @Test
    fun theHistoryKeepsTheNewestRunsAndDeletesWholeRuns() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = AppRepository(AppDatabase.getDatabase(application))
        repository.clearFleetRuns()
        fun run(key: String, at: Long) = FleetRunEntity(runKey = key, startedAt = at, finishedAt = at + 1, command = "cmd-$key")
        fun host(id: Int) = FleetRunHostEntity(runId = 0, serverId = id, serverName = "h$id", status = BroadcastStatus.Success.name, output = "out")
        repository.recordFleetRun(run("a", 1), listOf(host(1), host(2)), keep = 2)
        repository.recordFleetRun(run("b", 2), listOf(host(1)), keep = 2)
        val oldest = repository.fleetRunsFlow.first().single { it.run.runKey == "a" }.run.id
        repository.recordFleetRun(run("c", 3), listOf(host(3)), keep = 2)
        val kept = repository.fleetRunsFlow.first()
        assertEquals(listOf("c", "b"), kept.map { it.run.runKey })
        assertTrue("the dropped run's hosts go with it", repository.fleetRunHosts(oldest).isEmpty())

        // Saving a run again updates it: its row, and the hosts given; the others keep theirs.
        repository.recordFleetRun(run("b", 99).copy(finishedAt = 500), listOf(host(2)), keep = 2)
        val b = repository.fleetRunsFlow.first().single { it.run.runKey == "b" }
        assertEquals("it keeps when it started", 2L, b.run.startedAt)
        assertEquals(500L, b.run.finishedAt)
        assertEquals(listOf(1, 2), repository.fleetRunHosts(b.run.id).map { it.serverId }.sorted())

        repository.deleteFleetRun(b.run.id)
        assertTrue(repository.fleetRunHosts(b.run.id).isEmpty())
        assertEquals(listOf("c"), repository.fleetRunsFlow.first().map { it.run.runKey })
        repository.clearFleetRuns()
        assertTrue(repository.fleetRunsFlow.first().isEmpty())
    }

    @Test
    fun clearingTheHistoryKeepsARunThatIsStillGoing() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = AppRepository(AppDatabase.getDatabase(application))
        repository.clearFleetRuns()
        fun run(key: String, at: Long) = FleetRunEntity(runKey = key, startedAt = at, finishedAt = at, command = "cmd-$key")
        fun host(status: String) = FleetRunHostEntity(runId = 0, serverId = 1, serverName = "h", status = status, output = "out")
        repository.recordFleetRun(run("done", 1), listOf(host(BroadcastStatus.Success.name)), keep = 10)
        repository.recordFleetRun(run("live", 2), listOf(host(BroadcastStatus.Running.name)), keep = 10)

        // A live run's next save would bring it back: clearing leaves it (and its hosts) alone.
        repository.clearFleetRuns()

        val kept = repository.fleetRunsFlow.first()
        assertEquals(listOf("live"), kept.map { it.run.runKey })
        assertEquals(listOf(BroadcastStatus.Running.name), repository.fleetRunHosts(kept.single().run.id).map { it.status })

        // Put the shared database back: Clear kept this run on purpose above.
        AppDatabase.getDatabase(application).fleetRunDao().apply {
            clearHostsExcept(emptyList())
            clearRunsExcept(emptyList())
        }
        Unit
    }

    private var nasId = 0
    private var piId = 0
    private lateinit var repository: AppRepository

    // A run is saved when it starts, still running: these tests mean finished runs, so wait
    // until none of the kept runs has a host still running.
    private suspend fun awaitRuns(count: Int): List<FleetRunSummary> = withTimeout(10_000) {
        repository.fleetRunsFlow.first { it.size >= count && it.none { run -> run.running > 0 } }
    }

    private fun withFleet(
        block: suspend (AppViewModel, CoroutineDispatcher, HostTransport) -> Unit,
    ) = runBlocking {
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        val executor = PhoneMainDispatcher()
        Dispatchers.setMain(executor)
        val store = ViewModelStore()
        val transport = HostTransport()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            repository = AppRepository(AppDatabase.getDatabase(application))
            // The history's Clear keeps live runs on purpose; these tests mean a clean history.
            AppDatabase.getDatabase(application).fleetRunDao().apply {
                clearHostsExcept(emptyList())
                clearRunsExcept(emptyList())
            }
            nasId = repository.insertServer(ServerEntity(name = "nas", host = NAS, username = "fixture", status = "online")).toInt()
            piId = repository.insertServer(ServerEntity(name = "pi", host = PI, username = "fixture", status = "online")).toInt()
            val model = withContext(executor) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(executor, 10_000) { model.servers.value.none { it.id == piId } }
            block(model, executor, transport)
        } finally {
            clearViewModelsAndAwaitTerminalJobs(store, executor)
            Dispatchers.resetMain()
            executor.close()
        }
    }

    /** Answers each host from its own reply, so hosts running at once cannot swap answers. */
    private class HostTransport : SshTransport {
        val replies = ConcurrentHashMap<String, String>()
        val execReplies = ConcurrentHashMap<String, String>()
        val commands = CopyOnWriteArrayList<String>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            // The OS probe, metrics and other background reads get nothing; only broadcast starts are scripted.
            if (!command.contains("omniterm-bc-") && !command.contains("broadcast-")) return ""
            commands.add(command)
            return execReplies[creds.host] ?: ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            commands.add(command)
            val reply = replies[creds.host] ?: return ""
            if (!reply.startsWith("SSH Error")) onChunk(reply)
            return reply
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
        const val NAS = "nas.invalid"
        const val PI = "pi.invalid"
    }
}

package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.FleetRunHostEntity
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AlertsToolView
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.FleetScreen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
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
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Owner, 2026-12-04: "in fleet mode when a command execution fails add an option to retry
 * (individually as well as retry all failed)". A failed host's card has its own Retry and the run
 * has "Retry all failed"; each retry is the run's next attempt on those hosts. The history's retry
 * is in FleetRunHistoryRobolectricTest: its dialog's lifecycle needs the real main thread.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// A phone's height, so the cards below Broadcast's controls are on screen to tap.
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@OptIn(ExperimentalCoroutinesApi::class)
class FleetRetryRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aFailedHostsCardRetriesThatHostAndTheRunRetriesAllFailed() = withFleetScreen { model, main ->
        replies[NAS] = "SSH Error: command failed (1): busy\n"
        replies[PI] = "SSH Error: command failed (2): nope\n"
        runBlocking { withContext(main) { model.runFleetBroadcast(COMMAND, listOf(nasId, piId)) } }
        awaitTag("fleet.output.$nasId.retry", model, main)
        awaitText("Retry all failed (2)", model, main)

        // nas alone: its own card's Retry, after the confirmation.
        replies[NAS] = "ok\n"
        compose.onNodeWithTag("fleet.output.$nasId.retry").performScrollTo().performClick()
        compose.onNodeWithTag("confirm.ok").performClick()
        awaitText("Attempt 2", model, main)
        await("nas's success", model, main) { status(model, main, nasId) == BroadcastStatus.Success }
        assertEquals("pi was not run again", BroadcastStatus.Failure, status(model, main, piId))
        awaitText("Retry all failed (1)", model, main)

        // Every host still failed: the run's "Retry all failed".
        replies[PI] = "ok\n"
        compose.onNodeWithTag("fleet.broadcast.retry").performClick()
        compose.onNodeWithTag("confirm.ok").performClick()
        compose.waitUntil(10_000) {
            readOnMain(main) { !model.isBroadcastExecuting } && status(model, main, piId) == BroadcastStatus.Success
        }
        compose.waitForIdle()
        check(compose.onAllNodesWithTag("fleet.broadcast.retry").fetchSemanticsNodes().isEmpty()) { "nothing is left to retry" }

        val runs = runBlocking { repository.fleetRunsFlow.first { runs -> runs.size == 1 && runs.single().succeeded == 2 } }
        val hosts = runBlocking { repository.fleetRunHosts(runs.single().run.id) }
        assertEquals("one run: each host's failure, then its retry", 4, hosts.size)
    }

    /** Owner, 2026-12-29: a failed host's Retry waited for the run's other hosts to finish. */
    @Test
    fun aFailedHostIsRetriedWhileAnotherStillRuns() = withFleetScreen { model, main ->
        replies[NAS] = "SSH Error: command failed (1): busy\n"
        replies[PI] = "ok\n"
        val pi = hold(PI)
        runBlocking { withContext(main) { model.runFleetBroadcast(COMMAND, listOf(nasId, piId)) } }
        awaitTag("fleet.output.$nasId.retry", model, main)
        awaitText("Retry all failed (1)", model, main)
        assertEquals("pi still runs", BroadcastStatus.Running, status(model, main, piId))

        replies[NAS] = "ok\n"
        compose.onNodeWithTag("fleet.output.$nasId.retry").performScrollTo().performClick()
        compose.onNodeWithTag("confirm.ok").performClick()
        awaitText("Attempt 2", model, main)
        await("nas's success", model, main) { status(model, main, nasId) == BroadcastStatus.Success }
        assertEquals("pi goes on as it was", BroadcastStatus.Running, status(model, main, piId))
        assertEquals("the run is not over", true, readOnMain(main) { model.isBroadcastExecuting })

        pi.complete(Unit)
        await("the run's end", model, main) { readOnMain(main) { !model.isBroadcastExecuting } }
        assertEquals("pi ran once", 1, ran.count { it == PI })
        assertEquals(
            "the history keeps nas's failure beside its retry",
            setOf(Triple(nasId, "Failure", 1), Triple(nasId, "Success", 2), Triple(piId, "Success", 1)),
            savedAttempts(),
        )
    }

    @Test
    fun stopEndsARetryAndTheHostsStillRunningAndASecondTapRetriesOnce() = withFleetScreen { model, main ->
        replies[NAS] = "SSH Error: command failed (1): busy\n"
        replies[PI] = "ok\n"
        hold(PI)
        runBlocking { withContext(main) { model.runFleetBroadcast(COMMAND, listOf(nasId, piId)) } }
        await("nas's failure", model, main) { status(model, main, nasId) == BroadcastStatus.Failure }
        hold(NAS)
        runBlocking { withContext(main) { repeat(2) { model.retryFailedBroadcastHosts(listOf(nasId)) } } }
        await("nas's retry", model, main) { ran.count { it == NAS } == 2 }

        runBlocking { withContext(main) { model.stopFleetBroadcast() } }
        await("the run's end", model, main) { readOnMain(main) { !model.isBroadcastExecuting } }
        assertEquals("nas ran for the run and for one retry", 2, ran.count { it == NAS })
        assertEquals(
            setOf(Triple(nasId, "Failure", 1), Triple(nasId, "Failure", 2), Triple(piId, "Failure", 1)),
            savedAttempts(),
        )
        awaitText("Retry all failed (2)", model, main)
    }

    /**
     * The run opened from the history says the same as its cards: the failed host need not wait.
     * 320 dp wide: a run with two results has a search field in its dialog, and on a wider screen such a dialog
     * never idles in Robolectric (robolectric/robolectric#8460).
     */
    @Test
    @Config(qualifiers = "w320dp-h891dp")
    fun aFailedHostIsRetriedFromTheHistoryWhileAnotherStillRuns() = withFleetScreen { model, main ->
        replies[NAS] = "SSH Error: command failed (1): busy\n"
        replies[PI] = "ok\n"
        val pi = hold(PI)
        runBlocking { withContext(main) { model.runFleetBroadcast(COMMAND, listOf(nasId, piId)) } }
        await("nas's failure", model, main) { status(model, main, nasId) == BroadcastStatus.Failure }
        val run = runBlocking { withTimeout(10_000) { repository.fleetRunsFlow.first { it.isNotEmpty() }.single().run } }
        runBlocking { withContext(main) { model.openFleetRunHistory() } }
        awaitTag("fleet.history.run.${run.id}", model, main)
        compose.onNodeWithTag("fleet.history.run.${run.id}").performClick()
        val retry = "fleet.history.output.$nasId.retry"
        awaitTag(retry, model, main)

        replies[NAS] = "ok\n"
        compose.onNodeWithTag(retry).performScrollTo().performClick()
        awaitTag("confirm.ok", model, main)
        compose.onNodeWithTag("confirm.ok").performClick()
        await("nas's success", model, main) { status(model, main, nasId) == BroadcastStatus.Success }
        assertEquals("pi goes on as it was", BroadcastStatus.Running, status(model, main, piId))
        await("the retry saved beside pi still running", model, main) {
            runBlocking { repository.fleetRunHosts(run.id) }.mapTo(HashSet()) { Triple(it.serverId, it.status, it.attempt) } ==
                setOf(Triple(nasId, "Failure", 1), Triple(nasId, "Success", 2), Triple(piId, "Running", 1))
        }
        pi.complete(Unit)
        await("the run's end", model, main) { readOnMain(main) { !model.isBroadcastExecuting } }
        assertEquals("pi ran once", 1, ran.count { it == PI })
        // Waits for the run's last save too: a run cut off before it stays in the history as running, into the next test.
        assertEquals(
            "both hosts' ends are saved",
            setOf(Triple(nasId, "Failure", 1), Triple(nasId, "Success", 2), Triple(piId, "Success", 1)),
            savedAttempts(),
        )
    }

    /**
     * A runbook's run opened over the alerts retries there, after the same confirmation, and stays open.
     * 320 dp wide for the search field its dialog shows once there are two attempts, as above.
     */
    @Test
    @Config(qualifiers = "w320dp-h891dp")
    fun aRunbooksRunIsRetriedOverTheAlerts() = withFleetScreen(screen = { AlertsToolView(it) }) { model, main ->
        replies[NAS] = "ok\n"
        try {
            runBlocking {
                repository.recordFleetRun(
                    FleetRunEntity(runKey = RUNBOOK_RUN, startedAt = 1_000, finishedAt = 2_000, command = COMMAND, source = FleetRunHistory.SOURCE_RUNBOOK),
                    listOf(FleetRunHostEntity(runId = 0, serverId = nasId, serverName = "nas", status = BroadcastStatus.Failure.name)),
                )
                repository.insertAlert(
                    ActiveAlertEntity(
                        ruleId = 0, serverId = nasId, metricName = HostChecks.FAILED_SERVICES, currentValue = 1f, thresholdValue = 0f,
                        severity = "WARNING", triggeredTime = 1_000, runbookRunKey = RUNBOOK_RUN,
                    ),
                )
            }
            awaitTag("alert.runbook.ran", model, main)
            compose.onNodeWithTag("alert.runbook.ran").performScrollTo().performClick()
            // One failed host is one card, so the retry is that card's own.
            val retry = "fleet.history.output.$nasId.retry"
            awaitTag(retry, model, main)
            assertEquals("nothing runs before the confirmation", emptyList<String>(), ran.toList())
            compose.onNodeWithTag(retry).performScrollTo().performClick()
            awaitTag("confirm.ok", model, main)
            compose.onNodeWithTag("confirm.ok").performClick()
            await("the retry's success", model, main) { status(model, main, nasId) == BroadcastStatus.Success }
            assertEquals(
                setOf(Triple(nasId, BroadcastStatus.Failure.name, 1), Triple(nasId, BroadcastStatus.Success.name, 2)),
                savedAttempts(),
            )
            assertEquals(listOf(NAS), ran.toList())
            awaitTag("fleet.history.details", model, main)
        } finally {
            runBlocking { repository.getActiveAlerts().filter { it.serverId == nasId }.forEach { repository.deleteAlert(it.id) } }
        }
    }

    /** Every host's attempts in the one saved run, once none is saved as running. */
    private fun savedAttempts(): Set<Triple<Int, String, Int>> = runBlocking {
        withTimeout(10_000) {
            var rows = emptyList<FleetRunHostEntity>()
            while (rows.isEmpty() || rows.any { it.status == BroadcastStatus.Running.name }) {
                delay(20)
                rows = repository.fleetRunHosts(repository.fleetRunsFlow.first().single().run.id)
            }
            rows.mapTo(HashSet()) { Triple(it.serverId, it.status, it.attempt) }
        }
    }

    /** Makes [host]'s next commands wait until the returned gate opens. */
    private fun hold(host: String) = CompletableDeferred<Unit>().also { held[host] = it }

    private val held = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    /** Each host the run's command went to, in order. */
    private val ran = CopyOnWriteArrayList<String>()
    private var nasId = 0
    private var piId = 0
    private lateinit var repository: AppRepository
    private val replies = ConcurrentHashMap<String, String>()

    private fun status(model: AppViewModel, main: CoroutineDispatcher, id: Int): BroadcastStatus? =
        readOnMain(main) { model.broadcastResults.firstOrNull { it.serverId == id }?.status }

    private fun withFleetScreen(
        screen: @Composable (AppViewModel) -> Unit = { FleetScreen(it) },
        block: (AppViewModel, CoroutineDispatcher) -> Unit,
    ) {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        repository = AppRepository(AppDatabase.getDatabase(application))
        try {
            val model = runBlocking {
                repository.clearFleetRuns()
                nasId = repository.insertServer(ServerEntity(name = "nas", host = NAS, username = "fixture", status = "online")).toInt()
                piId = repository.insertServer(ServerEntity(name = "pi", host = PI, username = "fixture", status = "online")).toInt()
                // Before the model reads its settings: a plain run, every host at once.
                repository.insertSetting("broadcast_in_tmux", "false")
                repository.insertSetting("broadcast_batch_size", "0")
                repository.insertSetting("broadcast_stop_on_failure", "false")
                val model = withContext(main) { AppViewModel(application, Hosts()) }
                store.put("test", model)
                waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == piId } }
                withContext(main) { model.fleetTabIndex = 1 }
                model
            }
            compose.setContent {
                MyApplicationTheme {
                    OnAnyThreadLifecycle { screen(model) }
                }
            }
            block(model, main)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    repository.clearFleetRuns()
                    listOf(nasId, piId).forEach { id -> repository.getServerById(id)?.let { repository.deleteServer(it) } }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    private fun awaitTag(tag: String, model: AppViewModel, main: CoroutineDispatcher) =
        await("tag $tag", model, main) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitText(text: String, model: AppViewModel, main: CoroutineDispatcher) =
        await("\"$text\"", model, main) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun await(what: String, model: AppViewModel, main: CoroutineDispatcher, shown: () -> Boolean) {
        try {
            compose.waitUntil(10_000, shown)
        } catch (e: ComposeTimeoutException) {
            val run = runBlocking { withContext(main) { "running: ${model.isBroadcastExecuting}, cards: ${model.broadcastResults.map { it.serverName to it.status }}" } }
            throw AssertionError("$what did not show within 10 s; the run: $run", e)
        }
    }

    /** Answers the run's command from each host's own reply; nothing else gets an answer. */
    private inner class Hosts : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            if (command != COMMAND) return ""
            ran.add(creds.host)
            held[creds.host]?.await()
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
        const val COMMAND = "uptime"
        const val RUNBOOK_RUN = "runbook-run"
        const val NAS = "nas.invalid"
        const val PI = "pi.invalid"
    }
}

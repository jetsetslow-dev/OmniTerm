package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.FleetScreen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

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
            runBlocking { withContext(main) { !model.isBroadcastExecuting } } && status(model, main, piId) == BroadcastStatus.Success
        }
        compose.waitForIdle()
        check(compose.onAllNodesWithTag("fleet.broadcast.retry").fetchSemanticsNodes().isEmpty()) { "nothing is left to retry" }

        val runs = runBlocking { repository.fleetRunsFlow.first { runs -> runs.size == 1 && runs.single().succeeded == 2 } }
        val hosts = runBlocking { repository.fleetRunHosts(runs.single().run.id) }
        assertEquals("one run: each host's failure, then its retry", 4, hosts.size)
    }

    private var nasId = 0
    private var piId = 0
    private lateinit var repository: AppRepository
    private val replies = ConcurrentHashMap<String, String>()

    private fun status(model: AppViewModel, main: CoroutineDispatcher, id: Int): BroadcastStatus? =
        runBlocking { withContext(main) { model.broadcastResults.firstOrNull { it.serverId == id }?.status } }

    private fun withFleetScreen(block: (AppViewModel, CoroutineDispatcher) -> Unit) {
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
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { FleetScreen(model) }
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
        const val NAS = "nas.invalid"
        const val PI = "pi.invalid"
    }
}

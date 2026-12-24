package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.FleetScheduleTiming
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BroadcastStatus
import com.jetsetslow.omniterm.ui.FleetBroadcastView
import com.jetsetslow.omniterm.ui.FleetDashboardView
import com.jetsetslow.omniterm.ui.FleetRunHistoryDialog
import com.jetsetslow.omniterm.ui.FleetSchedulesView
import com.jetsetslow.omniterm.ui.FleetTargetMode
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Fleet's crowded rows after the button audit: each state keeps its frequent actions visible and
 * the rest are reached through the row's own menu, with destructive ones still asking first.
 * Covers BT-25 to BT-31.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// No phone-size qualifier: on a screen wider than 320 dp, a dialog with a full-width text field never
// idles in Robolectric (robolectric/robolectric#8460).
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class FleetActionMenusRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    // ---- BT-25: the broadcast view ----

    @Test
    fun theBroadcastHeaderKeepsRunHistoryAndRunOptionsAndGroupsTheRestInItsMenu() = withModel { model, _ ->
        val host = addHost()
        show { FleetBroadcastView(model, listOf(host), allHosts = listOf(host)) }
        compose.onNodeWithTag("fleet.broadcast.run").assertExists()
        compose.onNodeWithTag("fleet.history").assertExists()
        compose.onNodeWithTag("broadcast.targets.servers").assertExists()
        compose.onNodeWithTag("fleet.broadcast.tmux").assertExists()
        compose.onNodeWithTag("fleet.broadcast.sudo").assertExists()

        val menu = listOf(
            "fleet.broadcast.presets", "fleet.broadcast.save_command", "broadcast.targets.saved",
            "fleet.broadcast.push", "fleet.broadcast.clear_outputs",
        )
        menu.forEach { assertNotShown(it) }
        compose.onNodeWithTag("fleet.broadcast.more").performClick()
        menu.forEach { compose.onNodeWithTag(it).assertExists() }
    }

    @Test
    fun clearBesideThePicksEmptiesThemAndClearingOutputsStillAsks() = withModel { model, main ->
        val host = addHost()
        onMain(main) {
            model.broadcastTargetMode = FleetTargetMode.Servers
            model.broadcastTargetServerIds.add(host.id)
        }
        show { FleetBroadcastView(model, listOf(host), allHosts = listOf(host)) }
        compose.onNodeWithTag("fleet.targets.clear").performClick()
        compose.waitForIdle()
        assertNotShown("fleet.targets.clear")
        assertTrue(runOnMain(main) { model.broadcastTargets.isEmpty })

        runBlocking { withContext(main) { model.runFleetBroadcast("uptime", listOf(host.id)) } }
        runBlocking { waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting } }
        compose.onNodeWithTag("fleet.broadcast.more").performClick()
        compose.onNodeWithTag("fleet.broadcast.clear_outputs").performClick()
        compose.onNodeWithText(activityString(R.string.clear_broadcast_output)).assertExists()
        compose.onNodeWithText(activityString(R.string.cancel)).performClick()
        compose.waitForIdle()
        assertTrue(runOnMain(main) { model.broadcastResults.isNotEmpty() })
    }

    // ---- BT-26: saved target sets ----

    @Test
    fun aSavedTargetSetDeletesOnlyFromItsMenuAfterConfirmation() = withModel { model, main ->
        val host = addHost()
        onMain(main) {
            model.broadcastTargetMode = FleetTargetMode.Servers
            model.broadcastTargetServerIds.add(host.id)
            model.saveFleetTargetSet(SET_NAME)
        }
        val set = runBlocking {
            repository.fleetTargetSetsFlow.first { sets -> sets.any { it.name == SET_NAME } }.single { it.name == SET_NAME }
        }
        show { FleetBroadcastView(model, listOf(host), allHosts = listOf(host)) }
        compose.onNodeWithTag("fleet.broadcast.more").performClick()
        compose.onNodeWithTag("broadcast.targets.saved").performClick()
        awaitTag("saved_targets.${set.id}")
        assertNotShown("saved_targets.${set.id}.delete")

        compose.onNodeWithTag("saved_targets.${set.id}.more").performClick()
        compose.onNodeWithTag("saved_targets.${set.id}.delete").performClick()
        compose.onNodeWithTag("confirm.cancel").performClick()
        compose.waitForIdle()
        assertTrue("cancelling keeps the set", runBlocking { repository.fleetTargetSetsFlow.first().any { it.id == set.id } })

        compose.onNodeWithTag("saved_targets.${set.id}.more").performClick()
        compose.onNodeWithTag("saved_targets.${set.id}.delete").performClick()
        compose.onNodeWithTag("confirm.ok").performClick()
        await("the deleted set is gone") { repository.fleetTargetSetsFlow.first().none { it.id == set.id } }
    }

    // ---- BT-27 and BT-28: the history and a run's details ----

    @Test
    fun theHistoryKeepsCloseAndClearsFromItsMenuOnlyAfterTheConfirmation() = withModel { model, _ ->
        seedRun(command = "uptime", status = BroadcastStatus.Success, server = addHost())
        show { FleetRunHistoryDialog(model, emptyList(), onDismiss = {}, onRetry = { _, _ -> }) }
        compose.onNodeWithText(activityString(R.string.close)).assertExists()
        assertNotShown("fleet.history.clear")
        awaitTag("fleet.history.more")
        compose.onNodeWithTag("fleet.history.more").performClick()
        compose.onNodeWithTag("fleet.history.clear").performClick()
        compose.onNodeWithTag("fleet.history.clear.confirm").assertExists()
        compose.onNodeWithTag("fleet.history.clear.confirm").performClick()
        await("the history is cleared") { repository.fleetRunsFlow.first().isEmpty() }
    }

    // ---- BT-29: the dashboard host card ----

    @Test
    fun theDashboardHostCardKeepsUptimeAndPutsDiskAndProcessesInItsMenu() = withModel { model, _ ->
        val host = addHost()
        show { FleetDashboardView(model, listOf(host), allHosts = listOf(host)) }
        compose.onNodeWithTag("fleet.host.${host.id}.uptime").assertExists()
        assertNotShown("fleet.host.${host.id}.df")
        assertNotShown("fleet.host.${host.id}.ps")
        compose.onNodeWithTag("fleet.host.${host.id}.more").performClick()
        compose.onNodeWithTag("fleet.host.${host.id}.df").assertExists()
        compose.onNodeWithTag("fleet.host.${host.id}.ps").assertExists()
    }

    /** A second quick check superseded the first, so every check waits while one runs. */
    @Test
    fun quickChecksWaitWhileOneRuns() {
        val hosts = BlockingHosts()
        withModel(hosts) { model, main ->
            val host = addHost()
            show { FleetDashboardView(model, listOf(host), allHosts = listOf(host)) }
            compose.onNodeWithTag("fleet.host.${host.id}.uptime").assertIsEnabled()

            runBlocking { withContext(main) { model.runQuickCheck(host, RemoteCommands.QuickCheck.Uptime) } }
            assertTrue("the check started", hosts.started.await(10, TimeUnit.SECONDS))
            compose.waitForIdle()
            compose.onNodeWithTag("fleet.host.${host.id}.uptime").assertIsNotEnabled()
            compose.onNodeWithTag("fleet.host.${host.id}.more").performClick()
            compose.onNodeWithTag("fleet.host.${host.id}.df").assertIsNotEnabled()
            compose.onNodeWithTag("fleet.host.${host.id}.ps").assertIsNotEnabled()

            hosts.release.complete(Unit)
            compose.waitUntil(10_000) { runBlocking { withContext(main) { !model.actionStreamRunning } } }
            compose.waitForIdle()
            compose.onNodeWithTag("fleet.host.${host.id}.uptime").assertIsEnabled()
        }
    }

    /** A Share with nowhere to share says why beside its output, not only in a toast that goes. */
    @Test
    fun aFailedShareSaysWhyInTheOutputsHeader() = withModel { model, main ->
        val host = addHost()
        runBlocking { withContext(main) { model.runFleetBroadcast("uptime", listOf(host.id)) } }
        runBlocking { waitWhileOnMain(main, 10_000) { model.isBroadcastExecuting } }
        show { FleetBroadcastView(model, listOf(host), allHosts = listOf(host)) }
        awaitTag("fleet.broadcast.share")

        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true)
        compose.onNodeWithTag("fleet.broadcast.share").performClick()
        awaitTag("fleet.broadcast.share.error")
    }

    /** Retry on a run whose hosts were deleted closes nothing and says why: it used to close the history and do nothing. */
    @Test
    fun retryWithNoHostLeftSaysWhyInsteadOfClosingTheHistory() = withModel { model, main ->
        val nas = addHost()
        val pi = addHost("pi", "pi.invalid")
        val run = runBlocking {
            repository.recordFleetRun(
                FleetRunEntity(runKey = "gone-run", startedAt = 1_000, finishedAt = 2_000, command = "uptime", source = FleetRunHistory.SOURCE_FLEET),
                listOf(
                    FleetRunHistory.host(nas.id, nas.name, BroadcastStatus.Failure.name, "Exited with status 1.", "", truncated = false),
                    FleetRunHistory.host(pi.id, pi.name, BroadcastStatus.Failure.name, "Exited with status 1.", "", truncated = false),
                ),
            )
            repository.fleetRunsFlow.first().single().run
        }
        runBlocking { listOf(nas.id, pi.id).forEach { repository.deleteServerAndDependents(it) } }
        onMain(main) { model.openFleetHistoryRun(run.id) }
        show { FleetRunHistoryDialog(model, emptyList(), onDismiss = {}, onRetry = { _, _ -> }) }
        awaitTag("fleet.history.retry.gone")
        assertNotShown("fleet.history.retry")
        onMain(main) { model.openFleetHistoryRun(null) }
        compose.waitForIdle()
    }

    // ---- BT-30 and BT-31: schedules ----

    @Test
    fun aScheduleCardKeepsItsSwitchAndRunNowAndDeletesFromItsMenuAfterConfirmation() = withModel { model, _ ->
        val script = addScript()
        val id = addSchedule(script.id)
        show { FleetSchedulesView(model, allHosts = emptyList()) }
        awaitTag("fleet.schedule.$id")
        compose.onNodeWithTag("fleet.schedule.$id.toggle").assertExists()
        awaitEnabled("fleet.schedule.$id.run")
        assertNotShown("fleet.schedule.$id.edit")
        assertNotShown("fleet.schedule.$id.delete")

        compose.onNodeWithTag("fleet.schedule.$id.more").performClick()
        compose.onNodeWithTag("fleet.schedule.$id.edit").assertExists()
        compose.onNodeWithTag("fleet.schedule.$id.delete").performClick()
        compose.onNodeWithTag("fleet.schedule.delete.confirm").assertExists()
        compose.onNodeWithTag("fleet.schedule.delete.confirm").performClick()
        await("the schedule is deleted") { repository.fleetSchedules().none { it.id == id } }
    }

    @Test
    fun runNowIsDisabledWhenTheSchedulesScriptIsGone() = withModel { model, _ ->
        val id = addSchedule(scriptId = 999_999)
        show { FleetSchedulesView(model, allHosts = emptyList()) }
        awaitTag("fleet.schedule.$id")
        compose.onNodeWithTag("fleet.schedule.$id.run").assertIsNotEnabled()
    }

    /** Run now's outcome shows at once, while the run is busy: it used to appear only after it ended. */
    @Test
    fun runNowSaysStartedWhileTheRunIsBusy() = withModel { model, _ ->
        val script = addScript()
        val id = addSchedule(script.id)
        show { FleetSchedulesView(model, allHosts = emptyList()) }
        awaitEnabled("fleet.schedule.$id.run")
        compose.onNodeWithTag("fleet.schedule.$id.run").performClick()
        awaitTag("fleet.schedule.$id.running")
        compose.onNodeWithTag("fleet.schedule.$id.notice").assertExists()
    }

    @Test
    fun aNewScheduleOpensWithItsTargetPickerShown() = withModel { model, main ->
        val host = addHost()
        onMain(main) {
            model.openFleetScheduleEditor(
                FleetScheduleEntity(name = "", scriptId = 0, mode = FleetTargetMode.Servers.name),
            )
        }
        show { FleetSchedulesView(model, allHosts = listOf(host)) }
        awaitTag("fleet.schedule.targets")
        compose.onNodeWithTag("broadcast.targets.servers").assertExists()
    }

    @Test
    fun theScheduleEditorSummarisesItsTargetsAndOpensThePickerFromThere() = withModel { model, main ->
        val host = addHost()
        val id = addSchedule(addScript().id, listOf(host.id))
        val saved = runBlocking { repository.fleetSchedules().single { it.id == id } }
        onMain(main) { model.openFleetScheduleEditor(saved) }
        show { FleetSchedulesView(model, allHosts = listOf(host)) }
        awaitTag("fleet.schedule.targets")
        assertNotShown("broadcast.targets.servers")
        compose.onNodeWithTag("fleet.schedule.targets").performClick()
        compose.onNodeWithTag("broadcast.targets.servers").assertExists()
        compose.onNodeWithTag("fleet.schedule.save").assertExists()
        compose.onNodeWithText(activityString(R.string.cancel)).assertExists()
    }

    // ---- fixtures and helpers ----

    private lateinit var repository: AppRepository

    private fun withModel(transport: SshTransport = QuietHosts(), block: (AppViewModel, CoroutineDispatcher) -> Unit) {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val database = AppDatabase.getDatabase(application)
        repository = AppRepository(database)
        try {
            val model = runBlocking {
                withContext(Dispatchers.IO) { database.clearAllTables() }
                repository.insertSetting("broadcast_in_tmux", "false")
                repository.insertSetting("broadcast_batch_size", "0")
                repository.insertSetting("broadcast_stop_on_failure", "false")
                val created = withContext(main) { AppViewModel(application, transport) }
                store.put("test", created)
                created
            }
            block(model, main)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { database.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
            }
        }
    }

    private fun addHost(name: String = "nas", host: String = "nas.invalid"): ServerEntity = runBlocking {
        // Not read back: the model's launch reset marks every saved host offline, and it can run
        // between the insert and the read.
        val server = ServerEntity(name = name, host = host, username = "fixture", status = "online")
        server.copy(id = repository.insertServer(server).toInt())
    }

    private fun addScript(command: String = "uptime"): QuickScriptEntity = runBlocking {
        repository.insertScript(
            QuickScriptEntity(emoji = "", name = "menu fixture", command = command, color = "cyan", availableForFleet = true),
        )
        repository.getAllScripts().single { it.name == "menu fixture" }
    }

    private fun addSchedule(scriptId: Int, hosts: List<Int> = listOf(1)): Int = runBlocking {
        repository.saveFleetSchedule(
            FleetScheduleEntity(
                name = "Nightly", scriptId = scriptId, mode = FleetTargetMode.Servers.name,
                serverIds = hosts.joinToString(",", "[", "]"), repeat = FleetScheduleTiming.EVERY, everyMinutes = 60, notify = RunNotify.ALWAYS,
            ),
        )
    }

    /** A finished run of [command] on [server], as the history saved it. */
    private fun seedRun(command: String, status: BroadcastStatus, server: ServerEntity): FleetRunEntity = runBlocking {
        repository.recordFleetRun(
            FleetRunEntity(
                runKey = "menu-run", startedAt = 1_000, finishedAt = 2_000, command = command,
                source = FleetRunHistory.SOURCE_FLEET,
            ),
            listOf(
                FleetRunHistory.host(
                    server.id, server.name, status.name,
                    if (status == BroadcastStatus.Failure) "Exited with status 1." else null,
                    "out\n", truncated = false,
                ),
            ),
        )
        repository.fleetRunsFlow.first().single().run
    }


    private fun onMain(main: CoroutineDispatcher, block: suspend () -> Unit) {
        runBlocking { withContext(main) { block() } }
    }

    private fun <T> runOnMain(main: CoroutineDispatcher, block: () -> T): T = runBlocking { withContext(main) { block() } }

    private fun activityString(id: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(id)

    private fun await(what: String, condition: suspend () -> Boolean) {
        runBlocking {
            withTimeout(10_000) {
                while (!condition()) delay(50)
            }
        }
    }

    private fun assertNotShown(tag: String) {
        compose.waitForIdle()
        check(compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) { "$tag is showing" }
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** For a button that waits for a second list: the schedules can be on screen before the scripts are read. */
    private fun awaitEnabled(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Answers nothing: these tests only read Fleet's screens, they run nothing on a host. */
    private class QuietHosts : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String = ""
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession = IdleShell()
    }

    /** Holds its stream open from [started] until [release], so a running check can be looked at. */
    private class BlockingHosts : SshTransport {
        val started = CountDownLatch(1)
        val release = CompletableDeferred<Unit>()
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String {
            started.countDown()
            release.await()
            return ""
        }
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession = IdleShell()
    }

    private companion object {
        const val SET_NAME = "menu fixture set"
    }
}

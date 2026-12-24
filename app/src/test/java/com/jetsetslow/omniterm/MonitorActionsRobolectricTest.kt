package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.CronMonitorTab
import com.jetsetslow.omniterm.ui.CronPresetChips
import com.jetsetslow.omniterm.ui.LogsTab
import com.jetsetslow.omniterm.ui.MonitorTab
import com.jetsetslow.omniterm.ui.ProcessesTab
import com.jetsetslow.omniterm.ui.ServicesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Monitor rows the button audit found overloaded (BT-43, BT-45, BT-46): each keeps its frequent
 * actions in the row and the rest in the shared menu, which is opened here as a user would.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class MonitorActionsRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val store = ViewModelStore()
    private val transport = QuietHosts()
    private lateinit var repository: AppRepository
    private lateinit var model: AppViewModel
    private lateinit var server: ServerEntity
    private var serverId: Int? = null

    @Before
    fun setUp() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        Dispatchers.setMain(main)
        val application = ApplicationProvider.getApplicationContext<Application>()
        repository = AppRepository(AppDatabase.getDatabase(application))
        runBlocking {
            val id = repository.insertServer(ServerEntity(name = "Monitor fixture", host = "fixture.invalid", username = "fixture")).toInt()
            serverId = id
            model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            withContext(main) { model.selectedServerId = id }
            server = withContext(main) { model.servers.value.single { it.id == id } }
        }
    }

    @After
    fun tearDown() {
        if (!::model.isInitialized) {
            main.close()
            return
        }
        runBlocking {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                serverId?.let { id -> repository.getServerById(id)?.let { repository.deleteServer(it) } }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    @Test
    fun serviceRowKeepsRestartAndStopOrStartAndMovesTheRestIntoTheMenu() {
        transport.execHook = { command -> if (command == RemoteCommands.SERVICES) SERVICE_TABLE else null }
        setContent { ServicesTab(model, server) }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText("monitor-web.service").fetchSemanticsNodes().isNotEmpty()
        }

        // Running and enabled: Restart and Stop are on the row; Disable moved into the menu.
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.stop", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithText("Disable").assertDoesNotExist()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.restart", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("Restart monitor-web.service?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.stop", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("Stop monitor-web.service?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()

        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.menu", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.disable", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.enable", useUnmergedTree = true).assertDoesNotExist()
        // A destructive menu action still asks first.
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.disable", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("Disable monitor-web.service?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()

        // Stopped and disabled: Start is on the row; Restart, which still asks, and Enable are in the menu.
        composeTestRule.onNodeWithTag("monitor.service.monitor-api.service.start", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithTag("monitor.service.monitor-api.service.restart", useUnmergedTree = true).assertDoesNotExist()
        composeTestRule.onNodeWithTag("monitor.service.monitor-api.service.menu", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithTag("monitor.service.monitor-api.service.enable", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithTag("monitor.service.monitor-api.service.disable", useUnmergedTree = true).assertDoesNotExist()
        composeTestRule.onNodeWithTag("monitor.service.monitor-api.service.restart", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("Restart monitor-api.service?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
    }

    @Test
    fun aServiceCommandInFlightDisablesItsActions() {
        transport.execHook = { command -> if (command == RemoteCommands.SERVICES) SERVICE_TABLE else null }
        val gate = CompletableDeferred<Unit>()
        transport.streamGate = gate
        setContent { ServicesTab(model, server) }
        runBlocking { waitWhileOnMain(main, 10_000) { model.services.isEmpty() } }

        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.stop", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("Stop monitor-web.service?").assertExists()
        composeTestRule.onNodeWithTag("confirm.ok").performClick()
        // The sudo check is confirmed by the dialog the app hosts elsewhere; this content has none.
        runBlocking {
            waitWhileOnMain(main, 5_000) { model.pendingSudoAction == null }
            withContext(main) { model.confirmPendingSudoAction() }
            waitWhileOnMain(main, 5_000) { !model.actionStreamRunning }
        }

        // While the command streams, the row offers nothing that would cancel and restart it.
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.stop", useUnmergedTree = true).assertIsNotEnabled()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.restart", useUnmergedTree = true).assertIsNotEnabled()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.menu", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.disable", useUnmergedTree = true).assertIsNotEnabled()

        gate.complete(Unit)
        runBlocking { waitWhileOnMain(main, 5_000) { model.actionStreamRunning } }
    }

    @Test
    fun aServiceOpensTheLogsTabForItsUnit() {
        transport.execHook = { command -> if (command == RemoteCommands.SERVICES) SERVICE_TABLE else null }
        setContent {
            if (model.activeMonitorTab == MonitorTab.Logs.ordinal) LogsTab(model) else ServicesTab(model, server)
        }
        runBlocking { waitWhileOnMain(main, 10_000) { model.services.isEmpty() } }

        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.menu", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithTag("monitor.service.monitor-web.service.logs", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("Logs for monitor-web.service").assertExists()

        // The Logs tab asks journalctl for that unit only, with no whole-host fallback.
        runBlocking {
            waitWhileOnMain(main, 10_000) { transport.commands.none { it.contains("journalctl -u") } }
        }
        val command = transport.commands.first { it.contains("journalctl -u") }
        assertTrue(command, command.contains("monitor-web.service"))
        assertFalse(command, command.contains("logread"))
        assertTrue(command, command.contains("---NOJOURNAL---"))
    }

    @Test
    fun anUnreadableCrontabShowsItsErrorInsteadOfNoEntries() {
        transport.execHook = { command ->
            if (command == RemoteCommands.CRON_READ_COMMAND) "crontab: permission denied\n${RemoteCommands.CRON_EXIT_MARKER}1\n" else null
        }
        setContent { CronMonitorTab(model, server) }
        runBlocking { waitWhileOnMain(main, 10_000) { !model.cronStatus.contains("permission denied") } }
        // A crontab that could not be read is not an empty one.
        composeTestRule.onNodeWithText("No crontab entries for", substring = true).assertDoesNotExist()
    }

    @Test
    fun aCrontabReadThatThrowsSaysWhyAndStaysReadOnly() {
        transport.execFailure = { command -> if (command == RemoteCommands.CRON_READ_COMMAND) IllegalStateException("socket closed") else null }
        setContent { CronMonitorTab(model, server) }
        runBlocking { waitWhileOnMain(main, 10_000) { !model.cronStatus.contains("socket closed") } }
        composeTestRule.onNodeWithText("socket closed", substring = true).assertExists()
        composeTestRule.onNodeWithText("Add").assertIsNotEnabled()
    }

    /** At 320 dp and text 2.0 the host name beside Reload/Add wrapped one letter per line. */
    @Test
    @Config(qualifiers = "w320dp-h800dp")
    fun theCronHeaderKeepsTheHostNameWholeAtText2() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            setContent { CronMonitorTab(model, server) }
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("Monitor fixture", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            val layouts = composeTestRule.onNodeWithText("Monitor fixture", useUnmergedTree = true).fetchSemanticsNode().textLayouts()
            assertTrue("the host name was not laid out", layouts.isNotEmpty())
            val bad = layouts.filter { it.splitsAWord() || it.isCut() }
            assertTrue(
                "the host name is cut or split beside Reload/Add: lines=${layouts.map { it.lineCount }} size=${layouts.map { it.size }}",
                bad.isEmpty(),
            )
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun aCronLineKeepsEditAndPutsDeleteInTheMenu() {
        transport.execHook = { command ->
            if (command == RemoteCommands.CRON_READ_COMMAND) "0 2 * * * /usr/bin/backup\n${RemoteCommands.CRON_EXIT_MARKER}0\n" else null
        }
        setContent { CronMonitorTab(model, server) }
        runBlocking { waitWhileOnMain(main, 10_000) { model.cronText.isEmpty() } }

        // Edit stays on the row; Delete is not a second icon beside it any more.
        composeTestRule.onNodeWithContentDescription("Edit cron entry").assertExists()
        composeTestRule.onNodeWithContentDescription("Delete cron entry").assertDoesNotExist()

        composeTestRule.onNodeWithTag("monitor.cron.0.menu", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithTag("monitor.cron.0.delete", useUnmergedTree = true).performClick()
        // It still asks before deleting.
        composeTestRule.onNodeWithText("Delete cron entry?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
    }

    @Test
    fun theCronEditorOffersFourPresetChipsAndShowsCustomAsTheState() {
        setContent {
            var preset by remember { mutableStateOf("custom") }
            CronPresetChips(preset) { preset = it }
        }

        for (label in listOf("Hourly", "Daily", "Weekly", "Monthly")) composeTestRule.onNodeWithText(label).assertExists()
        // "Custom" is what is in use, not a fifth choice to press.
        composeTestRule.onNodeWithText("Custom").assertHasNoClickAction()

        composeTestRule.onNodeWithText("Daily").performClick()
        composeTestRule.onNodeWithText("Daily").assertIsSelected()
        composeTestRule.onNodeWithText("Custom").assertDoesNotExist()
    }

    @Test
    fun anExpandedProcessKeepsOneEndButtonAndPutsForceKillInTheMenu() {
        transport.execHook = { command -> if (command == RemoteCommands.PROCESSES) PROCESSES_WITH_DISK_USE else null }
        setContent { ProcessesTab(model, server) }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText("rsync").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("rsync").performClick()

        composeTestRule.onNodeWithText("End process").assertExists()
        composeTestRule.onNodeWithText("Force kill").assertDoesNotExist()
        composeTestRule.onNodeWithText("End process").performClick()
        composeTestRule.onNodeWithText("Send SIGTERM?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()

        composeTestRule.onNodeWithTag("monitor.process.101.menu", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithTag("monitor.process.101.force", useUnmergedTree = true).performClick()
        composeTestRule.onNodeWithText("Force kill (SIGKILL)?").assertExists()
        composeTestRule.onNodeWithTag("confirm.cancel").performClick()
    }

    @Test
    fun aFailedProcessReadSaysSoAndRetryRecovers() {
        transport.execHook = { command -> if (command == RemoteCommands.PROCESSES) "SSH Error: connect timed out" else null }
        setContent { ProcessesTab(model, server) }
        runBlocking { waitWhileOnMain(main, 10_000) { model.processesError == null } }
        // The SSH error is shown, not the old "the list came back empty" guess.
        composeTestRule.onNodeWithText("Could not load processes").assertExists()
        composeTestRule.onNodeWithText("The process list came back empty", substring = true).assertDoesNotExist()

        // A read that throws is the same failed state, not the previous screen left as it was.
        transport.execHook = null
        transport.execFailure = { command -> if (command == RemoteCommands.PROCESSES) IllegalStateException("socket closed") else null }
        main.heldDuring { composeTestRule.onNodeWithText("Retry").performClick() }
        runBlocking { waitWhileOnMain(main, 10_000) { model.processesError != "socket closed" } }
        composeTestRule.onNodeWithText("socket closed", substring = true).assertExists()

        transport.execFailure = null
        transport.execHook = { command ->
            if (command == RemoteCommands.PROCESSES) "PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND\n101 root 12.0 1.5 2048 01:00 S rsync" else null
        }
        main.heldDuring { composeTestRule.onNodeWithText("Retry").performClick() }
        runBlocking { waitWhileOnMain(main, 10_000) { model.processes.isEmpty() } }
        composeTestRule.onNodeWithText("rsync").assertExists()
        composeTestRule.onNodeWithText("Could not load processes").assertDoesNotExist()
    }

    @Test
    fun anIdleProcessLeavesOutTheCoresPartAndBusyBoxShowsNoCpuReading() {
        transport.execHook = { command ->
            if (command == RemoteCommands.PROCESSES) """
                PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
                101 root 0.0 1.5 2048 01:00 S idle
                102 root 00:00:05 busybox-ps
                ${RemoteCommands.PROCESS_CORES_MARKER}
                4
            """.trimIndent() else null
        }
        setContent { ProcessesTab(model, server) }
        runBlocking { waitWhileOnMain(main, 10_000) { model.processes.isEmpty() } }

        // Zero cores' worth rounds to none: the label is "CPU", not "CPU · 0 core".
        composeTestRule.onAllNodesWithText("CPU · 0 core").assertCountEquals(0)

        // Each card's text in composition order: the CPU figure sits right before its label.
        fun textBeforeCpuLabel(name: String): String {
            val texts = composeTestRule.onNode(hasText(name, substring = true))
                .fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
            return texts[texts.indexOf("CPU") - 1]
        }
        // The idle process still shows its real 0%; BusyBox's missing CPU reading is a dash.
        assertEquals("0%", textBeforeCpuLabel("idle"))
        assertEquals("—", textBeforeCpuLabel("busybox-ps"))
    }

    @Test
    fun aLiveRefreshDoesNotCancelTheSlowLogRead() {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        transport.execGate = { command ->
            if (command.contains("journalctl")) {
                started.complete(Unit)
                gate
            } else null
        }
        transport.execHook = { command ->
            if (command.contains("journalctl")) "Jan 1 00:00:00 host sshd[1]: a slow line" else null
        }
        runBlocking {
            withContext(main) { model.loadLogs("ALL") }
            withTimeout(5_000) { started.await() }
            // The live loop asks again before the first read has answered; it must not cancel it.
            withContext(main) { model.loadLogs("ALL") }
            gate.complete(Unit)
            waitWhileOnMain(main, 5_000) { model.logs.isEmpty() }
        }
        assertEquals(1, transport.commands.count { it.contains("journalctl") })
    }

    @Test
    fun anEmptyJournalSaysSoInsteadOfABlankPane() {
        runBlocking { withContext(main) { model.isLogsLive = false } }
        setContent { LogsTab(model) }
        // An empty answer has landed, so this is the empty state, not the first-load one.
        // (Compose's own wait: the screen's effect needs the main looper, which runBlocking would hold.)
        composeTestRule.waitUntil(10_000) {
            transport.commands.any { it.contains("journalctl") } && !model.logsLoading
        }
        composeTestRule.onNodeWithText("The host returned no log entries.").assertExists()
    }

    @Test
    fun aSlowLogReadOfOneHostDoesNotHoldUpTheNextHost() {
        val firstRead = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        transport.execGate = { command ->
            if (command.contains("journalctl") && reads.incrementAndGet() == 1) firstRead else null
        }
        transport.execHook = { command ->
            if (command.contains("journalctl")) "Jan 1 00:00:00 second sshd[1]: from the second host" else null
        }
        val otherId = runBlocking {
            repository.insertServer(ServerEntity(name = "Second fixture", host = "second.invalid", username = "fixture")).toInt()
        }
        try {
            runBlocking {
                waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == otherId } }
                withContext(main) { model.loadLogs("ALL") }
                waitWhileOnMain(main, 5_000) { reads.get() == 0 }
                // Live off asks once per view, so a skipped read here would leave the pane empty for good.
                withContext(main) {
                    model.selectedServerId = otherId
                    assertFalse("the second host has not answered yet", model.logsAnswered)
                    model.loadLogs("ALL")
                }
                waitWhileOnMain(main, 5_000) { model.logs.isEmpty() }
                assertTrue(withContext(main) { model.logsAnswered })
            }
            assertEquals(2, reads.get())
        } finally {
            firstRead.complete(Unit)
            runBlocking { repository.getServerById(otherId)?.let { repository.deleteServer(it) } }
        }
    }

    @Test
    fun theLogsFilterShowsAllAsChosenUntilALevelIs() {
        setContent { LogsTab(model) }
        fun chip(level: String) = composeTestRule.onNodeWithTag("monitor.logs.filter.$level", useUnmergedTree = true)

        for (label in listOf("All", "Info", "Warn", "Error")) composeTestRule.onNodeWithText(label).assertExists()
        chip("ALL").assertIsSelected()
        chip("INFO").performClick()
        chip("INFO").assertIsSelected()
        chip("ALL").assertIsNotSelected()
        chip("ALL").performClick()
        chip("ALL").assertIsSelected()
        chip("INFO").assertIsNotSelected()
    }

    /** Shows [content] and lets its first load start, in the order a device has (see [heldDuring]). */
    private fun setContent(content: @Composable () -> Unit) = main.heldDuring {
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

    private companion object {
        val SERVICE_TABLE = listOf(
            RemoteCommands.SERVICE_TABLE_MARKER,
            "monitor-web.service\trunning\tenabled\tWeb front end",
            "monitor-api.service\tstopped\tdisabled\tAPI",
        ).joinToString("\n")

        val PROCESSES_WITH_DISK_USE = """
            PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
            101 root 12.0 1.5 2048 01:00 S rsync
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 1000000000
            /proc/101/io:read_bytes: 1000
            /proc/101/io:write_bytes: 500
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 2000000000
            /proc/101/io:read_bytes: 2000
            /proc/101/io:write_bytes: 500
        """.trimIndent()
    }
}

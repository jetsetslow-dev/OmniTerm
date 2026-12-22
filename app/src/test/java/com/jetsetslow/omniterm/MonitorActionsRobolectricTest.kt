package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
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
import com.jetsetslow.omniterm.ui.LogsTab
import com.jetsetslow.omniterm.ui.ProcessesTab
import com.jetsetslow.omniterm.ui.ServicesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

    private fun setContent(content: @Composable () -> Unit) {
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
            }
        }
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

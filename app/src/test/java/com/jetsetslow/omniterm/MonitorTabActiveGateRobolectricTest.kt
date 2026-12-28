package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ProcessesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A Monitor neighbour page composed by a passing swipe must not fire its SSH
 * load (OC-U5-ui-4): only the settled page loads.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MonitorTabActiveGateRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun anUnsettledPageDoesNotLoad() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        var repository: AppRepository? = null
        var serverId: Int? = null
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repo = AppRepository(AppDatabase.getDatabase(application))
            repository = repo
            val transport = CountingTransport()
            val (model, server) = runBlocking {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
                val id = repo.insertServer(ServerEntity(name = "fixture", host = "fixture.invalid", username = "fixture")).toInt()
                serverId = id
                val viewModel = withContext(main) { AppViewModel(application, transport) }
                store.put("test", viewModel)
                waitWhileOnMain(main, 10_000) { viewModel.servers.value.none { it.id == id } }
                withContext(main) { viewModel.selectedServerId = id }
                viewModel to withContext(main) { viewModel.servers.value.single { it.id == id } }
            }
            val before = transport.processLoads.get()
            composeTestRule.setContent {
                MyApplicationTheme {
                    ProcessesTab(model, server, active = false)
                }
            }
            composeTestRule.waitForIdle()
            assertEquals("the unsettled page issued a process load", before, transport.processLoads.get())
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    repository?.let { repo -> serverId?.let { repo.getServerById(it)?.let { row -> repo.deleteServer(row) } } }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)

    private class CountingTransport : SshTransport {
        val processLoads = AtomicInteger(0)

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            if (
                command == RemoteCommands.PROCESSES ||
                command == RemoteCommands.PROCESSES_BSD ||
                command == RemoteCommands.PROCESSES_WINDOWS
            ) {
                processLoads.incrementAndGet()
            }
            return "PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND\n101 root 1.0 1.0 2048 01:00 S proc00\n"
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
        ): TerminalSession = IdleShell()
    }
}

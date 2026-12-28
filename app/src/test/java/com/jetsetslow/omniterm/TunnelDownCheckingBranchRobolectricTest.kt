package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ServersMainView
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The host card's tunnel-down notice in its "checking" state opens the tunnels
 * popup like every other branch (U5-4): no screen jump away from Servers.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TunnelDownCheckingBranchRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun checkingBranchOpensThePopupNotTheScreen() {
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
            val (model, id) = runBlocking {
                TerminalSessionManager.clearAll()
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
                val inserted = repo.insertServer(
                    ServerEntity(name = "Down fixture", host = "down.invalid", username = "fixture"),
                ).toInt()
                serverId = inserted
                val viewModel = withContext(main) { AppViewModel(application, SilentTransport()) }
                store.put("test", viewModel)
                waitWhileOnMain(main, 10_000) { viewModel.servers.value.none { it.id == inserted } }
                withContext(main) {
                    viewModel.probedServerIds.remove(inserted)
                    viewModel.tunnelDownReasons[inserted] = "Tunnel \"Home\" could not start."
                }
                viewModel to inserted
            }

            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        ServersMainView(model)
                    }
                }
            }
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithTag("server.tunnelDown.$id", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("Open VPN tunnels").performClick()
            composeTestRule.waitForIdle()

            runBlocking {
                val (screen, popup) = withContext(main) {
                    model.currentScreen to model.tunnelsPopupOpen
                }
                assertEquals("the tap left Servers", Screen.Servers, screen)
                assertTrue("the tunnels popup did not open", popup)
            }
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

    /** Never answers: the startup probe stays in flight, so the host stays in its "checking" window. */
    private class SilentTransport : SshTransport {
        private val gate = kotlinx.coroutines.CompletableDeferred<Unit>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            gate.await()
            return ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            gate.await()
            return ""
        }

        override suspend fun testConnection(creds: SshCredentials): String? {
            gate.await()
            return "Connection refused"
        }
        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}

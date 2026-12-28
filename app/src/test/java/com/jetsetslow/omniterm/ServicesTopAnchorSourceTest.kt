package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ServicesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.Executors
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
 * A Services list scrolled down returns to the top when the order changes (U5-2).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServicesTopAnchorSourceTest {
    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun reorderingAfterScrollingShowsTheTopService() {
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
            val transport = ServicesTransport()
            val (model, server) = runBlocking {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
                val id = repo.insertServer(ServerEntity(name = "a", host = "a.invalid", username = "fixture")).toInt()
                serverId = id
                val viewModel = withContext(main) { AppViewModel(application, transport) }
                store.put("test", viewModel)
                waitWhileOnMain(main, 10_000) { viewModel.servers.value.none { it.id == id } }
                withContext(main) { viewModel.selectedServerId = id }
                viewModel to withContext(main) { viewModel.servers.value.single { it.id == id } }
            }

            composeTestRule.setContent {
                MyApplicationTheme {
                    Box(Modifier.width(360.dp).height(400.dp)) { ServicesTab(model, server) }
                }
            }
            composeTestRule.waitUntil(10_000) {
                composeTestRule.onAllNodesWithText("svc00").fetchSemanticsNodes().isNotEmpty()
            }

            composeTestRule.onNode(hasScrollAction()).performScrollToIndex(25)
            composeTestRule.waitForIdle()

            transport.ascending = false
            runBlocking { withContext(main) { model.loadServices() } }
            composeTestRule.waitUntil(10_000) {
                model.services.firstOrNull()?.name == "svc29"
            }
            composeTestRule.waitForIdle()

            val visible = (0..29).map { "svc%02d".format(it) }.mapNotNull { name ->
                composeTestRule.onAllNodesWithText(name).fetchSemanticsNodes()
                    .firstOrNull { it.boundsInRoot.height > 0 }
                    ?.let { name to it.boundsInRoot.top }
            }
            assertEquals(
                "after the re-order the top row is ${visible.minByOrNull { it.second }}",
                "svc29",
                visible.minByOrNull { it.second }?.first,
            )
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

    private class ServicesTransport : SshTransport {
        @Volatile var ascending: Boolean = true

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            return buildString {
                appendLine("---SERVICE-TABLE---")
                val range = if (ascending) (0..29) else (29 downTo 0)
                for (i in range) {
                    appendLine("svc%02d\trunning\tenabled\tService %02d".format(i, i))
                }
            }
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

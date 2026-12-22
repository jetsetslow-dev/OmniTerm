package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.WolTargetEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HostPowerButtons
import com.jetsetslow.omniterm.ui.MonitorScreen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Monitor's host bar offers Shut down beside Reboot: both are for an online host only, both ask
 * first, and the dialog names and runs on the host it opened for even if the selection moves.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class MonitorHostPowerRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** Both power actions are disabled for a host that is not online. */
    @Test
    fun thePowerButtonsAreDisabledWhileTheHostIsOffline() {
        var reboots = 0
        var shutDowns = 0
        compose.setContent {
            MyApplicationTheme {
                Row {
                    HostPowerButtons(
                        srv = ServerEntity(name = "offline fixture", host = "offline.invalid", username = "fixture", status = "offline"),
                        onReboot = { reboots++ },
                        onShutDown = { shutDowns++ },
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Reboot host").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Shut down host").assertIsNotEnabled()
        assertEquals(0, reboots)
        assertEquals(0, shutDowns)
    }

    @Test
    fun cancelRunsNothing() = withMonitor {
        compose.onNodeWithContentDescription("Shut down host").performClick()
        compose.onNodeWithText("Shut down power fixture?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue("nothing may run without the confirm tap", transport.streamed.isEmpty())
    }

    @Test
    fun confirmRunsTheCommandOnceForTheHostInTheTitle() = withMonitor(hosts = twoHosts()) {
        checkConfirmKeepsItsHost(
            button = "Shut down host",
            title = "Shut down power fixture?",
            confirm = "Shut down",
            expected = "sudo -n poweroff 2>&1 || poweroff 2>&1",
        )
    }

    /** Reboot read the selection at confirm time, so a selection change under the open dialog rebooted another host. */
    @Test
    fun rebootRunsOnTheHostItsDialogNamed() = withMonitor(hosts = twoHosts()) {
        checkConfirmKeepsItsHost(
            button = "Reboot host",
            title = "Reboot power fixture?",
            confirm = "Reboot",
            expected = "sudo -n reboot 2>&1 || reboot 2>&1",
        )
    }

    private suspend fun MonitorHarness.checkConfirmKeepsItsHost(button: String, title: String, confirm: String, expected: String) {
        compose.onNodeWithContentDescription(button).performClick()
        compose.onNodeWithText(title).assertExists()
        // The selection moves while the dialog is open: it keeps naming, and must keep acting on,
        // the host it was opened for.
        withContext(main) { model.selectedServerId = ids[1] }
        compose.waitForIdle()
        compose.onNodeWithText(title).assertExists()
        compose.onNodeWithText(confirm).performClick()
        withTimeout(10_000) { while (transport.streamed.isEmpty()) delay(10) }
        assertEquals(listOf("power.invalid"), transport.streamed.map { it.host })
        assertEquals(listOf(expected), transport.streamed.map { it.command })
    }

    private fun twoHosts() = listOf(
        ServerEntity(name = "power fixture", host = "power.invalid", username = "fixture"),
        ServerEntity(name = "other fixture", host = "other.invalid", username = "fixture"),
    )

    @Test
    fun theDialogSaysTheHostStaysOffWithoutAWakeTarget() = withMonitor {
        compose.onNodeWithContentDescription("Shut down host").performClick()
        compose.onNodeWithText("The host stays off until someone turns it on.", substring = true).assertExists()
        assertFalse(
            compose.onAllNodesWithText("wake it from Hosts with Wake-on-LAN", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun theDialogSaysItCanBeWokenWithAWakeTarget() = withMonitor(
        seed = { repository ->
            repository.insertWolTarget(
                WolTargetEntity(name = "power fixture", macAddress = "00:11:22:33:44:55", broadcastIp = "192.168.1.255", ipAddress = "power.invalid", port = 9),
            )
        },
    ) {
        compose.onNodeWithContentDescription("Shut down host").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("wake it from Hosts with Wake-on-LAN", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("The host stays off until someone turns it on.", substring = true).assertDoesNotExist()
    }

    private class MonitorHarness(
        val model: AppViewModel,
        val transport: RecordingPowerTransport,
        val main: CoroutineDispatcher,
        val ids: List<Int>,
    )

    /** Saves [hosts] (and what [seed] adds), opens Monitor on the first of them, runs [body], cleans up. */
    private fun withMonitor(
        hosts: List<ServerEntity> = listOf(ServerEntity(name = "power fixture", host = "power.invalid", username = "fixture")),
        seed: suspend (AppRepository) -> Unit = {},
        body: suspend MonitorHarness.() -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingPowerTransport()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val ids = hosts.map { repository.insertServer(it).toInt() }
            seed(repository)
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("monitor", model)
            waitWhileOnMain(main, 15_000) { model.servers.value.count { it.status == "online" && it.id in ids } < ids.size }
            withContext(main) { model.selectedServerId = ids.first() }
            compose.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        Box(Modifier.width(360.dp).height(720.dp)) { MonitorScreen(model) }
                    }
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("Shut down host").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            MonitorHarness(model, transport, main, ids).body()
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

    private data class Streamed(val host: String, val command: String)

    /** Records every streamed command with the host it went to; every other command answers nothing. */
    private class RecordingPowerTransport : SshTransport {
        val streamed = CopyOnWriteArrayList<Streamed>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            streamed.add(Streamed(creds.host, command))
            return ""
        }

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("no shell is opened in these tests")
    }
}

package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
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
import com.jetsetslow.omniterm.ui.MonitorTab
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
 * first, and the dialog names and runs on the host it opened for even if the selection moves. A check
 * that finds the host on screen offline never puts another one under them.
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
        confirmSudo("$confirm power fixture with sudo?")
        waitForResult()
        assertEquals(listOf("power.invalid"), transport.streamed.map { it.host })
        assertEquals(listOf(expected), transport.streamed.map { it.command })
    }

    @Test
    fun aWrongSudoPasswordSaysTheHostWasNotShutDown() = withMonitor {
        transport.answer = "SSH Error: command failed (1): Sorry, try again.\nsudo: no password was provided\nsudo: 1 incorrect password attempt\n"
        assertEquals("power fixture was not shut down.\nsudo refused the saved password for this host.", shutDown())
    }

    @Test
    fun aMissingSudoPasswordSaysTheHostWasNotShutDown() = withMonitor {
        transport.answer = "SSH Error: command failed (1): sudo: a password is required\npoweroff: Operation not permitted\n"
        assertEquals(
            "power fixture was not shut down.\nsudo needs a password on this host. Save one in the host editor or its credential profile, or run the command in a terminal.",
            shutDown(),
        )
    }

    @Test
    fun aConnectionThatClosesOnTheWayDownIsNotShownAsAnError() = withMonitor {
        transport.answer = "SSH Error: connection lost before the command finished"
        val shown = shutDown()
        assertTrue(shown, shown.startsWith("The connection to power fixture closed before it answered. It is probably shutting down"))
        assertFalse(shown, "SSH Error" in shown)
    }

    @Test
    fun aHostThatIsGoneMeanwhileIsSaidNotToHaveBeenReached() = withMonitor {
        transport.answer = "SSH Error: java.net.ConnectException: Connection refused"
        val shown = shutDown()
        assertTrue(shown, shown.startsWith("power fixture was not shut down: the command did not reach it."))
    }

    @Test
    fun decliningSudoRunsNothing() = withMonitor {
        compose.onNodeWithContentDescription("Shut down host").performClick()
        compose.onNodeWithText("Shut down").performClick()
        waitWhileOnMain(main, 10_000) { model.pendingSudoAction == null }
        withContext(main) { model.cancelPendingSudoAction() }
        delay(500)
        assertTrue(transport.streamed.isEmpty())
    }

    /** Shuts down the selected host through its dialog and returns what the action panel says. */
    private suspend fun MonitorHarness.shutDown(): String {
        compose.onNodeWithContentDescription("Shut down host").performClick()
        compose.onNodeWithText("Shut down").performClick()
        confirmSudo("Shut down power fixture with sudo?")
        return waitForResult()
    }

    /** The sudo check is the app's own dialog, over every screen, so it is answered on the model here. */
    private suspend fun MonitorHarness.confirmSudo(question: String) {
        waitWhileOnMain(main, 10_000) { model.pendingSudoAction == null }
        assertTrue("nothing runs before sudo is confirmed", transport.streamed.isEmpty())
        withContext(main) {
            assertEquals(question, model.pendingSudoAction?.question)
            model.confirmPendingSudoAction()
        }
    }

    private suspend fun MonitorHarness.waitForResult(): String {
        waitWhileOnMain(main, 10_000) { transport.streamed.isEmpty() || model.actionStreamRunning }
        return withContext(main) { model.actionStreamOutput }
    }

    /**
     * Monitor used to move to the first online host once a check read the one on screen as not
     * online, so a tap meant for one host's Shut down could land on another's. CRON is open because
     * its page names the host as well as the bar does.
     */
    @Test
    fun aHostThatGoesOfflineStaysOnScreenUntilItIsBack() = withMonitor(hosts = twoHosts()) {
        // No automatic check may answer in between: the statuses are the ones written here.
        model.setTelemetryProbingStopped(true)
        withContext(main) {
            model.selectedServerId = ids[1]
            model.activeMonitorTab = MonitorTab.Cron.ordinal
        }
        checkOnlyTheOtherHostShows("online")
        for (status in listOf("connecting", "offline")) {
            repository.updateReachability(ids[1], status, 0)
            checkOnlyTheOtherHostShows(status)
        }
        restart()
        checkOnlyTheOtherHostShows("offline")
        repository.updateReachability(ids[1], "online", 1)
        checkOnlyTheOtherHostShows("online")
        compose.onNodeWithContentDescription("Shut down host").performClick()
        compose.onNodeWithText("Shut down other fixture?").assertExists()
    }

    /** The second host is [status]: the bar and the page name it, and both buttons are for an online host only. */
    private suspend fun MonitorHarness.checkOnlyTheOtherHostShows(status: String) {
        waitWhileOnMain(main, 10_000) { model.servers.value.single { it.id == ids[1] }.status != status }
        val other = listOf("other fixture", "other fixture")
        val online = status == "online"
        compose.waitUntil(10_000) {
            namesOnScreen().let { it.size == 2 && (it != other || powerButtonsEnabled() == online) }
        }
        assertEquals("the host in the bar and on the page while it is $status", other, namesOnScreen())
        for (button in listOf("Reboot host", "Shut down host")) {
            compose.onNodeWithContentDescription(button).run { if (online) assertIsEnabled() else assertIsNotEnabled() }
        }
    }

    private fun namesOnScreen(): List<String> = twoHosts().map { it.name }.flatMap { name ->
        compose.onAllNodesWithText(name, useUnmergedTree = true).fetchSemanticsNodes().map { name }
    }

    private fun powerButtonsEnabled(): Boolean = listOf("Reboot host", "Shut down host").all { button ->
        compose.onAllNodesWithContentDescription(button).filter(isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun twoHosts() = listOf(
        ServerEntity(name = "power fixture", host = "power.invalid", username = "fixture"),
        ServerEntity(name = "other fixture", host = "other.invalid", username = "fixture"),
    )

    @Test
    fun theDialogSaysTheHostStaysOffWithoutAWakeTarget() = withMonitor {
        compose.onNodeWithContentDescription("Shut down host").performClick()
        compose.onNodeWithText("until someone turns it on at the machine.", substring = true).assertExists()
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
        compose.onNodeWithText("until someone turns it on at the machine.", substring = true).assertDoesNotExist()
    }

    private class MonitorHarness(
        val model: AppViewModel,
        val transport: RecordingPowerTransport,
        val main: CoroutineDispatcher,
        val ids: List<Int>,
        val repository: AppRepository,
        /** Rebuilds the screen from its saved state, as a rotation does. */
        val restart: () -> Unit,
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
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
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
            MonitorHarness(model, transport, main, ids, repository, restoration::emulateSavedInstanceStateRestore).body()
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

        /** What the host returns for a power command. */
        @Volatile var answer = ""

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String {
            streamed.add(Streamed(creds.host, command))
            return answer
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

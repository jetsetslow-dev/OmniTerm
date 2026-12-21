package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.normalizeBackupDocument
import java.io.File
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TerminalNavigationRobolectricTest {

    private lateinit var viewModel: AppViewModel
    private val viewModelStore = ViewModelStore()

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        TerminalSessionManager.clearAll()
        val application = ApplicationProvider.getApplicationContext<Application>()
        // Navigation assertions require an empty host fixture, not the initial empty StateFlow
        // value before Room publishes hosts left by another test.
        runBlocking(Dispatchers.IO) {
            AppDatabase.getDatabase(application).clearAllTables()
        }
        viewModel = AppViewModel(application)
        viewModelStore.put("navigation", viewModel)
        viewModel.navigateTo(Screen.Shell)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) {
            viewModel.cancelTerminalNavigation()
            val modelJob = checkNotNull(viewModel.viewModelScope.coroutineContext[Job])
            viewModelStore.clear()
            // Clearing cancels the scope; drain Main while its real IO continuations finish.
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while (!modelJob.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("Navigation ViewModel cleanup did not finish", modelJob.isCompleted)
        }
        TerminalSessionManager.clearAll()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun historicalFlutterBackupNormalizesToPublishedKotlinSchema() {
        val fixture = listOf(File("src/androidTest/assets/backup"), File("app/src/androidTest/assets/backup"))
            .first { it.isDirectory }
        val flutter = JSONObject(File(fixture, "flutter-v2.json").readText())
        val kotlin = JSONObject(File(fixture, "kotlin-schema5.json").readText())
        normalizeBackupDocument(flutter)
        normalizeBackupDocument(kotlin)
        assertEquals("omniterm-backup", flutter.getString("format"))
        assertEquals(5, flutter.getInt("schema"))
        assertEquals(kotlin.getJSONArray("quickScripts").toString(), flutter.getJSONArray("quickScripts").toString())
        for (key in kotlin.getJSONObject("settings").keys()) {
            assertEquals(kotlin.getJSONObject("settings").getString(key), flutter.getJSONObject("settings").getString(key))
        }
    }

    @Test
    fun emptyHostScreensSkipHiddenSubtabsInBothDirections() {
        for ((screen, before, after) in listOf(
            Triple(Screen.Monitor, Screen.Fleet, Screen.Shell),
            Triple(Screen.Infra, Screen.SFTP, Screen.Tools),
        )) {
            for (forward in listOf(false, true)) {
                viewModel.navigateTo(screen)
                viewModel.activeMonitorTab = 2
                viewModel.activeInfraTab = 2
                viewModel.swipeNavigate(forward)
                assertEquals(if (forward) after else before, viewModel.currentScreen)
            }
        }
    }

    /**
     * Swiping walks every Fleet tab: the swipe count said 2 while the bar shows 3, so Schedules was
     * skipped going forward. A swipe back from the next screen lands on the previous screen's last
     * subtab, the one next to it, not its first.
     */
    @Test
    fun swipesWalkEveryFleetTabAndASwipeBackLandsOnTheLastSubtab() {
        viewModel.navigateTo(Screen.Fleet)
        viewModel.fleetTabIndex = 0
        val forward = (1..3).map {
            viewModel.swipeNavigate(forward = true)
            viewModel.currentScreen to viewModel.fleetTabIndex
        }
        assertEquals(listOf(Screen.Fleet to 1, Screen.Fleet to 2, Screen.Monitor to 2), forward)

        viewModel.swipeNavigate(forward = false)
        assertEquals(Screen.Fleet, viewModel.currentScreen)
        assertEquals("back from Monitor lands on Schedules", 2, viewModel.fleetTabIndex)

        viewModel.navigateTo(Screen.Infra)
        viewModel.activeSftpTab = 0
        viewModel.swipeNavigate(forward = false)
        assertEquals(Screen.SFTP, viewModel.currentScreen)
        assertEquals("back from Containers lands on Files' last tab", 3, viewModel.activeSftpTab)

        viewModel.navigateTo(Screen.Servers)
        viewModel.fleetTabIndex = 2
        viewModel.swipeNavigate(forward = true)
        assertEquals(Screen.Fleet, viewModel.currentScreen)
        assertEquals("forward from Servers lands on Fleet's first tab", 0, viewModel.fleetTabIndex)
    }

    @Test
    fun singleSessionKeepCompletesNavigationWithoutReopeningDialog() {
        val session = addSession("single")
        viewModel.currentSessionId = session.id

        viewModel.navigateTo(Screen.Monitor)
        assertTrue(viewModel.showDisconnectTerminalDialog)
        assertEquals(listOf("single"), viewModel.pendingTerminalNavigationSessions.map { it.id })

        viewModel.completeTerminalNavigation(disconnect = false)

        assertEquals(Screen.Monitor, viewModel.currentScreen)
        assertFalse(viewModel.showDisconnectTerminalDialog)
        assertNull(viewModel.pendingNavigationScreen)
        assertNull(viewModel.currentSessionId)
        assertTrue(TerminalSessionManager.activeSessions.contains(session))
    }

    @Test
    fun splitExitRacePromptsForOnlyTheRemainingLiveSession() {
        val exited = addSession("exited", remoteExited = true, exitStatus = 0)
        val live = addSession("live")
        enterSplit(exited, live)

        viewModel.navigateTo(Screen.Infra)

        assertEquals(listOf("live"), viewModel.pendingTerminalNavigationSessions.map { it.id })
        viewModel.completeTerminalNavigation(disconnect = false)
        assertEquals(Screen.Infra, viewModel.currentScreen)
        assertFalse(viewModel.showDisconnectTerminalDialog)
    }

    @Test
    fun twoLiveSplitPanesUseOneDecisionAndBackgroundBoth() {
        val first = addSession("first")
        val second = addSession("second")
        enterSplit(first, second)

        viewModel.navigateTo(Screen.SFTP)
        assertEquals(listOf("first", "second"), viewModel.pendingTerminalNavigationSessions.map { it.id })

        viewModel.completeTerminalNavigation(disconnect = false)

        assertEquals(Screen.SFTP, viewModel.currentScreen)
        assertFalse(viewModel.showDisconnectTerminalDialog)
        assertNull(viewModel.multiSshSessionId1)
        assertNull(viewModel.multiSshSessionId2)
        assertEquals(setOf("first", "second"), TerminalSessionManager.activeSessions.map { it.id }.toSet())
    }

    @Test
    fun disconnectDecisionTearsDownEveryCapturedPane() {
        enterSplit(addSession("first"), addSession("second"))
        viewModel.navigateTo(Screen.Fleet)

        viewModel.completeTerminalNavigation(disconnect = true)

        assertEquals(Screen.Fleet, viewModel.currentScreen)
        assertFalse(viewModel.showDisconnectTerminalDialog)
        assertTrue(TerminalSessionManager.activeSessions.isEmpty())
    }

    @Test
    fun reconnectingPaneStillRequiresDecision() {
        val reconnecting = addSession("retry", connected = false, reconnecting = true)
        viewModel.currentSessionId = reconnecting.id

        viewModel.navigateTo(Screen.Tools)

        assertTrue(viewModel.showDisconnectTerminalDialog)
        assertEquals(listOf("retry"), viewModel.pendingTerminalNavigationSessions.map { it.id })
    }

    @Test
    fun inFlightConnectionCanBeCancelledOrAllowedInBackground() {
        viewModel.isTerminalConnecting = true
        viewModel.navigateTo(Screen.Monitor)
        assertTrue(viewModel.pendingTerminalNavigationIncludesConnectAttempt)
        assertTrue(viewModel.pendingTerminalNavigationSessions.isEmpty())

        viewModel.completeTerminalNavigation(disconnect = false)
        assertEquals(Screen.Monitor, viewModel.currentScreen)
        assertTrue(viewModel.isTerminalConnecting)

        viewModel.navigateTo(Screen.Shell)
        viewModel.navigateTo(Screen.Servers)
        viewModel.completeTerminalNavigation(disconnect = true)
        assertFalse(viewModel.isTerminalConnecting)
        assertEquals(Screen.Servers, viewModel.currentScreen)
    }

    @Test
    fun newestDestinationWinsWhileOneDialogRemainsOpen() {
        val session = addSession("session")
        viewModel.currentSessionId = session.id

        viewModel.navigateTo(Screen.Monitor)
        viewModel.navigateTo(Screen.Tools)

        assertTrue(viewModel.showDisconnectTerminalDialog)
        assertEquals(Screen.Tools, viewModel.pendingNavigationScreen)
        viewModel.completeTerminalNavigation(disconnect = false)
        assertEquals(Screen.Tools, viewModel.currentScreen)
    }

    @Test
    fun stayAndDismissClearTheWholeTransaction() {
        val session = addSession("session")
        viewModel.currentSessionId = session.id
        viewModel.navigateTo(Screen.Monitor)

        viewModel.cancelTerminalNavigation()

        assertEquals(Screen.Shell, viewModel.currentScreen)
        assertFalse(viewModel.showDisconnectTerminalDialog)
        assertNull(viewModel.pendingNavigationScreen)
        assertTrue(viewModel.pendingTerminalNavigationSessions.isEmpty())
    }

    /**
     * Back from a live terminal asks once. Sending the session to the background keeps the user
     * on Term, which lists it (owner, 2026-12-14: "if i background a terminal session it should
     * return to the terminal tab right but it didn't, it goes to the hosts screen"); the next
     * Back, with nothing in the foreground, goes back.
     */
    @Test
    fun backNavigationUsesTheSameOneShotTransaction() {
        val session = addSession("session")
        viewModel.currentSessionId = session.id
        val history = viewModel.screenHistory.toList()

        assertTrue(viewModel.navigateBack())
        assertTrue(viewModel.showDisconnectTerminalDialog)
        viewModel.completeTerminalNavigation(disconnect = false)

        assertEquals(Screen.Shell, viewModel.currentScreen)
        assertEquals(history, viewModel.screenHistory)
        assertNull("Term lists the backgrounded session", viewModel.currentSessionId)
        assertTrue(viewModel.activeSessions.any { it.id == session.id })
        assertFalse(viewModel.showDisconnectTerminalDialog)

        assertTrue(viewModel.navigateBack())
        assertFalse(viewModel.showDisconnectTerminalDialog)
        assertEquals(Screen.Servers, viewModel.currentScreen)
        assertEquals(listOf(Screen.Servers), viewModel.screenHistory)
    }

    /**
     * Android closing OmniTerm in the background reopened it on Hosts (owner report Dec 21). The
     * saved tab and subtab come back, once, and only while nothing else has been opened yet.
     */
    @Test
    fun aRestartReopensTheSavedTabOnlyWhileStillOnHosts() {
        val saved = viewModel.navSnapshot()
        viewModel.restoreNav("Monitor,0,2,0,0,0,0,0")
        assertEquals("already on Term: a shortcut or notification opened it", Screen.Shell, viewModel.currentScreen)

        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Servers, viewModel.currentScreen)
        val fresh = AppViewModel(ApplicationProvider.getApplicationContext())
        viewModelStore.put("restored", fresh)
        fresh.restoreNav("Monitor,0,2,0,0,0,0,0")
        assertEquals(Screen.Monitor, fresh.currentScreen)
        assertEquals(listOf(Screen.Servers, Screen.Monitor), fresh.screenHistory)
        assertEquals(2, fresh.activeMonitorTab)
        fresh.navigateTo(Screen.Servers)
        fresh.restoreNav(saved)
        assertEquals("a rotation does not restore again", Screen.Servers, fresh.currentScreen)
    }

    /** Back from a tab goes to Hosts, not back through every tab a swipe passed (owner report Dec 21). */
    @Test
    fun backFromATabGoesToHostsNotThroughSwipedTabs() {
        viewModel.navigateTo(Screen.SFTP)
        viewModel.navigateTo(Screen.Infra)
        viewModel.navigateTo(Screen.Tools)
        assertEquals(listOf(Screen.Servers, Screen.Tools), viewModel.screenHistory)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Servers, viewModel.currentScreen)
        assertFalse(viewModel.navigateBack())
    }

    /** Back then Disconnect still leaves Term: there is nothing left to return to. */
    @Test
    fun backThenDisconnectGoesBack() {
        val session = addSession("session")
        viewModel.currentSessionId = session.id

        assertTrue(viewModel.navigateBack())
        viewModel.completeTerminalNavigation(disconnect = true)

        assertEquals(Screen.Servers, viewModel.currentScreen)
        assertEquals(listOf(Screen.Servers), viewModel.screenHistory)
        assertFalse(viewModel.showDisconnectTerminalDialog)
    }

    @Test
    fun notificationResumeSupersedesPendingNavigation() {
        val session = addSession("session")
        viewModel.currentSessionId = session.id
        viewModel.navigateTo(Screen.Monitor)
        assertTrue(viewModel.showDisconnectTerminalDialog)

        viewModel.attachSession(session.id)

        assertEquals(Screen.Shell, viewModel.currentScreen)
        assertFalse(viewModel.showDisconnectTerminalDialog)
        assertNull(viewModel.pendingNavigationScreen)
    }

    @Test
    fun globalAlertsPopupDoesNotEnterTerminalLeaveTransaction() {
        val session = addSession("alerted")
        viewModel.currentSessionId = session.id

        viewModel.openAlertsPopup()

        assertTrue(viewModel.showAlertsPopup)
        assertEquals(Screen.Shell, viewModel.currentScreen)
        assertFalse(viewModel.showDisconnectTerminalDialog)
        assertNull(viewModel.pendingNavigationScreen)
        assertTrue(session.isConnected)
        assertTrue(TerminalSessionManager.activeSessions.contains(session))

        viewModel.closeAlertsPopup()
        assertFalse(viewModel.showAlertsPopup)
        assertEquals(Screen.Shell, viewModel.currentScreen)
    }

    @Test
    fun armedKeyBarModifiersStayWithTheirOwnTerminal() {
        // Armed on one host and carried to another, the next `c` there would be a Ctrl+C on a
        // machine the user never meant it for. Switching back finds it as it was left.
        val nas = addSession("nas")
        val pi = addSession("pi")
        viewModel.currentSessionId = pi.id
        viewModel.isCtrlPressed = true

        viewModel.currentSessionId = nas.id
        assertFalse(viewModel.isCtrlPressed)
        viewModel.currentSessionId = pi.id
        assertTrue(viewModel.isCtrlPressed)

        enterSplit(pi, nas)
        assertTrue("the focused pane's own modifier", viewModel.isCtrlPressed)
        viewModel.multiSshFocusedPane = 2
        assertFalse(viewModel.isCtrlPressed)

        // Read-only belongs to one terminal (the Input button locks only its own session): it
        // leaves another terminal's armed modifier with that terminal, and disarms its own.
        viewModel.updateTerminalReadOnly(true)
        viewModel.multiSshFocusedPane = 1
        assertTrue("another terminal keeps its own modifier", viewModel.isCtrlPressed)
        viewModel.updateTerminalReadOnly(true)
        assertFalse("read-only disarms the terminal it locks", viewModel.isCtrlPressed)
        assertTrue(pi.inputLocked)
    }

    @Test
    fun monitorStateOfOneHostIsClearedWhenAnotherIsSelected() {
        // Kept across a switch, host A's expanded process and action result sat under host B's
        // name, next to live Kill and service actions that would run on B.
        viewModel.selectedServerId = 1
        viewModel.expandedProcessPid = 1
        viewModel.serviceActionFeedback = "restart nginx: done"

        viewModel.selectedServerId = 1
        assertEquals("re-selecting the same host keeps its state", 1, viewModel.expandedProcessPid)

        viewModel.selectedServerId = 2
        assertNull(viewModel.expandedProcessPid)
        assertNull(viewModel.serviceActionFeedback)
        assertTrue(viewModel.processes.isEmpty() && viewModel.services.isEmpty() && viewModel.logs.isEmpty())
        assertEquals("", viewModel.cronText)
    }

    private fun enterSplit(first: ShellSession, second: ShellSession) {
        viewModel.activeSshTab = 1
        viewModel.multiSshSessionId1 = first.id
        viewModel.multiSshSessionId2 = second.id
        viewModel.multiSshFocusedPane = 1
    }

    private fun addSession(
        id: String,
        connected: Boolean = true,
        reconnecting: Boolean = false,
        remoteExited: Boolean = false,
        exitStatus: Int? = null,
    ): ShellSession {
        val shell = ShellSession(
            serverId = id.hashCode(),
            serverName = id,
            session = FakeTerminalSession(remoteExited, exitStatus),
            emulator = TerminalEmulator(80, 24),
            id = id,
        )
        shell.isConnected = connected
        shell.reconnecting = reconnecting
        TerminalSessionManager.addSession(shell)
        return shell
    }

    private class FakeTerminalSession(remoteExited: Boolean, exitStatus: Int?) : TerminalSession {
        override val output: Flow<ByteArray> = emptyFlow()
        override val closed = MutableStateFlow(false)
        override val exitStatus = MutableStateFlow(exitStatus)
        override val remoteExited = MutableStateFlow(remoteExited)

        override suspend fun write(bytes: ByteArray) = Unit
        override suspend fun resize(cols: Int, rows: Int) = Unit
        override fun close() {
            closed.value = true
        }
    }

}

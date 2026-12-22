package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.ActiveAlertEntity
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ExternalLaunchRequest
import com.jetsetslow.omniterm.ui.INFRA_SECTION_CONTAINERS
import com.jetsetslow.omniterm.ui.INFRA_SECTION_KUBERNETES
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.normalizeBackupDocument
import java.io.File
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        viewModel.restoreNav("Servers:0|Monitor:2/0,2,0,0,0,0,0,0/7")
        assertEquals("already on Term: a shortcut or notification opened it", Screen.Shell, viewModel.currentScreen)

        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Servers, viewModel.currentScreen)
        val fresh = AppViewModel(ApplicationProvider.getApplicationContext())
        viewModelStore.put("restored", fresh)
        fresh.restoreNav("Servers:0|Monitor:2/0,2,0,0,0,0,0,0/7")
        assertEquals(Screen.Monitor, fresh.currentScreen)
        assertEquals(listOf(Screen.Servers, Screen.Monitor), fresh.screenHistory)
        assertEquals(2, fresh.activeMonitorTab)
        assertEquals("the host it showed", 7, fresh.selectedServerId)
        fresh.navigateTo(Screen.Servers)
        fresh.restoreNav(saved)
        assertEquals("a rotation does not restore again", Screen.Servers, fresh.currentScreen)
    }

    /**
     * Owner decision Dec 21: "Back from any screen should go back to its prev screen if any."
     * Hosts, Monitor, Files: Back returns to Monitor, then Hosts, then there is nothing left.
     */
    @Test
    fun backReturnsToThePreviousTabNotToHosts() {
        startOnHosts()
        viewModel.navigateTo(Screen.Monitor)
        viewModel.navigateTo(Screen.SFTP)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Monitor, viewModel.currentScreen)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Servers, viewModel.currentScreen)
        assertFalse("nothing left: the exit prompt", viewModel.navigateBack())
        assertEquals(listOf(Screen.Servers), viewModel.screenHistory)
    }

    /** A sub-tab change is a step: Back returns to the sub-page, and a tab left on a sub-page comes back on it. */
    @Test
    fun backReturnsToThePreviousSubPage() {
        startOnHosts()
        viewModel.navigateTo(Screen.Monitor)
        viewModel.activeMonitorTab = 2
        viewModel.navigateTo(Screen.SFTP)
        viewModel.activeSftpTab = 3

        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.SFTP, viewModel.currentScreen)
        assertEquals(0, viewModel.activeSftpTab)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Monitor, viewModel.currentScreen)
        assertEquals("Monitor was left on its third page", 2, viewModel.activeMonitorTab)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Monitor, viewModel.currentScreen)
        assertEquals(0, viewModel.activeMonitorTab)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Servers, viewModel.currentScreen)
        assertFalse(viewModel.navigateBack())
    }

    /** A screen opened from a tab returns to that tab; Back does not push what it opens. */
    @Test
    fun aPushedScreenReturnsToItsTabAndBackAddsNothing() {
        startOnHosts()
        viewModel.navigateTo(Screen.Tools)
        viewModel.navigateTo(Screen.Settings)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Tools, viewModel.currentScreen)
        viewModel.noteLocation()
        assertEquals(listOf(Screen.Servers, Screen.Tools), viewModel.screenHistory)
    }

    /** A redirect inside a screen (Files with no online host) is not a step. */
    @Test
    fun aRedirectedSubPageLeavesNoStepBehind() {
        startOnHosts()
        viewModel.navigateTo(Screen.SFTP)
        viewModel.activeSftpTab = 1
        viewModel.noteLocation()
        viewModel.redirectSubtab(Screen.SFTP, 0)
        assertEquals(listOf(Screen.Servers, Screen.SFTP), viewModel.screenHistory)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Servers, viewModel.currentScreen)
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

    /** A notification or shortcut is one step: Back returns to where the user was. */
    @Test
    fun anEntryFromOutsideAddsOneStep() {
        awaitSecuritySettings()
        viewModel.navigateTo(Screen.Monitor)
        val session = addSession("session")
        viewModel.handleExternalLaunch(ExternalLaunchRequest.ResumeSession(session.id))
        assertEquals(Screen.Shell, viewModel.currentScreen)
        assertEquals(listOf(Screen.Servers, Screen.Shell, Screen.Monitor, Screen.Shell), viewModel.screenHistory)
        session.isConnected = false
        TerminalSessionManager.clearAll()
        viewModel.currentSessionId = null
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Monitor, viewModel.currentScreen)

        viewModel.handleExternalLaunch(ExternalLaunchRequest.OpenTransfers)
        assertEquals(Screen.SFTP, viewModel.currentScreen)
        assertEquals(3, viewModel.activeSftpTab)
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Monitor, viewModel.currentScreen)

        // The Alerts popup opens over the screen and is not a place.
        val before = viewModel.screenHistory
        viewModel.handleExternalLaunch(ExternalLaunchRequest.OpenAlerts)
        assertTrue(viewModel.showAlertsPopup)
        assertEquals(before, viewModel.screenHistory)
        viewModel.closeAlertsPopup()
    }

    /** An alert's notification opens its incident; a gone alert or host still opens the list. */
    @Test
    fun anAlertNotificationOpensItsIncidentOrTheListWhenItIsGone() = runBlocking {
        awaitSecuritySettings()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = AppRepository(AppDatabase.getDatabase(application))
        val serverId = withContext(Dispatchers.IO) {
            repository.insertServer(
                ServerEntity(name = "Alert host", host = "alert.invalid", username = "fixture"),
            ).toInt()
        }
        val alertId = withContext(Dispatchers.IO) {
            repository.insertAlert(
                ActiveAlertEntity(
                    ruleId = 42,
                    serverId = serverId,
                    metricName = "CPU Usage",
                    currentValue = 95f,
                    thresholdValue = 80f,
                    severity = "CRITICAL",
                    triggeredTime = System.currentTimeMillis(),
                ),
            ).toInt()
        }

        viewModel.handleExternalLaunch(ExternalLaunchRequest.OpenAlert(42, serverId))
        waitUntil { viewModel.showAlertsPopup }
        assertEquals(alertId, viewModel.alertsPopupSelectedId)
        viewModel.closeAlertsPopup()

        // The incident is gone: the popup opens on the list, without a selection.
        withContext(Dispatchers.IO) { repository.deleteAlert(alertId) }
        viewModel.handleExternalLaunch(ExternalLaunchRequest.OpenAlert(42, serverId))
        waitUntil { viewModel.showAlertsPopup }
        assertNull(viewModel.alertsPopupSelectedId)
    }

    /** Containers' sections are pages: Back returns to the section left, not out of Containers. */
    @Test
    fun aContainersSectionIsAStep() {
        viewModel.navigateTo(Screen.Infra)
        viewModel.activeInfraTab = 1
        viewModel.noteLocation()
        assertEquals("Containers opens on its own section", INFRA_SECTION_CONTAINERS, viewModel.infraSection)
        viewModel.infraSection = INFRA_SECTION_KUBERNETES
        viewModel.noteLocation()
        assertTrue(viewModel.navigateBack())
        assertEquals(Screen.Infra, viewModel.currentScreen)
        assertEquals(INFRA_SECTION_CONTAINERS, viewModel.infraSection)
        assertEquals(1, viewModel.activeInfraTab)
    }

    /** A tool's back arrow closes the tool; Back never opens it again. */
    @Test
    fun aToolsBackArrowClosesTheTool() {
        viewModel.navigateTo(Screen.Tools)
        viewModel.navigateTo(Screen.Alerts)
        viewModel.activeAlertsTab = 1
        viewModel.noteLocation()
        viewModel.closeTool()
        assertEquals(Screen.Tools, viewModel.currentScreen)
        assertEquals(listOf(Screen.Servers, Screen.Shell, Screen.Tools), viewModel.screenHistory)

        viewModel.navigateTo(Screen.Settings)
        viewModel.settingsDirty = true
        viewModel.closeTool()
        assertEquals("unsaved settings ask first", Screen.Settings, viewModel.currentScreen)
        assertTrue(viewModel.showSettingsDiscardDialog)
        viewModel.discardSettingsAndLeave()
        assertEquals(Screen.Tools, viewModel.currentScreen)
        assertEquals(listOf(Screen.Servers, Screen.Shell, Screen.Tools), viewModel.screenHistory)
    }

    /** Back with unsaved settings asks; Cancel stays, Discard finishes the same step back. */
    @Test
    fun backFromUnsavedSettingsAsksThenGoesBack() {
        viewModel.navigateTo(Screen.Monitor)
        viewModel.navigateTo(Screen.Settings)
        viewModel.settingsDirty = true
        assertTrue(viewModel.navigateBack())
        assertTrue(viewModel.showSettingsDiscardDialog)
        viewModel.cancelSettingsDiscard()
        assertEquals(Screen.Settings, viewModel.currentScreen)
        assertTrue(viewModel.navigateBack())
        viewModel.discardSettingsAndLeave()
        assertEquals(Screen.Monitor, viewModel.currentScreen)
        assertEquals(listOf(Screen.Servers, Screen.Shell, Screen.Monitor), viewModel.screenHistory)
    }

    /** A session dropping, reconnecting or ending never moves the user or adds a step. */
    @Test
    fun aSessionsStatusNeverMovesTheUser() {
        val session = addSession("session")
        viewModel.navigateTo(Screen.Monitor)
        viewModel.activeMonitorTab = 2
        viewModel.noteLocation()
        val before = viewModel.shownLocation() to viewModel.screenHistory
        for (change in listOf<() -> Unit>(
            { session.isConnected = false; session.reconnecting = true },
            { session.isConnected = true; session.reconnecting = false },
            { session.isConnected = false },
            { TerminalSessionManager.clearAll() },
        )) {
            change()
            shadowOf(Looper.getMainLooper()).idle()
            viewModel.noteLocation()
            assertEquals(before, viewModel.shownLocation() to viewModel.screenHistory)
        }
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

        viewModel.selectedServerId = 1
        assertEquals("re-selecting the same host keeps its state", 1, viewModel.expandedProcessPid)

        viewModel.selectedServerId = 2
        assertNull(viewModel.expandedProcessPid)
        assertTrue(viewModel.processes.isEmpty() && viewModel.services.isEmpty() && viewModel.logs.isEmpty())
        assertEquals("", viewModel.cronText)
    }

    private fun enterSplit(first: ShellSession, second: ShellSession) {
        viewModel.activeSshTab = 1
        viewModel.multiSshSessionId1 = first.id
        viewModel.multiSshSessionId2 = second.id
        viewModel.multiSshFocusedPane = 1
    }

    /** Every test begins on Term (see the setup); this one is about a user who begins on Hosts. */
    private fun startOnHosts() {
        assertTrue(viewModel.navigateBack())
        assertEquals(listOf(Screen.Servers), viewModel.screenHistory)
    }

    private fun awaitSecuritySettings() {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (!viewModel.securitySettingsLoaded && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(viewModel.securitySettingsLoaded)
    }

    private fun waitUntil(timeoutMillis: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("condition not reached", condition())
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

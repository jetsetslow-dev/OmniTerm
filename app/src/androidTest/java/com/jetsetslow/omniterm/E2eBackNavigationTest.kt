package com.jetsetslow.omniterm

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The system Back over the real screens (owner, 2026-12-21: "Back from any screen should go back
 * to its prev screen if any"): what closes first, where Back returns, and what must never move the
 * user. Back is a real gesture from the screen's edge under gesture navigation and the Back button
 * otherwise; run it once in each navigation mode. After E2eLabHostProvisioner:
 * `./scripts/test-hosts.sh suite E2eBackNavigationTest omniterm_e2e_back=yes`.
 */
class E2eBackNavigationTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private val repository = AppRepository(AppDatabase.getDatabase(InstrumentationRegistry.getInstrumentation().targetContext))
    private val gestures get() = DeviceShell.run("settings get secure navigation_mode").trim() == "2"
    private lateinit var vm: AppViewModel
    private lateinit var restoreLaunchIntent: () -> Unit
    private var hostId = 0

    @Before fun open() {
        assumeTrue(E2eArgs.on("omniterm_e2e_back"))
        restoreLaunchIntent = composeRule.keepLaunchIntent()
        vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        await("the lab host", 30_000) { vm.servers.value.any { it.name == HOST && vm.isPickableHost(it) } }
        hostId = vm.servers.value.single { it.name == HOST }.id
        runBlocking { removeSecondHost() }
        ui { vm.selectedServerId = hostId }
        assertEquals("Hosts", where())
    }

    @After fun close() {
        if (!::vm.isInitialized) return
        restoreLaunchIntent()
        ui {
            vm.isAppLocked = false
            vm.isAppLockEnabled = false
            vm.closeAllSessions()
        }
        runBlocking { removeSecondHost() }
        val landscape = resumedMainActivity()?.resources?.configuration?.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) turn(Configuration.ORIENTATION_PORTRAIT)
    }

    @Test fun backReturnsThroughTheScreensAndSubTabsVisited() {
        tab("Monitor")
        expect("Monitor 0")
        tab("Files")
        expect("Files 0")
        tab("Transfers")
        expect("Files 3")
        tab("Infra")
        await("Containers") { vm.currentScreen == Screen.Infra }
        back(); expect("Files 3")
        back(); expect("Files 0")
        back(); expect("Monitor 0")
        back(); expect("Hosts")
    }

    @Test fun aToolsArrowClosesTheToolAndBackDoesNotReopenIt() {
        tab("Tools")
        expect("Tools")
        composeRule.onAllNodes(hasText(composeRule.activity.getString(R.string.tools_alerts_rules)) and hasClickAction()).onFirst().performClick()
        expect("Alerts 0")
        composeRule.onAllNodes(hasContentDescription("Back") and hasClickAction()).onFirst().performClick()
        expect("Tools")
        back(); expect("Hosts")
    }

    @Test fun selectionPopupsAndSearchCloseBeforeTheScreen() {
        composeRule.onAllNodes(hasText(HOST)).onFirst().performTouchInput { longClick() }
        await("the host is selected") { vm.selectedServerIdsForBulk.isNotEmpty() }
        back()
        await("the selection is cleared") { !vm.isMultiSelectMode && vm.selectedServerIdsForBulk.isEmpty() }
        expect("Hosts")

        tab("Files")
        tab("SFTP")
        expect("Files 1")
        ui { vm.openAlertsPopup() }
        back()
        await("the Alerts popup is closed") { !vm.showAlertsPopup }
        expect("Files 1")

        // Folders the user went down are climbed first, and never past the one they came in on.
        openFolder("/etc")
        openFolder("/etc/ssh")
        composeRule.onNodeWithTag("sftp.toolbar.more").performClick()
        await("the toolbar's menu") { shows(hasTestTag("sftp.toolbar.search")) }
        composeRule.onNodeWithTag("sftp.toolbar.search").performScrollTo().performClick()
        await("the search field") { vm.sftpSearchActive }
        composeRule.onAllNodes(hasSetTextAction()).onFirst().performClick()
        repeat(2) { if (vm.sftpSearchActive) back() } // the keyboard first, when it is up
        await("the search is closed") { !vm.sftpSearchActive }
        assertEquals("/etc/ssh", vm.sftpPath)
        back()
        await("up to the folder opened first") { vm.sftpPath == "/etc" && !vm.sftpLoading }
        expect("Files 1")

        ui { vm.openSftpFileForEdit(SftpFile("hostname", isDirectory = false, size = 1, modDate = "")) }
        await("the editor", 20_000) { vm.edittingSftpFile != null }
        back()
        await("the editor is closed") { vm.edittingSftpFile == null }
        expect("Files 1")
        assertEquals("/etc", vm.sftpPath)

        back(); expect("Files 0")
        back(); expect("Hosts")
    }

    @Test fun rotationAnOfflineHostAndTheLockScreenNeverMoveTheUser() {
        val second = addSecondHost()
        ui { vm.selectedServerId = second }
        tab("Monitor")
        tab("Processes")
        await("Processes") { where() == "Monitor 1" || vm.activeMonitorTab > 0 }
        val place = where()
        val places = vm.screenHistory

        fun rotateThereAndBack(after: String) {
            for (orientation in listOf(Configuration.ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_PORTRAIT)) {
                turn(orientation)
                composeRule.waitForIdle()
                assertUnmoved(after, place, places, second)
            }
        }
        rotateThereAndBack("rotation")
        // The host answers, so an automatic check would bring it back online while this looks.
        ui { vm.setAutoRefresh(second, false) }
        await("no automatic checks") { vm.servers.value.single { it.id == second }.let { !it.autoRefresh && it.status == "online" } }
        runBlocking { repository.updateConnectionState(second, "offline", 0, 0) }
        await("the host is offline") { vm.servers.value.single { it.id == second }.status == "offline" }
        composeRule.waitForIdle()
        assertUnmoved("the host going offline", place, places, second)
        rotateThereAndBack("rotation while the host is offline")
        assertEquals("offline", vm.servers.value.single { it.id == second }.status)

        ui { vm.isAppLockEnabled = true; vm.isAppLocked = true }
        await("the lock screen") { shows(hasText(composeRule.activity.getString(R.string.unlock))) }
        composeRule.waitForIdle()
        assertTrue("the app is still locked", vm.isAppLockEnabled && vm.isAppLocked)
        sendBack()
        await("Back on the lock screen leaves the app") { !composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        assertFalse(composeRule.activity.isFinishing)
        DeviceShell.run("am start -W -n ${composeRule.activity.packageName}/${MainActivity::class.java.name}")
        await("the app is back") { composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        assertTrue("coming back does not unlock the app", vm.isAppLockEnabled && vm.isAppLocked)
        ui { vm.isAppLocked = false; vm.isAppLockEnabled = false }
        composeRule.waitForIdle()
        assertUnmoved("the lock screen", place, places, second)

        // Its host deleted, the screen shows one that exists, and Back goes on as before.
        ui { vm.deleteServer(vm.servers.value.single { it.id == second }) }
        await("another host") { vm.selectedServerId == hostId }
        assertEquals(place, where())
        back(); expect("Monitor 0")
        back(); expect("Hosts")
    }

    @Test fun aTerminalAsksThenGoesBackAndLeavingTheAppAsksToo() {
        tab("Monitor")
        ui { vm.connectTerminal(); vm.navigateTo(Screen.Shell) }
        await("a live terminal", 40_000) {
            if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true)
            !vm.isTerminalConnecting && vm.currentSession?.isConnected == true
        }
        val session = checkNotNull(vm.currentSession)
        assertTrue("the terminal opens with its keyboard", closeKeyboard())
        back()
        await("the leave question") { vm.showDisconnectTerminalDialog }
        back()
        await("Back closes the question") { !vm.showDisconnectTerminalDialog }
        expect("Term")
        closeKeyboard()
        back()
        await("the leave question again") { vm.showDisconnectTerminalDialog }
        ui { vm.completeTerminalNavigation(disconnect = false) }
        // A status change behind the user's back.
        ui { session.reconnecting = true; session.isConnected = false }
        composeRule.waitForIdle()
        expect("Term")
        ui { session.reconnecting = false; session.isConnected = true }
        closeKeyboard()
        back()
        expect("Monitor 0")
        assertEquals("the session runs on", true, vm.activeSessions.any { it.id == session.id })
        back(); expect("Hosts")

        repeat(2) { back(settle = false) }
        await("leaving with a live session asks") { shows(hasText("Exit OmniTerm?")) }
        back()
        await("Back closes that question") { composeRule.onAllNodes(hasText("Exit OmniTerm?")).fetchSemanticsNodes().isEmpty() }
        assertFalse(composeRule.activity.isFinishing)
        assertEquals("the session runs on", true, vm.activeSessions.any { it.id == session.id })
    }

    /** From a launcher shortcut or a notification: one step, and Back returns to what was open. */
    @Test fun aShortcutOrNotificationIsOneStep() {
        val main = "-n ${composeRule.activity.packageName}/${MainActivity::class.java.name} -f 0x20000000"
        tab("Monitor")
        DeviceShell.run("am start -W -a com.jetsetslow.omniterm.action.NETWORK_TOOLS $main")
        await("Network Tools") { vm.currentScreen == Screen.Network }
        back(); expect("Monitor 0")
        DeviceShell.run("am start -W -d omniterm://notification/transfers $main")
        expect("Files 3")
        back(); expect("Monitor 0")
        DeviceShell.run("am start -W -d omniterm://notification/alerts $main")
        await("the Alerts popup") { vm.showAlertsPopup }
        back()
        await("the Alerts popup is closed") { !vm.showAlertsPopup }
        expect("Monitor 0")
        back(); expect("Hosts")
    }

    private fun where(): String = when (vm.currentScreen) {
        Screen.Servers -> "Hosts"
        Screen.Monitor -> "Monitor ${vm.activeMonitorTab}"
        Screen.SFTP -> "Files ${vm.activeSftpTab}"
        Screen.Shell -> "Term"
        Screen.Alerts -> "Alerts ${vm.activeAlertsTab}"
        else -> vm.currentScreen.name
    }

    private fun expect(place: String) {
        runCatching { await(place) { where() == place } }
        assertEquals(place, where())
        composeRule.waitForIdle()
    }

    private fun assertUnmoved(after: String, place: String, places: List<Screen>, host: Int) {
        assertEquals("$after moved the user", place, where())
        assertEquals("$after changed what Back returns to", places, vm.screenHistory)
        assertEquals("$after changed the host", host, vm.selectedServerId)
    }

    /** One system Back; [settle] also lets the slide between two screens finish. */
    private fun back(settle: Boolean = true) {
        composeRule.waitForIdle()
        sendBack()
        if (settle) Thread.sleep(500)
        composeRule.waitForIdle()
    }

    private fun sendBack() {
        if (gestures) {
            val decor = composeRule.activity.window.decorView
            EdgeSwipe(decor.height / 2f).committed(decor.width.toFloat())
        } else {
            DeviceShell.run("input keyevent KEYCODE_BACK")
        }
    }

    /**
     * An open keyboard takes the first Back: it closes, and the terminal neither asks nor moves.
     * Returns whether one was open; the terminal raises its own, also after a dialog closes.
     */
    private fun closeKeyboard(): Boolean {
        val opened = runCatching { await("the keyboard", 5_000) { keyboardShown() } }.isSuccess
        if (!opened) return false
        back()
        await("Back closes the keyboard") { !keyboardShown() }
        assertFalse("Back closed the keyboard and also asked to leave", vm.showDisconnectTerminalDialog)
        assertEquals("Term", where())
        return true
    }

    private fun keyboardShown() = composeRule.runOnUiThread {
        ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    /**
     * Turns the screen and waits for the turn to end: Android cancels a swipe that is under way
     * while the screen still turns, so a Back sent then never reaches the app.
     */
    private fun turn(orientation: Int) {
        turnScreen(orientation) {
            val requested = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            ui { composeRule.activity.requestedOrientation = requested }
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(500, 10_000)
    }

    /** Taps a tab, in the bottom bar or in a screen's own row. */
    private fun tab(label: String) {
        val selectable = SemanticsMatcher("a tab") { SemanticsProperties.Selected in it.config }
        composeRule.onAllNodes(hasText(label) and selectable and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
    }

    private fun openFolder(path: String) {
        ui { vm.loadSftp(path) }
        await(path, 20_000) { vm.sftpPath == path && !vm.sftpLoading }
    }

    private fun shows(matcher: SemanticsMatcher) = composeRule.showsNode(matcher)

    private fun ui(action: () -> Unit) = composeRule.runOnUiThread(action)

    private fun await(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) =
        composeRule.waitUntil("waiting for $what", timeoutMs, condition)

    private fun addSecondHost(): Int {
        val id = runBlocking { repository.insertServer(vm.servers.value.single { it.id == hostId }.copy(id = 0, name = SECOND)).toInt() }
        await("the second host") { vm.servers.value.any { it.id == id && vm.isPickableHost(it) } }
        return id
    }

    private suspend fun removeSecondHost() =
        repository.getAllServers().filter { it.name == SECOND }.forEach { repository.deleteServerAndDependents(it.id) }

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val SECOND = "E2E Back Fixture"
    }
}

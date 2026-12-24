package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.HOST_BAR_NAME_TAG
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.screenHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/**
 * System Back over the real app screen (owner, 2026-12-21: "Back from any screen should go back to
 * its prev screen if any"), and what must never move the user: the lock screen, a host going
 * offline.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
class BackNavigationRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private val alpha = ServerEntity(name = "alpha-host", host = "alpha.invalid", username = "fixture")

    private suspend fun HostsScreen.does(action: HostsScreen.() -> Unit) {
        withContext(main) { action() }
        settle()
    }

    private fun HostsScreen.pressBack() {
        compose.runOnUiThread { back.onBackPressed() }
        settle()
    }

    /** Past the slide between two screens. */
    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test
    fun systemBackReturnsThroughScreensAndSubTabsThenOffersToExit() = withHostsScreen(compose, alpha, RecordingShellTransport()) {
        does { model.navigateTo(Screen.Tools) }
        does { model.navigateTo(Screen.Alerts) }
        // Assigned directly, as a tap on a sub-tab does: the screen's observer adds the step.
        does { model.activeAlertsTab = 1 }
        pressBack()
        assertEquals(Screen.Alerts to 0, model.currentScreen to model.activeAlertsTab)
        pressBack()
        assertEquals(Screen.Tools, model.currentScreen)
        pressBack()
        assertEquals(Screen.Servers, model.currentScreen)
        assertNull("still going back, not leaving", ShadowToast.getLatestToast())
        pressBack()
        assertEquals(Screen.Servers, model.currentScreen)
        assertNotNull("Back on Hosts offers to exit", ShadowToast.getLatestToast())
    }

    @Test
    fun theLockScreenKeepsThePlaceAndTheScrollPosition() = withHostsScreen(compose, alpha, RecordingShellTransport()) {
        does { model.navigateTo(Screen.Tools) }
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(3)
        settle()
        val scrolled = scrollPosition()
        assertTrue("Tools did not scroll", scrolled > 0f)
        val places = model.screenHistory

        does { model.isAppLockEnabled = true; model.isAppLocked = true }
        repeat(2) { pressBack() }
        assertEquals("Back on the lock screen moved the app behind it", places, model.screenHistory)
        assertNull("Back on the lock screen started the exit flow", ShadowToast.getLatestToast())

        does { model.isAppLocked = false }
        assertEquals(Screen.Tools, model.currentScreen)
        assertEquals("the list went back to the top", scrolled, scrollPosition())
    }

    private fun scrollPosition(): Float = compose.onAllNodes(hasScrollToIndexAction()).onFirst()
        .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    /** Monitor and Files showed the first online host as soon as a check found theirs offline. */
    @Test
    fun aHostGoingOfflineNeverMovesTheUserToAnotherHost() = withTwoHosts { betaId, repository ->
        for (screen in listOf(Screen.Monitor, Screen.SFTP)) {
            does { model.selectedServerId = betaId; model.activeSftpTab = 1; model.navigateTo(screen) }
            assertEquals("beta-host", shownHost())
            val places = model.screenHistory
            withContext(Dispatchers.IO) { repository.updateConnectionState(betaId, "offline", 0, 0) }
            waitWhileOnMain(main, 10_000) { model.servers.value.single { it.id == betaId }.status != "offline" }
            settle()
            assertEquals("$screen moved to another host", betaId, model.selectedServerId)
            assertEquals("beta-host", shownHost())
            assertEquals(places, model.screenHistory)
            withContext(Dispatchers.IO) { repository.updateConnectionState(betaId, "online", 100, 1) }
            waitWhileOnMain(main, 10_000) { model.servers.value.single { it.id == betaId }.status != "online" }
        }
    }

    /**
     * After a restart the saved hosts are read while the first screen is drawn. Files took "none
     * drawn yet" for "no host", and left SFTP for Bookmarks.
     */
    @Test
    fun hostsReadWhileTheScreenIsDrawnAreNeverReportedAsNone() {
        val reported = mutableListOf<String?>()
        withHostsScreen(compose, alpha, RecordingShellTransport(), content = { model ->
            val hosts = remember { mutableStateOf(emptyList<ServerEntity>()) }
            // Runs after this first drawing and before the effect of screenHost, as the database's answer can.
            DisposableEffect(Unit) {
                hosts.value = model.servers.value.map { it.copy(status = "online") }
                onDispose {}
            }
            Text(screenHost(model, onlineOnly = true, savedHosts = hosts) { reported += it?.name }?.name ?: "none")
        }) {
            settle()
            assertEquals(listOf<String?>("alpha-host"), reported)
        }
    }

    /** The screen of a deleted host shows one that exists, and Back still returns to where the user was. */
    @Test
    fun backFromADeletedHostsScreenReturnsToThePreviousScreen() = withTwoHosts { betaId, _ ->
        does { model.selectedServerId = betaId; model.navigateTo(Screen.Monitor) }
        does { model.navigateTo(Screen.Tools) }
        does { model.deleteServer(model.servers.value.single { it.id == betaId }) }
        waitWhileOnMain(main, 10_000) { model.servers.value.any { it.id == betaId } }
        pressBack()
        assertEquals(Screen.Monitor, model.currentScreen)
        compose.waitUntil(10_000) { model.selectedServerId == hostId }
        assertEquals("alpha-host", shownHost())
        pressBack()
        assertEquals(Screen.Servers, model.currentScreen)
    }

    private fun shownHost(): String {
        val bar = hasTestTag(HOST_BAR_NAME_TAG)
        compose.waitUntil(10_000) { compose.onAllNodes(bar, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        return compose.onNode(bar, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
    }

    private fun withTwoHosts(body: suspend HostsScreen.(betaId: Int, repository: AppRepository) -> Unit) {
        var betaId = 0
        withHostsScreen(
            compose,
            alpha,
            RecordingShellTransport(),
            seed = { betaId = it.insertServer(alpha.copy(name = "beta-host", host = "beta.invalid")).toInt() },
        ) {
            waitWhileOnMain(main, 10_000) { model.servers.value.let { all -> all.size != 2 || all.any { it.status != "online" } } }
            // The count, not beta's card: alpha's readings make its card taller and push beta's below this small screen.
            compose.waitUntil(10_000) { compose.onAllNodesWithText("2 / 2 Online").fetchSemanticsNodes().isNotEmpty() }
            body(betaId, AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())))
        }
    }
}

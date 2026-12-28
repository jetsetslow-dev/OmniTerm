package com.jetsetslow.omniterm

import android.content.Intent
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.incoming.LaunchProof
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TerminalConnectionState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Another app can start MainActivity with a saved host's number: OmniTerm connects only for its own shortcuts and widgets. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class UnprovenLaunchRobolectricTest {
    @get:Rule val compose = createEmptyComposeRule()
    // The host's password is encrypted at rest (SecretStore), which needs a keystore.
    @get:Rule val keyStore = TestAndroidKeyStore()

    private lateinit var app: MainActivityHarness
    private var hostId = 0

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        app = MainActivityHarness()
        hostId = runBlocking {
            // Nothing listens on port 1: a connection attempt ends at once.
            app.repository.insertServer(ServerEntity(name = "nas", host = "127.0.0.1", port = 1, username = "admin", authPassword = "pw")).toInt()
        }
    }

    @After
    fun tearDown() {
        if (!::app.isInitialized) return
        app.cleanUp()
        runBlocking { app.repository.getServerById(hostId)?.let { app.repository.deleteServer(it) } }
    }

    /**
     * Whether a connection was started: Connecting, then Failed here. The selected host says nothing
     * about it, as OmniTerm selects the only saved one by itself at start.
     */
    private fun MainActivityHarness.Screen.connectionStarted() = model.terminalConnectionState.value != TerminalConnectionState.Idle

    private fun launch(): Intent = Intent(Intent.ACTION_VIEW).putExtra("shortcut_server_id", hostId)

    @Test
    fun anotherAppsLaunchAsksAndCancelConnectsNothing() {
        val screen = app.openScreen()
        for (intent in listOf(launch(), launch().putExtra("com.jetsetslow.omniterm.extra.LAUNCH_PROOF", "guessed"))) {
            screen.controller.newIntent(intent)
            app.idleUntil("OmniTerm asks first") { screen.model.pendingUnprovenLaunch != null }
            assertEquals("nas", screen.model.pendingUnprovenLaunch!!.name)
            assertFalse("nothing connects before the answer", screen.connectionStarted())

            screen.model.answerUnprovenLaunch(open = false)
            app.idle()
            assertNull(screen.model.pendingUnprovenLaunch)
            assertFalse("nothing connects after Cancel", screen.connectionStarted())
            assertNotEquals(Screen.Shell, screen.model.currentScreen)
        }
    }

    @Test
    fun agreeingConnects() {
        val screen = app.openScreen()
        screen.controller.newIntent(launch())
        app.idleUntil("OmniTerm asks first") { screen.model.pendingUnprovenLaunch != null }
        screen.model.answerUnprovenLaunch(open = true)
        app.idleUntil("the host is opened") { screen.connectionStarted() && screen.model.currentScreen == Screen.Shell }
        assertNull(screen.model.pendingUnprovenLaunch)
    }

    @Test
    fun ourOwnShortcutConnectsWithoutAQuestion() {
        val screen = app.openScreen()
        screen.controller.newIntent(LaunchProof.addTo(app.application, launch()))
        app.idleUntil("the host is opened") { screen.connectionStarted() && screen.model.currentScreen == Screen.Shell }
        assertNull(screen.model.pendingUnprovenLaunch)
    }
}

package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.KEEP_ALIVE_PROMPT_SETTING
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/**
 * "Keep sessions active in background?" is asked once, and its answer kept with the app's settings
 * (owner, 2026-11-22). It came back each time the main screen was rebuilt: answered on one screen,
 * asked again on the next.
 *
 * Keep-alive is on and a session is open, and the phone has granted neither notifications nor the
 * battery-optimization exemption: the situation in which it is asked.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class KeepAlivePromptRobolectricTest {

    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    private lateinit var app: MainActivityHarness

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        app = MainActivityHarness()
        app.setting("background_keep_alive", "true")
        app.setting("app_lock_enabled", "false")
        TerminalSessionManager.clearAll()
        TerminalSessionManager.activeSessions.add(ShellSession(1, "Keep-alive fixture", IdleShell(), TerminalEmulator(80, 24)))
    }

    @After
    fun tearDown() {
        if (::app.isInitialized) {
            app.cleanUp()
            runBlocking { app.repository.deleteSetting(KEEP_ALIVE_PROMPT_SETTING) }
        }
        TerminalSessionManager.clearAll()
    }

    @Test
    fun notNowIsKeptAcrossARotationAndANewScreen() {
        val screen = app.openScreen()
        assertTrue("asked while keep-alive is on and a session runs", asked())
        compose.onNodeWithText("Not now").performClick()
        compose.waitForIdle()
        assertFalse("answered", asked())

        val rotated = screen.rotate()
        compose.waitForIdle()
        assertFalse("not asked again after a rotation", asked())

        rotated.exitByUser()
        app.openScreen()
        compose.waitForIdle()
        assertFalse("not asked again on a new screen", asked())
    }

    @Test
    fun grantPermissionsIsKeptOnANewScreen() {
        val screen = app.openScreen()
        assertTrue(asked())
        compose.onNodeWithText("Grant Permissions").performClick()
        compose.waitForIdle()
        assertFalse("answered", asked())

        screen.exitByUser()
        app.openScreen()
        compose.waitForIdle()
        assertFalse("not asked again on a new screen", asked())
    }

    private fun asked(): Boolean {
        compose.waitForIdle()
        return compose.onAllNodesWithText(QUESTION).fetchSemanticsNodes().isNotEmpty()
    }

    private companion object {
        const val QUESTION = "Keep sessions active in background?"
    }
}

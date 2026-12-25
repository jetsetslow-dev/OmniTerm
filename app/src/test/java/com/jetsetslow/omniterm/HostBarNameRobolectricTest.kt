package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HOST_BAR_NAME_TAG
import com.jetsetslow.omniterm.ui.MonitorScreen
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.onNodeWithContentDescription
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
import java.util.concurrent.Executors

/**
 * The host bar over Monitor, Term, Files and Containers names the host in full on a narrow phone
 * (360 dp) at 130% text (owner, 2026-12-14, v0.9.320: "the bar at the top which shows the server
 * name with tunnel is truncated making it difficult to see which server we're on esp on monitor
 * mode"). The name had to share one line with the tunnel badge, user@host and Monitor's controls,
 * and got what they left. Now it has the first line to itself and wraps onto the next lines rather
 * than being cut.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class HostBarNameRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** Monitor's bar: the health score before the name, Reboot after it, "Updated" under it. */
    @Test
    fun monitorsBarShowsTheWholeNameAt360dpAnd130Percent() = withScreen(NAME, terminal = false) { layout ->
        assertFalse("the name is cut", layout.isLineEllipsized(0))
    }

    /** Term's bar: TERM before the name, CURRENT and the chevron after it. */
    @Test
    fun termsBarShowsTheWholeNameAt360dpAnd130Percent() = withScreen(NAME, terminal = true) { layout ->
        assertFalse("the name is cut", layout.isLineEllipsized(0))
    }

    /** A name too long for one line wraps instead of being cut; a screen reader still hears all of it. */
    @Test
    fun aNameTooLongForItsLineWrapsInsteadOfBeingCut() = withScreen(LONG_NAME, terminal = false) { layout ->
        assertTrue(layout.lineCount > 1)
        assertFalse((0 until layout.lineCount).any { layout.isLineEllipsized(it) })
        assertEquals(LONG_NAME, layout.layoutInput.text.text)
    }

    /** Names have no length limit, so the bar stops at three lines and says the rest is cut. */
    @Test
    fun aVeryLongNameStopsAtThreeLines() = withScreen(LONG_NAME.repeat(6), terminal = false) { layout ->
        assertEquals(3, layout.lineCount)
        assertTrue(layout.isLineEllipsized(2))
    }

    /** 320 dp: beside Reboot and Shut down the name took two lines, so those go under the picker. */
    @Test
    fun atNarrowWidthMonitorsPowerButtonsLeaveTheNameItsLine() = withScreen(SHORT_NAME, terminal = false, width = 320, fontScale = 1f) { layout ->
        assertEquals("the name is one line", 1, layout.lineCount)
        assertTrue("the power buttons are not under the name", rebootTop() >= nameBounds().bottom)
    }

    /** 320 dp at text 2.0 showed "E2E …": the name is whole. */
    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp")
    fun atNarrowWidthAndTwiceTheTextTheNameIsWhole() = withScreen(SHORT_NAME, terminal = false, width = 320, fontScale = 2f) { layout ->
        assertFalse("the name is cut", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
        assertEquals("a low screen gives the name one line", 1, layout.lineCount)
        compose.onNodeWithContentDescription("Reboot host").assertExists()
        compose.onNodeWithContentDescription("Shut down host").assertExists()
    }

    /** At 411 dp and normal text the buttons stay beside the name. */
    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp")
    fun atFullWidthThePowerButtonsStayBesideTheName() = withScreen(SHORT_NAME, terminal = false, width = 411, fontScale = 1f) { layout ->
        assertEquals(1, layout.lineCount)
        assertTrue("the power buttons moved under the name", rebootTop() < nameBounds().bottom)
    }

    private fun nameBounds() = compose.onNodeWithTag(HOST_BAR_NAME_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun rebootTop() = compose.onNodeWithContentDescription("Reboot host").fetchSemanticsNode().boundsInRoot.top

    private fun withScreen(
        name: String,
        terminal: Boolean,
        width: Int = 360,
        fontScale: Float = 1.3f,
        check: (TextLayoutResult) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingShellTransport()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val id = AppRepository(db).insertServer(ServerEntity(name = name, host = "bar.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("bar", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id && it.status == "online" } }
            withContext(main) { model.selectedServerId = id }
            if (terminal) {
                withContext(main) { model.connectTerminal() }
                withTimeout(10_000) { transport.shells.receive() }
                waitWhileOnMain(main, 10_000) { model.currentSession?.isConnected != true }
            }
            compose.setContent {
                val density = LocalDensity.current
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                        LocalDensity provides Density(density.density, fontScale = fontScale),
                    ) {
                        Box(Modifier.width(width.dp).height(720.dp)) {
                            if (terminal) ShellScreen(model) else MonitorScreen(model)
                        }
                    }
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag(HOST_BAR_NAME_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag(HOST_BAR_NAME_TAG, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            check(layouts.single())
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

    private companion object {
        /** Fourteen characters: a common host name length, too long for the old shared line. */
        const val NAME = "nas-tailscale1"
        const val SHORT_NAME = "E2E docker host"
        const val LONG_NAME = "prod-database-primary-eu-west-1"
    }
}

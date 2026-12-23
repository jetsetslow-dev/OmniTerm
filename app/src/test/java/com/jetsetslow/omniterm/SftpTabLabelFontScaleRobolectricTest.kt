package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FullScreenEditorHost
import com.jetsetslow.omniterm.ui.LocalFullScreenEditorHost
import com.jetsetslow.omniterm.ui.SftpScreen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * At 360 dp and font scale 2.0 the Bookmarks tab label stays on one line: the row gives it the
 * width it needs instead of breaking its last letter onto a second line (or cutting it).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class SftpTabLabelFontScaleRobolectricTest {

    @get:Rule val compose = createComposeRule()

    private val fontScale = mutableFloatStateOf(2f)

    @Test
    fun bookmarksTabLabelStaysOnOneLineAtFontScale2() = withSftpScreenAtFontScale(2f) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Bookmarks").fetchSemanticsNode().config[
            SemanticsActions.GetTextLayoutResult,
        ].action?.invoke(layouts)
        val layout = layouts.single()
        assertEquals(
            "the Bookmarks label keeps every letter on one line " +
                "(lines=${(0 until layout.lineCount).map { layout.getLineStart(it)..layout.getLineEnd(it) }})",
            1,
            layout.lineCount,
        )
    }

    @Test
    fun tabsHaveEqualWidthAndFillTheRowAtFontScale1() = withSftpScreenAtFontScale(1f) {
        val rootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        val tabs = listOf("Bookmarks", "SFTP", "Shares", "Transfers").map {
            compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot
        }
        val width = tabs.first().width
        assertTrue("the four tabs have equal width: $tabs", tabs.all { abs(it.width - width) <= 2f })
        assertTrue("the first tab starts at the row's start: ${tabs.first()}", abs(tabs.first().left) <= 2f)
        for (index in 1 until tabs.size) {
            assertTrue(
                "tab $index follows tab ${index - 1} with no gap: $tabs",
                abs(tabs[index].left - tabs[index - 1].right) <= 2f,
            )
        }
        assertTrue(
            "the last tab ends at the row's end ($rootWidth): ${tabs.last()}",
            abs(tabs.last().right - rootWidth) <= 2f,
        )
    }

    @Test
    fun lastTabCanBeScrolledToAtFontScale2() = withSftpScreenAtFontScale(2f) {
        compose.onNodeWithText("Bookmarks").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val rootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        val transfers = compose.onNodeWithText("Transfers").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "the Transfers tab is fully on screen after scrolling the row: $transfers of $rootWidth",
            transfers.left >= -2f && transfers.right <= rootWidth + 2f,
        )
        compose.onNodeWithText("Transfers").assertIsDisplayed()
    }

    @Test
    fun tabLabelsStayApartAtFontScale2() = withSftpScreenAtFontScale(2f) {
        val labels = listOf("Bookmarks", "SFTP", "Shares", "Transfers").map {
            // The row measures a second copy of its tabs that is never placed.
            val node = compose.onAllNodesWithText(it, useUnmergedTree = true).fetchSemanticsNodes().single { node -> node.layoutInfo.isPlaced }
            node.positionInRoot.x..node.positionInRoot.x + node.size.width
        }
        val gaps = labels.zipWithNext { a, b -> b.start - a.endInclusive }
        assertTrue("the labels do not run together: gaps=$gaps", gaps.all { it >= 16f })
    }

    private fun withSftpScreenAtFontScale(scale: Float, block: () -> Unit) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        fontScale.floatValue = scale
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val model = runBlocking {
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
                val created = withContext(main) { AppViewModel(application, IdleTransport()) }
                store.put("sftp-tab-label", created)
                created
            }
            compose.setContent {
                val density = LocalDensity.current
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                        LocalLifecycleOwner provides AnyThreadLifecycle,
                        LocalDensity provides Density(density.density, fontScale = fontScale.floatValue),
                    ) {
                        Box(Modifier.width(360.dp).height(760.dp)) { SftpScreen(model) }
                    }
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Bookmarks", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            block()
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) {
                        AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()).clearAllTables()
                    }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    private class IdleTransport : SshTransport {
        override fun forgetCredentials(creds: SshCredentials) = Unit
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String = ""
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("no terminal is opened here")
    }
}

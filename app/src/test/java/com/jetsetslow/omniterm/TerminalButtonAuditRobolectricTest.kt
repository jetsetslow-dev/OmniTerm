package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalInputQueue
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
 * Button-audit states on the real Term screen: quick connect keeps its proxy section collapsed
 * behind one summary row until opened, and the chosen type stays named on that row.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalButtonAuditRobolectricTest {

    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun quickConnectProxyStaysCollapsedUntilItsRowIsOpened() = withTerminal { model, _, main ->
        withContext(main) {
            model.updateLicenseEntitlement(enabled = false, unlocked = false)
            model.quickConnectSheetOpen = true
        }
        composeRule.waitForIdle()
        assertTrue("auth chips stay visible", texts("SSH key").isNotEmpty() && texts("Profile").isNotEmpty())
        composeRule.onNodeWithText("Proxy / jump host: None").assertExists()
        assertTrue("proxy chips start collapsed", texts("SOCKS5").isEmpty())
        assertTrue("proxy fields start collapsed", texts("Proxy host").isEmpty())
        composeRule.onNodeWithTag("quickConnect.proxy.toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("SOCKS5").performScrollTo().assertExists()
        composeRule.onNodeWithText("SOCKS5").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Proxy host").assertExists()
        composeRule.onNodeWithTag("quickConnect.proxy.toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Proxy / jump host: SOCKS5").assertExists()
        assertTrue("proxy chips collapse again", texts("SOCKS5").isEmpty())
        assertTrue("proxy fields collapse again", texts("Proxy host").isEmpty())
    }

    private fun texts(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes()

    private fun withTerminal(
        body: suspend (AppViewModel, ShellSession, CoroutineDispatcher) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("buttons", model)
            val shell = withContext(main) {
                ShellSession(0, HOST, TypingFixtureTransport(), TerminalEmulator()).apply {
                    terminalInputQueue = TerminalInputQueue()
                    unsavedHost = ServerEntity(name = HOST, host = "buttons.invalid", username = "fixture")
                    TerminalSessionManager.addSession(this)
                    model.currentSessionId = id
                }
            }
            composeRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ShellScreen(model) }
                }
            }
            composeRule.waitForIdle()
            body(model, shell, main)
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
        const val HOST = "Fixture host"
    }
}

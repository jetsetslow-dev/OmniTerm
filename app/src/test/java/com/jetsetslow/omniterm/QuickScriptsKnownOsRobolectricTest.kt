package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.QuickScriptsMonitorTab
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
 * Monitor → Scripts reads a host's OS from the live reading, or from what the last probe knew when
 * no reading is live: a Linux script stays visible on an unprobed host whose OS was detected, and
 * an unknown OS says that some scripts are hidden for that reason.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class QuickScriptsKnownOsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aLinuxScriptStaysVisibleWhenTheLastProbeKnewTheOsButNoReadingIsLive() = withScripts(osProbe = "Linux") { model, server ->
        assertNull("the metrics probe failed, so no reading is live", model.hostMetricsById[server.id])
        assertEquals("the OS from the last probe", "Linux", model.knownOs(server))
        compose.setContent { MyApplicationTheme { CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { QuickScriptsMonitorTab(model, server) } } }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("X Linux fixture").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun anUnknownOsSaysWhySomeScriptsAreHidden() = withScripts(osProbe = "") { model, server ->
        assertEquals("nothing identified the OS", "", model.knownOs(server))
        compose.setContent { MyApplicationTheme { CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { QuickScriptsMonitorTab(model, server) } } }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Some scripts are hidden until this host's OS is known.").fetchSemanticsNodes().isNotEmpty()
        }
    }

    /**
     * Saves one host and one Linux quick script, runs a manual probe whose OS answer is [osProbe]
     * (its metrics always fail, so no live reading lands), then runs [body] with the screen state.
     */
    private fun withScripts(
        osProbe: String,
        body: suspend (AppViewModel, ServerEntity) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val transport = QuietHosts().apply {
                execHook = { command ->
                    when (command) {
                        RemoteCommands.OS_PROBE -> osProbe
                        else -> "SSH Error: command timed out"
                    }
                }
            }
            // Port 1 refuses at once, so the configured SSH route is tried without a real network wait.
            val id = repository.insertServer(
                ServerEntity(name = "script fixture", host = "127.0.0.1", port = 1, username = "fixture", autoRefresh = false),
            ).toInt()
            repository.insertScript(
                QuickScriptEntity(
                    emoji = "X", name = "Linux fixture", command = "true", color = "cyan",
                    category = "General", targetOs = "Linux", availableForQuick = true,
                ),
            )
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            withContext(main) { model.refreshServer(id) }
            waitWhileOnMain(main, 15_000) { !model.probedServerIds.containsKey(id) }
            val server = withContext(Dispatchers.IO) { repository.getServerById(id)!! }
            body(model, server)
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
}

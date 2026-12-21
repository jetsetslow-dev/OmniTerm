package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.NetworkToolView
import com.jetsetslow.omniterm.ui.ServersMainView
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.TunnelsTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
 * Port forwards belong to one host, so they are reachable from that host: the Network tools tab is
 * named for them, the host's actions open the same list, and the list holds only that host's
 * forwards.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@OptIn(ExperimentalCoroutinesApi::class)
class PortForwardsPlacementRobolectricTest {

    @get:Rule val compose = createComposeRule()

    private lateinit var main: ExecutorCoroutineDispatcher

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun theNetworkToolsTabIsNamedPortForwards() = withModel { model, _, _ ->
        withContext(main) { model.activeNetworkTab = 8 }
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { NetworkToolView(model) }
            }
        }
        compose.waitForIdle()
        assertTrue("the tab is named Port forwards", nodes("Port forwards").isNotEmpty())
        assertTrue("the old tab name is gone", nodes("Tunnels").isEmpty())
    }

    @Test
    fun theHostActionsSheetOpensThatHostsPortForwards() = withModel { model, host, _ ->
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ServersMainView(model) }
            }
        }
        compose.waitUntil(10_000) { tagNodes("server.actions.$host").isNotEmpty() }
        compose.onNodeWithTag("server.actions.$host").performClick()
        compose.waitUntil(10_000) { tagNodes("hosts.port_forwards").isNotEmpty() }
        compose.onNodeWithTag("hosts.port_forwards").performScrollTo().performClick()
        compose.waitUntil(10_000) { model.portForwardsPopupServerId == host }
    }

    @Test
    fun theHostsPortForwardsListShowsOnlyThatHostsForwards() = withModel { model, host, _ ->
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    TunnelsTab(model, hostFilter = host)
                }
            }
        }
        compose.waitUntil(10_000) { nodes("Alpha forward").isNotEmpty() }
        assertTrue("only this host's forwards", nodes("Beta forward").isEmpty())
    }

    private fun nodes(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes()

    private fun tagNodes(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes()

    private fun withModel(block: suspend (AppViewModel, Int, Int) -> Unit) = runBlocking {
        TerminalSessionManager.clearAll()
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            val repository = AppRepository(db)
            val alpha = repository.insertServer(
                ServerEntity(name = "Alpha host", host = "alpha.invalid", username = "fixture"),
            ).toInt()
            val beta = repository.insertServer(
                ServerEntity(name = "Beta host", host = "beta.invalid", username = "fixture"),
            ).toInt()
            repository.insertPortForward(
                PortForwardEntity(serverId = alpha, name = "Alpha forward", bindPort = 19001, destHost = "alpha-db.invalid", destPort = 5432),
            )
            repository.insertPortForward(
                PortForwardEntity(serverId = beta, name = "Beta forward", bindPort = 19002, destHost = "beta-web.invalid", destPort = 80),
            )
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) {
                model.servers.value.count { it.id == alpha || it.id == beta } < 2
            }
            // portForwards is shared WhileSubscribed; load it before the screen collects it.
            withTimeout(10_000) { model.portForwards.first { it.isNotEmpty() } }
            block(model, alpha, beta)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}

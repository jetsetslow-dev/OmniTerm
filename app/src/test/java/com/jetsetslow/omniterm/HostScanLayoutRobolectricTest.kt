package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.LanNetwork
import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.PingEvent
import com.jetsetslow.omniterm.data.PortProbe
import com.jetsetslow.omniterm.data.SnmpDiscoveryEngine
import com.jetsetslow.omniterm.data.SnmpDiscoverySession
import com.jetsetslow.omniterm.data.SnmpSystem
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.NetworkToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
 * On a phone-sized screen with Host Scan's advanced options open, Scan and every device found stay
 * reachable by scrolling. The tab was a fixed column whose results list took what was left, so the
 * options pushed Scan below the screen and left the results no room at all (2026-11-23, on device).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
@OptIn(ExperimentalCoroutinesApi::class)
class HostScanLayoutRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()
    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private object Quiet : PingEngine {
        override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?): Flow<PingEvent> = emptyFlow()
        override suspend fun reachable(target: String, timeoutMs: Int) = target == FOUND
    }

    private object NoSnmp : SnmpDiscoveryEngine {
        override fun openDiscovery(timeoutMs: Long) = object : SnmpDiscoverySession {
            override fun publicSystem(host: String, port: Int): SnmpSystem? = null
            override fun engineId(host: String, port: Int): ByteArray? = null
            override fun close() = Unit
        }
    }

    @Test
    fun withAdvancedOptionsOpenScanAndTheDevicesFoundStayReachable() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        try {
            val model = runBlocking {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                withContext(main) {
                    AppViewModel(application).also {
                        store.put("layout", it)
                        it.pingEngine = Quiet
                        it.portProbe = PortProbe { _, _, _ -> false }
                        it.snmpDiscovery = NoSnmp
                        it.lanLinks = { listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "192.0.2.9", 29, active = true)) }
                        it.activeNetworkTab = 0
                    }
                }
            }
            composeRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { NetworkToolView(model) }
                }
            }
            composeRule.onNodeWithTag("hostScan.advanced").performClick()
            composeRule.waitUntil(5_000) { composeRule.onAllNodes(hasTestTag("hostScan.port.proxmox")).fetchSemanticsNodes().isNotEmpty() }

            composeRule.onNodeWithTag("hostScan.scan").performScrollTo().assertIsDisplayed().performClick()
            composeRule.waitUntil(20_000) {
                runBlocking { withContext(main) { !model.isLanScanInProgress && model.hostScanResults.isNotEmpty() } }
            }
            composeRule.onNodeWithTag("hostScan.list").performScrollToNode(hasTestTag("hostScan.result"))
            composeRule.onNodeWithTag("hostScan.result").assertIsDisplayed()
            composeRule.onNodeWithTag("hostScan.list").performScrollToNode(hasTestTag("hostScan.host.$FOUND"))
            composeRule.onNodeWithTag("hostScan.host.$FOUND", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            runBlocking {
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

    private companion object {
        const val FOUND = "192.0.2.12"
    }
}

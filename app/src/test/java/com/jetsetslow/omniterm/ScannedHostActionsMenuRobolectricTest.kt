package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
 * BT-34: the discovered-host sheet keeps the frequent actions visible (add as host, ping,
 * copy IP) and every other action is reachable from the shared grouped menu.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
@OptIn(ExperimentalCoroutinesApi::class)
class ScannedHostActionsMenuRobolectricTest {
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
        override suspend fun reachable(target: String, timeoutMs: Int) = target == HOST
    }

    private object FixtureSnmp : SnmpDiscoveryEngine {
        override fun openDiscovery(timeoutMs: Long) = object : SnmpDiscoverySession {
            override fun publicSystem(host: String, port: Int): SnmpSystem? =
                if (host == HOST) SnmpSystem("fixture agent", "fixture agent") else null
            override fun engineId(host: String, port: Int): ByteArray? = null
            override fun close() = Unit
        }
    }

    @Test
    fun frequentActionsStayVisibleAndTheRestAreInTheGroupedMenu() {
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
                        store.put("actions", it)
                        it.pingEngine = Quiet
                        it.portProbe = PortProbe { host, port, _ -> host == HOST && port in setOf(22, 8006) }
                        it.snmpDiscovery = FixtureSnmp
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
            composeRule.onNodeWithTag("hostScan.scan").performClick()
            composeRule.waitUntil(20_000) {
                runBlocking { withContext(main) { !model.isLanScanInProgress && model.hostScanResults.any { it.ip == HOST } } }
            }
            composeRule.onNodeWithTag("hostScan.host.$HOST").performClick()

            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasTestTag("hostScan.add.ssh")).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("hostScan.add.ssh").assertIsDisplayed()
            // What the scan found this host to be is offered as directly as adding it over SSH.
            composeRule.onNodeWithTag("hostScan.add.snmp").assertIsDisplayed()
            composeRule.onNodeWithTag("hostScan.add.proxmox").assertIsDisplayed()
            composeRule.onNodeWithTag("hostScan.tool.ping").assertIsDisplayed()
            // Nothing moved into the menu is shown before it is opened.
            for (tag in listOf("hostScan.tool.traceroute", "hostScan.tool.portScan", "hostScan.tool.dns")) {
                check(composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()) { "$tag is outside the menu" }
            }

            composeRule.onNodeWithTag("hostScan.more").performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasTestTag("hostScan.tool.traceroute")).fetchSemanticsNodes().isNotEmpty()
            }
            for (tag in listOf("hostScan.tool.traceroute", "hostScan.tool.portScan", "hostScan.tool.dns")) {
                composeRule.onNodeWithTag(tag).assertIsDisplayed()
            }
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
        const val HOST = "192.0.2.12"
    }
}

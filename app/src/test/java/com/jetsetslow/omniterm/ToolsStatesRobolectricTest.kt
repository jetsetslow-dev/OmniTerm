package com.jetsetslow.omniterm

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.data.AlertSubjects
import com.jetsetslow.omniterm.data.DeviceChecks
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.ui.AboutToolView
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.DeviceRuleFields
import com.jetsetslow.omniterm.ui.DnsRecord
import com.jetsetslow.omniterm.ui.NetworkToolView
import com.jetsetslow.omniterm.ui.QuickScriptsToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The Tools screens' states (audit rows ST-TO-7, ST-TO-8, ST-TO-10, ST-TO-11, ST-TO-12): a
 * device list that failed to read says so and can be retried, a refused LAN scan says why, and
 * the script and network-tool tabs say what an empty area means.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ToolsStatesRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
            }
        }
    }

    private fun model(): AppViewModel = mockk(relaxed = true) {
        every { servers } returns MutableStateFlow(emptyList())
        every { activeAlerts } returns MutableStateFlow(emptyList())
    }

    private class NetworkState(tab: Int) {
        var activeTab by mutableStateOf(tab)
        val results = mutableStateListOf<Pair<Int, String>>()
        var scanFinished by mutableStateOf(false)
        val dnsResults = mutableStateListOf<DnsRecord>()
        var dnsError by mutableStateOf<String?>(null)
        var lanOutcome by mutableStateOf<AppViewModel.LanScanOutcome?>(null)
    }

    private fun networkModel(state: NetworkState): AppViewModel = model().apply {
        every { activeNetworkTab } answers { state.activeTab }
        every { activeNetworkTab = any() } answers { state.activeTab = firstArg() }
        every { portScannerTarget } returns ""
        every { portScannerRange } returns "22"
        every { isPortScannerScanning } returns false
        every { portScannerError } returns null
        every { portScannerResults } returns state.results
        every { portScanFinished } answers { state.scanFinished }
        every { dnsLookupTarget } returns ""
        every { dnsLookupType } returns "A"
        every { isDnsLookupRunning } returns false
        every { dnsLookupError } answers { state.dnsError }
        every { dnsLookupResults } returns state.dnsResults
        every { hostScanResults } returns emptyList()
        every { isLanScanInProgress } returns false
        every { lanScanOutcome } answers { state.lanOutcome }
    }

    /** The About screen's build line was dimmed to 60% opacity, unreadable beside the version line. */
    @Test
    fun theAboutBuildLineIsAsReadableAsItsVersionLine() {
        var textColor = Color.Unspecified
        val model = model()
        show {
            textColor = MaterialTheme.colorScheme.onSurfaceVariant
            AboutToolView(model)
        }
        /** How far the closest pixel of [text] is from the full text colour: 0 when it is drawn opaque. */
        fun closestPixel(text: String): Float {
            val pixels = compose.onNodeWithText(text).captureToImage().toPixelMap()
            var closest = 1f
            for (x in 0 until pixels.width) {
                for (y in 0 until pixels.height) {
                    val p = pixels[x, y]
                    if (p.alpha < 0.98f) continue
                    val away = maxOf(abs(p.red - textColor.red), abs(p.green - textColor.green), abs(p.blue - textColor.blue))
                    closest = minOf(closest, away)
                }
            }
            return closest
        }
        val version = closestPixel("Version ${BuildConfig.VERSION_NAME}")
        val build = closestPixel("Build ${BuildConfig.VERSION_CODE}")
        assertTrue("the build line is $build away from the text colour, the version line $version", build <= version + 0.02f)
    }

    /** ST-TO-7: a failed device read keeps saying "Reading the device…", with no retry. */
    @Test
    fun aFailedDeviceReadShowsItsReasonAndARetry() {
        val server = ProxmoxServerEntity(id = 3, name = "Lab", host = "127.0.0.1", port = 8006, tokenId = "u@pve!t", tokenSecret = "s")
        val views = mutableStateMapOf(3 to AppViewModel.ProxmoxView(error = "boom"))
        val picked = mutableStateListOf<String>()
        var refreshes = 0
        val model = model().apply {
            every { proxmoxServers } returns MutableStateFlow(listOf(server))
            every { snmpDevices } returns MutableStateFlow(emptyList())
            every { proxmoxViews } returns views
            every { refreshProxmox(any()) } answers { refreshes++ }
        }
        show {
            DeviceRuleFields(
                viewModel = model,
                metricName = DeviceChecks.PROXMOX_GUEST_STOPPED,
                subject = AlertSubjects.proxmox(3),
                onSubject = {},
                picked = picked,
                error = null,
            )
        }
        compose.onNodeWithText("Not checked: boom").assertExists()
        compose.onNodeWithTag("alertRule.device.retry").performClick()
        compose.waitUntil(5_000) { refreshes == 2 }
    }

    /** ST-TO-8: a refused LAN scan is silent in the picker. */
    @Test
    fun aRefusedLanScanSaysWhyInThePicker() {
        val reason = "Join a Wi-Fi or Ethernet network to scan it: a scan never covers mobile data or a VPN."
        val state = NetworkState(tab = 2).apply { lanOutcome = AppViewModel.LanScanOutcome.Refused(reason) }
        show { NetworkToolView(networkModel(state)) }
        compose.onNodeWithText("Pick LAN host").performClick()
        compose.onNodeWithText(reason).assertExists()
    }

    /** ST-TO-10: an empty Quick scripts or Fleet commands tab is blank under its explanation. */
    @Test
    fun emptyScriptTabsSaySo() {
        val tab = mutableStateOf(0)
        val read = mutableStateOf(false)
        val model = model().apply {
            every { quickScripts } returns MutableStateFlow(emptyList())
            every { quickScriptsRead } answers { read.value }
            every { activeScriptsTab } answers { tab.value }
            every { activeScriptsTab = any() } answers { tab.value = firstArg() }
            every { pendingScriptText } returns null
            every { takePendingScriptText() } returns null
            every { homelabPresetsEnabled } returns false
            every { fleetPresetsEnabled } returns false
            every { pendingPresetOffConfirm } returns null
        }
        show { QuickScriptsToolView(model) }
        compose.onNodeWithText("No quick scripts yet", substring = true).assertDoesNotExist()
        compose.runOnIdle { read.value = true }
        compose.onNodeWithText("No quick scripts yet", substring = true).assertExists()
        compose.onNodeWithText("Fleet commands").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("No fleet commands yet", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** ST-TO-11: the port scan results area is blank before a scan and when nothing is open. */
    @Test
    fun thePortScanAreaSaysWhatItMeans() {
        val state = NetworkState(tab = 4)
        show { NetworkToolView(networkModel(state)) }
        compose.onNodeWithText("Enter a target and start a scan", substring = true).assertExists()
        compose.runOnIdle { state.results.add(22 to "Closed") }
        // A scan stopped halfway checked only some ports: it must not say that none is open.
        compose.onNodeWithText("None of the scanned ports is open.").assertDoesNotExist()
        compose.runOnIdle { state.scanFinished = true }
        compose.onNodeWithText("None of the scanned ports is open.").assertExists()
    }

    /** ST-TO-12: the DNS lookup results area is blank before a query. */
    @Test
    fun theDnsLookupAreaSaysWhatItMeans() {
        val state = NetworkState(tab = 5)
        show { NetworkToolView(networkModel(state)) }
        compose.onNodeWithText("Enter a host name and run a query", substring = true).assertExists()
        compose.runOnIdle { state.dnsError = "No records found." }
        compose.onNodeWithText("Enter a host name and run a query", substring = true).assertDoesNotExist()
    }

    /** The network tool forms scroll at large text on a small phone, so their action stays reachable. */
    @Test
    @Config(qualifiers = "w320dp-h470dp")
    fun theNetworkToolFormScrollsAtLargeText() {
        RuntimeEnvironment.setFontScale(1.8f)
        val state = NetworkState(tab = 2)
        show { NetworkToolView(networkModel(state)) }
        compose.onAllNodes(hasStateDescription("More below"))[0].assertExists()
        compose.onNodeWithTag("ping.start").performScrollTo().assertIsDisplayed()
    }

    /** A short traceroute result still fills the tab: the result is the rest of the screen, not a fixed cap. */
    @Test
    fun aShortTracerouteOutputStillFillsTheTab() {
        val model = networkModel(NetworkState(tab = 3)).apply {
            every { tracerouteRunning } returns false
            every { tracerouteLines } returns listOf("1  one hop")
        }
        show { NetworkToolView(model) }
        assertFillsTheTab("1  one hop")
    }

    /** A short whois result still fills the tab: the result is the rest of the screen, not a fixed cap. */
    @Test
    fun aShortWhoisOutputStillFillsTheTab() {
        val model = networkModel(NetworkState(tab = 6)).apply {
            every { whoisTarget } returns ""
            every { isWhoisRunning } returns false
            every { whoisError } returns null
            every { whoisResult } returns "one line"
        }
        show { NetworkToolView(model) }
        assertFillsTheTab("one line")
    }

    /** The output area around [text] is over 200 dp: the tab's share, not a one-line result's height. */
    private fun assertFillsTheTab(text: String) {
        var node = compose.onNodeWithText(text).fetchSemanticsNode().parent
        while (node != null && !node.config.contains(SemanticsActions.ScrollBy)) node = node.parent
        val scroller = checkNotNull(node) { "no scroller above \"$text\"" }
        val floor = with(compose.density) { 200.dp.roundToPx() }
        assertTrue(
            "the output around \"$text\" is ${scroller.boundsInRoot.height} px tall, not the tab's",
            scroller.boundsInRoot.height >= floor,
        )
    }
}

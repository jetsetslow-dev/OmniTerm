package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.billing.UnlockState
import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AD_SLOT_TAG
import com.jetsetslow.omniterm.ui.HOST_BAR_DETAIL_TAG
import com.jetsetslow.omniterm.ui.HOST_BAR_NAME_TAG
import com.jetsetslow.omniterm.ui.MonitorTab
import com.jetsetslow.omniterm.ui.SavedJumpHostPicker
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.TerminalAlertsButton
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * Small phone (320 x 640 dp without the system bars), largest text: what sits above a list or a result
 * used to take the whole screen and did not scroll, so the start buttons of the Network tools, the tabs
 * of the Alerts Center, the scripts and the terminal's Connect button could not be reached at all.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h592dp")
class LowScreenControlsRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        RuntimeEnvironment.setFontScale(2f)
    }

    /** The whole of the 640 dp, as a phone reports it: the limit once sat exactly there, and the bar kept its five lines. */
    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun theHostBarTakesTwoLines() = lowScreen(Screen.Shell) {
        fun bounds(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.first { it.width > 0 }
        await(hasTestTag(HOST_BAR_NAME_TAG), unmerged = true)
        val name = bounds(HOST_BAR_NAME_TAG)
        val mark = bounds("hostbar.autoRefresh")
        val address = bounds(HOST_BAR_DETAIL_TAG)
        val dp = compose.density.density
        assertTrue("the name is ${name.height / dp} dp high", name.height <= 56 * dp)
        assertTrue("the address is ${address.height / dp} dp high", address.height <= 48 * dp)
        assertTrue("the address is under its mark: $mark, $address", address.top < mark.bottom)
    }

    @Test fun pingStarts() = network(PING) { reachable(hasTestTag("ping.start")) }

    @Test fun tracerouteStarts() = network(TRACEROUTE) { reachable(hasText("Start Traceroute") and hasClickAction()) }

    @Test fun dnsLookupStarts() = network(DNS) { reachable(hasTestTag("dns.start")) }

    @Test fun whoisStarts() = network(WHOIS) { reachable(hasTestTag("whois.start")) }

    @Test fun speedTestStarts() = network(SPEED) { reachable(hasText("Start Speed Test") and hasClickAction()) }

    /** The result is the rest of the tab, not a 320 dp card: 100 lines fill to the bottom and scroll inside it. */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun theNetworkResultReachesTheBottomOfTheTab() {
        RuntimeEnvironment.setFontScale(1f)
        network(WHOIS) {
            withContext(main) { model.whoisResult = (1..100).joinToString("\n") { "whois line $it" } }
            compose.waitForIdle()
            assertReachesTheTabBottom(lowestScroller().boundsInRoot)
        }
    }

    /** At 320 dp and text 2.0 the result still fits under the form, and the form's start button is reachable. */
    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun theNetworkStartAndResultBothFitOnALowScreen() = network(PORT_SCAN) {
        scanSomePorts(3)
        val result = lowestScroller().boundsInRoot
        assertReachesTheTabBottom(result)
        assertTrue("the result is ${result.height / compose.density.density} dp high", result.height >= 40 * compose.density.density)
        reachable(hasTestTag("portScan.start"))
    }

    /** The result ends at the tab's bottom (within the padding it draws), never short of it and never past it. */
    private fun assertReachesTheTabBottom(result: androidx.compose.ui.geometry.Rect) {
        val contentBottom = tabContentBottom()
        val dp = compose.density.density
        assertTrue("the result ends at ${result.bottom / dp} dp, the tab at ${contentBottom / dp} dp", result.bottom <= contentBottom + 1)
        assertTrue("the result ends at ${result.bottom / dp} dp, ${(contentBottom - result.bottom) / dp} dp above the tab", result.bottom >= contentBottom - 40 * dp)
    }

    private suspend fun HostsScreen.scanSomePorts(count: Int) {
        withContext(main) {
            model.portScanProbe = { _, _ -> "Open" }
            model.portScannerTarget = "192.0.2.10"
            model.portScannerRange = (1..count).joinToString(",")
            model.runPortScanner()
        }
        waitWhileOnMain(main, 10_000) { model.isPortScannerScanning || model.portScannerResults.size < count }
        compose.waitForIdle()
    }

    /** The output's own scroller: the lowest one on the tab, under the form above it. */
    private fun lowestScroller(): SemanticsNode = compose.onAllNodes(hasScrollAction())
        .fetchSemanticsNodes().filter { it.boundsInRoot.width > 0 }.maxBy { it.boundsInRoot.top }

    /** Where the tab's content ends: the ad slot's top when the build has one, else the navigation bar's. */
    private fun tabContentBottom(): Float {
        val navTop = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .fetchSemanticsNodes().filter { it.boundsInRoot.width > 0 }.maxOf { it.boundsInRoot.top }
        val adTop = compose.onAllNodesWithTag(AD_SLOT_TAG).fetchSemanticsNodes().minOfOrNull { it.boundsInRoot.top }
        return adTop?.let { minOf(it, navTop) } ?: navTop
    }

    @Test
    fun portScanStartsAndItsResultsHaveRoom() = network(PORT_SCAN) {
        reachable(hasTestTag("portScan.start"))
        withContext(main) {
            model.portScanProbe = { _, _ -> "Open" }
            model.portScannerTarget = "192.0.2.10"
            model.portScannerRange = "22"
            model.runPortScanner()
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Port 22").fetchSemanticsNodes().isNotEmpty() }
        reachable(hasText("Port 22"), minHeight = 20f)
        reachable(hasTestTag("portScan.start"))
        reachable(hasTestTag("portScan.range"), whole = false) // Beside the Play build's banner and ad a little lower than the field.
    }

    @Test
    fun aSavedTunnelCanBeSwitched() = lowScreen(Screen.Network, { model.activeNetworkTab = TUNNELS }, seed = true) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("fixture-forward").fetchSemanticsNodes().isNotEmpty() }
        reachable(isToggleable(), minHeight = 30f)
    }

    @Test
    fun theAlertsCenterKeepsItsSwitchTabsAndList() = lowScreen(Screen.Alerts, { model.activeAlertsTab = 1 }) {
        reachable(isToggleable(), minHeight = 30f)
        reachable(hasText("Rules") and hasClickAction())
        reachable(hasText("History") and hasClickAction())
    }

    @Test
    fun theScriptsKeepTheirList() = lowScreen(Screen.QuickScripts) {
        val list = compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().filter { it.boundsInRoot.width > 0 }
        assertTrue("lists: ${list.map { it.boundsInRoot }}", list.any { it.boundsInRoot.height >= 72 * compose.density.density })
        reachable(isToggleable(), minHeight = 30f)
    }

    @Test
    fun theComposeBuilderKeepsItsFormAndDeploy() = lowScreen(Screen.Infra, { model.activeInfraTab = 1 }) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Deploy Stack").fetchSemanticsNodes().isNotEmpty() }
        reachable(hasText("Deploy Stack") and hasClickAction(), minHeight = 24f)
        reachable(hasSetTextAction(), whole = false) // Higher than the room it has: it is read by scrolling.
    }

    @Test
    fun theTerminalsStartCardConnects() = lowScreen(Screen.Shell) { reachable(hasTestTag("terminal.connectCard.connect"), minHeight = 24f) }

    /** Beside its two buttons the linked jump host had a column one word wide, or one syllable. */
    @Test
    fun aLinkedJumpHostHasTheWholeWidthForItsText() {
        val bastion = ServerEntity(id = 7, name = "bastion", host = "bastion.invalid", username = "fixture")
        compose.setContent {
            Column {
                SavedJumpHostPicker(listOf(bastion), listOf(bastion), profiles = emptyList(), linkedId = 7, onPick = {}, onUnlink = {}, tagPrefix = "test")
            }
        }
        val all = compose.onNodeWithTag("test.jump.linked", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithTag("test.jump.change", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithText("Its current address", substring = true, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the buttons at $button take width from the text at $text in $all", button.top >= text.bottom)
    }

    /** A landscape phone with its keyboard open: the button lay on the FN key. */
    @Test
    fun theAlertsButtonNeverCoversTheTerminalsKeys() {
        var keys by mutableIntStateOf(0)
        compose.setContent {
            Box(Modifier.height(130.dp)) { TerminalAlertsButton(count = 0, keysHeight = { keys }, onClick = {}) }
        }
        val button = compose.onNodeWithContentDescription("Open alerts popup")
        button.assertIsDisplayed()
        keys = (72 * compose.density.density).toInt()
        compose.waitForIdle()
        button.assertIsNotDisplayed()
    }

    @Test
    fun theQuickConnectChoicesKeepTheirNames() = lowScreen(Screen.Shell) {
        withContext(main) {
            model.updateLicenseEntitlement(enabled = true, unlock = UnlockState.PURCHASED)
            model.quickConnectSheetOpen = true
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("SSH key").fetchSemanticsNodes().isNotEmpty() }
        listOf("Password", "SSH key", "Profile").forEach { assertOneLine(hasText(it)) }
        listOf("Password", "SSH key", "Profile").forEach { assertWhole(hasText(it)) }
    }

    @Test
    fun theFleetTabNamesStayWhole() = lowScreen(Screen.Fleet) {
        listOf(
            "fleet.tab.dashboard" to "Dashboard",
            "fleet.tab.broadcast" to "Broadcast",
            "fleet.tab.schedules" to "Schedules",
        ).forEach { (tag, label) -> assertOneLine(hasText(label) and hasAnyAncestor(hasTestTag(tag))) }
    }

    @Test
    fun theSettingsSaveLabelStaysOnOneLine() = lowScreen(Screen.Settings) {
        assertOneLine(hasText("Save changes"))
        // Its neighbour in the same row broke as "Cance/l".
        assertOneLine(hasText("Cancel"))
    }

    /** The text beside a setting took the whole row and left its value one letter wide. */
    @Test
    fun theSettingsValuesStayOnOneLine() = lowScreen(Screen.Settings) {
        assertOneLine(hasText("System"))
        assertOneLine(hasText("${model.telemetryIntervalMs / 1000}s"))
    }

    @Test
    fun theAddTargetButtonKeepsItsLabel() = network(WOL) {
        assertOneLine(hasText("Add target"))
        assertWhole(hasText("Add target"))
        // The button stands beside or below the heading, never under it: at this width the
        // heading's text ran on under the button, so the button's label was cut at the edge.
        val title = compose.onNodeWithText("Saved targets", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithText("Add target", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val button = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()
            .firstOrNull { it.boundsInRoot.contains(label.center) }?.boundsInRoot
        assertTrue("the Add target button was laid out", button != null)
        assertTrue(
            "the heading at $title overlaps the button at $button",
            button != null && (title.right <= button.left || title.bottom <= button.top),
        )
        assertOneLine(hasText("Saved targets"))
    }

    @Test
    fun theMonitorErrorFilterIsNotCut() = lowScreen(Screen.Monitor, { model.activeMonitorTab = MONITOR_LOGS }) {
        assertOneLine(hasText("Error") and hasAnyAncestor(hasTestTag("monitor.logs.filter.ERROR")))
    }

    @Test
    fun theBroadcastTargetCountIsReadable() = lowScreen(Screen.Fleet, { model.fleetTabIndex = 1 }) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Broadcast controls").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("0 targets", substring = true).assertExists()
    }

    @Test
    fun theHealthScoringLabelsStayOnOneLine() = lowScreen(Screen.HealthScoring) {
        assertOneLine(hasText("warn ≥"))
        assertOneLine(hasText("Save scoring"))
        assertOneLine(hasText("Reset defaults"))
    }

    /**
     * The labels were auto-sized down to 6 sp to keep three fields in a row. At 10 sp they do not
     * fit three per row, so the fields wrap instead.
     */
    @Test
    fun theHealthScoringFieldsWrapInsteadOfShrinkingTheirLabels() = lowScreen(Screen.HealthScoring) {
        fun shown(what: SemanticsMatcher): SemanticsNodeInteraction =
            compose.onAllNodes(what, useUnmergedTree = true).onFirst()
        val warn = shown(hasText("warn ≥"))
        val layouts = mutableListOf<TextLayoutResult>()
        warn.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val label = layouts.single()
        assertFalse("the label is cut", label.hasVisualOverflow)
        val field = shown(hasSetTextAction()).getUnclippedBoundsInRoot()
        val fieldWidth = field.right - field.left
        assertTrue("the field is still $fieldWidth wide", fieldWidth > 82.dp)
        val crit = shown(hasText("crit ≥")).getUnclippedBoundsInRoot()
        assertTrue("the third field is still on the first row: $crit beside ${warn.getUnclippedBoundsInRoot()}", crit.top > warn.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun thePortScanTargetIsNamedPlainly() = network(PORT_SCAN) {
        assertTrue(
            "the target field is named plainly",
            compose.onAllNodesWithText("Host or IP address", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    /** No text under [what] is cut or split across lines, at this size and text scale. */
    private fun assertWhole(what: SemanticsMatcher) {
        val layouts = compose.onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.textLayouts() }
        assertTrue("${what.description}: no text laid out", layouts.isNotEmpty())
        val bad = layouts.filter { it.splitsAWord() || it.isCut() }.map { it.layoutInput.text.text }
        assertTrue("${what.description}: cut or split: $bad", bad.isEmpty())
    }

    /** Every node matching [what] draws its text on one line: no name broken letter by letter. */
    private fun assertOneLine(what: SemanticsMatcher) {
        val counts = compose.onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            runCatching { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) }
            layouts.singleOrNull()?.lineCount
        }
        assertTrue("${what.description}: lines $counts", counts.isNotEmpty() && counts.all { it == 1 })
    }

    /**
     * The app's own "medium" text is 0.92 of the phone's size, so the largest text comes out at 1.84: the bar
     * kept its lines there, took half the screen, and with the sort chips left no process in sight.
     */
    @Test
    @Config(qualifiers = "w320dp-h711dp")
    fun theProcessesShowAndTheirSortChipsScrollAway() {
        RuntimeEnvironment.setFontScale(1.84f)
        processes {
            val dp = compose.density.density
            val name = compose.onAllNodesWithTag(HOST_BAR_NAME_TAG, useUnmergedTree = true).onFirst().fetchSemanticsNode()
            assertTrue("the name is ${name.size.height / dp} dp high", name.size.height <= 56 * dp)
            val first = compose.onNode(hasText("process-1") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            assertTrue("${first.height / dp} dp of the first process show", first.height >= 40 * dp)
            for (label in listOf("CPU", "MEM", "DISK")) assertOneLine(hasText(label) and hasAnyAncestor(sortChip))
            compose.onNodeWithText("$PROCESS_COUNT Procs").assertIsDisplayed()

            compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("process-1"))).performScrollToIndex(PROCESS_COUNT / 2)
            compose.waitForIdle()
            compose.onAllNodes(sortChip).assertCountEquals(0)
        }
    }

    /** At the usual size the chips and the count share one row above the first process. */
    @Test
    @Config(qualifiers = "w411dp-h914dp")
    fun atTheUsualSizeTheSortChipsAndTheCountShareOneRow() {
        RuntimeEnvironment.setFontScale(0.92f)
        processes {
            val chips = compose.onAllNodes(sortChip).fetchSemanticsNodes().map { it.boundsInRoot }
            val count = compose.onNodeWithText("$PROCESS_COUNT Procs").fetchSemanticsNode().boundsInRoot
            val first = compose.onNode(hasText("process-1") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            val dp = compose.density.density
            assertEquals(3, chips.size)
            chips.forEach { assertEquals("a chip and the count are level", it.center.y, count.center.y, dp) }
            assertEquals("the count ends where the processes do", first.right, count.right, dp)
            assertTrue("the first process is under the chips", first.top >= chips.maxOf { it.bottom })
        }
    }

    private val sortChip = SemanticsMatcher("a sort chip") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("processes.sort.") == true }

    private fun processes(body: suspend HostsScreen.() -> Unit) = lowScreen(
        Screen.Monitor,
        { model.activeMonitorTab = MonitorTab.Processes.ordinal },
        transport = RecordingShellTransport { _, command -> if (command == RemoteCommands.PROCESSES) PROCESSES else "" },
    ) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("$PROCESS_COUNT Procs").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        body()
    }

    private fun network(tab: Int, body: suspend HostsScreen.() -> Unit) = lowScreen(Screen.Network, { model.activeNetworkTab = tab }, body = body)

    private fun lowScreen(
        screen: Screen,
        tab: HostsScreen.() -> Unit = {},
        seed: Boolean = false,
        transport: RecordingShellTransport = RecordingShellTransport(),
        body: suspend HostsScreen.() -> Unit,
    ) = withHostsScreen(
        compose,
        ServerEntity(name = "A fixture host", host = "low.invalid", username = "fixture"),
        transport,
        seed = { if (seed) it.insertPortForward(PortForwardEntity(name = "fixture-forward", serverId = it.getAllServers().first().id, bindPort = 18080, destPort = 80)) },
    ) {
        // Every launch marks the saved hosts offline until they have been checked again, and an offline host's tabs show less.
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == hostId && it.status == "online" } }
        withContext(main) { if (screen == Screen.Infra || screen == Screen.Shell) model.selectedServerId = hostId; model.navigateTo(screen); tab() }
        compose.waitForIdle()
        body()
    }

    /** What depends on the host shows once the saved hosts are read. */
    private fun await(what: SemanticsMatcher, unmerged: Boolean = false) =
        compose.waitUntil(10_000) { compose.onAllNodes(what, useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty() }

    /** Scrolled to, the control shows at least [minHeight] dp of its height, and all of it unless [whole] is off. */
    private fun reachable(what: SemanticsMatcher, minHeight: Float = 40f, whole: Boolean = true) {
        await(what)
        val found = compose.onAllNodes(what).onFirst()
        runCatching { found.performScrollTo() } // Only where its surroundings scroll.
        compose.waitForIdle()
        val node: SemanticsNode = found.fetchSemanticsNode()
        val seen = node.boundsInRoot
        val dp = compose.density.density
        assertTrue("${what.description} is ${seen.height / dp} dp high", seen.height >= minHeight * dp)
        assertTrue("${what.description} is cut: $seen of ${node.size}", !whole || seen.height >= node.size.height - 1)
    }

    private companion object {
        const val WOL = 1
        const val PING = 2
        const val TRACEROUTE = 3
        const val PORT_SCAN = 4
        const val DNS = 5
        const val WHOIS = 6
        const val SPEED = 7
        const val TUNNELS = 8
        const val MONITOR_LOGS = 4
        const val PROCESS_COUNT = 40

        val PROCESSES = buildString {
            appendLine("PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND")
            for (n in 1..PROCESS_COUNT) appendLine("${100 + n} root ${90 - n}.0 1.5 2048 01:00 S process-$n")
            for ((time, bytes) in listOf(1000000000L to 1000, 2000000000L to 2000)) {
                appendLine("${RemoteCommands.PROCESS_SAMPLE_MARKER} $time")
                appendLine("/proc/101/io:read_bytes: $bytes")
                appendLine("/proc/101/io:write_bytes: 500")
            }
        }
    }
}

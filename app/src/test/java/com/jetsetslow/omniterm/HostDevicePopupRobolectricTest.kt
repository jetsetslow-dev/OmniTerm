package com.jetsetslow.omniterm

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.ui.HostDisplay
import com.jetsetslow.omniterm.ui.Screen
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The host menu's "SNMP" and "Proxmox VE": that host's linked cards in a popup, or their form with the host already picked. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class HostDevicePopupRobolectricTest {
    @get:Rule(order = 0) val keyStore = TestAndroidKeyStore()
    @get:Rule(order = 1) val compose = createComposeRule()

    @Before
    fun needsNativeGraphics() = assumeFalse(
        "Robolectric native runtime is not available on Linux aarch64 hosts.",
        System.getProperty("os.name").equals("Linux", ignoreCase = true) && System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
    )

    @Test
    fun aHostWithNoSnmpDeviceAddsOneLinkedToIt() = withHostsScreen(compose, LAB, RecordingShellTransport(), seed = { it.insertTunnel(TUNNEL) }) {
        openFromMenu(hostId, "hosts.snmp")
        compose.onNodeWithTag("host.snmp.add").performClick()
        awaitTag("snmp.host.linked")
        compose.onNodeWithText("Uses host lab").assertExists()
        compose.onNodeWithTag("snmp.field.host").assertDoesNotExist()
        compose.onNodeWithTag("snmp.tunnel.none").assertDoesNotExist()
        compose.onNodeWithTag("snmp.field.name").assertTextContains("lab")
        compose.onNodeWithTag("snmp.field.community").performScrollTo().performTextInput("fixture-community")
        compose.pressTag("snmp.save")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("snmp.host.linked").fetchSemanticsNodes().isEmpty() }
        val saved = repo().getAllSnmpDevices().single()
        assertEquals(listOf(hostId, "127.0.0.1", "lab"), listOf(saved.hostId, saved.host, saved.name))
        awaitTag("snmp.device.${saved.id}")
        compose.onNodeWithTag("host.snmp.add").assertDoesNotExist()
        compose.pressTag("host.snmpPopup.close")
        assertNull(withContext(main) { model.hostDevices })
    }

    @Test
    fun unlinkInTheFormWritesTheHostsAddressIntoTheEntryAndKeepsItsCertificate() = withHostsScreen(
        compose, LAB, RecordingShellTransport(),
        seed = {
            it.insertTunnel(TUNNEL)
            it.insertProxmoxServer(PVE.copy(hostId = it.getAllServers().single().id))
        },
    ) {
        val id = repo().getAllProxmoxServers().single().id
        openFromMenu(hostId, "hosts.proxmox")
        awaitTag("proxmox.server.$id")
        compose.onNodeWithTag("host.proxmox.add").assertDoesNotExist()
        compose.pressTag("proxmox.edit.$id")
        awaitTag("proxmox.host.linked")
        compose.onNodeWithTag("proxmox.tunnel.none").assertDoesNotExist()
        compose.pressTag("proxmox.host.unlink")
        compose.onNodeWithTag("proxmox.field.host").assertTextContains("127.0.0.1")
        compose.onNodeWithTag("proxmox.tunnel.none").assertExists()
        compose.pressTag("proxmox.save")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("proxmox.save").fetchSemanticsNodes().isEmpty() }
        val saved = repo().getAllProxmoxServers().single()
        assertEquals(listOf(null, "127.0.0.1", PVE.fingerprint, PVE.tokenSecret), listOf(saved.hostId, saved.host, saved.fingerprint, saved.tokenSecret))
        awaitTag("host.proxmox.add")
    }

    @Test
    fun aHostBehindAProxySaysTheFormCannotUseIt() = withHostsScreen(
        compose, LAB.copy(proxyType = "socks5", proxyHost = "proxy.invalid", proxyPort = 1080), RecordingShellTransport(),
    ) {
        openFromMenu(hostId, "hosts.proxmox")
        compose.onNodeWithTag("host.proxmox.add").performClick()
        awaitTag("proxmox.host.problem")
        compose.onNodeWithTag("proxmox.host.problem").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun anotherHostsDeviceIsNotShownAndLeavingHostsClosesThePopup() = withHostsScreen(
        compose, LAB, RecordingShellTransport(),
        seed = { it.insertSnmpDevice(SnmpDeviceEntity(name = "elsewhere", host = "192.0.2.9", community = "fixture-community")) },
    ) {
        openFromMenu(hostId, "hosts.snmp")
        awaitTag("host.snmp.add")
        compose.onNodeWithText("elsewhere").assertDoesNotExist()
        withContext(main) { model.navigateTo(Screen.Tools) }
        compose.waitUntil(10_000) { model.hostDevices == null }
    }

    @Test
    fun hideSensitiveInfoMasksTheAddressTheCardShows() = withHostsScreen(
        compose, LAB, RecordingShellTransport(), seed = { it.insertProxmoxServer(PVE.copy(hostId = it.getAllServers().single().id)) },
    ) {
        openFromMenu(hostId, "hosts.proxmox")
        val card = "proxmox.server.${repo().getAllProxmoxServers().single().id}"
        awaitTag(card)
        // Its address line, and the refused connection's own words: both name the address.
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("127.0.0.1", substring = true) and hasAnyAncestor(hasTestTag(card)), useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        withContext(main) { model.saveHideSensitiveInfo(true) }
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("127.0.0.1", substring = true).fetchSemanticsNodes().isEmpty() }
        } finally {
            HostDisplay.hideSensitiveInfo = false
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h800dp", fontScale = 2f)
    fun everyWordStaysWholeOnANarrowPhoneWithLargeText() = withHostsScreen(
        compose, LAB.copy(proxyType = "socks5", proxyHost = "proxy.invalid", proxyPort = 1080), RecordingShellTransport(),
    ) {
        openFromMenu(hostId, "hosts.snmp")
        val add = compose.onNodeWithTag("host.snmp.add", useUnmergedTree = true)
        add.assertWordsWhole()
        compose.pressTag("host.snmp.add")
        awaitTag("snmp.host.linked")
        compose.onNodeWithTag("snmp.host.linked", useUnmergedTree = true).assertWordsWhole()
    }

    private fun SemanticsNodeInteraction.assertWordsWhole() = fetchSemanticsNode().textLayouts().forEach {
        assertFalse(it.layoutInput.text.text, it.isCut() || it.splitsAWord())
    }

    private fun openFromMenu(hostId: Int, action: String) {
        compose.pressTag("server.actions.$hostId")
        compose.pressTag(action)
    }

    private fun awaitTag(tag: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun repo() = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext()))

    private companion object {
        val TUNNEL = TunnelEntity(name = "home", config = "fixture")
        val LAB = ServerEntity(name = "lab", host = "127.0.0.1", port = 1, username = "admin", authPassword = "fixture-host-secret")
        val PVE = ProxmoxServerEntity(
            name = "pve", host = "", port = 1, tokenId = "monitor@pve!phone", tokenSecret = "fixture-token", fingerprint = List(32) { "AA" }.joinToString(":"),
        )
    }
}

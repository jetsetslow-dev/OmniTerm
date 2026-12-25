package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.ui.VpnTunnelPicker
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Picking a Cloudflare Access tunnel in the host form: what is stored, and that the form says what will be dialled. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class VpnTunnelPickerRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()

    private var picked by mutableStateOf<Int?>(null)
    private var tunnelHost by mutableStateOf("")
    private var own by mutableStateOf("nas.lan")
    private var hop by mutableStateOf<String?>(null)
    private var homeWifi by mutableStateOf(emptyList<String>())
    private var hostnames by mutableStateOf(listOf("ssh.example.com"))

    private fun open(tunnels: List<TunnelEntity> = listOf(EDGE), noneSetUp: Boolean = tunnels.isEmpty()) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    VpnTunnelPicker(
                        tunnels = tunnels, noneSetUp = noneSetUp, selected = picked, onSelect = { picked = it },
                        tunnelHost = tunnelHost, onTunnelHostChange = { tunnelHost = it },
                        accessHostnames = mapOf(1 to hostnames), ownAddress = own, onOwnAddress = { own = it },
                        firstHop = TunnelRules.firstHop(if (hop == null) "none" else "ssh", hop.orEmpty(), own, tunnelHost),
                        directOn = homeWifi,
                    )
                }
            }
        }
    }

    private fun tap(tag: String) { composeTestRule.onNodeWithTag(tag).performClick(); composeTestRule.waitForIdle() }

    @Test
    fun pickingATunnelStoresItsOnlyHostname() {
        open()
        tap("host.tunnel.1")
        assertEquals(1, picked)
        assertEquals("ssh.example.com", tunnelHost)
        assertEquals("the host's own address is the user's", "nas.lan", own)
        composeTestRule.onNodeWithTag("host.access.uses").assertTextEquals("Connects to ssh.example.com through Cloudflare Access.")
    }

    @Test
    fun theHomeWifiNetworksAreNamedForWhicheverTunnelIsPicked() {
        homeWifi = listOf("Home", "Office")
        open(tunnels = listOf(EDGE, EDGE.copy(id = 2, name = "Lab")))
        composeTestRule.onNodeWithTag("host.tunnel.directWifi").assertDoesNotExist()
        for (id in 1..2) {
            tap("host.tunnel.$id")
            composeTestRule.onNodeWithTag("host.tunnel.directWifi")
                .assertTextEquals("Except on Home, Office: the tunnel is not needed there, and the host connects directly at its address above.")
        }
    }

    /** A saved, imported or bulk edited host that names none: the form asks, and never claims a connection. */
    @Test
    fun aHostThatNamesNoHostnameIsAskedForItEvenWhenThereIsOnlyOne() {
        picked = 1
        open()
        composeTestRule.onNodeWithTag("host.access.uses").assertDoesNotExist()
        composeTestRule.onNodeWithTag("host.access.problem").assertTextEquals("Choose the Access hostname this host uses.")
        tap("host.access.ssh.example.com")
        assertEquals("ssh.example.com", tunnelHost)
        composeTestRule.onNodeWithTag("host.access.uses").assertExists()
    }

    @Test
    fun severalHostnamesAreLeftToThePerson() {
        hostnames = listOf("ssh.example.com", "nas.example.com")
        open()
        tap("host.tunnel.1")
        assertEquals("", tunnelHost)
        composeTestRule.onNodeWithTag("host.access.problem").assertExists()
        tap("host.access.nas.example.com")
        assertEquals("nas.example.com", tunnelHost)
    }

    /** Behind a jump host its name is what goes through Access, so there is no hostname to pick for the host. */
    @Test
    fun aHostBehindAJumpHostIsToldAboutTheJumpHost() {
        hop = "bastion.lan"
        open()
        tap("host.tunnel.1")
        assertEquals("", tunnelHost)
        composeTestRule.onNodeWithTag("host.access.problem").assertTextEquals(
            "This host\u2019s proxy or jump host, \u201cbastion.lan\u201d, is not one of this tunnel\u2019s Access hostnames, so this cannot connect. " +
                "Add it to the tunnel under Tools \u2192 VPN tunnels, or change the proxy or jump host.",
        )
        composeTestRule.onNodeWithTag("host.access.ssh.example.com").assertDoesNotExist()
        hop = "SSH.example.com"
        composeTestRule.onNodeWithTag("host.access.uses")
            .assertTextEquals("Reaches this host\u2019s proxy or jump host, ssh.example.com, through Cloudflare Access.")
    }

    /** Bulk editing hosts none of the tunnels fits: Apply would set None (direct), so that choice is shown. */
    @Test
    fun noneIsShownAsTheChoiceWhenThereAreTunnelsButNoneIsOffered() {
        open(tunnels = emptyList(), noneSetUp = false)
        composeTestRule.onNodeWithTag("host.tunnel.none").assertIsSelected()
    }

    private companion object {
        val EDGE = TunnelEntity(id = 1, name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "")
    }
}

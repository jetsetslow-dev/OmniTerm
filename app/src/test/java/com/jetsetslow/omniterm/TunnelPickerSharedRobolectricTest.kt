package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import com.jetsetslow.omniterm.ui.ProxmoxServerDialog
import com.jetsetslow.omniterm.ui.ProxmoxServerDraft
import com.jetsetslow.omniterm.ui.SnmpDeviceDialog
import com.jetsetslow.omniterm.ui.SnmpDeviceDraft
import com.jetsetslow.omniterm.ui.TelnetHostEditDialog
import com.jetsetslow.omniterm.ui.TunnelChoice
import com.jetsetslow.omniterm.ui.VpnTunnelPicker
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tunnel picker shared by host/share editors and device forms, and the tunnel address field. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TunnelPickerSharedRobolectricTest {
    @get:Rule(order = 0) val keyStore = TestAndroidKeyStore()
    @get:Rule(order = 1) val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aDeletedTunnelIsNamedInATunnelChoiceFormAndDirectClearsIt() = withAppModel { model, main, repo ->
        val home = repo.insertTunnel(TunnelEntity(name = "home", kind = TunnelKinds.WIREGUARD, config = "fixture"))
        waitWhileOnMain(main, 10_000) { model.tunnels.value.none { it.id == home } }
        val id = repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "switch.lan", port = 23, tunnelId = GONE)).toInt()
        val start = repo.getAllTelnetHosts().single()
        var done = false
        show { TelnetHostEditDialog(model, start) { done = true } }

        compose.waitUntil(10_000) { count("telnet.edit.tunnel.none") > 0 && count("telnet.edit.tunnel.$home") > 0 }
        compose.onNodeWithText("This tunnel no longer exists. Pick another, or None.").assertExists()
        compose.onNodeWithTag("telnet.edit.tunnel.none").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("telnet.edit.tunnel.none").assertIsSelected()
        compose.onNodeWithTag("telnet.edit.save").performClick()
        compose.waitUntil(10_000) { done }
        assertNull(repo.getAllTelnetHosts().single { it.id == id }.tunnelId)
    }

    @Test
    fun aSavedSshOnlyTunnelOnATelnetEntryIsSelectedAndDisabled() = withAppModel { model, main, repo ->
        val access = repo.insertTunnel(TunnelEntity(name = "edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "{}"))
        waitWhileOnMain(main, 10_000) { model.tunnels.value.none { it.id == access } }
        repo.insertTelnetHost(TelnetHostEntity(name = "switch", host = "switch.lan", port = 23, tunnelId = access))
        val start = repo.getAllTelnetHosts().single()
        show { TelnetHostEditDialog(model, start) {} }

        val tag = "telnet.edit.tunnel.$access"
        compose.waitUntil(10_000) { count(tag) > 0 }
        compose.onNodeWithTag(tag).assertIsSelected().assertIsNotEnabled()
        compose.onNodeWithTag("telnet.edit.tunnel.none").assertIsEnabled()
    }

    @Test
    fun aSavedSshOnlyTunnelOnAProxmoxEntryIsSelectedAndDisabled() = withAppModel { model, main, repo ->
        val access = repo.insertTunnel(TunnelEntity(name = "edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "{}"))
        waitWhileOnMain(main, 10_000) { model.tunnels.value.none { it.id == access } }
        val server = ProxmoxServerEntity(
            name = "pve", host = "pve.lan", port = 8006, tokenId = "monitor@pve!phone", tokenSecret = "fixture-token", tunnelId = access,
        )
        show { ProxmoxServerDialog(model, ProxmoxServerDraft(server)) {} }

        val tag = "proxmox.tunnel.$access"
        compose.waitUntil(10_000) { count(tag) > 0 }
        compose.onNodeWithTag(tag).assertIsSelected().assertIsNotEnabled()
        compose.onNodeWithTag("proxmox.tunnel.none").assertIsEnabled()
    }

    @Test
    fun aFormWhoseTrafficNoTunnelCarriesSaysWhyTheChipsAreGreyedOut() = withAppModel { model, main, repo ->
        val home = repo.insertTunnel(TunnelEntity(name = "home", kind = TunnelKinds.WIREGUARD, config = "fixture"))
        waitWhileOnMain(main, 10_000) { model.tunnels.value.none { it.id == home } }
        show { SnmpDeviceDialog(model, SnmpDeviceDraft(SnmpDeviceEntity(name = "switch", host = "switch.lan"))) {} }

        compose.waitUntil(10_000) { count("snmp.tunnel.$home") > 0 }
        compose.onNodeWithTag("snmp.tunnel.none").assertIsSelected().assertIsEnabled()
        compose.onNodeWithTag("snmp.tunnel.$home").assertIsNotEnabled()
        compose.onNodeWithText("SNMP uses UDP, which tunnels do not carry yet, so the device is polled directly.").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h800dp", fontScale = 2f)
    fun bothPickersAt320dpAndDoubleFontScaleKeepEveryChipInsideTheWindow() = withAppModel { model, main, repo ->
        val home = repo.insertTunnel(TunnelEntity(name = "home", kind = TunnelKinds.WIREGUARD, config = "fixture"))
        val long = repo.insertTunnel(TunnelEntity(name = "Office WireGuard VPN", kind = TunnelKinds.WIREGUARD, config = "fixture"))
        waitWhileOnMain(main, 10_000) { model.tunnels.value.size < 2 }
        val tunnels = model.tunnels.value
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                OnAnyThreadLifecycle {
                    Column {
                        VpnTunnelPicker(
                            tunnels = tunnels, selected = null, onSelect = {}, tunnelHost = "", onTunnelHostChange = {},
                        )
                        TunnelChoice(model, tunnelId = null, onChange = {}, note = "note", tagPrefix = "form", use = TunnelUse.OTHER)
                    }
                }
            }
        }
        compose.waitUntil(10_000) { count("form.tunnel.$long") > 0 && count("host.tunnel.$long") > 0 }
        compose.waitForIdle()
        val root = compose.onRoot().fetchSemanticsNode().boundsInWindow
        val tags = listOf("host", "form").flatMap { prefix ->
            listOf("$prefix.tunnel.none", "$prefix.tunnel.$home", "$prefix.tunnel.$long")
        }
        tags.forEach { tag ->
            val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
            assertTrue(
                "$tag at $bounds is outside the window $root",
                bounds.left >= root.left && bounds.top >= root.top && bounds.right <= root.right && bounds.bottom <= root.bottom,
            )
        }
        val gap = with(compose.density) { 8.dp.toPx() }
        listOf("host", "form").forEach { prefix ->
            val none = compose.onNodeWithTag("$prefix.tunnel.none").fetchSemanticsNode().boundsInWindow
            val first = compose.onNodeWithTag("$prefix.tunnel.$home").fetchSemanticsNode().boundsInWindow
            assertEquals("$prefix horizontal spacing", gap, first.left - none.right, 1f)
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                OnAnyThreadLifecycle(content)
            }
        }
    }

    private fun count(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private companion object {
        const val GONE = 999
    }
}

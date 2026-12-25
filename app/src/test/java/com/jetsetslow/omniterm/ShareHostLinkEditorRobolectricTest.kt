package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.ui.NetworkShareDialog
import com.jetsetslow.omniterm.ui.ShareHostLinkFields
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The share editor's "Use a saved host": what it hides while a host is used, and what Unlink copies back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class ShareHostLinkEditorRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private var saved: NetworkShareEntity? = null

    @Before
    fun needsNativeGraphics() = assumeFalse(
        "Robolectric native runtime is not available on Linux aarch64 hosts.",
        System.getProperty("os.name").equals("Linux", ignoreCase = true) && System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
    )

    @Test
    fun pickingAHostHidesTheAddressAndLoginAndSavesTheLink() {
        open(share())
        compose.onNodeWithText("Address").assertExists()
        compose.onNodeWithTag("share.savedHost").performScrollTo().performClick()
        compose.onNodeWithText("nas").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Uses host nas").performScrollTo()
        for (gone in listOf("Address", "Port", "Username", "Password")) compose.onNodeWithText(gone).assertDoesNotExist()
        compose.onNodeWithTag("share.tunnel.none").assertDoesNotExist()
        save()
        assertEquals(5, saved?.hostId)
        assertEquals("" to null, saved?.password to saved?.authProfileId)
    }

    @Test
    fun unlinkCopiesTheAddressPortAndUserButNeverThePassword() {
        open(share().copy(hostId = 5))
        compose.onNodeWithTag("share.host.unlink").performScrollTo().performClick()
        save()
        assertNull(saved!!.hostId)
        assertEquals(listOf("nas.invalid", 2222, "admin", "", null), saved!!.let { listOf(it.address, it.port, it.username, it.password, it.authProfileId) })
    }

    @Test
    fun unlinkKeepsTheHostsCredentialProfile() {
        open(share().copy(hostId = 5), HOST.copy(authType = "profile", authProfileId = 8))
        compose.onNodeWithTag("share.host.unlink").performScrollTo().performClick()
        save()
        assertEquals(null to 8, saved!!.hostId to saved!!.authProfileId)
    }

    @Test
    fun anotherProtocolDropsTheLink() {
        open(share().copy(hostId = 5))
        compose.onNodeWithText("SFTP").performScrollTo().performClick()
        compose.onNodeWithText("FTP").performClick()
        save()
        assertEquals("FTP" to null, saved!!.protocol to saved!!.hostId)
        assertEquals("nas.invalid", saved!!.address)
    }

    @Test
    fun aShareWithItsOwnTunnelNamesTheHomeWifiItGoesDirectOn() {
        open(share().copy(tunnelId = 3), homeWifi = listOf("Home", "Office"))
        compose.onNodeWithTag("share.tunnel.directWifi").performScrollTo()
            .assertTextEquals("Except on Home, Office: the tunnel is not needed there, and the share connects directly at its address above.")
    }

    @Test
    fun everyWordStaysWholeOnANarrowPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(2.0f)
        compose.setContent {
            MyApplicationTheme { Box(Modifier.width(320.dp)) { ShareHostLinkFields(listOf(HOST), emptyList(), 5, {}, {}) } }
        }
        val layouts = compose.onNodeWithTag("share.host.linked", useUnmergedTree = true).fetchSemanticsNode().textLayouts()
        assertEquals(3, layouts.size)
        layouts.forEach { assertFalse(it.layoutInput.text.text, it.isCut() || it.splitsAWord()) }
    }

    private fun open(share: NetworkShareEntity, host: ServerEntity = HOST, homeWifi: List<String> = emptyList()) {
        compose.setContent {
            MyApplicationTheme {
                NetworkShareDialog(
                    initial = share,
                    protocols = listOf("SMB", "FTP", "SFTP", "WEBDAV"),
                    credentialProfiles = listOf(PROFILE),
                    tunnels = listOf(TunnelEntity(id = 3, name = "home", kind = TunnelKinds.WIREGUARD, config = "")),
                    defaultPort = { if (it == "SFTP") 22 else 21 },
                    onDismiss = {},
                    onSave = { saved = it },
                    servers = listOf(host),
                    homeWifi = homeWifi,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun save() {
        compose.onNode(hasText("Save") and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    private fun share() = NetworkShareEntity(
        id = 1, name = "media", protocol = "SFTP", address = "old.invalid", port = 2022, sharePath = "srv", username = "typed",
        password = "fixture-typed-secret", anonymous = false,
    )

    private companion object {
        val HOST = ServerEntity(id = 5, name = "nas", host = "nas.invalid", port = 2222, username = "admin", authType = "password", authPassword = "fixture-host-secret")
        val PROFILE = CredentialProfileEntity(id = 8, profileName = "office", username = "admin", authType = "password", password = "fixture-profile-secret")
    }
}

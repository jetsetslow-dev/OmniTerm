package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.GoTunnelEngine
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.RunningTunnel
import com.jetsetslow.omniterm.data.tunnel.TunnelEngine
import com.jetsetslow.omniterm.data.tunnel.TunnelLink
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNode
import com.jetsetslow.omniterm.ui.NetworkShareCard
import com.jetsetslow.omniterm.ui.NetworkShareDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

/**
 * The share editor offers the saved VPN tunnels with the host editor's picker, in a share's words,
 * refuses a Cloudflare Access tunnel for an SMB share and says why, and saves the tunnel and the
 * address through it. The share list's card shows the tunnel badge while its check went through a
 * tunnel, and "Offline (tunnel down)" with the tunnel's reason and a way to VPN tunnels, as a
 * host's card does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ShareTunnelEditorRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun runOneTunnel() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        TunnelManager.stopAll()
        LiveRoutes.clear()
        TunnelManager.engine = object : TunnelEngine {
            override fun check(kind: String, config: String): String? = null
            override fun start(kind: String, config: String, resolve: (String) -> List<String>, node: TunnelNode) = object : RunningTunnel {
                override fun dial(host: String, port: Int, timeoutMs: Int): TunnelLink = throw IOException("the test's tunnel carries nothing")
                override val connections = 0
                override val lastHandshake = 1L
                override val bytesIn = 0L
                override val bytesOut = 0L
                override fun close() {}
            }
        }
        TunnelManager.attachSource({ id -> if (id == HOME) TunnelEntity(id = HOME, name = "office-wg", config = "conf") else null })
    }

    @After
    fun stopIt() {
        TunnelManager.stopAll()
        TunnelManager.engine = GoTunnelEngine
        LiveRoutes.clear()
    }

    @Test
    fun theEditorRefusesCloudflareAccessForSmbAndSavesTheTunnelPicked() {
        var saved: NetworkShareEntity? = null
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                NetworkShareDialog(
                    initial = NetworkShareEntity(id = 3, name = "media", protocol = "SMB", address = "nas.invalid", port = 445, sharePath = "media"),
                    protocols = listOf("SMB", "FTP", "SFTP", "WEBDAV"),
                    credentialProfiles = emptyList(),
                    tunnels = TUNNELS,
                    defaultPort = { 445 },
                    onDismiss = {},
                    onSave = { saved = it },
                )
            }
        }
        compose.onNodeWithTag("share.tunnel.none").performScrollTo()
        compose.onNodeWithText("Connects directly. To reach the share through a tunnel instead", substring = true).assertExists()
        save().assertIsEnabled()

        compose.onNodeWithTag("share.tunnel.$EDGE").performScrollTo().performClick()
        compose.onNodeWithTag("share.tunnel.problem").performScrollTo()
            .assert(hasText("\"Edge\" is a Cloudflare Access tunnel: it carries SSH only", substring = true))
        save().assertIsNotEnabled()

        compose.onNodeWithTag("share.tunnel.$HOME").performScrollTo().performClick()
        assertEquals(0, compose.onAllNodes(hasTestTag("share.tunnel.problem")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Every connection to this share goes through this tunnel", substring = true).assertExists()
        compose.onNodeWithTag("share.tunnelHost").performScrollTo().performTextInput(" 10.77.0.9 ")
        save().assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(HOME, saved?.tunnelId)
        assertEquals("10.77.0.9", saved?.tunnelHost)
        assertEquals("the rest of the share is as it was", "nas.invalid", saved?.address)
    }

    @Test
    fun anSftpShareCanUseCloudflareAccessAtItsHostname() {
        val saved = editSftpShareThroughAccess(tunnelHost = "ssh.example.com")
        compose.onNodeWithTag("share.access.uses").performScrollTo().assert(hasText("ssh.example.com", substring = true))
        assertEquals("the hostname is picked, never typed", 0, compose.onAllNodes(hasTestTag("share.tunnelHost")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasTestTag("share.tunnel.problem")).fetchSemanticsNodes().size)
        save().assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(EDGE, saved()?.tunnelId)
        assertEquals("ssh.example.com", saved()?.tunnelHost)
    }

    @Test
    fun anSftpShareIsNotSavedUntilAnAccessHostnameIsChosen() {
        val saved = editSftpShareThroughAccess(tunnelHost = "")
        compose.onNodeWithTag("share.access.problem").performScrollTo()
        save().assertIsNotEnabled()

        compose.onNodeWithTag("share.access.files.example.com").performScrollTo().performClick()
        save().assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals("files.example.com", saved()?.tunnelHost)
        assertEquals("the share's own address is as it was", "nas.invalid", saved()?.address)
    }

    /** Opens an SFTP share that goes through [EDGE], which has two hostnames; what was saved, once it is. */
    private fun editSftpShareThroughAccess(tunnelHost: String): () -> NetworkShareEntity? {
        var saved: NetworkShareEntity? = null
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                NetworkShareDialog(
                    initial = NetworkShareEntity(
                        id = 4, name = "files", protocol = "SFTP", address = "nas.invalid", port = 22, anonymous = false,
                        username = "lab", tunnelId = EDGE, tunnelHost = tunnelHost,
                    ),
                    protocols = listOf("SMB", "FTP", "SFTP", "WEBDAV"),
                    credentialProfiles = emptyList(),
                    tunnels = TUNNELS,
                    accessHostnames = mapOf(EDGE to listOf("ssh.example.com", "files.example.com")),
                    defaultPort = { 22 },
                    onDismiss = {},
                    onSave = { saved = it },
                )
            }
        }
        return { saved }
    }

    @Test
    fun aShareCardShowsItsBadgeAndATunnelThatIsDown() {
        TunnelManager.start(HOME)
        LiveRoutes.record(LiveRoutes.share(THROUGH), LiveRoutes.CHECK, HOME)
        var opened = 0
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                Column {
                    card(NetworkShareEntity(id = THROUGH, name = "media", address = "nas.invalid", sharePath = "media", tunnelId = HOME, lastStatus = "online"), null) {}
                    card(NetworkShareEntity(id = DOWN, name = "photos", address = "nas.invalid", sharePath = "photos", tunnelId = HOME, lastStatus = "unreachable"), REASON) { opened++ }
                    card(NetworkShareEntity(id = DIRECT, name = "music", address = "nas.invalid", sharePath = "music", lastStatus = "unreachable"), null) {}
                }
            }
        }
        compose.waitForIdle()
        assertEquals("one badge, on the share whose check went through the tunnel", 1, badges())
        compose.onNodeWithTag("share.status.$DOWN").assert(hasText("Offline (tunnel down)"))
        compose.onNodeWithTag("share.tunnelDown.$DOWN").assert(hasText(REASON))
        compose.onNodeWithTag("share.status.$DIRECT").assert(hasText("Unavailable"))
        assertEquals("only the share whose tunnel is down says so", 1, compose.onAllNodes(hasText("Offline: its VPN tunnel is down")).fetchSemanticsNodes().size)
        compose.onNode(hasText("Open VPN tunnels") and hasClickAction()).performClick()
        assertEquals(1, opened)

        // The tunnel stops: the check through it proves nothing now, and the badge goes.
        TunnelManager.stopAll()
        compose.waitForIdle()
        assertEquals(0, badges())
    }

    /**
     * On a phone's width, beside the card's four buttons, a share's name and status both show in
     * full: the name had no room left once the status said "Offline (tunnel down)" (2026-11-30,
     * the WireGuard share suite's pictures).
     */
    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aShareCardShowsItsNameAndStatusInFullBesideTheBadge() = namesAndStatusesShowInFull()

    /** On a 320 dp phone the four buttons left the name about 40 dp ("M…"): they take their own line there. */
    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun onANarrowPhoneAShareCardStillShowsItsNameAndStatusInFull() = namesAndStatusesShowInFull()

    private fun namesAndStatusesShowInFull() {
        TunnelManager.start(HOME)
        LiveRoutes.record(LiveRoutes.share(THROUGH), LiveRoutes.CHECK, HOME)
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                Column {
                    card(NetworkShareEntity(id = THROUGH, name = "media library", address = "nas.invalid", sharePath = "media", tunnelId = HOME, lastStatus = "online"), null) {}
                    card(NetworkShareEntity(id = DOWN, name = "photos archive", address = "nas.invalid", sharePath = "photos", tunnelId = HOME, lastStatus = "unreachable"), REASON) {}
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, badges())
        for (tag in listOf("share.name.$THROUGH", "share.status.$THROUGH", "share.name.$DOWN", "share.status.$DOWN")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            // One line, not ellipsized, its letters ending inside the text's own width.
            assertFalse(
                "$tag is cut short: \"${layout.layoutInput.text}\" ends at ${layout.getLineRight(0)} of ${layout.size.width}px",
                layout.lineCount != 1 || layout.isLineEllipsized(0) || layout.getLineRight(0) > layout.size.width,
            )
        }
    }

    @Test
    fun anNfsShareCardShowsTheSaveOnlyChipAndAnSmbShareDoesNot() {
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                Column {
                    card(NetworkShareEntity(id = NFS_SHARE, name = "exports", protocol = "NFS", address = "nas.invalid", port = 2049, sharePath = "exports", lastStatus = "online"), null) {}
                    card(NetworkShareEntity(id = THROUGH, name = "media", address = "nas.invalid", sharePath = "media", tunnelId = HOME, lastStatus = "online"), null) {}
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasTestTag("share.saveOnly.$NFS_SHARE"), useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Save only — can't browse yet").assertExists()
        assertEquals(
            "only the save-only protocol carries the chip",
            0,
            compose.onAllNodes(hasTestTag("share.saveOnly.$THROUGH")).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun theShareEditorOffersManageTunnelsBesideThePicker() {
        var opened = 0
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                NetworkShareDialog(
                    initial = NetworkShareEntity(id = 3, name = "media", protocol = "SMB", address = "nas.invalid", port = 445, sharePath = "media"),
                    protocols = listOf("SMB", "FTP", "SFTP", "WEBDAV"),
                    credentialProfiles = emptyList(),
                    tunnels = TUNNELS,
                    defaultPort = { 445 },
                    onDismiss = {},
                    onSave = {},
                    onManageTunnels = { opened++ },
                )
            }
        }
        compose.onNodeWithTag("share.tunnel.manage").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun theShareEditorNotesThatAnNfsShareCanOnlyBeSaved() {
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                NetworkShareDialog(
                    initial = NetworkShareEntity(id = NFS_SHARE, name = "exports", protocol = "NFS", address = "nas.invalid", port = 2049, sharePath = "exports"),
                    protocols = listOf("SMB", "FTP", "SFTP", "NFS", "WEBDAV", "CUSTOM"),
                    credentialProfiles = emptyList(),
                    tunnels = TUNNELS,
                    defaultPort = { 2049 },
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        compose.onNodeWithTag("share.saveOnlyNote").performScrollTo()
            .assert(hasText("Save only — can't browse yet", substring = true))
    }

    private fun save() = compose.onNode(hasText("Save") and hasClickAction())

    private fun badges() = compose.onAllNodesWithContentDescription("Connected through tunnel office-wg", useUnmergedTree = true).fetchSemanticsNodes().size

    @androidx.compose.runtime.Composable
    private fun card(share: NetworkShareEntity, tunnelDown: String?, onOpenTunnels: () -> Unit) = NetworkShareCard(
        share = share, scannedHost = null, authLabel = "anonymous", browsable = true, tunnelDown = tunnelDown,
        onOpenTunnels = onOpenTunnels, onBrowse = {}, onTest = {}, onEdit = {}, onDelete = {},
    )

    private companion object {
        const val HOME = 3
        const val EDGE = 6
        const val THROUGH = 11
        const val DOWN = 12
        const val DIRECT = 13
        const val NFS_SHARE = 21
        const val REASON = "Tunnel \"office-wg\" is not signed in. Sign it in under Tools, VPN tunnels."
        val TUNNELS = listOf(
            TunnelEntity(id = HOME, name = "office-wg", config = ""),
            TunnelEntity(id = EDGE, name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = ""),
        )
    }
}

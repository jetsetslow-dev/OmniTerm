package com.jetsetslow.omniterm

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.tunnel.GoTunnelEngine
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.RunningTunnel
import com.jetsetslow.omniterm.data.tunnel.TunnelEngine
import com.jetsetslow.omniterm.data.tunnel.TunnelLink
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNode
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BookmarkRow
import com.jetsetslow.omniterm.ui.TUNNEL_BADGE_TAG
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Files' Bookmarks rows show the same tunnel badge as the host and share lists: a bookmark on a host
 * or a share whose connection goes through a tunnel names that tunnel, one on a host or a share
 * reached directly shows none.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BookmarkTunnelBadgeRobolectricTest {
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
        TunnelManager.attachSource({ id -> if (id == TUNNEL) TunnelEntity(id = TUNNEL, name = "office-wg", config = "conf") else null })
        TunnelManager.start(TUNNEL)
    }

    @After
    fun stopIt() {
        TunnelManager.stopAll()
        TunnelManager.engine = GoTunnelEngine
        LiveRoutes.clear()
    }

    @Test
    fun aBookmarkOnAHostConnectedThroughATunnelNamesTheTunnel() {
        LiveRoutes.record(LiveRoutes.host(THROUGH), LiveRoutes.COMMANDS, TUNNEL)
        LiveRoutes.record(LiveRoutes.host(DIRECT), LiveRoutes.COMMANDS, null)
        LiveRoutes.record(LiveRoutes.share(SHARE_THROUGH), LiveRoutes.CHECK, TUNNEL)
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                androidx.compose.foundation.layout.Column {
                    row(AppViewModel.EndpointBookmark(THROUGH, null, "nas", "/srv/media"))
                    row(AppViewModel.EndpointBookmark(DIRECT, null, "pi", "/home/pi"))
                    row(AppViewModel.EndpointBookmark(null, 4, "backup share", "/photos"))
                    // A share's ids are not hosts' ids: share 7 is not host 7.
                    row(AppViewModel.EndpointBookmark(null, SHARE_THROUGH, "media share", "/films"))
                    row(AppViewModel.EndpointBookmark(null, THROUGH, "other share", "/music"))
                }
            }
        }
        compose.waitForIdle()
        assertEquals(
            "two badges: the host and the share through the tunnel; the host reached directly and the other shares show none",
            2,
            compose.onAllNodesWithContentDescription("Connected through tunnel office-wg", useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        assertEquals(2, compose.onAllNodesWithTag(TUNNEL_BADGE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size)

        // The tunnel stops: the connection through it has ended, and so has the badge.
        TunnelManager.stopAll()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithContentDescription("Connected through tunnel office-wg", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @androidx.compose.runtime.Composable
    private fun row(bookmark: AppViewModel.EndpointBookmark) =
        BookmarkRow(bookmark, available = true, endpointColor = Color.Unspecified, onOpen = {}, onEdit = {}, onClone = {}, onRemove = {})

    private companion object {
        const val TUNNEL = 3
        const val THROUGH = 7
        const val DIRECT = 8
        const val SHARE_THROUGH = 5
    }
}

package com.jetsetslow.omniterm

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A bulk edit that moves a jump host off its Access tunnel warns before it applies, naming the
 * hosts behind it: Cancel applies nothing, Save anyway applies the edit.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BulkEditJumpCutOffRobolectricTest {

    @get:Rule val compose = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aBulkEditThatCutsOffHostsBehindAJumpHostWarnsBeforeItApplies() = withHostsScreen(
        compose,
        ServerEntity(name = "Bulk bastion", host = "bastion.invalid", username = "fixture-user"),
        RecordingShellTransport(),
        seed = { repository ->
            val settings = CloudflareAccessSettings("ssh.example.com", "fixture-id", "fixture-value")
            val tunnel = repository.insertTunnel(TunnelEntity(name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = settings.toConfig()))
            repository.insertTunnel(TunnelEntity(name = "Home", kind = TunnelKinds.WIREGUARD, config = ""))
            val jump = repository.getAllServers().single()
            repository.updateServer(jump.copy(tunnelId = tunnel, tunnelHost = "ssh.example.com"))
            repository.insertServer(
                ServerEntity(
                    name = "Bulk inner", host = "inner.invalid", username = "fixture-user", tunnelId = tunnel,
                    proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 22, jumpHostId = jump.id,
                ),
            )
        },
    ) {
        waitWhileOnMain(main, 10_000) {
            model.accessHostnames.value == null || model.servers.value.none { it.name == "Bulk inner" }
        }
        withContext(main) {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.add(hostId)
        }
        compose.waitForIdle()
        assertTrue("the host is not selected", withContext(main) { hostId in model.selectedServerIdsForBulk })
        withContext(main) { model.openBulkEditDialog() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("bulk.apply").fetchSemanticsNodes().isNotEmpty() }
        val home = withContext(main) { model.tunnels.value.first { it.name == "Home" }.id }
        val edge = withContext(main) { model.tunnels.value.first { it.name == "Edge" }.id }
        compose.onNodeWithTag("bulk.tunnel.change").performScrollTo().performClick()
        compose.onNodeWithTag("bulk.tunnel.$home").performScrollTo().performClick()

        compose.onNodeWithTag("bulk.apply").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("bulk.jumpCutOff.dialog").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(
            "the warning does not name the host behind the jump host",
            compose.onAllNodesWithText("Bulk inner", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onNodeWithTag("bulk.jumpCutOff.cancel").performClick()
        compose.waitForIdle()
        assertEquals(edge, withContext(main) { model.servers.value.first { it.id == hostId }.tunnelId })

        compose.onNodeWithTag("bulk.apply").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("bulk.jumpCutOff.dialog").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("bulk.jumpCutOff.save").performClick()
        waitWhileOnMain(main, 10_000) { model.servers.value.first { it.id == hostId }.tunnelId != home }
    }
}

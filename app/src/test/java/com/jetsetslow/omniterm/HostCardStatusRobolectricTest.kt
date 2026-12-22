package com.jetsetslow.omniterm

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.WolTargetEntity
import com.jetsetslow.omniterm.ui.HostListDensity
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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Owner, 2026-12-21: "i see a host down, i can quickly wol to bring it up". An offline host's card
 * offers Wake (or the way to set it up) in both densities, says that it is checking after the packet
 * went out, and turns online by itself. A failed login explains itself above its button.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
class HostCardStatusRobolectricTest {

    @get:Rule val compose = createComposeRule()

    private val loopback = InetAddress.getByName("127.0.0.1")

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test fun anOfflineHostIsWokenFromItsComfortableCard() = wakes(HostListDensity.Comfortable)

    @Test fun anOfflineHostIsWokenFromItsCompactCard() = wakes(HostListDensity.Compact)

    private fun wakes(density: HostListDensity) {
        DatagramSocket(0, loopback).use { listener ->
            listener.soTimeout = 10_000
            // Bound but not listening: the host's SSH port refuses, and nobody else can take it.
            val asleep = Socket().apply { bind(InetSocketAddress(loopback, 0)) }
            val transport = SleepingHost()
            withHost(density, asleep.localPort, wolPort = listener.localPort, transport.ssh) {
                awaitText("WAKE")
                compose.onNodeWithText("WAKE").performClick()
                compose.waitForIdle()
                // The confirmation every wake asks; its button is the only "Wake" on the screen.
                compose.onNode(hasText("Wake") and hasClickAction()).performClick()
                val packet = DatagramPacket(ByteArray(200), 200)
                listener.receive(packet)
                assertEquals("a magic packet", 102, packet.length)
                awaitText("Wake packet sent — checking…")
                val port = asleep.localPort
                asleep.close()
                ServerSocket().use { awake ->
                    awake.reuseAddress = true
                    awake.bind(InetSocketAddress(loopback, port))
                    transport.awake = true
                    waitWhileOnMain(main, 40_000) { model.servers.value.single().status != "online" }
                    compose.waitUntil("Wake is gone", 20_000) { count("WAKE") == 0 }
                    compose.waitForIdle()
                    assertEquals("Wake on an online host", 0, count("WAKE"))
                }
            }
        }
    }

    @Test fun anOfflineHostWithoutATargetOffersToSetOneUpComfortable() = offersSetUp(HostListDensity.Comfortable)

    @Test fun anOfflineHostWithoutATargetOffersToSetOneUpCompact() = offersSetUp(HostListDensity.Compact)

    private fun offersSetUp(density: HostListDensity) {
        Socket().use { asleep ->
            asleep.bind(InetSocketAddress(loopback, 0))
            withHost(density, asleep.localPort, wolPort = null, SleepingHost().ssh) {
                // Compact keeps it with the details its status opens.
                if (density == HostListDensity.Compact) {
                    awaitText("Offline")
                    compose.onNodeWithText("Offline").performClick()
                }
                awaitText(SET_UP)
                assertEquals("Wake without a target", 0, count("WAKE"))
                compose.onNodeWithText(SET_UP).performClick()
                waitWhileOnMain(main) { model.wolDialogDraft == null }
                assertEquals("127.0.0.1", model.wolDialogDraft!!.ipAddress)
            }
        }
    }

    @Test fun anOnlineHostOffersNeither() {
        ServerSocket(0, 50, loopback).use { awake ->
            withHost(HostListDensity.Comfortable, awake.localPort, wolPort = 9) {
                for (density in HostListDensity.entries) {
                    withContext(main) { model.updateHostDensity(density) }
                    waitWhileOnMain(main, 20_000) { model.servers.value.single().status != "online" }
                    compose.waitForIdle()
                    assertEquals("Wake at $density", 0, count("WAKE"))
                    assertEquals("set up at $density", 0, count(SET_UP))
                }
            }
        }
    }

    /** The reason and its detail read together, above the button that acts on them. */
    @Test fun aFailedLoginShowsItsDetailAboveRetry() {
        ServerSocket(0, 50, loopback).use { reachable ->
            val transport = QuietHosts().apply { execHook = { "SSH Error: Auth fail" } }
            withHost(HostListDensity.Comfortable, reachable.localPort, wolPort = null, transport) {
                awaitText(AUTH_DETAIL)
                // Unmerged: the card is clickable, so its merged node has every line's text and the whole card's bounds.
                val detail = compose.onNodeWithText(AUTH_DETAIL, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val retry = compose.onNodeWithText("Retry").fetchSemanticsNode().boundsInRoot
                assertTrue("detail $detail is below Retry $retry", detail.bottom <= retry.top)
            }
        }
    }

    /** SSH to a machine that is down is refused, as its port is, until it is [awake]. */
    private class SleepingHost {
        @Volatile var awake = false
        val ssh = QuietHosts().apply { execHook = { if (awake) null else "SSH Error: Connection refused" } }
    }

    private fun HostsScreen.count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun HostsScreen.awaitText(text: String) =
        compose.waitUntil("'$text' on the card", 20_000) { count(text) > 0 }

    private fun withHost(density: HostListDensity, sshPort: Int, wolPort: Int?, transport: QuietHosts = QuietHosts(), body: suspend HostsScreen.() -> Unit) =
        withHostsScreen(
            compose,
            ServerEntity(name = "sleeper", host = "127.0.0.1", port = sshPort, username = "fixture"),
            transport,
            seed = { repository: AppRepository ->
                if (wolPort != null) {
                    repository.insertWolTarget(
                        WolTargetEntity(name = "sleeper", macAddress = "02:00:00:00:00:01", broadcastIp = "127.0.0.1", ipAddress = "127.0.0.1", port = wolPort),
                    )
                }
            },
        ) {
            withContext(main) { model.updateHostDensity(density) }
            compose.waitForIdle()
            body()
        }

    private companion object {
        const val AUTH_DETAIL = "Authentication failed (bad key or password)"
        const val SET_UP = "Set up Wake-on-LAN…"
    }
}

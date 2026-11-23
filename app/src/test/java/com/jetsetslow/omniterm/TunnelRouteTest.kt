package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.data.tunnel.LiveRoute
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TunnelStates
import com.jetsetslow.omniterm.data.tunnel.TunnelStatus
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * A host's "through a tunnel" badge follows the way its live connections went, not the way the
 * host is set to go (owner, 2026-11-23, item 4): the home Wi-Fi goes direct, a tunnel that stops
 * takes its connections with it, and each terminal keeps the route it was opened with.
 */
class TunnelRouteTest {

    @Before
    @After
    fun noConnections() {
        LiveRoutes.clear()
        TerminalSessionManager.clearAll()
    }

    @Test
    fun aConnectionThroughARunningTunnelNamesIt() {
        LiveRoutes.record(HOST, LiveRoutes.COMMANDS, WG)
        assertEquals(LiveRoute(WG, "home-wg"), route())
    }

    /** On the home Wi-Fi a tunnel host goes direct: no badge, whatever the host is set to use. */
    @Test
    fun aDirectConnectionHasNoBadge() {
        LiveRoutes.record(HOST, LiveRoutes.COMMANDS, WG)
        LiveRoutes.record(HOST, LiveRoutes.COMMANDS, null)
        assertNull(route())
    }

    /** A stopped, failed or signing-in tunnel carries nothing, so nothing goes through it. */
    @Test
    fun aTunnelThatIsNotRunningCarriesNothing() {
        LiveRoutes.record(HOST, LiveRoutes.COMMANDS, WG)
        for (state in listOf(TunnelStates.STARTING, TunnelStates.NEEDS_LOGIN, TunnelStates.FAILED)) {
            assertNull(state, route(mapOf(WG to status("home-wg", state))))
        }
        assertNull("stopped", route(emptyMap()))
    }

    /** Each terminal keeps the way it was opened, and the host shows any of its connections' tunnels. */
    @Test
    fun aTerminalKeepsItsOwnRouteUntilItEnds() {
        val shell = ShellSession(7, "fixture", transport(), TerminalEmulator(), id = "t1")
        TerminalSessionManager.addSession(shell)
        shell.routeTunnelId = WG
        val term = LiveRoutes.terminal("t1")
        assertEquals(LiveRoute(WG, "home-wg"), route(use = term))
        assertEquals("the host shows it too", LiveRoute(WG, "home-wg"), route())
        assertNull("the app's commands went direct", route(use = LiveRoutes.COMMANDS))

        TerminalSessionManager.cleanupSession(shell)
        assertNull("an ended terminal goes nowhere", route(use = term))
        assertNull(route())
    }

    @Test
    fun aDeletedHostForgetsItsConnections() {
        LiveRoutes.record(HOST, LiveRoutes.COMMANDS, WG)
        LiveRoutes.record(LiveRoutes.proxmox(7), LiveRoutes.COMMANDS, WG)
        LiveRoutes.forget(HOST)
        assertNull(route())
        assertEquals("a Proxmox server is not the host with its id", LiveRoute(WG, "home-wg"), route(subject = LiveRoutes.proxmox(7)))
    }

    private fun route(
        tunnels: Map<Int, TunnelStatus> = mapOf(WG to status("home-wg", TunnelStates.RUNNING)),
        subject: String = HOST,
        use: String? = null,
    ) = LiveRoutes.route(LiveRoutes.through.value, tunnels, subject, use)

    private fun status(name: String, state: String) = TunnelStatus(0, 0, 0, 0, state = state, name = name)

    private fun transport(): TerminalSession = mockk<TerminalSession>(relaxed = true).also {
        val closed = MutableStateFlow(false)
        every { it.output } returns emptyFlow()
        every { it.closed } returns closed
        every { it.exitStatus } returns MutableStateFlow(null)
        every { it.remoteExited } returns MutableStateFlow(false)
        every { it.close() } answers { closed.value = true }
    }

    private companion object {
        const val WG = 3
        val HOST = LiveRoutes.host(7)
    }
}

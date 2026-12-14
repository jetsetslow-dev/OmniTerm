package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.HTTP_PROBE_PORTS
import com.jetsetslow.omniterm.ui.activeHttpProbe
import com.jetsetslow.omniterm.ui.probePort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Port probing against loopback servers this test owns: a closed port is "Closed" however it is
 * probed, a server that accepts and says nothing is "Open", and a server trickling header bytes
 * cannot hold the probe past its deadline. Ephemeral ports only — nothing here depends on the
 * workstation's own services (the one exception checks first and skips what is genuinely open).
 */
class ProbePortTest {

    private fun closedEphemeralPort(): Int = ServerSocket(0).use { it.localPort }

    private fun rawConnectable(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 300)
            true
        }
    } catch (_: Exception) {
        false
    }

    /** A one-connection loopback server on an ephemeral port; [handler] runs on a daemon thread. */
    private fun serveOnce(handler: (Socket) -> Unit): Pair<ServerSocket, Int> {
        val server = ServerSocket(0)
        Thread {
            try {
                server.accept().use(handler)
            } catch (_: Exception) {
                // Closed by the test when the probe is done.
            }
        }.apply { isDaemon = true }.start()
        return server to server.localPort
    }

    @Test
    fun httpProbeReportsClosedForAClosedLoopbackPort() {
        val closed = closedEphemeralPort()
        assertEquals("Closed", activeHttpProbe("127.0.0.1", closed, deadlineMs = 1_500))
        assertEquals("Closed", probePort("127.0.0.1", closed, deadlineMs = 1_500, forceHttp = true))
    }

    @Test
    fun httpRoutedPortsReportClosedWhenNothingListens() {
        for (port in HTTP_PROBE_PORTS) {
            // A port something on this machine really serves is open, and saying so is correct:
            // only a port nothing listens on may be asserted closed.
            if (!rawConnectable(port)) {
                assertEquals("port $port", "Closed", probePort("127.0.0.1", port, deadlineMs = 1_500))
            }
        }
    }

    @Test
    fun closedPortIsClosedForANonHttpPortToo() {
        assertEquals("Closed", probePort("127.0.0.1", closedEphemeralPort(), deadlineMs = 1_500))
    }

    @Test
    fun silentServerThatAcceptsIsOpenWithinTheDeadline() {
        val (server, port) = serveOnce { Thread.sleep(4_000) }
        server.use {
            val started = System.nanoTime()
            assertEquals("Open", activeHttpProbe("127.0.0.1", port, deadlineMs = 800))
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("returned within the deadline, took ${elapsedMs}ms", elapsedMs < 2_500)

            val startedAgain = System.nanoTime()
            assertEquals("Open", probePort("127.0.0.1", port, deadlineMs = 800))
            val elapsedAgain = (System.nanoTime() - startedAgain) / 1_000_000
            assertTrue("non-HTTP probe too, took ${elapsedAgain}ms", elapsedAgain < 2_500)
        }
    }

    @Test
    fun httpResponseIsLabelledWithItsStatusAndServer() {
        val (server, port) = serveOnce { socket ->
            socket.getOutputStream().write(
                "HTTP/1.1 200 OK\r\nServer: ProbeTest/1.0\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII),
            )
            socket.getOutputStream().flush()
        }
        server.use {
            assertEquals(
                "Open (HTTP: HTTP/1.1 200 OK; Server: ProbeTest/1.0)",
                activeHttpProbe("127.0.0.1", port, deadlineMs = 2_000),
            )
        }
    }

    @Test
    fun tricklingHeadersReturnWithinTheDeadline() {
        val (server, port) = serveOnce { socket ->
            val out = socket.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            try {
                // A header byte every 60ms and never the blank line: a per-read timeout would
                // restart on each byte and wait forever.
                while (true) {
                    Thread.sleep(60)
                    out.write('X'.code)
                    out.flush()
                }
            } catch (_: Exception) {
                // The probe hung up at its deadline.
            }
        }
        server.use {
            val started = System.nanoTime()
            val result = activeHttpProbe("127.0.0.1", port, deadlineMs = 700)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals("Open (HTTP: HTTP/1.1 200 OK)", result)
            assertTrue("returned within the deadline, took ${elapsedMs}ms", elapsedMs < 2_500)
        }
    }

    @Test
    fun bannerIsLabelledForANonHttpPort() {
        val (server, port) = serveOnce { socket ->
            socket.getOutputStream().write("SSH-2.0-ProbeTest_9\r\n".toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()
        }
        server.use {
            assertEquals("Open (Banner: SSH-2.0-ProbeTest_9)", probePort("127.0.0.1", port, deadlineMs = 2_000))
        }
    }
}

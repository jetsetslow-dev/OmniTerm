package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in physical-device integration checks for every executable Network Tools path. */
@RunWith(AndroidJUnit4::class)
class E2eNetworkToolsTest {
    @Test
    fun exerciseEveryNetworkToolAgainstDisposableLab() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("omniterm_e2e_network") == "yes")
        val host = requireNotNull(args.getString("host")?.takeIf(String::isNotBlank))
        // The fleet host as the phone's own LAN reaches it, which is not the same address as
        // `host`: `host` is 127.0.0.1 through adb reverse mappings, while a LAN sweep covers the
        // phone's Wi-Fi/Ethernet subnet only (LanNetwork.scope) -- 127.0.0.1 is loopback, never in
        // that subnet, so no sweep can ever report it. On an emulator the LAN address of the host
        // machine is 10.0.2.2; test-hosts.sh supplies it as `network_host` (or an explicit
        // network_host=... on a physical device), and the default below keeps a bare
        // `host=127.0.0.1` invocation on an emulator pointing at the same place.
        val networkHost = args.getString("network_host")?.takeIf(String::isNotBlank)
            ?: if (host == "127.0.0.1") "10.0.2.2" else host
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val vm = AppViewModel(app)

        vm.startPing(host, 2)
        await("ping", 15_000) { !vm.pingRunning }
        assertTrue(vm.pingLines.joinToString("\n"), vm.pingLines.any { it.contains("bytes from", true) })

        vm.startTraceroute(host)
        await("traceroute", 75_000) { !vm.tracerouteRunning }
        assertTrue(vm.tracerouteLines.joinToString("\n"), vm.tracerouteLines.isNotEmpty())

        // Every scanned port is one the repository's own fleet publishes. This used to scan 22 and
        // assert it open, which silently required the DEVELOPER MACHINE to be running sshd -- a
        // dependency on the workstation rather than on the fixture, and one that passes or fails
        // for reasons that have nothing to do with the app. The fleet's SSH port is used instead.
        val sshPort = args.getString("ssh_port")?.toIntOrNull() ?: 2201
        val openPorts = listOf(21, sshPort, 445, 1080, 8080, 8081, 8888)
        val closedPort = 65500
        vm.portScannerTarget = host
        // Deliberately keeps a duplicate entry and an unparseable token: deduplication and invalid
        // input are part of what the range parser has to get right.
        vm.portScannerRange = (openPorts + closedPort).joinToString(",") + ",not-a-port,$sshPort"
        vm.runPortScanner()
        await("port scan", 20_000) { !vm.isPortScannerScanning && vm.portScannerResults.isNotEmpty() }
        val ports = vm.portScannerResults.toMap()
        openPorts.forEach { port ->
            assertTrue("$port was ${ports[port]}", ports[port]?.contains("Open") == true)
        }
        assertEquals("Closed", ports[closedPort])
        assertEquals(openPorts.size + 1, ports.size)

        vm.dnsLookupTarget = "example.com"
        vm.dnsLookupType = "A"
        vm.runDnsLookup()
        await("DNS", 20_000) { !vm.isDnsLookupRunning }
        assertTrue(vm.dnsLookupError.orEmpty(), vm.dnsLookupResults.isNotEmpty())

        vm.whoisTarget = "example.com"
        vm.runWhois()
        await("WHOIS", 25_000) { !vm.isWhoisRunning }
        assertTrue(
            "WHOIS produced neither data nor an actionable error",
            vm.whoisResult.isNotBlank() || vm.whoisError?.contains("failed", true) == true,
        )

        vm.speedTestUrl = "https://speed.cloudflare.com/__down?bytes=1048576"
        vm.runSpeedTest()
        await("speed test", 30_000) { !vm.isSpeedTestRunning }
        assertTrue(vm.speedTestError.orEmpty(), vm.speedTestBytes > 0)
        assertNotNull(vm.speedTestMbps)
        assertNotNull(vm.speedTestLatencyMs)

        // Probe the fleet's SSH port in the sweep as well as ping: on the emulator that port
        // answers at networkHost (10.0.2.2) through the emulator's NAT, where the default SSH
        // port 22 is not the fleet's and ICMP to the NAT alias is not promised.
        vm.hostScanSshPort = sshPort.toString()
        vm.refreshLanScan(force = true)
        val lanHost = vm.hostScanResults.firstOrNull { it.ip == networkHost && it.isOnline }
        assertTrue(
            "LAN scan did not find $networkHost (outcome=${vm.lanScanOutcome}, " +
                "found=${vm.hostScanResults.joinToString(",") { "${it.ip}(ssh=${it.sshPort})" }})",
            lanHost != null,
        )
        assertEquals("LAN scan found $networkHost but not on the fleet SSH port $sshPort", sshPort, lanHost?.sshPort)

        val repository = AppRepository(AppDatabase.getDatabase(app))
        // Seed the two tunnels this leg exercises, on the SSH host whose own loopback serves the
        // HTTP origin at 127.0.0.1:8080. They used to be assumed present from E2eLabSeedTest's
        // manual physical-device seed, but the sweep's provisioner (E2eLabHostProvisioner) seeds
        // only the lab host (the runtime fixture at LAB_PORT 2205) and shares, so on a clean
        // install this leg found none. Attaching them to that provisioned host does not work
        // either: the origin (labhttp) shares the `direct` fixture's network namespace, so only
        // direct's SSH port (the fleet SSH port above, 2201) resolves 127.0.0.1:8080 -- from the
        // runtime host that address is its own empty loopback and the tunnel channel is refused.
        // Seed a direct host row (and trust its key) when the suite was given the fleet login,
        // falling back to a provisioned/lab-seeded row on a physical lab where the seeded demo
        // host already is that loopback origin. Existing tunnel rows are re-pointed if needed.
        val allServers = repository.getAllServers()
        val labUser = args.getString("user")?.takeIf(String::isNotBlank)
        val labPass = args.getString("pass")?.takeIf(String::isNotBlank)
        val labServer = allServers.firstOrNull { it.host == host && it.port == sshPort }
            ?: if (labUser != null && labPass != null) {
                E2eLabHosts.add(vm, "E2E Loopback Origin", host, sshPort, labUser, labPass, keepExisting = true)
                    .also { E2eLabHosts.connectOnce(vm, it) }
            } else {
                allServers.firstOrNull { it.name == "E2E Foreground Demo" }
                    ?: allServers.firstOrNull { it.host == host }
            }
        assertNotNull(
            "no loopback-origin lab host row to attach tunnels to (run with lab_host provisioning, user/pass)",
            labServer,
        )
        val seededNames = setOf("E2E Local HTTP", "E2E Dynamic SOCKS")
        if (labServer != null) {
            val wanted = listOf(
                PortForwardEntity(serverId = labServer.id, name = "E2E Local HTTP", kind = "local", bindPort = 19080, destHost = "127.0.0.1", destPort = 8080),
                PortForwardEntity(serverId = labServer.id, name = "E2E Dynamic SOCKS", kind = "dynamic", bindPort = 19081),
            )
            wanted.forEach { want ->
                val existing = repository.getAllPortForwards().firstOrNull { it.name == want.name }
                if (existing == null) {
                    repository.insertPortForward(want)
                } else if (existing.copy(id = 0) != want) {
                    repository.updatePortForward(want.copy(id = existing.id))
                }
            }
        }
        val tunnels = repository.getAllPortForwards().filter { it.name in seededNames }
        assertEquals(2, tunnels.size)
        try {
            tunnels.forEach { tunnel ->
                vm.startTunnel(tunnel)
                await("tunnel ${tunnel.kind}", 20_000) { !vm.isTunnelBusy(tunnel.id) }
                assertTrue(vm.tunnelErrors[tunnel.id].orEmpty(), vm.isTunnelActive(tunnel.id))
                val response = if (tunnel.kind == "dynamic") {
                    httpThroughSocks5(tunnel.bindPort)
                } else {
                    httpThroughLocalForward(tunnel.bindPort)
                }
                assertTrue(response, response.startsWith("HTTP/1.1 200") || response.startsWith("HTTP/1.0 200"))
            }
        } finally {
            tunnels.forEach { vm.stopTunnel(it.id) }
            vm.stopPing()
            vm.stopTraceroute()
            vm.cancelSpeedTest()
        }
    }

    private suspend fun await(label: String, timeoutMs: Long, predicate: () -> Boolean) {
        try {
            withTimeout(timeoutMs) {
                while (!predicate()) delay(100)
            }
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$label did not finish within ${timeoutMs}ms", timeout)
        }
    }

    private fun httpThroughLocalForward(port: Int): String =
        java.net.Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 10_000
            socket.getOutputStream().write("GET / HTTP/1.0\r\nHost: localhost\r\n\r\n".toByteArray())
            socket.getInputStream().bufferedReader().readLine().orEmpty()
        }

    private fun httpThroughSocks5(port: Int): String =
        java.net.Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 10_000
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            assertEquals(5, input.read())
            assertEquals(0, input.read())
            output.write(byteArrayOf(5, 1, 0, 1, 127, 0, 0, 1, 0x1f, 0x90.toByte()))
            output.flush()
            val reply = ByteArray(10)
            var offset = 0
            while (offset < reply.size) {
                val read = input.read(reply, offset, reply.size - offset)
                check(read > 0) { "SOCKS proxy closed during CONNECT" }
                offset += read
            }
            assertEquals("SOCKS CONNECT failed", 0, reply[1].toInt())
            output.write("GET / HTTP/1.0\r\nHost: localhost\r\n\r\n".toByteArray())
            output.flush()
            input.bufferedReader().readLine().orEmpty()
        }
}

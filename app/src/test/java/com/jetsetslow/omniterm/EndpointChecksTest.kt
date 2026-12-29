package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.PhoneEndpointChecks
import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.PingEvent
import kotlinx.coroutines.flow.Flow
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class EndpointChecksTest {
    @get:Rule val jdkProviders = JdkSecurityProviders()

    @Test
    fun aTlsTargetMayBeAHostAHostAndPortAnIpv6AddressOrAUrl() {
        assertEquals("nas.lan" to 443, EndpointChecks.tlsEndpoint("", "nas.lan"))
        assertEquals("example.com" to 443, EndpointChecks.tlsEndpoint("example.com", "nas.lan"))
        assertEquals("example.com" to 8443, EndpointChecks.tlsEndpoint("example.com:8443", "nas.lan"))
        assertEquals("2001:db8::1" to 443, EndpointChecks.tlsEndpoint("2001:db8::1", "nas.lan"))
        assertEquals("2001:db8::1" to 9443, EndpointChecks.tlsEndpoint("[2001:db8::1]:9443", "nas.lan"))
        assertEquals("example.com" to 443, EndpointChecks.tlsEndpoint("https://example.com/status", "nas.lan"))
        assertEquals("example.com" to 8443, EndpointChecks.tlsEndpoint("https://example.com:8443/", "nas.lan"))
        assertNull(EndpointChecks.tlsEndpoint("example.com:http", "nas.lan"))
        assertNull(EndpointChecks.tlsEndpoint("[2001:db8::1", "nas.lan"))
        assertNull(EndpointChecks.tlsEndpoint("two words", "nas.lan"))
    }

    @Test
    fun aUrlCheckAddsHttpsAndTakesOnlyWebAddresses() {
        assertEquals("https://example.com/health", EndpointChecks.checkUrl("example.com/health"))
        assertEquals("http://10.0.0.5:8080/", EndpointChecks.checkUrl(" http://10.0.0.5:8080/ "))
        assertNull(EndpointChecks.checkUrl(""))
        assertNull(EndpointChecks.checkUrl("ftp://example.com"))
        assertNull(EndpointChecks.checkUrl("https://"))
        // What was typed is kept exactly, escapes and all.
        assertEquals(
            "https://example.com:8443/a%20b?x=1&y=%26#top",
            EndpointChecks.checkUrl("example.com:8443/a%20b?x=1&y=%26#top"),
        )
        assertEquals("https://[2001:db8::1]:9443/up", EndpointChecks.checkUrl("[2001:db8::1]:9443/up"))
        assertEquals("https://example.com", EndpointChecks.checkUrl("example.com"))
        assertEquals("https://example.com/up", EndpointChecks.checkUrl("//example.com/up"))
        assertNull(EndpointChecks.checkUrl("two words"))
        assertNull(EndpointChecks.checkUrl("/health"))
    }

    /**
     * The address table: [EndpointChecks.checkUrl] and [EndpointChecks.hostAndPort] (default
     * port 443) on the same input. Rows without an underscore record what the old code did —
     * including user info and an out-of-range port being kept exactly as typed, [checkUrl]
     * returning the typed text, and [hostAndPort] falling back to the default port — so only
     * the underscore rows may change.
     */
    @Test
    fun theAddressTableKeepsEveryResultExceptUnderscoreHosts() {
        val table = listOf(
            Triple("https://example.com/health", "https://example.com/health", "example.com" to 443),
            Triple("http://10.0.0.5:8080/", "http://10.0.0.5:8080/", "10.0.0.5" to 8080),
            Triple("https://[2001:db8::1]:9443/up", "https://[2001:db8::1]:9443/up", "2001:db8::1" to 9443),
            Triple("HTTPS://EXAMPLE.COM/X", "HTTPS://EXAMPLE.COM/X", "EXAMPLE.COM" to 443),
            Triple("https://example.com./x", "https://example.com./x", "example.com." to 443),
            Triple(
                "https://example.com:8443/a%20b?x=1&y=%26#top",
                "https://example.com:8443/a%20b?x=1&y=%26#top",
                "example.com" to 8443,
            ),
            Triple("https://example.com:080/x", "https://example.com:080/x", "example.com" to 80),
            Triple("https://example.com:65535/x", "https://example.com:65535/x", "example.com" to 65535),
            Triple("https://user@example.com/x", "https://user@example.com/x", "example.com" to 443),
            Triple("https://user:pass@example.com/x", "https://user:pass@example.com/x", "example.com" to 443),
            Triple("https://example.com@evil.com/x", "https://example.com@evil.com/x", "evil.com" to 443),
            Triple("https://example.com:0/x", "https://example.com:0/x", "example.com" to 443),
            Triple("https://example.com:99999/x", "https://example.com:99999/x", "example.com" to 443),
            Triple("https://example.com:/x", "https://example.com:/x", "example.com" to 443),
            Triple("ftp://example.com/x", null, "example.com" to 443),
            Triple("https://", null, null),
            Triple("https:///path", null, null),
            Triple("https://exam ple.com/x", null, null),
            Triple("https://example.com/x y", null, null),
            Triple("https://example.com/x\ty", null, null),
            Triple("https://exam\u0001ple.com/x", null, null),
            Triple("https://2001:db8::1/x", null, null),
            Triple("https://[2001:db8::1/x", null, null),
            Triple("https://[2001:db8::1]]/x", null, null),
            Triple("https://:8080/x", null, null),
            Triple("https://example.com:8080:9090/x", null, null),
            Triple("https://example.com:abc/x", null, null),
            Triple("https://%65xample.com/x", null, null),
            Triple("https://exam!ple.com/x", null, null),
            Triple("https://.example.com/x", null, null),
            Triple("https://-bad.example.com/x", null, null),
            Triple("https://bad-.example.com/x", null, null),
            Triple("https://münchen.example/x", null, null),
            Triple("https:example.com", null, null),
            Triple("https://user@@example.com/x", null, null),
            Triple("https://my_server.example.com/x", "https://my_server.example.com/x", "my_server.example.com" to 443),
            Triple(
                "https://my_server.example.com:8443/x",
                "https://my_server.example.com:8443/x",
                "my_server.example.com" to 8443,
            ),
            Triple("http://my_server/x", "http://my_server/x", "my_server" to 443),
            Triple("https://_dmarc.example.com/x", "https://_dmarc.example.com/x", "_dmarc.example.com" to 443),
            Triple(
                "https://a_b_c.example.com:12345/p?q#f",
                "https://a_b_c.example.com:12345/p?q#f",
                "a_b_c.example.com" to 12345,
            ),
            Triple(
                "https://my_server.example.com./x",
                "https://my_server.example.com./x",
                "my_server.example.com." to 443,
            ),
            Triple(
                "https://user@my_server.example.com/x",
                "https://user@my_server.example.com/x",
                "my_server.example.com" to 443,
            ),
            Triple(
                "https://my_server.example.com:99999/x",
                "https://my_server.example.com:99999/x",
                "my_server.example.com" to 443,
            ),
            Triple("https://my_server.example.com:/x", "https://my_server.example.com:/x", "my_server.example.com" to 443),
            Triple("ftp://my_server.example.com/x", null, "my_server.example.com" to 443),
            Triple("https://my_server.example.com:abc/x", null, null),
            Triple("https://my_server.example.com:8080:9090/x", null, null),
            Triple("https://my_server.example.com/x y", null, null),
            Triple("https://-my_server.example.com/x", null, null),
            Triple("https://my_server-.example.com/x", null, null),
            Triple("https://my_server..example.com/x", null, null),
            Triple("https://.my_server.example.com/x", null, null),
            Triple("https://user@@my_server.example.com/x", null, null),
        )
        for ((input, checked, hostAndPort) in table) {
            assertEquals("checkUrl($input)", checked, EndpointChecks.checkUrl(input))
            assertEquals("hostAndPort($input)", hostAndPort, EndpointChecks.hostAndPort(input, 443))
        }
        // Without a scheme the same names gain https://, kept as typed.
        assertEquals(
            "https://my_server.example.com/health",
            EndpointChecks.checkUrl("my_server.example.com/health"),
        )
        assertEquals(
            "https://my_server.example.com:8443/a",
            EndpointChecks.checkUrl("my_server.example.com:8443/a"),
        )
        assertEquals("https://_dmarc.example.com", EndpointChecks.checkUrl("_dmarc.example.com"))
        // A bare underscore host and port needed no URL parsing and already worked.
        assertEquals("my_server.example.com" to 8443, EndpointChecks.hostAndPort("my_server.example.com:8443", 443))
        assertEquals("my_server.example.com" to 443, EndpointChecks.hostAndPort("my_server.example.com", 443))
        assertEquals("my_server.example.com" to 443, EndpointChecks.tlsEndpoint("my_server.example.com", "nas.lan"))
        // As a URL they now give the TLS and TCP checks the same host and port.
        assertEquals(
            "my_server.example.com" to 443,
            EndpointChecks.tlsEndpoint("https://my_server.example.com/status", "nas.lan"),
        )
        assertEquals(
            "my_server.example.com" to 8443,
            EndpointChecks.tlsEndpoint("https://my_server.example.com:8443/", "nas.lan"),
        )
        assertEquals(
            "my_server.example.com" to 8443,
            EndpointChecks.tcpEndpoint("https://my_server.example.com:8443/", "nas.lan"),
        )
    }

    @Test
    fun aWebCheckNamingTheTunnelAddressByAnUnderscoreHostIsRefusedThroughTheTunnel() {
        fun rule(target: String) = AlertRuleEntity(
            serverId = 1, metricName = EndpointChecks.URL_CHECK, thresholdValue = 1f, severity = "WARNING", target = target,
        )
        // The tunnel opener is never called: the own-address refusal happens before any fetch.
        val result = PhoneEndpointChecks.run(
            rule("http://my_server.example.com/health"), "nas.lan",
            tunnel = { Socket() }, tunnelHost = "my_server.example.com",
        )
        assertNull(result.value)
        assertEquals(EndpointChecks.NOT_THROUGH_TUNNEL, result.summary)
    }

    @Test
    fun aFetchResolvesAnUnderscoreHostInsideItsDeadline() {
        val lookedUp = java.util.concurrent.CopyOnWriteArrayList<String>()
        val original = PhoneEndpointChecks.addressLookup
        PhoneEndpointChecks.addressLookup = { host -> lookedUp.add(host); null }
        try {
            val (value, problem) = PhoneEndpointChecks.fetch("http://my_server.example.com:8080/ok", 2_000)
            assertEquals(EndpointChecks.URL_NO_RESPONSE, value)
            assertEquals("could not resolve my_server.example.com", problem)
            assertEquals(listOf("my_server.example.com"), lookedUp.toList())
        } finally {
            PhoneEndpointChecks.addressLookup = original
        }
    }

    @Test
    fun aConnectCheckDialsAnUnderscoreHostThroughItsResolvedAddress() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { loopback ->
            val original = PhoneEndpointChecks.addressLookup
            PhoneEndpointChecks.addressLookup = { host ->
                if (host == "my_server.example.com") InetAddress.getByName("127.0.0.1") else InetAddress.getByName(host)
            }
            try {
                val (value, problem) = PhoneEndpointChecks.connect("my_server.example.com", loopback.localPort, 5_000)
                assertNull(problem)
                assertTrue("connected: $value", value >= 0f)
            } finally {
                PhoneEndpointChecks.addressLookup = original
            }
        }
    }

    @Test
    fun aCertificateCheckReadsTheLeafForAnUnderscoreHostThroughItsResolvedAddress() {
        val fixture = com.jetsetslow.omniterm.data.SelfSignedCertificate()
        fixture.serverContext.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            var serverSide: Result<Unit>? = null
            val accepting = thread {
                serverSide = runCatching { (server.accept() as SSLSocket).use { it.startHandshake() } }
            }
            val original = PhoneEndpointChecks.addressLookup
            PhoneEndpointChecks.addressLookup = { host ->
                if (host == "my_server.example.com") InetAddress.getByName("127.0.0.1") else InetAddress.getByName(host)
            }
            try {
                val cert = PhoneEndpointChecks.serverCertificate("my_server.example.com", server.localPort, 5_000)
                assertEquals("CN=pve1.omniterm.invalid", cert.subjectX500Principal.name)
            } finally {
                PhoneEndpointChecks.addressLookup = original
            }
            accepting.join(5_000)
            assertTrue("the handshake was refused: $serverSide", serverSide?.isFailure == true)
        }
    }

    @Test
    fun aCertificateThePhoneRejectsIsStillReadForItsExpiry() {
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        assumeTrue("the JDK's keytool is required", keytool.canExecute())
        val dir = Files.createTempDirectory("omniterm-tls-check").toFile()
        try {
            // A self-signed certificate made here, valid for 30 days, which no trust store holds.
            val store = File(dir, "server.p12")
            val password = "fixture-only"
            val made = ProcessBuilder(
                keytool.absolutePath, "-genkeypair", "-alias", "server", "-keyalg", "EC", "-keysize", "256",
                "-dname", "CN=omniterm-tls-check", "-validity", "30", "-storetype", "PKCS12",
                "-keystore", store.absolutePath, "-storepass", password, "-keypass", password,
            ).redirectErrorStream(true).start()
            val output = made.inputStream.bufferedReader().readText()
            assertEquals(output, 0, made.waitFor())
            val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, password.toCharArray()) } }
            val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                .apply { init(keys, password.toCharArray()) }.keyManagers
            val context = SSLContext.getInstance("TLS").apply { init(keyManagers, null, null) }
            context.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                var serverSide: Result<Unit>? = null
                val accepting = thread {
                    serverSide = runCatching { (server.accept() as SSLSocket).use { it.startHandshake() } }
                }
                val cert = PhoneEndpointChecks.serverCertificate("127.0.0.1", server.localPort, 5_000)
                accepting.join(5_000)

                assertEquals("CN=omniterm-tls-check", cert.subjectX500Principal.name)
                val days = EndpointChecks.daysLeft(cert.notAfter.time, System.currentTimeMillis())
                assertTrue("about 30 days left: $days", days > 29f && days <= 30.01f)
                // The phone's trust check still ran and refused the handshake: the certificate was
                // only read, and nothing was sent over a connection it does not trust.
                assertTrue("the handshake was refused: $serverSide", serverSide?.isFailure == true)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun tlsBreachesAtOrBelowItsDaysAndUrlOnFailureOrSlowness() {
        val tls = AlertRuleEntity(serverId = 1, metricName = EndpointChecks.TLS_EXPIRY, thresholdValue = 14f, severity = "WARNING")
        assertFalse(EndpointChecks.breached(tls, 30f))
        assertTrue(EndpointChecks.breached(tls, 14f))
        assertTrue(EndpointChecks.breached(tls, -2f))
        val url = AlertRuleEntity(serverId = 1, metricName = EndpointChecks.URL_CHECK, thresholdValue = 2000f, severity = "WARNING")
        assertFalse(EndpointChecks.breached(url, 300f))
        assertTrue(EndpointChecks.breached(url, 2500f))
        assertTrue(EndpointChecks.breached(url, -503f))
        assertTrue(EndpointChecks.breached(url, EndpointChecks.URL_NO_RESPONSE))
    }

    @Test
    fun readingsAreSaidInWords() {
        val day = 24L * 60 * 60 * 1000
        assertEquals(41.5f, EndpointChecks.daysLeft(notAfter = 83 * day, now = 41 * day + day / 2), 0.001f)
        assertEquals("41 days left", EndpointChecks.describe(EndpointChecks.TLS_EXPIRY, 41.5f))
        assertEquals("1 day left", EndpointChecks.describe(EndpointChecks.TLS_EXPIRY, 1.2f))
        assertEquals("less than a day left", EndpointChecks.describe(EndpointChecks.TLS_EXPIRY, 0.3f))
        assertEquals("expired 3 days ago", EndpointChecks.describe(EndpointChecks.TLS_EXPIRY, -3.4f))
        assertEquals("320 ms", EndpointChecks.describe(EndpointChecks.URL_CHECK, 320.4f))
        assertEquals("HTTP 503", EndpointChecks.describe(EndpointChecks.URL_CHECK, -503f))
        assertEquals("no response", EndpointChecks.describe(EndpointChecks.URL_CHECK, EndpointChecks.URL_NO_RESPONSE))
    }

    @Test
    fun aFetchReportsTheResponseTimeAnHttpErrorOrNoResponse() {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/ok") { it.sendResponseHeaders(200, -1); it.close() }
        server.createContext("/moved") { it.responseHeaders.add("Location", "/ok"); it.sendResponseHeaders(302, -1); it.close() }
        server.createContext("/down") { it.sendResponseHeaders(503, -1); it.close() }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val (ok, okProblem) = PhoneEndpointChecks.fetch("$base/ok", 5_000)
            assertTrue("a response time, not a failure: $ok", ok >= 0f)
            assertNull(okProblem)
            assertTrue(PhoneEndpointChecks.fetch("$base/moved", 5_000).first >= 0f)
            assertEquals(-503f, PhoneEndpointChecks.fetch("$base/down", 5_000).first)
        } finally {
            server.stop(0)
        }
        // A port nothing listens on: free one, then close it.
        val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(EndpointChecks.URL_NO_RESPONSE, PhoneEndpointChecks.fetch("http://127.0.0.1:$closedPort/", 5_000).first)
    }

    @Test
    fun aFetchAbandonsARedirectLoopInsteadOfFollowingItForever() {
        // Redirects are followed by hand with a hard hop cap, each hop resolved inside the one
        // deadline: a self-redirect must fail as too many redirects, not loop (the automatic
        // follower's cap was its own, and its per-hop resolution was unbounded).
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/loop") { it.responseHeaders.add("Location", "/loop"); it.sendResponseHeaders(302, -1); it.close() }
        server.createContext("/chain") { ex ->
            val hop = ex.requestURI.path.removePrefix("/chain").toIntOrNull() ?: 0
            if (hop >= 3) {
                ex.sendResponseHeaders(200, -1)
            } else {
                ex.responseHeaders.add("Location", "/chain${hop + 1}")
                ex.sendResponseHeaders(302, -1)
            }
            ex.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val (loopValue, loopProblem) = PhoneEndpointChecks.fetch("$base/loop", 5_000)
            assertEquals(EndpointChecks.URL_NO_RESPONSE, loopValue)
            assertTrue("loop problem: $loopProblem", loopProblem!!.contains("redirect"))
            // A short chain inside the cap still lands.
            assertTrue(PhoneEndpointChecks.fetch("$base/chain0", 5_000).first >= 0f)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aDnsLookupEndsAtItsDeadlineDespiteAStreamOfStrayReplies() {
        // The server answers the query with wrong-id replies every 40ms for 3.5s. A fixed
        // per-receive timeout would restart on each stray packet and wait out the stream; the
        // overall deadline must end the lookup at 900ms instead.
        val server = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            val buf = ByteArray(512)
            val queryPacket = DatagramPacket(buf, buf.size)
            runCatching { server.receive(queryPacket) }.getOrElse { return@thread }
            val stray = buf.copyOf(queryPacket.length)
            stray[0] = (stray[0].toInt() + 1).toByte()
            stray[2] = 0x81.toByte()
            stray[3] = 0x80.toByte()
            val until = System.nanoTime() + 3_500_000_000L
            while (!server.isClosed && System.nanoTime() < until) {
                runCatching { server.send(DatagramPacket(stray, stray.size, queryPacket.address, queryPacket.port)) }
                Thread.sleep(40)
            }
        }
        try {
            val started = System.nanoTime()
            val (value, _) = PhoneEndpointChecks.dnsLookup("example.com", "127.0.0.1", server.localPort, 900)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(EndpointChecks.URL_NO_RESPONSE, value)
            assertTrue("ended at the 900ms deadline, took ${elapsedMs}ms", elapsedMs < 2_500)
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    @Test
    fun aLostAQueryStillLetsTheAaaaAnswer() {
        // A resolver that drops the A query (ordinary UDP loss) but answers AAAA at once. The
        // check must ask AAAA within the same deadline instead of reporting "no response".
        val server = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val asked = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val worker = thread(isDaemon = true) {
            val buf = ByteArray(512)
            repeat(2) {
                val packet = DatagramPacket(buf, buf.size)
                runCatching { server.receive(packet) }.getOrElse { return@thread }
                val query = buf.copyOf(packet.length)
                val type = ((query[query.size - 4].toInt() and 0xff) shl 8) or (query[query.size - 3].toInt() and 0xff)
                asked += type
                if (type != 1) {
                    query[2] = (query[2].toInt() or 0x80).toByte()
                    query[3] = 0
                    query[6] = 0; query[7] = 1
                    runCatching { server.send(DatagramPacket(query, query.size, packet.address, packet.port)) }
                }
            }
        }
        try {
            val (value, problem) = PhoneEndpointChecks.dnsLookup("example.com", "127.0.0.1", server.localPort, 1_200)
            assertNull(problem)
            assertTrue("a lookup with an AAAA answer succeeds: $value", value >= 0f)
            assertEquals(listOf(1, 28), asked.toList())
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    @Test
    fun aTargetNamingTheTunnelAddressIsTheHostsOwnAddress() {
        fun rule(metric: String, target: String) =
            AlertRuleEntity(serverId = 1, metricName = metric, thresholdValue = 1f, severity = "WARNING", target = target)
        val tunnel = AtomicInteger()
        // A stand-in tunnel socket: like a real tunnel socket it takes the unresolved address
        // the check hands it and connects on its own side (here, to the loopback listener),
        // rather than resolving the tunnel address locally.
        val openTunnel: () -> Socket = {
            tunnel.incrementAndGet()
            object : Socket() {
                override fun connect(address: java.net.SocketAddress, timeout: Int) {
                    super.connect(InetSocketAddress("127.0.0.1", (address as InetSocketAddress).port), timeout)
                }
            }
        }
        val noPing = object : PingEngine {
            override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?): Flow<PingEvent> =
                error("pinged $target directly")
            override suspend fun reachable(target: String, timeoutMs: Int): Boolean = error("probed $target directly")
        }

        // TCP to the tunnel address goes through the tunnel, at that address — never direct.
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { loopback ->
            val tcp = PhoneEndpointChecks.run(
                rule(EndpointChecks.TCP_PORT, "127.0.0.1:${loopback.localPort}"), "nas.lan",
                tunnel = openTunnel, tunnelHost = "127.0.0.1",
            )
            val tcpValue = tcp.value
            assertTrue("connected through the tunnel: ${tcp.summary}", tcpValue != null && tcpValue >= 0f)
            assertEquals("the tunnel opener carried it", 1, tunnel.get())
        }

        // Ping, web and DNS naming the tunnel address are refused, not run against it directly.
        val ping = PhoneEndpointChecks.run(
            rule(EndpointChecks.PING, "127.0.0.1"), "nas.lan",
            tunnel = openTunnel, tunnelHost = "127.0.0.1", tunnelName = "home-wg", pings = noPing,
        )
        assertNull(ping.value)
        assertEquals(EndpointChecks.pingNotThroughTunnel("home-wg"), ping.summary)

        val web = PhoneEndpointChecks.run(
            rule(EndpointChecks.URL_CHECK, "http://127.0.0.1/health"), "nas.lan",
            tunnel = openTunnel, tunnelHost = "127.0.0.1",
        )
        assertNull(web.value)
        assertEquals(EndpointChecks.NOT_THROUGH_TUNNEL, web.summary)

        val dns = PhoneEndpointChecks.run(
            rule(EndpointChecks.DNS_CHECK, "example.com@127.0.0.1"), "nas.lan",
            tunnel = openTunnel, tunnelHost = "127.0.0.1",
        )
        assertNull(dns.value)
        assertEquals(EndpointChecks.NOT_THROUGH_TUNNEL, dns.summary)
        assertEquals("example.com @ 127.0.0.1", dns.target)
    }

    /**
     * A resolver that never answers (a blackhole DNS): every direct check must still return
     * inside its own budget, because the lookup rides the abandoned-thread bound instead of
     * the JDK resolver's unbounded wait. The sleeping lookups are left on daemon threads.
     */
    private fun withBlockingResolver(block: () -> Unit) {
        val original = PhoneEndpointChecks.addressLookup
        PhoneEndpointChecks.addressLookup = {
            Thread.sleep(60_000)
            InetAddress.getByName("127.0.0.1")
        }
        try {
            block()
        } finally {
            PhoneEndpointChecks.addressLookup = original
        }
    }

    @Test
    fun aConnectCheckGivesUpOnResolutionInsideItsTimeout() = withBlockingResolver {
        val started = System.nanoTime()
        val (value, problem) = PhoneEndpointChecks.connect("blackhole.invalid", 443, timeoutMs = 300)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(EndpointChecks.URL_NO_RESPONSE, value)
        assertTrue("$problem", problem!!.contains("could not resolve"))
        assertTrue("took ${elapsedMs}ms", elapsedMs < 5_000)
    }

    @Test
    fun aDnsLookupGivesUpOnResolutionInsideItsTimeout() = withBlockingResolver {
        val started = System.nanoTime()
        val (value, problem) = PhoneEndpointChecks.dnsLookup("example.com", "blackhole.invalid", 53, timeoutMs = 300)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(EndpointChecks.URL_NO_RESPONSE, value)
        assertTrue("$problem", problem!!.contains("could not resolve"))
        assertTrue("took ${elapsedMs}ms", elapsedMs < 5_000)
    }

    @Test
    fun aCertificateCheckGivesUpOnResolutionInsideItsTimeout() = withBlockingResolver {
        val started = System.nanoTime()
        val failure = runCatching { PhoneEndpointChecks.serverCertificate("blackhole.invalid", 443, timeoutMs = 300) }
            .exceptionOrNull()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("$failure", failure is java.io.IOException && failure.message!!.contains("could not resolve"))
        assertTrue("took ${elapsedMs}ms", elapsedMs < 5_000)
    }

    @Test
    fun anIpLiteralNeedsNoResolverEvenWhenItWouldBlock() = withBlockingResolver {
        assertEquals("127.0.0.1", PhoneEndpointChecks.resolveBounded("127.0.0.1", timeoutMs = 1)!!.hostAddress)
        assertTrue(PhoneEndpointChecks.resolveBounded("::1", timeoutMs = 1)!!.isLoopbackAddress)
    }
}

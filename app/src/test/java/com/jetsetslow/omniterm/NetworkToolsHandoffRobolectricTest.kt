package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.PhoneEndpointChecks
import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.PingEvent
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.tunnel.HostRoute
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.readName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.Executors

/**
 * Network Tools' scan-result handoffs and stops: picking a second host while a tool is still
 * running stops AND joins the old run before starting on the new target, so the new run is never
 * swallowed by the still-running guard and the old run never writes into the new target's tab.
 * Also: a tunnel address picked from a saved host is refused by every phone-side tool, and Stop
 * ends a blocked run (closing its socket) instead of leaving it hanging.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class NetworkToolsHandoffRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    /** Every echo answers at once, except [holding]'s, which waits until cancelled. */
    private class HoldingPingEngine(private val holding: String) : PingEngine {
        val asked = CopyOnWriteArrayList<String>()
        override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?): Flow<PingEvent> = flow {
            asked += target
            emit(PingEvent.Started(target, target))
            if (target == holding) awaitCancellation()
            emit(PingEvent.Reply(1, target, 1.0f, ttl = 64, bytes = 64))
        }.flowOn(Dispatchers.IO)

        override suspend fun reachable(target: String, timeoutMs: Int): Boolean = true
    }

    @Test
    fun tracerouteHandoffWhileRunningTracesTheNewTarget() = withModel { _, model, main, _ ->
        val engine = HoldingPingEngine(holding = "192.0.2.10")
        withContext(main) {
            model.pingEngine = engine
            model.startTraceroute("192.0.2.10")
        }
        waitWhileOnMain(main, 5_000) { !model.tracerouteRunning || engine.asked.isEmpty() }
        withContext(main) { model.tracerouteTargetFromScan("192.0.2.11") }
        waitWhileOnMain(main, 10_000) {
            model.tracerouteRunning || model.tracerouteLines.none { it == "Trace complete." }
        }
        withContext(main) {
            assertFalse(model.tracerouteRunning)
            assertEquals(listOf("192.0.2.10", "192.0.2.11"), engine.asked.toList())
            assertTrue("the new target's trace is shown: ${model.tracerouteLines}",
                model.tracerouteLines.any { it.contains("192.0.2.11") })
        }
    }

    @Test
    fun portScanHandoffWhileRunningScansTheNewTargetOnly() = withModel { _, model, main, _ ->
        val enteredOld = CompletableDeferred<Unit>()
        val releaseOld = CountDownLatch(1)
        val probed = CopyOnWriteArrayList<String>()
        withContext(main) {
            model.portScanProbe = { target, _ ->
                probed += target
                if (target == "192.0.2.10") {
                    enteredOld.complete(Unit)
                    releaseOld.await(10, TimeUnit.SECONDS)
                    "Open (old)"
                } else {
                    "Open (new)"
                }
            }
            model.portScannerTarget = "192.0.2.10"
            model.portScannerRange = "22"
            model.runPortScanner()
        }
        withTimeout(5_000) { enteredOld.await() }
        withContext(main) { model.portScanTargetFromScan("192.0.2.11") }
        releaseOld.countDown()
        waitWhileOnMain(main, 10_000) { model.isPortScannerScanning || model.portScannerResults.isEmpty() }
        withContext(main) {
            assertFalse(model.isPortScannerScanning)
            assertEquals(listOf(22 to "Open (new)"), model.portScannerResults.toList())
            assertEquals(listOf("192.0.2.10", "192.0.2.11"), probed.toList())
        }
    }

    /** A one-answer A response for [name] -> [ip], with the query's own id. */
    private fun dnsA(responseQuery: ByteArray, name: String, ip: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val dos = java.io.DataOutputStream(out)
        dos.write(responseQuery, 0, 2)
        dos.writeShort(0x8180)
        dos.writeShort(1)
        dos.writeShort(1)
        dos.writeShort(0)
        dos.writeShort(0)
        for (label in name.split(".")) {
            dos.writeByte(label.length)
            dos.write(label.toByteArray(Charsets.US_ASCII))
        }
        dos.writeByte(0)
        dos.writeShort(1)
        dos.writeShort(1)
        dos.writeShort(0xC00C)
        dos.writeShort(1)
        dos.writeShort(1)
        dos.writeInt(60)
        dos.writeShort(4)
        ip.split(".").forEach { dos.writeByte(it.toInt()) }
        dos.flush()
        return out.toByteArray()
    }

    @Test
    fun dnsHandoffWhileRunningResolvesTheNewTargetOnly() = withModel { _, model, main, _ ->
        val entered = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        withContext(main) {
            model.dnsRawQuery = { query ->
                if (calls.incrementAndGet() == 1) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                dnsA(query, "new.example", "192.0.2.99")
            }
            model.dnsLookupTarget = "old.example"
            model.dnsLookupType = "A"
            model.runDnsLookup()
        }
        withTimeout(5_000) { entered.await() }
        withContext(main) { model.dnsLookupTargetFromScan("new.example") }
        waitWhileOnMain(main, 10_000) { model.isDnsLookupRunning || model.dnsLookupResults.isEmpty() }
        withContext(main) {
            assertFalse(model.isDnsLookupRunning)
            assertEquals(2, calls.get())
            assertEquals(1, model.dnsLookupResults.size)
            assertEquals("new.example", model.dnsLookupResults.single().name)
            assertEquals("192.0.2.99", model.dnsLookupResults.single().value)
            assertNull(model.dnsLookupError)
        }
    }

    @Test
    fun whoisHandoffWhileRunningAsksAboutTheNewTargetOnly() = withModel { _, model, main, _ ->
        val enteredOld = CompletableDeferred<Unit>()
        val releaseOld = CountDownLatch(1)
        val asked = CopyOnWriteArrayList<String>()
        withContext(main) {
            model.whoisQuery = { _, target, _ ->
                asked += target
                if (target == "old.example") {
                    enteredOld.complete(Unit)
                    releaseOld.await(10, TimeUnit.SECONDS)
                    "old whois text"
                } else {
                    "new whois text"
                }
            }
            model.whoisTarget = "old.example"
            model.runWhois()
        }
        withTimeout(5_000) { enteredOld.await() }
        withContext(main) { model.whoisTargetFromScan("new.example") }
        releaseOld.countDown()
        waitWhileOnMain(main, 10_000) { model.isWhoisRunning || model.whoisResult.isEmpty() }
        withContext(main) {
            assertFalse(model.isWhoisRunning)
            assertEquals("new whois text", model.whoisResult)
            assertEquals(listOf("old.example", "new.example"), asked.toList())
        }
    }

    /**
     * Round-2 N11: both WHOIS legs share ONE deadline. The referral leg must receive only what
     * the first leg left of the budget — previously each leg got a fresh full timeout, so a
     * slow first server plus a slow referral held the lookup for twice the budget.
     */
    @Test
    fun whoisReferralLegSharesTheFirstLegsDeadline() = withModel { _, model, main, _ ->
        val remainingSeen = CopyOnWriteArrayList<Long>()
        withContext(main) {
            model.whoisQuery = { server, _, remainingMs ->
                remainingSeen += remainingMs
                if (server == "whois.iana.org") {
                    Thread.sleep(400)
                    "Registrar WHOIS Server: whois.example\n"
                } else {
                    "referral text"
                }
            }
            model.whoisTarget = "example.com"
            model.runWhois()
        }
        waitWhileOnMain(main, 10_000) { model.isWhoisRunning }
        withContext(main) {
            assertFalse(model.isWhoisRunning)
            assertEquals("referral text", model.whoisResult)
            assertEquals(2, remainingSeen.size)
            assertTrue("first leg budget: ${remainingSeen[0]}", remainingSeen[0] in 9_000..10_000)
            assertTrue(
                "referral leg got only the remainder (${remainingSeen[1]} after ${remainingSeen[0]})",
                remainingSeen[1] < remainingSeen[0] - 200L && remainingSeen[1] > 0L,
            )
        }
    }

    /**
     * Round-2 N12: when the DNS tab's overall timeout fires, the tracked socket is closed so a
     * fallback leg blocked in receive() on an IO thread stops at once instead of lingering
     * until its own per-leg timeout (coroutine cancellation alone cannot unblock it).
     */
    @Test
    fun dnsLookupTimeoutClosesTheTrackedSocket() = withModel { _, model, main, _ ->
        val socket = java.net.DatagramSocket()
        withContext(main) {
            model.dnsLookupTimeoutMs = 1_000L
            model.dnsRawQuery = {
                withContext(Dispatchers.IO) {
                    model.dnsActiveSocket = socket
                    val buf = ByteArray(64)
                    socket.receive(java.net.DatagramPacket(buf, buf.size))
                    ByteArray(12)
                }
            }
            model.dnsLookupTarget = "example.com"
            model.runDnsLookup()
        }
        val started = System.nanoTime()
        waitWhileOnMain(main, 10_000) { model.isDnsLookupRunning }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        withContext(main) {
            assertFalse(model.isDnsLookupRunning)
            assertTrue("timeout reported: ${model.dnsLookupError}", model.dnsLookupError.orEmpty().contains("timed out"))
            assertTrue("tracked socket closed by the timeout watchdog", socket.isClosed)
            assertTrue("lookup ended promptly (${elapsedMs}ms)", elapsedMs < 5_000)
        }
        runCatching { socket.close() }
    }

    /**
     * Round-2 N20: a speed test resolves its endpoint through the bounded resolver BEFORE
     * connecting, so a blackhole name fails inside the resolve budget instead of holding the
     * test in HttpURLConnection's unbounded lookup.
     */
    @Test
    fun speedTestFailsFastWhenTheEndpointCannotResolveInBudget() = withModel { _, model, main, _ ->
        val originalLookup = com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup
        com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup = {
            Thread.sleep(30_000)
            java.net.InetAddress.getByName("127.0.0.1")
        }
        try {
            withContext(main) {
                model.speedTestResolveTimeoutMs = 300L
                model.speedTestUrl = "https://blackhole.invalid/big.bin"
                model.runSpeedTest()
            }
            val started = System.nanoTime()
            waitWhileOnMain(main, 10_000) { model.isSpeedTestRunning }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            withContext(main) {
                assertFalse(model.isSpeedTestRunning)
                assertTrue(
                    "resolve failure reported: ${model.speedTestError}",
                    model.speedTestError.orEmpty().contains("resolve"),
                )
                assertTrue("failed inside the resolve budget (${elapsedMs}ms)", elapsedMs < 5_000)
            }
        } finally {
            com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup = originalLookup
        }
    }

    @Test
    fun stoppingAStuckDnsLookupEndsItWithoutAFailureMessage() = withModel { _, model, main, _ ->
        val entered = CompletableDeferred<Unit>()
        withContext(main) {
            model.dnsRawQuery = {
                entered.complete(Unit)
                awaitCancellation()
            }
            model.dnsLookupTarget = "stuck.example"
            model.runDnsLookup()
        }
        withTimeout(5_000) { entered.await() }
        withContext(main) { model.stopDnsLookup() }
        waitWhileOnMain(main, 5_000) { model.isDnsLookupRunning }
        withContext(main) {
            assertFalse(model.isDnsLookupRunning)
            assertNull("a user stop is not a failure", model.dnsLookupError)
            assertTrue(model.dnsLookupResults.isEmpty())
        }
    }

    @Test
    fun stoppingAPortScanClosesTheSocketItBlocksOn() = withModel { _, model, main, _ ->
        // A silent loopback server: the real probe connects, then blocks reading a banner.
        val server = ServerSocket(0)
        val holder = Thread {
            try {
                server.accept().use { Thread.sleep(30_000) }
            } catch (_: Exception) {
                // Closed with the test.
            }
        }.apply { isDaemon = true }
        holder.start()
        try {
            // The ephemeral port may land in the HTTP set by chance; either probe blocks on read.
            withContext(main) {
                model.portScannerTarget = "127.0.0.1"
                model.portScannerRange = server.localPort.toString()
                model.runPortScanner()
            }
            waitWhileOnMain(main, 5_000) { !model.isPortScannerScanning }
            // Give the probe a moment to be inside its read, then stop: the socket close must
            // end the scan at once rather than at the probe's deadline.
            val started = System.nanoTime()
            withContext(main) { model.stopPortScanner() }
            waitWhileOnMain(main, 5_000) { model.isPortScannerScanning }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("stop ended the scan promptly, took ${elapsedMs}ms", elapsedMs < 4_000)
            withContext(main) {
                assertFalse(model.isPortScannerScanning)
                assertTrue("a stopped scan publishes no results", model.portScannerResults.isEmpty())
            }
        } finally {
            server.close()
        }
    }

    /** A scan's already-found ports join that one run only; the user's own range field is untouched. */
    @Test
    fun portScanFromAScanMergesKnownPortsForOneRunWithoutRewritingTheRange() = withModel { _, model, main, _ ->
        val probed = CopyOnWriteArrayList<Int>()
        withContext(main) {
            model.portScanProbe = { _, port -> probed += port; "Open" }
            model.portScannerRange = "22"
            model.portScanTargetFromScan("192.0.2.11", knownOpenPorts = listOf(445, 22))
        }
        waitWhileOnMain(main, 10_000) { model.isPortScannerScanning || model.portScannerResults.isEmpty() }
        withContext(main) {
            assertFalse(model.isPortScannerScanning)
            assertEquals("the known ports were probed in this run", listOf(22, 445), probed.sorted())
            assertEquals("the user's range is not rewritten forever", "22", model.portScannerRange)
        }
    }

    @Test
    fun stoppingAPortScanKeepsThePortsThatAlreadyCompleted() = withModel { _, model, main, _ ->
        val enteredSecond = CompletableDeferred<Unit>()
        val releaseSecond = CountDownLatch(1)
        withContext(main) {
            model.portScanProbe = { _, port ->
                if (port == 22) {
                    "Open"
                } else {
                    enteredSecond.complete(Unit)
                    releaseSecond.await(10, TimeUnit.SECONDS)
                    "Open (late)"
                }
            }
            model.portScannerTarget = "192.0.2.10"
            model.portScannerRange = "22,80"
            model.runPortScanner()
        }
        withTimeout(5_000) { enteredSecond.await() }
        // The first port's result is published while the second is still being probed.
        waitWhileOnMain(main, 5_000) { model.portScannerResults.none { it.first == 22 } }
        withContext(main) { model.stopPortScanner() }
        releaseSecond.countDown()
        waitWhileOnMain(main, 5_000) { model.isPortScannerScanning }
        withContext(main) {
            assertFalse(model.isPortScannerScanning)
            assertEquals(
                "the completed port is kept and the stopped one never lands",
                listOf(22 to "Open"),
                model.portScannerResults.toList(),
            )
        }
    }

    @Test
    fun anUnresolvablePortScanTargetIsOneErrorAndNoProbes() = withModel { _, model, main, _ ->
        val resolves = AtomicInteger()
        val probed = CopyOnWriteArrayList<Int>()
        withContext(main) {
            model.portScanResolveHost = { resolves.incrementAndGet(); null }
            model.portScanProbe = { _, port -> probed += port; "Open" }
            model.portScannerTarget = "no-such-host.invalid"
            model.portScannerRange = "22,80"
            model.runPortScanner()
        }
        waitWhileOnMain(main, 5_000) { model.isPortScannerScanning }
        withContext(main) {
            assertFalse(model.isPortScannerScanning)
            assertTrue("one clear resolution error: ${model.portScannerError}",
                model.portScannerError?.contains("Could not resolve no-such-host.invalid") == true)
            assertTrue("no per-port Closed results", model.portScannerResults.isEmpty())
            assertTrue("nothing was probed", probed.isEmpty())
            assertEquals("the hostname was resolved once, not per port", 1, resolves.get())
        }
    }

    /** A PTR response for the question in [query]: its name answers `host.example`. */
    private fun dnsPtr(query: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val dos = java.io.DataOutputStream(out)
        dos.write(query, 0, 2)
        dos.writeShort(0x8180)
        dos.writeShort(1)
        dos.writeShort(1)
        dos.writeShort(0)
        dos.writeShort(0)
        dos.write(query, 12, query.size - 12)
        dos.writeShort(0xC00C)
        dos.writeShort(12)
        dos.writeShort(1)
        dos.writeInt(60)
        val rdata = java.io.ByteArrayOutputStream()
        for (label in listOf("host", "example")) {
            rdata.write(label.length)
            rdata.write(label.toByteArray(Charsets.US_ASCII))
        }
        rdata.write(0)
        dos.writeShort(rdata.size())
        dos.write(rdata.toByteArray())
        dos.flush()
        return out.toByteArray()
    }

    @Test
    fun aPtrLookupQueriesTheReverseNameAndShowsTheHost() = withModel { _, model, main, _ ->
        val asked = java.util.concurrent.atomic.AtomicReference<ByteArray>()
        withContext(main) {
            model.dnsRawQuery = { query ->
                asked.set(query.copyOf())
                dnsPtr(query)
            }
            model.dnsLookupTarget = "192.0.2.9"
            model.dnsLookupType = "PTR"
            model.runDnsLookup()
        }
        waitWhileOnMain(main, 10_000) { model.isDnsLookupRunning || model.dnsLookupResults.isEmpty() }
        withContext(main) {
            assertFalse(model.isDnsLookupRunning)
            assertNull(model.dnsLookupError)
            val query = asked.get()
            assertTrue("the resolver was asked", query != null)
            val (name, afterName) = readName(query, 12, query.size)
            assertEquals("9.2.0.192.in-addr.arpa", name)
            assertEquals(12, ((query[afterName].toInt() and 0xFF) shl 8) or (query[afterName + 1].toInt() and 0xFF))
            val record = model.dnsLookupResults.single()
            assertEquals("9.2.0.192.in-addr.arpa", record.name)
            assertEquals("PTR", record.type)
            assertEquals("host.example", record.value)
        }
    }

    /**
     * A saved host reached only through its tunnel, picked by its tunnel address (as the
     * saved-host picker fills it), is refused by Ping, Traceroute, Port Scan, DNS and WHOIS —
     * none of them may probe the tunnel address directly or send it to a public resolver.
     */
    @Test
    fun tunnelAddressIsRefusedByEveryPhoneSideTool() = withModel { repository, model, main, _ ->
        val home = repository.insertTunnel(TunnelEntity(name = "home-wg", config = CONF))
        repository.saveHomeWifi("Home")
        repository.insertServer(
            ServerEntity(name = "nas", host = "nas.lan", port = 22, username = "admin", tunnelId = home, tunnelHost = "10.9.0.7"),
        )
        HostRoute.wifiName = { "Cafe" }
        val engine = FakePingEngine()
        val portProbed = CopyOnWriteArrayList<String>()
        val dnsCalls = AtomicInteger()
        val whoisCalls = AtomicInteger()
        withContext(main) {
            model.pingEngine = engine
            model.portScanProbe = { target, _ -> portProbed += target; "Open" }
            model.dnsRawQuery = { dnsCalls.incrementAndGet(); ByteArray(12) }
            model.whoisQuery = { _, _, _ -> whoisCalls.incrementAndGet(); "should not happen" }
        }

        withContext(main) { model.startPing("10.9.0.7", 3) }
        waitWhileOnMain(main, 5_000) { model.toolPing.running || model.toolPing.end == null }
        withContext(main) {
            assertEquals(
                listOf("Ping through home-wg isn't available yet. This host is reached only through that VPN tunnel here, and a ping from the phone would go to it directly."),
                model.pingLines,
            )
            model.startTraceroute("10.9.0.7")
        }
        waitWhileOnMain(main, 5_000) { model.tracerouteRunning }
        withContext(main) {
            assertEquals(
                listOf("Traceroute through home-wg isn't available yet. This host is reached only through that VPN tunnel here, and a trace from the phone would go to it directly."),
                model.tracerouteLines,
            )
            model.portScannerTarget = "10.9.0.7"
            model.portScannerRange = "22"
            model.runPortScanner()
        }
        waitWhileOnMain(main, 5_000) { model.isPortScannerScanning }
        withContext(main) {
            assertTrue("port scan refused: ${model.portScannerError}",
                model.portScannerError?.startsWith("Port Scan through home-wg") == true)
            assertTrue(model.portScannerResults.isEmpty())
            model.dnsLookupTarget = "10.9.0.7"
            model.runDnsLookup()
        }
        waitWhileOnMain(main, 5_000) { model.isDnsLookupRunning }
        withContext(main) {
            assertTrue("dns refused: ${model.dnsLookupError}",
                model.dnsLookupError?.startsWith("DNS Lookup through home-wg") == true)
            model.whoisTarget = "10.9.0.7"
            model.runWhois()
        }
        waitWhileOnMain(main, 5_000) { model.isWhoisRunning }
        withContext(main) {
            assertTrue("whois refused: ${model.whoisError}",
                model.whoisError?.startsWith("WHOIS Lookup through home-wg") == true)
            assertTrue("nothing was probed", portProbed.isEmpty() && dnsCalls.get() == 0 && whoisCalls.get() == 0)
            assertTrue("nothing was pinged: ${engine.asked}", engine.asked.isEmpty())
        }
    }

    private fun withModel(block: suspend (AppRepository, AppViewModel, CoroutineDispatcher, ViewModelStore) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        val phones = HostRoute.wifiName
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("nettools", model)
            block(repository, model, main, store)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                HostRoute.wifiName = phones
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        const val CONF = "[Interface]\nPrivateKey = a-private-key-for-the-test\n"
    }
}

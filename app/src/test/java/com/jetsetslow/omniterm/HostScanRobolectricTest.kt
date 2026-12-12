package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.LanNetwork
import com.jetsetslow.omniterm.data.LanScan
import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.PingEvent
import com.jetsetslow.omniterm.data.PortProbe
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.SnmpDiscoveryEngine
import com.jetsetslow.omniterm.data.SnmpDiscoverySession
import com.jetsetslow.omniterm.data.SnmpSystem
import com.jetsetslow.omniterm.ui.ScanAdd
import java.util.concurrent.atomic.AtomicInteger
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.AppViewModel.LanScanOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Host Scan sweeps the network the phone is on ([LanNetwork]) with the pings per address the user
 * set, says what it found and where, refuses what it cannot do with the reason, and stops at once
 * when cancelled, keeping what it found.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HostScanRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    /** Answers [answering] at the [answerOn]th try; each of [holding] waits until cancelled. */
    private class Pings(val answering: Set<String>, val answerOn: Int = 1, val holding: Set<String> = emptySet()) : PingEngine {
        val asked = CopyOnWriteArrayList<String>()
        override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?): Flow<PingEvent> = emptyFlow()
        override suspend fun reachable(target: String, timeoutMs: Int): Boolean {
            asked += target
            if (target in answering) return asked.count { it == target } >= answerOn
            if (target in holding) awaitCancellation()
            return false
        }
    }

    private fun scanTest(block: suspend (AppViewModel, CoroutineDispatcher) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("scan", model)
            block(model, main)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private suspend fun waitUntil(main: CoroutineDispatcher, timeoutMs: Long = 20_000, check: AppViewModel.() -> Boolean, model: AppViewModel): Boolean =
        clearsOnMainWithin(main, timeoutMs) { !model.check() }

    @Test
    fun theScanSweepsThePhonesOwnSubnetWithItsPingsPerAddress() = scanTest { model, main ->
        val pings = Pings(answering = setOf("192.0.2.10"), answerOn = 2)
        withContext(main) {
            model.pingEngine = pings
            model.lanLinks = {
                listOf(
                    LanNetwork.Link(LanNetwork.Kind.CELLULAR, "198.51.100.7", 24),
                    LanNetwork.Link(LanNetwork.Kind.WIFI, "192.0.2.9", 29, active = true),
                )
            }
            model.hostScanPings = "3"
            model.startLanScan()
        }
        assertTrue("finished", waitUntil(main, check = { !isLanScanInProgress && lanScanOutcome != null }, model = model))
        val sweep = (9..14).map { "192.0.2.$it" }
        assertEquals("the Wi-Fi's /29, never mobile data", sweep.toSet(), pings.asked.toSet())
        assertEquals("3 tries for one that never answers", 3, pings.asked.count { it == "192.0.2.12" })
        assertEquals("one that answers is not pinged again", 2, pings.asked.count { it == "192.0.2.10" })
        withContext(main) {
            assertEquals(LanScanOutcome.Found(1, "192.0.2.8/29"), model.lanScanOutcome)
            assertEquals(listOf("192.0.2.10"), model.hostScanResults.map { it.ip })
            assertTrue(model.isLanScanFresh())
        }
    }

    @Test
    fun whatAScanCannotDoIsRefusedWithTheReason() = scanTest { model, main ->
        val pings = Pings(answering = emptySet())
        withContext(main) {
            model.pingEngine = pings
            model.lanLinks = { listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "10.1.2.3", 24, active = true)) }
            model.hostScanPings = "0"
            assertNull("not started", model.startLanScan())
            assertEquals(LanScanOutcome.Refused(LanScan.pingsProblem(0)!!), model.lanScanOutcome)
            assertFalse(model.isLanScanInProgress)
            model.hostScanPings = "6"
            assertNull(model.startLanScan())
            model.hostScanPings = "1"
            model.lanLinks = { listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "10.1.2.3", 16, active = true)) }
            model.startLanScan()
        }
        assertTrue(waitUntil(main, check = { !isLanScanInProgress && lanScanOutcome != null }, model = model))
        withContext(main) {
            val refused = model.lanScanOutcome as LanScanOutcome.Refused
            assertTrue(refused.reason, refused.reason.startsWith("This network is a /16 (65,536 addresses)"))
            model.lanLinks = { listOf(LanNetwork.Link(LanNetwork.Kind.CELLULAR, "10.1.2.3", 24, active = true)) }
            model.startLanScan()
        }
        assertTrue(waitUntil(main, check = { !isLanScanInProgress && lanScanOutcome != null }, model = model))
        withContext(main) { assertEquals(LanScanOutcome.Refused(LanNetwork.NO_LAN), model.lanScanOutcome) }
        assertTrue("nothing was pinged: ${pings.asked}", pings.asked.isEmpty())
    }

    /**
     * Switching SNMP off greys its port field out but keeps what was typed there. An emptied one
     * passed the checks (they skip SNMP when it is off) and then ended the app as the scan started.
     */
    @Test
    fun anEmptySnmpPortWithSnmpOffDoesNotStopTheScan() = scanTest { model, main ->
        val pings = Pings(answering = setOf("192.0.2.10"))
        withContext(main) {
            model.pingEngine = pings
            model.portProbe = PortProbe { _, _, _ -> false }
            model.lanLinks = { listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "192.0.2.9", 29, active = true)) }
            model.hostScanSnmp = false
            model.hostScanSnmpPort = ""
            model.startLanScan()
        }
        assertTrue(waitUntil(main, check = { !isLanScanInProgress && lanScanOutcome != null }, model = model))
        withContext(main) { assertEquals(LanScanOutcome.Found(1, "192.0.2.8/29"), model.lanScanOutcome) }
    }

    /** Answers v2c with "public" and v3 discovery at [agent]; counts the sessions opened. */
    private class Discovery(val agent: String) : SnmpDiscoveryEngine {
        val opened = AtomicInteger()
        val asked = CopyOnWriteArrayList<String>()
        override fun openDiscovery(timeoutMs: Long): SnmpDiscoverySession {
            opened.incrementAndGet()
            return object : SnmpDiscoverySession {
                override fun publicSystem(host: String, port: Int): SnmpSystem? {
                    asked += "$host:$port"
                    return if (host == agent) SnmpSystem("omniterm-snmp-fixture", "Linux omniterm") else null
                }
                override fun engineId(host: String, port: Int): ByteArray? =
                    if (host == agent) byteArrayOf(0x80.toByte(), 0x00, 0x1f, 0x88.toByte(), 0x80.toByte(), 1, 2, 3, 4, 5, 6, 7, 8) else null
                override fun close() = Unit
            }
        }
    }

    /**
     * Discovery finds an SNMP agent that drops pings, SSH and Proxmox VE on the ports set under
     * advanced options; adding one opens its editor filled in and saves nothing; with SNMP off no
     * SNMP request goes out.
     */
    @Test
    fun discoveryFindsSnmpSshAndProxmoxAndAddingOneOnlyFillsItsEditor() = scanTest { model, main ->
        val discovery = Discovery(agent = "192.0.2.10")
        val open = setOf("192.0.2.11:2201", "192.0.2.12:8006")
        withContext(main) {
            model.pingEngine = Pings(answering = emptySet())
            model.snmpDiscovery = discovery
            model.portProbe = PortProbe { host, port, _ -> "$host:$port" in open }
            model.lanLinks = { listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "192.0.2.9", 29, active = true)) }
            model.hostScanSnmpPort = "0"
            assertNull(model.startLanScan())
            assertEquals(LanScanOutcome.Refused("The SNMP port must be 1 to 65535."), model.lanScanOutcome)
            model.hostScanSnmpPort = "1161"
            model.hostScanSshPort = "2201"
            model.startLanScan()
        }
        assertTrue(waitUntil(main, check = { !isLanScanInProgress && lanScanOutcome != null }, model = model))
        withContext(main) {
            assertEquals(LanScanOutcome.Found(3, "192.0.2.8/29"), model.lanScanOutcome)
            val found = model.hostScanResults.associateBy { it.ip }
            assertEquals(listOf("192.0.2.10", "192.0.2.11", "192.0.2.12"), model.hostScanResults.map { it.ip })
            val agent = found.getValue("192.0.2.10").snmp!!
            assertEquals(SnmpSystem("omniterm-snmp-fixture", "Linux omniterm"), agent.system)
            assertEquals("Net-SNMP (enterprise 8072)", agent.engineId?.madeBy)
            assertEquals(2201, found.getValue("192.0.2.11").sshPort)
            assertEquals(8006, found.getValue("192.0.2.12").proxmoxPort)
            assertTrue("each address on the SNMP port set: ${discovery.asked}", discovery.asked.all { it.endsWith(":1161") } && discovery.asked.size == 6)

            // Each "Add as …" is the feature's own form, filled in and opened over the scan: the
            // screen stays where it is (owner, 2026-12-08: no screen jumps).
            val shown = model.currentScreen
            assertEquals(
                ScanAdd.Snmp(SnmpDeviceEntity(name = "omniterm-snmp-fixture", host = "192.0.2.10", port = 1161, version = 2, community = "public")),
                model.scanAdds(found.getValue("192.0.2.10")).filterIsInstance<ScanAdd.Snmp>().single(),
            )
            assertEquals(
                ScanAdd.Proxmox(ProxmoxServerEntity(name = "192.0.2.12", host = "192.0.2.12", port = 8006)),
                model.scanAdds(found.getValue("192.0.2.12")).filterIsInstance<ScanAdd.Proxmox>().single(),
            )
            assertEquals(2201, model.scanAdds(found.getValue("192.0.2.11")).filterIsInstance<ScanAdd.Host>().single().prefill.port)
            assertEquals(shown, model.currentScreen)
        }
        delay(300)
        assertTrue("nothing saved without the user", model.snmpDevices.value.isEmpty() && model.proxmoxServers.value.isEmpty())

        // SNMP switched off: no session, no request, and the agent is not found by it.
        val sessions = discovery.opened.get()
        val requests = discovery.asked.size
        withContext(main) {
            model.hostScanSnmp = false
            model.startLanScan()
        }
        assertTrue(waitUntil(main, check = { !isLanScanInProgress && lanScanOutcome != null }, model = model))
        assertEquals(sessions, discovery.opened.get())
        assertEquals(requests, discovery.asked.size)
        withContext(main) { assertEquals(listOf("192.0.2.11", "192.0.2.12"), model.hostScanResults.map { it.ip }) }
    }

    @Test
    fun cancellingStopsTheScanAtOnceAndKeepsWhatItFound() = scanTest { model, main ->
        // The first 32 addresses wait until cancelled: fewer than the scan probes at once
        // (LanScan.CONCURRENCY, 64), so it stays under way, and whatever order its probes start in,
        // the one that answers, far past the first 64, is still reached. Holding every other address
        // let 64 held ones take every place first when threads ran in another order, and the
        // answering one was never asked.
        val held = (1..32).map { "192.0.2.$it" }.toSet()
        val answering = "192.0.2.200"
        val pings = Pings(answering = setOf(answering), holding = held)
        withContext(main) {
            model.pingEngine = pings
            model.portProbe = PortProbe { _, _, _ -> false }
            model.hostScanSnmp = false
            model.lanLinks = { listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "192.0.2.50", 24, active = true)) }
            model.hostScanPings = "1"
            model.startLanScan()
        }
        val found = waitUntil(main, check = { hostScanResults.any { it.ip == answering } }, model = model)
        assertTrue("found the one that answers (${pings.asked.size} addresses asked, $answering ${if (answering in pings.asked) "among them" else "not"})", found)
        val stopped = CompletableDeferred<LanScanOutcome?>()
        withContext(main) {
            model.cancelLanScan()
            // At once: no waiting for the probes still out.
            assertFalse(model.isLanScanInProgress)
            assertNull(model.lanScanProgress)
            stopped.complete(model.lanScanOutcome)
        }
        val cancelled = stopped.await() as LanScanOutcome.Cancelled
        assertEquals("192.0.2.0/24", cancelled.cidr)
        assertEquals(254, cancelled.total)
        assertEquals(1, cancelled.count)
        assertTrue("the held ones were still out: $cancelled", cancelled.done <= 254 - held.size)
        val asked = pings.asked.size
        delay(500)
        assertEquals("no probe starts after a cancel", asked, pings.asked.size)
        withContext(main) {
            assertEquals(listOf(answering), model.hostScanResults.map { it.ip })
            assertFalse("a stopped scan is not a fresh one", model.isLanScanFresh())
        }
    }

    @Test
    fun aCompletedEmptyScanIsFreshForItsSubnetAndStaleOnAnother() = scanTest { model, main ->
        val pings = Pings(answering = emptySet())
        var links = listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "192.0.2.9", 29, active = true))
        withContext(main) {
            model.pingEngine = pings
            model.portProbe = PortProbe { _, _, _ -> false }
            model.hostScanSnmp = false
            model.lanLinks = { links }
            model.startLanScan()
        }
        assertTrue("finished", waitUntil(main, check = { !isLanScanInProgress && lanScanOutcome != null }, model = model))
        withContext(main) {
            assertEquals(LanScanOutcome.Found(0, "192.0.2.8/29"), model.lanScanOutcome)
            assertTrue(model.hostScanResults.isEmpty())
            assertTrue("an empty completed scan is still fresh", model.isLanScanFresh())
            assertTrue(model.isLanScanFresh("192.0.2.8/29"))
            assertFalse("freshness carries the subnet's identity", model.isLanScanFresh("192.0.2.16/29"))
        }
        val askedAfterScan = pings.asked.size
        withContext(main) { model.refreshLanScan(force = false) }
        assertEquals("a picker open reuses the fresh empty result", askedAfterScan, pings.asked.size)

        // On another subnet the same window no longer counts: the refresh sweeps the new /29.
        links = listOf(LanNetwork.Link(LanNetwork.Kind.WIFI, "192.0.2.17", 29, active = true))
        withContext(main) { model.refreshLanScan(force = false) }
        withContext(main) {
            assertEquals(LanScanOutcome.Found(0, "192.0.2.16/29"), model.lanScanOutcome)
            assertTrue("the new subnet was swept: ${pings.asked}", pings.asked.contains("192.0.2.17"))
            assertTrue(model.isLanScanFresh("192.0.2.16/29"))
        }
    }
}

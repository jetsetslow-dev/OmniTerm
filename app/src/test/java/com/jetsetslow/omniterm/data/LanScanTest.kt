package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The sweep's own rules: pings per address 1 to 5 (never until stopped), a cap on probes at once, and its progress. */
class LanScanTest {
    @Test
    fun pingsPerAddressAreOneToFiveAndASweepNeverPingsUntilStopped() {
        assertThat(LanScan.pingsProblem(0)).isEqualTo("A scan has to finish, so it cannot ping until stopped: pick 1 to 5.")
        assertThat(LanScan.pingsProblem(6)).isEqualTo("Pick 1 to 5 pings per address.")
        assertThat(LanScan.pingsProblem(null)).isEqualTo("Pick 1 to 5 pings per address.")
        (1..5).forEach { assertThat(LanScan.pingsProblem(it)).isNull() }
        assertThat(LanScan.DEFAULT_PINGS).isEqualTo(1)
    }

    /** Records every SNMP probe; [agents] answer, by address. */
    private class Snmp(val agents: Map<String, SnmpSystem?> = emptyMap(), val engines: Map<String, ByteArray> = emptyMap()) : SnmpDiscoverySession {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun publicSystem(host: String, port: Int): SnmpSystem? { asked += "v2c $host:$port"; return agents[host] }
        override fun engineId(host: String, port: Int): ByteArray? { asked += "v3 $host:$port"; return engines[host] }
        override fun close() = Unit
    }

    private class Ports(val open: Set<String>) : PortProbe {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun open(host: String, port: Int, timeoutMs: Int): Boolean { asked += "$host:$port"; return "$host:$port" in open }
    }

    private class Pings(val answering: Set<String>) : PingEngine {
        override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?) = kotlinx.coroutines.flow.emptyFlow<PingEvent>()
        override suspend fun reachable(target: String, timeoutMs: Int): Boolean = target in answering
    }

    /**
     * A switch that drops pings but answers SNMP, and a box that answers only SSH, are devices too:
     * the old Host Scan listed only what answered a ping.
     */
    @Test
    fun aDeviceThatAnswersAnyProbeIsFoundWithWhatItAnswered() = runBlocking<Unit> {
        val netSnmp = byteArrayOf(0x80.toByte(), 0x00, 0x1f, 0x88.toByte(), 0x80.toByte(), 1, 2, 3, 4, 5, 6, 7, 8)
        val snmp = Snmp(agents = mapOf("192.0.2.2" to SnmpSystem("core-switch", "Linux 6.1")), engines = mapOf("192.0.2.2" to netSnmp))
        val ports = Ports(open = setOf("192.0.2.3:2201", "192.0.2.4:8006"))
        val options = LanScan.Options(pings = 1, snmpPort = 1161, sshPort = 2201, proxmoxPort = 8006)
        val pings = Pings(answering = setOf("192.0.2.5"))

        val switch = LanScan.probe("192.0.2.2", options, pings, ports, snmp)
        assertThat(switch.answered).isTrue()
        assertThat(switch.pinged).isFalse()
        val snmpFinding = switch.snmp!!
        assertThat(snmpFinding.system).isEqualTo(SnmpSystem("core-switch", "Linux 6.1"))
        assertThat(snmpFinding.engineId!!.madeBy).isEqualTo("Net-SNMP (enterprise 8072)")
        assertThat(snmp.asked).containsAtLeast("v2c 192.0.2.2:1161", "v3 192.0.2.2:1161")

        val ssh = LanScan.probe("192.0.2.3", options, pings, ports, snmp)
        assertThat(ssh.answered).isTrue()
        assertThat(ssh.sshPort).isEqualTo(2201)
        assertThat(ssh.proxmoxPort).isNull()
        assertThat(LanScan.probe("192.0.2.4", options, pings, ports, snmp).proxmoxPort).isEqualTo(8006)
        assertThat(LanScan.probe("192.0.2.5", options, pings, ports, snmp).let { it.pinged && it.snmp == null }).isTrue()
        assertThat(LanScan.probe("192.0.2.6", options, pings, ports, snmp).answered).isFalse()
        assertThat(ports.asked).containsAtLeast("192.0.2.6:2201", "192.0.2.6:8006")
    }

    @Test
    fun withSnmpSwitchedOffNoSnmpRequestIsSent() = runBlocking<Unit> {
        val snmp = Snmp(agents = mapOf("192.0.2.2" to SnmpSystem("core-switch", "")))
        val off = LanScan.probe("192.0.2.2", LanScan.Options(snmp = false), Pings(emptySet()), Ports(emptySet()), snmp)
        assertThat(off.answered).isFalse()
        assertThat(snmp.asked).isEmpty()
    }

    @Test
    fun aPortIsOneTo65535() {
        assertThat(LanScan.portProblem("SNMP", "1161")).isNull()
        assertThat(LanScan.portProblem("SNMP", "0")).isEqualTo("The SNMP port must be 1 to 65535.")
        assertThat(LanScan.portProblem("Proxmox VE", "65536")).isEqualTo("The Proxmox VE port must be 1 to 65535.")
        assertThat(LanScan.portProblem("SSH", "")).isEqualTo("The SSH port must be 1 to 65535.")
    }

    @Test
    fun aSweepProbesAtMostItsCapAtOnceAndCountsEveryAddress() = runBlocking {
        val inFlight = AtomicInteger()
        val most = AtomicInteger()
        val progress = mutableListOf<Int>()
        val addresses = (1..50).map { "192.0.2.$it" }
        val found = LanScan.sweep(addresses, concurrency = 8, onProgress = { done, total ->
            assertThat(total).isEqualTo(50)
            synchronized(progress) { progress += done }
        }) { ip ->
            most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            delay(10)
            inFlight.decrementAndGet()
            ip.takeIf { it.endsWith("7") }
        }
        assertThat(most.get()).isAtMost(8)
        assertThat(most.get()).isGreaterThan(1)
        assertThat(progress.sorted()).isEqualTo((1..50).toList())
        assertThat(found).containsExactly("192.0.2.7", "192.0.2.17", "192.0.2.27", "192.0.2.37", "192.0.2.47").inOrder()
    }

    @Test
    fun aSweepOnSeveralThreadsReportsEveryDoneCountOnce() = runBlocking(Dispatchers.Default) {
        val progress = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val addresses = (1..80).map { "192.0.2.$it" }
        val found = LanScan.sweep(addresses, concurrency = 16, onProgress = { done, total ->
            assertThat(total).isEqualTo(80)
            progress += done
        }) { ip ->
            delay(5)
            ip.takeIf { it.endsWith("9") }
        }
        assertThat(progress.sorted()).isEqualTo((1..80).toList())
        assertThat(found).containsExactly("192.0.2.9", "192.0.2.19", "192.0.2.29", "192.0.2.39", "192.0.2.49", "192.0.2.59", "192.0.2.69", "192.0.2.79").inOrder()
    }
}

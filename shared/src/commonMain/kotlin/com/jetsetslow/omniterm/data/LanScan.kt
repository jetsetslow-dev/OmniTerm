package com.jetsetslow.omniterm.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Host Scan's sweep of the phone's own network ([LanNetwork]): each address probed at most
 * [CONCURRENCY] at a time, with how far it has got, and stopped at once when it is cancelled. Each
 * address gets its pings, SNMP discovery ([SnmpDiscovery], unless switched off) and a TCP check of
 * the SSH and Proxmox VE ports, all at once; one that answers any of them is a device. Plain
 * Kotlin over [PingEngine], [SnmpDiscoverySession] and [PortProbe], so the rules are tested on the
 * JVM and the Go core's engines replace only the adapters.
 */
object LanScan {
    const val MIN_PINGS = 1
    const val MAX_PINGS = 5
    const val DEFAULT_PINGS = 1

    /** Addresses probed at once: a /22 takes 16 rounds. */
    const val CONCURRENCY = 64

    /** How long one ping of one address waits for its answer. */
    const val PING_TIMEOUT_MS = 400

    /** How long a TCP check of one port waits: a LAN host answers in milliseconds. */
    const val PORT_TIMEOUT_MS = 500

    const val SSH_PORT = 22
    const val PROXMOX_PORT = 8006

    /** What a scan sends: [pings] per address, SNMP discovery when [snmp], and the ports it checks. */
    data class Options(
        val pings: Int = DEFAULT_PINGS,
        val snmp: Boolean = true,
        val snmpPort: Int = SnmpDevices.DEFAULT_PORT,
        val sshPort: Int = SSH_PORT,
        val proxmoxPort: Int = PROXMOX_PORT,
    )

    /** What one address answered. [sshPort] and [proxmoxPort] are the ports that were open, or null. */
    data class Answer(
        val pinged: Boolean,
        val snmp: SnmpFinding? = null,
        val sshPort: Int? = null,
        val proxmoxPort: Int? = null,
    ) {
        val answered: Boolean get() = pinged || snmp != null || sshPort != null || proxmoxPort != null
    }

    /** Why a port typed as [text] for [what] cannot be used, or null. */
    fun portProblem(what: String, text: String): String? =
        if (text.trim().toIntOrNull() in 1..65535) null else "The $what port must be 1 to 65535."

    /**
     * Every probe of [address] at once: pings, SNMP over [snmp] (none when null), and the SSH and
     * Proxmox VE ports through [ports]. The blocking ones run on the caller's dispatcher.
     */
    suspend fun probe(
        address: String,
        options: Options,
        ping: PingEngine,
        ports: PortProbe,
        snmp: SnmpDiscoverySession?,
    ): Answer = coroutineScope {
        val pinged = async { answers(ping, address, options.pings) }
        val found = async { snmp?.takeIf { options.snmp }?.let { SnmpDiscovery.probe(it, address, options.snmpPort) } }
        val ssh = async { options.sshPort.takeIf { ports.open(address, it, PORT_TIMEOUT_MS) } }
        val proxmox = async { options.proxmoxPort.takeIf { ports.open(address, it, PORT_TIMEOUT_MS) } }
        Answer(pinged.await(), found.await(), ssh.await(), proxmox.await())
    }

    /** Why [count] pings per address cannot be used, or null. A scan has to finish, so 0 (until stopped) is refused. */
    fun pingsProblem(count: Int?): String? = when {
        count == 0 -> "A scan has to finish, so it cannot ping until stopped: pick $MIN_PINGS to $MAX_PINGS."
        count == null || count !in MIN_PINGS..MAX_PINGS -> "Pick $MIN_PINGS to $MAX_PINGS pings per address."
        else -> null
    }

    /** Whether [target] answers one of [pings] pings, stopping at the first answer. */
    suspend fun answers(ping: PingEngine, target: String, pings: Int, timeoutMs: Int = PING_TIMEOUT_MS): Boolean {
        repeat(pings.coerceIn(MIN_PINGS, MAX_PINGS)) { if (ping.reachable(target, timeoutMs)) return true }
        return false
    }

    /**
     * Probes each of [addresses] with [probe], at most [concurrency] at once, calling [onProgress]
     * with how many are done; what answered comes back in the order of [addresses]. Cancelling the
     * caller cancels every probe and starts no new one.
     */
    suspend fun <T : Any> sweep(
        addresses: List<String>,
        concurrency: Int = CONCURRENCY,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        probe: suspend (String) -> T?,
    ): List<T> = coroutineScope {
        val limiter = Semaphore(concurrency)
        val lock = SyncLock()
        var done = 0
        addresses.map { address ->
            async {
                limiter.withPermit { probe(address) }.also {
                    val n = lock.withLock { ++done }
                    onProgress(n, addresses.size)
                }
            }
        }.awaitAll().filterNotNull()
    }
}

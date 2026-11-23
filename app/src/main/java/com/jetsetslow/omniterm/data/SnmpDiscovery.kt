package com.jetsetslow.omniterm.data

/**
 * Host Scan's SNMP discovery: two read-only probes of each address it sweeps, and nothing else.
 * - SNMP v2c with the community "public" ([COMMUNITY]), the read-only default many devices ship
 *   with: a GET of sysDescr and sysName. No other community is ever sent, so a device's real
 *   community never leaves the phone during a scan.
 * - SNMP v3's own discovery (RFC 3414 §4): a request with no user, no password and no data that
 *   any v3 agent answers with a REPORT carrying its engine ID, even with no community at all.
 * Plain Kotlin: the library sits behind [SnmpDiscoveryEngine] ([Snmp4jEngine] on Android).
 */
object SnmpDiscovery {
    /** The one community a scan uses. */
    const val COMMUNITY = "public"

    /** How long each probe waits for its answer: on a LAN an agent answers in milliseconds. */
    const val TIMEOUT_MS = 800L

    /** What [host]'s agent on [port] answered over [session], or null when neither probe was answered. */
    fun probe(session: SnmpDiscoverySession, host: String, port: Int): SnmpFinding? {
        val system = runCatching { session.publicSystem(host, port) }.getOrNull()
        val engine = runCatching { session.engineId(host, port) }.getOrNull()?.let(EngineIds::parse)
        return if (system == null && engine == null) null else SnmpFinding(system, engine)
    }
}

/** What one address's SNMP agent said: its system over v2c with "public", and its v3 engine ID. */
data class SnmpFinding(val system: SnmpSystem?, val engineId: EngineId?) {
    val v2c: Boolean get() = system != null
    val v3: Boolean get() = engineId != null
}

/** A device's sysName and sysDescr. */
data class SnmpSystem(val name: String, val description: String)

/** One sweep's SNMP probes, over one socket. Thread-safe: the sweep probes many addresses at once. */
interface SnmpDiscoverySession : AutoCloseable {
    /** sysDescr and sysName read with the community "public" over v2c, or null when nothing answered. */
    fun publicSystem(host: String, port: Int): SnmpSystem?

    /** The agent's engine ID from the unauthenticated v3 discovery, or null when nothing answered. */
    fun engineId(host: String, port: Int): ByteArray?
}

/** The SNMP library's discovery: one session for a whole sweep, each probe waiting [timeoutMs] at most. */
fun interface SnmpDiscoveryEngine {
    fun openDiscovery(timeoutMs: Long): SnmpDiscoverySession
}

/**
 * An SNMP engine ID as RFC 3411 lays it out (SnmpEngineID): the [enterprise] that made the agent,
 * named in [maker] when it is a common one, how the rest is built ([format]) and that rest
 * ([detail]: a MAC or IP address, text, or the bytes), with the whole ID in [hex].
 */
data class EngineId(val hex: String, val enterprise: Long, val maker: String?, val format: String, val detail: String) {
    /** "Net-SNMP (enterprise 8072)", or "enterprise 4413". */
    val madeBy: String get() = maker?.let { "$it (enterprise $enterprise)" } ?: "enterprise $enterprise"
}

object EngineIds {
    /** A few makers' private enterprise numbers (IANA), to name what made an agent. */
    private val MAKERS = mapOf(
        9L to "Cisco", 11L to "HP", 311L to "Microsoft", 318L to "APC", 2636L to "Juniper", 4413L to "Broadcom",
        6574L to "Synology", 8072L to "Net-SNMP", 14988L to "MikroTik", 24681L to "QNAP", 41112L to "Ubiquiti",
    )

    /** [bytes] as an engine ID, or null when they are not one (RFC 3411: 5 to 32 octets). */
    fun parse(bytes: ByteArray): EngineId? {
        if (bytes.size !in 5..32) return null
        val u = bytes.map { it.toInt() and 0xFF }
        val enterprise = ((u[0].toLong() and 0x7F) shl 24) or (u[1].toLong() shl 16) or (u[2].toLong() shl 8) or u[3].toLong()
        val hex = hexOf(u)
        val maker = MAKERS[enterprise]
        // The first bit clear: RFC 1910's older layout, 12 octets whose last 8 the maker defines.
        if (u[0] and 0x80 == 0) {
            if (bytes.size != 12) return null
            return EngineId(hex, enterprise, maker, "RFC 1910", hex.substring(8))
        }
        val rest = u.drop(5)
        val (format, detail) = when (val f = u[4]) {
            1 -> "IPv4 address" to (if (rest.size == 4) rest.joinToString(".") else hexOf(rest))
            2 -> "IPv6 address" to (if (rest.size == 16) rest.chunked(2).joinToString(":") { hexOf(it) } else hexOf(rest))
            3 -> "MAC address" to (if (rest.size == 6) rest.joinToString(":") { hexOf(listOf(it)).uppercase() } else hexOf(rest))
            4 -> "text" to rest.map { it.toChar() }.joinToString("").filter { it in ' '..'~' }
            5 -> "octets" to hexOf(rest)
            in 128..255 -> "maker's own" to hexOf(rest)
            else -> "reserved ($f)" to hexOf(rest)
        }
        return EngineId(hex, enterprise, maker, format, detail)
    }

    private fun hexOf(octets: List<Int>) = octets.joinToString("") { it.toString(16).padStart(2, '0') }
}

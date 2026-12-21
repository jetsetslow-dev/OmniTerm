package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.LanNetwork

/**
 * Wake-on-LAN packet building, broadcast derivation and host MAC lookup parsing, plain Kotlin so
 * the exact wire bytes and the parsed command output are pinned by JVM tests. The MAC pattern is
 * compiled once here (it used to be compiled on every validation call); it stays a held pattern,
 * so it must remain valid on Android's ICU regex engine — character classes and quantifiers only,
 * no literal braces or brackets.
 */
internal object WakeOnLan {
    /** Six hex octets in colon form; [isValidMac] normalizes hyphens to colons first, so it
     *  accepts exactly what `macAddressError` accepts (mixed separators included). */
    val MAC_REGEX: Regex = Regex("""^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$""")

    fun isValidMac(mac: String): Boolean = MAC_REGEX.matches(mac.trim().replace('-', ':'))

    /** The six MAC bytes, or null when [mac] is not [isValidMac]. */
    fun macBytes(mac: String): ByteArray? {
        if (!isValidMac(mac)) return null
        val hex = mac.trim().split(":", "-")
        return ByteArray(6) { Integer.parseInt(hex[it], 16).toByte() }
    }

    /**
     * A SecureOn password as six bytes: twelve hex digits, optionally grouped as
     * `AA:BB:CC:DD:EE:FF`. Null (no password) for a blank input; null also for an invalid
     * one — [secureOnError] tells the two apart for the editor, and [packet] refuses an
     * invalid non-blank password instead of silently sending without it.
     */
    fun secureOnBytes(password: String?): ByteArray? {
        val digits = password?.trim()?.replace(":", "")?.replace("-", "") ?: return null
        if (digits.isEmpty()) return null
        if (digits.length != 12 || digits.any { it !in "0123456789abcdefABCDEF" }) return null
        return ByteArray(6) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    /** The stored form of a SecureOn password: twelve lowercase hex digits, or null for none.
     * Hand-encoded: `String.format` without an explicit locale can localise the digits. */
    fun normalizeSecureOn(password: String?): String? =
        secureOnBytes(password)?.let { bytes ->
            val out = CharArray(bytes.size * 2)
            bytes.forEachIndexed { index, byte ->
                val value = byte.toInt() and 0xFF
                out[index * 2] = HEX_DIGITS[value ushr 4]
                out[index * 2 + 1] = HEX_DIGITS[value and 0x0F]
            }
            String(out)
        }

    /** The magic packet for [mac] — 6×0xFF, the MAC 16 times, then the SecureOn password when
     *  one is set — or null when the MAC, or a non-blank password, is invalid. */
    fun packet(mac: String, secureOnPassword: String? = null): ByteArray? {
        val mac = macBytes(mac) ?: return null
        val password = secureOnPassword?.takeIf { it.isNotBlank() }?.let { secureOnBytes(it) ?: return null }
        val bytes = ByteArray(6 + 16 * mac.size + (password?.size ?: 0))
        for (i in 0..5) bytes[i] = 0xff.toByte()
        for (i in 6 until 6 + 16 * mac.size step mac.size) {
            System.arraycopy(mac, 0, bytes, i, mac.size)
        }
        if (password != null) System.arraycopy(password, 0, bytes, 6 + 16 * mac.size, password.size)
        return bytes
    }

    /**
     * The directed broadcast an editor should prefill for [ip]: at [prefixLength] when the LAN
     * scan supplied one (its real subnet), otherwise the documented /24 of an IPv4 address.
     * An IPv6 address has no broadcast: it comes back as itself (a unicast packet to the host)
     * rather than a fabricated ".255". Null for anything that is neither.
     */
    fun directedBroadcast(ip: String, prefixLength: Int? = null): String? {
        val trimmed = ip.trim().trim('[', ']')
        if (trimmed.contains(':')) return trimmed
        return LanNetwork.broadcastAddress(trimmed, prefixLength ?: 24)
    }

    private val WHITESPACE = Regex("\\s+")

    /** An address as the parsers compare it: unbracketed, without an IPv6 zone, lowercase. */
    private fun comparableAddress(raw: String): String =
        raw.trim().substringBefore('(').trim().removeSurrounding("[", "]").substringBefore('%').lowercase()

    /**
     * An interface name that is safe to put in a remote path: what `ip` prints is the remote
     * host's own output, so a name is used for a follow-up command only when it is plain
     * (letters, digits, dot, dash, underscore; no `..`).
     */
    fun isSafeInterfaceName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 32 && name != ".." && !name.contains("..") &&
            name.all { it.isLetterOrDigit() && it.code < 128 || it == '.' || it == '-' || it == '_' }

    /**
     * The stored form of a link-layer address: lowercase, colon separated. Null for anything that
     * is not six hex octets, for the all-zero address (no adapter carries it), and for a
     * multicast or broadcast address (low bit of the first octet set), which no adapter owns.
     */
    fun normaliseMac(raw: String): String? {
        val mac = raw.trim().lowercase().replace('-', ':')
        if (!isValidMac(mac) || mac == "00:00:00:00:00:00") return null
        if (mac.substring(0, 2).toInt(16) and 1 == 1) return null
        return mac
    }

    /**
     * Interfaces carrying [address] in `ip -o addr show` output (IPv4 or IPv6). The address is
     * compared exactly, so 192.168.1.2 never answers for 192.168.1.20. Names that are not
     * plain are dropped (see [isSafeInterfaceName]).
     */
    fun linuxInterfaces(output: String, address: String): List<String> {
        val wanted = comparableAddress(address)
        return output.lineSequence().mapNotNull { line ->
            val tokens = line.trim().split(WHITESPACE)
            val inet = tokens.indexOfFirst { it == "inet" || it == "inet6" }
            if (inet < 1 || inet + 1 >= tokens.size) return@mapNotNull null
            if (comparableAddress(tokens[inet + 1].substringBefore('/')) != wanted) return@mapNotNull null
            tokens[1].trimEnd(':').substringBefore('@').takeIf { isSafeInterfaceName(it) }
        }.distinct().toList()
    }

    /** The link-layer addresses of [interfaces] in `ip -o link` output, in the order printed. */
    fun linuxLinkMacs(output: String, interfaces: Collection<String>): List<String> {
        val wanted = interfaces.map { it.substringBefore('@') }.toSet()
        return output.lineSequence().mapNotNull { line ->
            val tokens = line.trim().split(WHITESPACE)
            if (tokens.size < 2 || tokens[1].trimEnd(':').substringBefore('@') !in wanted) return@mapNotNull null
            val ether = tokens.indexOf("link/ether")
            if (ether < 0 || ether + 1 >= tokens.size) null else normaliseMac(tokens[ether + 1])
        }.distinct().toList()
    }

    /**
     * The link-layer addresses of the `ifconfig` block(s) carrying [address] (macOS and BSD).
     * Each block starts at an unindented `name:` line and holds its own `ether` and `inet` lines,
     * so another adapter's MAC is never taken for this one's.
     */
    fun ifconfigMacs(output: String, address: String): List<String> {
        val wanted = comparableAddress(address)
        val found = mutableListOf<String>()
        var ether: String? = null
        var carries = false
        fun endBlock() {
            if (carries) ether?.let { found += it }
            ether = null
            carries = false
        }
        for (line in output.lineSequence()) {
            if (line.isNotEmpty() && !line[0].isWhitespace() && line.contains(':')) {
                endBlock()
                continue
            }
            val tokens = line.trim().split(WHITESPACE)
            when {
                tokens.size >= 2 && tokens[0] == "ether" -> ether = normaliseMac(tokens[1])
                tokens.size >= 2 && tokens[0] in setOf("inet", "inet6") &&
                    comparableAddress(tokens[1]) == wanted -> carries = true
            }
        }
        endBlock()
        return found.distinct()
    }

    /** The MAC addresses in `Get-NetAdapter | Select-Object -ExpandProperty MacAddress` output. */
    fun powershellMacs(output: String): List<String> =
        output.lineSequence().mapNotNull { normaliseMac(it) }.distinct().toList()

    /**
     * The link-layer addresses of the adapter carrying [address] in `ipconfig /all` output. An
     * adapter block (an unindented line ending in a colon) is read whole, so a later adapter's
     * address is never paired with an earlier one's MAC. Lines are recognised by their value
     * (a MAC, an IP address), not their label, so a localized Windows reads as well as English.
     */
    fun ipconfigMacs(output: String, address: String): List<String> {
        val wanted = comparableAddress(address)
        val found = mutableListOf<String>()
        var physical: String? = null
        var carries = false
        fun endAdapter() {
            if (carries) physical?.let { found += it }
            physical = null
            carries = false
        }
        for (line in output.lineSequence()) {
            if (line.isNotEmpty() && !line[0].isWhitespace() && line.trimEnd().endsWith(':')) {
                endAdapter()
                continue
            }
            // "Label. . . : value", or a bare continuation line holding a further value.
            val value = line.trim().let { it.substringAfter(" : ", it) }
            if (value.isEmpty()) continue
            if (physical == null && value.count { it == '-' } == 5) {
                normaliseMac(value)?.let { physical = it }
            }
            if (comparableAddress(value) == wanted) carries = true
        }
        endAdapter()
        return found.distinct()
    }
}

package com.jetsetslow.omniterm.data



/**
 * The local network a LAN sweep covers: the IPv4 subnet of the Wi-Fi or Ethernet network the phone
 * is on, at its real prefix length. Host Scan (with its SNMP discovery) and the network-share scan
 * both sweep it. Plain Kotlin over what [AndroidLanLinks] reads from Android, so the choice of
 * network and the address arithmetic are tested on the JVM.
 *
 * Host Scan used to take the first IPv4 interface Android listed and assume a /24: on a phone with
 * mobile data or a VPN up that could be the wrong network, and on a /23 it missed half the LAN.
 */
object LanNetwork {
    enum class Kind { WIFI, ETHERNET, VPN, CELLULAR, OTHER }

    /** One IPv4 address the phone has, on a network of [kind]; [active] is the network Android routes over. */
    data class Link(val kind: Kind, val address: String, val prefixLength: Int, val active: Boolean = false)

    /** What a sweep covers, or why it cannot run. */
    sealed interface Scope {
        /** The phone's [address] on [network]/[prefixLength], and the [hosts] to probe there. */
        data class Subnet(val address: String, val network: String, val prefixLength: Int, val hosts: List<String>) : Scope {
            val cidr: String get() = "$network/$prefixLength"
        }

        data class Refused(val reason: String) : Scope
    }

    /** The widest subnet a sweep takes: a /22, 1,022 addresses. */
    const val WIDEST_PREFIX = 22

    /** The narrowest that still has an address other than its own network and broadcast. */
    private const val NARROWEST_PREFIX = 30

    const val NO_LAN = "Join a Wi-Fi or Ethernet network to scan it: a scan never covers mobile data or a VPN."

    /**
     * The subnet of the network the phone is on: the active Wi-Fi or Ethernet network, or else
     * the first Wi-Fi or Ethernet one. VPN and mobile-data addresses are never swept.
     */
    fun scope(links: List<Link>): Scope {
        val lan = links.filter { (it.kind == Kind.WIFI || it.kind == Kind.ETHERNET) && parse(it.address) != null }
        val pick = lan.firstOrNull { it.active } ?: lan.firstOrNull() ?: return Scope.Refused(NO_LAN)
        return subnet(pick.address, pick.prefixLength)
    }

    /**
     * The addresses of [address]'s subnet at [prefixLength], from its first host to its last
     * (network and broadcast left out); refused, with the reason, for one wider than a /22 or
     * without a host address.
     */
    fun subnet(address: String, prefixLength: Int): Scope {
        val ip = parse(address) ?: return Scope.Refused("$address is not an IPv4 address.")
        if (prefixLength !in 0..32) return Scope.Refused("/$prefixLength is not a prefix length.")
        if (prefixLength < WIDEST_PREFIX) {
            val size = 1L shl (32 - prefixLength)
            return Scope.Refused(
                "This network is a /$prefixLength (${grouped(size)} addresses), wider than the " +
                    "/$WIDEST_PREFIX (${grouped((1L shl (32 - WIDEST_PREFIX)) - 2)} addresses) a scan covers, " +
                    "so it was not scanned.",
            )
        }
        if (prefixLength > NARROWEST_PREFIX) return Scope.Refused("A /$prefixLength has no other address to scan.")
        val mask = (0xFFFFFFFFL shl (32 - prefixLength)) and 0xFFFFFFFFL
        val network = ip and mask
        val broadcast = network or (mask.inv() and 0xFFFFFFFFL)
        val hosts = (network + 1 until broadcast).map(::format)
        return Scope.Subnet(format(ip), format(network), prefixLength, hosts)
    }

    /**
     * What a typed share-scan target covers: one address, or a subnet as `a.b.c.d/n` (a /22 to a
     * /30); blank is the phone's own network ([scope]).
     */
    fun targets(input: String, links: List<Link>): Scope {
        val typed = input.trim()
        if (typed.isEmpty()) return scope(links)
        if ('/' !in typed) {
            return if (parse(typed) != null) Scope.Subnet(typed, typed, 32, listOf(typed)) else Scope.Refused(TYPED)
        }
        val prefix = typed.substringAfter('/').toIntOrNull() ?: return Scope.Refused(TYPED)
        if (parse(typed.substringBefore('/')) == null) return Scope.Refused(TYPED)
        return subnet(typed.substringBefore('/'), prefix)
    }

    /** True when [address] is an IPv4 dotted quad (four decimal octets, each 0 to 255). */
    fun isIpv4Address(address: String): Boolean = parse(address) != null

    /**
     * True when [address] is an IPv6 literal: eight hex groups with at most one `::`
     * compression (an embedded dotted quad counts as the last two groups), brackets and a
     * `%zone` suffix tolerated. Purely syntactic — no lookup — so it is safe on a typed
     * address that must be refused before anything is dialled.
     */
    fun isIpv6Address(address: String): Boolean = ipv6Groups(address) != null

    /** [address]'s eight IPv6 groups (0..0xFFFF), or null when it is not an IPv6 literal. */
    fun ipv6Groups(address: String): List<Int>? {
        var text = address.trim().removeSurrounding("[", "]").substringBefore('%')
        if (text.isEmpty() || ':' !in text) return null
        // An embedded IPv4 tail ("::ffff:192.0.2.1") is the last two groups.
        if ('.' in text) {
            val tail = text.substringAfterLast(':')
            val v4 = parse(tail) ?: return null
            val hi = ((v4 shr 16) and 0xFFFF).toString(16)
            val lo = (v4 and 0xFFFF).toString(16)
            text = text.substringBeforeLast(':') + ":$hi:$lo"
        }
        fun groups(part: String): List<Int>? =
            if (part.isEmpty()) emptyList()
            else part.split(':').map { group ->
                if (group.isEmpty() || group.length > 4) return null
                group.toIntOrNull(16)?.takeIf { it in 0..0xFFFF } ?: return null
            }
        val sides = text.split("::")
        return when (sides.size) {
            1 -> groups(sides[0])?.takeIf { it.size == 8 }
            2 -> {
                val head = groups(sides[0]) ?: return null
                val tail = groups(sides[1]) ?: return null
                val explicit = head.size + tail.size
                if (explicit > 7) {
                    null
                } else {
                    head + List(8 - explicit) { 0 } + tail
                }
            }
            else -> null
        }
    }

    /**
     * The broadcast address of [network]'s subnet at [prefixLength] (for example
     * `192.168.5.255` for `192.168.4.0/23`), or null when either part is not usable. This is the
     * address Wake-on-LAN sends its magic packet to: deriving it from the scanned prefix matters
     * on anything wider or narrower than a /24, where a guessed `.255` last octet is wrong.
     */
    fun broadcastAddress(network: String, prefixLength: Int): String? {
        val ip = parse(network) ?: return null
        if (prefixLength !in 0..32) return null
        val mask = (0xFFFFFFFFL shl (32 - prefixLength)) and 0xFFFFFFFFL
        return format((ip and mask) or (mask.inv() and 0xFFFFFFFFL))
    }

    /** The broadcast address of a CIDR such as `192.168.4.0/23`, or null when it is not a CIDR. */
    fun broadcastForCidr(cidr: String): String? {
        val parts = cidr.trim().split('/')
        if (parts.size != 2) return null
        return broadcastAddress(parts[0], parts[1].toIntOrNull() ?: return null)
    }

    /** True when IPv4 [address] lies inside CIDR [cidr]; false for a malformed address or CIDR. */
    fun contains(cidr: String, address: String): Boolean {
        val parts = cidr.trim().split('/')
        if (parts.size != 2) return false
        val network = parse(parts[0]) ?: return false
        val host = parse(address) ?: return false
        val prefixLength = parts[1].toIntOrNull() ?: return false
        if (prefixLength !in 0..32) return false
        val mask = (0xFFFFFFFFL shl (32 - prefixLength)) and 0xFFFFFFFFL
        return (network and mask) == (host and mask)
    }

    private const val TYPED = "Enter an address, or a subnet like 192.168.1.0/24 (a /22 to a /30), or leave it blank on Wi-Fi or Ethernet."

    private fun grouped(n: Long): String = n.toString().reversed().chunked(3).joinToString(",").reversed()

    private fun parse(address: String): Long? {
        val parts = address.trim().split('.')
        if (parts.size != 4) return null
        var value = 0L
        for (part in parts) {
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
            val octet = part.toInt()
            if (octet > 255) return null
            value = (value shl 8) or octet.toLong()
        }
        return value
    }

    private fun format(value: Long): String =
        listOf(24, 16, 8, 0).joinToString(".") { ((value shr it) and 0xFF).toString() }
}

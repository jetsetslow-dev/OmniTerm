package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.LanNetwork

/**
 * Validators for typed numeric input.
 *
 * Every one returns null when the text is usable, or a short reason to show on the field. They exist
 * because the screens used to parse with `text.toIntOrNull() ?: default`: an empty or malformed entry
 * silently became a default, so a saved record held a value the user never typed (a port they never
 * chose, an alert threshold that never fires). Refusing to save is always better than inventing one.
 *
 * Callers should both disable the confirm action while an error is present and surface the message,
 * so the reason is visible rather than the button being mysteriously dead.
 */

/** TCP/UDP port. Rejects 0, which is "any port" to the kernel and never what a user means here. */
fun portError(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return "Required"
    val value = trimmed.toIntOrNull() ?: return "Must be a whole number"
    return if (value !in 1..65535) "Must be 1-65535" else null
}

/** A count that must be at least [min] (retries, replicas, and similar). */
fun countError(input: String, min: Int = 1, max: Int = 9_999): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return "Required"
    val value = trimmed.toIntOrNull() ?: return "Must be a whole number"
    return if (value !in min..max) "Must be $min-$max" else null
}

/** A 0-100 percentage, used for health-score thresholds. */
fun percentError(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return "Required"
    val value = trimmed.toFloatOrNull() ?: return "Must be a number"
    if (!value.isFinite()) return "Must be a number"
    return when {
        value < 0f -> "Must be 0 or more"
        value > 100f -> "Must be 100 or less"
        else -> null
    }
}

/** True when [host] binds only the listening side. Blank is saved and started as 127.0.0.1. */
internal fun isLoopbackBind(host: String): Boolean {
    val h = host.trim()
    if (h.isEmpty() || h.equals("localhost", ignoreCase = true)) return true
    if (LanNetwork.isIpv4Address(h)) return h.substringBefore('.').toInt() == 127
    return LanNetwork.ipv6Groups(h) == listOf(0, 0, 0, 0, 0, 0, 0, 1)
}

/**
 * A Wake-on-LAN target address: where the magic packet is sent. Two shapes are usable:
 *
 * - an IPv4 dotted quad that is neither loopback (127/8) nor the unspecified 0.0.0.0 — a
 *   unicast host address works too (the socket sends with SO_BROADCAST, and a unicast send
 *   still reaches that host), so no subnet is known here to demand a true broadcast, and
 *   refusing every non-broadcast quad would refuse targets that wake fine;
 * - an IPv6 literal that is neither loopback nor unspecified: IPv6 has no broadcast, so the
 *   packet goes to the host's unicast address ([WakeOnLan.directedBroadcast] returns it as
 *   itself), which the send path already dials by name.
 *
 * A hostname is refused (it could resolve anywhere, or nowhere, at send time). Both literal
 * judgements are [LanNetwork]'s, shared with the LAN sweep.
 */
fun broadcastIpError(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return "Required"
    val unusable = "Use a broadcast IPv4 address like 192.168.1.255, or the host's IPv6 address"
    if (LanNetwork.isIpv4Address(trimmed)) {
        val firstOctet = trimmed.substringBefore('.').toInt()
        return if (firstOctet == 127 || trimmed == "0.0.0.0") "That address is loopback or unspecified, not a Wake-on-LAN target" else null
    }
    LanNetwork.ipv6Groups(trimmed)?.let { groups ->
        val loopback = groups == listOf(0, 0, 0, 0, 0, 0, 0, 1)
        val unspecified = groups.all { it == 0 }
        return if (loopback || unspecified) "That address is loopback or unspecified, not a Wake-on-LAN target" else null
    }
    return unusable
}

/**
 * A MAC address in colon or hyphen separated hex, as Wake-on-LAN requires. Separators are
 * normalized first, so a mixed form such as `AA:BB-CC:DD-EE:FF` is accepted here and — because the
 * view model validates with this same function — everywhere else too.
 */
fun macAddressError(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return "Required"
    val normalized = trimmed.replace('-', ':')
    val octets = normalized.split(':')
    if (octets.size != 6 || octets.any { it.length != 2 || it.toIntOrNull(radix = 16) == null }) {
        return "Use the form AA:BB:CC:DD:EE:FF"
    }
    return null
}

/** A SecureOn password is optional: blank is no password, anything else must be 6 bytes. */
fun secureOnError(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    return if (WakeOnLan.secureOnBytes(trimmed) != null) null
    else "Use 6 bytes: 12 hex digits, like A1B2C3D4E5F6"
}

/**
 * Why a Wake-on-LAN target with these fields cannot be saved, or null when it can. The view
 * model returns this to its caller instead of dropping the save, so the editor stays open and
 * shows the reason rather than dismissing as if the target had been saved.
 */
fun wolTargetError(name: String, mac: String, broadcast: String, port: Int, secureOnPassword: String): String? = when {
    name.isBlank() -> "Enter a name for this target."
    macAddressError(mac) != null -> "Use the form AA:BB:CC:DD:EE:FF for the MAC address."
    broadcastIpError(broadcast) != null -> "Use an IPv4 broadcast address like 192.168.1.255, or the host's IPv6 address."
    port !in 1..65535 -> "UDP port must be 1-65535."
    secureOnError(secureOnPassword) != null -> "SecureOn password must be 6 bytes (12 hex digits), or blank."
    else -> null
}

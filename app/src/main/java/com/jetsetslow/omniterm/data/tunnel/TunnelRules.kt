package com.jetsetslow.omniterm.data.tunnel

import java.io.IOException

/**
 * The address a host is dialled at inside a tunnel of [kind], when a connection to [dialled]
 * goes through it. [ownAddress] is the host's own (direct) address, [tunnelAddress] its
 * "address through the tunnel", [accessHosts] a Cloudflare Access tunnel's hostnames and
 * [tunnelName] names the tunnel in an error.
 *
 * Every kind but Access: the host's own name becomes its tunnel address when it has one, and
 * anything else (a proxy, a jump host) keeps its name ([renamed]).
 *
 * Access: always one of [accessHosts], else an error saying what to change. A host address, a
 * mistyped or imported name, a proxy or a jump host that is not in that list never gets the token.
 */
fun TunnelRules.dialHost(
    kind: String, dialled: String, ownAddress: String, tunnelAddress: String, accessHosts: List<String>, tunnelName: String,
    // [ownAddress] and [tunnelAddress] are a linked jump host's, not the host's.
    jumpHost: Boolean = false,
): String {
    if (!sshOnly(kind)) return renamed(dialled, ownAddress, tunnelAddress)
    val another = !dialled.equals(ownAddress.trim(), ignoreCase = true)
    val hop = FirstHop(if (another) TunnelAddress(dialled, "") else TunnelAddress(ownAddress, tunnelAddress), viaHop = another || jumpHost)
    return accessDialled(accessHosts, hop) ?: throw when {
        hop.viaHop -> TunnelCannotCarry(
            "\"$tunnelName\" is a Cloudflare Access tunnel: it reaches only its own Access hostnames, and the proxy or " +
                "jump host \"${hop.dialled}\" is not one of them.",
        )
        tunnelAddress.isBlank() -> IOException(
            "No Access hostname of tunnel \"$tunnelName\" is chosen for \"${ownAddress.trim()}\", so nothing was sent. " +
                "Edit the host or share and choose one.",
        )
        else -> IOException(
            "\"${tunnelAddress.trim()}\" is not one of the Access hostnames of tunnel \"$tunnelName\", so nothing was sent to it. " +
                "Edit this host and choose a listed one, or add it to the tunnel under Tools, VPN tunnels.",
        )
    }
}

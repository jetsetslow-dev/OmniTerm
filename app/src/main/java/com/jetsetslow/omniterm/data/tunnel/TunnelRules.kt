package com.jetsetslow.omniterm.data.tunnel

import com.jetsetslow.omniterm.data.TunnelKinds
import java.io.IOException
import java.util.Locale

/**
 * What a tunnel of each kind carries, and where a host or share is dialled inside it: the one
 * place the host and share forms, Proxmox VE, the checks and [TunnelManager] ask. Pure, no I/O.
 *
 * A Cloudflare Access tunnel is a service token and the Access hostnames the user set it up for,
 * each of which Cloudflare connects to one SSH service. The token goes to those hostnames and
 * nowhere else. Each is a different server, so a host or SFTP share reaches one only by naming it:
 * the forms store the hostname picked, and one that names none is refused, never sent to whichever
 * hostname there is. Nothing but SSH goes through it.
 */
object TunnelRules {
    /** Whether a tunnel of [kind] carries only SSH sessions ([TunnelUse.SSH]): Cloudflare Access. */
    fun sshOnly(kind: String?): Boolean = kind == TunnelKinds.CLOUDFLARE_ACCESS

    /** Whether a tunnel of [kind] can carry a connection for [use]. A tunnel that is gone ([kind] null) is the dial's to refuse. */
    fun carries(kind: String?, use: TunnelUse): Boolean = use == TunnelUse.SSH || !sshOnly(kind)

    /**
     * Why [what] ("Proxmox VE", "an SMB share", "this connection") cannot go through tunnel
     * [tunnelName] of [kind] for [use], or null when it can.
     */
    fun cannotCarry(kind: String?, use: TunnelUse, tunnelName: String, what: String): String? =
        if (carries(kind, use)) null
        else "\"$tunnelName\" is a Cloudflare Access tunnel: it carries SSH only, so $what cannot go through it. " +
            "Pick another tunnel, or None (direct)."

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
    fun dialHost(kind: String, dialled: String, ownAddress: String, tunnelAddress: String, accessHosts: List<String>, tunnelName: String): String {
        if (!sshOnly(kind)) return renamed(dialled, ownAddress, tunnelAddress)
        return accessDialled(accessHosts, dialled, ownAddress, tunnelAddress) ?: throw when {
            viaHop(dialled, ownAddress) -> TunnelCannotCarry(
                "\"$tunnelName\" is a Cloudflare Access tunnel: it reaches only its own Access hostnames, and the proxy or " +
                    "jump host \"$dialled\" is not one of them.",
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

    /** The address a host's connection starts at: its proxy or jump host when it has one, else its [ownAddress]. */
    fun firstHop(proxyType: String, proxyHost: String, ownAddress: String): String =
        (if (proxyType == "none") ownAddress else proxyHost).trim()

    /** Whether a connection that starts at [firstHop] goes to a proxy or jump host, not to [ownAddress] itself. */
    fun viaHop(firstHop: String, ownAddress: String): Boolean = !firstHop.equals(ownAddress.trim(), ignoreCase = true)

    /**
     * The one of an Access tunnel's [accessHosts] a connection that starts at [firstHop] is dialled at,
     * or null when it is refused. A proxy or jump host must be one itself; otherwise [accessHostFor].
     */
    fun accessDialled(accessHosts: List<String>, firstHop: String, ownAddress: String, tunnelAddress: String): String? =
        if (viaHop(firstHop, ownAddress)) hostname(firstHop).takeIf { it in accessHosts }
        else accessHostFor(accessHosts, ownAddress, tunnelAddress)

    /**
     * Which of an Access tunnel's [accessHosts] a host names: the one it picked ([tunnelAddress]), or its
     * [ownAddress] when it picked none and that is one of them. Null otherwise, even when the tunnel has
     * a single hostname: that is one particular server, and this host (bulk edited, imported, cloned)
     * may be another, whose login and commands would go to the wrong machine.
     */
    fun accessHostFor(accessHosts: List<String>, ownAddress: String, tunnelAddress: String): String? =
        hostname(tunnelAddress.ifBlank { ownAddress }).takeIf { it in accessHosts }

    /**
     * What a host's or share's [tunnelAddress] becomes when its Access tunnel's hostnames go from
     * [before] to [after], so it keeps reaching the same Access application: null leaves it as it is.
     * [renames] maps a hostname the user retyped to what it is now. A host that names none of them
     * ([accessHostFor]) uses none, so it neither moves nor keeps one from being removed. Throws
     * [AccessHostInUse] when the hostname it uses is gone.
     */
    fun rehomed(before: List<String>, after: List<String>, renames: Map<String, String>, ownAddress: String, tunnelAddress: String): String? {
        val used = accessHostFor(before, ownAddress, tunnelAddress) ?: return null
        val now = used.takeIf { it in after } ?: renames[used]?.takeIf { it in after } ?: throw AccessHostInUse(used)
        return now.takeIf { accessHostFor(after, ownAddress, tunnelAddress) != it }
    }

    /** The Access hostname "Add host through it" offers: the first no host uses yet ([used]), else the first. */
    fun nextAccessHost(accessHosts: List<String>, used: Collection<String>): String =
        (accessHosts.firstOrNull { it !in used } ?: accessHosts.firstOrNull()).orEmpty()

    /** A hostname as it is stored and compared. */
    fun hostname(typed: String): String = typed.trim().lowercase(Locale.ROOT)

    /** [dialled], or [tunnelAddress] when that is set and [dialled] is the host's own name, [ownAddress]. */
    fun renamed(dialled: String, ownAddress: String, tunnelAddress: String): String =
        if (tunnelAddress.isNotBlank() && dialled.equals(ownAddress.trim(), ignoreCase = true)) tunnelAddress.trim() else dialled
}

/** The Access hostname [hostname] cannot be removed from its tunnel: a host or share uses it. */
class AccessHostInUse(val hostname: String) : Exception(hostname)

/**
 * Where a host's or share's own name goes inside its tunnel: [own] is its own (direct) address,
 * [through] its address through the tunnel ("" for none). [TunnelManager.dial] maps a dialled
 * name with it ([TunnelRules.dialHost]), once it knows the tunnel's kind and Access hostnames.
 */
data class TunnelAddress(val own: String, val through: String)

package com.jetsetslow.omniterm.data

/**
 * Whether a TCP port answers, for the sweeps' port checks (Host Scan's SSH and Proxmox VE badges
 * and common ports, the share scan's services): engine-neutral, so another engine replaces only
 * [EndpointPortProbe].
 */
fun interface PortProbe {
    fun open(host: String, port: Int, timeoutMs: Int): Boolean
}

/** [PortProbe] through [EndpointChecks.connect], the app's TCP check. */
object EndpointPortProbe : PortProbe {
    override fun open(host: String, port: Int, timeoutMs: Int): Boolean = EndpointChecks.connect(host, port, timeoutMs).first >= 0f
}

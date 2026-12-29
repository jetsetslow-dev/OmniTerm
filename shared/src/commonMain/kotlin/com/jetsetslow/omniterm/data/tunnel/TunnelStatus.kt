package com.jetsetslow.omniterm.data.tunnel

/** What the Tunnels screen shows for a tunnel that is up. */
data class TunnelStatus(
    val connections: Int,
    val lastHandshake: Long,
    val bytesIn: Long,
    val bytesOut: Long,
    /** One of [TunnelStates]; a tunnel that is up but not running (signing in) carries nothing. */
    val state: String = TunnelStates.RUNNING,
    /** The page to sign the tunnel in at, while it needs that. */
    val authUrl: String = "",
    /** The phone's own addresses inside the tunnel. */
    val addresses: String = "",
    /** What the user should know about the tunnel now, or "". */
    val problem: String = "",
    /** What the user should know that does not stop the tunnel (an old Headscale), or "". */
    val advice: String = "",
)

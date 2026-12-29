package com.jetsetslow.omniterm.data.tunnel

/** Timing constants for connections that go through a tunnel. */
object TunnelTiming {
    /**
     * How long a connection through a tunnel may take to open: the first may wait for the tunnel
     * to start, and a Tailscale one to sign in and find its peer (15 s on the device suite's
     * Headscale fixture).
     */
    const val TUNNEL_CONNECT_MS = 30_000
}

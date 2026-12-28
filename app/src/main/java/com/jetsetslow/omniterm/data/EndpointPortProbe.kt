package com.jetsetslow.omniterm.data

/** [PortProbe] through [EndpointChecks.connect], the app's TCP check. */
object EndpointPortProbe : PortProbe {
    override fun open(host: String, port: Int, timeoutMs: Int): Boolean = EndpointChecks.connect(host, port, timeoutMs).first >= 0f
}

package com.jetsetslow.omniterm.data

/** [PortProbe] through [PhoneEndpointChecks.connect], the app's TCP check. */
object EndpointPortProbe : PortProbe {
    override fun open(host: String, port: Int, timeoutMs: Int): Boolean = PhoneEndpointChecks.connect(host, port, timeoutMs).first >= 0f
}

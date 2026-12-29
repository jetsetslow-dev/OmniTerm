package com.jetsetslow.omniterm.data.tunnel

import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.orgJsonString
import com.jetsetslow.omniterm.data.orgJsonText
import com.jetsetslow.omniterm.data.readJsonTree

/**
 * A Tailscale tunnel's settings, stored as its configuration (TunnelEntity.config, encrypted) in
 * the JSON the Go library reads (tunnel/omnitunnel/tailscale.go). [controlUrl] is empty for
 * Tailscale's own coordination server, or a Headscale server's address; [authKey] is empty to sign
 * in through the page the tunnel gives instead.
 */
data class TailscaleSettings(
    val controlUrl: String = "",
    val authKey: String = "",
    val hostname: String = "",
) {
    fun toConfig(): String =
        orgJsonText("controlUrl" to controlUrl.trim(), "authKey" to authKey.trim(), "hostname" to hostname.trim())

    /**
     * Whether the control server is reached over plain HTTP across a network: the tunnel then
     * fetches the server's key unencrypted, so anyone on the way could pose as the server. A server
     * on this phone itself (loopback) is no such risk.
     */
    fun plainHttp(): Boolean {
        val url = controlUrl.trim()
        if (!url.startsWith("http://", ignoreCase = true)) return false
        val host = EndpointChecks.schemeHostPort(url).second?.trim('[', ']')?.lowercase() ?: return true
        return !(host == "localhost" || host == "::1" || host.startsWith("127."))
    }

    /** The same tailnet as [other]: one control server, compared without a trailing slash or case. */
    fun sameServerAs(other: TailscaleSettings): Boolean = server(controlUrl) == server(other.controlUrl)

    companion object {
        /** The settings in [config], or null when it is not a Tailscale tunnel's. */
        fun parse(config: String): TailscaleSettings? = runCatching {
            val o = readJsonTree(config) as? Map<*, *> ?: return@runCatching null
            TailscaleSettings(o.orgJsonString("controlUrl").orEmpty(), o.orgJsonString("authKey").orEmpty(), o.orgJsonString("hostname").orEmpty())
        }.getOrNull()

        /** A device name the tailnet takes from a phone's model: letters, digits and hyphens. */
        fun deviceName(model: String): String {
            val base = model.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(50).trim('-')
            return if (base.isEmpty()) "omniterm" else "omniterm-$base"
        }

        private fun server(url: String) = url.trim().trimEnd('/').lowercase()
    }
}

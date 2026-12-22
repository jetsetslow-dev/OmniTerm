package com.jetsetslow.omniterm.data.tunnel

import org.json.JSONArray
import org.json.JSONObject

/**
 * Encrypted in TunnelEntity.config. Neither token field is loaded back into the editor.
 * [hostnames] are the Access applications the user set this service token up for, and the only
 * names it is ever sent to ([TunnelRules.dialHost], and again in the Go library).
 */
data class CloudflareAccessSettings(val hostnames: List<String>, val clientId: String, val clientSecret: String) {
    constructor(hostname: String, clientId: String, clientSecret: String) : this(listOf(hostname), clientId, clientSecret)

    /** One hostname is stored exactly as before there could be several, so older backups still match. */
    fun toConfig(): String {
        val names = cleanHostnames(hostnames)
        val config = JSONObject().put("hostname", names.firstOrNull().orEmpty())
            .put("clientId", tokenValue(clientId)).put("clientSecret", tokenValue(clientSecret))
        if (names.size > 1) config.put("hostnames", JSONArray(names.drop(1)))
        return config.toString()
    }

    /** Fills blank token fields of an edit with [before]'s saved token. */
    fun keepingToken(before: CloudflareAccessSettings?): CloudflareAccessSettings = copy(
        clientId = clientId.ifBlank { before?.clientId.orEmpty() },
        clientSecret = clientSecret.ifBlank { before?.clientSecret.orEmpty() },
    )

    fun forEditor(): CloudflareAccessSettings = copy(clientId = "", clientSecret = "")
    override fun toString(): String = "CloudflareAccessSettings(token=redacted)"

    companion object {
        fun parse(config: String): CloudflareAccessSettings? = runCatching {
            val o = JSONObject(config)
            val more = o.optJSONArray("hostnames") ?: JSONArray()
            CloudflareAccessSettings(
                cleanHostnames(listOf(o.getString("hostname")) + (0 until more.length()).map { more.getString(it) }),
                o.getString("clientId"), o.getString("clientSecret"),
            )
        }.getOrNull()

        fun cleanHostnames(names: List<String>): List<String> = names.map(TunnelRules::hostname).filter { it.isNotEmpty() }.distinct()

        /** Cloudflare shows a new token as two header lines to copy; the header's name is not part of the value. */
        private fun tokenValue(pasted: String): String = pasted.trim().replace(HEADER, "")
        private val HEADER = Regex("^CF-Access-Client-(Id|Secret)\\s*:\\s*", RegexOption.IGNORE_CASE)
    }
}

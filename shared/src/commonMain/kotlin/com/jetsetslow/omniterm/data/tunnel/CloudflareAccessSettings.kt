package com.jetsetslow.omniterm.data.tunnel

import com.jetsetslow.omniterm.data.list
import com.jetsetslow.omniterm.data.orgJsonString
import com.jetsetslow.omniterm.data.orgJsonText
import com.jetsetslow.omniterm.data.readJsonTree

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
        val fields = arrayOf("hostname" to names.firstOrNull().orEmpty(), "clientId" to tokenValue(clientId), "clientSecret" to tokenValue(clientSecret))
        return if (names.size > 1) orgJsonText(*fields, "hostnames" to names.drop(1)) else orgJsonText(*fields)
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
            val o = readJsonTree(config) as? Map<*, *> ?: return@runCatching null
            val names = listOf(o.orgJsonString("hostname")!!) + o.list("hostnames").map { it?.toString() ?: "null" }
            CloudflareAccessSettings(cleanHostnames(names), o.orgJsonString("clientId")!!, o.orgJsonString("clientSecret")!!)
        }.getOrNull()

        fun cleanHostnames(names: List<String>): List<String> = names.map(TunnelRules::hostname).filter { it.isNotEmpty() }.distinct()

        /** Cloudflare shows a new token as two header lines to copy; the header's name is not part of the value. */
        private fun tokenValue(pasted: String): String = pasted.trim().replace(HEADER, "")
        private val HEADER = Regex("^CF-Access-Client-(Id|Secret)\\s*:\\s*", RegexOption.IGNORE_CASE)
    }
}

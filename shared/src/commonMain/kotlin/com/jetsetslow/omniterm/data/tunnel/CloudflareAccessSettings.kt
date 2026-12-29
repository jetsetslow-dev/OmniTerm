package com.jetsetslow.omniterm.data.tunnel

import com.jetsetslow.omniterm.data.encodeJsonString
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
        return buildString {
            append('{')
            append(encodeJsonString("hostname")); append(':'); append(encodeJsonString(names.firstOrNull().orEmpty()))
            append(','); append(encodeJsonString("clientId")); append(':'); append(encodeJsonString(tokenValue(clientId)))
            append(','); append(encodeJsonString("clientSecret")); append(':'); append(encodeJsonString(tokenValue(clientSecret)))
            if (names.size > 1) {
                append(','); append(encodeJsonString("hostnames")); append(':')
                append('[')
                names.drop(1).forEachIndexed { i, name ->
                    if (i > 0) append(',')
                    append(encodeJsonString(name))
                }
                append(']')
            }
            append('}')
        }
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
            val more = o["hostnames"] as? List<*> ?: emptyList<Any?>()
            val hostnames = cleanHostnames(listOf(stringField(o, "hostname")) + more.map { it as String })
            CloudflareAccessSettings(hostnames, stringField(o, "clientId"), stringField(o, "clientSecret"))
        }.getOrNull()

        fun cleanHostnames(names: List<String>): List<String> = names.map(TunnelRules::hostname).filter { it.isNotEmpty() }.distinct()

        /** Cloudflare shows a new token as two header lines to copy; the header's name is not part of the value. */
        private fun tokenValue(pasted: String): String = pasted.trim().replace(HEADER, "")
        private val HEADER = Regex("^CF-Access-Client-(Id|Secret)\\s*:\\s*", RegexOption.IGNORE_CASE)

        private fun stringField(o: Map<*, *>, key: String): String {
            val value = o[key] ?: throw IllegalArgumentException("Missing $key")
            return value as? String ?: throw IllegalArgumentException("$key is not a string")
        }
    }
}

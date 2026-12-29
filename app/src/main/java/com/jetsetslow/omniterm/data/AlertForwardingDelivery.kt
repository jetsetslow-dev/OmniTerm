package com.jetsetslow.omniterm.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Checks, builds and sends the deliveries of [AlertForwarding]. */
object AlertForwardingDelivery {
    /** Why [config] cannot be used, or null when it can. Off is always usable. */
    fun configError(config: AlertForwarding.Config): String? {
        if (!config.enabled) return null
        if (config.kind !in AlertForwarding.KINDS) return "Pick where to forward alerts"
        val url = config.url.trim().ifEmpty { if (config.kind == AlertForwarding.KIND_NTFY) AlertForwarding.DEFAULT_NTFY_SERVER else "" }
        if (url.isEmpty()) return "Enter the server's address"
        if (webAddress(url) == null) return "Enter an http:// or https:// address"
        return when (config.kind) {
            AlertForwarding.KIND_NTFY -> if (!AlertForwarding.TOPIC.matches(config.topic.trim())) "Enter a topic: letters, digits, - and _, up to 64" else null
            AlertForwarding.KIND_GOTIFY -> if (config.token.isBlank()) "Enter the Gotify application token" else null
            else -> null
        }
    }

    /** The delivery for [event], or null when [config] is off, unusable, or skips resolved alerts. */
    fun request(config: AlertForwarding.Config, event: AlertForwarding.Event): AlertForwarding.Request? {
        if (!config.enabled || configError(config) != null) return null
        if (event.resolved && !config.includeResolved) return null
        val base = webAddress(config.url.trim().ifEmpty { AlertForwarding.DEFAULT_NTFY_SERVER }) ?: return null
        val token = config.token.trim()
        val bearer = if (token.isNotEmpty()) mapOf("Authorization" to "Bearer $token") else emptyMap()
        return when (config.kind) {
            // ntfy's JSON publishing goes to the server root and names the topic in the body, which
            // keeps titles in any language out of HTTP headers.
            AlertForwarding.KIND_NTFY -> AlertForwarding.Request(
                url = base.trimEnd('/') + "/",
                headers = bearer,
                body = AlertForwarding.json(
                    "topic" to config.topic.trim(),
                    "title" to event.title,
                    "message" to event.text,
                    "priority" to AlertForwarding.ntfyPriority(event),
                    "tags" to listOf(if (event.resolved) "white_check_mark" else if (event.severity == "CRITICAL") "rotating_light" else "warning"),
                ),
            )
            AlertForwarding.KIND_GOTIFY -> AlertForwarding.Request(
                url = base.trimEnd('/') + "/message",
                headers = mapOf("X-Gotify-Key" to token),
                body = AlertForwarding.json("title" to event.title, "message" to event.text, "priority" to AlertForwarding.gotifyPriority(event)),
            )
            else -> AlertForwarding.Request(
                url = base,
                headers = bearer,
                body = AlertForwarding.json(
                    "source" to "OmniTerm",
                    "event" to if (event.resolved) "resolved" else "triggered",
                    "severity" to event.severity,
                    "host" to event.host,
                    "rule" to event.rule,
                    "title" to event.title,
                    "message" to event.text,
                    "value" to event.value,
                    "threshold" to event.threshold,
                    "time" to isoTime(event.timeMs),
                ),
            )
        }
    }

    /**
     * POSTs [request] and reports how it went. Redirects are not followed: a redirect would take
     * the token to an address the user did not enter, so it is reported instead.
     */
    fun send(request: AlertForwarding.Request, timeoutMs: Int = AlertForwarding.TIMEOUT_MS): AlertForwarding.Outcome {
        val conn = try {
            URI(request.url).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return AlertForwarding.Outcome(false, e.message ?: "not a web address")
        }
        return try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("User-Agent", "OmniTerm alert forwarding")
            request.headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
            val bytes = request.body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val status = conn.responseCode
            when {
                status in 200..299 -> AlertForwarding.Outcome(true, "HTTP $status", status)
                status in 300..399 -> AlertForwarding.Outcome(false, "HTTP $status: redirected to ${conn.getHeaderField("Location") ?: "another address"}; enter that address instead", status)
                else -> AlertForwarding.Outcome(false, "HTTP $status" + (conn.responseMessage?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""), status)
            }
        } catch (e: IOException) {
            AlertForwarding.Outcome(false, e.message ?: e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    private fun webAddress(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val parts = EndpointChecks.schemeHostPort(url)
        if (parts.first?.lowercase() !in setOf("http", "https") || parts.second.isNullOrEmpty()) return null
        return uri.toString()
    }

    private fun isoTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
}

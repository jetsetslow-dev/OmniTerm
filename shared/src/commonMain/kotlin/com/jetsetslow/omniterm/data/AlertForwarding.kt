package com.jetsetslow.omniterm.data

/**
 * Opt-in forwarding of alerts to a service the user runs or picks: an ntfy topic, a Gotify server,
 * or any webhook. Off unless the user sets it up. Only the alert itself is sent: the same title
 * and text as the phone's notification, its severity, host, rule, reading and threshold.
 *
 * [AlertForwardingDelivery.request] builds what to send and does no I/O; [AlertForwardingDelivery.send] delivers it.
 */
object AlertForwarding {
    const val KIND_OFF = "off"
    const val KIND_NTFY = "ntfy"
    const val KIND_GOTIFY = "gotify"
    const val KIND_WEBHOOK = "webhook"
    val KINDS = listOf(KIND_OFF, KIND_NTFY, KIND_GOTIFY, KIND_WEBHOOK)

    const val DEFAULT_NTFY_SERVER = "https://ntfy.sh"

    /** Settings keys. The token is stored encrypted (see AppRepository). */
    const val SETTING_KIND = "alert_forward_kind"
    const val SETTING_URL = "alert_forward_url"
    const val SETTING_TOPIC = "alert_forward_topic"
    const val SETTING_TOKEN = "alert_forward_token"
    const val SETTING_RESOLVED = "alert_forward_resolved"

    const val TIMEOUT_MS = 10_000

    data class Config(
        val kind: String = KIND_OFF,
        val url: String = "",
        val topic: String = "",
        val token: String = "",
        val includeResolved: Boolean = true,
    ) {
        val enabled: Boolean get() = kind != KIND_OFF
    }

    /** One alert opening ([resolved] false) or recovering. [title] and [text] are the notification's. */
    data class Event(
        val resolved: Boolean,
        val severity: String,
        val host: String,
        val rule: String,
        val title: String,
        val text: String,
        val value: Float,
        val threshold: Float,
        val timeMs: Long,
    )

    /** What to send: a JSON POST to [url] with [headers]. */
    data class Request(val url: String, val headers: Map<String, String>, val body: String)

    /** How a delivery went: [ok], or why not, with the HTTP [status] when the server answered. */
    data class Outcome(val ok: Boolean, val detail: String, val status: Int? = null)

    /** True when [config] sends over plain HTTP, so the alert and any token travel in clear text. */
    fun isCleartext(config: Config): Boolean =
        config.enabled && config.url.trim().startsWith("http://", ignoreCase = true)

    /** Worth trying again: no answer, or the server's own error. A refusal (4xx) or redirect is not. */
    fun isRetryable(outcome: Outcome): Boolean = !outcome.ok && (outcome.status == null || outcome.status >= 500)

    val TOPIC = Regex("[A-Za-z0-9_-]{1,64}")

    // ntfy priorities run 1 (min) to 5 (max); Gotify's 0 to 10, where clients alert from 4 or so.
    fun ntfyPriority(event: Event) = when {
        event.resolved -> 3
        event.severity == "CRITICAL" -> 5
        else -> 4
    }

    fun gotifyPriority(event: Event) = when {
        event.resolved -> 2
        event.severity == "CRITICAL" -> 8
        else -> 5
    }

    /** A JSON object of strings, numbers and string lists, in the given order. */
    fun json(vararg fields: Pair<String, Any>): String = fields.joinToString(",", "{", "}") { (key, value) ->
        quote(key) + ":" + when (value) {
            is String -> quote(value)
            is Float -> if (value.isFinite()) value.toString() else "null"
            is Number -> value.toString()
            is List<*> -> value.joinToString(",", "[", "]") { quote(it.toString()) }
            else -> quote(value.toString())
        }
    }

    fun quote(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
        }
        append('"')
    }
}

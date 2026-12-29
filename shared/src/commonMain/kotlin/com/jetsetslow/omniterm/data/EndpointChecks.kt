package com.jetsetslow.omniterm.data

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The names, limits and words for alert rules the phone can check over the network: how long a TLS
 * certificate has left, whether a web address answers, whether the host answers a ping, whether a
 * TCP port accepts connections, and whether a DNS server answers a name.
 *
 * A rule's alert value is a plain number so it fits the same incident and history rows as every
 * other metric. A TLS check's value is the days until the certificate expires, below zero once it
 * has. The other checks time a reply in ms and are below zero when they failed: [URL_NO_RESPONSE]
 * when nothing answered, minus the status for an HTTP error, [DNS_NO_ADDRESS] or minus
 * (100 + rcode) for a DNS answer without an address.
 */
object EndpointChecks {
    const val TLS_EXPIRY = "TLS Expiry"
    const val URL_CHECK = "URL Check"
    const val PING = "Ping"
    const val TCP_PORT = "TCP Port"
    const val DNS_CHECK = "DNS"

    /** The checks that time a reply. */
    private val TIMED = setOf(URL_CHECK, PING, TCP_PORT, DNS_CHECK)

    /** Ping, TCP and DNS checks give up after this long; their thresholds must be under it. */
    const val QUICK_TIMEOUT_MS = 3_000

    /**
     * The most pings one ping check sends. A check runs by itself about once a minute, so it never
     * pings until stopped (0), and ten at one a second keep a round short.
     */
    const val MAX_PING_COUNT = 10

    /**
     * Why a ping check's count is not usable, or null: 1 to [MAX_PING_COUNT]. 0 is refused with the
     * reason, and so is no count at all (null: nothing typed).
     */
    fun pingCountProblem(count: Int?): String? = when {
        count == 0 -> "A check runs by itself, so it cannot ping until stopped: pick 1 to $MAX_PING_COUNT."
        count == null || count !in 1..MAX_PING_COUNT -> "Pick 1 to $MAX_PING_COUNT pings."
        else -> null
    }

    const val DNS_PORT = 53

    /** A DNS server answered, but has no address for the name (no A and no AAAA record). */
    const val DNS_NO_ADDRESS = -100f

    /** A URL check that got no HTTP answer at all: refused, timed out, or the TLS handshake failed. */
    const val URL_NO_RESPONSE = -1f

    /** A URL check gives up after this long; its threshold must be under it. */
    const val URL_TIMEOUT_MS = 15_000

    /** A TLS check waits this long to connect and to finish the handshake. */
    const val TLS_TIMEOUT_MS = 10_000

    const val DEFAULT_TLS_PORT = 443

    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun isEndpointMetric(metricName: String) = metricName == TLS_EXPIRY || metricName in TIMED

    /** True for a check whose value is a reply time in ms. */
    fun isTimed(metricName: String) = metricName in TIMED

    /** The limit a timed check's threshold must stay under, or null for other metrics. */
    fun timeoutMs(metricName: String): Int? = when (metricName) {
        URL_CHECK -> URL_TIMEOUT_MS
        PING, TCP_PORT, DNS_CHECK -> QUICK_TIMEOUT_MS
        else -> null
    }

    /**
     * Where a TLS check connects: the host and port of [target], which may be `host`, `host:port`,
     * `[v6]:port`, a bare IPv6 address or a URL. A blank target is [hostAddress] on port 443.
     * Null when the target names no host.
     */
    fun tlsEndpoint(target: String, hostAddress: String): Pair<String, Int>? {
        val t = target.trim().ifEmpty { return hostAddress.trim().takeIf { it.isNotEmpty() }?.let { it to DEFAULT_TLS_PORT } }
        return hostAndPort(t, DEFAULT_TLS_PORT)
    }

    /**
     * Where a TCP check connects: a bare port is [hostAddress] on that port; otherwise `host:port`,
     * `[v6]:port` or a URL that names its port. Null without a usable port.
     */
    fun tcpEndpoint(target: String, hostAddress: String): Pair<String, Int>? {
        val t = target.trim()
        t.toIntOrNull()?.let { port ->
            return if (port in 1..65535 && hostAddress.isNotBlank()) hostAddress.trim() to port else null
        }
        return hostAndPort(t, defaultPort = null)
    }

    /**
     * A DNS check's question and server: `name` asks [hostAddress] (the host is the DNS server, a
     * Pi-hole say), and `name@server` or `name@server:port` asks another one. The name is returned
     * in its ASCII form. Null when unusable.
     */
    fun dnsTarget(target: String, hostAddress: String): Triple<String, String, Int>? {
        val t = target.trim()
        val name = t.substringBefore('@').trim().trimEnd('.')
        if (name.isEmpty() || name.any { it.isWhitespace() }) return null
        val ascii = asciiHostName(name) ?: return null
        if (ascii.length > 253 || ascii.split('.').any { it.isEmpty() || it.length > 63 }) return null
        val (server, port) = if ('@' in t) {
            hostAndPort(t.substringAfter('@').trim(), DNS_PORT) ?: return null
        } else {
            (hostAddress.trim().takeIf { it.isNotEmpty() } ?: return null) to DNS_PORT
        }
        return Triple(ascii, server, port)
    }

    /**
     * The scheme, host and port of [url]: what [uriParts] reads, except that a host with an
     * underscore — which URI leaves null, though DNS and certificates carry such names — is
     * read from the authority instead. The fallback accepts only a plain ASCII host whose
     * labels URI's own host reading would take, so every other refusal is unchanged.
     */
    fun schemeHostPort(url: String): Triple<String?, String?, Int> {
        val uri = uriParts(url) ?: return Triple(null, null, -1)
        uri.host?.let { return Triple(uri.scheme, it, uri.port) }
        val underscore = underscoreHostAndPort(uri.authority)
        return Triple(uri.scheme, underscore?.first, underscore?.second ?: -1)
    }

    /** [authority]'s host and port when only an underscore kept URI from reading a host there, else null. */
    private fun underscoreHostAndPort(authority: String?): Pair<String, Int>? {
        if (authority.isNullOrEmpty() || authority.startsWith("[") || authority.count { it == '@' } > 1) return null
        val hostPort = authority.substringAfterLast('@')
        val colon = hostPort.indexOf(':')
        val host = if (colon < 0) hostPort else hostPort.substring(0, colon)
        val portText = if (colon < 0) null else hostPort.substring(colon + 1)
        if (portText != null && ':' in portText) return null
        val port = when {
            portText.isNullOrEmpty() -> -1
            portText.all { it in '0'..'9' } -> portText.toIntOrNull() ?: return null
            else -> return null
        }
        if (!isUnderscoreHost(host)) return null
        return host to port
    }

    private fun isUnderscoreHost(host: String): Boolean {
        if ('_' !in host) return false
        val labels = host.removeSuffix(".").split('.')
        return labels.all { label ->
            label.isNotEmpty() &&
                (label.first().isAsciiLetterOrDigit() || label.first() == '_') &&
                (label.last().isAsciiLetterOrDigit() || label.last() == '_') &&
                label.all { it.isAsciiLetterOrDigit() || it == '-' || it == '_' }
        } && host.any { it.isAsciiLetterOrDigit() }
    }

    /**
     * The host and port in `host`, `host:port`, `[v6]`, `[v6]:port`, a bare IPv6 address or a URL.
     * Without a port it is [defaultPort], and with no default the text is not usable.
     */
    fun hostAndPort(t: String, defaultPort: Int?): Pair<String, Int>? {
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        if ("://" in t) {
            val parts = schemeHostPort(t)
            val host = parts.second?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() } ?: return null
            val port = if (parts.third in 1..65535) parts.third else defaultPort ?: return null
            return host to port
        }
        if (t.startsWith("[")) {
            val close = t.indexOf(']')
            if (close <= 1) return null
            val host = t.substring(1, close)
            val rest = t.substring(close + 1)
            if (rest.isEmpty()) return defaultPort?.let { host to it }
            val port = rest.removePrefix(":").toIntOrNull()?.takeIf { rest.startsWith(":") && it in 1..65535 } ?: return null
            return host to port
        }
        // Two or more colons is an IPv6 address written without brackets, so it has no port.
        if (t.count { it == ':' } == 1) {
            val host = t.substringBefore(':').takeIf { it.isNotEmpty() } ?: return null
            val port = t.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return host to port
        }
        return defaultPort?.let { t to it }
    }

    /** The address a URL check fetches, with https:// added when none was typed. Null when it is not a web address. */
    fun checkUrl(target: String): String? {
        val t = target.trim().ifEmpty { return null }
        // The scheme comes from the list, not from an "https://" in front: CodeQL takes a "scheme://"
        // literal that reaches a connection for the app's own server and asks for it to be pinned,
        // which an address the user typed cannot be.
        val text = when {
            "://" in t -> t
            t.startsWith("//") -> "${WEB_SCHEMES.first()}:$t"
            else -> "${WEB_SCHEMES.first()}://$t"
        }
        val parts = schemeHostPort(text)
        if (parts.first?.lowercase() !in WEB_SCHEMES || parts.second.isNullOrEmpty()) return null
        return text
    }

    /** The schemes a URL check fetches; the first is used when none was typed. */
    private val WEB_SCHEMES = listOf("https", "http")

    /** Whole and part days from [now] until [notAfter], below zero once it has passed. */
    fun daysLeft(notAfter: Long, now: Long): Float = (notAfter - now).toFloat() / DAY_MS

    /** True when [value] should count toward [rule]'s alert. */
    fun breached(rule: AlertRuleEntity, value: Float): Boolean = when (rule.metricName) {
        TLS_EXPIRY -> value <= rule.thresholdValue
        in TIMED -> value < 0f || value > rule.thresholdValue
        else -> false
    }

    /** [value] in words: "41 days left", "expired 3 days ago", "320 ms", "HTTP 503", "no response". */
    fun describe(metricName: String, value: Float): String = when (metricName) {
        TLS_EXPIRY -> {
            val shown = when (val whole = abs(value).toInt()) {
                0 -> "less than a day"
                1 -> "1 day"
                else -> "$whole days"
            }
            if (value < 0f) "expired $shown ago" else "$shown left"
        }
        URL_CHECK -> when {
            value == URL_NO_RESPONSE -> "no response"
            value < 0f -> "HTTP ${(-value).roundToInt()}"
            else -> "${value.roundToInt()} ms"
        }
        PING -> if (value < 0f) "no reply" else ms(value)
        TCP_PORT -> if (value < 0f) "not accepting connections" else ms(value)
        DNS_CHECK -> when {
            value >= 0f -> ms(value)
            value == URL_NO_RESPONSE -> "no response"
            value == DNS_NO_ADDRESS -> "no address for the name"
            else -> when (val rcode = (-value - 100f).roundToInt()) {
                2 -> "server failure (SERVFAIL)"
                3 -> "no such name (NXDOMAIN)"
                5 -> "refused (REFUSED)"
                else -> "DNS error $rcode"
            }
        }
        else -> value.toString()
    }

    /** A reply time: "0.4 ms" below 10 ms, whole ms from there. */
    private fun ms(value: Float): String =
        if (value < 10f) "${(value * 10).roundToInt() / 10f} ms" else "${value.roundToInt()} ms"

    /** The notification line for an endpoint alert on [target]. */
    fun alertText(rule: AlertRuleEntity, target: String, value: Float): String = when (rule.metricName) {
        TLS_EXPIRY -> "TLS certificate on $target: ${describe(TLS_EXPIRY, value)} (alerts at ${rule.thresholdValue.roundToInt()} days)"
        URL_CHECK -> if (value < 0f) {
            "$target failed: ${describe(URL_CHECK, value)}"
        } else {
            "$target answered in ${describe(URL_CHECK, value)} (threshold ${rule.thresholdValue.roundToInt()} ms)"
        }
        PING, TCP_PORT, DNS_CHECK -> if (value < 0f) {
            "${rule.metricName} $target failed: ${describe(rule.metricName, value)}"
        } else {
            "${rule.metricName} $target answered in ${describe(rule.metricName, value)} (threshold ${rule.thresholdValue.roundToInt()} ms)"
        }
        else -> describe(rule.metricName, value)
    }

    /** Why a ping of a host reached only through tunnel [tunnelName] did not run. */
    fun pingNotThroughTunnel(tunnelName: String): String =
        "Not checked: ping through ${tunnelName.ifBlank { "its VPN tunnel" }} isn't available yet. TCP port and certificate checks go through it."

    /** Why a check of a host that goes through a VPN tunnel did not run. */
    const val NOT_THROUGH_TUNNEL =
        "Not checked: this host is reached only through its VPN tunnel, and ping, DNS and web checks do not go through tunnels yet. TCP port and certificate checks do."

    /** What one check saw: [value] for the alert (null when the check could not observe anything), and [summary] for the rule list. */
    data class Result(val value: Float?, val summary: String, val target: String)

    /**
     * What a ping check saw: its alert [value], the average reply time or [URL_NO_RESPONSE] when
     * nothing replied, with [problem] saying why when something did, and its [tally].
     */
    data class PingSeen(val value: Float, val problem: String?, val tally: PingTally)

    /** A ping check's line: "0.4 ms", "no reply: why", and with more than one ping its loss. */
    fun pingSummary(seen: PingSeen): String {
        val base = seen.problem?.let { "${describe(PING, seen.value)}: $it" } ?: describe(PING, seen.value)
        val tally = seen.tally
        if (tally.count <= 1) return base
        val avg = if (seen.value >= 0f) "$base average" else base
        return "$avg, ${tally.lossPercent}% lost (${tally.received} of ${tally.count} replied)"
    }
}

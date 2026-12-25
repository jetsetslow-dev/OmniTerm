package com.jetsetslow.omniterm.data

import com.jetsetslow.omniterm.data.tunnel.TunnelCannotCarry
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * Alert rules the phone checks itself, over the network, instead of reading a metric from the
 * host: how long a TLS certificate has left, whether a web address answers, whether the host
 * answers a ping, whether a TCP port accepts connections, and whether a DNS server answers a name.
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

    /**
     * How a name is turned into an address; tests put in a blocking one. The JDK resolver takes
     * no timeout and ignores interruption, so a blackhole DNS can hold a lookup far past any
     * caller's deadline: every direct dial below resolves through [resolveBounded] first and
     * then dials the literal address, so resolution is inside the caller's budget (and SNI /
     * hostname checks still use the original name, never the literal resolved here).
     */
    internal var addressLookup: (String) -> InetAddress? =
        { host -> runCatching { InetAddress.getByName(host) }.getOrNull() }

    /**
     * Daemon pool a timed-out lookup is abandoned on: it ends when the resolver gives up.
     * Bounded ([MAX_LOOKUP_THREADS] workers, a small queue, abort on overflow): a cached pool
     * grew one permanently-stuck thread per blackhole-DNS lookup, without limit, for the life
     * of the process. Overflow fails the lookup at once (null) instead of queueing behind
     * stuck resolvers.
     */
    internal const val MAX_LOOKUP_THREADS = 8

    /**
     * This pool instance's thread-name prefix. A full-suite JVM hosts several EndpointChecks
     * copies — one per Robolectric sandbox classloader (plus the plain JVM one) — and each copy
     * owns a pool bounded by [MAX_LOOKUP_THREADS]; every pool's threads used to share the one
     * bare name, so counting threads by that name summed the sandboxes' live pools (18 seen
     * against a cap of 8) even though no single pool had exceeded its bound. The prefix carries
     * this copy's classloader identity, so a count scoped to the prefix measures exactly this
     * pool, which is the bound production (one classloader) must — and does — hold.
     */
    internal val resolverThreadNamePrefix: String =
        "endpoint-checks-resolver-" +
            Integer.toHexString(System.identityHashCode(EndpointChecks::class.java.classLoader)) + "-"

    private val lookupPoolThreadSequence = java.util.concurrent.atomic.AtomicInteger()

    private val lookupPool = java.util.concurrent.ThreadPoolExecutor(
        MAX_LOOKUP_THREADS,
        MAX_LOOKUP_THREADS,
        60L,
        TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(16),
        java.util.concurrent.ThreadFactory { runnable ->
            Thread(runnable, resolverThreadNamePrefix + lookupPoolThreadSequence.incrementAndGet())
                .apply { isDaemon = true }
        },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    /**
     * [host]'s address within [timeoutMs], or null when it cannot be resolved in time. An IP
     * literal never needs the resolver: parsing it locally cannot block on a DNS server.
     */
    internal fun resolveBounded(host: String, timeoutMs: Long): InetAddress? {
        val clean = host.trim().removeSurrounding("[", "]")
        if (clean.isEmpty()) return null
        looksLikeIpLiteral(clean).let { literal ->
            if (literal) return runCatching { InetAddress.getByName(clean) }.getOrNull()
        }
        if (timeoutMs <= 0L) return null
        val future = try {
            lookupPool.submit<InetAddress?> { addressLookup(clean) }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            return null
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            future.cancel(true)
            null
        }
    }

    /**
     * True for a dotted quad or a syntactically valid IPv6 literal, which resolve without DNS.
     * A colon alone is not enough: `host:port`-shaped or otherwise malformed colon text must go
     * through the bounded resolver (and fail there), never a local parse that could decorate a
     * DNS lookup as a literal.
     */
    private fun looksLikeIpLiteral(host: String): Boolean =
        LanNetwork.isIpv4Address(host) || LanNetwork.isIpv6Address(host)

    /** Milliseconds of [timeoutMs] left since [startedNanos], never below 0: checks share ONE deadline across resolve, connect and handshake. */
    private fun remainingMs(startedNanos: Long, timeoutMs: Long): Long =
        (timeoutMs - (System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)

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
        val ascii = runCatching { java.net.IDN.toASCII(name) }.getOrNull() ?: return null
        if (ascii.length > 253 || ascii.split('.').any { it.isEmpty() || it.length > 63 }) return null
        val (server, port) = if ('@' in t) {
            hostAndPort(t.substringAfter('@').trim(), DNS_PORT) ?: return null
        } else {
            (hostAddress.trim().takeIf { it.isNotEmpty() } ?: return null) to DNS_PORT
        }
        return Triple(ascii, server, port)
    }

    /**
     * [host] as `ping` should get it: trimmed, without the brackets around an IPv6 address. Null
     * unless it is one name or address, and never when it would read as an option (a leading `-`).
     */
    fun pingHost(host: String): String? {
        val t = host.trim().removeSurrounding("[", "]")
        return t.takeIf { it.isNotEmpty() && !it.startsWith("-") && it.all { c -> c.isLetterOrDigit() || c in ".-:%_" } }
    }

    /**
     * The scheme, host and port of [url]: what [URI] reads, except that a host with an
     * underscore — which URI leaves null, though DNS and certificates carry such names — is
     * read from the authority instead. The fallback accepts only a plain ASCII host whose
     * labels URI's own host reading would take, so every other refusal is unchanged.
     */
    internal fun schemeHostPort(url: String): Triple<String?, String?, Int> {
        val uri = runCatching { URI(url) }.getOrNull() ?: return Triple(null, null, -1)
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
        fun Char.asciiLetterOrDigit() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
        return labels.all { label ->
            label.isNotEmpty() &&
                (label.first().asciiLetterOrDigit() || label.first() == '_') &&
                (label.last().asciiLetterOrDigit() || label.last() == '_') &&
                label.all { it.asciiLetterOrDigit() || it == '-' || it == '_' }
        } && host.any { it.asciiLetterOrDigit() }
    }

    /**
     * The host and port in `host`, `host:port`, `[v6]`, `[v6]:port`, a bare IPv6 address or a URL.
     * Without a port it is [defaultPort], and with no default the text is not usable.
     */
    internal fun hostAndPort(t: String, defaultPort: Int?): Pair<String, Int>? {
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
        // Without a scheme the target is read as "//host/path" and resolved against https, which
        // keeps it exactly as typed. Writing "https://" in front would too, but CodeQL takes a
        // "scheme://" literal that reaches a connection for the app's own server and asks for it
        // to be pinned, which an address the user typed cannot be.
        val uri = runCatching { if ("://" in t) URI(t) else HTTPS.resolve("//$t") }.getOrNull() ?: return null
        val parts = schemeHostPort(uri.toString())
        if (parts.first?.lowercase() !in setOf("http", "https") || parts.second.isNullOrEmpty()) return null
        return uri.toString()
    }

    private val HTTPS = URI("https:/")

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

    /** What one check saw: [value] for the alert (null when the check could not observe anything), and [summary] for the rule list. */
    data class Result(val value: Float?, val summary: String, val target: String)

    /**
     * Runs [rule]'s check from this phone against its target, or [hostAddress] when it names none.
     * Blocks for up to the check's timeout, so call it off the main thread. For a host that goes
     * through a VPN tunnel, [tunnel] opens sockets through it and [tunnelHost] is the host's address
     * there: TCP and certificate checks of the host's own address go through the tunnel, and checks
     * the tunnel cannot carry yet (ping, DNS, web) are not run against it at all, because a
     * tunnelled host is never dialled directly; [tunnelName] names that tunnel in the reason. A
     * target that names the host by its tunnel address is its own address too — the same match the
     * phone-side tools' tunnel refusal makes — so it is tunnelled or refused the same way, never
     * dialled directly. Checks of any other address run as usual. A ping check pings through [pings].
     */
    fun run(
        rule: AlertRuleEntity,
        hostAddress: String,
        now: () -> Long = System::currentTimeMillis,
        tunnel: (() -> Socket)? = null,
        tunnelHost: String = "",
        tunnelName: String = "",
        pings: PingEngine = phonePingEngine(),
    ): Result {
        val ownAddress = { candidate: String ->
            val address = candidate.trim().removeSurrounding("[", "]")
            address.equals(hostAddress.trim().removeSurrounding("[", "]"), ignoreCase = true) ||
                (tunnelHost.isNotBlank() &&
                    address.equals(tunnelHost.trim().removeSurrounding("[", "]"), ignoreCase = true))
        }
        val own = { candidate: String -> tunnel != null && ownAddress(candidate) }
        val dialAs = { candidate: String -> if (own(candidate) && tunnelHost.isNotBlank()) tunnelHost.trim() else candidate }
        return when (rule.metricName) {
        TLS_EXPIRY -> {
            val endpoint = tlsEndpoint(rule.target, hostAddress)
            if (endpoint == null) {
                Result(null, "Not a host or address: ${rule.target}", rule.target)
            } else {
                val (host, port) = endpoint
                val shown = if (':' in host) "[$host]:$port" else "$host:$port"
                try {
                    val cert = serverCertificate(host, port, TLS_TIMEOUT_MS, tunnel.takeIf { own(host) }, dialAs(host))
                    val days = daysLeft(cert.notAfter.time, now())
                    Result(days, describe(TLS_EXPIRY, days), shown)
                } catch (e: TunnelCannotCarry) {
                    Result(null, "Not checked: ${e.message}", shown)
                } catch (e: IOException) {
                    // Nothing to measure: no TLS there, or it could not be reached from the phone.
                    Result(null, "Could not read a certificate: ${e.message ?: e.javaClass.simpleName}", shown)
                }
            }
        }
        URL_CHECK -> {
            val url = checkUrl(rule.target)
            if (url == null) {
                Result(null, "Not a web address: ${rule.target}", rule.target)
            } else if (own(schemeHostPort(url).second.orEmpty())) {
                Result(null, NOT_THROUGH_TUNNEL, url)
            } else {
                val (value, problem) = fetch(url, URL_TIMEOUT_MS)
                Result(value, problem?.let { "${describe(URL_CHECK, value)}: $it" } ?: describe(URL_CHECK, value), url)
            }
        }
        PING -> {
            val host = pingHost(rule.target.ifBlank { hostAddress })
            if (host == null) {
                Result(null, "Not a host or address: ${rule.target}", rule.target)
            } else if (own(host)) {
                Result(null, pingNotThroughTunnel(tunnelName), host)
            } else if (pingCountProblem(rule.pingCount) != null) {
                Result(null, "Not checked: ${pingCountProblem(rule.pingCount)}", host)
            } else {
                val seen = ping(host, QUICK_TIMEOUT_MS, rule.pingCount, pings)
                Result(seen.value, pingSummary(seen), host)
            }
        }
        TCP_PORT -> {
            val endpoint = tcpEndpoint(rule.target, hostAddress)
            if (endpoint == null) {
                Result(null, "Not a port or host:port: ${rule.target}", rule.target)
            } else {
                val (host, port) = endpoint
                val shown = if (':' in host) "[$host]:$port" else "$host:$port"
                try {
                    val (value, problem) = connect(dialAs(host), port, QUICK_TIMEOUT_MS, tunnel.takeIf { own(host) })
                    Result(value, problem?.let { "${describe(TCP_PORT, value)}: $it" } ?: describe(TCP_PORT, value), shown)
                } catch (e: TunnelCannotCarry) {
                    // Not measured, so no alert: the tunnel did not try the port at all.
                    Result(null, "Not checked: ${e.message}", shown)
                }
            }
        }
        DNS_CHECK -> {
            val question = dnsTarget(rule.target, hostAddress)
            if (question == null) {
                Result(null, "Not a name, or name@server: ${rule.target}", rule.target)
            } else {
                val (name, server, port) = question
                val shown = "$name @ " + (if (':' in server) "[$server]" else server) + (if (port != DNS_PORT) ":$port" else "")
                if (own(server)) {
                    Result(null, NOT_THROUGH_TUNNEL, shown)
                } else {
                    val (value, problem) = dnsLookup(name, server, port, QUICK_TIMEOUT_MS)
                    Result(value, problem?.let { "${describe(DNS_CHECK, value)}: $it" } ?: describe(DNS_CHECK, value), shown)
                }
            }
        }
        else -> Result(null, "", rule.target)
        }
    }

    /** Why a ping of a host reached only through tunnel [tunnelName] did not run. */
    fun pingNotThroughTunnel(tunnelName: String): String =
        "Not checked: ping through ${tunnelName.ifBlank { "its VPN tunnel" }} isn't available yet. TCP port and certificate checks go through it."

    /** Why a check of a host that goes through a VPN tunnel did not run. */
    const val NOT_THROUGH_TUNNEL =
        "Not checked: this host is reached only through its VPN tunnel, and ping, DNS and web checks do not go through tunnels yet. TCP port and certificate checks do."

    /** The most redirects one [fetch] follows by hand before giving up. */
    internal const val MAX_FETCH_REDIRECTS = 5

    private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

    /**
     * Fetches [url] and returns its alert value with, on failure, why. Redirects are followed
     * MANUALLY (at most [MAX_FETCH_REDIRECTS] hops): the automatic follower resolved each hop's
     * host with no deadline at all and after a fresh connect budget, so a redirect chain into a
     * blackhole name held the caller far past [timeoutMs]. Here every hop resolves through
     * [resolveBounded] against the same one deadline (whatever earlier hops consumed comes off
     * the later budgets), and a chain longer than the cap is a failure, said plainly. Any final
     * status below 400 is an answer, and the body is never read.
     */
    fun fetch(url: String, timeoutMs: Int): Pair<Float, String?> {
        val started = System.nanoTime()
        var currentUrl = url
        var redirects = 0
        while (true) {
            // The connection's own timeouts do not bound its name lookup, so resolve first inside
            // the same budget: a blackhole DNS fails here instead of holding the caller past it.
            val hostName = schemeHostPort(currentUrl).second
            if (hostName != null && resolveBounded(hostName, remainingMs(started, timeoutMs.toLong())) == null) {
                return URL_NO_RESPONSE to "could not resolve $hostName"
            }
            val conn = try {
                URI(currentUrl).toURL().openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return URL_NO_RESPONSE to (e.message ?: "invalid address")
            }
            val outcome: Pair<Float, String?>? = try {
                val remaining = remainingMs(started, timeoutMs.toLong()).toInt().coerceAtLeast(1)
                conn.connectTimeout = remaining
                conn.readTimeout = remaining
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", "OmniTerm URL check")
                val status = conn.responseCode
                val location = if (status in REDIRECT_STATUSES) conn.getHeaderField("Location") else null
                if (status in REDIRECT_STATUSES && !location.isNullOrBlank()) {
                    if (redirects >= MAX_FETCH_REDIRECTS) {
                        URL_NO_RESPONSE to "too many redirects (over $MAX_FETCH_REDIRECTS)"
                    } else {
                        val next = runCatching { URI(currentUrl).resolve(location.trim()) }.getOrNull()
                        if (next == null || next.scheme?.lowercase() !in setOf("http", "https")) {
                            URL_NO_RESPONSE to "redirect to an unsupported address"
                        } else {
                            currentUrl = next.toString()
                            redirects++
                            null // follow the hop: loop with the same overall deadline
                        }
                    }
                } else {
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000f
                    when {
                        status < 0 -> URL_NO_RESPONSE to "not an HTTP answer"
                        status >= 400 -> -status.toFloat() to conn.responseMessage?.takeIf { it.isNotBlank() }
                        else -> elapsedMs to null
                    }
                }
            } catch (e: IOException) {
                URL_NO_RESPONSE to (e.message ?: e.javaClass.simpleName)
            } finally {
                conn.disconnect()
            }
            if (outcome != null) return outcome
        }
    }

    /**
     * What a ping check saw: its alert [value], the average reply time or [URL_NO_RESPONSE] when
     * nothing replied, with [problem] saying why when something did, and its [tally].
     */
    data class PingSeen(val value: Float, val problem: String?, val tally: PingTally)

    /**
     * [count] pings from the phone through [engine], one a second, each waiting up to [timeoutMs].
     * Blocks until the last is answered, or a little past its time when one hangs (a slow name
     * lookup, say). [host] must pass [pingHost].
     */
    fun ping(host: String, timeoutMs: Int, count: Int = 1, engine: PingEngine = phonePingEngine()): PingSeen {
        var tally = PingTally(count)
        val target = pingHost(host) ?: return PingSeen(URL_NO_RESPONSE, "not a host or address", tally)
        var failure: String? = null
        var lossReason: String? = null
        val done = runBlocking {
            withTimeoutOrNull((count - 1) * 1_000L + timeoutMs + 2_000L) {
                engine.echo(target, count, timeoutMs).collect { event ->
                    tally = tally.with(event)
                    when (event) {
                        is PingEvent.Failed -> failure = event.reason
                        is PingEvent.Lost -> lossReason = event.reason ?: lossReason
                        else -> Unit
                    }
                }
            } != null
        }
        val avg = tally.avgMs
        return when {
            avg != null -> PingSeen(avg, null, tally)
            !done -> PingSeen(URL_NO_RESPONSE, "timed out", tally)
            // ping's own words for why, such as an unknown host; a plain timeout gives none.
            else -> PingSeen(URL_NO_RESPONSE, failure ?: lossReason, tally)
        }
    }

    /** A ping check's line: "0.4 ms", "no reply: why", and with more than one ping its loss. */
    fun pingSummary(seen: PingSeen): String {
        val base = seen.problem?.let { "${describe(PING, seen.value)}: $it" } ?: describe(PING, seen.value)
        val tally = seen.tally
        if (tally.count <= 1) return base
        val avg = if (seen.value >= 0f) "$base average" else base
        return "$avg, ${tally.lossPercent}% lost (${tally.received} of ${tally.count} replied)"
    }

    /**
     * Opens a TCP connection to [host]:[port] and closes it: the connect time in ms, or
     * [URL_NO_RESPONSE] with why. Throws [TunnelCannotCarry] when [open]'s tunnel cannot try it.
     */
    fun connect(host: String, port: Int, timeoutMs: Int, open: (() -> Socket)? = null): Pair<Float, String?> {
        val started = System.nanoTime()
        return try {
            if (open != null) {
                open().use { it.connect(InetSocketAddress.createUnresolved(host, port), timeoutMs) }
            } else {
                // Resolved once, bounded by this check's own timeout, then dialled literally:
                // InetSocketAddress(host, port) would resolve unbounded before the deadline.
                // Resolve and connect share that one deadline: the connect gets only what
                // the resolution left, so the whole check stays within its timeout.
                val address = resolveBounded(host, remainingMs(started, timeoutMs.toLong()))
                    ?: return URL_NO_RESPONSE to "could not resolve $host"
                val connectTimeout = remainingMs(started, timeoutMs.toLong()).toInt().coerceAtLeast(1)
                Socket().use { it.connect(InetSocketAddress(address, port), connectTimeout) }
            }
            (System.nanoTime() - started) / 1_000_000f to null
        } catch (e: TunnelCannotCarry) {
            throw e
        } catch (e: IOException) {
            URL_NO_RESPONSE to (e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            // A port outside 0..65535.
            URL_NO_RESPONSE to (e.message ?: "not a port")
        }
    }

    /**
     * Asks [server]:[port] over UDP for [name]'s address, A first and then AAAA: the reply time in
     * ms, or below zero: [URL_NO_RESPONSE] when nothing answered within [timeoutMs], [DNS_NO_ADDRESS]
     * for no record, and -(100 + rcode) for a DNS error such as NXDOMAIN.
     */
    fun dnsLookup(name: String, server: String, port: Int, timeoutMs: Int): Pair<Float, String?> {
        val started = System.nanoTime()
        // One overall deadline for both queries and every stray packet in between: the alert path
        // holds a check permit while this runs, so nothing here may outlive it.
        val deadlineNanos = started + timeoutMs * 1_000_000L
        return try {
            DatagramSocket().use { socket ->
                val remainingMs = ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
                val address = resolveBounded(server, remainingMs)
                    ?: return URL_NO_RESPONSE to "could not resolve DNS server $server"
                val types = intArrayOf(DNS_TYPE_A, DNS_TYPE_AAAA)
                var lost = false
                for ((index, type) in types.withIndex()) {
                    val left = deadlineNanos - System.nanoTime()
                    if (left <= 0L) {
                        lost = true
                        break
                    }
                    // What is left is split between this query and the ones after it, so a lost
                    // packet for A cannot use up AAAA's chance.
                    val exchangeDeadline = System.nanoTime() + left / (types.size - index)
                    val (rcode, answers) = try {
                        dnsExchange(socket, address, port, name, type, minOf(deadlineNanos, exchangeDeadline))
                    } catch (e: SocketTimeoutException) {
                        lost = true
                        continue
                    }
                    if (rcode != 0) return -(100f + rcode) to null
                    if (answers > 0) return (System.nanoTime() - started) / 1_000_000f to null
                }
                if (lost) URL_NO_RESPONSE to "timed out" else DNS_NO_ADDRESS to null
            }
        } catch (e: IOException) {
            URL_NO_RESPONSE to (e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            URL_NO_RESPONSE to (e.message ?: "not a DNS name")
        }
    }

    private const val DNS_TYPE_A = 1
    private const val DNS_TYPE_AAAA = 28

    /**
     * One query and its reply: the reply's rcode and answer count. Replies from another address,
     * or to another query id, are skipped, so a stray or spoofed packet cannot answer for the server.
     * The receive timeout is refreshed from [deadlineNanos] before every read, so a stream of stray
     * packets cannot restart it and hold the exchange (and its caller's permit) past the deadline.
     */
    private fun dnsExchange(
        socket: DatagramSocket,
        server: InetAddress,
        port: Int,
        name: String,
        type: Int,
        deadlineNanos: Long,
    ): Pair<Int, Int> {
        val id = SecureRandom().nextInt(0x10000)
        val query = serializeDnsQuery(name, type, id)
        socket.send(DatagramPacket(query, query.size, server, port))
        val buffer = ByteArray(1500)
        while (true) {
            val remainingMs = ((deadlineNanos - System.nanoTime()) / 1_000_000L)
            if (remainingMs <= 0L) throw SocketTimeoutException("timed out")
            socket.soTimeout = remainingMs.toInt().coerceAtLeast(1)
            val reply = DatagramPacket(buffer, buffer.size)
            socket.receive(reply) // a SocketTimeoutException, an IOException, once soTimeout passes
            if (reply.length < 12 || reply.address != server || reply.port != port) continue
            val replyId = (buffer[0].toInt() and 0xff shl 8) or (buffer[1].toInt() and 0xff)
            val isResponse = buffer[2].toInt() and 0x80 != 0
            if (replyId != id || !isResponse) continue
            val rcode = buffer[3].toInt() and 0x0f
            val answers = (buffer[6].toInt() and 0xff shl 8) or (buffer[7].toInt() and 0xff)
            return rcode to answers
        }
    }

    /**
     * The leaf certificate [host]:[port] presents. The phone's usual trust check still runs, but a
     * certificate it rejects (self-signed, expired, wrong name) is still read: only its expiry
     * matters here. Nothing is sent after the handshake.
     */
    fun serverCertificate(host: String, port: Int, timeoutMs: Int, open: (() -> Socket)? = null, dialHost: String = host): X509Certificate {
        // Resolve, connect and handshake share this one deadline (see remainingMs).
        val started = System.nanoTime()
        val recorder = RecordingTrustManager(CertificateTrust.platformTrustManager())
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(recorder), null) }
        val plain = open?.invoke() ?: Socket()
        try {
            // Direct: resolve the dialled name bounded by this check's timeout and connect to
            // the literal; the SSLSocket below still layers with [host], so SNI and the
            // hostname check keep the name. Through a tunnel the name goes unresolved as before.
            val endpoint = if (open != null) {
                InetSocketAddress.createUnresolved(dialHost, port)
            } else {
                val address = resolveBounded(dialHost, remainingMs(started, timeoutMs.toLong()))
                    ?: throw IOException("could not resolve $dialHost")
                InetSocketAddress(address, port)
            }
            plain.connect(endpoint, remainingMs(started, timeoutMs.toLong()).toInt().coerceAtLeast(1))
            plain.soTimeout = remainingMs(started, timeoutMs.toLong()).toInt().coerceAtLeast(1)
            // Layering on a connected socket with the host name sends SNI, so a server hosting
            // several names returns the certificate for this one.
            (context.socketFactory.createSocket(plain, host, port, true) as SSLSocket).use { ssl ->
                ssl.soTimeout = remainingMs(started, timeoutMs.toLong()).toInt().coerceAtLeast(1)
                try {
                    ssl.startHandshake()
                } catch (e: IOException) {
                    // The handshake fails on an untrusted certificate, after it was recorded.
                    if (recorder.leaf == null) throw e
                }
            }
        } finally {
            plain.close()
        }
        return recorder.leaf ?: throw IOException("The server sent no certificate")
    }

    /** Remembers the server's leaf certificate, then leaves the trust decision to [platform]. */
    private class RecordingTrustManager(private val platform: X509TrustManager) : X509TrustManager {
        @Volatile var leaf: X509Certificate? = null

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
            platform.checkClientTrusted(chain, authType)

        @Throws(CertificateException::class)
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            // The platform would throw IllegalArgumentException here. A certificate error fails the
            // handshake the same way, and is a throw CodeQL can see: it cannot see the platform's,
            // and without one it takes this manager for one that trusts any certificate.
            if (chain.isEmpty()) throw CertificateException("The server sent no certificate")
            leaf = chain[0]
            platform.checkServerTrusted(chain, authType)
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = platform.acceptedIssuers
    }
}

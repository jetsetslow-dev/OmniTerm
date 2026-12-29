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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the endpoint alert checks from this phone over the network: TLS certificate expiry, web
 * addresses, ping, TCP ports and DNS. The rule names, limits and words live in [EndpointChecks].
 */
object PhoneEndpointChecks {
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
     * This pool instance's thread-name prefix. A full-suite JVM hosts several PhoneEndpointChecks
     * copies — one per Robolectric sandbox classloader (plus the plain JVM one) — and each copy
     * owns a pool bounded by [MAX_LOOKUP_THREADS]; every pool's threads used to share the one
     * bare name, so counting threads by that name summed the sandboxes' live pools (18 seen
     * against a cap of 8) even though no single pool had exceeded its bound. The prefix carries
     * this copy's classloader identity, so a count scoped to the prefix measures exactly this
     * pool, which is the bound production (one classloader) must — and does — hold.
     */
    internal val resolverThreadNamePrefix: String =
        "endpoint-checks-resolver-" +
            Integer.toHexString(System.identityHashCode(PhoneEndpointChecks::class.java.classLoader)) + "-"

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
    ): EndpointChecks.Result {
        val ownAddress = { candidate: String ->
            val address = candidate.trim().removeSurrounding("[", "]")
            address.equals(hostAddress.trim().removeSurrounding("[", "]"), ignoreCase = true) ||
                (tunnelHost.isNotBlank() &&
                    address.equals(tunnelHost.trim().removeSurrounding("[", "]"), ignoreCase = true))
        }
        val own = { candidate: String -> tunnel != null && ownAddress(candidate) }
        val dialAs = { candidate: String -> if (own(candidate) && tunnelHost.isNotBlank()) tunnelHost.trim() else candidate }
        return when (rule.metricName) {
        EndpointChecks.TLS_EXPIRY -> {
            val endpoint = EndpointChecks.tlsEndpoint(rule.target, hostAddress)
            if (endpoint == null) {
                EndpointChecks.Result(null, "Not a host or address: ${rule.target}", rule.target)
            } else {
                val (host, port) = endpoint
                val shown = if (':' in host) "[$host]:$port" else "$host:$port"
                try {
                    val cert = serverCertificate(host, port, EndpointChecks.TLS_TIMEOUT_MS, tunnel.takeIf { own(host) }, dialAs(host))
                    val days = EndpointChecks.daysLeft(cert.notAfter.time, now())
                    EndpointChecks.Result(days, EndpointChecks.describe(EndpointChecks.TLS_EXPIRY, days), shown)
                } catch (e: TunnelCannotCarry) {
                    EndpointChecks.Result(null, "Not checked: ${e.message}", shown)
                } catch (e: IOException) {
                    // Nothing to measure: no TLS there, or it could not be reached from the phone.
                    EndpointChecks.Result(null, "Could not read a certificate: ${e.message ?: e.javaClass.simpleName}", shown)
                }
            }
        }
        EndpointChecks.URL_CHECK -> {
            val url = EndpointChecks.checkUrl(rule.target)
            if (url == null) {
                EndpointChecks.Result(null, "Not a web address: ${rule.target}", rule.target)
            } else if (own(EndpointChecks.schemeHostPort(url).second.orEmpty())) {
                EndpointChecks.Result(null, EndpointChecks.NOT_THROUGH_TUNNEL, url)
            } else {
                val (value, problem) = fetch(url, EndpointChecks.URL_TIMEOUT_MS)
                EndpointChecks.Result(value, problem?.let { "${EndpointChecks.describe(EndpointChecks.URL_CHECK, value)}: $it" } ?: EndpointChecks.describe(EndpointChecks.URL_CHECK, value), url)
            }
        }
        EndpointChecks.PING -> {
            val host = normalizePingHost(rule.target.ifBlank { hostAddress })
            if (host == null) {
                EndpointChecks.Result(null, "Not a host or address: ${rule.target}", rule.target)
            } else if (own(host)) {
                EndpointChecks.Result(null, EndpointChecks.pingNotThroughTunnel(tunnelName), host)
            } else if (EndpointChecks.pingCountProblem(rule.pingCount) != null) {
                EndpointChecks.Result(null, "Not checked: ${EndpointChecks.pingCountProblem(rule.pingCount)}", host)
            } else {
                val seen = ping(host, EndpointChecks.QUICK_TIMEOUT_MS, rule.pingCount, pings)
                EndpointChecks.Result(seen.value, EndpointChecks.pingSummary(seen), host)
            }
        }
        EndpointChecks.TCP_PORT -> {
            val endpoint = EndpointChecks.tcpEndpoint(rule.target, hostAddress)
            if (endpoint == null) {
                EndpointChecks.Result(null, "Not a port or host:port: ${rule.target}", rule.target)
            } else {
                val (host, port) = endpoint
                val shown = if (':' in host) "[$host]:$port" else "$host:$port"
                try {
                    val (value, problem) = connect(dialAs(host), port, EndpointChecks.QUICK_TIMEOUT_MS, tunnel.takeIf { own(host) })
                    EndpointChecks.Result(value, problem?.let { "${EndpointChecks.describe(EndpointChecks.TCP_PORT, value)}: $it" } ?: EndpointChecks.describe(EndpointChecks.TCP_PORT, value), shown)
                } catch (e: TunnelCannotCarry) {
                    // Not measured, so no alert: the tunnel did not try the port at all.
                    EndpointChecks.Result(null, "Not checked: ${e.message}", shown)
                }
            }
        }
        EndpointChecks.DNS_CHECK -> {
            val question = EndpointChecks.dnsTarget(rule.target, hostAddress)
            if (question == null) {
                EndpointChecks.Result(null, "Not a name, or name@server: ${rule.target}", rule.target)
            } else {
                val (name, server, port) = question
                val shown = "$name @ " + (if (':' in server) "[$server]" else server) + (if (port != EndpointChecks.DNS_PORT) ":$port" else "")
                if (own(server)) {
                    EndpointChecks.Result(null, EndpointChecks.NOT_THROUGH_TUNNEL, shown)
                } else {
                    val (value, problem) = dnsLookup(name, server, port, EndpointChecks.QUICK_TIMEOUT_MS)
                    EndpointChecks.Result(value, problem?.let { "${EndpointChecks.describe(EndpointChecks.DNS_CHECK, value)}: $it" } ?: EndpointChecks.describe(EndpointChecks.DNS_CHECK, value), shown)
                }
            }
        }
        else -> EndpointChecks.Result(null, "", rule.target)
        }
    }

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
            val hostName = EndpointChecks.schemeHostPort(currentUrl).second
            if (hostName != null && resolveBounded(hostName, remainingMs(started, timeoutMs.toLong())) == null) {
                return EndpointChecks.URL_NO_RESPONSE to "could not resolve $hostName"
            }
            val conn = try {
                URI(currentUrl).toURL().openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return EndpointChecks.URL_NO_RESPONSE to (e.message ?: "invalid address")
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
                        EndpointChecks.URL_NO_RESPONSE to "too many redirects (over $MAX_FETCH_REDIRECTS)"
                    } else {
                        val next = runCatching { URI(currentUrl).resolve(location.trim()) }.getOrNull()
                        if (next == null || next.scheme?.lowercase() !in setOf("http", "https")) {
                            EndpointChecks.URL_NO_RESPONSE to "redirect to an unsupported address"
                        } else {
                            currentUrl = next.toString()
                            redirects++
                            null // follow the hop: loop with the same overall deadline
                        }
                    }
                } else {
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000f
                    when {
                        status < 0 -> EndpointChecks.URL_NO_RESPONSE to "not an HTTP answer"
                        status >= 400 -> -status.toFloat() to conn.responseMessage?.takeIf { it.isNotBlank() }
                        else -> elapsedMs to null
                    }
                }
            } catch (e: IOException) {
                EndpointChecks.URL_NO_RESPONSE to (e.message ?: e.javaClass.simpleName)
            } finally {
                conn.disconnect()
            }
            if (outcome != null) return outcome
        }
    }

    /**
     * [count] pings from the phone through [engine], one a second, each waiting up to [timeoutMs].
     * Blocks until the last is answered, or a little past its time when one hangs (a slow name
     * lookup, say). [host] must pass [normalizePingHost].
     */
    fun ping(host: String, timeoutMs: Int, count: Int = 1, engine: PingEngine = phonePingEngine()): EndpointChecks.PingSeen {
        var tally = PingTally(count)
        val target = normalizePingHost(host) ?: return EndpointChecks.PingSeen(EndpointChecks.URL_NO_RESPONSE, "not a host or address", tally)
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
            avg != null -> EndpointChecks.PingSeen(avg, null, tally)
            !done -> EndpointChecks.PingSeen(EndpointChecks.URL_NO_RESPONSE, "timed out", tally)
            // ping's own words for why, such as an unknown host; a plain timeout gives none.
            else -> EndpointChecks.PingSeen(EndpointChecks.URL_NO_RESPONSE, failure ?: lossReason, tally)
        }
    }

    /**
     * Opens a TCP connection to [host]:[port] and closes it: the connect time in ms, or
     * [EndpointChecks.URL_NO_RESPONSE] with why. Throws [TunnelCannotCarry] when [open]'s tunnel cannot try it.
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
                    ?: return EndpointChecks.URL_NO_RESPONSE to "could not resolve $host"
                val connectTimeout = remainingMs(started, timeoutMs.toLong()).toInt().coerceAtLeast(1)
                Socket().use { it.connect(InetSocketAddress(address, port), connectTimeout) }
            }
            (System.nanoTime() - started) / 1_000_000f to null
        } catch (e: TunnelCannotCarry) {
            throw e
        } catch (e: IOException) {
            EndpointChecks.URL_NO_RESPONSE to (e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            // A port outside 0..65535.
            EndpointChecks.URL_NO_RESPONSE to (e.message ?: "not a port")
        }
    }

    /**
     * Asks [server]:[port] over UDP for [name]'s address, A first and then AAAA: the reply time in
     * ms, or below zero: [EndpointChecks.URL_NO_RESPONSE] when nothing answered within [timeoutMs], [EndpointChecks.DNS_NO_ADDRESS]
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
                    ?: return EndpointChecks.URL_NO_RESPONSE to "could not resolve DNS server $server"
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
                if (lost) EndpointChecks.URL_NO_RESPONSE to "timed out" else EndpointChecks.DNS_NO_ADDRESS to null
            }
        } catch (e: IOException) {
            EndpointChecks.URL_NO_RESPONSE to (e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            EndpointChecks.URL_NO_RESPONSE to (e.message ?: "not a DNS name")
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

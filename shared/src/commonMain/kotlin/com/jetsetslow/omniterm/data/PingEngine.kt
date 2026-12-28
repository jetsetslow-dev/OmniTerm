package com.jetsetslow.omniterm.data

import kotlinx.coroutines.flow.Flow
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

/** The trimmed host or address for a ping, or null when it is not a safe endpoint. */
fun normalizePingHost(host: String): String? {
    val t = host.trim().removeSurrounding("[", "]")
    return t.takeIf { it.isNotEmpty() && !it.startsWith("-") && it.all { c -> c.isLetterOrDigit() || c in ".-:%_" } }
}

/**
 * Pings from the phone, whatever does the sending. Every ping in the app (Tools' Ping tab, a host's
 * Ping, the alert rules' ping checks, the hops of a traceroute without a traceroute binary, the
 * Wake-on-LAN dots and Host Scan's sweep) goes through this, so another engine (the Go core's, on
 * iOS too) replaces `SystemPingEngine.kt` alone, [phonePingEngine] with it. Nothing here knows how
 * a ping is sent.
 */
interface PingEngine {
    /**
     * Sends echo requests to [target], one a second: [count] of them, or until the collector stops
     * when it is 0. Each waits up to [timeoutMs] for its reply, and [ttl] limits the hops (null:
     * the phone's default). The flow ends after the last request's reply or loss; cancelling it
     * stops the pings at once and leaves nothing running. [target] must pass [EndpointChecks.pingHost].
     */
    fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int? = null): Flow<PingEvent>

    /** Whether [target] answers within [timeoutMs]: one quick probe, for status dots and sweeps. */
    suspend fun reachable(target: String, timeoutMs: Int): Boolean
}

/** What a run of echo requests saw, as it happened. */
sealed interface PingEvent {
    /** The pings to [target] began; [address] is what it resolved to. */
    data class Started(val target: String, val address: String) : PingEvent

    /** Request [seq]'s reply from [from], [timeMs] after it was sent. */
    data class Reply(val seq: Int, val from: String, val timeMs: Float, val ttl: Int? = null, val bytes: Int? = null) : PingEvent

    /** No reply to request [seq]; [reason] when something said why (a router's "unreachable"). */
    data class Lost(val seq: Int, val reason: String? = null) : PingEvent

    /** A router at [from] dropped request [seq] when its time to live ran out: a traceroute's hop. */
    data class Expired(val seq: Int, val from: String) : PingEvent

    /** The pings could not go on, in the engine's words: an unknown host, no network, no ping. */
    data class Failed(val reason: String) : PingEvent
}

/** The lines a ping's output box shows for [event], as `ping` prints them. Null for none. */
fun pingLine(event: PingEvent): String? = when (event) {
    is PingEvent.Started -> "PING ${event.target}" + if (event.address != event.target) " (${event.address})" else ""
    is PingEvent.Reply -> buildString {
        event.bytes?.let { append("$it bytes from ") } ?: append("Reply from ")
        append("${event.from}: icmp_seq=${event.seq}")
        event.ttl?.let { append(" ttl=$it") }
        append(" time=${pingMs(event.timeMs)} ms")
    }
    is PingEvent.Lost -> "No reply for icmp_seq=${event.seq}" + (event.reason?.let { ": $it" } ?: "")
    is PingEvent.Expired -> "From ${event.from}: icmp_seq=${event.seq} Time to live exceeded"
    is PingEvent.Failed -> "ping: ${event.reason}"
}

/** A reply time as `ping` shows it: three digits after the point below 10 ms, fewer above. */
private fun pingMs(ms: Float): String = when {
    ms < 10f -> formatPingMs(ms, 3)
    ms < 100f -> formatPingMs(ms, 2)
    else -> formatPingMs(ms, 1)
}

private fun formatPingMs(value: Float, decimals: Int): String {
    var factor = 1L
    repeat(decimals) { factor *= 10L }
    val scaled = round(value.toDouble() * factor).toLong()
    val absScaled = abs(scaled)
    val intPart = absScaled / factor
    val frac = (absScaled % factor).toString().padStart(decimals, '0')
    val sign = if (scaled < 0) "-" else ""
    return "$sign$intPart.$frac"
}

/**
 * The tally of a run: how many requests had an answer (a reply or a loss), how many replied, and
 * their times. [count] is what was asked for, 0 for until stopped.
 */
data class PingTally(
    val count: Int,
    val answered: Int = 0,
    val received: Int = 0,
    val minMs: Float? = null,
    val maxMs: Float? = null,
    val totalMs: Float = 0f,
) {
    val lost: Int get() = answered - received

    /** Lost requests as a whole percentage of those answered, 0 with none. */
    val lossPercent: Int get() = if (answered == 0) 0 else (lost * 100f / answered).roundToInt()

    val avgMs: Float? get() = if (received == 0) null else totalMs / received

    fun with(event: PingEvent): PingTally = when (event) {
        is PingEvent.Reply -> copy(
            answered = answered + 1,
            received = received + 1,
            minMs = minOf(minMs ?: event.timeMs, event.timeMs),
            maxMs = maxOf(maxMs ?: event.timeMs, event.timeMs),
            totalMs = totalMs + event.timeMs,
        )
        is PingEvent.Lost, is PingEvent.Expired -> copy(answered = answered + 1)
        else -> this
    }
}

/** One hop of a traceroute stepped with pings: its line, and whether it was the destination. */
data class TracerouteHop(val line: String, val reachedDestination: Boolean)

/**
 * Hop [ttl] of a trace from what its one ping saw: the destination's reply with its time, a
 * router that dropped it with [elapsedMs] (a dropped ping has no time of its own), or `*`.
 */
fun tracerouteHop(ttl: Int, events: List<PingEvent>, elapsedMs: Double): TracerouteHop {
    events.filterIsInstance<PingEvent.Reply>().firstOrNull()?.let { reply ->
        return TracerouteHop("${ttl.toString().padStart(2, ' ')}  ${reply.from}  ${trimMs(reply.timeMs)} ms", true)
    }
    events.filterIsInstance<PingEvent.Expired>().firstOrNull()?.let { hop ->
        return TracerouteHop("${ttl.toString().padStart(2, ' ')}  ${hop.from}  ~${round(elapsedMs).toLong()} ms", false)
    }
    return TracerouteHop("${ttl.toString().padStart(2, ' ')}  *", false)
}

/** A time as the engine reported it, without trailing zeros ("26.4", "0.6"). */
private fun trimMs(ms: Float): String = ms.toString().removeSuffix(".0")

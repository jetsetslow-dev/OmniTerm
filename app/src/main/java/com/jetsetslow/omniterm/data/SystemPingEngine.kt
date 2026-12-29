package com.jetsetslow.omniterm.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress

/** The platform's own `ping`; a process command is never looked up through an inherited PATH. */
internal const val ANDROID_PING_BINARY = "/system/bin/ping"

/** The phone's ping engine. Everything else asks for this, so another engine changes this file alone. */
fun phonePingEngine(): PingEngine = SystemPingEngine()

/**
 * [PingEngine] on Android's own `ping` (iputils): the one file that knows how a ping is sent and
 * what its output looks like. `-O` makes it say "no answer yet" for each lost request as it goes,
 * and the closing "N packets transmitted" line accounts for the last ones. [binary] is for tests.
 */
class SystemPingEngine(private val binary: String = ANDROID_PING_BINARY) : PingEngine {

    override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?): Flow<PingEvent> = callbackFlow {
        val host = EndpointAddresses.pingHost(target)
        if (host == null) {
            send(PingEvent.Failed("not a host or address"))
            close()
            awaitClose()
            return@callbackFlow
        }
        val seconds = ((timeoutMs + 999) / 1000).coerceAtLeast(1)
        val command = buildList {
            add(binary)
            if (count > 0) { add("-c"); add(count.toString()) }
            add("-W"); add(seconds.toString())
            if (ttl != null) { add("-t"); add(ttl.toString()) }
            // Every lost request as it goes, not only in the closing count.
            if (count != 1) add("-O")
            add(host)
        }
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (e: IOException) {
            send(PingEvent.Failed(e.message ?: "ping could not run"))
            close()
            awaitClose()
            return@callbackFlow
        }
        launch(Dispatchers.IO) {
            val output = PingOutput()
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) output.read(line)?.let { send(it) }
                }
                output.unanswered().forEach { send(it) }
            } catch (_: IOException) {
                // The pipe closed under the reader: the pings were stopped.
            }
            close()
        }
        // Stopped or done: nothing keeps running. Destroying also ends the reader's blocked read.
        awaitClose { process.destroy() }
    }.flowOn(Dispatchers.IO)

    override suspend fun reachable(target: String, timeoutMs: Int): Boolean = withContext(Dispatchers.IO) {
        runCatching { InetAddress.getByName(target).isReachable(timeoutMs) }.getOrDefault(false)
    }

    companion object {
        /** Everything [text] (one run's whole output) says, as [echo] would have streamed it. */
        internal fun parse(text: String): List<PingEvent> {
            val output = PingOutput()
            return text.lineSequence().mapNotNull(output::read).toList() + output.unanswered()
        }
    }
}

/** Reads one run of `ping`'s output, line by line, remembering which requests were answered. */
private class PingOutput {
    private val answered = mutableSetOf<Int>()
    private var transmitted: Int? = null

    fun read(raw: String): PingEvent? {
        val line = raw.trim()
        if (line.isEmpty()) return null
        HEADER.matchEntire(line)?.let { return PingEvent.Started(it.groupValues[1], it.groupValues[2]) }
        REPLY.find(line)?.let { m ->
            // A number ping could not have printed (too long, "1.2.3") makes the line unreadable: skipped.
            val seq = m.groupValues[3].toIntOrNull() ?: return null
            val timeMs = m.groupValues[5].toFloatOrNull() ?: return null
            if (!answered.add(seq)) return null
            val from = m.groupValues[2].substringAfter('(').substringBefore(')').trim().ifEmpty { m.groupValues[2] }
            return PingEvent.Reply(
                seq = seq,
                from = from,
                timeMs = timeMs,
                ttl = m.groupValues[4].toIntOrNull(),
                bytes = m.groupValues[1].toIntOrNull(),
            )
        }
        NO_ANSWER.find(line)?.let { m ->
            val seq = m.groupValues[1].toIntOrNull() ?: return null
            return if (answered.add(seq)) PingEvent.Lost(seq) else null
        }
        FROM.find(line)?.let { m ->
            val seq = m.groupValues[2].toIntOrNull() ?: return null
            if (!answered.add(seq)) return null
            val what = m.groupValues[3].trim()
            return if (EXPIRED.containsMatchIn(what)) PingEvent.Expired(seq, m.groupValues[1]) else PingEvent.Lost(seq, "$what from ${m.groupValues[1]}")
        }
        TRANSMITTED.find(line)?.let { transmitted = it.groupValues[1].toIntOrNull() ?: transmitted; return null }
        if (line.startsWith("ping:", ignoreCase = true)) return PingEvent.Failed(line.removePrefix("ping:").trim())
        return null
    }

    /** The requests the closing count says were sent but that nothing answered. */
    fun unanswered(): List<PingEvent> = (1..(transmitted ?: 0)).filter { it !in answered }.map { PingEvent.Lost(it) }

    companion object {
        private val HEADER = Regex("""PING (\S+) \(([^)]+)\).*""")
        // "64 bytes from 10.0.0.5: icmp_seq=1 ttl=64 time=0.42 ms", also "from nas (10.0.0.5): …" and IPv6.
        private val REPLY = Regex("""(\d+) bytes from (.+?): icmp_seq=(\d+)(?: ttl=(\d+))?.*?time[=<]\s*([0-9.]+)\s*ms""")
        private val NO_ANSWER = Regex("""no answer yet for icmp_seq=(\d+)""")
        // IP captures end on an alphanumeric so IPv6's own colons stay in while the delimiter stays out.
        private val FROM = Regex("""[Ff]rom ([0-9a-fA-F.:]*[0-9a-fA-F])(?: \([^)]*\))?:? icmp_seq=(\d+)\s*(.*)""")
        private val EXPIRED = Regex("""Time to live exceeded|Time exceeded""", RegexOption.IGNORE_CASE)
        private val TRANSMITTED = Regex("""(\d+) packets transmitted""")
    }
}

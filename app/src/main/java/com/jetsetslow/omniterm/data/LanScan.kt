package com.jetsetslow.omniterm.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Host Scan's sweep of the phone's own network ([LanNetwork]): each address probed at most
 * [CONCURRENCY] at a time, with how far it has got, and stopped at once when it is cancelled.
 * Plain Kotlin over [PingEngine], so the rules are tested on the JVM and the Go core's engine
 * replaces only the adapters.
 */
object LanScan {
    const val MIN_PINGS = 1
    const val MAX_PINGS = 5
    const val DEFAULT_PINGS = 1

    /** Addresses probed at once: a /22 takes 16 rounds. */
    const val CONCURRENCY = 64

    /** How long one ping of one address waits for its answer. */
    const val PING_TIMEOUT_MS = 400

    /** Why [count] pings per address cannot be used, or null. A scan has to finish, so 0 (until stopped) is refused. */
    fun pingsProblem(count: Int?): String? = when {
        count == 0 -> "A scan has to finish, so it cannot ping until stopped: pick $MIN_PINGS to $MAX_PINGS."
        count == null || count !in MIN_PINGS..MAX_PINGS -> "Pick $MIN_PINGS to $MAX_PINGS pings per address."
        else -> null
    }

    /** Whether [target] answers one of [pings] pings, stopping at the first answer. */
    suspend fun answers(ping: PingEngine, target: String, pings: Int, timeoutMs: Int = PING_TIMEOUT_MS): Boolean {
        repeat(pings.coerceIn(MIN_PINGS, MAX_PINGS)) { if (ping.reachable(target, timeoutMs)) return true }
        return false
    }

    /**
     * Probes each of [addresses] with [probe], at most [concurrency] at once, calling [onProgress]
     * with how many are done; what answered comes back in the order of [addresses]. Cancelling the
     * caller cancels every probe and starts no new one.
     */
    suspend fun <T : Any> sweep(
        addresses: List<String>,
        concurrency: Int = CONCURRENCY,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        probe: suspend (String) -> T?,
    ): List<T> = coroutineScope {
        val limiter = Semaphore(concurrency)
        val done = AtomicInteger()
        addresses.map { address ->
            async {
                limiter.withPermit { probe(address) }.also { onProgress(done.incrementAndGet(), addresses.size) }
            }
        }.awaitAll().filterNotNull()
    }
}

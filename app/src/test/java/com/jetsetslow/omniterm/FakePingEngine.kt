package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.PingEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A ping engine for the tests: request n is answered by [answer] every [intervalMs], [count] of
 * them or until stopped. It records what it was asked and how many runs are still going, so a
 * test sees that a stopped ping leaves nothing running.
 */
internal class FakePingEngine(
    private val intervalMs: Long = 20,
    private val answer: (seq: Int) -> PingEvent = { PingEvent.Reply(it, "192.0.2.5", 0.5f, ttl = 64, bytes = 64) },
) : PingEngine {
    val asked = CopyOnWriteArrayList<Pair<String, Int>>()
    val running = AtomicInteger()

    override fun echo(target: String, count: Int, timeoutMs: Int, ttl: Int?): Flow<PingEvent> = flow {
        asked += target to count
        running.incrementAndGet()
        try {
            emit(PingEvent.Started(target, "192.0.2.5"))
            var seq = 1
            while (count == 0 || seq <= count) {
                delay(intervalMs)
                emit(answer(seq++))
            }
        } finally {
            running.decrementAndGet()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun reachable(target: String, timeoutMs: Int): Boolean = true
}

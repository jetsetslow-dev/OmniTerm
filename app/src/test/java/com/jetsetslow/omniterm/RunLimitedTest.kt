package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.runLimited
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** How many expensive reads a fan-out lets run at once. */
class RunLimitedTest {
    @Test
    fun onlyTheAllowedNumberReadAtOnce() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val most = AtomicInteger()
        val started = AtomicInteger()
        val fourStarted = CompletableDeferred<Unit>()
        val round = launch {
            runLimited((1..12).toList(), parallel = 4) {
                val now = active.incrementAndGet()
                most.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                if (started.incrementAndGet() == 4) fourStarted.complete(Unit)
                gate.await()
                active.decrementAndGet()
            }
        }
        // Four have started and none can finish until the gate opens: with no limit the other
        // eight run too, before this coroutine is resumed, and most would reach twelve.
        fourStarted.await()
        gate.complete(Unit)
        round.join()
        assertEquals("four read at once, no more", 4, most.get())
    }
}

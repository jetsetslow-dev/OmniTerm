package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.LanHostnameResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Host Scan's reverse DNS lookup keeps to its time limit. The phone's resolver ignores a thread's
 * interrupt, so a limit that waited for the interrupted lookup to give up waited as long as the
 * resolver took, for every device found (backlog, 2026-11-30).
 */
class ReverseDnsTimeoutTest {

    /** A lookup that, like the JDK resolver, carries on through an interrupt until [blockMs] pass. */
    private fun deafLookup(blockMs: Long): (String) -> String? = {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(blockMs)
        while (System.nanoTime() < until) {
            try {
                Thread.sleep(20)
            } catch (_: InterruptedException) {
                // Ignored, as InetAddress.getCanonicalHostName does.
            }
        }
        "slow.lan"
    }

    @Test
    fun aLookupThatIgnoresItsInterruptIsAbandonedAtTheLimit() = runBlocking {
        val started = System.nanoTime()
        val name = LanHostnameResolver.boundedReverseDns("192.0.2.7", timeoutMs = 200, lookup = deafLookup(3_000))
        val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertNull(name)
        assertTrue("gave up after ${tookMs} ms, not at the 200 ms limit", tookMs < 1_500)
    }

    @Test
    fun aLookupInTimeGivesItsName() = runBlocking {
        assertEquals("nas.lan", LanHostnameResolver.boundedReverseDns("192.0.2.8", timeoutMs = 2_000) { "nas.lan" })
    }
}

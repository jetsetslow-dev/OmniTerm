package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The sweep's own rules: pings per address 1 to 5 (never until stopped), a cap on probes at once, and its progress. */
class LanScanTest {
    @Test
    fun pingsPerAddressAreOneToFiveAndASweepNeverPingsUntilStopped() {
        assertThat(LanScan.pingsProblem(0)).isEqualTo("A scan has to finish, so it cannot ping until stopped: pick 1 to 5.")
        assertThat(LanScan.pingsProblem(6)).isEqualTo("Pick 1 to 5 pings per address.")
        assertThat(LanScan.pingsProblem(null)).isEqualTo("Pick 1 to 5 pings per address.")
        (1..5).forEach { assertThat(LanScan.pingsProblem(it)).isNull() }
        assertThat(LanScan.DEFAULT_PINGS).isEqualTo(1)
    }

    @Test
    fun aSweepProbesAtMostItsCapAtOnceAndCountsEveryAddress() = runBlocking {
        val inFlight = AtomicInteger()
        val most = AtomicInteger()
        val progress = mutableListOf<Int>()
        val addresses = (1..50).map { "192.0.2.$it" }
        val found = LanScan.sweep(addresses, concurrency = 8, onProgress = { done, total ->
            assertThat(total).isEqualTo(50)
            synchronized(progress) { progress += done }
        }) { ip ->
            most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            delay(10)
            inFlight.decrementAndGet()
            ip.takeIf { it.endsWith("7") }
        }
        assertThat(most.get()).isAtMost(8)
        assertThat(most.get()).isGreaterThan(1)
        assertThat(progress.sorted()).isEqualTo((1..50).toList())
        assertThat(found).containsExactly("192.0.2.7", "192.0.2.17", "192.0.2.27", "192.0.2.37", "192.0.2.47").inOrder()
    }
}

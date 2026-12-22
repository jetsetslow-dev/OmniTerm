package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.tunnel.tunnelWatcherHasWork
import com.jetsetslow.omniterm.ui.nextStoppedSleepMs
import com.jetsetslow.omniterm.ui.postponedDueAt
import com.jetsetslow.omniterm.ui.shouldProbeShares
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The decisions that keep the background loops from waking up for nothing: the stopped telemetry
 * loop sleeps until the next due phone-side check, a skipped check is moved forward, the share
 * probe runs only on screen, and the tunnel watcher only while a tunnel is up.
 */
class BackgroundLoopPolicyTest {
    @Test
    fun theStoppedLoopSleepsUntilTheNextDueCheck() {
        assertEquals(30_000L, nextStoppedSleepMs(now = 10_000L, dueTimes = listOf(40_000L, 90_000L)))
    }

    @Test
    fun aDueCheckInThePastDoesNotSpinTheLoop() {
        assertEquals(1_000L, nextStoppedSleepMs(now = 10_000L, dueTimes = listOf(5_000L)))
    }

    @Test
    fun withNothingScheduledTheStoppedLoopWaitsForTheApp() {
        assertNull(nextStoppedSleepMs(now = 10_000L, dueTimes = emptyList()))
    }

    @Test
    fun aSkippedChecksDueTimeMovesForwardOneInterval() {
        assertEquals(70_000L, postponedDueAt(due = 5_000L, now = 10_000L, intervalMs = 60_000L))
    }

    @Test
    fun aDueTimeInTheFutureIsLeftAlone() {
        assertEquals(90_000L, postponedDueAt(due = 90_000L, now = 10_000L, intervalMs = 60_000L))
    }

    @Test
    fun sharesAreProbedOnlyOnScreenAndAlone() {
        assertTrue(shouldProbeShares(inForeground = true, batterySaver = false, alreadyRunning = false))
        assertFalse("in the background", shouldProbeShares(inForeground = false, batterySaver = false, alreadyRunning = false))
        assertFalse("battery saver", shouldProbeShares(inForeground = true, batterySaver = true, alreadyRunning = false))
        assertFalse("a sweep is running", shouldProbeShares(inForeground = true, batterySaver = false, alreadyRunning = true))
    }

    @Test
    fun theTunnelWatcherHasWorkOnlyWhileATunnelIsUp() {
        assertFalse(tunnelWatcherHasWork(runningTunnels = 0))
        assertTrue(tunnelWatcherHasWork(runningTunnels = 1))
    }
}

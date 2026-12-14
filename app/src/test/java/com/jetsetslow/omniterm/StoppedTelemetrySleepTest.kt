package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.stoppedSleepMs
import org.junit.Assert.assertEquals
import org.junit.Test

/** How long the stopped telemetry loop sleeps before it offers the phone-side rounds again. */
class StoppedTelemetrySleepTest {
    @Test
    fun aPastDueCheckDoesNotSpinTheLoop() {
        // A past due time stays past when a round early-returns (alerts off, no network), so a
        // one-second floor made the backgrounded loop wake every second all night.
        assertEquals(15_000L, stoppedSleepMs(nextDue = 1L, now = 10_000L, interval = 15_000L))
    }

    @Test
    fun theSleepEndsAtTheNextDueCheckOrOneInterval() {
        assertEquals(5_000L, stoppedSleepMs(nextDue = 15_000L, now = 10_000L, interval = 15_000L))
        assertEquals(15_000L, stoppedSleepMs(nextDue = 60_000L, now = 10_000L, interval = 15_000L))
        assertEquals(15_000L, stoppedSleepMs(nextDue = null, now = 10_000L, interval = 15_000L))
    }
}

package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.formatIntervalDuration
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The cadence half of `UpdatedAgoText`: the configured telemetry interval (5–300 s) rendered
 * as a duration. Full form uses spaced units ("15 s", "1 min", "1 min 30 s"); the short form
 * for crowded bars drops the spaces and shortens the minute unit ("15s", "1m", "1m30s").
 */
class UpdatedAgoIntervalTest {

    private fun full(intervalMs: Long): String = formatIntervalDuration(intervalMs, short = false, secondUnit = "s", minuteUnit = "min")

    private fun short(intervalMs: Long): String = formatIntervalDuration(intervalMs, short = true, secondUnit = "s", minuteUnit = "m")

    @Test
    fun secondsUnderAMinuteReadAsSeconds() {
        assertEquals("5 s", full(5_000))
        assertEquals("15 s", full(15_000))
        assertEquals("59 s", full(59_000))
        assertEquals("5s", short(5_000))
        assertEquals("15s", short(15_000))
    }

    @Test
    fun wholeMinutesReadAsMinutesWithoutTrailingSeconds() {
        assertEquals("1 min", full(60_000))
        assertEquals("5 min", full(300_000))
        assertEquals("1m", short(60_000))
        assertEquals("5m", short(300_000))
    }

    @Test
    fun minutesAndSecondsBothReadWhenEitherIsPresent() {
        assertEquals("1 min 30 s", full(90_000))
        assertEquals("2 min 5 s", full(125_000))
        assertEquals("1m30s", short(90_000))
        assertEquals("2m5s", short(125_000))
    }

    @Test
    fun nonPositiveIntervalsClampToZeroSeconds() {
        assertEquals("0 s", full(0))
        assertEquals("0 s", full(-5_000))
        assertEquals("0s", short(0))
    }
}

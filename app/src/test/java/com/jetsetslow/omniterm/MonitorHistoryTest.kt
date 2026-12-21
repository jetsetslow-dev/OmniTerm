package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.ui.ChartPoint
import com.jetsetslow.omniterm.ui.HistoryRange
import com.jetsetslow.omniterm.ui.TimedMetricPoint
import com.jetsetslow.omniterm.ui.buildHourlyMetricSeries
import com.jetsetslow.omniterm.ui.chartEndpointLabels
import com.jetsetslow.omniterm.ui.chartLayout
import com.jetsetslow.omniterm.ui.defaultHistoryDays
import com.jetsetslow.omniterm.ui.nearestTimedChartPoint
import com.jetsetslow.omniterm.ui.historyRanges
import com.jetsetslow.omniterm.ui.localHourStart
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorHistoryTest {
    @Test
    fun hourlySeriesAveragesCpuRamAndOnlyObservedTemperatures() {
        val history = listOf(
            metric(timestamp = 1_000, cpu = 20f, ram = 40f, temperature = 70f),
            metric(timestamp = 2_000, cpu = 40f, ram = 60f, temperature = null),
            metric(timestamp = 3_600_500, cpu = 80f, ram = 90f, temperature = null),
        )

        val series = buildHourlyMetricSeries(history, utc)

        assertEquals(listOf(30f, 80f), series.cpu.map { it.value })
        assertEquals(listOf(50f, 90f), series.ram.map { it.value })
        assertEquals(listOf(70f), series.temperature.map { it.value })
        assertEquals(listOf(0L, 3_600_000L), series.cpu.map { it.timestamp })
    }

    @Test
    fun temperatureSeriesIsEmptyWhenHostHasNoSensor() {
        val series = buildHourlyMetricSeries(
            listOf(
                metric(timestamp = 1_000, cpu = 20f, ram = 40f, temperature = null),
                metric(timestamp = 3_600_500, cpu = 30f, ram = 50f, temperature = null),
            ),
            utc,
        )

        assertTrue(series.temperature.isEmpty())
    }

    /**
     * Hours are the phone's clock hours. They were cut in UTC, so in India (UTC+5:30) 10:00 and
     * 10:40 fell in two hours, drawn at 09:30 and 10:30.
     */
    @Test
    fun hoursAreThePhonesClockHours() {
        val india = TimeZone.getTimeZone("Asia/Kolkata")
        val tenIst = 1_763_872_200_000L // 2025-11-23 10:00 IST (04:30 UTC)
        val history = listOf(
            metric(timestamp = tenIst, cpu = 20f, ram = 40f, temperature = null),
            metric(timestamp = tenIst + 40 * MINUTE, cpu = 40f, ram = 60f, temperature = null),
            metric(timestamp = tenIst + 60 * MINUTE, cpu = 90f, ram = 90f, temperature = null),
        )
        val previous = TimeZone.getDefault()
        val series = try {
            TimeZone.setDefault(india)
            buildHourlyMetricSeries(history)
        } finally {
            TimeZone.setDefault(previous)
        }
        assertEquals(listOf(tenIst, tenIst + HOUR), series.cpu.map { it.timestamp })
        assertEquals(listOf(30f, 90f), series.cpu.map { it.value })
    }

    @Test
    fun localHourStartsUseTheOffsetAtEachTimestamp() {
        val cases = listOf(
            Triple("America/New_York", "2024-01-15T17:34:56Z", "2024-01-15T17:00:00Z"),
            Triple("Asia/Kolkata", "2024-01-15T04:34:56Z", "2024-01-15T04:30:00Z"),
            Triple("America/New_York", "2024-03-10T06:30:00Z", "2024-03-10T06:00:00Z"),
            Triple("America/New_York", "2024-03-10T07:30:00Z", "2024-03-10T07:00:00Z"),
            Triple("America/New_York", "2024-11-03T05:30:00Z", "2024-11-03T05:00:00Z"),
            Triple("America/New_York", "2024-11-03T06:30:00Z", "2024-11-03T06:00:00Z"),
            Triple("UTC", "1969-12-31T23:59:59.999Z", "1969-12-31T23:00:00Z"),
        )

        for ((zoneId, timestamp, expected) in cases) {
            assertEquals(
                "$zoneId at $timestamp",
                Instant.parse(expected).toEpochMilli(),
                localHourStart(Instant.parse(timestamp).toEpochMilli(), TimeZone.getTimeZone(zoneId)),
            )
        }
    }

    /** Points sit at their time, not their index: hours with no data take their room and break the line. */
    @Test
    fun pointsArePlacedByTimeAndMissingHoursBreakTheLine() {
        val hours = listOf(0, 1, 2, 6, 7, 9).map { TimedMetricPoint(it * HOUR, 50f) }
        val layout = chartLayout(hours, start = 0, end = 10 * HOUR, bucketMs = HOUR, maxY = 100f)
        assertEquals(
            listOf(listOf(0f, 0.1f, 0.2f), listOf(0.6f, 0.7f), listOf(0.9f)),
            layout.segments.map { run -> run.map { it.x.round() } },
        )
        assertEquals(listOf(0.2f to 0.6f, 0.7f to 0.9f), layout.gaps.map { it.first.round() to it.second.round() })
        assertTrue(layout.segments.flatten().all { it.y == 0.5f })
    }

    @Test
    fun timeBeforeTheFirstPointAndAfterTheLastIsAGap() {
        val day = 24 * HOUR
        val layout = chartLayout(
            listOf(TimedMetricPoint(6 * HOUR, 150f), TimedMetricPoint(7 * HOUR, -5f)),
            start = 0, end = day, bucketMs = HOUR, maxY = 100f,
        )
        assertEquals(listOf(listOf(ChartPoint(0.25f, 1f), ChartPoint(7f / 24, 0f))), layout.segments)
        assertEquals(listOf(0f to 0.25f, 7f / 24 to 1f), layout.gaps)
        val empty = chartLayout(emptyList(), start = 0, end = day, bucketMs = HOUR, maxY = 100f)
        assertTrue(empty.segments.isEmpty())
        assertEquals(listOf(0f to 1f), empty.gaps)
    }

    /** Tap/drag inspection picks the reading nearest the touch fraction, scaled like the line. */
    @Test
    fun inspectionPicksTheNearestTimedPoint() {
        val timed = listOf(
            TimedMetricPoint(0, 10f),
            TimedMetricPoint(2 * HOUR, 80f),
            TimedMetricPoint(9 * HOUR, 30f),
        )
        val near = nearestTimedChartPoint(timed, start = 0, end = 10 * HOUR, maxY = 100f, fraction = 0.19f)
        assertEquals(TimedMetricPoint(2 * HOUR, 80f).timestamp, near?.timestamp)
        assertEquals(80f, near?.value)
        assertEquals(0.2f, near?.x)
        assertEquals(0.8f, near?.y)
        // Fractions at the edges clamp to the first/last point.
        assertEquals(0L, nearestTimedChartPoint(timed, 0, 10 * HOUR, 100f, -1f)?.timestamp)
        assertEquals(9 * HOUR, nearestTimedChartPoint(timed, 0, 10 * HOUR, 100f, 2f)?.timestamp)
        // Nothing to pick in an empty series.
        assertEquals(null, nearestTimedChartPoint(emptyList(), 0, 10 * HOUR, 100f, 0.5f))
        // Values clamp to the plot like the line does.
        val hot = nearestTimedChartPoint(listOf(TimedMetricPoint(0, 150f)), 0, HOUR, 100f, 0f)
        assertEquals(1f, hot?.y)
    }

    /** The picker offers 1, 7 and 30 days; longer than history keeps is off, and the kept length is offered. */
    @Test
    fun historyRangesStopAtWhatIsKept() {
        assertEquals(listOf(HistoryRange(1, true), HistoryRange(7, true), HistoryRange(30, false)), historyRanges(7))
        assertEquals(
            listOf(HistoryRange(1, true), HistoryRange(3, true), HistoryRange(7, false), HistoryRange(30, false)),
            historyRanges(3),
        )
        assertEquals(listOf(HistoryRange(1, true), HistoryRange(7, true), HistoryRange(30, true)), historyRanges(30))
        assertEquals(listOf(HistoryRange(1, true), HistoryRange(7, false), HistoryRange(30, false)), historyRanges(1))
        assertEquals(7, defaultHistoryDays(30))
        assertEquals(3, defaultHistoryDays(3))
    }

    @Test
    fun endpointLabelsShowRealTimesAndAddDatesAcrossDays() {
        assertEquals(
            "00:00:01" to "00:00:31",
            chartEndpointLabels(listOf(1_000, 31_000), Locale.US, utc),
        )
        assertEquals(
            "Jan 1 23:59" to "Jan 2 00:01",
            chartEndpointLabels(
                listOf(86_340_000, 86_460_000),
                Locale.US,
                utc,
            ),
        )
    }

    private val utc = TimeZone.getTimeZone("UTC")

    private fun Float.round() = Math.round(this * 1000) / 1000f

    private fun metric(
        timestamp: Long,
        cpu: Float,
        ram: Float,
        temperature: Float?,
    ) = MetricHistoryEntity(
        serverId = 1,
        timestamp = timestamp,
        cpuUsage = cpu,
        ramUsage = ram,
        diskUsage = 10f,
        latency = 5,
        networkIn = 0f,
        networkOut = 0f,
        cpuTemperatureC = temperature,
    )

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}

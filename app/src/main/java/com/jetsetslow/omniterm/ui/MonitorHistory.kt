package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.UsageShare
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A host's stored history from [start] to [end]: the rows, oldest first, and how many raw samples they average. */
data class MetricHistoryWindow(val start: Long, val end: Long, val rows: List<MetricHistoryEntity>, val sampleCount: Int)

internal data class TimedMetricPoint(
    val timestamp: Long,
    val value: Float,
)

internal data class HourlyMetricSeries(
    val cpu: List<TimedMetricPoint>,
    val ram: List<TimedMetricPoint>,
    val temperature: List<TimedMetricPoint>,
)

/**
 * Condenses retained telemetry into one point per clock hour of [timeZone], placed at the hour's
 * start. Hours were cut in UTC, so in a zone half an hour off UTC (India) every point sat at ":30"
 * and an hour's samples were split between two points. Temperature buckets are omitted when no
 * sensor value was recorded, allowing the UI to hide that chart without inventing zeroes.
 */
internal fun buildHourlyMetricSeries(
    history: List<MetricHistoryEntity>,
    timeZone: TimeZone = TimeZone.getDefault(),
): HourlyMetricSeries {
    val buckets = history.groupBy { localHourStart(it.timestamp, timeZone) }.toSortedMap()
    return HourlyMetricSeries(
        cpu = buckets.map { (hour, rows) ->
            TimedMetricPoint(hour, UsageShare.clamp(rows.map { it.cpuUsage }.average().toFloat()))
        },
        ram = buckets.map { (hour, rows) ->
            TimedMetricPoint(hour, UsageShare.clamp(rows.map { it.ramUsage }.average().toFloat()))
        },
        temperature = buckets.mapNotNull { (hour, rows) ->
            val readings = rows.mapNotNull { it.cpuTemperatureC }
            readings.takeIf { it.isNotEmpty() }?.let {
                TimedMetricPoint(hour, it.average().toFloat())
            }
        },
    )
}

/** The start of the clock hour of [timeZone] that [timestamp] falls in. */
internal fun localHourStart(timestamp: Long, timeZone: TimeZone): Long =
    timestamp - Math.floorMod(timestamp + timeZone.getOffset(timestamp), HOUR_MS)

/** A point of a chart, both coordinates 0 to 1: [x] from the window's start, [y] from the bottom. */
internal data class ChartPoint(val x: Float, val y: Float)

/**
 * A chart drawn by time: each [segments] entry is a run of points with no gap between them, drawn
 * as one line (a run of one is a dot), and [gaps] are the spans (x from and to) with no data.
 */
internal data class ChartLayout(val segments: List<List<ChartPoint>>, val gaps: List<Pair<Float, Float>>)

/**
 * Places [points] by their time in the window [start] to [end], each point standing for [bucketMs]
 * (an hour for the history). Points used to be spaced by index, so a day the host was off took no
 * room and the hours either side were joined. Two points more than one and a half buckets apart
 * break the line and the time between them is a gap, as is the time before the first point and
 * after the last when it is that long. Values are scaled to [maxY] and clamped.
 */
internal fun chartLayout(points: List<TimedMetricPoint>, start: Long, end: Long, bucketMs: Long, maxY: Float): ChartLayout {
    val span = (end - start).coerceAtLeast(1L).toFloat()
    fun x(ts: Long) = ((ts - start) / span).coerceIn(0f, 1f)
    val sorted = points.filter { it.timestamp in start..end }.sortedBy { it.timestamp }
    if (sorted.isEmpty()) return ChartLayout(emptyList(), listOf(0f to 1f))
    val breakAfter = bucketMs * 3 / 2
    val segments = mutableListOf<MutableList<ChartPoint>>()
    val gaps = mutableListOf<Pair<Float, Float>>()
    if (sorted.first().timestamp - start > breakAfter) gaps += 0f to x(sorted.first().timestamp)
    var previous: TimedMetricPoint? = null
    for (point in sorted) {
        val last = previous
        if (last == null || point.timestamp - last.timestamp > breakAfter) {
            if (last != null) gaps += x(last.timestamp) to x(point.timestamp)
            segments += mutableListOf<ChartPoint>()
        }
        segments.last() += ChartPoint(x(point.timestamp), (point.value / maxY).coerceIn(0f, 1f))
        previous = point
    }
    if (end - sorted.last().timestamp > breakAfter) gaps += x(sorted.last().timestamp) to 1f
    return ChartLayout(segments, gaps)
}

/** A history range the picker offers: [days] long, or off because history keeps fewer days. */
internal data class HistoryRange(val days: Int, val enabled: Boolean)

/**
 * The ranges the history picker shows for a [retentionDays] setting: 1, 7 and 30 days, those longer
 * than what is kept turned off, and the kept length itself when it is none of them, so the whole
 * history is always one tap away.
 */
internal fun historyRanges(retentionDays: Int): List<HistoryRange> {
    val kept = retentionDays.coerceIn(1, 30)
    return (listOf(1, 7, 30) + kept).distinct().sorted().map { HistoryRange(it, it <= kept) }
}

/** The range the picker starts on: a week, or everything kept when that is less. */
internal fun defaultHistoryDays(retentionDays: Int): Int = minOf(7, retentionDays.coerceIn(1, 30))

/**
 * Produces compact, real endpoint timestamps for a chart. A date is included when the endpoints
 * cross a local calendar day; short same-day live ranges retain seconds.
 */
internal fun chartEndpointLabels(
    timestamps: List<Long>,
    locale: Locale = Locale.getDefault(),
    timeZone: TimeZone = TimeZone.getDefault(),
): Pair<String, String> {
    if (timestamps.isEmpty()) return "—" to "—"
    val first = timestamps.first()
    val last = timestamps.last()
    val dayFormat = SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply { this.timeZone = timeZone }
    val crossesDay = dayFormat.format(Date(first)) != dayFormat.format(Date(last))
    val pattern = when {
        crossesDay -> "MMM d HH:mm"
        last - first < HOUR_MS -> "HH:mm:ss"
        else -> "HH:mm"
    }
    val formatter = SimpleDateFormat(pattern, locale).apply { this.timeZone = timeZone }
    return formatter.format(Date(first)) to formatter.format(Date(last))
}

internal const val HOUR_MS = 3_600_000L
internal const val DAY_MS = 24 * HOUR_MS

/** A chart point picked by tap/drag inspection: normalized position plus the raw reading. */
internal data class InspectedChartPoint(val x: Float, val y: Float, val value: Float, val timestamp: Long?)

/**
 * The point in [timed] (already window-filtered and time-sorted by the caller) nearest to
 * [fraction] (0..1 across [start]..[end]), for chart tap/drag inspection. [maxY] scales the
 * marker's y exactly as [chartLayout] scales the line. Null when there is nothing to pick.
 */
internal fun nearestTimedChartPoint(
    timed: List<TimedMetricPoint>,
    start: Long,
    end: Long,
    maxY: Float,
    fraction: Float,
): InspectedChartPoint? {
    if (timed.isEmpty()) return null
    val span = (end - start).coerceAtLeast(1L).toFloat()
    val f = fraction.coerceIn(0f, 1f)
    val candidate = timed.minByOrNull { kotlin.math.abs((it.timestamp - start) / span - f) } ?: return null
    return InspectedChartPoint(
        x = ((candidate.timestamp - start) / span).coerceIn(0f, 1f),
        y = (candidate.value / maxY).coerceIn(0f, 1f),
        value = candidate.value,
        timestamp = candidate.timestamp,
    )
}

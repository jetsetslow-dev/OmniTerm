package com.jetsetslow.omniterm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.ui.TimedMetricPoint
import com.jetsetslow.omniterm.ui.buildHourlyMetricSeries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

/**
 * Tier-2 parity: the SQL hourly aggregation (`hourlySince`) must bucket exactly like the
 * in-Kotlin `localHourStart` path it replaces, across DST transitions — the risk the
 * handover flagged for this work. Compared against [buildHourlyMetricSeries] (the old path)
 * on the same raw rows, in America/New_York.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MetricHourlyAggregationTest {
    private val zone: TimeZone = TimeZone.getTimeZone("America/New_York")

    private fun localEpochMs(year: Int, month: Int, day: Int, hour: Int): Long {
        val cal = Calendar.getInstance(zone)
        cal.clear()
        cal.set(year, month - 1, day, hour, 0, 0)
        return cal.timeInMillis
    }

    private fun rowsFrom(startMs: Long, steps: Int): List<MetricHistoryEntity> =
        (0 until steps).map { i ->
            MetricHistoryEntity(
                serverId = 7,
                timestamp = startMs + i * 30 * 60_000L,
                cpuUsage = ((i * 37) % 100).toFloat(),
                ramUsage = ((i * 11) % 90).toFloat(),
                diskUsage = 0f,
                latency = 0,
                networkIn = 0f,
                networkOut = 0f,
                cpuTemperatureC = if (i % 3 == 0) null else 40f + (i % 17),
            )
        }

    @Test
    fun hourlySqlMatchesKotlinBucketingAcrossDstTransitions() = runBlocking {
        val previousZone = TimeZone.getDefault()
        TimeZone.setDefault(zone)
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(application, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                // Spring forward 2026-03-08 (02:00 -> 03:00) and fall back 2026-11-01
                // (02:00 -> 01:00 repeats): 17 half-hour samples from 22:00 the evening before.
                val springs = rowsFrom(localEpochMs(2026, 3, 7, 22), 17)
                val falls = rowsFrom(localEpochMs(2026, 10, 31, 22), 17)
                val all = springs + falls
                all.forEach { db.metricHistoryDao().insertMetric(it) }

                val since = localEpochMs(2026, 3, 7, 0)
                val sql = db.metricHistoryDao().hourlySince(7, since)
                val kotlin = buildHourlyMetricSeries(all.filter { it.timestamp >= since }, zone)

                fun compare(name: String, sqlPoints: List<TimedMetricPoint>, kotlinPoints: List<TimedMetricPoint>) {
                    assertEquals("$name bucket count", kotlinPoints.size, sqlPoints.size)
                    kotlinPoints.zip(sqlPoints).forEach { (expected, actual) ->
                        assertEquals("$name bucket start", expected.timestamp, actual.timestamp)
                        assertEquals("$name value at ${expected.timestamp}", expected.value.toDouble(), actual.value.toDouble(), 0.01)
                    }
                }
                assertTrue("SQL returned no buckets", sql.isNotEmpty())
                compare("cpu", sql.map { TimedMetricPoint(it.bucketStart, it.avgCpu) }, kotlin.cpu)
                compare("ram", sql.map { TimedMetricPoint(it.bucketStart, it.avgRam) }, kotlin.ram)
                compare(
                    "temp",
                    sql.mapNotNull { row -> row.avgTemp?.let { TimedMetricPoint(row.bucketStart, it) } },
                    kotlin.temperature,
                )
            } finally {
                db.close()
            }
        } finally {
            TimeZone.setDefault(previousZone)
        }
    }
}

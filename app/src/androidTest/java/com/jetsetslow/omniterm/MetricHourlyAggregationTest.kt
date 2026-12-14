package com.jetsetslow.omniterm

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.ui.TimedMetricPoint
import com.jetsetslow.omniterm.ui.buildHourlyMetricSeries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * Tier-2 parity: the SQL hourly aggregation (`hourlySince`) must bucket exactly like the
 * in-Kotlin `localHourStart` path it replaces. Compared against [buildHourlyMetricSeries]
 * (the old path) on the same raw rows in the *device* timezone (SQLite `localtime` and
 * Kotlin share it on a real device, which is the production invariant). The sample window
 * straddles a DST transition when the device zone has one in 2026 (America/New_York is
 * the reference case: spring-forward Mar 8 and fall-back Nov 1 are both sampled).
 * Instrumented (not Robolectric) because SQLite's `localtime` must follow the device
 * timezone database both sides share.
 */
@RunWith(AndroidJUnit4::class)
class MetricHourlyAggregationTest {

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
    fun hourlySqlMatchesKotlinBucketing() = runBlocking {
        val zoneId = ZoneId.systemDefault()
        val zone = TimeZone.getTimeZone(zoneId)
        fun localEpochMs(year: Int, month: Int, day: Int, hour: Int): Long =
            LocalDateTime.of(year, month, day, hour, 0).atZone(zoneId).toInstant().toEpochMilli()

        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            // Windows straddling the 2026 DST transitions where the zone has them
            // (17 half-hour samples from 22:00 the evening before); on a no-DST zone
            // these are plain consecutive hours, which still pins the offset arithmetic.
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
            // Sanity: the instant math above really used the device zone (not UTC).
            assertTrue(Instant.ofEpochMilli(since).atZone(zoneId).hour == 0)
        } finally {
            db.close()
        }
    }
}

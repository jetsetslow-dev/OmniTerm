package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.widget.WIDGET_STALE_AFTER_MS
import com.jetsetslow.omniterm.ui.widget.WidgetRowLook
import com.jetsetslow.omniterm.ui.widget.widgetRowLook
import com.jetsetslow.omniterm.ui.widget.widgetRowModel
import org.junit.Test

class WidgetRowModelTest {

    private val host = ServerEntity(
        id = 7,
        name = "prod-db",
        host = "10.0.0.7",
        username = "deploy",
        status = "online",
        healthScore = 93,
    )

    private val sample = MetricHistoryEntity(
        serverId = 7,
        timestamp = 1_800_000_000_000L,
        cpuUsage = 12f,
        ramUsage = 34f,
        diskUsage = 56f,
        latency = 8,
        networkIn = 1f,
        networkOut = 2f,
    )

    @Test
    fun `hide details leaves no host name health or metric in the row model`() {
        val row = widgetRowModel(host, sample, hideDetails = true)

        assertThat(row.name).isNull()
        assertThat(row.healthScore).isNull()
        assertThat(row.metric).isNull()
        assertThat(row.masked).isTrue()
    }

    @Test
    fun `hide details keeps the id the row's click target needs`() {
        val row = widgetRowModel(host, sample, hideDetails = true)

        assertThat(row.serverId).isEqualTo(7)
    }

    @Test
    fun `visible rows keep the host name health and metric`() {
        val row = widgetRowModel(host, sample, hideDetails = false)

        assertThat(row.name).isEqualTo("prod-db")
        assertThat(row.healthScore).isEqualTo(93)
        assertThat(row.metric).isEqualTo(sample)
        assertThat(row.masked).isFalse()
    }

    @Test
    fun `hide details keeps the sample time so the row can still show its age`() {
        val row = widgetRowModel(host, sample, hideDetails = true)

        assertThat(row.checkedAt).isEqualTo(sample.timestamp)
    }

    @Test
    fun `a check that found the host offline gives the row its time and drops the old reading`() {
        val offline = host.copy(status = "offline", healthScore = -1)
        val checkedAt = sample.timestamp + 3 * WIDGET_STALE_AFTER_MS
        val row = widgetRowModel(offline, sample, hideDetails = false, lastCheckAt = checkedAt)

        assertThat(row.checkedAt).isEqualTo(checkedAt)
        assertThat(row.metric).isNull()
        assertThat(widgetRowLook(row.serverStatus, row.checkedAt, checkedAt)).isEqualTo(WidgetRowLook.OFFLINE)
        assertThat(widgetRowModel(offline, null, hideDetails = false, lastCheckAt = checkedAt).checkedAt)
            .isEqualTo(checkedAt)
    }

    @Test
    fun `a check that read the host keeps its reading`() {
        val row = widgetRowModel(host, sample, hideDetails = false, lastCheckAt = sample.timestamp + 5)

        assertThat(row.metric).isEqualTo(sample)
    }

    @Test
    fun `a sample older than the threshold is stale and never online`() {
        val now = sample.timestamp + WIDGET_STALE_AFTER_MS + 1

        assertThat(widgetRowLook("online", sample.timestamp, now))
            .isEqualTo(WidgetRowLook.STALE)
    }

    @Test
    fun `a sample at the threshold is still live`() {
        val now = sample.timestamp + WIDGET_STALE_AFTER_MS

        assertThat(widgetRowLook("online", sample.timestamp, now))
            .isEqualTo(WidgetRowLook.ONLINE)
        assertThat(widgetRowLook("offline", sample.timestamp, now))
            .isEqualTo(WidgetRowLook.OFFLINE)
        assertThat(widgetRowLook("connecting", sample.timestamp, now))
            .isEqualTo(WidgetRowLook.CONNECTING)
    }

    @Test
    fun `a row with no sample is never online`() {
        assertThat(widgetRowLook("online", checkedAtMs = null, nowMs = 1_800_000_000_000L))
            .isEqualTo(WidgetRowLook.NO_DATA)
    }
}

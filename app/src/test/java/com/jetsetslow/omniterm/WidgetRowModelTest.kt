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
    fun `hide sensitive leaves no host name health or metric in the row model`() {
        val row = widgetRowModel(host, sample, hideSensitiveInfo = true)

        assertThat(row.name).isNull()
        assertThat(row.healthScore).isNull()
        assertThat(row.metric).isNull()
        assertThat(row.masked).isTrue()
    }

    @Test
    fun `hide sensitive keeps the id the row's click target needs`() {
        val row = widgetRowModel(host, sample, hideSensitiveInfo = true)

        assertThat(row.serverId).isEqualTo(7)
    }

    @Test
    fun `visible rows keep the host name health and metric`() {
        val row = widgetRowModel(host, sample, hideSensitiveInfo = false)

        assertThat(row.name).isEqualTo("prod-db")
        assertThat(row.healthScore).isEqualTo(93)
        assertThat(row.metric).isEqualTo(sample)
        assertThat(row.masked).isFalse()
    }

    @Test
    fun `hide sensitive keeps the sample time so the row can still show its age`() {
        val row = widgetRowModel(host, sample, hideSensitiveInfo = true)

        assertThat(row.sampledAt).isEqualTo(sample.timestamp)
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
        assertThat(widgetRowLook("online", sampledAtMs = null, nowMs = 1_800_000_000_000L))
            .isEqualTo(WidgetRowLook.NO_DATA)
    }
}

package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.ServerEntity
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
}

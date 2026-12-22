package com.jetsetslow.omniterm

import android.content.Context
import android.graphics.PorterDuff
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.MeasurementSystem
import com.jetsetslow.omniterm.ui.widget.WIDGET_STALE_AFTER_MS
import com.jetsetslow.omniterm.ui.widget.WidgetRowModel
import com.jetsetslow.omniterm.ui.widget.bindWidgetRow
import com.jetsetslow.omniterm.ui.widget.widgetRowModel
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The launcher recycles widget row views and applies each new RemoteViews on top of the last one.
 * A row that was stale or hidden must come back fully live and visible when its data is fresh or
 * the hide-sensitive setting is turned off, instead of keeping the grey colour or hidden lines.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetRowRecycleRobolectricTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = 1_800_000_000_000L
    private val host = ServerEntity(
        id = 7, name = "prod-db", host = "10.0.0.7", username = "deploy",
        status = "online", healthScore = 93,
    )

    private fun sample(at: Long) = MetricHistoryEntity(
        serverId = 7, timestamp = at, cpuUsage = 12f, ramUsage = 34f, diskUsage = 56f,
        latency = 8, networkIn = 1f, networkOut = 2f,
    )

    private fun row(sampleAt: Long, hide: Boolean): WidgetRowModel =
        widgetRowModel(host, sample(sampleAt), hide)

    private fun bind(row: WidgetRowModel) =
        bindWidgetRow(context, 1, row, 0, now, MeasurementSystem.Metric)

    private fun text(view: View, id: Int) = view.findViewById<TextView>(id)

    @Test
    fun aStaleHiddenRowComesBackLiveAndVisibleOnTheSameRecycledView() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val parent: ViewGroup = FrameLayout(context)
        val staleHidden = bind(row(now - WIDGET_STALE_AFTER_MS - 60_000L, hide = true))
        val view = staleHidden.apply(context, parent)

        assertThat(text(view, R.id.widget_server_name).text.toString()).isEqualTo("Host 1")
        assertThat(text(view, R.id.widget_server_health).visibility).isEqualTo(View.GONE)
        assertThat(text(view, R.id.widget_server_metrics).visibility).isEqualTo(View.GONE)
        assertThat(text(view, R.id.widget_server_age).text.toString()).contains("stale")

        bind(row(now - 60_000L, hide = false)).reapply(context, view)

        assertThat(text(view, R.id.widget_server_name).text.toString()).isEqualTo("prod-db")
        assertThat(text(view, R.id.widget_server_health).visibility).isEqualTo(View.VISIBLE)
        assertThat(text(view, R.id.widget_server_metrics).visibility).isEqualTo(View.VISIBLE)
        assertThat(text(view, R.id.widget_server_health).text.toString()).contains("93")
        assertThat(text(view, R.id.widget_server_health).currentTextColor).isEqualTo(0xFF22D3EE.toInt())
        assertThat(text(view, R.id.widget_server_metrics).currentTextColor).isEqualTo(0xFFD1D5DB.toInt())
        assertThat(text(view, R.id.widget_server_age).text.toString()).doesNotContain("stale")
        val dot = view.findViewById<ImageView>(R.id.widget_status)
        assertThat(dot.colorFilter).isNotEqualTo(
            android.graphics.PorterDuffColorFilter(0xFF9CA3AF.toInt(), PorterDuff.Mode.SRC_ATOP),
        )
    }

    @Test
    fun aMaskedRowShowsNoHostNameHealthOrMetricText() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val view = bind(row(now - 60_000L, hide = true)).apply(context, FrameLayout(context))

        val shown = listOf(R.id.widget_server_name, R.id.widget_server_age)
            .joinToString(" ") { text(view, it).text.toString() }
        assertThat(shown).doesNotContain("prod-db")
        assertThat(text(view, R.id.widget_server_metrics).visibility).isEqualTo(View.GONE)
        assertThat(text(view, R.id.widget_server_health).visibility).isEqualTo(View.GONE)
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").orEmpty().contains("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").orEmpty().let { it == "aarch64" || it == "arm64" }
}

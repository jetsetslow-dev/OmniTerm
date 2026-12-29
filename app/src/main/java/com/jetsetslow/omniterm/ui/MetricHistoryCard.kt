package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.ServerEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * A host's stored CPU, RAM and temperature history, an hour a point, over a range picked from
 * 1, 7 and 30 days (no longer than History keeps). It reloads while open as samples arrive, at most
 * once every [refreshThrottleMs]; it loaded once, so a screen left open went stale. Every series is
 * drawn in the host's [accent]: amber and red would read as a warning. It needs no connection, so an
 * offline host's history opens from its Servers card ([MetricHistoryDialog]) as well as in Monitor.
 */
@Composable
fun MetricHistoryCard(
    viewModel: AppViewModel,
    srv: ServerEntity,
    accent: Color,
    modifier: Modifier = Modifier,
    refreshThrottleMs: Long = 60_000,
) {
    val retention = viewModel.metricsRetentionDays
    val ranges = remember(retention) { historyRanges(retention) }
    var picked by rememberSaveable(srv.id) { mutableIntStateOf(defaultHistoryDays(retention)) }
    var pruningOpen by rememberSaveable(srv.id) { mutableStateOf(false) }
    // A range Settings no longer keeps falls back to the default.
    val days = if (ranges.any { it.days == picked && it.enabled }) picked else defaultHistoryDays(retention)
    // The last range's charts stay, faded, until the picked one has loaded.
    var loaded by remember(srv.id) { mutableStateOf<MetricHistoryWindow?>(null) }
    // The card never gets shorter while it is open: it is Monitor's last, so the page would jump up
    // when a range with fewer charts, or none, replaced a longer one.
    var tallest by remember(srv.id) { mutableIntStateOf(0) }
    // Reload only while resumed. Gating the whole effect (not just the throttle delay) still
    // reloads promptly on return — the loop loads before it waits — and the revision wait below
    // still reloads as soon as a new sample lands while resumed. A revision that lands while
    // stopped is picked up by that same load on resume.
    var resumed by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    SafeLaunchedEffect(srv.id, days, resumed) {
        if (!resumed) return@SafeLaunchedEffect
        while (true) {
            val revision = viewModel.metricHistoryRevision(srv.id)
            loaded = viewModel.loadMetricHistory(srv.id, days)
            snapshotFlow { viewModel.metricHistoryRevision(srv.id) }.first { it != revision }
            delay(refreshThrottleMs)
        }
    }

    OmniCard(modifier = modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.history_title_days, days),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ranges.forEach { range ->
                FilterChip(
                    selected = range.days == days,
                    enabled = range.enabled,
                    onClick = { picked = range.days },
                    label = { Text(stringResource(R.string.history_range_days, range.days), fontSize = 11.sp) },
                    modifier = Modifier.testTag("history.range.${range.days}"),
                )
            }
        }
        if (ranges.any { !it.enabled }) {
            Text(
                pluralStringResource(R.plurals.history_range_limited, retention, retention),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        // Above the charts, not below them: below, loading the history (some 220px of charts)
        // shoved this button down under a tap aimed at it.
        TextButton(onClick = { pruningOpen = true }, modifier = Modifier.testTag("history.retention")) {
            Text(pluralStringResource(R.plurals.history_keeping_days, retention, retention))
        }
        val window = loaded
        Column(
            Modifier
                .heightIn(min = with(LocalDensity.current) { tallest.toDp() })
                .onSizeChanged { tallest = maxOf(tallest, it.height) }
                .alpha(if (window != null && window.end - window.start != days * DAY_MS) 0.5f else 1f),
        ) {
            when {
                window == null -> Text(stringResource(R.string.history_loading), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                window.rows.isEmpty() -> Text(
                    stringResource(R.string.history_none),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("history.none"),
                )
                else -> HistoryCharts(window, accent, viewModel.measurementSystem)
            }
        }
        if (pruningOpen) {
            var draftRetention by rememberSaveable(srv.id) { mutableIntStateOf(retention) }
            // Not the ViewModel's controller: after a rotation its queued answer would act on the
            // popup that is gone. This one is dropped with it: the draft stays and nothing is saved.
            val confirm = rememberConfirm()
            ConfirmHost(confirm)
            val discardSubject = stringResource(R.string.discard_subject_retention)
            val close = {
                if (draftRetention != retention) {
                    confirm.askDiscardUnsavedEdits(discardSubject) { pruningOpen = false }
                } else {
                    pruningOpen = false
                }
            }
            ToolPopup(
                title = stringResource(R.string.metrics_data_pruning),
                tag = "history.pruningPopup",
                onDismiss = close,
            ) {
                MetricsPruningCard(draftRetention, { draftRetention = it })
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = {
                            confirm.askHistoryLimitShrink(
                                retention,
                                draftRetention,
                                viewModel.alertHistoryLimit,
                                viewModel.alertHistoryLimit,
                            ) { viewModel.saveRetentionSetting(draftRetention) }
                        },
                        enabled = draftRetention != retention,
                        modifier = Modifier.testTag("history.pruningSave"),
                    ) { Text(stringResource(R.string.save)) }
                }
            }
        }
    }
}

@Composable
private fun HistoryCharts(window: MetricHistoryWindow, accent: Color, measurementSystem: MeasurementSystem) {
    val series = remember(window) { buildHourlyMetricSeries(window.rows) }
    val range = window.start to window.end
    @Composable
    fun hours(n: Int) = pluralStringResource(R.plurals.history_hours, n, n)
    MetricLineChart(
        points = series.cpu.map { it.value },
        timestamps = series.cpu.map { it.timestamp },
        color = accent,
        label = stringResource(R.string.cpu_hourly_avg),
        unit = "%",
        window = range,
        countText = hours(series.cpu.size),
    )
    Spacer(Modifier.height(12.dp))
    MetricLineChart(
        points = series.ram.map { it.value },
        timestamps = series.ram.map { it.timestamp },
        color = accent,
        label = stringResource(R.string.ram_hourly_avg),
        unit = "%",
        window = range,
        countText = hours(series.ram.size),
    )
    if (series.temperature.isNotEmpty()) {
        val displayed = series.temperature.map { celsiusToDisplay(it.value, measurementSystem) }
        Spacer(Modifier.height(12.dp))
        MetricLineChart(
            points = displayed,
            timestamps = series.temperature.map { it.timestamp },
            color = accent,
            label = stringResource(R.string.temperature_hourly_avg),
            unit = temperatureUnit(measurementSystem),
            maxY = maxOf(celsiusToDisplay(100f, measurementSystem), displayed.max()),
            window = range,
            countText = hours(series.temperature.size),
        )
    }
    Spacer(Modifier.height(4.dp))
    Text(
        stringResource(
            R.string.history_footer,
            hours(series.cpu.size),
            pluralStringResource(R.plurals.history_samples, window.sampleCount, window.sampleCount),
        ),
        fontSize = 10.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("history.footer"),
    )
}

/** [srv]'s history from its Servers card, offline or not. */
@Composable
fun MetricHistoryDialog(viewModel: AppViewModel, srv: ServerEntity, accent: Color, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.host_history_title, srv.name)) },
        text = {
            Column(Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                MetricHistoryCard(viewModel, srv, accent)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

package com.jetsetslow.omniterm.ui

import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * The Hosts control row: Filter and Sort as labelled chips (the state shown on them), multi-select,
 * and Add at the right end. The card size has its own button where that fits on the same line, and is always
 * in the Sort menu. It uses the whole width and wraps at large font sizes; nothing in it is ellipsized.
 */
@Composable
internal fun HostsToolbar(viewModel: AppViewModel, addEnabled: Boolean, onFilter: () -> Unit, onAdd: () -> Unit) {
    HostsToolbarRow(
        filters = viewModel.activeServerFilterCount,
        sortFields = hostSortFields(viewModel),
        sorted = viewModel.hostSort != HostSort.Name || viewModel.hostSortDirection != SortDirection.Natural,
        sortName = stringResource(viewModel.hostSort.label),
        multiSelect = viewModel.isMultiSelectMode,
        addEnabled = addEnabled,
        onFilter = onFilter,
        onAdd = onAdd,
        onMultiSelect = {
            viewModel.isMultiSelectMode = !viewModel.isMultiSelectMode
            viewModel.selectedServerIdsForBulk.clear()
        },
        sortMenuExtra = { close -> HostDensityMenuItems(viewModel, close) },
        density = viewModel.hostDensity,
        onDensity = viewModel::updateHostDensity,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <F> HostsToolbarRow(
    filters: Int,
    sortFields: SortFields<F>,
    sorted: Boolean,
    sortName: String,
    multiSelect: Boolean,
    addEnabled: Boolean,
    onFilter: () -> Unit,
    onAdd: () -> Unit,
    onMultiSelect: () -> Unit,
    sortMenuExtra: (@Composable (close: () -> Unit) -> Unit)? = null,
    density: HostListDensity = HostListDensity.Comfortable,
    onDensity: ((HostListDensity) -> Unit)? = null,
) {
    val filterLabel = if (filters > 0) stringResource(R.string.hosts_filter_active, filters) else stringResource(R.string.hosts_filter_label)
    val current = sortFields.fields.firstOrNull { sortFields.arrowUp(it) != null }
    val arrow = when (current?.let { sortFields.arrowUp(it) }) { true -> " \u2191"; false -> " \u2193"; null -> "" }
    val sortLabel = stringResource(R.string.hosts_sort_label, sortName) + arrow
    val measurer = rememberTextMeasurer()
    val chipText = MaterialTheme.typography.labelLarge
    BoxWithConstraints {
        val words = with(LocalDensity.current) {
            listOf(filterLabel, sortLabel).sumOf { measurer.measure(it, chipText, maxLines = 1).size.width }.toDp()
        }
        // Two chips (the first with its own extra gap), three icon buttons and the gaps between the five;
        // padding is 12 dp each side.
        val roomForDensity = words + CHIP_CHROME * 2 + 48.dp * 3 + ICON_GAP * 5 + 24.dp <= maxWidth
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(ICON_GAP),
            verticalArrangement = Arrangement.spacedBy(0.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = filters > 0,
                onClick = onFilter,
                label = { Text(filterLabel, maxLines = Int.MAX_VALUE) },
                leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.padding(end = ICON_GAP).testTag("servers.filter"),
            )
            SortMenu(
                fields = sortFields,
                contentDescription = stringResource(R.string.sort_hosts),
                changed = sorted,
                extra = sortMenuExtra,
                button = { onClick, _ ->
                    AssistChip(
                        onClick = onClick,
                        label = { Text(sortLabel, maxLines = Int.MAX_VALUE) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(R.string.sort_hosts), modifier = Modifier.size(18.dp)) },
                        modifier = Modifier.testTag("servers.sort"),
                    )
                },
            )
            if (onDensity != null && roomForDensity) {
                val compact = density == HostListDensity.Compact
                val other = if (compact) HostListDensity.Comfortable else HostListDensity.Compact
                IconButton(onClick = { onDensity(other) }, modifier = Modifier.testTag("servers.density")) {
                    Icon(
                        if (compact) Icons.Filled.ViewAgenda else Icons.Filled.ViewStream,
                        contentDescription = stringResource(R.string.host_density_toggle, stringResource(other.label)),
                        tint = if (compact) MaterialTheme.colorScheme.primary else OmniTheme.status.muted,
                    )
                }
            }
            IconButton(onClick = onMultiSelect, modifier = Modifier.testTag("servers.multi_select")) {
                Icon(
                    if (multiSelect) Icons.Filled.Checklist else Icons.Outlined.Checklist,
                    contentDescription = stringResource(R.string.multi_select),
                    tint = if (multiSelect) MaterialTheme.colorScheme.primary else OmniTheme.status.muted,
                )
            }
            // Add-server is the last control of the row, so it wraps with the rest instead of floating.
            FilledIconButton(onClick = onAdd, enabled = addEnabled) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_server))
            }
        }
    }
}

/** What a chip adds around its words: the 18 dp icon, the gap after it and the padding. */
private val CHIP_CHROME = 50.dp

/** The icon buttons bring their own space around the icon, so little is needed between them. */
private val ICON_GAP = 4.dp

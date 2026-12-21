package com.jetsetslow.omniterm.ui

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
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewStream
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
 * The Hosts control row: Filter and Sort as labelled chips (the state shown on them), the card
 * density toggle, multi-select, and Add at the right end. It uses the whole width and wraps at
 * large font sizes; nothing in it is ellipsized.
 */
@Composable
internal fun HostsToolbar(viewModel: AppViewModel, addEnabled: Boolean, onFilter: () -> Unit, onAdd: () -> Unit) {
    HostsToolbarRow(
        filters = viewModel.activeServerFilterCount,
        sortFields = hostSortFields(viewModel),
        sorted = viewModel.hostSort != HostSort.Name || viewModel.hostSortDirection != SortDirection.Natural,
        sortName = stringResource(viewModel.hostSort.label),
        density = viewModel.hostDensity,
        multiSelect = viewModel.isMultiSelectMode,
        addEnabled = addEnabled,
        onFilter = onFilter,
        onAdd = onAdd,
        onDensity = viewModel::updateHostDensity,
        onMultiSelect = {
            viewModel.isMultiSelectMode = !viewModel.isMultiSelectMode
            viewModel.selectedServerIdsForBulk.clear()
        },
        sortMenuExtra = { close -> HostDensityMenuItems(viewModel, close) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <F> HostsToolbarRow(
    filters: Int,
    sortFields: SortFields<F>,
    sorted: Boolean,
    sortName: String,
    density: HostListDensity,
    multiSelect: Boolean,
    addEnabled: Boolean,
    onFilter: () -> Unit,
    onAdd: () -> Unit,
    onDensity: (HostListDensity) -> Unit,
    onMultiSelect: () -> Unit,
    sortMenuExtra: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = filters > 0,
                onClick = onFilter,
                label = { Text(if (filters > 0) stringResource(R.string.hosts_filter_active, filters) else stringResource(R.string.hosts_filter_label), maxLines = Int.MAX_VALUE) },
                leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("servers.filter"),
            )
            val current = sortFields.fields.firstOrNull { sortFields.arrowUp(it) != null }
            val arrow = when (current?.let { sortFields.arrowUp(it) }) { true -> " \u2191"; false -> " \u2193"; null -> "" }
            val sortLabel = stringResource(R.string.hosts_sort_label, sortName) + arrow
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
            val compact = density == HostListDensity.Compact
            IconButton(
                onClick = { onDensity(if (compact) HostListDensity.Comfortable else HostListDensity.Compact) },
                modifier = Modifier.testTag("servers.density"),
            ) {
                Icon(
                    if (compact) Icons.Filled.ViewAgenda else Icons.Filled.ViewStream,
                    contentDescription = stringResource(R.string.host_density_toggle, stringResource((if (compact) HostListDensity.Comfortable else HostListDensity.Compact).label)),
                    tint = if (compact) MaterialTheme.colorScheme.primary else OmniTheme.status.muted,
                )
            }
            IconButton(onClick = onMultiSelect) {
                Icon(
                    if (multiSelect) Icons.Filled.Checklist else Icons.Outlined.Checklist,
                    contentDescription = stringResource(R.string.multi_select),
                    tint = if (multiSelect) MaterialTheme.colorScheme.primary else OmniTheme.status.muted,
                )
            }
        }
        // Add-server lives in the row so it never overlaps cards in a long host list.
        FilledIconButton(onClick = onAdd, enabled = addEnabled) {
            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add_server))
        }
    }
}

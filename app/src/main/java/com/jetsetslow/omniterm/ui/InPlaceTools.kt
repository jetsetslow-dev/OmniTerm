package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity

/**
 * A tool shown over the screen that needs it, so its work happens where the user is (owner,
 * 2026-12-08: "it can reuse code but it should not jump screens … it should happen in a popup or
 * same screen"): [title], a Close button, and [content], which scrolls on its own.
 */
@Composable
internal fun ToolPopup(title: String, tag: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 24.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 720.dp).testTag(tag),
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("$tag.close")) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close))
                    }
                }
                Box(Modifier.fillMaxWidth()) { Column { content() } }
            }
        }
    }
}

/** What Host Scan's "Add as …" makes of a device it found, opened where the scan is. Nothing is saved until the user saves it. */
internal sealed interface ScanAdd {
    data class Host(val prefill: AppViewModel.NewServerPrefill) : ScanAdd
    data class Snmp(val draft: SnmpDeviceEntity) : ScanAdd
    data class Proxmox(val draft: ProxmoxServerEntity) : ScanAdd
}

/** [add]'s own form, the one its feature's screen uses, over the scan. */
@Composable
internal fun ScanAddForm(viewModel: AppViewModel, add: ScanAdd, onDone: () -> Unit) {
    when (add) {
        is ScanAdd.Host -> AddServerSheet(viewModel = viewModel, serverToEdit = null, prefillAddress = add.prefill, onDismiss = onDone)
        is ScanAdd.Snmp -> SnmpDeviceDialog(viewModel, remember(add) { SnmpDeviceDraft(add.draft) }, onDone)
        is ScanAdd.Proxmox -> ProxmoxServerDialog(viewModel, remember(add) { ProxmoxServerDraft(add.draft) }, onDone)
    }
}

/**
 * A host's port forwards ([TunnelsTab]), in a popup over the screen they were asked from: the
 * same list as Tools → Network tools → Port forwards, filtered to that host.
 */
@Composable
internal fun PortForwardsPopup(viewModel: AppViewModel) {
    val serverId = viewModel.portForwardsPopupServerId ?: return
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val host = servers.firstOrNull { it.id == serverId } ?: return
    ToolPopup(stringResource(R.string.port_forwards_on_host, HostDisplay.name(host)), "portForwards.popup", onDismiss = { viewModel.portForwardsPopupServerId = null }) {
        Box(Modifier.fillMaxWidth().fillMaxHeight()) { TunnelsTab(viewModel, hostFilter = serverId) }
    }
}

/**
 * An alert's runbook ([AppViewModel.openRunbook]): Fleet's own Broadcast, its Run confirmation,
 * values, checks and output, in a popup over the screen it was asked from, with the alert's host as
 * the only host. That host is reached even when it is left out of Fleet: the runbook is its own.
 */
@Composable
internal fun RunbookPopup(viewModel: AppViewModel) {
    val id = viewModel.runbookHostId ?: return
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val host = servers.firstOrNull { it.id == id } ?: return
    ToolPopup(stringResource(R.string.alert_runbook_title, host.name), "alert.runbookPopup", onDismiss = viewModel::closeRunbook) {
        Box(Modifier.fillMaxWidth().fillMaxHeight()) {
            FleetBroadcastView(
                viewModel,
                listOf(host).filter(viewModel::isFleetPickable),
                allHosts = listOf(host),
                // The manual Run button must carry the runbook source too (U4-11), not only
                // the automatic confirm: a host left out of Fleet is filtered from a Fleet run.
                runSource = FleetRunHistory.SOURCE_RUNBOOK,
            )
        }
    }
}

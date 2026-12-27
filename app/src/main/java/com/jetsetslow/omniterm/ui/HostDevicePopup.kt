package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.DeviceHostLinks
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity

/** A host's SNMP devices or Proxmox servers, opened from its menu ([HostDevicePopup]). */
data class HostDevices(val hostId: Int, val kind: Kind) {
    enum class Kind { SNMP, PROXMOX }
}

/**
 * The SNMP devices or Proxmox servers linked to the host picked in its menu
 * ([AppViewModel.hostDevices]), on the cards their own screens use, over the screen it was asked
 * from. With none, their Add form, already linked to that host.
 */
@Composable
internal fun HostDevicePopup(viewModel: AppViewModel) {
    val shown = viewModel.hostDevices ?: return
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val host = servers.firstOrNull { it.id == shown.hostId }
    val close = { viewModel.hostDevices = null }
    if (host == null || viewModel.currentScreen != Screen.Servers) {
        // Its host is gone, or the app moved on (a tapped notification): the tool's own screen shows the same editor.
        SafeLaunchedEffect(Unit) { close() }
        return
    }
    when (shown.kind) {
        HostDevices.Kind.SNMP -> {
            val devices by viewModel.snmpDevices.collectAsStateWithLifecycle()
            val linked = devices.filter { it.hostId == host.id }
            ToolPopup(stringResource(R.string.host_device_title_snmp, HostDisplay.name(host)), "host.snmpPopup", close) {
                HostDeviceColumn(linked.isEmpty(), stringResource(R.string.host_device_none_snmp, HostDisplay.name(host)), stringResource(R.string.host_scan_add_snmp), "host.snmp.add", {
                    viewModel.openSnmpDeviceEditor(DeviceHostLinks.shown(SnmpDeviceEntity(name = host.name, host = "", hostId = host.id), servers))
                }) { SnmpDeviceCards(viewModel, linked) }
            }
        }
        HostDevices.Kind.PROXMOX -> {
            val saved by viewModel.proxmoxServers.collectAsStateWithLifecycle()
            val linked = saved.filter { it.hostId == host.id }
            ToolPopup(stringResource(R.string.host_device_title_proxmox, HostDisplay.name(host)), "host.proxmoxPopup", close) {
                HostDeviceColumn(linked.isEmpty(), stringResource(R.string.host_device_none_proxmox, HostDisplay.name(host)), stringResource(R.string.host_scan_add_proxmox), "host.proxmox.add", {
                    viewModel.openProxmoxServerEditor(DeviceHostLinks.shown(ProxmoxServerEntity(name = host.name, host = "", hostId = host.id), servers))
                }) { ProxmoxServerCards(viewModel, linked) }
            }
        }
    }
}

/** [cards], which also show the editor; when there are none ([empty]), [none] and the [add] button. */
@Composable
private fun HostDeviceColumn(empty: Boolean, none: String, add: String, addTag: String, onAdd: () -> Unit, cards: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScrollWithIndicators(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (empty) {
            Text(none, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OmniActionButton(add, onAdd, small = true, modifier = Modifier.testTag(addTag))
        }
        cards()
    }
}

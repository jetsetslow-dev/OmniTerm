package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/*
 * Form pieces shared by the dialogs for things that are not hosts but are reached from the phone:
 * SNMP devices and Proxmox servers.
 */

/**
 * The add or edit dialog: [title], the scrolling [fields], then [error] in red (tagged
 * `<tagPrefix>.error`), Save (`<tagPrefix>.save`, off while [saving]) and Cancel.
 */
@Composable
internal fun DeviceFormDialog(
    title: String,
    tagPrefix: String,
    error: String?,
    saving: Boolean,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    fields: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                fields()
                error?.let { Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.testTag("$tagPrefix.error")) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = onSave, modifier = Modifier.testTag("$tagPrefix.save")) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * A device form's Test, tagged `<tagPrefix>.test`, and what it found under it
 * (`<tagPrefix>.test.result`): [onTest] probes the draft as typed and returns null when it
 * answered, or why it failed, and never saves the draft. Save never depends on it.
 */
@Composable
internal fun DeviceFormTest(tagPrefix: String, onTest: suspend () -> String?) {
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val connected = stringResource(R.string.connected)
    val scope = rememberCoroutineScope()
    OutlinedButton(
        onClick = {
            running = true
            result = null
            scope.launch {
                result = try {
                    onTest()?.let { false to it } ?: (true to connected)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false to (e.message ?: e.javaClass.simpleName)
                }
                running = false
            }
        },
        enabled = !running,
        modifier = Modifier.testTag("$tagPrefix.test"),
    ) {
        Text(stringResource(if (running) R.string.editor_testing else R.string.editor_test))
    }
    result?.let { (passed, text) ->
        Text(
            text,
            fontSize = 12.sp,
            color = if (passed) OmniTheme.status.ok else OmniTheme.status.error,
            modifier = Modifier.testTag("$tagPrefix.test.result"),
        )
    }
}

/**
 * Name, address and port, tagged `<tagPrefix>.field.name`, `.host` and `.port`. The address is
 * trimmed as it is typed and the port keeps up to five digits.
 *
 * When [savedServers] is non-empty, a saved-host picker (`<tagPrefix>.field.savedHost`) fills the
 * name and address only — never the port (device ports such as SNMP 161 / Proxmox 8006 differ
 * from a saved host's SSH port) and never any username or secret.
 */
@Composable
internal fun NameAddressPortFields(
    name: String,
    onName: (String) -> Unit,
    host: String,
    onHost: (String) -> Unit,
    port: String,
    onPort: (String) -> Unit,
    addressLabel: String,
    portLabel: String,
    tagPrefix: String,
    profiles: List<CredentialProfileEntity>,
    savedServers: List<ServerEntity> = emptyList(),
) {
    var pickedSavedHostId by remember { mutableStateOf<Int?>(null) }
    if (savedServers.isNotEmpty()) {
        HostPickerField(
            label = stringResource(R.string.use_a_saved_host),
            servers = savedServers,
            profiles = profiles,
            selectedIds = pickedSavedHostId?.let { setOf(it) } ?: emptySet(),
            singleSelect = true,
            onToggle = { id ->
                savedServers.find { it.id == id }?.let { srv ->
                    pickedSavedHostId = id
                    onName(srv.name)
                    onHost(srv.host)
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.savedHost"),
        )
    }
    OutlinedTextField(name, { pickedSavedHostId = null; onName(it) }, label = { Text(stringResource(R.string.snmp_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.name"))
    OutlinedTextField(host, { pickedSavedHostId = null; onHost(it.trim()) }, label = { Text(addressLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.host"))
    OutlinedTextField(
        port, { onPort(it.filter(Char::isDigit).take(5)) }, label = { Text(portLabel) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.field.port"),
    )
}

/**
 * "Reach it through": Direct or one of the saved VPN tunnels. Shown only when there are tunnels;
 * [note] explains what a tunnel means for this kind of thing, under the chips while one is picked.
 * With [tunnelsEnabled] false the tunnel chips are shown greyed out: a saved tunnel stays shown
 * and is kept until Direct is picked. Direct is always available.
 */
@Composable
internal fun TunnelChoice(
    viewModel: AppViewModel,
    tunnelId: Int?,
    onChange: (Int?) -> Unit,
    note: String,
    tagPrefix: String,
    excludeSshOnly: Boolean = false,
    tunnelsEnabled: Boolean = true,
) {
    val tunnels by viewModel.tunnels.collectAsStateWithLifecycle()
    if (tunnels.isEmpty()) return
    // SSH-only tunnels (Cloudflare Access) can carry SSH but nothing else, so a non-SSH
    // consumer must not offer them; a previously saved selection is shown disabled with the
    // note instead of vanishing silently.
    val visible = if (excludeSshOnly) tunnels.filter { it.kind != TunnelKinds.CLOUDFLARE_ACCESS } else tunnels
    val selectedExcluded = if (excludeSshOnly) tunnels.firstOrNull { it.id == tunnelId && it.kind == TunnelKinds.CLOUDFLARE_ACCESS } else null
    if (visible.isEmpty() && selectedExcluded == null) return
    Text(stringResource(R.string.snmp_tunnel), fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(tunnelId == null, { onChange(null) }, label = { Text(stringResource(R.string.snmp_direct)) }, modifier = Modifier.testTag("$tagPrefix.tunnel.none"))
        visible.forEach { t ->
            FilterChip(tunnelId == t.id, { onChange(t.id) }, label = { Text(t.name) }, enabled = tunnelsEnabled, modifier = Modifier.testTag("$tagPrefix.tunnel.${t.id}"))
        }
        if (selectedExcluded != null) {
            FilterChip(
                selected = true,
                onClick = {},
                enabled = false,
                label = { Text(selectedExcluded.name) },
                modifier = Modifier.testTag("$tagPrefix.tunnel.${selectedExcluded.id}"),
            )
        }
    }
    if (tunnelId != null) Text(note, fontSize = 11.sp, color = OmniTheme.status.warn)
}

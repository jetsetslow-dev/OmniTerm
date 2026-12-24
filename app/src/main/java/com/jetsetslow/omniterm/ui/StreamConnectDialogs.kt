package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.serial.SerialParity
import com.jetsetslow.omniterm.data.serial.SerialSettings
import com.jetsetslow.omniterm.data.serial.SerialStopBits
import com.jetsetslow.omniterm.data.serial.UsbSerialAdapter
import com.jetsetslow.omniterm.data.telnet.TelnetSession
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts

/**
 * Telnet from the Terminal: the saved connections, tap one to open it, edit or remove it, and a
 * form for another, optionally saved. Telnet sends everything, passwords included, unencrypted,
 * and says so.
 */
@Composable
fun TelnetConnectDialog(viewModel: AppViewModel) {
    val saved by viewModel.telnetHosts.collectAsStateWithLifecycle()
    var editingId by rememberSaveable { mutableStateOf<Int?>(null) }
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf(TelnetSession.DEFAULT_PORT.toString()) }
    var name by rememberSaveable { mutableStateOf("") }
    var save by rememberSaveable { mutableStateOf(true) }
    var tunnelId by rememberSaveable { mutableStateOf<Int?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val confirm = rememberConfirm()
    val portIssue = portError(port)
    fun dismiss() {
        viewModel.telnetSheetOpen = false
    }

    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(R.string.telnet)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.telnet_is_not_encrypted), fontSize = 12.sp, color = OmniTheme.status.warn)
                if (saved.isNotEmpty()) {
                    saved.forEach { entry ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.connectTelnet(entry.name, entry.host, entry.port, save = false, openedThrough = entry.tunnelId) { errorText = it }
                                }
                                .testTag("telnet.saved.${entry.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                                Text(entry.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                                val address = if (entry.port == TelnetSession.DEFAULT_PORT) entry.host else "${entry.host}:${entry.port}"
                                Text(HostDisplay.sensitive(address), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { editingId = entry.id }, modifier = Modifier.testTag("telnet.edit.${entry.id}")) {
                                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit_saved_telnet, entry.name))
                            }
                            IconButton(
                                onClick = {
                                    confirm.ask(
                                        confirm.str(R.string.delete_2, entry.name),
                                        confirm.str(R.string.telnet_delete_saved_text),
                                        confirmLabel = confirm.str(R.string.delete),
                                    ) { viewModel.deleteTelnetHost(entry) }
                                },
                                modifier = Modifier.testTag("telnet.saved.${entry.id}.delete"),
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove_saved_telnet, entry.name))
                            }
                        }
                    }
                    HorizontalDivider()
                }
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it; errorText = null },
                    label = { Text(stringResource(R.string.hostname_or_ip)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().testTag("telnet.host"),
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5); errorText = null },
                    label = { Text(stringResource(R.string.port)) },
                    singleLine = true,
                    isError = portIssue != null,
                    supportingText = portIssue?.let { { Text(it.resolve()) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("telnet.port"),
                )
                TunnelChoice(viewModel, tunnelId, { tunnelId = it }, stringResource(R.string.tunnel_only_note), "telnet.new", use = TunnelUse.OTHER)
                Row(
                    Modifier.fillMaxWidth().toggleable(value = save, role = Role.Checkbox, onValueChange = { save = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = save, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                    Text(stringResource(R.string.save_this_connection), Modifier.padding(start = 8.dp))
                }
                if (save) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.name_optional)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("telnet.name"),
                    )
                }
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = host.isNotBlank() && portIssue == null && !viewModel.isTerminalConnecting,
                onClick = { viewModel.connectTelnet(name, host, port.toInt(), save, picked = tunnelId) { errorText = it } },
                modifier = Modifier.testTag("telnet.connect"),
            ) { Text(stringResource(R.string.connect)) }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
    ConfirmHost(confirm)
    // After the sheet, so they open over it.
    saved.firstOrNull { it.id == editingId }?.let { entry ->
        TelnetHostEditDialog(viewModel, entry) { editingId = null }
    }
}

/** Edits a saved Telnet connection: its name, address, port and the VPN tunnel it goes through. */
@Composable
internal fun TelnetHostEditDialog(viewModel: AppViewModel, start: TelnetHostEntity, onDone: () -> Unit) {
    var name by rememberSaveable(start.id) { mutableStateOf(start.name) }
    var host by rememberSaveable(start.id) { mutableStateOf(start.host) }
    var port by rememberSaveable(start.id) { mutableStateOf(start.port.toString()) }
    val context = LocalContext.current
    var tunnelId by rememberSaveable(start.id) { mutableStateOf(start.tunnelId) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun save() {
        portError(port)?.let { error = it.resolve(context); return }
        saving = true
        viewModel.updateTelnetHost(start, name, host, port.trim().toInt(), tunnelId) { why ->
            saving = false
            if (why == null) onDone() else error = why
        }
    }
    fun hasChanges() = name != start.name || host != start.host || port != start.port.toString() || tunnelId != start.tunnelId
    DeviceFormDialog(stringResource(R.string.telnet_edit_title), "telnet.edit", error, saving, ::hasChanges, ::save, onDone) {
        NameAddressPortFields(
            name, { name = it; error = null }, host, { host = it; error = null }, port, { port = it; error = null },
            stringResource(R.string.hostname_or_ip), stringResource(R.string.port), "telnet.edit", profiles = emptyList(),
        )
        TunnelChoice(viewModel, tunnelId, { tunnelId = it }, stringResource(R.string.tunnel_only_note), "telnet.edit", use = TunnelUse.OTHER)
    }
}

/**
 * USB serial from the Terminal: the adapters plugged in now, and the line settings, which start
 * from the ones used last. Android asks the user to allow the adapter the first time.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SerialConnectDialog(viewModel: AppViewModel) {
    var adapters by remember { mutableStateOf(viewModel.usbSerialAdapters()) }
    var chosen by remember { mutableStateOf(adapters.firstOrNull()?.device?.deviceName) }
    val last = viewModel.lastSerialSettings
    var baud by rememberSaveable { mutableStateOf(last.baudRate.toString()) }
    var dataBits by rememberSaveable { mutableStateOf(last.dataBits) }
    var parity by rememberSaveable { mutableStateOf(last.parity) }
    var stopBits by rememberSaveable { mutableStateOf(last.stopBits) }
    var baudMenu by remember { mutableStateOf(false) }
    var lineSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val baudRate = baud.toIntOrNull()?.takeIf { it in 50..12_000_000 }
    val adapter = adapters.find { it.device.deviceName == chosen }
    fun dismiss() {
        viewModel.serialSheetOpen = false
    }
    fun refresh() {
        adapters = viewModel.usbSerialAdapters()
        if (adapters.none { it.device.deviceName == chosen }) chosen = adapters.firstOrNull()?.device?.deviceName
        errorText = null
    }

    AlertDialog(
        onDismissRequest = ::dismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.usb_serial), Modifier.weight(1f))
                IconButton(onClick = ::refresh, modifier = Modifier.testTag("serial.refresh")) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
                }
            }
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (adapters.isEmpty()) {
                    Text(
                        stringResource(R.string.no_usb_serial_adapter),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("serial.none"),
                    )
                }
                adapters.forEach { item: UsbSerialAdapter ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = item.device.deviceName == chosen, role = Role.RadioButton) { chosen = item.device.deviceName },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = item.device.deviceName == chosen, onClick = null, modifier = Modifier.clearAndSetSemantics {})
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(item.label, fontWeight = FontWeight.Bold)
                            Text(item.chip.label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = baud,
                    onValueChange = { baud = it.filter(Char::isDigit).take(8) },
                    label = { Text(stringResource(R.string.baud_rate)) },
                    singleLine = true,
                    isError = baudRate == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    trailingIcon = {
                        Box {
                            IconButton(onClick = { baudMenu = true }, modifier = Modifier.testTag("serial.baud.common")) {
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.common_baud_rates))
                            }
                            ActionMenu(
                                baudMenu,
                                listOf(MenuGroup(null, SerialSettings.BAUD_RATES.map { rate ->
                                    MenuAction("$rate", "serial.baud.$rate", selected = rate == baudRate) { baud = "$rate" }
                                })),
                            ) { baudMenu = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("serial.baud"),
                )
                TextButton(
                    onClick = { lineSettingsOpen = true },
                    modifier = Modifier.fillMaxWidth().testTag("serial.line"),
                ) {
                    Text(stringResource(R.string.line_settings), Modifier.weight(1f))
                    Text("$dataBits-${parity.name.first()}-${stopBits.label}", fontFamily = OmniFonts.mono)
                }
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = adapter != null && baudRate != null && !viewModel.isTerminalConnecting,
                onClick = {
                    val settings = SerialSettings(baudRate ?: return@TextButton, dataBits, parity, stopBits)
                    viewModel.connectSerial(adapter ?: return@TextButton, settings) { errorText = it }
                },
                modifier = Modifier.testTag("serial.connect"),
            ) { Text(stringResource(R.string.connect)) }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (lineSettingsOpen) {
        AlertDialog(
            onDismissRequest = { lineSettingsOpen = false },
            title = { Text(stringResource(R.string.line_settings)) },
            text = {
                OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.data_bits), fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (5..8).forEach { bits ->
                            FilterChip(selected = dataBits == bits, onClick = { dataBits = bits }, label = { Text("$bits") })
                        }
                    }
                    Text(stringResource(R.string.parity), fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SerialParity.entries.forEach { option ->
                            FilterChip(selected = parity == option, onClick = { parity = option }, label = { Text(option.name) })
                        }
                    }
                    Text(stringResource(R.string.stop_bits), fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SerialStopBits.entries.forEach { option ->
                            FilterChip(selected = stopBits == option, onClick = { stopBits = option }, label = { Text(option.label) })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { lineSettingsOpen = false }, modifier = Modifier.testTag("serial.line.done")) {
                    Text(stringResource(R.string.done))
                }
            },
        )
    }
}

package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.FlowRow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AlertSubjects
import com.jetsetslow.omniterm.data.DeviceHostLinks
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.SnmpDevices
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import kotlinx.coroutines.delay

/** How often the SNMP screen polls its devices while it is open. */
private const val SNMP_SCREEN_POLL_MS = 30_000L

/**
 * Whether tunnels can carry SNMP yet: they carry no UDP, so the tunnel chips are greyed out (a
 * saved tunnel is kept and shown until Direct is picked) until the Go core carries UDP. Flip this
 * one line when it does.
 */
private const val TUNNELS_CARRY_UDP = false

/**
 * Tools → SNMP devices: saved devices, each polled from the phone while this screen is open, every
 * 30 seconds, for its name, uptime, CPU, memory, disks, interfaces with their traffic, errors and
 * discards, and a UPS's power source and battery. A screen of its own rather than part of Monitor,
 * which shows hosts reached over SSH, one at a time.
 */
@Composable
fun SnmpToolView(viewModel: AppViewModel) {
    ToolScaffold(viewModel, stringResource(R.string.snmp_title)) { SnmpDeviceList(viewModel) }
}

@Composable
private fun SnmpDeviceList(viewModel: AppViewModel) {
    val devices by viewModel.snmpDevices.collectAsStateWithLifecycle()
    val confirm = rememberVmConfirm(viewModel, "snmp.devices")
    // Find devices: Host Scan, over this screen (owner, 2026-12-08: no jump to Network tools).
    var finding by rememberSaveable { mutableStateOf(false) }
    if (finding) {
        ToolPopup(stringResource(R.string.snmp_find_title), "snmp.findPopup", onDismiss = { finding = false }) {
            HostScanPanel(viewModel, networkTools = false)
        }
    }
    PollSnmpDevices(viewModel, devices)
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).padding(top = 8.dp)) {
        Text(stringResource(R.string.snmp_intro), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OmniActionButton(
                label = stringResource(R.string.snmp_add),
                onClick = { viewModel.openSnmpDeviceEditor(SnmpDeviceEntity(name = "", host = "")) },
                small = true,
                modifier = Modifier.testTag("snmp.add"),
            )
            // Host Scan, here, where a scan the user starts finds the devices on this network.
            OmniActionButton(
                label = stringResource(R.string.snmp_find),
                onClick = {
                    viewModel.hostScanSnmp = true
                    finding = true
                },
                small = true,
                modifier = Modifier.testTag("snmp.find"),
            )
        }
        Spacer(Modifier.size(8.dp))
        if (devices.isEmpty()) {
            Text(stringResource(R.string.snmp_none), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 32.dp))
        }
        OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
            uniqueItems(devices, key = { it.id }) { device ->
                SnmpDeviceRow(viewModel, device, confirm)
            }
        }
    }
    SnmpDialogs(viewModel, confirm)
}

/** [devices] on their cards with their editor, polled while shown, for a popup ([HostDevicePopup]) that scrolls on its own. */
@Composable
internal fun SnmpDeviceCards(viewModel: AppViewModel, devices: List<SnmpDeviceEntity>) {
    val confirm = rememberVmConfirm(viewModel, "snmp.hostDevices")
    PollSnmpDevices(viewModel, devices)
    devices.forEach { SnmpDeviceRow(viewModel, it, confirm) }
    SnmpDialogs(viewModel, confirm)
}

/** The device editor while one is open, and [confirm]'s question. */
@Composable
private fun SnmpDialogs(viewModel: AppViewModel, confirm: ConfirmController) {
    viewModel.snmpDeviceDrafts.current?.let { draft ->
        SnmpDeviceDialog(viewModel, draft) { viewModel.closeSnmpDeviceEditor(draft) }
    }
    ConfirmHost(confirm)
}

/** Polls [devices] now and every 30 seconds while this is shown. */
@Composable
private fun PollSnmpDevices(viewModel: AppViewModel, devices: List<SnmpDeviceEntity>) {
    // Poll only while resumed: a stopped screen must not keep polling its devices every 30s.
    var resumed by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    SafeLaunchedEffect(devices.map { it.id to it.hashCode() }, resumed) {
        if (!resumed) return@SafeLaunchedEffect
        while (true) {
            devices.forEach(viewModel::pollSnmpDevice)
            delay(SNMP_SCREEN_POLL_MS)
        }
    }
}

@Composable
private fun SnmpDeviceRow(viewModel: AppViewModel, device: SnmpDeviceEntity, confirm: ConfirmController) {
    SnmpDeviceCard(
        device,
        viewModel.snmpReadings[device.id],
        polling = device.id in viewModel.snmpPolling,
        onPoll = { viewModel.pollSnmpDevice(device) },
        onEdit = { viewModel.openSnmpDeviceEditor(device) },
        onDelete = {
            confirm.ask(
                confirm.str(R.string.snmp_delete_title, device.name),
                confirm.str(R.string.snmp_delete_text),
                confirmLabel = confirm.str(R.string.delete),
            ) { viewModel.deleteSnmpDevice(device) }
        },
        alerts = { DeviceAlertsLine(viewModel, AlertSubjects.snmp(device.id), "snmp.alerts.${device.id}") },
    )
}

@Composable
private fun SnmpDeviceCard(
    device: SnmpDeviceEntity,
    reading: AppViewModel.SnmpReading?,
    polling: Boolean,
    onPoll: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    alerts: @Composable () -> Unit = {},
) {
    val outcome = reading?.outcome
    val accent = when (outcome) {
        is SnmpDevices.Outcome.Answered -> when {
            outcome.snapshot.ups?.batteryLow == true -> OmniTheme.status.error
            outcome.snapshot.ups?.onBattery == true || outcome.snapshot.interfacesDown.isNotEmpty() -> OmniTheme.status.warn
            else -> OmniTheme.status.ok
        }
        is SnmpDevices.Outcome.Failed -> OmniTheme.status.error
        null -> MaterialTheme.colorScheme.outlineVariant
    }
    OmniCard(modifier = Modifier.fillMaxWidth().testTag("snmp.device.${device.id}"), ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(device.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        "${HostDisplay.address(device)}:${device.port} · SNMP ${if (device.version == 3) "v3" else "v2c"}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono,
                    )
                }
            }
            // On their own line, so the name keeps the card's whole width.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OmniActionButton(stringResource(R.string.snmp_poll), onPoll, small = true, enabled = !polling, loading = polling, modifier = Modifier.testTag("snmp.poll.${device.id}"))
                OmniActionButton(stringResource(R.string.edit), onEdit, small = true, modifier = Modifier.testTag("snmp.edit.${device.id}"))
                OmniActionButton(stringResource(R.string.delete), onDelete, small = true, containerColor = OmniTheme.status.error, modifier = Modifier.testTag("snmp.delete.${device.id}"))
            }
            alerts()
            Spacer(Modifier.size(6.dp))
            when (outcome) {
                null -> Text(stringResource(if (polling) R.string.snmp_polling else R.string.snmp_not_polled), fontSize = 12.sp, modifier = Modifier.testTag("snmp.status.${device.id}"))
                is SnmpDevices.Outcome.Failed ->
                    Text(HostDisplay.problem(device, outcome.reason), fontSize = 12.sp, color = OmniTheme.status.error, modifier = Modifier.testTag("snmp.status.${device.id}"))
                is SnmpDevices.Outcome.Answered -> SnmpSnapshotView(device.id, outcome.snapshot, reading.rates, reading.problems)
            }
        }
    }
}

/** A UPS's state: its source, battery and time left, then its lines; amber on battery, red when low. */
@Composable
private fun UpsLines(id: Int, ups: SnmpDevices.Ups) {
    val source = when (ups.source) {
        SnmpDevices.PowerSource.MAINS -> R.string.snmp_ups_mains
        SnmpDevices.PowerSource.BATTERY -> R.string.snmp_ups_battery
        SnmpDevices.PowerSource.BYPASS -> R.string.snmp_ups_bypass
        SnmpDevices.PowerSource.OTHER -> R.string.snmp_ups_other
        null -> R.string.snmp_ups_source_unknown
    }
    val battery = when (ups.battery) {
        SnmpDevices.BatteryState.NORMAL -> R.string.snmp_battery_normal
        SnmpDevices.BatteryState.LOW -> R.string.snmp_battery_low
        SnmpDevices.BatteryState.DEPLETED -> R.string.snmp_battery_depleted
        SnmpDevices.BatteryState.FAULT -> R.string.snmp_battery_fault
        SnmpDevices.BatteryState.UNKNOWN -> null
    }
    val state = listOfNotNull(
        stringResource(source),
        ups.secondsOnBattery?.takeIf { ups.onBattery && it > 0 }?.let { stringResource(R.string.snmp_ups_on_battery_for, formatUptime(it)) },
        battery?.let { stringResource(it) },
        ups.chargePercent?.let { stringResource(R.string.snmp_ups_charge, it) },
        ups.minutesLeft?.let { stringResource(R.string.snmp_ups_minutes, it) },
    ).joinToString(" · ")
    Text(
        stringResource(R.string.snmp_ups_line, ups.model.ifBlank { "UPS" }, state),
        fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        color = when {
            ups.batteryLow -> OmniTheme.status.error
            ups.onBattery -> OmniTheme.status.warn
            else -> MaterialTheme.colorScheme.onSurface
        },
        modifier = Modifier.testTag("snmp.ups.$id"),
    )
    val lines = listOfNotNull(
        ups.inputVolts.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.snmp_ups_input, it.joinToString(" / ")) },
        ups.outputVolts.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.snmp_ups_output, it.joinToString(" / ")) },
        ups.loadPercent.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.snmp_ups_load, it.joinToString(" / ")) },
    )
    if (lines.isNotEmpty()) {
        Text(lines.joinToString(" · "), fontSize = 11.sp, fontFamily = OmniFonts.mono, modifier = Modifier.testTag("snmp.ups.lines.$id"))
    }
}

/** Errors and discards on an interface that has any, each with what was added since the last poll. */
@Composable
private fun InterfaceProblems(id: Int, i: SnmpDevices.Interface, new: SnmpDevices.NewProblems?) {
    val counts = listOf(i.inErrors, i.outErrors, i.inDiscards, i.outDiscards)
    if (counts.all { (it ?: 0L) == 0L }) return
    val added = listOf(new?.inErrors, new?.outErrors, new?.inDiscards, new?.outDiscards)
    val shown = counts.zip(added) { total, plus -> (total?.toString() ?: "–") + if ((plus ?: 0L) > 0L) " (+$plus)" else "" }
    Text(
        stringResource(R.string.snmp_if_problems, shown[0], shown[1], shown[2], shown[3]),
        fontSize = 10.sp, fontFamily = OmniFonts.mono,
        color = if ((new?.errors ?: 0L) > 0L) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 12.dp).testTag("snmp.ifproblems.$id.${i.index}"),
    )
}

@Composable
private fun SnmpSnapshotView(id: Int, snap: SnmpDevices.Snapshot, rates: Map<Int, Pair<Long, Long>>, problems: Map<Int, SnmpDevices.NewProblems>) {
    val headline = listOfNotNull(
        snap.name.ifBlank { null },
        snap.uptimeSeconds?.let { stringResource(R.string.snmp_up, formatUptime(it)) },
        snap.cpuPercent?.let { stringResource(R.string.snmp_cpu, it.toInt()) },
    ).joinToString(" · ")
    Text(headline, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("snmp.status.$id"))
    if (snap.description.isNotBlank()) {
        Text(snap.description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (snap.location.isNotBlank()) Text(stringResource(R.string.snmp_location, snap.location), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    snap.ups?.let { UpsLines(id, it) }
    for (s in snap.storage) {
        val pct = s.usedPercent ?: continue
        Text(
            stringResource(R.string.snmp_storage, s.name.ifBlank { s.kind.name }, pct.toInt(), formatBytes(s.usedBytes), formatBytes(s.totalBytes)),
            fontSize = 11.sp, color = if (pct >= 90f) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("snmp.storage.$id.${s.index}"),
        )
    }
    if (snap.interfaces.isNotEmpty()) {
        Spacer(Modifier.size(4.dp))
        val down = snap.interfacesDown.size
        Text(
            pluralStringResource(R.plurals.snmp_interfaces, snap.interfaces.size, snap.interfaces.size)
                .let { if (down > 0) stringResource(R.string.snmp_interfaces_down, it, down) else it },
            fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (down > 0) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurface,
        )
        // Down first, then the ones passing traffic; at most 24, a big switch is read in full elsewhere.
        val shown = snap.interfaces.sortedWith(compareByDescending<SnmpDevices.Interface> { it.down }.thenBy { it.operUp != true }.thenBy { it.index }).take(24)
        for (i in shown) {
            val state = when {
                i.down -> stringResource(R.string.snmp_if_down)
                i.operUp == true -> stringResource(R.string.snmp_if_up)
                i.adminUp == false -> stringResource(R.string.snmp_if_off)
                else -> stringResource(R.string.snmp_if_unknown)
            }
            val traffic = rates[i.index]?.let { (rx, tx) -> " · ↓ ${formatBytes(rx)}/s ↑ ${formatBytes(tx)}/s" }.orEmpty()
            val speed = i.speedMbps?.let { " · ${if (it >= 1000 && it % 1000 == 0L) "${it / 1000} Gb/s" else "$it Mb/s"}" }.orEmpty()
            Text(
                "${i.name}${if (i.alias.isNotBlank()) " (${i.alias})" else ""}: $state$speed$traffic",
                fontSize = 11.sp, fontFamily = OmniFonts.mono,
                color = if (i.down) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("snmp.if.$id.${i.index}"),
            )
            InterfaceProblems(id, i, problems[i.index])
        }
    }
}

/** The device editor's work, held by the ViewModel across rotation (see [KeyedEditorDraftSlot]). */
@Stable
class SnmpDeviceDraft(val start: SnmpDeviceEntity) {
    val key: String = deviceDraftKey("snmp", start.id, start.hostId)
    val deviceState = mutableStateOf(start)
    val portTextState = mutableStateOf(start.port.toString())
    val errorState = mutableStateOf<String?>(null)
    val savingState = mutableStateOf(false)
    val testState = DeviceFormTestState()

    fun hasChanges(): Boolean = deviceState.value != start || portTextState.value != start.port.toString()
}

/** Adds or edits a device. Secrets are shown hidden and saved encrypted. */
@Composable
internal fun SnmpDeviceDialog(viewModel: AppViewModel, draft: SnmpDeviceDraft, onDone: () -> Unit) {
    val savedServers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val tunnels by viewModel.tunnels.collectAsStateWithLifecycle()
    val start = draft.start
    var d by draft.deviceState
    var portText by draft.portTextState
    var error by draft.errorState
    var saving by draft.savingState
    /** The device as entered, for Save and Test: only the chosen version's secrets are kept. */
    fun entered(): SnmpDeviceEntity {
        val port = portText.toIntOrNull() ?: 0
        val now = DeviceHostLinks.shown(d, savedServers).copy(port = port)
        return if (d.version == 2) now.copy(user = "", authProtocol = "", authPassword = "", privProtocol = "", privPassword = "")
        else now.copy(community = "", authPassword = d.authPassword.takeIf { d.authProtocol.isNotEmpty() }.orEmpty(),
            privPassword = d.privPassword.takeIf { d.privProtocol.isNotEmpty() }.orEmpty())
    }
    val done: () -> Unit = { draft.testState.cancelAndForget(); onDone() }
    fun save() {
        saving = true
        viewModel.saveSnmpDevice(entered()) { problem ->
            saving = false
            if (problem == null) done() else error = problem
        }
    }
    DeviceFormDialog(
        stringResource(if (start.id == 0) R.string.snmp_add_title else R.string.snmp_edit_title), "snmp", error, saving, draft::hasChanges, ::save, done,
    ) {
        DeviceHostLinkFields(
            savedServers, profiles, tunnels, d.hostId, "snmp", "SNMP", R.string.snmp_host_tunnel_note, use = null,
            onPick = { id ->
                savedServers.find { it.id == id }?.let { host ->
                    d = DeviceHostLinks.shown(d.copy(name = nameWithHost(d.name, d.hostId, host, savedServers), hostId = id), savedServers)
                    error = null
                }
            },
            onUnlink = { d = DeviceHostLinks.unlinked(d, savedServers); error = null },
        )
        NameAddressPortFields(
            d.name, { d = d.copy(name = it) }, d.host, { d = d.copy(host = it) }, portText, { portText = it },
            stringResource(R.string.snmp_address), stringResource(R.string.snmp_port), "snmp",
            showAddress = d.hostId == null,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(d.version == 2, { d = d.copy(version = 2) }, label = { Text("v2c") }, modifier = Modifier.testTag("snmp.version.2"))
            FilterChip(d.version == 3, { d = d.copy(version = 3) }, label = { Text("v3") }, modifier = Modifier.testTag("snmp.version.3"))
        }
        if (d.version == 2) {
            OmniPasswordField(d.community, { d = d.copy(community = it) }, stringResource(R.string.snmp_community), Modifier.fillMaxWidth().testTag("snmp.field.community"))
        } else {
            OutlinedTextField(d.user, { d = d.copy(user = it.trim()) }, label = { Text(stringResource(R.string.snmp_user)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("snmp.field.user"))
            Text(stringResource(R.string.snmp_auth), fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOf("") + SnmpDevices.AUTH_PROTOCOLS).forEach { p ->
                    FilterChip(d.authProtocol == p, { d = d.copy(authProtocol = p, privProtocol = if (p.isEmpty()) "" else d.privProtocol) },
                        label = { Text(p.ifEmpty { stringResource(R.string.snmp_none_protocol) }) }, modifier = Modifier.testTag("snmp.auth.${p.ifEmpty { "none" }}"))
                }
            }
            if (d.authProtocol.isNotEmpty()) {
                OmniPasswordField(d.authPassword, { d = d.copy(authPassword = it) }, stringResource(R.string.snmp_auth_password), Modifier.fillMaxWidth().testTag("snmp.field.authPassword"))
                Text(stringResource(R.string.snmp_priv), fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf("") + SnmpDevices.PRIV_PROTOCOLS).forEach { p ->
                        FilterChip(d.privProtocol == p, { d = d.copy(privProtocol = p) },
                            label = { Text(p.ifEmpty { stringResource(R.string.snmp_none_protocol) }) }, modifier = Modifier.testTag("snmp.priv.${p.ifEmpty { "none" }}"))
                    }
                }
                if (d.privProtocol.isNotEmpty()) {
                    OmniPasswordField(d.privPassword, { d = d.copy(privPassword = it) }, stringResource(R.string.snmp_priv_password), Modifier.fillMaxWidth().testTag("snmp.field.privPassword"))
                }
            }
        }
        if (d.hostId == null) {
            TunnelChoice(
                viewModel, d.tunnelId, { d = d.copy(tunnelId = it) }, stringResource(R.string.snmp_tunnel_note), "snmp",
                blocked = if (TUNNELS_CARRY_UDP) null else stringResource(R.string.snmp_tunnel_blocked),
            )
        }
        OutlinedTextField(d.notes, { d = d.copy(notes = it) }, label = { Text(stringResource(R.string.notes_optional)) }, modifier = Modifier.fillMaxWidth())
        DeviceFormTest("snmp", entered(), draft.testState, { HostDisplay.problem(entered(), it) }) {
            when (val outcome = viewModel.snmpOutcome(entered())) {
                is SnmpDevices.Outcome.Answered -> null
                is SnmpDevices.Outcome.Failed -> outcome.reason
            }
        }
    }
}

package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.UsageShare
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AlertSubjects
import com.jetsetslow.omniterm.data.DeviceHostLinks
import com.jetsetslow.omniterm.data.Proxmox
import com.jetsetslow.omniterm.data.ProxmoxApi
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ProxmoxUntrusted
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import java.text.DateFormat
import java.util.Date

/**
 * Tools → Proxmox VE: saved servers, each read over its API when the screen opens and on Refresh.
 * Guest power and snapshot actions run only from here, when the person holding the phone taps them;
 * Stop, Shut down, Reboot, Roll back and Delete ask first and name the guest.
 */
@Composable
fun ProxmoxToolView(viewModel: AppViewModel) {
    val servers by viewModel.proxmoxServers.collectAsStateWithLifecycle()
    ToolScaffold(viewModel, stringResource(R.string.proxmox_title)) {
        ToolCardColumn {
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.proxmox_intro), fontSize = 13.sp)
                    OmniActionButton(
                        stringResource(R.string.proxmox_add),
                        { viewModel.openProxmoxServerEditor(ProxmoxServerEntity(name = "", host = "")) },
                        small = true,
                        modifier = Modifier.testTag("proxmox.add"),
                    )
                }
            }
            if (servers.isEmpty()) Text(stringResource(R.string.proxmox_none), fontSize = 13.sp, modifier = Modifier.padding(4.dp))
            ProxmoxServerCards(viewModel, servers)
        }
    }
}

/** [servers] on their cards, with the editor, a guest's dialog and the questions they open. */
@Composable
internal fun ProxmoxServerCards(viewModel: AppViewModel, servers: List<ProxmoxServerEntity>) {
    var guest by remember { mutableStateOf<Pair<ProxmoxServerEntity, Proxmox.Guest>?>(null) }
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    servers.forEach { server ->
        ProxmoxServerCard(
            viewModel, server,
            onEdit = { viewModel.openProxmoxServerEditor(server) },
            onDelete = {
                confirm.ask(
                    confirm.str(R.string.proxmox_delete_title, server.name),
                    confirm.str(R.string.proxmox_delete_text),
                    confirmLabel = confirm.str(R.string.remove),
                ) { viewModel.deleteProxmoxServer(server) }
            },
            onGuest = { guest = server to it },
        )
    }
    viewModel.proxmoxServerDrafts.current?.let { draft -> ProxmoxServerDialog(viewModel, draft) { viewModel.closeProxmoxServerEditor(draft) } }
    guest?.let { (server, g) ->
        // The guest as last read, so its state follows a power action.
        val current = viewModel.proxmoxViews[server.id]?.overview?.guests?.firstOrNull { it.key == g.key } ?: g
        ProxmoxGuestDialog(viewModel, server, current, confirm) { guest = null }
    }
}

@Composable
private fun ProxmoxServerCard(
    viewModel: AppViewModel,
    server: ProxmoxServerEntity,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onGuest: (Proxmox.Guest) -> Unit,
) {
    val view = viewModel.proxmoxViews[server.id]
    SafeLaunchedEffect(server) { viewModel.refreshProxmox(server) }
    val accent = when {
        view?.untrusted != null -> OmniTheme.status.warn
        view?.error != null -> OmniTheme.status.error
        view?.overview != null -> OmniTheme.status.ok
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    OmniCard(modifier = Modifier.fillMaxWidth().testTag("proxmox.server.${server.id}"), ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(server.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        TunnelRouteBadge(rememberLiveRoute(LiveRoutes.proxmox(server.id)), modifier = Modifier.padding(start = 6.dp))
                    }
                    Text("${HostDisplay.address(server)}:${server.port} · ${server.tokenId}", fontSize = 11.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // On their own line, so the name keeps the card's whole width.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OmniActionButton(stringResource(R.string.proxmox_refresh), { viewModel.refreshProxmox(server) }, small = true, enabled = view?.loading != true, loading = view?.loading == true, modifier = Modifier.testTag("proxmox.refresh.${server.id}"))
                OmniActionButton(stringResource(R.string.edit), onEdit, small = true, modifier = Modifier.testTag("proxmox.edit.${server.id}"))
                OmniActionButton(stringResource(R.string.delete), onDelete, small = true, containerColor = OmniTheme.status.error, modifier = Modifier.testTag("proxmox.delete.${server.id}"))
            }
            DeviceAlertsLine(viewModel, AlertSubjects.proxmox(server.id), "proxmox.alerts.${server.id}")
            val untrusted = view?.untrusted
            when {
                untrusted != null -> {
                    Text(stringResource(R.string.proxmox_trust_title), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(
                        stringResource(if (untrusted.changed) R.string.proxmox_trust_changed else R.string.proxmox_trust_new, HostDisplay.address(server)),
                        fontSize = 12.sp, color = if (untrusted.changed) OmniTheme.status.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("proxmox.status.${server.id}"),
                    )
                    SelectionContainer {
                        Text(untrusted.fingerprint, fontSize = 11.sp, fontFamily = OmniFonts.mono, modifier = Modifier.testTag("proxmox.fingerprint.${server.id}"))
                    }
                    OmniActionButton(
                        stringResource(R.string.proxmox_trust),
                        { viewModel.trustProxmoxCertificate(server, untrusted.fingerprint) },
                        small = true, containerColor = if (untrusted.changed) OmniTheme.status.error else OmniTheme.status.info,
                        modifier = Modifier.testTag("proxmox.trust.${server.id}"),
                    )
                }
                view?.error != null -> Text(HostDisplay.problem(server, view.error), fontSize = 12.sp, color = OmniTheme.status.error, modifier = Modifier.testTag("proxmox.status.${server.id}"))
                view?.overview == null -> Text(stringResource(R.string.proxmox_loading), fontSize = 12.sp, modifier = Modifier.testTag("proxmox.status.${server.id}"))
            }
            view?.overview?.let {
                // One failed refresh must not take the guests away, but they are no longer current.
                if (view.error != null) {
                    val at = view.readAt?.let { ms -> DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms)) }
                    Text(
                        if (at != null) stringResource(R.string.proxmox_last_good_read, at) else stringResource(R.string.proxmox_last_good_read_undated),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("proxmox.stale.${server.id}"),
                    )
                }
                ProxmoxOverviewView(server.id, it, onGuest)
            }
        }
    }
}

@Composable
private fun ProxmoxOverviewView(id: Int, overview: Proxmox.Overview, onGuest: (Proxmox.Guest) -> Unit) {
    Text(stringResource(R.string.proxmox_version, overview.version), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("proxmox.version.$id"))
    for (n in overview.nodes) {
        val memUsed = n.memUsed
        val memTotal = n.memTotal
        val parts = listOfNotNull(
            stringResource(if (n.online) R.string.proxmox_online else R.string.proxmox_offline),
            n.cpu?.let { stringResource(R.string.proxmox_cpu, UsageShare.fraction(it).toInt()) },
            if (memUsed != null && memTotal != null) stringResource(R.string.proxmox_mem, formatBytes(memUsed), formatBytes(memTotal)) else null,
            n.uptime?.takeIf { it > 0 }?.let { stringResource(R.string.proxmox_up, formatUptime(it)) },
        )
        Text(
            stringResource(R.string.proxmox_node_line, n.name, parts.joinToString(" · ")),
            fontSize = 11.sp, fontFamily = OmniFonts.mono, color = if (n.online) MaterialTheme.colorScheme.onSurface else OmniTheme.status.error,
            modifier = Modifier.testTag("proxmox.node.$id.${n.name}"),
        )
    }
    Spacer(Modifier.size(4.dp))
    Text(stringResource(R.string.proxmox_guests), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    if (overview.guests.isEmpty()) Text(stringResource(R.string.proxmox_no_guests), fontSize = 11.sp)
    for (g in overview.guests) {
        Text(
            guestLine(g),
            fontSize = 12.sp, fontFamily = OmniFonts.mono,
            color = if (g.running) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().clickable { onGuest(g) }.padding(vertical = 4.dp).testTag("proxmox.guest.$id.${g.vmid}"),
        )
    }
    Spacer(Modifier.size(4.dp))
    Text(stringResource(R.string.proxmox_backups), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    overview.partial?.let { PartialNote(it, "proxmox.partial.$id") }
    if (overview.backups.isEmpty() && overview.partial == null) Text(stringResource(R.string.proxmox_no_backups), fontSize = 11.sp)
    overview.backups.forEachIndexed { i, t ->
        val result = when {
            t.running -> stringResource(R.string.proxmox_backup_running)
            else -> t.status
        }
        val guests = overview.runs.firstOrNull { it.task.upid == t.upid }?.guests?.keys?.sorted().orEmpty()
        val what = t.id.ifBlank { if (guests.isEmpty()) stringResource(R.string.proxmox_backup_all) else guests.joinToString(", ") }
        val at = t.start?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it * 1000)) }.orEmpty()
        Text(
            "$what · $result · $at · ${t.node}",
            fontSize = 11.sp, fontFamily = OmniFonts.mono,
            color = when {
                t.running -> MaterialTheme.colorScheme.onSurface
                t.ok -> OmniTheme.status.ok
                else -> OmniTheme.status.error
            },
            modifier = Modifier.testTag("proxmox.backup.$id.$i"),
        )
    }
}

@Composable
private fun guestLine(g: Proxmox.Guest): String {
    val memUsed = g.memUsed
    val memTotal = g.memTotal
    val parts = listOfNotNull(
        g.label,
        if (g.template) stringResource(R.string.proxmox_template) else g.status,
        g.cpu?.takeIf { g.running }?.let { stringResource(R.string.proxmox_cpu, UsageShare.fraction(it).toInt()) },
        if (g.running && memUsed != null && memTotal != null) stringResource(R.string.proxmox_mem, formatBytes(memUsed), formatBytes(memTotal)) else null,
        g.uptime?.takeIf { g.running && it > 0 }?.let { stringResource(R.string.proxmox_up, formatUptime(it)) },
        g.node,
    )
    return parts.joinToString(" · ")
}

/** One guest: its power actions and snapshots. */
@Composable
private fun ProxmoxGuestDialog(viewModel: AppViewModel, server: ProxmoxServerEntity, guest: Proxmox.Guest, confirm: ConfirmController, onDone: () -> Unit) {
    var snapshots by remember { mutableStateOf<List<Proxmox.Snapshot>?>(null) }
    var snapshotsError by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var newName by remember { mutableStateOf("") }
    var newDescription by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    val doneText = stringResource(R.string.proxmox_done)
    SafeLaunchedEffect(guest.key, reload) {
        snapshotsError = null
        viewModel.proxmoxSnapshots(server, guest) { r ->
            r.onSuccess { snapshots = it; snapshotsError = null }.onFailure { snapshots = null; snapshotsError = it.message ?: it.javaClass.simpleName }
        }
    }
    val busy = viewModel.proxmoxBusy
    fun run(busyText: String, action: suspend ProxmoxApi.() -> String) {
        result = null
        viewModel.proxmoxAction(server, busyText, action) { failed ->
            result = if (failed == null) true to doneText else false to failed
            reload++
        }
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(guest.label) },
        text = {
            Column(Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(guestLine(guest), fontSize = 11.sp, fontFamily = OmniFonts.mono, modifier = Modifier.testTag("proxmox.guest.status"))
                if (!guest.template) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val enabled = busy == null
                        if (!guest.running) {
                            OmniActionButton(stringResource(R.string.proxmox_start), {
                                run(confirm.str(R.string.proxmox_starting, guest.label)) { power(guest, Proxmox.Power.START) }
                            }, small = true, enabled = enabled, modifier = Modifier.testTag("proxmox.power.start"))
                        } else {
                            OmniActionButton(stringResource(R.string.proxmox_shutdown), {
                                confirm.ask(confirm.str(R.string.proxmox_shutdown_title, guest.label), confirm.str(R.string.proxmox_shutdown_text),
                                    confirmLabel = confirm.str(R.string.proxmox_shutdown), destructive = false) {
                                    run(confirm.str(R.string.proxmox_shutting_down, guest.label)) { power(guest, Proxmox.Power.SHUTDOWN) }
                                }
                            }, small = true, enabled = enabled, modifier = Modifier.testTag("proxmox.power.shutdown"))
                            OmniActionButton(stringResource(R.string.proxmox_reboot), {
                                confirm.ask(confirm.str(R.string.proxmox_reboot_title, guest.label), confirm.str(R.string.proxmox_reboot_text),
                                    confirmLabel = confirm.str(R.string.proxmox_reboot), destructive = false) {
                                    run(confirm.str(R.string.proxmox_rebooting, guest.label)) { power(guest, Proxmox.Power.REBOOT) }
                                }
                            }, small = true, enabled = enabled, modifier = Modifier.testTag("proxmox.power.reboot"))
                            OmniActionButton(stringResource(R.string.proxmox_stop), {
                                confirm.ask(confirm.str(R.string.proxmox_stop_title, guest.label), confirm.str(R.string.proxmox_stop_text),
                                    confirmLabel = confirm.str(R.string.proxmox_stop)) {
                                    run(confirm.str(R.string.proxmox_stopping, guest.label)) { power(guest, Proxmox.Power.STOP) }
                                }
                            }, small = true, containerColor = OmniTheme.status.error, enabled = enabled, modifier = Modifier.testTag("proxmox.power.stop"))
                        }
                    }
                }
                busy?.let { Text(it, fontSize = 12.sp, modifier = Modifier.testTag("proxmox.busy")) }
                result?.let { (ok, text) ->
                    Text(text, fontSize = 12.sp, color = if (ok) OmniTheme.status.ok else OmniTheme.status.error, modifier = Modifier.testTag("proxmox.result"))
                }
                Spacer(Modifier.size(4.dp))
                Text(stringResource(R.string.proxmox_snapshots), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                val snapshotError = snapshotsError
                val list = snapshots
                if (snapshotError != null) {
                    Text(snapshotError, fontSize = 12.sp, color = OmniTheme.status.error, modifier = Modifier.testTag("proxmox.snap.error"))
                    OmniActionButton(stringResource(R.string.retry), { reload++ }, small = true, modifier = Modifier.testTag("proxmox.snap.retry"))
                } else if (list == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.proxmox_loading), fontSize = 12.sp, modifier = Modifier.testTag("proxmox.snap.loading"))
                    }
                } else if (list.isEmpty()) {
                    Text(stringResource(R.string.proxmox_no_snapshots), fontSize = 12.sp)
                }
                list?.forEach { s ->
                    val at = s.time?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it * 1000)) }.orEmpty()
                    Column(Modifier.fillMaxWidth().testTag("proxmox.snap.${s.name}")) {
                        Text(s.name, fontSize = 12.sp, fontFamily = OmniFonts.mono, fontWeight = FontWeight.SemiBold)
                        Text(listOf(at, s.description).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            // Rolling back loses everything since the snapshot, so it is marked as a warning.
                            OmniActionButton(stringResource(R.string.proxmox_rollback), {
                                confirm.ask(confirm.str(R.string.proxmox_rollback_title, guest.label, s.name), confirm.str(R.string.proxmox_rollback_text),
                                    confirmLabel = confirm.str(R.string.proxmox_rollback)) {
                                    run(confirm.str(R.string.proxmox_rolling_back, guest.label, s.name)) { rollback(guest, s.name) }
                                }
                            }, small = true, containerColor = OmniTheme.status.warn, enabled = busy == null, modifier = Modifier.testTag("proxmox.snap.rollback.${s.name}"))
                            OmniActionButton(stringResource(R.string.delete), {
                                confirm.ask(confirm.str(R.string.proxmox_delete_snapshot_title, guest.label, s.name), confirm.str(R.string.proxmox_delete_snapshot_text),
                                    confirmLabel = confirm.str(R.string.delete)) {
                                    run(confirm.str(R.string.proxmox_deleting_snapshot, guest.label, s.name)) { deleteSnapshot(guest, s.name) }
                                }
                            }, small = true, containerColor = OmniTheme.status.error, enabled = busy == null, modifier = Modifier.testTag("proxmox.snap.delete.${s.name}"))
                        }
                    }
                }
                if (!guest.template) {
                    OutlinedTextField(newName, { newName = it.trim() }, label = { Text(stringResource(R.string.proxmox_snapshot_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("proxmox.snap.name"))
                    OutlinedTextField(newDescription, { newDescription = it }, label = { Text(stringResource(R.string.proxmox_snapshot_description)) }, modifier = Modifier.fillMaxWidth().testTag("proxmox.snap.description"))
                    val nameProblem = newName.takeIf { it.isNotEmpty() }?.let(Proxmox::snapshotNameProblem)
                    nameProblem?.let { Text(it, fontSize = 11.sp, color = OmniTheme.status.warn) }
                    OmniActionButton(stringResource(R.string.proxmox_take_snapshot), {
                        val name = newName
                        val description = newDescription
                        run(confirm.str(R.string.proxmox_taking_snapshot, guest.label, name)) { createSnapshot(guest, name, description) }
                        newName = ""
                        newDescription = ""
                    }, small = true, enabled = busy == null && newName.isNotEmpty() && nameProblem == null, modifier = Modifier.testTag("proxmox.snap.take"))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone, modifier = Modifier.testTag("proxmox.guest.close")) { Text(stringResource(R.string.close)) } },
    )
}

/** The Proxmox server editor's work, held by the ViewModel across rotation (see [KeyedEditorDraftSlot]). */
@Stable
class ProxmoxServerDraft(val start: ProxmoxServerEntity) {
    val key: String = deviceDraftKey("proxmox", start.id, start.hostId)
    val serverState = mutableStateOf(start)
    val portTextState = mutableStateOf(start.port.toString())
    val errorState = mutableStateOf<String?>(null)
    val savingState = mutableStateOf(false)
    val testState = DeviceFormTestState()

    fun hasChanges(): Boolean = serverState.value != start || portTextState.value != start.port.toString()
}

/** Adds or edits a server. The token's secret is shown hidden and saved encrypted. */
@Composable
internal fun ProxmoxServerDialog(viewModel: AppViewModel, draft: ProxmoxServerDraft, onDone: () -> Unit) {
    val savedServers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val tunnels by viewModel.tunnels.collectAsStateWithLifecycle()
    val start = draft.start
    var s by draft.serverState
    var portText by draft.portTextState
    var error by draft.errorState
    var saving by draft.savingState
    /**
     * The server as entered, for Save and Test. A new address or port is another server: its
     * certificate is trusted afresh. A linked one whose host moved is still the same server: the
     * certificate trusted for it stays, and another one there asks.
     */
    fun entered(): ProxmoxServerEntity {
        val port = portText.toIntOrNull() ?: 0
        val now = DeviceHostLinks.shown(s, savedServers)
        val sameLink = now.hostId != null && now.hostId == start.hostId
        val moved = port != start.port || (!sameLink && now.host != start.host)
        return now.copy(port = port, tunnelHost = if (now.tunnelId == null) "" else now.tunnelHost, fingerprint = if (moved) "" else s.fingerprint)
    }
    val done: () -> Unit = { draft.testState.cancelAndForget(); onDone() }
    fun save() {
        saving = true
        viewModel.saveProxmoxServer(entered()) { r ->
            saving = false
            r.onSuccess { done() }.onFailure { error = it.message }
        }
    }
    DeviceFormDialog(
        stringResource(if (start.id == 0) R.string.proxmox_add_title else R.string.proxmox_edit_title), "proxmox", error, saving, draft::hasChanges, ::save, done,
    ) {
        DeviceHostLinkFields(
            savedServers, profiles, tunnels, s.hostId, "proxmox", "Proxmox VE", R.string.proxmox_host_tunnel_note, use = TunnelUse.OTHER,
            onPick = { id ->
                savedServers.find { it.id == id }?.let { host ->
                    s = DeviceHostLinks.shown(s.copy(name = nameWithHost(s.name, s.hostId, host, savedServers), hostId = id), savedServers)
                    error = null
                }
            },
            onUnlink = { s = DeviceHostLinks.unlinked(s, savedServers); error = null },
        )
        NameAddressPortFields(
            s.name, { s = s.copy(name = it) }, s.host, { s = s.copy(host = it) }, portText, { portText = it },
            stringResource(R.string.proxmox_address), stringResource(R.string.proxmox_port), "proxmox",
            showAddress = s.hostId == null,
        )
        OutlinedTextField(s.tokenId, { s = s.copy(tokenId = it.trim()) }, label = { Text(stringResource(R.string.proxmox_token_id)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("proxmox.field.tokenId"))
        OmniPasswordField(s.tokenSecret, { s = s.copy(tokenSecret = it.trim()) }, stringResource(R.string.proxmox_token_secret), Modifier.fillMaxWidth().testTag("proxmox.field.tokenSecret"))
        if (s.hostId == null) TunnelChoice(viewModel, s.tunnelId, { s = s.copy(tunnelId = it) }, stringResource(R.string.proxmox_tunnel_note), "proxmox", use = TunnelUse.OTHER)
        if (s.hostId == null && s.tunnelId != null) {
            TunnelHostField(s.tunnelHost, { s = s.copy(tunnelHost = it) }, stringResource(R.string.proxmox_tunnel_host), "proxmox.field.tunnelHost", trim = true)
        }
        OutlinedTextField(s.notes, { s = s.copy(notes = it) }, label = { Text(stringResource(R.string.notes_optional)) }, modifier = Modifier.fillMaxWidth())
        // The form never offers to trust a certificate: only the saved server's card does, with its fingerprint.
        val untrusted = stringResource(R.string.proxmox_test_untrusted)
        val changed = stringResource(R.string.proxmox_test_changed)
        DeviceFormTest("proxmox", entered(), draft.testState, { HostDisplay.problem(entered(), it) }) {
            try {
                viewModel.proxmoxApi(entered()).overview()
                null
            } catch (e: ProxmoxUntrusted) {
                if (e.changed) changed else untrusted
            }
        }
    }
}

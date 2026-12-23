package com.jetsetslow.omniterm.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.ResourceUsage
import com.jetsetslow.omniterm.data.SharedResource
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import com.jetsetslow.omniterm.data.tunnel.FirstHop
import com.jetsetslow.omniterm.data.tunnel.TunnelAddress
import com.jetsetslow.omniterm.data.tunnel.TunnelProbe
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.TailscaleSettings
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks
import com.jetsetslow.omniterm.data.tunnel.TunnelStates
import com.jetsetslow.omniterm.data.tunnel.TunnelStatus
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tools → VPN tunnels: WireGuard and Tailscale (or Headscale) tunnels the user sets up once and
 * picks per host. A tunnel runs inside OmniTerm only, starts when a host needs it and stops when
 * nothing has used it for a while; the phone's own VPN is never used, and nothing else on the phone
 * goes through it.
 */
/** One kind in the Add-tunnel chooser: the whole row is the tap target. */
@Composable
private fun TunnelKindRow(label: String, tag: String, onPick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onPick)
            .padding(horizontal = 12.dp, vertical = 14.dp)
            .testTag(tag),
    ) {
        Text(label, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Asks which kind of tunnel to add. The choices scroll, so large text or a low screen cuts none off. */
@Composable
internal fun AddTunnelDialog(onDismiss: () -> Unit, onPick: (kind: String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.vpn_add_tunnel)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
            ) {
                TunnelKindRow(stringResource(R.string.vpn_add_wireguard), "vpn.add.wireguard") { onPick(TunnelKinds.WIREGUARD) }
                TunnelKindRow(stringResource(R.string.vpn_add_tailscale), "vpn.add.tailscale") { onPick(TunnelKinds.TAILSCALE) }
                TunnelKindRow(stringResource(R.string.vpn_add_nebula), "vpn.add.nebula") { onPick(TunnelKinds.NEBULA) }
                TunnelKindRow(stringResource(R.string.vpn_add_access), "vpn.add.access") { onPick(TunnelKinds.CLOUDFLARE_ACCESS) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The key a VPN tunnel editor's draft is held under: the tunnel id (0 for a new one) and its kind. */
internal fun vpnEditorDraftKey(initial: TunnelEntity?, kind: String): String =
    "vpn:${initial?.id ?: 0}:$kind"

/** One VPN tunnel editor Tools → VPN tunnels has open; see [KeyedEditorDraftSlot]. */
sealed interface VpnEditorDraft {
    val key: String
    val initial: TunnelEntity?
    val kind: String
}

/** The WireGuard and Nebula editor's work: its fields, save state and the Nebula test target. */
@Stable
class TunnelEditDraft(override val initial: TunnelEntity?, override val kind: String) : VpnEditorDraft {
    override val key: String = vpnEditorDraftKey(initial, kind)
    val nameState = mutableStateOf(initial?.name.orEmpty())
    val configState = mutableStateOf("")
    val problemState = mutableStateOf<String?>(null)
    val checkMessageState = mutableStateOf<String?>(null)
    /** The configuration [checkMessageState] is about; another one is still being checked. */
    val checkedConfigState = mutableStateOf<String?>(null)
    val savingState = mutableStateOf(false)
    val directWifiState = mutableStateOf(TunnelNetworks.names(initial?.directWifi.orEmpty()))
    internal val nebulaTarget = NebulaTestTarget()
    private val baselineFields = listOf(nameState.value, configState.value, directWifiState.value)

    fun hasChanges(): Boolean = listOf(nameState.value, configState.value, directWifiState.value) != baselineFields
}

/** The field values an editor opened from, taken once they are loaded: what the discard question diffs against. */
internal class FieldBaseline(private val fields: () -> List<Any?>) {
    private var opened: List<Any?>? = null

    fun mark() {
        opened = fields()
    }

    /** False until [mark]: an editor still loading its saved values has nothing to lose. */
    fun changed(): Boolean = opened?.let { it != fields() } ?: false
}

/** The Tailscale/Headscale editor's work, including the auth key it never writes anywhere but the tunnel. */
@Stable
class TailscaleEditDraft(override val initial: TunnelEntity?) : VpnEditorDraft {
    override val kind: String = TunnelKinds.TAILSCALE
    override val key: String = vpnEditorDraftKey(initial, kind)
    val nameState = mutableStateOf(initial?.name.orEmpty())
    val controlState = mutableStateOf("")
    val authKeyState = mutableStateOf("")
    val deviceState = mutableStateOf(if (initial == null) TailscaleSettings.deviceName(android.os.Build.MODEL.orEmpty()) else "")
    val hasKeyState = mutableStateOf(false)
    val beforeState = mutableStateOf<TailscaleSettings?>(null)
    val loadedState = mutableStateOf(initial == null)
    val problemState = mutableStateOf<String?>(null)
    val checkMessageState = mutableStateOf<String?>(null)
    /** The configuration [checkMessageState] is about; another one is still being checked. */
    val checkedConfigState = mutableStateOf<String?>(null)
    val savingState = mutableStateOf(false)
    val directWifiState = mutableStateOf(TunnelNetworks.names(initial?.directWifi.orEmpty()))
    private val baseline = FieldBaseline {
        listOf(nameState.value, controlState.value, authKeyState.value, deviceState.value, directWifiState.value)
    }

    init { if (initial == null) markLoaded() }

    /** The saved settings arrived (or a new editor starts): what the discard question diffs against. */
    fun markLoaded() {
        loadedState.value = true
        baseline.mark()
    }

    fun hasChanges(): Boolean = baseline.changed()
}

/** One hostname in the Cloudflare Access editor: [saved] as the tunnel has it ("" for a new one), [text] as edited. */
data class AccessHostnameRow(val saved: String = "", val text: String = saved)

/** The Cloudflare Access editor's work; its service token is replacement-only and always masked. */
@Stable
class AccessEditDraft(override val initial: TunnelEntity?) : VpnEditorDraft {
    override val kind: String = TunnelKinds.CLOUDFLARE_ACCESS
    override val key: String = vpnEditorDraftKey(initial, kind)
    val nameState = mutableStateOf(initial?.name.orEmpty())
    val hostnamesState = mutableStateOf(listOf(AccessHostnameRow()))
    val clientIdState = mutableStateOf("")
    val secretState = mutableStateOf("")
    val loadedState = mutableStateOf(initial == null)
    val savingState = mutableStateOf(false)
    val problemState = mutableStateOf<String?>(null)
    val directWifiState = mutableStateOf(TunnelNetworks.names(initial?.directWifi.orEmpty()))
    private val baseline = FieldBaseline {
        listOf(nameState.value, hostnamesState.value, clientIdState.value, secretState.value, directWifiState.value)
    }

    init { if (initial == null) markLoaded() }

    fun markLoaded() {
        loadedState.value = true
        baseline.mark()
    }

    fun hasChanges(): Boolean = baseline.changed()
}

@Composable
fun VpnTunnelsToolView(viewModel: AppViewModel, inPopup: Boolean = false) {
    val tunnels by viewModel.tunnels.collectAsStateWithLifecycle()
    val statuses by viewModel.tunnelStatuses.collectAsStateWithLifecycle()
    // The same count a delete is refused by. Null until read, so no card says "nothing" too early.
    val usageRows by viewModel.usageRows.collectAsStateWithLifecycle()
    val problems by viewModel.tunnelProblems.collectAsStateWithLifecycle()
    val wifi by CurrentWifi.state.collectAsStateWithLifecycle()
    val knownWifiNames = remember(tunnels) {
        tunnels.flatMap { TunnelNetworks.names(it.directWifi) }.distinct().sorted()
    }
    var choosingKind by remember { mutableStateOf(false) }
    var deletingTunnelId by rememberSaveable { mutableStateOf<Int?>(null) }
    val editorDraft = viewModel.vpnEditorDrafts.current

    ToolScaffold(viewModel, stringResource(R.string.vpn_title), header = !inPopup) {
        ToolCardColumn {
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.vpn_intro), fontSize = 13.sp)
                    Text(stringResource(R.string.vpn_never_direct), fontSize = 12.sp, color = OmniTheme.status.warn)
                    // One Add tunnel entry; the kind is picked next (owner, 2026-12-12:
                    // four rival add buttons read as clutter, not as a choice).
                    Button(onClick = { choosingKind = true }, modifier = Modifier.testTag("vpn.add")) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text(stringResource(R.string.vpn_add_tunnel))
                    }
                }
            }
            if (tunnels.isEmpty()) {
                Text(stringResource(R.string.vpn_none_yet), fontSize = 13.sp, modifier = Modifier.padding(4.dp))
            }
            tunnels.forEach { tunnel ->
                val users = usageRows?.let { rows ->
                    ResourceUsage.usageOf(SharedResource.Tunnel(tunnel.id), rows).map { it.name }
                }
                TunnelCard(
                    tunnel = tunnel,
                    status = statuses[tunnel.id],
                    problem = problems[tunnel.id],
                    users = users,
                    wifi = wifi.name,
                    onConnect = { viewModel.connectTunnel(tunnel.id) },
                    onEdit = { viewModel.openVpnEditor(tunnel, tunnel.kind) },
                    onStop = { viewModel.stopTunnelNow(tunnel.id) },
                    onDelete = { deletingTunnelId = tunnel.id },
                    onAddHost = { viewModel.addHostThroughTunnel(tunnel) },
                )
            }
        }
    }

    if (choosingKind) {
        AddTunnelDialog(onDismiss = { choosingKind = false }) { kind ->
            choosingKind = false
            viewModel.openVpnEditor(null, kind)
        }
    }

    when (editorDraft) {
        is TailscaleEditDraft -> TailscaleEditDialog(viewModel, editorDraft, knownWifiNames) { viewModel.closeVpnEditor(editorDraft) }
        is AccessEditDraft -> AccessEditDialog(viewModel, editorDraft, knownWifiNames) { viewModel.closeVpnEditor(editorDraft) }
        is TunnelEditDraft -> TunnelEditDialog(viewModel, editorDraft, knownWifiNames) { viewModel.closeVpnEditor(editorDraft) }
        null -> {}
    }
    deletingTunnelId?.let { id -> tunnels.firstOrNull { it.id == id } }?.let { tunnel ->
        // Refused while anything goes through it, listing what does.
        DeleteSharedResourceDialog(
            viewModel = viewModel,
            resource = SharedResource.Tunnel(tunnel.id),
            name = tunnel.name,
            title = stringResource(R.string.vpn_delete_title, tunnel.name),
            body = stringResource(if (tunnel.kind == TunnelKinds.TAILSCALE) R.string.vpn_ts_delete_body else R.string.vpn_delete_body),
            onDismiss = { deletingTunnelId = null },
            onDeleted = { deletingTunnelId = null },
        )
    }
}

@Composable
internal fun TunnelCard(
    tunnel: TunnelEntity,
    status: TunnelStatus?,
    problem: String?,
    users: List<String>?,
    wifi: String?,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onStop: () -> Unit,
    onDelete: () -> Unit,
    onAddHost: (() -> Unit)? = null,
) {
    val tailscale = tunnel.kind == TunnelKinds.TAILSCALE
    var signInError by remember(tunnel.id) { mutableStateOf<String?>(null) }
    val noBrowser = stringResource(R.string.no_app_on_this_device_can)
    OmniCard(modifier = Modifier.fillMaxWidth().testTag("vpn.item.${tunnel.id}")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tunnel.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                stringResource(when (tunnel.kind) {
                    TunnelKinds.TAILSCALE -> R.string.vpn_kind_tailscale
                    TunnelKinds.NEBULA -> R.string.vpn_kind_nebula
                    TunnelKinds.CLOUDFLARE_ACCESS -> R.string.vpn_kind_access
                    else -> R.string.vpn_kind_wireguard
                }),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("vpn.kind.${tunnel.id}"),
            )
            Text(
                if (tunnel.kind == TunnelKinds.CLOUDFLARE_ACCESS) {
                    stringResource(if (status == null) R.string.vpn_access_idle else R.string.vpn_access_ready)
                } else if (tailscale) tailscaleStatusText(status) else if (tunnel.kind == TunnelKinds.NEBULA && status != null) {
                    if (status.state == TunnelStates.RUNNING) {
                        stringResource(R.string.vpn_nebula_status, status.addresses, status.bytesIn, status.bytesOut)
                    } else stringResource(R.string.vpn_nebula_failed)
                } else tunnelStatusText(status),
                fontSize = 12.sp,
                modifier = Modifier.testTag("vpn.status.${tunnel.id}"),
            )
            (problem ?: status?.problem?.takeIf { it.isNotEmpty() })?.let {
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vpn.problem.${tunnel.id}"))
            }
            status?.advice?.takeIf { it.isNotEmpty() }?.let {
                Text(it, fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("vpn.advice.${tunnel.id}"))
            }
            users?.let {
                Text(
                    if (it.isEmpty()) stringResource(R.string.vpn_used_by_none) else stringResource(R.string.vpn_used_by, it.joinToString(", ")),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vpn.users.${tunnel.id}"),
                )
            }
            val directOn = TunnelNetworks.names(tunnel.directWifi)
            if (directOn.isNotEmpty()) {
                Text(
                    if (wifi != null && wifi in directOn) {
                        stringResource(R.string.vpn_direct_now, wifi)
                    } else {
                        stringResource(R.string.vpn_direct_on, directOn.joinToString(", "))
                    },
                    fontSize = 12.sp,
                    color = if (wifi != null && wifi in directOn) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vpn.direct.${tunnel.id}"),
                )
                if (!CurrentWifi.mayReadName(LocalContext.current)) {
                    Text(stringResource(R.string.vpn_direct_wifi_blocked), fontSize = 12.sp, color = OmniTheme.status.warn)
                }
            }
            FlowRow {
                val signIn = status?.authUrl.orEmpty()
                if (tailscale && signIn.isNotEmpty()) {
                    val uri = LocalUriHandler.current
                    TextButton(
                        onClick = {
                            runCatching { uri.openUri(signIn) }
                                .onFailure { signInError = noBrowser }
                        },
                        modifier = Modifier.testTag("vpn.signin.${tunnel.id}"),
                    ) {
                        Text(stringResource(R.string.vpn_ts_sign_in))
                    }
                }
                if (tailscale && status == null) {
                    TextButton(onClick = onConnect, modifier = Modifier.testTag("vpn.connect.${tunnel.id}")) {
                        Text(stringResource(R.string.vpn_ts_connect))
                    }
                }
                TextButton(onClick = onEdit, modifier = Modifier.testTag("vpn.edit.${tunnel.id}")) { Text(stringResource(R.string.vpn_edit)) }
                onAddHost?.let {
                    TextButton(onClick = it, modifier = Modifier.testTag("vpn.addHost.${tunnel.id}")) { Text(stringResource(R.string.vpn_add_host_through)) }
                }
                if (status != null) {
                    TextButton(onClick = onStop, modifier = Modifier.testTag("vpn.stop.${tunnel.id}")) { Text(stringResource(R.string.vpn_stop)) }
                }
                var moreOpen by remember(tunnel.id) { mutableStateOf(false) }
                Box {
                    MoreIconButton("vpn.more.${tunnel.id}", stringResource(R.string.more_actions_for, tunnel.name)) { moreOpen = true }
                    ActionMenu(
                        expanded = moreOpen,
                        groups = listOf(
                            MenuGroup(
                                null,
                                listOf(
                                    MenuAction(
                                        label = stringResource(R.string.vpn_delete),
                                        testTag = "vpn.delete.${tunnel.id}",
                                        enabled = status == null,
                                        destructive = true,
                                        onClick = onDelete,
                                    ),
                                ),
                            ),
                        ),
                        details = if (status == null) null else {
                            { Text(stringResource(R.string.vpn_delete_running), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        },
                        onDismiss = { moreOpen = false },
                    )
                }
            }
            signInError?.let {
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vpn.signinError.${tunnel.id}"))
            }
        }
    }
}

@Composable
private fun tunnelStatusText(status: TunnelStatus?): String {
    if (status == null) return stringResource(R.string.vpn_status_down)
    val connections = pluralStringResource(R.plurals.vpn_connections, status.connections, status.connections)
    if (status.lastHandshake <= 0) return stringResource(R.string.vpn_status_no_handshake, connections)
    val ago = ((System.currentTimeMillis() / 1000 - status.lastHandshake).coerceAtLeast(0))
    return stringResource(R.string.vpn_status_up, connections, formatAgo(ago))
}

@Composable
private fun tailscaleStatusText(status: TunnelStatus?): String {
    if (status == null) return stringResource(R.string.vpn_ts_status_down)
    return when (status.state) {
        TunnelStates.NEEDS_LOGIN ->
            stringResource(if (status.authUrl.isEmpty()) R.string.vpn_ts_status_signed_out else R.string.vpn_ts_status_needs_login)
        TunnelStates.NEEDS_APPROVAL -> stringResource(R.string.vpn_ts_status_needs_approval)
        TunnelStates.RUNNING -> stringResource(
            R.string.vpn_ts_status_up,
            status.addresses.substringBefore(',').ifEmpty { "…" },
            pluralStringResource(R.plurals.vpn_connections, status.connections, status.connections),
        )
        else -> stringResource(R.string.vpn_ts_status_starting)
    }
}

private fun formatAgo(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m"
    else -> "${seconds / 3600}h"
}

/**
 * Adds a tunnel ([existing] null), or renames one, sets the Wi-Fi networks it is not needed on
 * and, optionally, replaces its configuration.
 */
@Composable
private fun TunnelEditDialog(
    viewModel: AppViewModel,
    draft: TunnelEditDraft,
    knownWifiNames: List<String> = emptyList(),
    onDone: () -> Unit,
) {
    val existing = draft.initial
    val kind = draft.kind
    val context = LocalContext.current
    var name by draft.nameState
    var config by draft.configState
    var problem by draft.problemState
    var checkMessage by draft.checkMessageState
    var checkedConfig by draft.checkedConfigState
    var saving by draft.savingState
    var directWifi by draft.directWifiState
    val importFailed = stringResource(R.string.vpn_import_failed)
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readNBytesCapped(MAX_CONFIG_BYTES + 1)
                    if (bytes.size > MAX_CONFIG_BYTES) null else bytes.toString(Charsets.UTF_8)
                }
            }.getOrNull()
            if (text == null) problem = importFailed else config = text
        }
    }
    SafeLaunchedEffect(config) {
        checkMessage = if (config.isBlank()) null else withContext(Dispatchers.Default) { viewModel.checkTunnelConfig(config, kind) }
        checkedConfig = config
    }
    val checkPassed = tunnelCheckPassed(config, checkedConfig, checkMessage)
    // Nebula can test the pasted configuration; WireGuard has no test before it is saved.
    var testing by remember { mutableStateOf(false) }
    var testResult by remember(config, draft.nebulaTarget.host, draft.nebulaTarget.port) { mutableStateOf<Pair<Boolean, String>?>(null) }
    val scope = rememberSafeCoroutineScope("VpnTunnelsScreen")
    val nebulaOk = stringResource(R.string.vpn_nebula_test_ok)
    val nebulaOkRunning = stringResource(R.string.vpn_nebula_test_ok_running)
    TunnelEditorFrame(
        title = stringResource(if (existing != null) R.string.vpn_edit_title else if (kind == TunnelKinds.NEBULA) R.string.vpn_nebula_add_title else R.string.vpn_add_title),
        name = name,
        onName = { name = it },
        saving = saving,
        canSave = !saving && checkPassed,
        hasChanges = draft::hasChanges,
        test = if (kind != TunnelKinds.NEBULA) null else EditorTest(
            onTest = {
                testing = true
                val pasted = config
                val host = draft.nebulaTarget.host
                val port = draft.nebulaTarget.port
                scope.launch {
                    testResult = testNebulaDraft(pasted, host, port, nebulaOk, nebulaOkRunning)
                    testing = false
                }
            },
            running = testing,
            enabled = checkPassed && config.isNotBlank() && draft.nebulaTarget.host.isNotBlank(),
            result = testResult?.second,
            passed = testResult?.first == true,
            tag = "vpn.nebula.test",
            resultTag = "vpn.nebula.result",
        ),
        onSave = {
            saving = true
            problem = null
            viewModel.saveTunnel(existing?.id, name, config.takeIf { it.isNotBlank() }, directWifi, kind) { err ->
                saving = false
                if (err == null) onDone() else problem = err
            }
        },
        onDone = onDone,
    ) {
        OutlinedTextField(
            value = config,
            onValueChange = { config = it },
            label = { Text(stringResource(R.string.vpn_config)) },
            placeholder = {
                Text(stringResource(if (existing != null) R.string.vpn_config_keep else if (kind == TunnelKinds.NEBULA) R.string.vpn_nebula_config_hint else R.string.vpn_config_hint), fontSize = 12.sp)
            },
            textStyle = TextStyle(fontFamily = OmniFonts.mono, fontSize = 11.sp),
            trailingIcon = {
                IconButton(onClick = { importLauncher.launchOrTell(arrayOf("*/*"), context) }, modifier = Modifier.testTag("vpn.import")) {
                    Icon(Icons.Filled.FileOpen, contentDescription = stringResource(R.string.vpn_import))
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp).testTag("vpn.config"),
        )
        checkMessage?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vpn.check")) }
        problem?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vpn.problem")) }
        TunnelDirectWifiEditor(directWifi, knownWifiNames) { directWifi = it }
        if (kind == TunnelKinds.NEBULA) {
            NebulaTestFields(draft.nebulaTarget)
            Text(stringResource(R.string.vpn_nebula_privacy), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(stringResource(R.string.vpn_privacy), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Adds a Tailscale tunnel ([existing] null) or edits one: its control server (Tailscale's own, or a
 * Headscale server), an optional auth key, which an edit keeps unless a new one is typed, the
 * device name the phone has in the tailnet, and the Wi-Fi networks it is not needed on.
 */
@Composable
private fun TailscaleEditDialog(
    viewModel: AppViewModel,
    draft: TailscaleEditDraft,
    knownWifiNames: List<String> = emptyList(),
    onDone: () -> Unit,
) {
    val existing = draft.initial
    var name by draft.nameState
    var control by draft.controlState
    var authKey by draft.authKeyState
    var device by draft.deviceState
    var hasKey by draft.hasKeyState
    var before by draft.beforeState
    var loaded by draft.loadedState
    var problem by draft.problemState
    var checkMessage by draft.checkMessageState
    var checkedConfig by draft.checkedConfigState
    var saving by draft.savingState
    var directWifi by draft.directWifiState
    SafeLaunchedEffect(existing?.id) {
        val id = existing?.id ?: return@SafeLaunchedEffect
        if (loaded) return@SafeLaunchedEffect
        viewModel.loadTailscaleSettings(id) { settings, key ->
            settings?.let {
                control = it.controlUrl
                device = it.hostname
                before = it
            }
            hasKey = key
            draft.markLoaded()
        }
    }
    val settings = TailscaleSettings(control, authKey, device)
    SafeLaunchedEffect(control, authKey, device) {
        checkMessage = withContext(Dispatchers.Default) { viewModel.checkTunnelConfig(settings.toConfig(), TunnelKinds.TAILSCALE) }
        checkedConfig = settings.toConfig()
    }
    TunnelEditorFrame(
        title = stringResource(if (existing == null) R.string.vpn_ts_add_title else R.string.vpn_edit_title),
        name = name,
        onName = { name = it },
        saving = saving,
        canSave = loaded && !saving && tunnelCheckPassed(settings.toConfig(), checkedConfig, checkMessage),
        hasChanges = draft::hasChanges,
        onSave = {
            saving = true
            problem = null
            viewModel.saveTailscaleTunnel(existing?.id, name, settings, directWifi) { err ->
                saving = false
                if (err == null) onDone() else problem = err
            }
        },
        onDone = onDone,
    ) {
        OutlinedTextField(
            value = control,
            onValueChange = { control = it },
            label = { Text(stringResource(R.string.vpn_ts_control)) },
            supportingText = { Text(stringResource(R.string.vpn_ts_control_help), fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("vpn.ts.control"),
        )
        if (settings.plainHttp()) {
            PlainHttpWarning(stringResource(R.string.vpn_ts_plain_http), Modifier.testTag("vpn.ts.plainhttp"))
        }
        before?.let { old ->
            if (!old.sameServerAs(settings)) {
                Text(stringResource(R.string.vpn_ts_server_change), fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("vpn.ts.newnode"))
            }
        }
        OmniPasswordField(
            value = authKey,
            onValueChange = { authKey = it },
            label = stringResource(if (hasKey) R.string.vpn_ts_auth_key_keep else R.string.vpn_ts_auth_key),
            modifier = Modifier.fillMaxWidth().testTag("vpn.ts.authkey"),
        )
        Text(stringResource(R.string.vpn_ts_auth_key_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = device,
            onValueChange = { device = it },
            label = { Text(stringResource(R.string.vpn_ts_device)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("vpn.ts.device"),
        )
        checkMessage?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vpn.check")) }
        problem?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vpn.problem")) }
        Text(stringResource(R.string.vpn_ts_routes), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TunnelDirectWifiEditor(directWifi, knownWifiNames) { directWifi = it }
        Text(stringResource(R.string.vpn_ts_privacy), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Service tokens are replacement-only fields, always masked, including after reopening. */
@Composable
private fun AccessEditDialog(
    viewModel: AppViewModel,
    draft: AccessEditDraft,
    knownWifiNames: List<String> = emptyList(),
    onDone: () -> Unit,
) {
    val existing = draft.initial
    var name by draft.nameState
    var hostnames by draft.hostnamesState
    var clientId by draft.clientIdState
    var secret by draft.secretState
    var loaded by draft.loadedState
    var saving by draft.savingState
    var testing by remember { mutableStateOf(false) }
    var problem by draft.problemState
    var result by remember(hostnames, clientId, secret) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var directWifi by draft.directWifiState
    val scope = rememberSafeCoroutineScope("VpnTunnelsScreen")
    val resources = LocalResources.current
    SafeLaunchedEffect(existing?.id) {
        existing?.let {
            if (loaded) return@SafeLaunchedEffect
            viewModel.loadAccessSettings(it.id) { saved ->
                saved?.hostnames?.takeIf(List<String>::isNotEmpty)?.let { names -> hostnames = names.map { name -> AccessHostnameRow(name) } }
                draft.markLoaded()
            }
        }
    }
    val settings = CloudflareAccessSettings(hostnames.map { it.text }, clientId, secret)
    // Hosts that use a hostname retyped here follow it.
    val renames = hostnames.filter { it.saved.isNotEmpty() && it.text.isNotBlank() }.associate { it.saved to TunnelRules.hostname(it.text) }
    TunnelEditorFrame(
        title = stringResource(if (existing == null) R.string.vpn_add_access else R.string.vpn_edit_title),
        name = name, onName = { name = it },
        nameLabel = stringResource(if (existing == null) R.string.vpn_access_name else R.string.vpn_name),
        saving = saving, canSave = loaded && !saving,
        hasChanges = draft::hasChanges,
        onSave = {
            saving = true
            viewModel.saveAccessTunnel(existing?.id, name, settings, renames, directWifi) { err ->
                saving = false
                if (err == null) onDone() else problem = err
            }
        }, onDone = onDone,
        test = EditorTest(
            onTest = {
                testing = true
                result = null
                scope.launch {
                    val config = viewModel.accessSettings(existing?.id, settings).toConfig()
                    result = withContext(Dispatchers.IO) {
                        runCatching { TunnelProbe.access(config) }.fold(
                            { tried -> tried.all { it.second == null } to tried.joinToString("\n") { (host, why) -> why ?: resources.getString(R.string.vpn_access_test_ok, host) } },
                            { false to (it.message ?: "Connection failed.") },
                        )
                    }
                    testing = false
                }
            },
            running = testing,
            enabled = loaded,
            result = result?.second,
            passed = result?.first == true,
            tag = "vpn.access.test",
            resultTag = "vpn.access.result",
        ),
    ) {
        Text(stringResource(R.string.vpn_access_privacy), fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("vpn.access.privacy"))
        hostnames.forEachIndexed { index, row ->
            OutlinedTextField(
                value = row.text,
                onValueChange = { typed -> hostnames = hostnames.mapIndexed { i, r -> if (i == index) r.copy(text = typed) else r } },
                singleLine = true,
                label = { Text(stringResource(R.string.vpn_access_hostname)) },
                trailingIcon = if (hostnames.size == 1) null else {
                    {
                        IconButton(onClick = { hostnames = hostnames.filterIndexed { i, _ -> i != index } }, modifier = Modifier.testTag("vpn.access.hostname.remove.$index")) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.vpn_access_hostname_remove, row.text))
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag(if (index == 0) "vpn.access.hostname" else "vpn.access.hostname.$index"),
            )
        }
        TextButton(onClick = { hostnames = hostnames + AccessHostnameRow() }, modifier = Modifier.testTag("vpn.access.hostname.add")) {
            Text(stringResource(R.string.vpn_access_hostname_add))
        }
        Text(stringResource(R.string.vpn_access_hostname_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        listOf(true, false).forEach { idField ->
            OmniSecretField(
                value = if (idField) clientId else secret,
                onValueChange = { if (idField) clientId = it else secret = it },
                label = { Text(stringResource(if (idField) R.string.vpn_access_client_id else R.string.vpn_access_secret)) },
                modifier = Modifier.fillMaxWidth().testTag(if (idField) "vpn.access.id" else "vpn.access.secret"),
            )
        }
        Text(stringResource(if (existing == null) R.string.vpn_access_token_help else R.string.vpn_access_keep), fontSize = 11.sp)
        problem?.let { Text(it, modifier = Modifier.testTag("vpn.problem"), color = MaterialTheme.colorScheme.error) }
        TunnelDirectWifiEditor(directWifi, knownWifiNames) { directWifi = it }
    }
}

/**
 * What every tunnel editor shares: the title, the tunnel's name above [fields], and the editors'
 * [EditorActionBar] with Cancel, Save and, for a kind that can test a draft, [test]. With unsaved
 * changes ([hasChanges]) a tap outside or Back asks first.
 */
@Composable
private fun TunnelEditorFrame(
    title: String,
    name: String,
    onName: (String) -> Unit,
    nameLabel: String = stringResource(R.string.vpn_name),
    saving: Boolean,
    canSave: Boolean,
    hasChanges: () -> Boolean,
    onSave: () -> Unit,
    onDone: () -> Unit,
    test: EditorTest? = null,
    fields: @Composable ColumnScope.() -> Unit,
) {
    EditorDialog(
        title = title,
        hasChanges = hasChanges,
        saving = saving,
        onClose = onDone,
        actions = {
            EditorActionBar(
                onCancel = onDone,
                onSave = onSave,
                saveLabel = stringResource(R.string.vpn_save),
                saving = saving,
                saveEnabled = canSave,
                saveTag = "vpn.save",
                test = test,
            )
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = onName,
                    label = { Text(nameLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("vpn.name"),
                )
                fields()
            }
        },
    )
}

/**
 * The Wi-Fi networks a tunnel is not needed on ([TunnelNetworks]): typed, or taken from the Wi-Fi
 * the phone is on. Android gives that name only with the precise location permission, which is
 * asked for here, when the user wants it, and nowhere else.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TunnelDirectWifiEditor(
    names: List<String>,
    knownNames: List<String> = emptyList(),
    onChange: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberSafeCoroutineScope("VpnTunnelsScreen")
    var typed by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var mayRead by remember { mutableStateOf(CurrentWifi.mayReadName(context)) }
    var knownOpen by remember { mutableStateOf(false) }
    val suggestions = remember(knownNames, names) { knownNames.filter { it !in names } }
    val tooLong = stringResource(R.string.vpn_direct_wifi_too_long)
    val full = stringResource(R.string.vpn_direct_wifi_full, TunnelNetworks.MAX_NAMES)
    val notWifi = stringResource(R.string.vpn_direct_wifi_not_wifi)
    val withheld = stringResource(R.string.vpn_direct_wifi_withheld)

    fun add(name: String) {
        note = when {
            name.isEmpty() || name in names -> null
            TunnelNetworks.tooLong(name) -> tooLong
            names.size >= TunnelNetworks.MAX_NAMES -> full
            else -> {
                onChange(names + name)
                null
            }
        }
    }

    fun addCurrent() {
        scope.launch {
            // Asked again, so a name Android withheld until now comes with the answer.
            CurrentWifi.refresh()
            val name = CurrentWifi.name()
            when {
                name != null -> add(name)
                CurrentWifi.state.value.onWifi -> note = withheld
                else -> note = notWifi
            }
        }
    }

    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mayRead = CurrentWifi.mayReadName(context)
        if (mayRead) addCurrent() else CurrentWifi.refresh()
    }
    val permissions = arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)

    Text(stringResource(R.string.vpn_direct_wifi_header), fontWeight = FontWeight.Bold, fontSize = 13.sp)
    Text(stringResource(R.string.vpn_direct_wifi_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (names.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            names.forEach { name ->
                InputChip(
                    selected = false,
                    onClick = { onChange(names - name) },
                    label = { Text(name, fontSize = 12.sp) },
                    trailingIcon = { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.vpn_direct_wifi_remove, name)) },
                    modifier = Modifier.testTag("vpn.wifi.item.$name"),
                )
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(modifier = Modifier.weight(1f)) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                label = { Text(stringResource(R.string.vpn_direct_wifi_name)) },
                singleLine = true,
                trailingIcon = {
                    Row {
                        if (suggestions.isNotEmpty()) {
                            IconButton(onClick = { knownOpen = !knownOpen }, modifier = Modifier.testTag("vpn.wifi.known")) {
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.vpn_direct_wifi_known))
                            }
                        }
                        IconButton(
                            onClick = { if (mayRead) addCurrent() else askPermission.launch(permissions) },
                            modifier = Modifier.testTag("vpn.wifi.current"),
                        ) {
                            Icon(Icons.Filled.Wifi, contentDescription = stringResource(R.string.vpn_direct_wifi_add_current))
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("vpn.wifi.name"),
            )
            OverflowDropdownMenu(expanded = knownOpen && suggestions.isNotEmpty(), onDismissRequest = { knownOpen = false }) {
                suggestions.forEach { suggestion ->
                    DropdownMenuItem(text = { Text(suggestion) }, onClick = {
                        add(suggestion)
                        typed = ""
                        knownOpen = false
                    })
                }
            }
        }
        TextButton(
            onClick = {
                add(typed.trim())
                if (note == null) typed = ""
            },
            enabled = typed.isNotBlank(),
            modifier = Modifier.testTag("vpn.wifi.add"),
        ) { Text(stringResource(R.string.vpn_direct_wifi_add)) }
    }
    note?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vpn.wifi.note")) }
    if (names.isNotEmpty()) {
        when {
            !mayRead -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.vpn_direct_wifi_permission),
                    fontSize = 11.sp,
                    color = OmniTheme.status.warn,
                    modifier = Modifier.weight(1f).testTag("vpn.wifi.permission"),
                )
                TextButton(onClick = { askPermission.launch(permissions) }, modifier = Modifier.testTag("vpn.wifi.allow")) {
                    Text(stringResource(R.string.vpn_direct_wifi_allow))
                }
            }
            !CurrentWifi.locationOn(context) ->
                Text(stringResource(R.string.vpn_direct_wifi_location_off), fontSize = 11.sp, color = OmniTheme.status.warn)
            else ->
                Text(stringResource(R.string.vpn_direct_wifi_background), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What [VpnTunnelPicker] says, in a host's words or a network share's. */
internal data class TunnelPickerText(
    @StringRes val noneSetUp: Int,
    @StringRes val directHelp: Int,
    @StringRes val neverDirect: Int,
    @StringRes val directOnWifi: Int,
    @StringRes val addressHelp: Int,
    @StringRes val accessChoose: Int,
) {
    companion object {
        val HOST = TunnelPickerText(
            R.string.vpn_host_none_set_up, R.string.vpn_host_direct_help, R.string.vpn_host_never_direct,
            R.string.vpn_host_direct_on_wifi, R.string.vpn_host_address_help, R.string.vpn_access_host_choose,
        )
        val SHARE = TunnelPickerText(
            R.string.vpn_share_none_set_up, R.string.vpn_share_direct_help, R.string.vpn_share_never_direct,
            R.string.vpn_share_direct_on_wifi, R.string.vpn_share_address_help, R.string.vpn_access_share_choose,
        )
    }
}

/**
 * Why a host or share draft cannot be saved with the Access tunnel picked, whose [hostnames] these are
 * (null when it is not one, or they are not read yet): it names none of them. Null too when it starts
 * at a proxy or jump host ([viaHop]), whose name, not its own, is what goes through Access.
 */
internal fun accessProblem(
    hostnames: List<String>?, ownAddress: String, tunnelHost: String, text: TunnelPickerText, viaHop: Boolean = false,
): UiText? = when {
    hostnames == null || viaHop || TunnelRules.accessHostFor(hostnames, ownAddress, tunnelHost) != null -> null
    hostnames.isEmpty() -> UiText.Res(R.string.vpn_access_no_hostname)
    tunnelHost.isNotBlank() -> UiText.Res(R.string.vpn_access_not_listed, listOf(tunnelHost.trim()))
    else -> UiText.Res(text.accessChoose)
}

/**
 * The VPN tunnel choice in the host and network share editors: none (connect directly) or one
 * tunnel, which every connection then goes through, and the address through it when that differs.
 * [text] words it for a host or a share, [tagPrefix] names its test tags ("host.tunnel.none",
 * "share.tunnel.none"), and [problem] is why the tunnel picked cannot carry this one, if it cannot.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VpnTunnelPicker(
    tunnels: List<TunnelEntity>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    tunnelHost: String,
    onTunnelHostChange: (String) -> Unit,
    text: TunnelPickerText = TunnelPickerText.HOST,
    tagPrefix: String = "host",
    problem: String? = null,
    // Bulk editing picks the tunnel only: one tunnel address cannot be right for every host.
    showTunnelHost: Boolean = true,
    // False when there are tunnels but none fits here (bulk editing): None (direct) is then still shown as the choice it is.
    noneSetUp: Boolean = tunnels.isEmpty(),
    // Each Cloudflare Access tunnel's hostnames, null until read. A host picks one and never types it;
    // picking a tunnel that has just one picks that too.
    accessHostnames: Map<Int, List<String>>? = null,
    ownAddress: String = "",
    // Fills in the host's own address when it is empty or another of the tunnel's hostnames.
    onOwnAddress: (String) -> Unit = {},
    // Where the connection starts: the host itself, or its proxy or jump host.
    firstHop: FirstHop = FirstHop(TunnelAddress(ownAddress, tunnelHost), viaHop = false),
) {
    fun isAccess(id: Int?) = TunnelRules.sshOnly(tunnels.firstOrNull { it.id == id }?.kind)
    val access = isAccess(selected)
    Text(stringResource(R.string.vpn_host_header), fontWeight = FontWeight.Bold, fontSize = 14.sp)
    if (noneSetUp && selected == null) {
        Text(stringResource(text.noneSetUp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(vertical = 4.dp),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text(stringResource(R.string.vpn_host_direct), fontSize = 11.sp) },
            modifier = Modifier.testTag("$tagPrefix.tunnel.none"),
        )
        tunnels.forEach { tunnel ->
            FilterChip(
                selected = selected == tunnel.id,
                onClick = {
                    // An address inside another kind of tunnel means nothing to Cloudflare Access, nor the other way round.
                    if (tunnel.id != selected && (access || isAccess(tunnel.id))) {
                        val only = accessHostnames?.get(tunnel.id)?.singleOrNull()?.takeIf { !firstHop.viaHop }
                        onTunnelHostChange(only.orEmpty())
                        if (only != null && ownAddress.isBlank()) onOwnAddress(only)
                    }
                    onSelect(tunnel.id)
                },
                label = { Text(tunnel.name, fontSize = 11.sp) },
                modifier = Modifier.testTag("$tagPrefix.tunnel.${tunnel.id}"),
            )
        }
    }
    if (selected != null) {
        if (tunnels.none { it.id == selected }) {
            Text(stringResource(R.string.vpn_host_tunnel_gone), fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        }
        if (problem != null) {
            Text(problem, fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("$tagPrefix.tunnel.problem"))
        }
        Text(stringResource(text.neverDirect), fontSize = 11.sp, color = OmniTheme.status.warn)
        val directOn = TunnelNetworks.names(tunnels.firstOrNull { it.id == selected }?.directWifi.orEmpty())
        if (directOn.isNotEmpty()) {
            Text(
                stringResource(text.directOnWifi, directOn.joinToString(", ")),
                fontSize = 11.sp,
                color = OmniTheme.status.warn,
                modifier = Modifier.testTag("$tagPrefix.tunnel.directWifi"),
            )
        }
        if (showTunnelHost && access && problem != null) {
            // This one cannot use the tunnel at all, which is said above.
        } else if (showTunnelHost && access) {
            accessHostnames?.let { all ->
                AccessHostnameChoice(all[selected].orEmpty(), firstHop, ownAddress, tunnelHost, text, tagPrefix) { host ->
                    if (ownAddress.isBlank() || TunnelRules.hostname(ownAddress) in all[selected].orEmpty()) onOwnAddress(host)
                    onTunnelHostChange(host)
                }
            }
        } else if (showTunnelHost) {
            OutlinedTextField(
                value = tunnelHost,
                onValueChange = onTunnelHostChange,
                label = { Text(stringResource(R.string.vpn_host_address)) },
                supportingText = { Text(stringResource(text.addressHelp), fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.tunnelHost"),
            )
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(text.directHelp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Which of a Cloudflare Access tunnel's [hostnames] a host or share is dialled at, exactly as
 * [TunnelRules.accessDialled] has it on connecting: said once it names one, else an error with the
 * hostnames to pick from ([onPick]), never typed. A host behind a proxy or jump host ([firstHop])
 * has nothing to pick: that hop's own name goes through Access.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccessHostnameChoice(
    hostnames: List<String>, firstHop: FirstHop, ownAddress: String, tunnelHost: String, text: TunnelPickerText, tagPrefix: String,
    onPick: (String) -> Unit,
) {
    val used = TunnelRules.accessDialled(hostnames, firstHop)
    val viaHop = firstHop.viaHop
    if (viaHop && firstHop.dialled.isBlank()) return // The form asks for the proxy or jump host itself.
    if (used != null) {
        Text(
            stringResource(if (viaHop) R.string.vpn_access_hop_connects_to else R.string.vpn_access_connects_to, used),
            fontSize = 12.sp, modifier = Modifier.testTag("$tagPrefix.access.uses"),
        )
    } else {
        val problem = accessProblem(hostnames, ownAddress, tunnelHost, text, viaHop) ?: UiText.Res(R.string.vpn_access_hop_not_listed, listOf(firstHop.dialled))
        Text(
            problem.resolve(),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("$tagPrefix.access.problem"),
        )
    }
    if (viaHop || (used != null && hostnames.size == 1)) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        hostnames.forEach { host ->
            FilterChip(
                selected = host == used,
                onClick = { onPick(host) },
                label = { Text(host, fontSize = 11.sp) },
                modifier = Modifier.testTag("$tagPrefix.access.$host"),
            )
        }
    }
}

/** Under a host's port: through a Cloudflare Access tunnel ([tunnelId] among [tunnels]) the port is not used. */
@Composable
internal fun AccessPortNote(tunnels: List<TunnelEntity>, tunnelId: Int?) {
    if (!TunnelRules.sshOnly(tunnels.firstOrNull { it.id == tunnelId }?.kind)) return
    Text(
        stringResource(R.string.vpn_access_port_note),
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("host.port.accessNote"),
    )
}

private fun java.io.InputStream.readNBytesCapped(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private const val MAX_CONFIG_BYTES = 64 * 1024

/** Whether [config] itself, not the text before it ([checked]), was checked and has nothing wrong ([message]). */
internal fun tunnelCheckPassed(config: String, checked: String?, message: String?): Boolean =
    checked == config && message == null

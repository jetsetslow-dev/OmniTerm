package com.jetsetslow.omniterm.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.mcp.McpHttpServer
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.mcp.McpConfig
import com.jetsetslow.omniterm.mcp.McpOptions
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts

/** The draft of "reached from this phone only", where a draft of null means not changed. */
private const val PHONE_ONLY = -1

/**
 * Tools → AI assistants: the opt-in MCP server. Off until the user turns it on, which needs a
 * token and App Lock or the screen lock. The user picks which hosts assistants may see, whether
 * any command may be asked for, and the host a computer reaches the server through; every call
 * is listed here.
 */
@Composable
fun McpToolView(viewModel: AppViewModel) {
    val config by viewModel.mcpConfig.collectAsStateWithLifecycle()
    val state by viewModel.mcpState.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val calls by viewModel.mcpCalls.collectAsStateWithLifecycle()
    var turningOn by remember { mutableStateOf(false) }
    var makingToken by remember { mutableStateOf(false) }
    var revoking by remember { mutableStateOf(false) }

    // What the user changed and has not saved, each null while it is as saved.
    val saved = config.options
    var draftHosts by rememberSaveable { mutableStateOf<List<Int>?>(null) }
    var draftAnyCommand by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var draftNotify by rememberSaveable { mutableStateOf<String?>(null) }
    var draftReach by rememberSaveable { mutableStateOf<Int?>(null) } // PHONE_ONLY for no host
    var draftPort by rememberSaveable { mutableStateOf<String?>(null) }
    var draftTunnelPort by rememberSaveable { mutableStateOf<String?>(null) }

    fun edited(from: McpOptions) = from.copy(
        hostIds = draftHosts?.toSet() ?: from.hostIds,
        anyCommand = draftAnyCommand ?: from.anyCommand,
        notify = draftNotify ?: from.notify,
        tunnelHostId = if (draftReach == null) from.tunnelHostId else draftReach.takeIf { it != PHONE_ONLY },
        port = McpSettings.port(draftPort) ?: from.port,
        tunnelPort = McpSettings.port(draftTunnelPort) ?: from.tunnelPort,
    )
    fun resetDrafts() {
        draftHosts = null
        draftAnyCommand = null
        draftNotify = null
        draftReach = null
        draftPort = null
        draftTunnelPort = null
    }

    val shown = edited(saved)
    // The host's port is only on screen, and only used, while a host is picked.
    val portsValid = listOfNotNull(draftPort, draftTunnelPort.takeIf { shown.tunnelHostId != null }).all { McpSettings.port(it) != null }
    val dirty = shown != saved || !portsValid
    SafeLaunchedEffect(dirty) {
        viewModel.settingsDirty = dirty
        // Saved, or put back by hand: later changes made elsewhere (a host's own menu) must show here.
        if (!dirty) resetDrafts()
    }
    UnsavedChangesDialog(viewModel, onDiscard = { resetDrafts() })

    ToolScaffold(viewModel, stringResource(R.string.tools_ai_assistants)) {
        Column {
            ToolCardColumn(Modifier.weight(1f)) {
                viewModel.mcpScopeNotice?.let { notice ->
                    OmniCard(modifier = Modifier.fillMaxWidth().testTag("mcp.scope.notice")) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(
                                notice,
                                modifier = Modifier.weight(1f),
                                fontSize = 12.sp,
                                color = OmniTheme.status.error,
                            )
                            TextButton(onClick = viewModel::dismissMcpScopeNotice) {
                                Text(stringResource(R.string.dismiss))
                            }
                        }
                    }
                }

                ToolSwitchCard(
                    title = stringResource(R.string.mcp_switch),
                    help = stringResource(R.string.mcp_switch_help),
                    checked = config.enabled,
                    onCheckedChange = { on -> if (on) turningOn = true else viewModel.saveMcpEnabled(false) },
                    switchTag = "mcp.enabled",
                ) {
                    Text(stringResource(R.string.mcp_privacy), fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("mcp.privacy"))
                    if (config.enabled) {
                        Text(mcpStatusText(state), fontSize = 12.sp, modifier = Modifier.testTag("mcp.status"))
                    }
                }

                SettingsCardHeader(stringResource(R.string.mcp_token_header), "", OmniTheme.status.info)
                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(if (config.tokenHash != null) R.string.mcp_token_set else R.string.mcp_token_none),
                            fontSize = 13.sp,
                            modifier = Modifier.testTag("mcp.token.state"),
                        )
                        if (config.tokenHash != null) {
                            // The scope is editable below at any time (hosts, any-command); say
                            // what it currently is here, where the token itself is.
                            Text(
                                pluralStringResource(
                                    R.plurals.mcp_token_scope,
                                    config.hostIds.size,
                                    config.hostIds.size,
                                    stringResource(if (config.anyCommand) R.string.mcp_token_scope_any else R.string.mcp_token_scope_saved),
                                ),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("mcp.token.scope"),
                            )
                        }
                        Row {
                            TextButton(onClick = { makingToken = true }, modifier = Modifier.testTag("mcp.token.make")) {
                                Text(stringResource(if (config.tokenHash != null) R.string.mcp_token_replace else R.string.mcp_token_make))
                            }
                            if (config.tokenHash != null) {
                                TextButton(onClick = { revoking = true }, modifier = Modifier.testTag("mcp.token.revoke")) {
                                    Text(stringResource(R.string.automation_revoke), color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }

                SettingsCardHeader(stringResource(R.string.mcp_hosts_header), stringResource(R.string.mcp_hosts_help), OmniTheme.status.info)
                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        if (servers.isEmpty()) {
                            Text(stringResource(R.string.mcp_no_hosts_saved), fontSize = 13.sp)
                        } else {
                            HostPickerField(
                                label = stringResource(R.string.mcp_hosts_header),
                                servers = servers,
                                profiles = profiles,
                                selectedIds = shown.hostIds,
                                onToggle = { id ->
                                    draftHosts = (if (id in shown.hostIds) shown.hostIds - id else shown.hostIds + id).toList()
                                },
                                modifier = Modifier.testTag("mcp.hosts"),
                            )
                        }
                    }
                }

                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.mcp_any_command), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(stringResource(R.string.mcp_any_command_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = shown.anyCommand, onCheckedChange = { draftAnyCommand = it }, modifier = Modifier.testTag("mcp.any_command"))
                    }
                }

                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(4.dp)) {
                        RunNotifyPicker(shown.notify, { draftNotify = it }, tag = "mcp.notify")
                    }
                }

                SettingsCardHeader(stringResource(R.string.mcp_reach_header), stringResource(R.string.mcp_reach_help), OmniTheme.status.info)
                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(vertical = 8.dp)) {
                        ReachRow(stringResource(R.string.mcp_reach_phone_only), shown.tunnelHostId == null, "mcp.reach.none") { draftReach = PHONE_ONLY }
                        servers.forEach { srv ->
                            ReachRow(srv.name, shown.tunnelHostId == srv.id, "mcp.reach.${srv.id}") { draftReach = srv.id }
                        }
                        Row(modifier = Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PortField(stringResource(R.string.mcp_phone_port), draftPort ?: saved.port.toString(), "mcp.port", Modifier.weight(1f)) { draftPort = it }
                            if (shown.tunnelHostId != null) {
                                PortField(stringResource(R.string.mcp_host_port), draftTunnelPort ?: saved.tunnelPort.toString(), "mcp.tunnel_port", Modifier.weight(1f)) {
                                    draftTunnelPort = it
                                }
                            }
                        }
                    }
                }

                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.mcp_setup_title), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        val port = if (config.tunnelHostId != null) config.tunnelPort else config.port
                        val url = "http://127.0.0.1:$port${McpHttpServer.PATH}"
                        Text(stringResource(R.string.mcp_setup_where, servers.find { it.id == config.tunnelHostId }?.name ?: stringResource(R.string.mcp_setup_this_phone)), fontSize = 12.sp)
                        SelectionContainer {
                            Text(
                                stringResource(R.string.mcp_setup_commands, url),
                                fontFamily = OmniFonts.mono,
                                fontSize = 11.sp,
                                modifier = Modifier.testTag("mcp.setup"),
                            )
                        }
                    }
                }

                SettingsCardHeader(stringResource(R.string.mcp_calls_header), stringResource(R.string.mcp_calls_help), OmniTheme.status.info)
                if (calls.isEmpty()) {
                    Text(stringResource(R.string.mcp_no_calls), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("mcp.calls.empty"))
                } else {
                    calls.take(50).forEach { call ->
                        TokenUseRow(
                            at = call.at,
                            outcome = call.outcome,
                            detail = call.detail,
                            runKey = call.runKey,
                            onOpenRun = viewModel::openFleetRun,
                            tag = "mcp.call.${call.id}",
                            title = call.tool,
                            by = call.client,
                        )
                    }
                    TextButton(onClick = viewModel::clearMcpCalls, modifier = Modifier.testTag("mcp.calls.clear")) { Text(stringResource(R.string.mcp_calls_clear)) }
                }
            }
            // A save that lets assistants see or do more asks for the lock first ([McpScopeDialog]);
            // the drafts stay until it is stored.
            SaveCancelBar(
                dirty = dirty,
                canSave = portsValid,
                onCancel = { resetDrafts() },
                onSave = { viewModel.changeMcpOptions(::edited) },
            )
        }
    }

    if (turningOn || makingToken) {
        // A token is needed to turn the server on; making one needs the lock as turning on does.
        val needsToken = makingToken || config.tokenHash == null
        SensitiveActionDialog(
            viewModel = viewModel,
            key = if (makingToken) "mcp.token" else "mcp.enable",
            title = R.string.mcp_authenticate,
            question = stringResource(if (makingToken) R.string.mcp_token_question else R.string.mcp_enable_question),
            biometricSubtitle = R.string.confirm_it_s_you,
            noScreenLockText = R.string.mcp_no_screen_lock,
            onCancel = { turningOn = false; makingToken = false },
            onAuthenticated = {
                val enable = turningOn
                turningOn = false
                makingToken = false
                if (needsToken) viewModel.makeMcpToken { if (enable) viewModel.saveMcpEnabled(true) }
                else if (enable) viewModel.saveMcpEnabled(true)
            },
            confirmTag = "mcp.confirm",
        )
    }
    viewModel.mcpShownOnceToken?.let { token ->
        TokenShownOnceDialog(token, onDone = viewModel::clearMcpShownOnceToken, onceText = stringResource(R.string.mcp_token_once), tag = "mcp.token")
    }
    if (revoking) {
        AlertDialog(
            onDismissRequest = { revoking = false },
            title = { Text(stringResource(R.string.mcp_revoke_title)) },
            text = { Text(stringResource(R.string.mcp_revoke_text), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { viewModel.revokeMcpToken(); revoking = false }, modifier = Modifier.testTag("mcp.revoke.confirm")) {
                    Text(stringResource(R.string.automation_revoke), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { revoking = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * The check before anything that lets assistants see or do more, over whatever screen asked for it:
 * this one or a host's own menu.
 */
@Composable
internal fun McpScopeDialog(viewModel: AppViewModel) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    viewModel.pendingMcpScope?.let { pending ->
        val question = buildList {
            pending.options.newHosts(pending.stored).takeIf { it.isNotEmpty() }?.let { hosts ->
                add(stringResource(R.string.mcp_widen_question_hosts, servers.filter { it.id in hosts }.joinToString(", ") { it.name }))
            }
            if (pending.options.allowsAnyCommand(pending.stored)) add(stringResource(R.string.mcp_widen_question_any_command))
            pending.options.newReachHost(pending.stored)?.let { id ->
                servers.find { it.id == id }?.let { srv ->
                    add(stringResource(R.string.mcp_widen_question_reach, srv.name))
                }
            }
        }.joinToString("\n")
        SensitiveActionDialog(
            viewModel = viewModel,
            key = "mcp.widen.${pending.generation}",
            title = R.string.mcp_widen_authenticate,
            question = question,
            biometricSubtitle = R.string.confirm_it_s_you,
            noScreenLockText = R.string.mcp_widen_no_screen_lock,
            onCancel = viewModel::cancelPendingMcpScope,
            onAuthenticated = viewModel::confirmPendingMcpScope,
            confirmTag = "mcp.widen.confirm",
        )
    }
    // The AI assistants screen shows why a change was not made; any other screen says it once.
    val notice = viewModel.mcpScopeNotice
    val context = LocalContext.current
    SafeLaunchedEffect(notice) {
        if (notice != null && viewModel.currentScreen != Screen.Mcp) {
            Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
            viewModel.dismissMcpScopeNotice()
        }
    }
}

/** Whether AI assistants may see this host, in words; with the server off, none can see any host. */
@Composable
internal fun mcpHostAccessText(config: McpConfig, serverId: Int): String = stringResource(
    when {
        !config.enabled -> R.string.mcp_host_access_server_off
        serverId in config.hostIds -> R.string.mcp_host_access_on
        else -> R.string.mcp_host_access_off
    },
)

@Composable
private fun mcpStatusText(state: com.jetsetslow.omniterm.mcp.McpServerState): String = when {
    state.problem != null -> state.problem
    state.tunnelHost != null && state.tunnelUp -> stringResource(R.string.mcp_notification_via, state.tunnelHost, state.tunnelPort ?: 0)
    state.tunnelHost != null -> stringResource(R.string.mcp_status_tunnel_connecting, state.tunnelHost)
    state.port != null -> stringResource(R.string.mcp_notification_local, state.port)
    else -> stringResource(R.string.mcp_notification_starting)
}

@Composable
private fun ReachRow(label: String, selected: Boolean, tag: String, onPick: () -> Unit) {
    // The whole row is the radio choice (the label was a dead stop before); the inner
    // button is decorative only, and the test tag moved up to the row it now names.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton) { onPick() }
            .testTag(tag)
            .padding(horizontal = 8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.clearAndSetSemantics {})
        Text(label, fontSize = 13.sp)
    }
}

/** A port as typed ([text]): one a phone app may not use is shown as wrong. */
@Composable
private fun PortField(label: String, text: String, tag: String, modifier: Modifier, onText: (String) -> Unit) {
    val valid = McpSettings.port(text) != null
    OutlinedTextField(
        value = text,
        onValueChange = { next -> onText(next.filter(Char::isDigit).take(5)) },
        label = { Text(label) },
        isError = !valid,
        supportingText = if (valid) null else ({ Text(stringResource(R.string.mcp_port_range)) }),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier.testTag(tag),
    )
}

/**
 * An assistant's request to run something, over whatever screen is showing: the command in full,
 * what the danger list makes of it, and the hosts. Approving needs App Lock or the screen lock;
 * denying, closing the dialog, or not answering in time all mean no.
 */
@Composable
fun McpApprovalDialog(viewModel: AppViewModel) {
    val pending by viewModel.mcpApprovals.collectAsStateWithLifecycle()
    val request = pending.firstOrNull() ?: return
    var authenticating by remember(request.id) { mutableStateOf(false) }
    SafeLaunchedEffect(request.id) { authenticating = false }
    val r = request.request
    AlertDialog(
        onDismissRequest = {},
        modifier = Modifier.testTag("mcp.approval"),
        title = { Text(stringResource(R.string.mcp_approval_title, r.clientName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.mcp_approval_hosts, r.hosts.joinToString(", ")), fontSize = 13.sp)
                Column(modifier = Modifier.heightIn(max = 220.dp).verticalScrollWithIndicators(rememberScrollState())) {
                    SelectionContainer {
                        Text(r.command, fontFamily = OmniFonts.mono, fontSize = 12.sp, modifier = Modifier.testTag("mcp.approval.command"))
                    }
                }
                if (r.dangerHits.isNotEmpty()) {
                    Text(
                        stringResource(R.string.mcp_approval_danger, r.dangerHits.joinToString(", ")),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("mcp.approval.danger"),
                    )
                }
                if (pending.size > 1) {
                    Text(stringResource(R.string.mcp_approval_more, pending.size - 1), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Back is deliberately dead here (onDismissRequest above): an approval must be
                // answered, not shrugged away. Say so where the eye lands, so the dead back
                // gesture reads as "use Deny" instead of a broken dialog.
                Text(stringResource(R.string.mcp_approval_use_deny), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { authenticating = true }, modifier = Modifier.testTag("mcp.approval.approve")) {
                Text(stringResource(R.string.mcp_approval_approve))
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.answerMcpApproval(request.id, false) }, modifier = Modifier.testTag("mcp.approval.deny")) {
                Text(stringResource(R.string.mcp_approval_deny))
            }
        },
    )
    if (authenticating) {
        SensitiveActionDialog(
            viewModel = viewModel,
            key = "mcp.approval.${request.id}",
            title = R.string.mcp_approval_authenticate,
            question = stringResource(R.string.mcp_approval_question, r.action, r.hosts.joinToString(", ")),
            biometricSubtitle = R.string.confirm_it_s_you,
            noScreenLockText = R.string.mcp_no_screen_lock,
            onCancel = { authenticating = false },
            onAuthenticated = {
                authenticating = false
                viewModel.answerMcpApproval(request.id, true)
            },
            confirmTag = "mcp.approval.confirm",
        )
    }
}

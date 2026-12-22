package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts

/**
 * Tools → Automation: whether other apps may run scripts, the tokens that let them, and how to use
 * one. The switch applies at once; a new token needs App Lock or the phone's screen lock and is
 * shown only once, as does widening an existing token's hosts (narrowing or renaming one never does).
 */
@Composable
fun AutomationToolView(viewModel: AppViewModel) {
    val grants by viewModel.automationGrants.collectAsStateWithLifecycle()
    val scripts by viewModel.quickScripts.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    var revoking by remember { mutableStateOf<AutomationGrantEntity?>(null) }

    ToolScaffold(viewModel, stringResource(R.string.tools_automation), onAdd = { viewModel.openAutomationNewToken() }) {
        // One lazy list (the grants are the long part): the switch, notice, header, each grant
        // and the how-to card are its items.
        OverflowLazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
            ToolSwitchCard(
                title = stringResource(R.string.automation_switch),
                help = stringResource(R.string.automation_switch_help),
                checked = viewModel.automationEnabled,
                onCheckedChange = viewModel::saveAutomationEnabled,
                switchTag = "automation.enabled",
            ) {
                Text(stringResource(R.string.automation_rules), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            }

            viewModel.automationGrantScopeNotice?.let { notice ->
                item {
                OmniCard(modifier = Modifier.fillMaxWidth().testTag("automation.edit.notice")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            notice,
                            modifier = Modifier.weight(1f),
                            fontSize = 12.sp,
                            color = OmniTheme.status.error,
                        )
                        TextButton(onClick = viewModel::dismissAutomationGrantScopeNotice) {
                            Text(stringResource(R.string.dismiss))
                        }
                    }
                }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsCardHeader(stringResource(R.string.automation_tokens), "", OmniTheme.status.info)
                    if (grants.isEmpty()) {
                        Text(
                            stringResource(R.string.automation_no_tokens),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("automation.empty"),
                        )
                    }
                }
            }
            uniqueItems(grants, key = { it.id }) { grant ->
                GrantCard(
                    viewModel, grant, scripts, servers,
                    onRevoke = { revoking = grant },
                    onEdit = { viewModel.openAutomationEditToken(grant) },
                )
            }

            item {
            OmniCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.automation_how_title), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        stringResource(
                            R.string.automation_how_tasker,
                            Automation.Plugin.VAR_OUTPUT, Automation.Plugin.VAR_EXIT, Automation.Plugin.VAR_FAILED_HOSTS,
                        ),
                        fontSize = 12.sp,
                    )
                    SelectionContainer {
                        Text(
                            stringResource(
                                R.string.automation_how_intent,
                                Automation.ACTION_RUN, LocalContext.current.packageName, Automation.EXTRA_TOKEN,
                                Automation.EXTRA_REPLY_PACKAGE, Automation.EXTRA_REPLY_ACTION,
                            ),
                            fontSize = 12.sp,
                        )
                    }
                }
            }
            }
        }
    }

    viewModel.automationNewTokenDrafts.current?.let { draft ->
        NewTokenDialog(
            viewModel, draft, scripts, servers,
            onDismiss = { viewModel.closeAutomationNewToken(draft) },
        )
    }
    // ViewModel-held shown-once token: rotation shows it again, Done drops it, and
    // it never passes through rememberSaveable, saved state or disk.
    viewModel.automationShownOnceToken?.let { token ->
        TokenShownOnceDialog(token, onDone = viewModel::clearAutomationShownOnceToken)
    }
    revoking?.let { grant ->
        val name = scripts.find { it.id == grant.scriptId }?.name ?: stringResource(R.string.automation_grant_missing_script)
        AlertDialog(
            onDismissRequest = { revoking = null },
            title = { Text(stringResource(R.string.automation_revoke_title)) },
            text = { Text(stringResource(R.string.automation_revoke_text, name)) },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.revokeAutomationGrant(grant.id); revoking = null },
                    modifier = Modifier.testTag("automation.revoke.confirm"),
                ) { Text(stringResource(R.string.automation_revoke), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { revoking = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    viewModel.automationEditTokenDrafts.current?.let { draft ->
        EditTokenDialog(
            viewModel, draft, scripts, servers,
            onDismiss = { viewModel.closeAutomationEditToken(draft) },
        )
    }
    viewModel.pendingAutomationGrantScope?.let { pending ->
        val scriptName = scripts.find { it.id == grants.find { it.id == pending.grantId }?.scriptId }?.name
            ?: stringResource(R.string.automation_grant_missing_script)
        SensitiveActionDialog(
            viewModel = viewModel,
            key = "automation.widen.${pending.generation}",
            title = R.string.automation_widen_authenticate,
            question = stringResource(R.string.automation_widen_question, scriptName, hostNames(pending.serverIds, servers)),
            biometricSubtitle = R.string.confirm_it_s_you,
            noScreenLockText = R.string.automation_widen_no_screen_lock,
            onCancel = viewModel::cancelPendingAutomationGrantScope,
            onAuthenticated = viewModel::confirmPendingAutomationGrantScope,
            confirmTag = "automation.edit.widen.confirm",
        )
    }
}

/** The hosts of [ids] by name, in [servers]' order; ids no longer saved are left out. */
private fun hostNames(ids: Collection<Int>, servers: List<ServerEntity>): String =
    servers.filter { it.id in ids }.joinToString(", ") { it.name }

/**
 * One token: what it runs where, whether its runs show a notification, and its uses, newest first,
 * each opening the run it started.
 */
@Composable
private fun GrantCard(
    viewModel: AppViewModel,
    grant: AutomationGrantEntity,
    scripts: List<QuickScriptEntity>,
    servers: List<ServerEntity>,
    onRevoke: () -> Unit,
    onEdit: () -> Unit,
) {
    val script = scripts.find { it.id == grant.scriptId }
    val uses by remember(grant.id) { viewModel.automationUses(grant.id) }.collectAsStateWithLifecycle(emptyList())
    var showUses by rememberSaveable(grant.id) { mutableStateOf(false) }
    var shown by rememberSaveable(grant.id) { mutableIntStateOf(USES_SHOWN) }
    OmniCard(modifier = Modifier.fillMaxWidth().testTag("automation.grant.${grant.id}")) {
        Row(modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(grant.label, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    stringResource(
                        R.string.automation_grant_runs,
                        script?.name ?: stringResource(R.string.automation_grant_missing_script),
                        hostNames(Automation.parseServerIds(grant.serverIds), servers),
                    ),
                    fontSize = 12.sp,
                )
                val made = formatShortDateTime(grant.createdAt)
                Text(
                    grant.lastUsedAt?.let { stringResource(R.string.automation_grant_used, made, formatShortDateTime(it)) }
                        ?: stringResource(R.string.automation_grant_never_used, made),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            var menu by remember { mutableStateOf(false) }
            Box {
                MoreIconButton("automation.grant.${grant.id}.more", stringResource(R.string.more_actions_for, grant.label)) { menu = true }
                ActionMenu(
                    expanded = menu,
                    groups = listOf(
                        MenuGroup(null, listOf(
                            MenuAction(
                                label = stringResource(R.string.automation_edit_token),
                                testTag = "automation.grant.${grant.id}.edit",
                                onClick = onEdit,
                            ),
                        )),
                        MenuGroup(R.string.run_notify_title, RunNotify.ALL.map { choice ->
                            val label = when (choice) {
                                RunNotify.OFF -> stringResource(R.string.run_notify_off)
                                RunNotify.ALWAYS -> stringResource(R.string.run_notify_always)
                                else -> stringResource(R.string.run_notify_failures)
                            }
                            MenuAction(
                                label = if (choice == RunNotify.of(grant.notify)) stringResource(R.string.run_notify_current, label) else label,
                                testTag = "automation.grant.${grant.id}.notify.$choice",
                                onClick = { viewModel.saveAutomationNotify(grant.id, choice) },
                            )
                        }),
                        MenuGroup(R.string.action_group_remove, listOf(
                            MenuAction(
                                label = stringResource(R.string.automation_revoke),
                                testTag = "automation.grant.${grant.id}.revoke",
                                destructive = true,
                                onClick = onRevoke,
                            ),
                        )),
                    ),
                    onDismiss = { menu = false },
                )
            }
        }
        Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = { showUses = !showUses },
                modifier = Modifier.testTag("automation.grant.${grant.id}.uses"),
            ) {
                Text(if (showUses) stringResource(R.string.automation_uses_hide) else stringResource(R.string.automation_uses_show, uses.size))
            }
            if (showUses) {
                if (uses.isEmpty()) {
                    Text(stringResource(R.string.automation_no_uses), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                uses.take(shown).forEach { use ->
                    TokenUseRow(
                        at = use.at,
                        outcome = use.outcome,
                        detail = use.detail,
                        runKey = use.runKey,
                        onOpenRun = viewModel::openFleetRun,
                        tag = "automation.use.${use.id}",
                    )
                }
                if (uses.size > shown) {
                    TextButton(onClick = { shown += USES_MORE }, modifier = Modifier.testTag("automation.grant.${grant.id}.uses.more")) {
                        Text(stringResource(R.string.automation_uses_more))
                    }
                }
            }
        }
    }
}

/** Uses listed when a token's history opens, and how many more each "Show more" adds. */
private const val USES_SHOWN = 20
private const val USES_MORE = 50

/**
 * Changes an existing token's scope — its name and the hosts it may run on — in place, so
 * whoever holds the token keeps working on the new hosts (owner, 2026-12-12). The script it
 * runs does not change here: revoking and making a new token is the path to a different script.
 * Adding a host asks for App Lock or the screen lock again (the ViewModel stages that check);
 * narrowing, keeping the same hosts, or only renaming applies at once.
 */
@Composable
private fun EditTokenDialog(
    viewModel: AppViewModel,
    draft: AutomationEditTokenDraft,
    scripts: List<QuickScriptEntity>,
    servers: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    // The draft's own state (see AutomationEditTokenDraft): rotation — or leaving
    // this screen while its save is in flight — finds the same edits, saving flag
    // and outcome showing, instead of a dialog repeated from the saved grant.
    var label by draft.labelState
    val hostIds = draft.hostIds
    val grant = draft.initialGrant
    val script = scripts.find { it.id == grant.scriptId }
    val changed = draft.changed
    val canSave = label.isNotBlank() && hostIds.isNotEmpty() && changed && !draft.saving

    AlertDialog(
        onDismissRequest = { if (!draft.saving) onDismiss() },
        title = { Text(stringResource(R.string.automation_edit_token)) },
        text = {
            Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                draft.errorText?.let { message ->
                    Text(
                        message,
                        fontSize = 12.sp,
                        color = OmniTheme.status.error,
                        modifier = Modifier.testTag("automation.edit.error"),
                    )
                }
                Text(
                    stringResource(
                        R.string.automation_grant_runs,
                        script?.name ?: stringResource(R.string.automation_grant_missing_script),
                        hostNames(hostIds, servers),
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(stringResource(R.string.automation_edit_script_note), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(60) },
                    label = { Text(stringResource(R.string.automation_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("automation.edit.label"),
                )
                HostPickerField(
                    label = stringResource(R.string.automation_hosts),
                    servers = servers,
                    selectedIds = hostIds.toSet(),
                    onToggle = { id -> if (!hostIds.remove(id)) hostIds.add(id) },
                    modifier = Modifier.testTag("automation.edit.hosts"),
                )
                if (hostIds.isEmpty()) {
                    Text(stringResource(R.string.automation_pick_hosts), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            if (draft.saving) {
                TextButton(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.testTag("automation.edit.save"),
                ) {
                    CircularProgressIndicator(Modifier.height(18.dp))
                    Spacer(Modifier.padding(horizontal = 4.dp))
                    Text(stringResource(R.string.saving))
                }
            } else {
                TextButton(
                    onClick = {
                        // Stays open in its saving state until the ViewModel reports
                        // the outcome: applied or staged-for-reauthentication drops
                        // this draft (the re-authentication prompt then takes over,
                        // as before); a refusal leaves the reason showing here.
                        viewModel.updateAutomationGrantScope(grant.id, hostIds.toList(), label)
                    },
                    enabled = canSave,
                    modifier = Modifier.testTag("automation.edit.save"),
                ) { Text(stringResource(R.string.save)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !draft.saving) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/**
 * Picks the script and hosts for a new token. The script must be one automation can run; the
 * token is made only after App Lock or the phone's screen lock.
 */
@Composable
private fun NewTokenDialog(
    viewModel: AppViewModel,
    draft: AutomationNewTokenDraft,
    scripts: List<QuickScriptEntity>,
    servers: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    // The draft's own state (see AutomationNewTokenDraft), authenticating included:
    // rotation rebuilds this dialog — and its re-authentication prompt — as they were.
    var label by draft.labelState
    var scriptId by draft.scriptIdState
    val hostIds = draft.hostIds
    var picking by remember { mutableStateOf(false) }
    var authenticating by draft.authenticatingState
    val script = scriptId?.let { id -> scripts.find { it.id == id } }
    val problem = viewModel.automationProblem(script)
    val hosts = hostNames(hostIds, servers)
    val canMake = problem == null && hostIds.isNotEmpty() && label.isNotBlank()

    AlertDialog(
        onDismissRequest = { if (!authenticating) onDismiss() },
        title = { Text(stringResource(R.string.automation_new_token)) },
        text = {
            Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                draft.errorText?.let { message ->
                    Text(
                        message,
                        fontSize = 12.sp,
                        color = OmniTheme.status.error,
                        modifier = Modifier.testTag("automation.new.error"),
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(60) },
                    label = { Text(stringResource(R.string.automation_label)) },
                    placeholder = { Text(stringResource(R.string.automation_label_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("automation.new.label"),
                )
                ScriptChoiceField(
                    label = stringResource(R.string.automation_script),
                    choice = script?.let { "${it.emoji} ${it.name}" } ?: stringResource(R.string.automation_pick_script),
                    error = problem?.takeIf { script != null },
                    tag = "automation.new.script",
                    onClick = { picking = true },
                )
                HostPickerField(
                    label = stringResource(R.string.automation_hosts),
                    servers = servers,
                    selectedIds = hostIds.toSet(),
                    onToggle = { id -> if (!hostIds.remove(id)) hostIds.add(id) },
                    modifier = Modifier.testTag("automation.new.hosts"),
                )
                if (hostIds.isEmpty()) {
                    Text(stringResource(R.string.automation_pick_hosts), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { authenticating = true },
                enabled = canMake,
                modifier = Modifier.testTag("automation.new.make"),
            ) { Text(stringResource(R.string.automation_make)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !authenticating) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
    if (picking) {
        SortedScriptPickerDialog(
            title = stringResource(R.string.automation_pick_script),
            scripts = scripts,
            emptyText = stringResource(R.string.no_scripts_saved_yet),
            onPickScriptId = { scriptId = it },
            onDismiss = { picking = false },
        )
    }
    if (authenticating && script != null) {
        SensitiveActionDialog(
            viewModel = viewModel,
            key = Triple(script.id, hostIds.toList(), label),
            title = R.string.automation_authenticate,
            question = stringResource(R.string.automation_make_question, script.name, hosts),
            biometricSubtitle = R.string.confirm_it_s_you,
            noScreenLockText = R.string.automation_no_screen_lock,
            onCancel = { authenticating = false },
            onAuthenticated = {
                authenticating = false
                // The ViewModel puts the token in its shown-once slot and drops this
                // draft when the insert lands, whichever way the screen meanwhile turns.
                viewModel.createAutomationGrant(script.id, hostIds.toList(), label)
            },
            confirmTag = "automation.new.confirm",
        )
    }
}

/**
 * The new token, once: copied as sensitive text, which the clipboard forgets after a minute, on
 * the app's own scope so that happens after this screen has closed too.
 */
@Composable
internal fun TokenShownOnceDialog(token: String, onDone: () -> Unit, onceText: String = stringResource(R.string.automation_token_once), tag: String = "automation.token") {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.automation_token_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(onceText, fontSize = 13.sp)
                SelectionContainer {
                    Text(token, fontFamily = OmniFonts.mono, fontSize = 14.sp, modifier = Modifier.testTag(tag))
                }
                if (copied) {
                    Text(stringResource(R.string.automation_token_copied), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { copySensitiveClipboard(context.applicationContext, TerminalSessionManager.scope, "OmniTerm token", token); copied = true },
                modifier = Modifier.testTag("$tag.copy"),
            ) { Text(stringResource(R.string.copy)) }
        },
        dismissButton = {
            TextButton(onClick = onDone, modifier = Modifier.testTag("$tag.done")) { Text(stringResource(R.string.done)) }
        },
    )
}

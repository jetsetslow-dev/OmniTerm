package com.jetsetslow.omniterm.ui

import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.data.generateVariablesTf
import com.jetsetslow.omniterm.data.parsePlaybookYaml
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// ── Shared bits ──

/**
 * The run output dialog: busy spinner while streaming, then the captured output to read/close.
 * Rendered once by InfraScreen (all of its sections), not by the views that start a run.
 */
@Composable
internal fun AutomationRunDialog(viewModel: AppViewModel, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(viewModel.automationRunTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (viewModel.automationBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.height(18.dp))
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        Text(stringResource(R.string.automation_running), fontSize = 13.sp)
                    }
                }
                // StreamOutputBox tail-follows as output arrives (unless scrolled up
                // to read), like every other streamed-output surface.
                StreamOutputBox(
                    text = viewModel.automationOutput,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .testTag("automation.run.output"),
                    placeholder = "…",
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        },
    )
}

/**
 * The visible trace of a run whose dialog was closed (or whose screen was left) while it
 * continues in the view model: its title with a spinner, tappable to reopen the output.
 * The dialog itself follows `viewModel.automationOutputVisible`, so it reappears after
 * rotation or a section switch instead of stranding a still-running run.
 */
@Composable
internal fun AutomationBusyBanner(viewModel: AppViewModel) {
    if (viewModel.automationBusy && !viewModel.automationOutputVisible) {
        val bannerTitle = viewModel.automationRunTitle.ifBlank { stringResource(R.string.automation_running) }
        // One merged clickable: its label is the banner's own words (onClickLabel), so
        // TalkBack stops once here. A separate non-merging semantics node with the same
        // text as the child announced the banner twice.
        Row(
            Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = bannerTitle) { viewModel.showAutomationOutput() }
                .padding(vertical = 4.dp)
                .testTag("automation.run.banner"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.height(18.dp))
            Spacer(Modifier.padding(horizontal = 4.dp))
            Text(
                bannerTitle,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** A refused second run attempt's notice, on its own — never inside the winner's dialog. */
@Composable
internal fun AutomationAlreadyRunningNotice(viewModel: AppViewModel) {
    viewModel.automationAlreadyRunningNotice?.let { notice ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                notice,
                fontSize = 13.sp,
                color = OmniTheme.status.warn,
                modifier = Modifier.weight(1f).testTag("automation.run.alreadyRunning"),
            )
            TextButton(onClick = viewModel::dismissAutomationAlreadyRunningNotice) {
                Text(stringResource(R.string.dismiss))
            }
        }
    }
}

/** A saved-host dropdown (control host pickers), in the Fleet schedules pattern. */
@Composable
private fun ControlHostPicker(
    hosts: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    selectedId: Int?,
    onPick: (ServerEntity) -> Unit,
    testTag: String,
    errorText: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    val selected = hosts.firstOrNull { it.id == selectedId }
    Column(Modifier.fillMaxWidth()) {
        Box {
            OutlinedButton(
                onClick = { open = true },
                modifier = Modifier.fillMaxWidth().testTag(testTag),
            ) {
                Text(
                    selected?.name ?: stringResource(R.string.automation_pick_control_host),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
            }
            OverflowDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                hosts.forEach { host ->
                    DropdownMenuItem(
                        text = { Text("${host.name} (${HostDisplay.userAtHost(host, profiles)}:${host.port})") },
                        onClick = {
                            onPick(host)
                            open = false
                        },
                        modifier = Modifier.testTag("$testTag.host.${host.id}"),
                    )
                }
            }
        }
        if (errorText != null) {
            Text(errorText, fontSize = 12.sp, color = OmniTheme.status.error)
        }
    }
}

/** Clears a stale control-host selection if that host was deleted while an editor is open. */
@Composable
private fun ClearStaleControlHostSelection(hosts: List<ServerEntity>, controlHostId: Int?, onClear: () -> Unit) {
    SafeLaunchedEffect(controlHostId, hosts) {
        val id = controlHostId
        if (id != null && hosts.none { it.id == id }) onClear()
    }
}

/** The name and control-host fields both automation editors show (setup/config tab, and Ansible raw mode). */
@Composable
private fun AutomationNameAndControlFields(
    name: String,
    onNameChange: (String) -> Unit,
    nameEnabled: Boolean,
    controlHostId: Int?,
    onControlPick: (ServerEntity) -> Unit,
    hosts: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    testTagPrefix: String,
    saveAttempted: Boolean,
    nameRequiredText: String,
    controlRequiredText: String,
) {
    AutomationNameField(
        name, onNameChange, "$testTagPrefix.name", enabled = nameEnabled,
        isError = saveAttempted && name.isBlank(),
        supportingText = if (saveAttempted && name.isBlank()) nameRequiredText else null,
    )
    Text(stringResource(R.string.automation_control_host), fontWeight = FontWeight.Bold, fontSize = 13.sp)
    ControlHostPicker(
        hosts, profiles, controlHostId, onControlPick, "$testTagPrefix.control",
        errorText = if (saveAttempted && controlHostId == null) controlRequiredText else null,
    )
}

/** Dismisses a full-screen code editor shown from a dialog that is going away. */
@Composable
private fun DismissFullScreenEditorOnDispose(host: FullScreenEditorHost, isShowing: () -> Boolean) {
    DisposableEffect(host) {
        onDispose { if (isShowing()) host.dismiss() }
    }
}

/**
 * Opens the code in the shared full-screen editor, hosted above the scaffold like the Compose
 * builder's raw editor. Edits write straight through [onValueChange]; Save/Discard only close it.
 * [getValue] reads the caller's state at show time, so the stored content never goes stale.
 */
private fun showAutomationFullScreenEditor(
    host: FullScreenEditorHost,
    title: String,
    language: CodeLanguage,
    getValue: () -> String,
    onValueChange: (String) -> Unit,
    onClosed: () -> Unit,
) {
    host.show {
        FullScreenCodeEditor(
            title = title,
            value = getValue(),
            onValueChange = onValueChange,
            onClose = { onClosed(); host.dismiss() },
            onSave = { onClosed(); host.dismiss() },
            dirty = false,
            canSave = true,
            saveLabel = stringResource(R.string.done),
            language = language,
        )
    }
}

/** A bounded code editor with a full-screen expand button, for the editors' raw/main.tf areas. */
@Composable
private fun AutomationCodeEditorArea(
    value: String,
    onValueChange: (String) -> Unit,
    language: CodeLanguage,
    testTag: String,
    fullscreenTestTag: String,
    onFullScreen: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = onFullScreen, modifier = Modifier.testTag(fullscreenTestTag)) {
                Icon(Icons.Filled.Fullscreen, contentDescription = stringResource(R.string.edit_full_screen))
            }
        }
        CodeEditor(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 320.dp).testTag(testTag),
            language = language,
        )
    }
}

/** Every `var.<name>` a Terraform main.tf refers to. Pure for unit-testing. */
internal fun terraformVarReferences(mainTf: String): Set<String> =
    Regex("""\bvar\.([A-Za-z_][A-Za-z0-9_]*)""").findAll(mainTf).map { it.groupValues[1] }.toSet()

// ── Ansible playbooks ──

/** The Add button heading both automation lists (playbooks and Terraform configs). */
@Composable
private fun AutomationAddRow(testTag: String, @androidx.annotation.StringRes labelRes: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(onClick = onClick, modifier = Modifier.testTag(testTag)) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text(stringResource(labelRes))
        }
    }
}

@Composable
fun AnsiblePlaybooksView(viewModel: AppViewModel, host: ServerEntity) {
    val allPlaybooks by viewModel.ansiblePlaybooks.collectAsStateWithLifecycle()
    // Infrastructure is host-scoped: this tab manages the playbooks that run from the
    // selected host (their targets can still span every saved host).
    val playbooks = allPlaybooks.filter { it.controlHostId == host.id }
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val hosts = servers.filter { it.id > 0 }
    // The run and delete confirms are ViewModel-held (pendingAnsibleRunConfirm /
    // pendingAnsibleDelete): a rotation rebuilds this view around them instead of
    // vanishing mid-confirm.

    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            AutomationAddRow("automation.playbook.add", R.string.automation_new_playbook) {
                viewModel.openAnsiblePlaybookEditor(
                    AnsiblePlaybookEntity(name = "", controlHostId = host.id, rawYaml = ""),
                )
            }
        }
        if (playbooks.isEmpty()) {
            item {
            Text(
                stringResource(R.string.automation_no_playbooks, host.name),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 24.dp),
            )
            }
        } else {
            uniqueItems(playbooks, key = { it.id }) { playbook ->
                    val controlName = hosts.firstOrNull { it.id == playbook.controlHostId }?.name ?: "?"
                    OmniCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = viewModel.runningAnsiblePlaybookId != playbook.id) {
                                viewModel.openAnsiblePlaybookEditor(playbook)
                            }
                            .testTag("automation.playbook.${playbook.id}"),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(playbook.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                            Text(
                                stringResource(R.string.automation_control_host) + ": " + controlName +
                                    if (playbook.targetGroup.isNotBlank()) " · " + playbook.targetGroup else "",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ActionButtonRow(
                                listOf(MenuGroup(null, listOf(
                                    MenuAction(
                                        label = stringResource(R.string.automation_run),
                                        testTag = "automation.playbook.run.${playbook.id}",
                                        enabled = !viewModel.automationBusy,
                                        onClick = { viewModel.beginAnsibleRunConfirm(playbook, false) },
                                        ),
                                    MenuAction(
                                        label = stringResource(R.string.automation_check_mode),
                                        testTag = "automation.playbook.check.${playbook.id}",
                                        enabled = !viewModel.automationBusy,
                                        onClick = { viewModel.beginAnsibleRunConfirm(playbook, true) },
                                    ),
                                    MenuAction(
                                        label = stringResource(R.string.edit),
                                        testTag = "automation.playbook.edit.${playbook.id}",
                                        enabled = viewModel.runningAnsiblePlaybookId != playbook.id,
                                        onClick = { viewModel.openAnsiblePlaybookEditor(playbook) },
                                    ),
                                    MenuAction(
                                        label = stringResource(R.string.delete),
                                        testTag = "automation.playbook.delete.${playbook.id}",
                                        destructive = true,
                                        enabled = viewModel.runningAnsiblePlaybookId != playbook.id,
                                        onClick = { viewModel.beginAnsibleDelete(playbook) },
                                    ),
                                ))),
                                moreTag = "automation.playbook.actions.${playbook.id}",
                                description = stringResource(R.string.more_actions_for, playbook.name),
                            )
                        }
                    }
                }
            }
        }

    viewModel.ansiblePlaybookEditorDrafts.current?.let { draft ->
        AnsiblePlaybookEditorDialog(
            viewModel = viewModel,
            draft = draft,
            hosts = hosts,
            onDismiss = { viewModel.closeAnsiblePlaybookEditor(draft) },
        )
    }
    viewModel.pendingAnsibleRunConfirm?.let { pending ->
        val playbook = pending.playbook
        val control = hosts.firstOrNull { it.id == playbook.controlHostId }
        val targetCount = fleetHosts(servers).count {
            automationTargetMatchesGroup(playbook.targetGroup, it.groupName)
        }
        AlertDialog(
            onDismissRequest = { viewModel.cancelAnsibleRunConfirm() },
            title = { Text(playbook.name) },
            text = {
                OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (pending.checkMode) {
                        Text(
                            stringResource(R.string.automation_check_mode_no_changes),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        pluralStringResource(
                            R.plurals.automation_creds_warning,
                            targetCount,
                            targetCount,
                            control?.name ?: "?",
                        ),
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        // View-model scope, not this screen's: the confirm (and the run's
                        // dialog) must survive leaving this section or rotating the device.
                        viewModel.confirmAnsibleRunConfirm()
                    },
                    enabled = targetCount > 0,
                    modifier = Modifier.testTag("automation.playbook.run.confirm"),
                ) { Text(stringResource(if (pending.checkMode) R.string.automation_run_check else R.string.automation_run)) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelAnsibleRunConfirm() }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    viewModel.pendingAnsibleDelete?.let { playbook ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelAnsibleDelete() },
            title = { Text(stringResource(R.string.automation_delete_confirm, playbook.name)) },
            text = viewModel.ansibleDeleteError?.let { message ->
                {
                    Text(
                        message,
                        fontSize = 13.sp,
                        color = OmniTheme.status.error,
                        modifier = Modifier.testTag("automation.playbook.delete.error").verticalScrollWithIndicators(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                // Runs in ViewModel scope: a refusal (its run is in flight) stays in this
                // dialog with the reason, across rotation.
                TextButton(
                    onClick = { viewModel.confirmAnsibleDelete() },
                    modifier = Modifier.testTag("automation.playbook.delete.confirm"),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelAnsibleDelete() }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AnsiblePlaybookEditorDialog(
    viewModel: AppViewModel,
    draft: AnsiblePlaybookDraft,
    hosts: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    // Every field below is the draft's own state (see AnsiblePlaybookDraft): rotation
    // rebuilds this dialog around the same draft instead of starting it empty.
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    var name by draft.nameState
    var controlHostId by draft.controlHostIdState
    var group by draft.groupState
    var become by draft.becomeState
    var becomeUser by draft.becomeUserState
    val tasks = draft.tasks
    var rawText by draft.rawTextState
    var rawMode by draft.rawModeState
    var parseNote by draft.parseNoteState
    var pickingGroup by remember { mutableStateOf(false) }
    var saving by draft.savingState
    var errorText by draft.errorTextState
    var saveAttempted by draft.saveAttemptedState
    var focusNewTaskIndex by draft.focusNewTaskIndexState
    val newTaskBringIntoView = remember { BringIntoViewRequester() }
    var activeTab by draft.activeTabState
    val expandedTasks = draft.expandedTasks
    val moduleConfirm = rememberConfirm()
    val fullScreenEditorHost = LocalFullScreenEditorHost.current
    var rawFullScreen by draft.rawFullscreenState
    DismissFullScreenEditorOnDispose(fullScreenEditorHost) { rawFullScreen }

    fun currentForm() = PlaybookForm(name, group, become, becomeUser, tasks.toList())

    fun moveTask(from: Int, to: Int) {
        if (from !in tasks.indices || to !in tasks.indices) return
        val movedTask = tasks.removeAt(from)
        val movedExpanded = if (from in expandedTasks.indices) expandedTasks.removeAt(from) else false
        tasks.add(to, movedTask)
        if (to in 0..expandedTasks.size) expandedTasks.add(to, movedExpanded)
        focusNewTaskIndex = -1
    }
    // The draft remembers what it opened from, so the discard question still diffs
    // against the saved values after a rotation, not against mid-edit ones.
    val hasChanges: () -> Boolean = { draft.hasChanges() }
    ClearStaleControlHostSelection(hosts, controlHostId) { controlHostId = null }
    // In raw mode the YAML's own name is the name a save would store (the name field
    // is disabled there), so validation counts that name — a new playbook written
    // raw-first has a blank disabled field but a named YAML, and must be saveable.
    val effectiveName = remember(rawMode, rawText, name) {
        ansibleEffectivePlaybookName(rawMode, name, rawText)
    }
    // Problems follow the host editor: nothing is marked until Save is pressed
    // (saveAttempted), then every problem shows at once and clears as it is fixed.
    // In raw mode only the name/control-host problems apply, as before the shell swap.
    val nameRequiredText = stringResource(R.string.automation_name_required)
    val controlRequiredText = stringResource(R.string.automation_control_host_required)
    val becomeUserRequiredText = stringResource(R.string.automation_become_user_required)
    val noTasksText = stringResource(R.string.automation_no_tasks)
    val allTaskProblems = ansibleTasksProblems(tasks.toList())
    // Problems per tab (0 Setup, 1 Tasks), marked only once a save was attempted, as in slice 3.
    val setupProblemCount = (if (effectiveName.isBlank()) 1 else 0) +
        (if (controlHostId == null) 1 else 0) +
        if (!rawMode && become && becomeUser.isBlank()) 1 else 0
    val tasksProblemCount = (if (!rawMode && tasks.isEmpty()) 1 else 0) +
        if (rawMode) 0 else allTaskProblems.sumOf { it.size }
    val flaggedTabs = buildSet {
        if (saveAttempted && setupProblemCount > 0) add(0)
        if (saveAttempted && tasksProblemCount > 0) add(1)
    }
    val playbookYamlTitle = stringResource(R.string.automation_playbook_yaml)
    val levelProblems = buildList<String> {
        if (effectiveName.isBlank()) add(nameRequiredText)
        if (controlHostId == null) add(controlRequiredText)
        if (!rawMode) {
            if (become && becomeUser.isBlank()) add(becomeUserRequiredText)
            if (tasks.isEmpty()) add(noTasksText)
        }
    }
    val totalProblems = levelProblems.size + if (rawMode) 0 else allTaskProblems.sumOf { it.size }
    val problemsSummary = pluralStringResource(
        R.plurals.automation_problems_to_fix, totalProblems, totalProblems,
    )

    fun savePlaybook() {
        if (saving) return
        saveAttempted = true
        errorText = null
        if (totalProblems > 0) {
            // Open the first tab with a problem, so the reason is on screen at once.
            if (!rawMode) activeTab = if (setupProblemCount > 0) 0 else 1
            return
        }
        val hostId = controlHostId ?: return
        // Raw YAML is authoritative in raw mode: derive the stored name/group
        // from it so the entity can never describe a different run than the
        // YAML Ansible receives.
        val (saveName, saveGroup) = if (rawMode) {
            val reparsed = parsePlaybookYaml(rawText)
            reparsed.form.name.ifBlank { name } to reparsed.form.group
        } else {
            name to group
        }
        val yaml = if (rawMode) rawText else generatePlaybookYaml(currentForm())
        // In view-model scope (see launchAnsiblePlaybookSave): this screen's scope
        // would cancel the write on rotation, mid-save.
        viewModel.launchAnsiblePlaybookSave(draft, saveName, hostId, saveGroup, yaml)
    }

    EditorDialog(
        title = stringResource(
            if (draft.entityId > 0) R.string.automation_edit_playbook else R.string.automation_new_playbook,
        ),
        hasChanges = hasChanges,
        saving = saving,
        onClose = onDismiss,
        actions = {
            EditorActionBar(
                onCancel = onDismiss,
                onSave = { savePlaybook() },
                saveLabel = stringResource(R.string.save),
                saving = saving,
                savingLabel = stringResource(R.string.saving),
                saveTag = "automation.playbook.save",
            )
        },
        content = {
            Column(
                Modifier.verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // The Form/Raw choice comes first: everything below it is that mode's editor.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !rawMode,
                        onClick = {
                            if (rawMode) {
                                val reparsed = parsePlaybookYaml(rawText)
                                if (reparsed.complete) {
                                    name = reparsed.form.name.ifBlank { name }
                                    group = reparsed.form.group
                                    become = reparsed.form.become
                                    becomeUser = reparsed.form.becomeUser
                                    tasks.clear()
                                    tasks.addAll(reparsed.form.tasks)
                                    expandedTasks.clear()
                                    expandedTasks.addAll(
                                        ansibleTasksProblems(reparsed.form.tasks).map { it.isNotEmpty() },
                                    )
                                    parseNote = false
                                    rawMode = false
                                } else {
                                    parseNote = true
                                }
                            }
                        },
                        label = { Text(stringResource(R.string.automation_visual)) },
                        modifier = Modifier.testTag("automation.playbook.modeVisual"),
                    )
                    FilterChip(
                        selected = rawMode,
                        onClick = {
                            if (!rawMode) rawText = generatePlaybookYaml(currentForm())
                            rawMode = true
                        },
                        label = { Text(stringResource(R.string.automation_raw)) },
                        modifier = Modifier.testTag("automation.playbook.modeRaw"),
                    )
                }
                (errorText ?: problemsSummary.takeIf { saveAttempted && totalProblems > 0 })?.let {
                    Text(
                        it,
                        color = OmniTheme.status.error,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("automation.playbook.problems"),
                    )
                }
                if (parseNote) {
                    Text(
                        stringResource(R.string.automation_raw_incomplete),
                        fontSize = 12.sp,
                        color = OmniTheme.status.warn,
                        modifier = Modifier.testTag("automation.playbook.parseNote"),
                    )
                }
                if (rawMode) {
                    AutomationNameAndControlFields(
                        name = effectiveName, onNameChange = { name = it }, nameEnabled = false,
                        controlHostId = controlHostId, onControlPick = { controlHostId = it.id },
                        hosts = hosts, profiles = profiles, testTagPrefix = "automation.playbook",
                        saveAttempted = saveAttempted,
                        nameRequiredText = nameRequiredText, controlRequiredText = controlRequiredText,
                    )
                    AutomationCodeEditorArea(
                        value = rawText,
                        onValueChange = { rawText = it },
                        language = CodeLanguage.YAML,
                        testTag = "automation.playbook.raw",
                        fullscreenTestTag = "automation.playbook.raw.fullscreen",
                        onFullScreen = {
                            rawFullScreen = true
                            showAutomationFullScreenEditor(
                                fullScreenEditorHost, playbookYamlTitle, CodeLanguage.YAML,
                                getValue = { rawText }, onValueChange = { rawText = it },
                                onClosed = { rawFullScreen = false },
                            )
                        },
                    )
                } else {
                    val pages = rememberEditorPages(activeTab, 2) { activeTab = it }
                    EditorTabRow(
                        pages,
                        labels = listOf(
                            stringResource(R.string.automation_setup),
                            stringResource(R.string.automation_tasks),
                        ),
                        flagged = flaggedTabs,
                        tags = listOf(
                            "automation.playbook.tab.setup",
                            "automation.playbook.tab.tasks",
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    EditorPager(pages, spacing = 10.dp) { tab ->
                        if (tab == 0) {
                            AutomationNameAndControlFields(
                                name = name, onNameChange = { name = it }, nameEnabled = true,
                                controlHostId = controlHostId, onControlPick = { controlHostId = it.id },
                                hosts = hosts, profiles = profiles, testTagPrefix = "automation.playbook",
                                saveAttempted = saveAttempted,
                                nameRequiredText = nameRequiredText, controlRequiredText = controlRequiredText,
                            )
                            Text(stringResource(R.string.automation_target_group), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Box {
                                OutlinedTextField(
                                    value = group,
                                    onValueChange = { group = it },
                                    placeholder = { Text(stringResource(R.string.automation_all_fleet_hosts)) },
                                    singleLine = true,
                                    trailingIcon = {
                                        IconButton(onClick = { pickingGroup = true }) {
                                            Icon(
                                                Icons.Filled.ArrowDropDown,
                                                contentDescription = stringResource(R.string.pick_existing_group),
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("automation.playbook.group"),
                                )
                                OverflowDropdownMenu(expanded = pickingGroup, onDismissRequest = { pickingGroup = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.automation_all_fleet_hosts)) },
                                        onClick = {
                                            group = ""
                                            pickingGroup = false
                                        },
                                    )
                                    val targetGroups = (
                                        hosts.mapNotNull { it.groupName?.takeIf { candidate -> candidate.isNotBlank() } } +
                                            listOfNotNull(group.takeIf { it.isNotBlank() })
                                        ).distinct().sorted()
                                    targetGroups.forEach { candidate ->
                                        DropdownMenuItem(
                                            text = { Text(candidate) },
                                            onClick = {
                                                group = candidate
                                                pickingGroup = false
                                            },
                                        )
                                    }
                                }
                            }
                            Text(
                                stringResource(R.string.automation_target_group_hint),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            CheckboxRow(
                                checked = become,
                                onCheckedChange = { become = it },
                                label = stringResource(R.string.automation_become),
                                fontSize = 13.sp,
                            )
                            if (become) {
                                OutlinedTextField(
                                    value = becomeUser,
                                    onValueChange = { becomeUser = it },
                                    label = { Text(stringResource(R.string.automation_become_user)) },
                                    singleLine = true,
                                    isError = saveAttempted && becomeUser.isBlank(),
                                    supportingText = if (saveAttempted && becomeUser.isBlank()) {
                                        ({ Text(becomeUserRequiredText) })
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("automation.playbook.becomeUser"),
                                )
                            }
                        } else {
                            Text(stringResource(R.string.automation_tasks), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            OutlinedButton(
                                onClick = {
                                    tasks += AnsibleTask.Shell("", "")
                                    expandedTasks += true
                                    focusNewTaskIndex = tasks.lastIndex
                                },
                                modifier = Modifier.testTag("automation.playbook.addTask"),
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Text(stringResource(R.string.automation_add_task))
                            }
                            if (tasks.isEmpty()) {
                                Text(
                                    noTasksText,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            tasks.forEachIndexed { index, task ->
                                TaskEditorRow(
                                    task = task,
                                    index = index,
                                    expanded = expandedTasks.getOrElse(index) { false },
                                    onExpandedChange = { value ->
                                        if (index in expandedTasks.indices) expandedTasks[index] = value
                                    },
                                    onChange = { tasks[index] = it },
                                    onRemove = {
                                        tasks.removeAt(index)
                                        if (index in expandedTasks.indices) expandedTasks.removeAt(index)
                                        focusNewTaskIndex = -1
                                    },
                                    onMoveUp = if (index > 0) ({ moveTask(index, index - 1) }) else null,
                                    onMoveDown = if (index < tasks.lastIndex) ({ moveTask(index, index + 1) }) else null,
                                    confirm = moduleConfirm,
                                    testTagPrefix = "automation.playbook.task.$index",
                                    problems = allTaskProblems[index],
                                    showProblems = saveAttempted,
                                    bringIntoViewRequester = if (index == focusNewTaskIndex) newTaskBringIntoView else null,
                                )
                            }
                        }
                    }
                }
            }
        },
    )
    ConfirmHost(moduleConfirm)
}

/** States the visual task form accepts (anything else only fails remotely, after the run). */
private val SERVICE_STATES = setOf("started", "stopped", "restarted", "reloaded")
private val PACKAGE_STATES = setOf("present", "absent", "latest")

/** The name field both automation editors share (label, one line, full width). */
@Composable
private fun AutomationNameField(
    value: String,
    onValueChange: (String) -> Unit,
    testTag: String,
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(R.string.automation_name)) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        supportingText = supportingText?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth().testTag(testTag),
    )
}

/** The name-plus-state field pair the service and package task editors share. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutomationNamedStateFields(
    firstValue: String,
    firstLabel: String,
    onFirst: (String) -> Unit,
    stateValue: String,
    onState: (String) -> Unit,
    validStates: Set<String>,
    firstTestTag: String? = null,
    firstError: String? = null,
    stateError: String? = null,
    stateTestTagPrefix: String? = null,
) {
    OutlinedTextField(
        value = firstValue,
        onValueChange = onFirst,
        label = { Text(firstLabel) },
        singleLine = true,
        isError = firstError != null,
        supportingText = firstError?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth().then(if (firstTestTag != null) Modifier.testTag(firstTestTag) else Modifier),
    )
    Text(stringResource(R.string.automation_task_state), fontWeight = FontWeight.Bold, fontSize = 13.sp)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        validStates.forEach { candidate ->
            FilterChip(
                selected = stateValue.equals(candidate, ignoreCase = true),
                onClick = { onState(candidate) },
                label = { Text(candidate) },
                modifier = stateTestTagPrefix?.let { Modifier.testTag("$it.$candidate") } ?: Modifier,
            )
        }
    }
    if (stateError != null) {
        Text(stateError, fontSize = 12.sp, color = OmniTheme.status.error)
    }
}

/**
 * Whether a host belongs to a playbook's target group, the same rule the runner applies: a blank
 * group — or the literal "all" a saved playbook may still carry — targets every host.
 */
internal fun automationTargetMatchesGroup(targetGroup: String, groupName: String?): Boolean =
    targetGroup.isBlank() || targetGroup == "all" || groupName == targetGroup

/**
 * The name a playbook save would store, as the editor's validation counts it: in raw
 * mode the YAML is authoritative (the name field is disabled there, and a new
 * playbook written raw-first never filled it), so its parsed name is the name;
 * in visual mode it is the form's field.
 */
internal fun ansibleEffectivePlaybookName(rawMode: Boolean, stateName: String, rawText: String): String =
    if (rawMode) parsePlaybookYaml(rawText).form.name else stateName

/** One field of a visual task that cannot be saved as it stands. */
internal enum class TaskProblem { NAME, DUPLICATE_NAME, COMMAND, DEST, CONTENT, FIRST, STATE }

/**
 * Every reason one visual task cannot be saved, in field order: the single source the
 * dialog's problem count and the row's field errors both read. FIRST is the service or
 * package name field; STATE is an out-of-list state a parsed task can still carry.
 */
private fun ansibleTaskProblems(task: AnsibleTask): List<TaskProblem> = buildList {
    if (task.name.isBlank()) add(TaskProblem.NAME)
    when (task) {
        is AnsibleTask.Shell -> if (task.command.isBlank()) add(TaskProblem.COMMAND)
        is AnsibleTask.Copy -> {
            if (task.dest.isBlank()) add(TaskProblem.DEST)
            if (task.content.isBlank()) add(TaskProblem.CONTENT)
        }
        is AnsibleTask.ServiceTask -> {
            if (task.service.isBlank()) add(TaskProblem.FIRST)
            if (task.state.lowercase() !in SERVICE_STATES) add(TaskProblem.STATE)
        }
        is AnsibleTask.PackageTask -> {
            if (task.pkg.isBlank()) add(TaskProblem.FIRST)
            if (task.state.lowercase() !in PACKAGE_STATES) add(TaskProblem.STATE)
        }
    }
}

/**
 * [ansibleTaskProblems] for a whole playbook, in task order: a later task reusing an earlier
 * task's (trimmed) name also gets [TaskProblem.DUPLICATE_NAME] on its name field, so the dialog's
 * problem count — the sum of these lists — counts it. Blank names are not duplicates of each
 * other; each already carries its own NAME problem.
 */
internal fun ansibleTasksProblems(tasks: List<AnsibleTask>): List<List<TaskProblem>> {
    val seen = mutableSetOf<String>()
    return tasks.map { task ->
        val problems = ansibleTaskProblems(task).toMutableList()
        val trimmed = task.name.trim()
        if (trimmed.isNotEmpty() && !seen.add(trimmed)) problems.add(0, TaskProblem.DUPLICATE_NAME)
        problems
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskEditorRow(
    task: AnsibleTask,
    index: Int,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onChange: (AnsibleTask) -> Unit,
    onRemove: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    confirm: ConfirmController,
    testTagPrefix: String,
    problems: List<TaskProblem>,
    showProblems: Boolean,
    bringIntoViewRequester: BringIntoViewRequester? = null,
) {
    var pickingModule by remember { mutableStateOf(false) }
    val nameRequiredText = stringResource(R.string.automation_name_required)
    val duplicateNameText = stringResource(R.string.automation_duplicate_task_name)
    val commandRequiredText = stringResource(R.string.automation_task_command_required)
    val destRequiredText = stringResource(R.string.automation_task_dest_required)
    val contentRequiredText = stringResource(R.string.automation_task_content_required)
    val serviceRequiredText = stringResource(R.string.automation_task_service_required)
    val packageRequiredText = stringResource(R.string.automation_task_package_required)
    val stateInvalidText = stringResource(R.string.automation_task_state_invalid)
    val module = ansibleTaskModuleName(task)
    val moduleLabels = mapOf(
        "shell" to stringResource(R.string.automation_module_shell),
        "copy" to stringResource(R.string.automation_module_copy),
        "service" to stringResource(R.string.automation_module_service),
        "package" to stringResource(R.string.automation_module_package),
    )
    val shown = { problem: TaskProblem -> showProblems && problem in problems }
    SafeLaunchedEffect(bringIntoViewRequester) {
        bringIntoViewRequester?.bringIntoView()
    }

    fun switchModule(candidate: String) {
        pickingModule = false
        // Re-picking the current module must not wipe its fields.
        if (candidate == module) return
        val replacement = when (candidate) {
            "copy" -> AnsibleTask.Copy(task.name, "", "")
            "service" -> AnsibleTask.ServiceTask(task.name, "", "started")
            "package" -> AnsibleTask.PackageTask(task.name, "")
            else -> AnsibleTask.Shell(task.name, "")
        }
        fun applySwitch() {
            onChange(replacement)
            onExpandedChange(true)
        }
        // Switching discards the current module's settings: ask first when there are any.
        if (task.hasModuleParams()) {
            confirm.ask(
                confirm.str(R.string.automation_switch_module),
                confirm.str(
                    R.string.automation_switch_task_module,
                    task.name.ifBlank { moduleLabels[module] ?: module },
                    moduleLabels[candidate] ?: candidate,
                ),
                confirmLabel = confirm.str(R.string.automation_switch_module),
            ) { applySwitch() }
        } else {
            applySwitch()
        }
    }

    OmniCard(
        modifier = Modifier.fillMaxWidth()
            .then(if (bringIntoViewRequester != null) Modifier.bringIntoViewRequester(bringIntoViewRequester) else Modifier)
            .testTag("$testTagPrefix.card"),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable { onExpandedChange(!expanded) }
                .testTag("$testTagPrefix.header"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.automation_task_n, index + 1),
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                modifier = Modifier.padding(end = 8.dp),
            )
            Text(
                task.name.ifBlank { moduleLabels[module] ?: module },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = stringResource(
                    if (expanded) R.string.automation_collapse_task else R.string.automation_expand_task,
                    index + 1,
                ),
            )
        }
        val taskActions = buildList {
            onMoveUp?.let {
                add(MenuAction(stringResource(R.string.automation_move_task_up, index + 1), "$testTagPrefix.moveUp", icon = Icons.Filled.ArrowUpward, onClick = it))
            }
            onMoveDown?.let {
                add(MenuAction(stringResource(R.string.automation_move_task_down, index + 1), "$testTagPrefix.moveDown", icon = Icons.Filled.ArrowDownward, onClick = it))
            }
            add(
                MenuAction(
                    label = stringResource(R.string.automation_delete_task, index + 1),
                    testTag = "$testTagPrefix.delete",
                    destructive = true,
                    icon = Icons.Filled.Delete,
                ) {
                    confirm.ask(
                        confirm.str(R.string.automation_delete_task_title, index + 1),
                        confirm.str(R.string.automation_delete_task_text),
                        confirmLabel = confirm.str(R.string.delete),
                    ) { onRemove() }
                },
            )
        }
        TitledShortcuts(listOf(MenuGroup(null, taskActions)), "$testTagPrefix.more", titleWidth = 180.dp) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { pickingModule = true },
                    modifier = Modifier.fillMaxWidth().testTag("$testTagPrefix.module"),
                ) {
                    Text(
                        stringResource(R.string.automation_task_module, moduleLabels[module] ?: module),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
                }
                OverflowDropdownMenu(expanded = pickingModule, onDismissRequest = { pickingModule = false }) {
                    listOf("shell", "copy", "service", "package").forEach { candidate ->
                        DropdownMenuItem(
                            text = { Text(moduleLabels[candidate] ?: candidate) },
                            onClick = { switchModule(candidate) },
                        )
                    }
                }
            }
        }
        if (expanded) {
            OutlinedTextField(
                value = task.name,
                onValueChange = { onChange(task.copyName(it)) },
                label = { Text(stringResource(R.string.automation_task_name)) },
                singleLine = true,
                isError = shown(TaskProblem.NAME) || shown(TaskProblem.DUPLICATE_NAME),
                supportingText = when {
                    shown(TaskProblem.NAME) -> ({ Text(nameRequiredText) })
                    shown(TaskProblem.DUPLICATE_NAME) -> ({ Text(duplicateNameText) })
                    else -> null
                },
                modifier = Modifier.fillMaxWidth().testTag("$testTagPrefix.name"),
            )
            when (task) {
                is AnsibleTask.Shell -> OutlinedTextField(
                    value = task.command,
                    onValueChange = { onChange(task.copy(command = it)) },
                    label = { Text(stringResource(R.string.automation_task_command)) },
                    isError = shown(TaskProblem.COMMAND),
                    supportingText = if (shown(TaskProblem.COMMAND)) ({ Text(commandRequiredText) }) else null,
                    modifier = Modifier.fillMaxWidth().testTag("$testTagPrefix.command"),
                )
                is AnsibleTask.Copy -> {
                    OutlinedTextField(
                        value = task.dest,
                        onValueChange = { onChange(task.copy(dest = it)) },
                        label = { Text(stringResource(R.string.automation_task_dest)) },
                        singleLine = true,
                        isError = shown(TaskProblem.DEST),
                        supportingText = if (shown(TaskProblem.DEST)) ({ Text(destRequiredText) }) else null,
                        modifier = Modifier.fillMaxWidth().testTag("$testTagPrefix.dest"),
                    )
                    OutlinedTextField(
                        value = task.content,
                        onValueChange = { onChange(task.copy(content = it)) },
                        label = { Text(stringResource(R.string.automation_task_content)) },
                        isError = shown(TaskProblem.CONTENT),
                        supportingText = if (shown(TaskProblem.CONTENT)) ({ Text(contentRequiredText) }) else null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).testTag("$testTagPrefix.content"),
                    )
                }
                is AnsibleTask.ServiceTask -> AutomationNamedStateFields(
                    firstValue = task.service,
                    firstLabel = stringResource(R.string.automation_task_service),
                    onFirst = { onChange(task.copy(service = it)) },
                    stateValue = task.state,
                    onState = { onChange(task.copy(state = it)) },
                    validStates = SERVICE_STATES,
                    firstTestTag = "$testTagPrefix.service",
                    firstError = if (shown(TaskProblem.FIRST)) serviceRequiredText else null,
                    stateError = if (shown(TaskProblem.STATE)) stateInvalidText else null,
                    stateTestTagPrefix = "$testTagPrefix.state",
                )
                is AnsibleTask.PackageTask -> AutomationNamedStateFields(
                    firstValue = task.pkg,
                    firstLabel = stringResource(R.string.automation_task_package),
                    onFirst = { onChange(task.copy(pkg = it)) },
                    stateValue = task.state,
                    onState = { onChange(task.copy(state = it)) },
                    validStates = PACKAGE_STATES,
                    firstTestTag = "$testTagPrefix.package",
                    firstError = if (shown(TaskProblem.FIRST)) packageRequiredText else null,
                    stateError = if (shown(TaskProblem.STATE)) stateInvalidText else null,
                    stateTestTagPrefix = "$testTagPrefix.state",
                )
            }
        }
    }
}

private fun ansibleTaskModuleName(task: AnsibleTask): String = when (task) {
    is AnsibleTask.Shell -> "shell"
    is AnsibleTask.Copy -> "copy"
    is AnsibleTask.ServiceTask -> "service"
    is AnsibleTask.PackageTask -> "package"
}

/** Whether the module-specific fields hold anything a switch to another module would discard. */
private fun AnsibleTask.hasModuleParams(): Boolean = when (this) {
    is AnsibleTask.Shell -> command.isNotBlank()
    is AnsibleTask.Copy -> dest.isNotBlank() || content.isNotBlank()
    is AnsibleTask.ServiceTask -> service.isNotBlank() || state != "started"
    is AnsibleTask.PackageTask -> pkg.isNotBlank() || state != "present"
}

private fun AnsibleTask.copyName(name: String): AnsibleTask = when (this) {
    is AnsibleTask.Shell -> copy(name = name)
    is AnsibleTask.Copy -> copy(name = name)
    is AnsibleTask.ServiceTask -> copy(name = name)
    is AnsibleTask.PackageTask -> copy(name = name)
}

// ── Terraform configs ──

/** Terraform's own variable-name rule: an identifier, nothing else (hence `var.<name>` parses). */
private val TERRAFORM_VAR_NAME = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")

internal fun isValidTerraformVarName(name: String): Boolean = TERRAFORM_VAR_NAME.matches(name)

/**
 * Which variable rows carry no (trimmed) name: every such row is a problem, default
 * or not — generation drops blank-named rows, so a row must be named or removed in
 * the editor rather than vanishing on save unreported.
 */
internal fun terraformBlankNameVarRows(variables: List<TfVariable>): List<Boolean> =
    variables.map { it.name.isBlank() }

@Composable
fun TerraformConfigsView(viewModel: AppViewModel, host: ServerEntity) {
    val allConfigs by viewModel.terraformConfigs.collectAsStateWithLifecycle()
    // Host-scoped like the playbooks tab: configs that run from the selected host.
    val configs = allConfigs.filter { it.controlHostId == host.id }
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val hosts = servers.filter { it.id > 0 }
    // The apply and delete confirms are ViewModel-held (pendingTerraformApplyConfirm /
    // pendingTerraformDelete), as for playbooks: rotation rebuilds this view around them.

    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            AutomationAddRow("automation.terraform.add", R.string.automation_new_terraform) {
                viewModel.openTerraformConfigEditor(
                    TerraformConfigEntity(name = "", controlHostId = host.id, mainTf = ""),
                )
            }
        }
        if (configs.isEmpty()) {
            item {
            Text(
                stringResource(R.string.automation_no_terraform, host.name),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 24.dp),
            )
            }
        } else {
            uniqueItems(configs, key = { it.id }) { config ->
                    val controlName = hosts.firstOrNull { it.id == config.controlHostId }?.name ?: "?"
                    OmniCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = viewModel.runningTerraformConfigId != config.id) {
                                viewModel.openTerraformConfigEditor(config)
                            }
                            .testTag("automation.terraform.${config.id}"),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(config.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                            Text(
                                stringResource(R.string.automation_control_host) + ": " + controlName,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ActionButtonRow(
                                listOf(MenuGroup(null, listOf(
                                    MenuAction(
                                        label = stringResource(R.string.automation_plan),
                                        testTag = "automation.terraform.plan.${config.id}",
                                        enabled = !viewModel.automationBusy,
                                        // View-model scope, not this screen's (see the Ansible run button).
                                        onClick = { viewModel.runTerraformPlanNow(config.id) },
                                    ),
                                    MenuAction(
                                        label = stringResource(R.string.automation_apply),
                                        testTag = "automation.terraform.apply.${config.id}",
                                        enabled = !viewModel.automationBusy,
                                        onClick = { viewModel.beginTerraformApplyConfirm(config) },
                                    ),
                                    MenuAction(
                                        label = stringResource(R.string.edit),
                                        testTag = "automation.terraform.edit.${config.id}",
                                        enabled = viewModel.runningTerraformConfigId != config.id,
                                        onClick = { viewModel.openTerraformConfigEditor(config) },
                                    ),
                                    MenuAction(
                                        label = stringResource(R.string.delete),
                                        testTag = "automation.terraform.delete.${config.id}",
                                        destructive = true,
                                        enabled = viewModel.runningTerraformConfigId != config.id,
                                        onClick = { viewModel.beginTerraformDelete(config) },
                                    ),
                                ))),
                                moreTag = "automation.terraform.actions.${config.id}",
                                description = stringResource(R.string.more_actions_for, config.name),
                            )
                        }
                    }
                }
            }
        }

    viewModel.terraformConfigEditorDrafts.current?.let { draft ->
        TerraformConfigEditorDialog(
            viewModel = viewModel,
            draft = draft,
            hosts = hosts,
            onDismiss = { viewModel.closeTerraformConfigEditor(draft) },
        )
    }
    viewModel.pendingTerraformApplyConfirm?.let { config ->
        val control = hosts.firstOrNull { it.id == config.controlHostId }
        AlertDialog(
            onDismissRequest = { viewModel.cancelTerraformApplyConfirm() },
            title = { Text(config.name) },
            text = {
                Text(
                    stringResource(R.string.automation_apply_warning, control?.name ?: "?"),
                    fontSize = 13.sp,
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmTerraformApplyConfirm() },
                    modifier = Modifier.testTag("automation.terraform.apply.confirm"),
                ) { Text(stringResource(R.string.automation_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelTerraformApplyConfirm() }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    viewModel.pendingTerraformDelete?.let { config ->
        val destroying = viewModel.destroyingTerraformId == config.id
        var destroyToo by rememberSaveable(config.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { viewModel.cancelTerraformDelete() },
            title = { Text(stringResource(R.string.automation_delete_confirm, config.name)) },
            text = {
                val message = viewModel.terraformDeleteError
                Column(Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                    Text(
                        message ?: stringResource(
                            if (destroying) R.string.automation_tf_destroying else R.string.automation_tf_delete_warning,
                        ),
                        fontSize = 13.sp,
                        color = if (message != null) OmniTheme.status.error else Color.Unspecified,
                        modifier = Modifier.testTag("automation.terraform.delete." + if (message != null) "error" else "warning"),
                    )
                    CheckboxRow(
                        destroyToo || destroying, { destroyToo = it }, stringResource(R.string.automation_tf_destroy_too),
                        enabled = !viewModel.automationBusy, tag = "automation.terraform.delete.destroy",
                    )
                }
            },
            confirmButton = {
                // ViewModel scope, as for playbooks: a refusal (its run is in flight, or a
                // destroy that could not run) stays in this dialog. It waits while
                // any run (this destroy included) holds the one-run lock.
                TextButton(
                    onClick = { if (destroyToo) viewModel.confirmTerraformDestroy() else viewModel.confirmTerraformDelete() },
                    enabled = !viewModel.automationBusy,
                    colors = ButtonDefaults.textButtonColors(contentColor = OmniTheme.status.error),
                    modifier = Modifier.testTag("automation.terraform.delete.confirm"),
                ) { Text(stringResource(if (destroyToo) R.string.automation_tf_destroy_and_delete else R.string.automation_tf_delete_config)) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelTerraformDelete() }) { Text(stringResource(if (destroying) R.string.close else R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun TerraformConfigEditorDialog(
    viewModel: AppViewModel,
    draft: TerraformConfigDraft,
    hosts: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    // Every field below is the draft's own state (see TerraformConfigDraft), as in
    // the playbook editor: rotation rebuilds this dialog around the same draft.
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    var name by draft.nameState
    var controlHostId by draft.controlHostIdState
    var mainTf by draft.mainTfState
    val variables = draft.variables
    var saving by draft.savingState
    var errorText by draft.errorTextState
    var saveAttempted by draft.saveAttemptedState
    var activeTab by draft.activeTabState
    val fullScreenEditorHost = LocalFullScreenEditorHost.current
    var mainTfFullScreen by draft.mainTfFullscreenState
    DismissFullScreenEditorOnDispose(fullScreenEditorHost) { mainTfFullScreen }
    val hasChanges: () -> Boolean = { draft.hasChanges() }
    ClearStaleControlHostSelection(hosts, controlHostId) { controlHostId = null }
    // Problems follow the host editor: nothing is marked until Save is pressed
    // (saveAttempted), then every problem shows at once and clears as it is fixed.
    val nameRequiredText = stringResource(R.string.automation_name_required)
    val controlRequiredText = stringResource(R.string.automation_control_host_required)
    val mainTfRequiredText = stringResource(R.string.automation_main_tf_required)
    val duplicateVarText = stringResource(R.string.automation_duplicate_variables)
    val blankVarNameText = stringResource(R.string.automation_var_name_required)
    val invalidVarNameText = stringResource(R.string.automation_var_name_invalid)
    val trimmedVarNames = variables.map { it.name.trim() }
    val varNameCounts = trimmedVarNames.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
    val duplicateVarRows = trimmedVarNames.map { it.isNotEmpty() && (varNameCounts[it] ?: 0) > 1 }
    // A blank name is a problem in its own right, default or not: generation drops
    // blank-named rows, so counting only rows that carry a default would let a row
    // vanish on save without ever being reported.
    val blankNameVarRows = terraformBlankNameVarRows(variables)
    // A name Terraform's own identifier rule rejects is a problem whatever it carries.
    val invalidVarNameRows = trimmedVarNames.map { it.isNotEmpty() && !isValidTerraformVarName(it) }
    val varProblemRows = duplicateVarRows.indices.count {
        duplicateVarRows[it] || blankNameVarRows[it] || invalidVarNameRows[it]
    }
    val levelProblems = buildList<String> {
        if (name.isBlank()) add(nameRequiredText)
        if (controlHostId == null) add(controlRequiredText)
        if (mainTf.isBlank()) add(mainTfRequiredText)
    }
    val totalProblems = levelProblems.size + varProblemRows
    val problemsSummary = pluralStringResource(
        R.plurals.automation_problems_to_fix, totalProblems, totalProblems,
    )
    val varSummaryText = listOfNotNull(
        duplicateVarText.takeIf { duplicateVarRows.any { it } },
        blankVarNameText.takeIf { blankNameVarRows.any { it } },
        invalidVarNameText.takeIf { invalidVarNameRows.any { it } },
    ).joinToString(" ").takeIf { it.isNotBlank() }
    val hostChanged = draft.entityId > 0 && controlHostId != null &&
        controlHostId != draft.initial?.controlHostId
    // Problems per tab (0 Config, 1 main.tf, 2 Variables), marked only after a save attempt.
    val configProblemCount = (if (name.isBlank()) 1 else 0) + (if (controlHostId == null) 1 else 0)
    val mainTfProblemCount = if (mainTf.isBlank()) 1 else 0
    val flaggedTabs = buildSet {
        if (saveAttempted && configProblemCount > 0) add(0)
        if (saveAttempted && mainTfProblemCount > 0) add(1)
        if (saveAttempted && varProblemRows > 0) add(2)
    }
    val declaredVarNames = trimmedVarNames.filter { it.isNotEmpty() }.toSet()
    val undefinedVarNames = remember(mainTf, declaredVarNames) {
        (terraformVarReferences(mainTf) - declaredVarNames).sorted()
    }
    val mainTfTitle = stringResource(R.string.automation_main_tf)

    fun saveConfig() {
        if (saving) return
        saveAttempted = true
        errorText = null
        if (totalProblems > 0) {
            // Open the first tab with a problem, so the reason is on screen at once.
            activeTab = when {
                configProblemCount > 0 -> 0
                mainTfProblemCount > 0 -> 1
                else -> 2
            }
            return
        }
        val hostId = controlHostId ?: return
        // In view-model scope (see launchTerraformConfigSave), as the playbook save.
        viewModel.launchTerraformConfigSave(
            draft, name, hostId, mainTf,
            generateVariablesTf(variables.toList()),
        )
    }

    EditorDialog(
        title = stringResource(
            if (draft.entityId > 0) R.string.automation_edit_terraform else R.string.automation_new_terraform,
        ),
        hasChanges = hasChanges,
        saving = saving,
        onClose = onDismiss,
        actions = {
            EditorActionBar(
                onCancel = onDismiss,
                onSave = { saveConfig() },
                saveLabel = stringResource(R.string.save),
                saving = saving,
                savingLabel = stringResource(R.string.saving),
                saveTag = "automation.terraform.save",
            )
        },
        content = {
            Column(
                Modifier.verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                (errorText ?: problemsSummary.takeIf { saveAttempted && totalProblems > 0 })?.let {
                    Text(
                        it,
                        color = OmniTheme.status.error,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("automation.terraform.problems"),
                    )
                }
                val pages = rememberEditorPages(activeTab, 3) { activeTab = it }
                EditorTabRow(
                    pages,
                    labels = listOf(
                        stringResource(R.string.automation_config),
                        stringResource(R.string.automation_main_tf),
                        "${stringResource(R.string.automation_variables)} (${variables.size})",
                    ),
                    flagged = flaggedTabs,
                    tags = listOf(
                        "automation.terraform.tab.config",
                        "automation.terraform.tab.mainTf",
                        "automation.terraform.tab.variables",
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                EditorPager(pages, spacing = 10.dp) { tab ->
                    when (tab) {
                        0 -> {
                            AutomationNameAndControlFields(
                                name = name, onNameChange = { name = it }, nameEnabled = true,
                                controlHostId = controlHostId, onControlPick = { controlHostId = it.id },
                                hosts = hosts, profiles = profiles, testTagPrefix = "automation.terraform",
                                saveAttempted = saveAttempted,
                                nameRequiredText = nameRequiredText, controlRequiredText = controlRequiredText,
                            )
                            if (hostChanged) {
                                Text(
                                    stringResource(R.string.automation_tf_host_change_warning),
                                    fontSize = 12.sp,
                                    color = OmniTheme.status.warn,
                                    modifier = Modifier.testTag("automation.terraform.hostChangeWarning"),
                                )
                            }
                        }
                        1 -> {
                            Text(stringResource(R.string.automation_main_tf), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                stringResource(R.string.automation_main_tf_hint),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            AutomationCodeEditorArea(
                                value = mainTf,
                                onValueChange = { mainTf = it },
                                language = CodeLanguage.NONE,
                                testTag = "automation.terraform.mainTf",
                                fullscreenTestTag = "automation.terraform.mainTf.fullscreen",
                                onFullScreen = {
                                    mainTfFullScreen = true
                                    showAutomationFullScreenEditor(
                                        fullScreenEditorHost, mainTfTitle, CodeLanguage.NONE,
                                        getValue = { mainTf }, onValueChange = { mainTf = it },
                                        onClosed = { mainTfFullScreen = false },
                                    )
                                },
                            )
                            if (saveAttempted && mainTf.isBlank()) {
                                Text(
                                    mainTfRequiredText,
                                    fontSize = 12.sp,
                                    color = OmniTheme.status.error,
                                    modifier = Modifier.testTag("automation.terraform.mainTf.problem"),
                                )
                            }
                            if (undefinedVarNames.isNotEmpty()) {
                                Text(
                                    pluralStringResource(
                                        R.plurals.automation_tf_undefined_vars,
                                        undefinedVarNames.size,
                                        undefinedVarNames.joinToString(", ") { "var.$it" },
                                    ),
                                    fontSize = 12.sp,
                                    color = OmniTheme.status.warn,
                                    modifier = Modifier.testTag("automation.terraform.mainTf.undefinedVars"),
                                )
                            }
                        }
                        else -> {
                            Text(stringResource(R.string.automation_variables), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            if (saveAttempted) {
                                varSummaryText?.let {
                                    Text(
                                        it,
                                        fontSize = 12.sp,
                                        color = OmniTheme.status.error,
                                        modifier = Modifier.testTag("automation.terraform.variables.problem"),
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { variables += TfVariable("", "") },
                                modifier = Modifier.testTag("automation.terraform.addVariable"),
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Text(stringResource(R.string.automation_add_variable))
                            }
                            variables.forEachIndexed { index, variable ->
                                val duplicate = duplicateVarRows[index]
                                val blankName = blankNameVarRows[index]
                                val invalidName = invalidVarNameRows[index]
                                OmniCard(Modifier.fillMaxWidth()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            stringResource(R.string.automation_variable_n, index + 1),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = { variables.removeAt(index) }) {
                                            Icon(
                                                Icons.Filled.Close,
                                                contentDescription = stringResource(R.string.automation_delete_variable, index + 1),
                                            )
                                        }
                                    }
                                    OutlinedTextField(
                                        value = variable.name,
                                        onValueChange = { variables[index] = variable.copy(name = it) },
                                        label = { Text(stringResource(R.string.automation_var_name)) },
                                        placeholder = { Text(stringResource(R.string.automation_var_name)) },
                                        singleLine = true,
                                        isError = saveAttempted && (duplicate || blankName || invalidName),
                                        supportingText = when {
                                            saveAttempted && duplicate -> ({ Text(duplicateVarText) })
                                            saveAttempted && blankName -> ({ Text(blankVarNameText) })
                                            saveAttempted && invalidName -> ({ Text(invalidVarNameText) })
                                            else -> null
                                        },
                                        modifier = Modifier.fillMaxWidth().testTag("automation.terraform.var.$index.name"),
                                    )
                                    OutlinedTextField(
                                        value = variable.defaultValue,
                                        onValueChange = { variables[index] = variable.copy(defaultValue = it) },
                                        label = { Text(stringResource(R.string.automation_var_value)) },
                                        placeholder = { Text(stringResource(R.string.automation_var_value)) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().testTag("automation.terraform.var.$index.value"),
                                    )
                                    CheckboxRow(
                                        checked = variable.sensitive,
                                        onCheckedChange = { variables[index] = variable.copy(sensitive = it) },
                                        label = stringResource(R.string.automation_var_sensitive),
                                        detail = stringResource(R.string.automation_var_sensitive_detail),
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}

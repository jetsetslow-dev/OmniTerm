package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AnsibleTask
import com.jetsetslow.omniterm.data.PlaybookForm
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.TfVariable
import com.jetsetslow.omniterm.data.generatePlaybookYaml
import com.jetsetslow.omniterm.data.generateVariablesTf
import com.jetsetslow.omniterm.data.parsePlaybookYaml
import com.jetsetslow.omniterm.data.parseVariablesTf
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlinx.coroutines.launch

// ── Shared bits ──

/** The run output dialog: busy spinner while streaming, then the captured output to read/close. */
@Composable
private fun AutomationRunDialog(viewModel: AppViewModel, onClose: () -> Unit) {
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
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScrollWithIndicators(rememberScrollState())
                        .testTag("automation.run.output"),
                ) {
                    Text(
                        viewModel.automationOutput.ifBlank { "…" },
                        fontFamily = OmniFonts.mono,
                        fontSize = 11.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        },
    )
}

/** A saved-host dropdown (control host pickers), in the Fleet schedules pattern. */
@Composable
private fun ControlHostPicker(
    hosts: List<ServerEntity>,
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
                        text = { Text("${host.name} (${HostDisplay.userAtHost(host)}:${host.port})") },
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

/** One secondary action in a playbook/terraform card's overflow menu. */
private data class AutomationCardAction(
    val label: String,
    val testTag: String? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/** The ⋮ menu holding a card's secondary actions, so the row keeps name/host and the primary action only. */
@Composable
private fun AutomationCardOverflowMenu(actions: List<AutomationCardAction>, testTag: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag(testTag)) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.actions))
        }
        OverflowDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    onClick = {
                        open = false
                        action.onClick()
                    },
                    enabled = action.enabled,
                    modifier = action.testTag?.let { Modifier.testTag(it) } ?: Modifier,
                )
            }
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

// ── Ansible playbooks ──

@Composable
fun AnsiblePlaybooksView(viewModel: AppViewModel, host: ServerEntity) {
    val allPlaybooks by viewModel.ansiblePlaybooks.collectAsStateWithLifecycle()
    // Infrastructure is host-scoped: this tab manages the playbooks that run from the
    // selected host (their targets can still span every saved host).
    val playbooks = allPlaybooks.filter { it.controlHostId == host.id }
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val hosts = servers.filter { it.id > 0 }
    val scope = rememberSafeCoroutineScope("Automation")
    var editing by remember { mutableStateOf<AnsiblePlaybookEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var confirmingRun by remember { mutableStateOf<Pair<AnsiblePlaybookEntity, Boolean>?>(null) }
    var showOutput by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AnsiblePlaybookEntity?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = {
                    editing = AnsiblePlaybookEntity(name = "", controlHostId = host.id, rawYaml = "")
                    showEditor = true
                },
                modifier = Modifier.testTag("automation.playbook.add"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text(stringResource(R.string.automation_new_playbook))
            }
        }
        if (playbooks.isEmpty()) {
            Text(
                stringResource(R.string.automation_no_playbooks, host.name),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 24.dp),
            )
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                playbooks.forEach { playbook ->
                    val controlName = hosts.firstOrNull { it.id == playbook.controlHostId }?.name ?: "?"
                    OmniCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                editing = playbook
                                showEditor = true
                            }
                            .testTag("automation.playbook.${playbook.id}"),
                    ) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(playbook.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                                Text(
                                    stringResource(R.string.automation_control_host) + ": " + controlName +
                                        if (playbook.targetGroup.isNotBlank()) " · " + playbook.targetGroup else "",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = { confirmingRun = playbook to false },
                                enabled = !viewModel.automationBusy,
                                modifier = Modifier.testTag("automation.playbook.run.${playbook.id}"),
                            ) { Text(stringResource(R.string.automation_run)) }
                            AutomationCardOverflowMenu(
                                testTag = "automation.playbook.actions.${playbook.id}",
                                actions = listOf(
                                    AutomationCardAction(
                                        label = stringResource(R.string.automation_check_mode),
                                        testTag = "automation.playbook.check.${playbook.id}",
                                        enabled = !viewModel.automationBusy,
                                        onClick = { confirmingRun = playbook to true },
                                    ),
                                    AutomationCardAction(
                                        label = stringResource(R.string.edit),
                                        testTag = "automation.playbook.edit.${playbook.id}",
                                        onClick = {
                                            editing = playbook
                                            showEditor = true
                                        },
                                    ),
                                    AutomationCardAction(
                                        label = stringResource(R.string.delete),
                                        testTag = "automation.playbook.delete.${playbook.id}",
                                        onClick = { pendingDelete = playbook },
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        AnsiblePlaybookEditorDialog(
            viewModel = viewModel,
            initial = editing,
            hosts = hosts,
            onDismiss = { showEditor = false },
        )
    }
    confirmingRun?.let { (playbook, checkMode) ->
        val control = hosts.firstOrNull { it.id == playbook.controlHostId }
        val targetCount = fleetHosts(servers).count {
            playbook.targetGroup.isBlank() || it.groupName == playbook.targetGroup
        }
        AlertDialog(
            onDismissRequest = { confirmingRun = null },
            title = { Text(playbook.name) },
            text = {
                Text(
                    stringResource(
                        R.string.automation_creds_warning,
                        targetCount,
                        control?.name ?: "?",
                    ),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingRun = null
                        showOutput = true
                        scope.launch {
                            runCatching { viewModel.runAnsiblePlaybook(playbook.id, checkMode) }
                                .onFailure { viewModel.appendAutomationOutput("\n" + (it.message ?: "Run failed")) }
                        }
                    },
                    enabled = targetCount > 0,
                    modifier = Modifier.testTag("automation.playbook.run.confirm"),
                ) { Text(stringResource(R.string.automation_run)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingRun = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    pendingDelete?.let { playbook ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.automation_delete_confirm, playbook.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch { viewModel.deleteAnsiblePlaybook(playbook) }
                    },
                    modifier = Modifier.testTag("automation.playbook.delete.confirm"),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (showOutput) AutomationRunDialog(viewModel) { showOutput = false }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AnsiblePlaybookEditorDialog(
    viewModel: AppViewModel,
    initial: AnsiblePlaybookEntity?,
    hosts: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    val scope = rememberSafeCoroutineScope("Automation")
    val parsed = remember(initial) { initial?.let { parsePlaybookYaml(it.rawYaml) } }
    var name by remember(initial) { mutableStateOf(initial?.name ?: parsed?.form?.name ?: "") }
    var controlHostId by remember(initial) { mutableStateOf<Int?>(initial?.controlHostId?.takeIf { it > 0 }) }
    var group by remember(initial) { mutableStateOf(parsed?.form?.group ?: "") }
    var become by remember(initial) { mutableStateOf(parsed?.form?.become ?: false) }
    var becomeUser by remember(initial) { mutableStateOf(parsed?.form?.becomeUser ?: "") }
    val tasks = remember(initial) {
        mutableStateListOf<AnsibleTask>().apply { addAll(parsed?.form?.tasks.orEmpty()) }
    }
    var rawText by remember(initial) { mutableStateOf(initial?.rawYaml ?: "") }
    var rawMode by remember(initial) { mutableStateOf(initial?.id?.takeIf { it > 0 }?.let { parsed?.complete == false } ?: false) }
    var parseNote by remember(initial) { mutableStateOf(initial?.id?.takeIf { it > 0 }?.let { parsed?.complete == false } ?: false) }
    var pickingGroup by remember { mutableStateOf(false) }
    var saving by remember(initial) { mutableStateOf(false) }
    var errorText by remember(initial) { mutableStateOf<String?>(null) }
    var saveAttempted by remember(initial) { mutableStateOf(false) }
    var focusNewTaskIndex by remember(initial) { mutableStateOf(-1) }
    val newTaskBringIntoView = remember { BringIntoViewRequester() }

    fun currentForm() = PlaybookForm(name, group, become, becomeUser, tasks.toList())
    val hasChanges = rememberEditorChanges {
        listOf(name, controlHostId, group, become, becomeUser, tasks.toList(), rawText, rawMode)
    }
    ClearStaleControlHostSelection(hosts, controlHostId) { controlHostId = null }
    // Problems follow the host editor: nothing is marked until Save is pressed
    // (saveAttempted), then every problem shows at once and clears as it is fixed.
    // In raw mode only the name/control-host problems apply, as before the shell swap.
    val nameRequiredText = stringResource(R.string.automation_name_required)
    val controlRequiredText = stringResource(R.string.automation_control_host_required)
    val becomeUserRequiredText = stringResource(R.string.automation_become_user_required)
    val noTasksText = stringResource(R.string.automation_no_tasks)
    val saveFailedText = stringResource(R.string.automation_save_failed)
    val allTaskProblems = tasks.map { ansibleTaskProblems(it) }
    val levelProblems = buildList<String> {
        if (name.isBlank()) add(nameRequiredText)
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
        if (totalProblems > 0) return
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
        saving = true
        scope.launch {
            val result = runCatching {
                viewModel.saveAnsiblePlaybook(initial?.id?.takeIf { it > 0 }, saveName, hostId, saveGroup, yaml)
            }
            saving = false
            result.onSuccess { onDismiss() }
                .onFailure { errorText = it.message ?: saveFailedText }
        }
    }

    EditorDialog(
        title = stringResource(
            if (initial?.id?.let { it > 0 } == true) R.string.automation_edit_playbook else R.string.automation_new_playbook,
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
                (errorText ?: problemsSummary.takeIf { saveAttempted && totalProblems > 0 })?.let {
                    Text(
                        it,
                        color = OmniTheme.status.error,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("automation.playbook.problems"),
                    )
                }
                AutomationNameField(
                    name, { name = it }, "automation.playbook.name", enabled = !rawMode,
                    isError = saveAttempted && name.isBlank(),
                    supportingText = if (saveAttempted && name.isBlank()) nameRequiredText else null,
                )
                Text(stringResource(R.string.automation_control_host), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                ControlHostPicker(
                    hosts, controlHostId, { controlHostId = it.id }, "automation.playbook.control",
                    errorText = if (saveAttempted && controlHostId == null) controlRequiredText else null,
                )
                Text(stringResource(R.string.automation_target_group), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Box {
                    OutlinedButton(
                        onClick = { pickingGroup = true },
                        enabled = !rawMode,
                        modifier = Modifier.fillMaxWidth().testTag("automation.playbook.group"),
                    ) {
                        Text(
                            group.ifBlank { stringResource(R.string.automation_all_fleet_hosts) },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
                    }
                    OverflowDropdownMenu(expanded = pickingGroup && !rawMode, onDismissRequest = { pickingGroup = false }) {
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
                if (parseNote) {
                    Text(
                        stringResource(R.string.automation_raw_incomplete),
                        fontSize = 12.sp,
                        color = OmniTheme.status.warn,
                        modifier = Modifier.testTag("automation.playbook.parseNote"),
                    )
                }
                if (rawMode) {
                    CodeEditor(
                        value = rawText,
                        onValueChange = { rawText = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp).testTag("automation.playbook.raw"),
                        language = CodeLanguage.YAML,
                    )
                } else {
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
                    Text(stringResource(R.string.automation_tasks), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    OutlinedButton(
                        onClick = {
                            tasks += AnsibleTask.Shell("", "")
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
                            onChange = { tasks[index] = it },
                            onRemove = { tasks.removeAt(index) },
                            testTagPrefix = "automation.playbook.task.$index",
                            problems = allTaskProblems[index],
                            showProblems = saveAttempted,
                            bringIntoViewRequester = if (index == focusNewTaskIndex) newTaskBringIntoView else null,
                        )
                    }
                }
            }
        },
    )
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
) {
    var pickingState by remember { mutableStateOf(false) }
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
    Box {
        OutlinedButton(onClick = { pickingState = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                stateValue.ifBlank { stringResource(R.string.automation_task_state) },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
        }
        OverflowDropdownMenu(expanded = pickingState, onDismissRequest = { pickingState = false }) {
            validStates.forEach { candidate ->
                DropdownMenuItem(
                    text = { Text(candidate) },
                    onClick = {
                        onState(candidate)
                        pickingState = false
                    },
                )
            }
        }
    }
    if (stateError != null) {
        Text(stateError, fontSize = 12.sp, color = OmniTheme.status.error)
    }
}

/** One field of a visual task that cannot be saved as it stands. */
private enum class TaskProblem { NAME, COMMAND, DEST, CONTENT, FIRST, STATE }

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskEditorRow(
    task: AnsibleTask,
    onChange: (AnsibleTask) -> Unit,
    onRemove: () -> Unit,
    testTagPrefix: String,
    problems: List<TaskProblem>,
    showProblems: Boolean,
    bringIntoViewRequester: BringIntoViewRequester? = null,
) {
    var pickingModule by remember { mutableStateOf(false) }
    val nameRequiredText = stringResource(R.string.automation_name_required)
    val commandRequiredText = stringResource(R.string.automation_task_command_required)
    val destRequiredText = stringResource(R.string.automation_task_dest_required)
    val contentRequiredText = stringResource(R.string.automation_task_content_required)
    val serviceRequiredText = stringResource(R.string.automation_task_service_required)
    val packageRequiredText = stringResource(R.string.automation_task_package_required)
    val stateInvalidText = stringResource(R.string.automation_task_state_invalid)
    val shown = { problem: TaskProblem -> showProblems && problem in problems }
    SafeLaunchedEffect(bringIntoViewRequester) {
        bringIntoViewRequester?.bringIntoView()
    }
    Column(
        Modifier.fillMaxWidth()
            .then(if (bringIntoViewRequester != null) Modifier.bringIntoViewRequester(bringIntoViewRequester) else Modifier),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { pickingModule = true },
                    modifier = Modifier.fillMaxWidth().testTag("$testTagPrefix.module"),
                ) {
                    Text(
                        when (task) {
                            is AnsibleTask.Shell -> "shell"
                            is AnsibleTask.Copy -> "copy"
                            is AnsibleTask.ServiceTask -> "service"
                            is AnsibleTask.PackageTask -> "package"
                        },
                        maxLines = 1,
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
                }
                OverflowDropdownMenu(expanded = pickingModule, onDismissRequest = { pickingModule = false }) {
                    listOf("shell", "copy", "service", "package").forEach { module ->
                        DropdownMenuItem(
                            text = { Text(module) },
                            onClick = {
                                pickingModule = false
                                // Re-picking the current module must not wipe its fields.
                                val current = when (task) {
                                    is AnsibleTask.Shell -> "shell"
                                    is AnsibleTask.Copy -> "copy"
                                    is AnsibleTask.ServiceTask -> "service"
                                    is AnsibleTask.PackageTask -> "package"
                                }
                                if (module != current) {
                                    onChange(
                                        when (module) {
                                            "copy" -> AnsibleTask.Copy(task.name, "", "")
                                            "service" -> AnsibleTask.ServiceTask(task.name, "", "started")
                                            "package" -> AnsibleTask.PackageTask(task.name, "")
                                            else -> AnsibleTask.Shell(task.name, "")
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.delete))
            }
        }
        OutlinedTextField(
            value = task.name,
            onValueChange = { onChange(task.copyName(it)) },
            label = { Text(stringResource(R.string.automation_task_name)) },
            singleLine = true,
            isError = shown(TaskProblem.NAME),
            supportingText = if (shown(TaskProblem.NAME)) ({ Text(nameRequiredText) }) else null,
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
            )
        }
    }
}

private fun AnsibleTask.copyName(name: String): AnsibleTask = when (this) {
    is AnsibleTask.Shell -> copy(name = name)
    is AnsibleTask.Copy -> copy(name = name)
    is AnsibleTask.ServiceTask -> copy(name = name)
    is AnsibleTask.PackageTask -> copy(name = name)
}

// ── Terraform configs ──

@Composable
fun TerraformConfigsView(viewModel: AppViewModel, host: ServerEntity) {
    val allConfigs by viewModel.terraformConfigs.collectAsStateWithLifecycle()
    // Host-scoped like the playbooks tab: configs that run from the selected host.
    val configs = allConfigs.filter { it.controlHostId == host.id }
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val hosts = servers.filter { it.id > 0 }
    val scope = rememberSafeCoroutineScope("Automation")
    var editing by remember { mutableStateOf<TerraformConfigEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var confirmingApply by remember { mutableStateOf<TerraformConfigEntity?>(null) }
    var showOutput by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<TerraformConfigEntity?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = {
                    editing = TerraformConfigEntity(name = "", controlHostId = host.id, mainTf = "")
                    showEditor = true
                },
                modifier = Modifier.testTag("automation.terraform.add"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text(stringResource(R.string.automation_new_terraform))
            }
        }
        if (configs.isEmpty()) {
            Text(
                stringResource(R.string.automation_no_terraform, host.name),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 24.dp),
            )
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                configs.forEach { config ->
                    val controlName = hosts.firstOrNull { it.id == config.controlHostId }?.name ?: "?"
                    OmniCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                editing = config
                                showEditor = true
                            }
                            .testTag("automation.terraform.${config.id}"),
                    ) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(config.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                                Text(
                                    stringResource(R.string.automation_control_host) + ": " + controlName,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = {
                                    showOutput = true
                                    scope.launch {
                                        runCatching { viewModel.runTerraformPlan(config.id) }
                                            .onFailure { viewModel.appendAutomationOutput("\n" + (it.message ?: "Plan failed")) }
                                    }
                                },
                                enabled = !viewModel.automationBusy,
                                modifier = Modifier.testTag("automation.terraform.plan.${config.id}"),
                            ) { Text(stringResource(R.string.automation_plan)) }
                            AutomationCardOverflowMenu(
                                testTag = "automation.terraform.actions.${config.id}",
                                actions = listOf(
                                    AutomationCardAction(
                                        label = stringResource(R.string.automation_apply),
                                        testTag = "automation.terraform.apply.${config.id}",
                                        enabled = !viewModel.automationBusy,
                                        onClick = { confirmingApply = config },
                                    ),
                                    AutomationCardAction(
                                        label = stringResource(R.string.edit),
                                        testTag = "automation.terraform.edit.${config.id}",
                                        onClick = {
                                            editing = config
                                            showEditor = true
                                        },
                                    ),
                                    AutomationCardAction(
                                        label = stringResource(R.string.delete),
                                        testTag = "automation.terraform.delete.${config.id}",
                                        onClick = { pendingDelete = config },
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        TerraformConfigEditorDialog(
            viewModel = viewModel,
            initial = editing,
            hosts = hosts,
            onDismiss = { showEditor = false },
        )
    }
    confirmingApply?.let { config ->
        val control = hosts.firstOrNull { it.id == config.controlHostId }
        AlertDialog(
            onDismissRequest = { confirmingApply = null },
            title = { Text(config.name) },
            text = {
                Text(
                    stringResource(R.string.automation_apply_warning, control?.name ?: "?"),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingApply = null
                        showOutput = true
                        scope.launch {
                            runCatching { viewModel.applyTerraform(config.id) }
                                .onFailure { viewModel.appendAutomationOutput("\n" + (it.message ?: "Apply failed")) }
                        }
                    },
                    modifier = Modifier.testTag("automation.terraform.apply.confirm"),
                ) { Text(stringResource(R.string.automation_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingApply = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    pendingDelete?.let { config ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.automation_delete_confirm, config.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch { viewModel.deleteTerraformConfig(config) }
                    },
                    modifier = Modifier.testTag("automation.terraform.delete.confirm"),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (showOutput) AutomationRunDialog(viewModel) { showOutput = false }
}

@Composable
private fun TerraformConfigEditorDialog(
    viewModel: AppViewModel,
    initial: TerraformConfigEntity?,
    hosts: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    val scope = rememberSafeCoroutineScope("Automation")
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var controlHostId by remember(initial) { mutableStateOf<Int?>(initial?.controlHostId?.takeIf { it > 0 }) }
    var mainTf by remember(initial) { mutableStateOf(initial?.mainTf ?: "") }
    val variables = remember(initial) {
        mutableStateListOf<TfVariable>().apply { addAll(parseVariablesTf(initial?.variablesTf ?: "")) }
    }
    var saving by remember(initial) { mutableStateOf(false) }
    var errorText by remember(initial) { mutableStateOf<String?>(null) }
    var saveAttempted by remember(initial) { mutableStateOf(false) }
    val hasChanges = rememberEditorChanges {
        listOf(name, controlHostId, mainTf, variables.toList())
    }
    ClearStaleControlHostSelection(hosts, controlHostId) { controlHostId = null }
    // Problems follow the host editor: nothing is marked until Save is pressed
    // (saveAttempted), then every problem shows at once and clears as it is fixed.
    val nameRequiredText = stringResource(R.string.automation_name_required)
    val controlRequiredText = stringResource(R.string.automation_control_host_required)
    val mainTfRequiredText = stringResource(R.string.automation_main_tf_required)
    val saveFailedText = stringResource(R.string.automation_save_failed)
    val duplicateVarText = stringResource(R.string.automation_duplicate_variables)
    val blankVarNameText = stringResource(R.string.automation_var_name_required)
    val trimmedVarNames = variables.map { it.name.trim() }
    val varNameCounts = trimmedVarNames.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
    val duplicateVarRows = trimmedVarNames.map { it.isNotEmpty() && (varNameCounts[it] ?: 0) > 1 }
    val blankNameVarRows = variables.mapIndexed { index, variable ->
        trimmedVarNames[index].isEmpty() && variable.defaultValue.isNotBlank()
    }
    val varProblemRows = duplicateVarRows.indices.count { duplicateVarRows[it] || blankNameVarRows[it] }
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
    ).joinToString(" ").takeIf { it.isNotBlank() }
    val hostChanged = initial?.id?.let { it > 0 } == true && controlHostId != null &&
        controlHostId != initial.controlHostId

    fun saveConfig() {
        if (saving) return
        saveAttempted = true
        errorText = null
        if (totalProblems > 0) return
        val hostId = controlHostId ?: return
        saving = true
        scope.launch {
            val result = runCatching {
                viewModel.saveTerraformConfig(
                    initial?.id?.takeIf { it > 0 }, name, hostId, mainTf,
                    generateVariablesTf(variables.toList()),
                )
            }
            saving = false
            result.onSuccess { onDismiss() }
                .onFailure { errorText = it.message ?: saveFailedText }
        }
    }

    EditorDialog(
        title = stringResource(
            if (initial?.id?.let { it > 0 } == true) R.string.automation_edit_terraform else R.string.automation_new_terraform,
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
                AutomationNameField(
                    name, { name = it }, "automation.terraform.name",
                    isError = saveAttempted && name.isBlank(),
                    supportingText = if (saveAttempted && name.isBlank()) nameRequiredText else null,
                )
                Text(stringResource(R.string.automation_control_host), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                ControlHostPicker(
                    hosts, controlHostId, { controlHostId = it.id }, "automation.terraform.control",
                    errorText = if (saveAttempted && controlHostId == null) controlRequiredText else null,
                )
                if (hostChanged) {
                    Text(
                        stringResource(R.string.automation_tf_host_change_warning),
                        fontSize = 12.sp,
                        color = OmniTheme.status.warn,
                        modifier = Modifier.testTag("automation.terraform.hostChangeWarning"),
                    )
                }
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
                            isError = saveAttempted && (duplicate || blankName),
                            supportingText = if (saveAttempted && duplicate) {
                                ({ Text(duplicateVarText) })
                            } else if (saveAttempted && blankName) {
                                ({ Text(blankVarNameText) })
                            } else {
                                null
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
                Text(stringResource(R.string.automation_main_tf), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                CodeEditor(
                    value = mainTf,
                    onValueChange = { mainTf = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp).testTag("automation.terraform.mainTf"),
                    language = CodeLanguage.NONE,
                )
                if (saveAttempted && mainTf.isBlank()) {
                    Text(
                        mainTfRequiredText,
                        fontSize = 12.sp,
                        color = OmniTheme.status.error,
                        modifier = Modifier.testTag("automation.terraform.mainTf.problem"),
                    )
                }
            }
        },
    )
}

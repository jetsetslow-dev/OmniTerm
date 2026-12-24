package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.data.*
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniBlackPane

@Composable
fun MonitorScreen(viewModel: AppViewModel) {
    // Opens on online hosts only, and stays on the host it shows when that one goes offline. The
    // bar below offers that same host too, marked offline, so the header and the body always name
    // one machine and the user can switch away.
    val srv = screenHost(viewModel, onlineOnly = true)
    if (srv == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.no_online_hosts_available_to_monitor), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    var showScoreDialog by remember { mutableStateOf(false) }
    var powerRequest by remember { mutableStateOf<HostPowerRequest?>(null) }
    val wolTargets by viewModel.wolTargets.collectAsStateWithLifecycle()

    val typing = typingInLandscape()
    Column(modifier = Modifier.fillMaxSize()) {
        if (!typing) ServerSelectorBar(
            viewModel = viewModel,
            onlineOnly = true,
            alsoOffer = { it.id == srv.id },
            leadingContent = {
                // Sized to the score, not to a 48 dp floor: the bar's width goes to the host's name.
                // Compose still gives this clickable a 48 dp touch target without the layout space.
                Box(
                    modifier = Modifier.clickable { showScoreDialog = true }.padding(horizontal = 4.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    HealthScoreText(score = viewModel.currentHealthScore(srv))
                }
            },
            // The "Updated" time rides on the line under the name, so the name keeps its own line.
            detailContent = {
                UpdatedAgoText(viewModel.lastTelemetryStartMs, short = true, intervalMs = viewModel.telemetryIntervalMs)
            },
            trailingContent = {
                HostPowerButtons(
                    srv = srv,
                    onReboot = { powerRequest = HostPowerRequest(srv, shutDown = false) },
                    onShutDown = { powerRequest = HostPowerRequest(srv, shutDown = true) },
                )
            }
        )

        powerRequest?.let { request ->
            val host = request.server
            HostPowerDialog(
                srv = host,
                shutDown = request.shutDown,
                command = if (request.shutDown) RemoteCommands.powerOffLabel(viewModel.knownOs(host))
                else RemoteCommands.rebootLabel(viewModel.knownOs(host)),
                canWake = wolTargetFor(host, wolTargets) != null,
                onConfirm = {
                    // A second tap before the dialog is gone finds its request already used.
                    if (powerRequest === request) {
                        powerRequest = null
                        if (request.shutDown) viewModel.shutDownSelectedServer(host) else viewModel.rebootSelectedServer(host)
                    }
                },
                onDismiss = { powerRequest = null },
            )
        }

        // Subtabs selection navigation bar
        val pages = rememberSubtabPages(viewModel.activeMonitorTab, MonitorTab.entries.size) { viewModel.activeMonitorTab = it }
        if (!typing) SubtabRow(
            pages,
            scrollable = true,
            edgePadding = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            MonitorTab.entries.forEachIndexed { idx, tab ->
                Tab(
                    selected = viewModel.activeMonitorTab == idx,
                    onClick = { viewModel.activeMonitorTab = idx }
                ) { Text(tab.label, fontSize = OmniTextSize.Dense, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 1, fontWeight = FontWeight.SemiBold) }
            }
        }

        // Selected Subview render container
        SubtabPager(pages, Modifier.fillMaxWidth().weight(1f)) { page ->
            Box(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
                when (MonitorTab.entries.getOrNull(page)) {
                    MonitorTab.Overview, null -> OverviewTab(viewModel, srv)
                    MonitorTab.Specs -> SpecsTab(viewModel, srv)
                    MonitorTab.Processes -> ProcessesTab(viewModel, srv)
                    MonitorTab.Services -> ServicesTab(viewModel, srv)
                    MonitorTab.Logs -> LogsTab(viewModel)
                    MonitorTab.Scripts -> QuickScriptsMonitorTab(viewModel, srv)
                    MonitorTab.Cron -> CronMonitorTab(viewModel, srv)
                }
            }
        }

        // Health score breakdown for the selected host (which metrics are deducting points).
        if (showScoreDialog) {
            HealthBreakdownDialog(viewModel, srv) { showScoreDialog = false }
        }
    }
}

/**
 * Which host a power dialog is for, captured when its button was tapped, and which action it asks
 * about: the host named in the dialog must be the one acted on even if the selection changes.
 */
private data class HostPowerRequest(val server: ServerEntity, val shutDown: Boolean)

/** The host bar's power actions, Reboot then Shut down, for an online host only. */
@Composable
internal fun HostPowerButtons(srv: ServerEntity, onReboot: () -> Unit, onShutDown: () -> Unit) {
    // Compact, so the bar's width goes to the host's name; still a 48 dp touch. Amber for the one
    // that comes back by itself, red for the one that does not: they sit side by side.
    CompactIconButton(onClick = onReboot, enabled = srv.status == "online") {
        Icon(Icons.Filled.RestartAlt, contentDescription = stringResource(R.string.reboot_host), tint = OmniTheme.status.warn, modifier = Modifier.size(18.dp))
    }
    // The bar spaces its icons 8 dp apart; 4 dp more keeps the two 48 dp touch targets from overlapping.
    CompactIconButton(onClick = onShutDown, enabled = srv.status == "online", modifier = Modifier.padding(start = 4.dp)) {
        Icon(Icons.Filled.PowerSettingsNew, contentDescription = stringResource(R.string.shut_down_host), tint = OmniTheme.status.error, modifier = Modifier.size(18.dp))
    }
}

/** Asks before rebooting or shutting down [srv]; the command it names runs only on confirm. */
@Composable
internal fun HostPowerDialog(
    srv: ServerEntity,
    shutDown: Boolean,
    command: String,
    canWake: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                if (shutDown) Icons.Filled.PowerSettingsNew else Icons.Filled.RestartAlt,
                contentDescription = null,
                tint = if (shutDown) OmniTheme.status.error else OmniTheme.status.warn,
            )
        },
        title = { Text(stringResource(if (shutDown) R.string.shut_down_host_title else R.string.reboot_2, srv.name)) },
        text = {
            Text(
                when {
                    !shutDown -> stringResource(R.string.reboot_runs_on, command, HostDisplay.host(srv))
                    canWake -> stringResource(R.string.shut_down_host_runs_on_wake, command, HostDisplay.host(srv))
                    else -> stringResource(R.string.shut_down_host_runs_on, command, HostDisplay.host(srv))
                },
                modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()).testTag("monitor.power.message"),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(if (shutDown) R.string.shut_down else R.string.reboot), color = OmniTheme.status.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun QuickScriptsMonitorTab(viewModel: AppViewModel, srv: ServerEntity) {
    val scripts by viewModel.quickScripts.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val metrics = viewModel.hostMetricsById[srv.id]
    var customCommand by remember { mutableStateOf("") }
    var showSaveDialog by remember { mutableStateOf(false) }
    val confirm = rememberConfirm()
    ConfirmHost(confirm)

    // A script with {{placeholders}} asks for its values first, then confirms the filled command.
    var paramsRequest by remember { mutableStateOf<Pair<String, String>?>(null) }
    val hostOs = viewModel.knownOs(srv)
    // An unknown OS could still be Windows, so its values must suit both shells.
    val hostShells = if (hostOs.isBlank()) ScriptParams.Shell.entries.toSet() else setOf(ScriptParams.shellFor(hostOs))

    // Show what will run where before executing — a stray tap on a script card must not be
    // enough to run an arbitrary command on the host. Mirrors the fleet broadcast dialog,
    // including the destructive-command heuristic.
    fun confirmFilled(title: String, command: String) {
        val danger = commandDangerHits(command)
        confirm.ask(
            title = confirm.str(R.string.run_on, srv.name),
            message = buildString {
                appendLine("$ $command")
                appendLine()
                append("Runs on ${HostDisplay.userAtHost(srv, profiles)}.")
                if (danger.isNotEmpty()) {
                    appendLine()
                    appendLine()
                    append("⚠ This command looks destructive (${danger.joinToString(", ")}).")
                }
            },
            confirmLabel = confirm.str(R.string.run),
            destructive = danger.isNotEmpty(),
        ) { viewModel.runStreamingAction(title, command, inLoginShell = true) }
    }
    // The host's own details ({{host.name}} and the like) go in with the values.
    fun confirmTemplate(title: String, template: String, values: Map<String, String>) {
        val filled = try {
            ScriptParams.fill(template, values, ScriptParams.shellFor(hostOs), ScriptParams.HostVars.of(srv, hostOs))
        } catch (e: ScriptParams.UnsafeValueException) {
            confirm.ask(
                title = confirm.str(R.string.script_params_cannot_run, srv.name),
                message = e.message.orEmpty(),
                confirmLabel = confirm.str(R.string.ok),
                destructive = false,
            ) {}
            return
        }
        confirmFilled(title, filled)
    }
    fun confirmAndRun(title: String, command: String) {
        when {
            ScriptParams.hasParams(command) -> paramsRequest = title to command
            ScriptParams.usesHostVars(command) -> confirmTemplate(title, command, emptyMap())
            else -> confirmFilled(title, command)
        }
    }
    paramsRequest?.let { (title, template) ->
        ScriptParamsDialog(
            title = title,
            command = template,
            shells = hostShells,
            onDismiss = { paramsRequest = null },
            onSubmit = { values ->
                paramsRequest = null
                confirmTemplate(title, template, values)
            },
        )
    }
    // A live reading knows the OS; without one, the OS the last probe knew still decides which scripts fit.
    val filterMetrics = quickScriptFilterMetrics(metrics, hostOs)
    val visibleScripts = scripts
        .filter { quickScriptMatchesHost(it, filterMetrics) }
        .sortedWith(compareBy<QuickScriptEntity> { it.category }.thenBy { it.sortOrder }.thenBy { it.name.lowercase() })
    val grouped = visibleScripts.groupBy { it.category.ifBlank { "General" } }

    OverflowLazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Text(stringResource(R.string.custom_command), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = customCommand,
                    onValueChange = { customCommand = it },
                    placeholder = { Text(stringResource(R.string.enter_host_command_script_here)) },
                    prefix = { Text("$ ", fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold) },
                    textStyle = LocalTextStyle.current.copy(fontFamily = OmniFonts.mono, fontSize = 14.sp),
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    shape = RoundedCornerShape(8.dp),
                    colors = omniTextFieldColors(),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = customCommand.isNotBlank(),
                        onClick = { showSaveDialog = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.save))
                    }
                    Button(
                        enabled = customCommand.isNotBlank() && srv.status == "online",
                        onClick = { confirmAndRun("custom · ${srv.name}", customCommand) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.run))
                    }
                }
            }
        }

        if (metrics == null) {
            item {
                Text(stringResource(R.string.host_os_and_system_details_will),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (quickScriptsHiddenByUnknownOs(scripts, hostOs)) {
            item {
                Text(stringResource(R.string.some_scripts_are_hidden_until_host_os_known),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (visibleScripts.isEmpty()) {
            item {
                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.no_quick_scripts_match_this_host), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            grouped.forEach { (category, items) ->
                item {
                    Text(
                        text = category,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = OmniTheme.status.info,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                uniqueItems(items, key = { it.id }) { script ->
                    OmniCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = srv.status == "online") {
                                confirmAndRun("${script.emoji} ${script.name}", script.command)
                            },

                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${script.emoji} ${script.name}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    script.command,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontFamily = OmniFonts.mono,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (!script.targetOs.equals("Any", ignoreCase = true)) OmniBadge(script.targetOs, color = OmniTheme.status.warn)
                                if (!script.targetSystem.equals("Any", ignoreCase = true)) OmniBadge(script.targetSystem, color = OmniTheme.status.accent)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        SharedScriptEditorDialog(
            existing = null,
            title = stringResource(R.string.save_script),
            initialCommand = customCommand,
            defaultAvailableForQuick = true,
            defaultAvailableForFleet = false,
            defaultTargetOs = metrics?.os?.ifBlank { "Any" } ?: "Any",
            onDismiss = { showSaveDialog = false },
            onSave = { draft ->
                viewModel.addQuickScript(
                    draft.emoji,
                    draft.name,
                    draft.command,
                    "cyan",
                    false,
                    draft.category,
                    availableForQuick = draft.availableForQuick,
                    availableForFleet = draft.availableForFleet,
                    targetOs = draft.targetOs,
                    targetSystem = draft.targetSystem,
                    notes = draft.notes,
                )
                showSaveDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CronMonitorTab(viewModel: AppViewModel, srv: ServerEntity) {
    SafeLaunchedEffect(srv.id) { viewModel.loadCron() }
    val editorDraft = viewModel.cronEditorDrafts.current
    val cronLines = remember(viewModel.cronText) { parseCronLines(viewModel.cronText) }
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val confirm = rememberConfirm()
    ConfirmHost(confirm)

    OverflowLazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(srv.name, fontWeight = FontWeight.Bold)
                        Text(HostDisplay.userAtHost(srv, profiles), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = { viewModel.loadCron() }, enabled = !viewModel.cronLoading) {
                            if (viewModel.cronLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.reload), fontSize = 12.sp)
                        }
                        Button(onClick = { viewModel.openCronEditor(null) }, enabled = !viewModel.cronLoading && viewModel.cronReadable) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.add), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        if (viewModel.cronStatus.isNotBlank() && viewModel.cronReadable) {
            item {
                Text(
                    viewModel.cronStatus,
                    fontSize = 12.sp,
                    color = if (viewModel.cronStatus.contains("saved", ignoreCase = true)) OmniTheme.status.ok else OmniTheme.status.error,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
        item {
            when {
                // Unreadable without a reason means the first read has not answered yet.
                (viewModel.cronLoading && viewModel.cronText.isEmpty()) ||
                    (!viewModel.cronReadable && viewModel.cronStatus.isBlank()) ->
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                else -> {
                    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                        if (!viewModel.cronReadable) {
                            Text(
                                viewModel.cronStatus,
                                color = OmniTheme.status.error,
                                fontSize = 12.sp,
                            )
                        } else if (cronLines.isEmpty()) {
                            Text(stringResource(R.string.no_crontab_entries_for, HostCredentials.loginName(srv, profiles.find { it.id == srv.authProfileId })), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                cronLines.forEach { line ->
                                    CronLineCard(
                                        line = line,
                                        onEdit = { if (line.editable) viewModel.openCronEditor(line) },
                                        onDelete = {
                                            confirm.ask(
                                                confirm.str(R.string.delete_cron_entry_2),
                                                confirm.str(R.string.delete_this_crontab_entry_for_this, HostDisplay.userAtHost(srv, profiles)),
                                                confirmLabel = confirm.str(R.string.delete),
                                            ) {
                                                val next = cronLines.filterNot { it.index == line.index }.joinToString("\n") { it.raw }
                                                viewModel.saveCron(next)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editorDraft?.let { draft ->
        CronScheduleDialog(
            title = stringResource(if (draft.initial == null) R.string.add_cron_schedule else R.string.edit_cron_schedule),
            draft = draft,
            onDismiss = { viewModel.closeCronEditor(draft) },
            onSave = { line ->
                val target = draft.initial
                val next = if (target == null) {
                    (cronLines.map { it.raw } + line).joinToString("\n")
                } else {
                    cronLines.map { if (it.index == target.index) line else it.raw }.joinToString("\n")
                }
                viewModel.saveCron(next)
                viewModel.closeCronEditor(draft)
            },
        )
    }
}

internal data class CronLine(
    val index: Int,
    val raw: String,
    val expression: String,
    val command: String,
    val editable: Boolean,
)

private fun parseCronLines(text: String): List<CronLine> =
    text.lines()
        .mapIndexedNotNull { index, raw ->
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return@mapIndexedNotNull null
            val parts = trimmed.split(Regex("\\s+"), limit = 6)
            val editable = parts.size == 6 && !trimmed.startsWith("#") && "=" !in parts.first()
            CronLine(
                index = index,
                raw = trimmed,
                expression = if (editable) parts.take(5).joinToString(" ") else "",
                command = if (editable) parts[5] else trimmed,
                editable = editable,
            )
        }

@Composable
private fun CronLineCard(line: CronLine, onEdit: () -> Unit, onDelete: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                if (line.editable) cronSummary(line.expression).resolve() else stringResource(R.string.cron_raw_line),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                if (line.editable) line.command else line.raw,
                fontFamily = OmniFonts.mono,
                fontSize = 11.sp,
                color = if (line.raw.startsWith("#")) OmniTheme.status.muted else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (line.editable) {
                Text(line.expression, fontFamily = OmniFonts.mono, fontSize = 10.sp, color = OmniTheme.status.warn)
            }
        }
        Row {
            IconButton(onClick = onEdit, enabled = line.editable, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit_cron_entry), modifier = Modifier.size(18.dp))
            }
            ActionMenuButton(
                testTag = "monitor.cron.${line.index}.menu",
                actions = listOf(
                    MenuAction(
                        label = stringResource(R.string.delete_cron_entry),
                        testTag = "monitor.cron.${line.index}.delete",
                        destructive = true,
                        onClick = onDelete,
                    ),
                ),
            )
        }
    }
}

/** The cron editor's work, held by the ViewModel across rotation (see [KeyedEditorDraftSlot]). */
@Stable
internal class CronScheduleDraft(val initial: CronLine?) {
    val key: String = "cron:${initial?.index ?: "new"}"
    private val seedName = initial?.command?.substringAfter("# OmniTerm:", "")?.trim()?.takeIf { it.isNotBlank() } ?: ""
    private val seedCommand = initial?.command?.substringBefore("# OmniTerm:")?.trim() ?: ""
    private val seedMinute = initial?.expression?.cronPart(0) ?: "0"
    private val seedHour = initial?.expression?.cronPart(1) ?: "2"
    private val seedDay = initial?.expression?.cronPart(2) ?: "*"
    private val seedMonth = initial?.expression?.cronPart(3) ?: "*"
    private val seedWeekday = initial?.expression?.cronPart(4) ?: "*"
    val nameState = mutableStateOf(seedName)
    val commandState = mutableStateOf(seedCommand)
    val presetState = mutableStateOf(cronPresetFor(initial?.expression))
    val minuteState = mutableStateOf(seedMinute)
    val hourState = mutableStateOf(seedHour)
    val dayState = mutableStateOf(seedDay)
    val monthState = mutableStateOf(seedMonth)
    val weekdayState = mutableStateOf(seedWeekday)

    /** Whether the draft differs from the entry it opened from. */
    fun isDirty(): Boolean = nameState.value != seedName || commandState.value != seedCommand ||
        minuteState.value != seedMinute || hourState.value != seedHour || dayState.value != seedDay ||
        monthState.value != seedMonth || weekdayState.value != seedWeekday
}

@Composable
private fun CronScheduleDialog(
    title: String,
    draft: CronScheduleDraft,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by draft.nameState
    var command by draft.commandState
    var preset by draft.presetState
    var minute by draft.minuteState
    var hour by draft.hourState
    var day by draft.dayState
    var month by draft.monthState
    var weekday by draft.weekdayState
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    val discardSubject = stringResource(R.string.discard_subject_cron_entry)
    val dirty = draft.isDirty()
    fun attemptDismiss() {
        if (dirty) {
            confirm.askDiscardUnsavedEdits(discardSubject) { onDismiss() }
        } else {
            onDismiss()
        }
    }

    fun applyPreset(next: String) {
        preset = next
        when (next) {
            "hourly" -> { minute = "0"; hour = "*"; day = "*"; month = "*"; weekday = "*" }
            "daily" -> { minute = "0"; hour = "2"; day = "*"; month = "*"; weekday = "*" }
            "weekly" -> { minute = "0"; hour = "2"; day = "*"; month = "*"; weekday = "0" }
            "monthly" -> { minute = "0"; hour = "2"; day = "1"; month = "*"; weekday = "*" }
        }
    }

    val expression = "$minute $hour $day $month $weekday"
    val valid = command.isNotBlank() && isCronPartValid(minute, 0, 59) &&
        isCronPartValid(hour, 0, 23) &&
        isCronPartValid(day, 1, 31) &&
        isCronPartValid(month, 1, 12) &&
        isCronPartValid(weekday, 0, 7)

    AlertDialog(
        onDismissRequest = { attemptDismiss() },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 520.dp).verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.schedule), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                CronPresetChips(preset) { applyPreset(it) }
                CronPartField(stringResource(R.string.cron_field_minute), minute, { minute = it; preset = "custom" }, "0-59, *, */5")
                CronPartField(stringResource(R.string.cron_field_hour), hour, { hour = it; preset = "custom" }, "0-23, *, */2")
                CronPartField(stringResource(R.string.cron_field_day), day, { day = it; preset = "custom" }, "1-31 or *")
                CronPartField(stringResource(R.string.cron_field_month), month, { month = it; preset = "custom" }, "1-12 or *")
                CronPartField(stringResource(R.string.cron_field_weekday), weekday, { weekday = it; preset = "custom" }, "0-7, Sunday=0/7")
                Text(stringResource(R.string.preview_2, cronSummary(expression).resolve()), fontSize = 12.sp, color = OmniTheme.status.warn)
                Text(expression, fontSize = 12.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.label_optional)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text(stringResource(R.string.command)) },
                    textStyle = LocalTextStyle.current.copy(fontFamily = OmniFonts.mono, fontSize = 12.sp),
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = {
                    val label = name.trim().takeIf { it.isNotBlank() }?.let { " # OmniTerm: $it" } ?: ""
                    onSave("$expression ${command.trim()}$label")
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = { attemptDismiss() }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun CronPresetChips(preset: String, onPreset: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        listOf(
            "hourly" to stringResource(R.string.cron_preset_hourly),
            "daily" to stringResource(R.string.cron_preset_daily),
            "weekly" to stringResource(R.string.cron_preset_weekly),
            "monthly" to stringResource(R.string.cron_preset_monthly),
        ).forEach { (key, label) ->
            FilterChip(
                selected = preset == key,
                onClick = { onPreset(key) },
                label = { Text(label, fontSize = 11.sp) },
            )
        }
    }
    if (preset == "custom") {
        Text(stringResource(R.string.cron_preset_custom), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CronPartField(label: String, value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { raw -> onChange(raw.filter { it.isDigit() || it in setOf('*', '/', ',', '-') }.take(24)) },
        label = { Text(label) },
        placeholder = { Text(hint) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        modifier = modifier.fillMaxWidth(),
    )
}

private fun String.cronPart(index: Int): String =
    split(Regex("\\s+")).getOrNull(index) ?: "*"

private fun cronPresetFor(expression: String?): String =
    when (expression?.trim()) {
        "0 * * * *" -> "hourly"
        "0 2 * * *" -> "daily"
        "0 2 * * 0" -> "weekly"
        "0 2 1 * *" -> "monthly"
        else -> "custom"
    }

private fun isCronPartValid(part: String, min: Int, max: Int): Boolean {
    if (part == "*") return true
    val cleaned = part.removePrefix("*/")
    return cleaned.split(",", "-").all { token ->
        token == "*" || token.toIntOrNull()?.let { it in min..max } == true
    }
}

/**
 * A schedule in words.
 *
 * Previously this recognised only the four presets this screen can create, so every schedule
 * written by hand -- including the every-five-minutes step form, probably the most common cron line
 * in existence -- was labelled "Custom schedule". The card then showed a name that described
 * nothing, next to a Delete button.
 *
 * Still deliberately conservative: anything whose shape is not read confidently says so, because a
 * confident wrong sentence about when someone's job runs is worse than admitting it is unusual.
 */
internal fun cronSummary(expression: String): UiText {
    val trimmed = expression.trim()
    CRON_SHORTHANDS[trimmed]?.let { return it }

    val parts = trimmed.split(Regex("\\s+"))
    if (parts.size != 5) return UiText.Res(R.string.cron_custom_schedule)
    val (minute, hour, day, month, weekday) = parts.let {
        Quintuple(it[0], it[1], it[2], it[3], it[4])
    }

    val everyDate = day == "*" && month == "*"
    val everyDay = everyDate && weekday == "*"
    val minuteValue = minute.toIntOrNull()
    val time = cronTimeOfDay(minute, hour)
    val minuteStep = if (minute.startsWith("*/")) minute.removePrefix("*/").toIntOrNull() else null
    val hourStep = if (hour.startsWith("*/")) hour.removePrefix("*/").toIntOrNull() else null

    return when {
        minuteStep != null && hour == "*" && everyDay ->
            UiText.Plural(R.plurals.cron_every_minutes, minuteStep)
        minute == "*" && hour == "*" && everyDay -> UiText.Plural(R.plurals.cron_every_minutes, 1)
        hourStep != null && everyDay && minuteValue != null ->
            UiText.Res(
                R.string.cron_every_hours_at_past,
                listOf(UiText.Plural(R.plurals.cron_every_hours, hourStep), UiText.Raw(minute.padStart(2, '0'))),
            )
        // On the hour is "every hour"; any other offset has to be said, or two different schedules
        // read identically.
        hour == "*" && everyDay && minuteValue != null ->
            if (minute == "0") UiText.Plural(R.plurals.cron_every_hours, 1)
            else UiText.Res(R.string.cron_every_hour_at_past, listOf(UiText.Raw(minute.padStart(2, '0'))))
        time == null -> UiText.Res(R.string.cron_custom_schedule)
        everyDay -> UiText.Res(R.string.cron_every_day_at, listOf(UiText.Raw(time)))
        everyDate -> UiText.Res(R.string.cron_at, listOf(cronWeekdayName(weekday), UiText.Raw(time)))
        month == "*" && weekday == "*" && day.toIntOrNull() != null ->
            UiText.Res(R.string.cron_monthly_on_day_at, listOf(day.toInt(), UiText.Raw(time)))
        else -> UiText.Res(R.string.cron_custom_schedule)
    }
}

private data class Quintuple(
    val a: String, val b: String, val c: String, val d: String, val e: String,
)

private operator fun Quintuple.component1() = a
private operator fun Quintuple.component2() = b
private operator fun Quintuple.component3() = c
private operator fun Quintuple.component4() = d
private operator fun Quintuple.component5() = e

/** `HH:MM`, or null when either field is not a plain number. */
private fun cronTimeOfDay(minute: String, hour: String): String? {
    val m = minute.toIntOrNull() ?: return null
    val h = hour.toIntOrNull() ?: return null
    return "%02d:%02d".format(h, m)
}

private val CRON_SHORTHANDS = mapOf(
    "@reboot" to UiText.Res(R.string.cron_at_every_boot),
    "@yearly" to UiText.Res(R.string.cron_once_a_year),
    "@annually" to UiText.Res(R.string.cron_once_a_year),
    "@monthly" to UiText.Res(R.string.cron_monthly_on_day_at, listOf(1, UiText.Raw("00:00"))),
    "@weekly" to UiText.Res(R.string.cron_at, listOf(UiText.Res(R.string.cron_every_sunday), UiText.Raw("00:00"))),
    "@daily" to UiText.Res(R.string.cron_every_day_at, listOf(UiText.Raw("00:00"))),
    "@midnight" to UiText.Res(R.string.cron_every_day_at, listOf(UiText.Raw("00:00"))),
    "@hourly" to UiText.Plural(R.plurals.cron_every_hours, 1),
)

private val CRON_WEEKDAY_NAMES = mapOf(
    "0" to UiText.Res(R.string.cron_every_sunday), "7" to UiText.Res(R.string.cron_every_sunday),
    "1" to UiText.Res(R.string.cron_every_monday), "2" to UiText.Res(R.string.cron_every_tuesday),
    "3" to UiText.Res(R.string.cron_every_wednesday), "4" to UiText.Res(R.string.cron_every_thursday),
    "5" to UiText.Res(R.string.cron_every_friday), "6" to UiText.Res(R.string.cron_every_saturday),
    "1-5" to UiText.Res(R.string.cron_every_weekday), "6,0" to UiText.Res(R.string.cron_every_weekend_day),
    "0,6" to UiText.Res(R.string.cron_every_weekend_day),
)

private fun cronWeekdayName(weekday: String): UiText =
    CRON_WEEKDAY_NAMES[weekday.trim()] ?: UiText.Res(R.string.cron_on_a_schedule)

@Composable
fun OverviewTab(viewModel: AppViewModel, srv: ServerEntity) {
    // Seed instantly from the shared telemetry map so switching hosts shows cached values right
    // away, then trigger a single fresh fetch. Continuous updates are driven by the central
    // telemetry poller (which keeps hostMetrics live) instead of a second redundant SSH loop here.
    SafeLaunchedEffect(srv.id) {
        viewModel.seedHostMetricsFromCache(srv.id)
        viewModel.loadHostMetrics()
    }
    val currentMetrics = viewModel.currentMetricsForServer(srv.id)
    val metricsAvailable = currentMetrics != null
    val m = currentMetrics ?: HostMetrics.EMPTY
    val spark = viewModel.fetchCachedSparkline(srv.id)
    val ramSpark = viewModel.fetchCachedRamSparkline(srv.id)
    val sparkTimes = viewModel.fetchCachedSparklineTimestamps(srv.id)
    val measurementSystem = viewModel.measurementSystem

    OverflowLazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        if (!metricsAvailable) {
            item {
                OmniCard(modifier = Modifier.fillMaxWidth()) {
                    if (viewModel.metricsLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(viewModel.metricsErrorsById[srv.id] ?: "Waiting for verified CPU, memory and disk metrics.")
                    TextButton(onClick = { viewModel.loadHostMetrics(manual = true) }, enabled = !viewModel.metricsLoading) { Text(stringResource(R.string.retry_metrics)) }
                }
            }
        }
        // The header's "Updated Ns ago" text is the single refresh indicator — no separate spinner here.
        item {
            OmniCard(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    // Weighted, so the figure beside it is measured first and never breaks.
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.cpu_utilisation), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text(if (metricsAvailable) stringResource(R.string.load, m.load1, m.load5, m.load15) else stringResource(R.string.current_load_unavailable), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        m.cpuTempC?.let {
                            Text(
                                stringResource(R.string.temp, formatTemperature(it, measurementSystem)),
                                fontSize = 12.sp,
                                color = if (it >= 80f) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(if (metricsAvailable) "${UsageShare.clamp(m.cpuPercent).roundToInt()}%" else "—", fontSize = 28.sp, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurface)
                }
                Spacer(modifier = Modifier.height(12.dp))
                MetricLineChart(
                    points = spark,
                    timestamps = sparkTimes,
                    color = MaterialTheme.colorScheme.primary,
                    label = stringResource(R.string.cpu_utilisation_2),
                    unit = "%",
                )
                if (m.perCoreCpu.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(stringResource(R.string.per_core, m.perCoreCpu.size), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(4.dp))
                    // Two cores per row (Direction A): any core count works, odd counts leave a half row.
                    m.perCoreCpu.chunked(2).forEachIndexed { rowIndex, pair ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(vertical = 2.dp),
                        ) {
                            pair.forEachIndexed { colIndex, reading ->
                                val v = UsageShare.clamp(reading)
                                MetricBar(
                                    value = "${v.roundToInt()}%",
                                    label = "c${rowIndex * 2 + colIndex}",
                                    modifier = Modifier.weight(1f),
                                    color = usageLevelColor(v, OmniTheme.status, normal = MaterialTheme.colorScheme.onSurface),
                                    percent = v,
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        item { MemoryOccupancyCard(if (metricsAvailable) m else null, ramSpark, sparkTimes) }

        if (metricsAvailable) {
        item {
            OmniCard(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.disk_mounts), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    if (m.diskReadPerSec > 0 || m.diskWritePerSec > 0) {
                        Text(
                            "R ${RemoteParsers.humanBytes(m.diskReadPerSec)}/s · W ${RemoteParsers.humanBytes(m.diskWritePerSec)}/s",
                            fontSize = 10.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                // All real mounts when available; fall back to the root summary otherwise.
                val mounts = m.disks.ifEmpty {
                    if (m.diskTotalBytes > 0) listOf(DiskUsage("/", "", m.diskTotalBytes, m.diskUsedBytes)) else emptyList()
                }
                // A bare "—" reads as "this host has no disks", which is wrong and unhelpful when the
                // truth is that the probe was blocked. If the host told us why, say so.
                val disksUnavailable = m.unavailable["DISKS"] ?: m.unavailable["DISK"]
                if (mounts.isEmpty() && disksUnavailable != null) {
                    Text(
                        disksUnavailable,
                        fontSize = 11.sp,
                        color = OmniTheme.status.warn,
                    )
                } else if (mounts.isEmpty()) {
                    Text("—", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    mounts.forEach { d ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text(d.mount, fontSize = 14.sp, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (d.health.isNotBlank()) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        d.health,
                                        fontSize = 10.sp, fontFamily = OmniFonts.mono,
                                        color = if (d.health.equals("Passed", true) || d.health.equals("OK", true)) OmniTheme.status.ok else OmniTheme.status.error,
                                    )
                                }
                            }
                            Text(
                                "${RemoteParsers.humanBytes(d.usedBytes)} / ${RemoteParsers.humanBytes(d.totalBytes)} (${d.percent.roundToInt()}%)",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        GaugeBar(value = d.percent, color = OmniTheme.status.accent, height = 6.dp)
                    }
                    // The root summary can succeed while the full per-mount listing is blocked, so
                    // explain the partial result rather than quietly showing one row.
                    if (m.disks.isEmpty() && disksUnavailable != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(disksUnavailable, fontSize = 10.sp, color = OmniTheme.status.warn)
                    }
                }
            }
        }

        item {
            OmniCard(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.network), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text(stringResource(R.string.tcp, m.tcpConnections), fontSize = 11.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "↓ ${RemoteParsers.humanBytes(m.netRxPerSec)}/s   ↑ ${RemoteParsers.humanBytes(m.netTxPerSec)}/s",
                    fontSize = 14.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurface,
                )
                if (m.netInterfaces.isEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(stringResource(R.string.per_interface_rates_appear_after_the), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    m.netInterfaces.forEach { iface ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(iface.name, fontSize = 12.sp, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold)
                            Text(
                                "↓${RemoteParsers.humanBytes(iface.rxPerSec)}/s ↑${RemoteParsers.humanBytes(iface.txPerSec)}/s",
                                fontSize = 11.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            stringResource(R.string.total, RemoteParsers.humanBytes(iface.rxBytes), RemoteParsers.humanBytes(iface.txBytes)),
                            fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            OmniCard(modifier = Modifier.fillMaxWidth()) {
                SectionHeader("System", modifier = Modifier.padding(0.dp))
                if (m.os.isNotBlank()) StatRow("OS", m.os)
                StatRow("Uptime", formatUptime(m.uptimeSeconds))
                StatRow("Processes", if (m.procCount > 0) m.procCount.toString() else "—")
                StatRow("Latency", if (srv.status == "online") "${srv.lastLatency} ms" else "—")
                StatRow("Status", if (srv.status == "online") "Online" else viewModel.offlineLabel(srv.id))
            }
        }

        }
        item { MetricHistoryCard(viewModel, srv, MaterialTheme.colorScheme.primary) }
    }
}



@Composable
private fun StatRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
    }
}

/** One figure in a process row: the value over its label, red when [busy]. */
@Composable
private fun ProcessStat(value: String, label: String, busy: Boolean) {
    Column(horizontalAlignment = Alignment.End) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (busy) OmniTheme.status.error else MaterialTheme.colorScheme.onSurface)
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private class KillWording(
    val signal: Int,
    @StringRes val button: Int,
    @StringRes val title: Int,
    @StringRes val message: Int,
    @StringRes val confirm: Int,
    val color: Color,
)

/** The gentle and the forced way to end a process; Windows has no signals, so it says taskkill. */
@Composable
@ReadOnlyComposable
private fun killWordings(windows: Boolean): List<KillWording> = if (windows) listOf(
    KillWording(15, R.string.end_process_button, R.string.end_process_q, R.string.ask_pid_to_close_with_taskkill, R.string.end_process, OmniTheme.status.warn),
    KillWording(9, R.string.force_end_process_button, R.string.force_end_process_q, R.string.force_end_pid_with_taskkill, R.string.force_end_process, OmniTheme.status.error),
) else listOf(
    KillWording(15, R.string.kill_15, R.string.send_sigterm, R.string.gracefully_terminate_pid_with_kill_15, R.string.kill_15_2, OmniTheme.status.warn),
    KillWording(9, R.string.kill_9, R.string.force_kill_sigkill, R.string.forcibly_kill_pid_with_kill_9, R.string.kill_9_2, OmniTheme.status.error),
)

@Composable
fun ProcessesTab(viewModel: AppViewModel, srv: ServerEntity) {
    // Real process list from `ps` over SSH, with a second of disk and GPU sampling; reloads on
    // host change. A sort change re-sorts what is loaded.
    SafeLaunchedEffect(srv.id) { viewModel.loadProcesses() }
    val simProcesses = viewModel.processes
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    val windows = RemoteCommands.normaliseOs(viewModel.knownOs(srv)) == "Windows"

    Column(modifier = Modifier.fillMaxSize()) {
        val processesError = viewModel.processesError
        if (processesError != null && simProcesses.isEmpty() && !viewModel.processesLoading) {
            RemoteErrorPanel(
                title = stringResource(R.string.monitor_processes_failed),
                error = processesError,
                hint = null,
                onRetry = { viewModel.loadProcesses() },
            )
            return@Column
        }
        // Until the first read lands, whether the host reports disk and GPU use is unknown: showing
        // the sort chips then would show CPU and MEM alone and add DISK and GPU a moment later.
        val firstRead = viewModel.processesLoading && simProcesses.isEmpty()
        if (firstRead) {
            LoadingState(label = stringResource(R.string.reading_the_process_list))
        } else if (viewModel.processesLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }
        OverflowLazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            // A refresh re-sorts by use: pulled at the top, the list showed wherever the old top
            // process had moved to and hid the new busiest ones above it.
            state = rememberTopAnchoredLazyListState(
                order = Triple(srv.id, viewModel.shownProcessSort, viewModel.processSortDirection),
                keys = simProcesses.map { it.pid },
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // They scroll with the list: fixed above it, they left it no room on a low screen with large text.
            viewModel.processMissingTool?.takeIf { !firstRead && it == HostTool.NvidiaSmi }?.let { tool ->
                item(key = "tool") {
                    HostToolNotice(
                        viewModel, srv, tool, stringResource(R.string.processes_gpu_tool_missing),
                        Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) { viewModel.loadProcesses() }
                }
            }
            if (!firstRead) item(key = "sort") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    // The sort chips: one per reading, an arrow on the one in use; a second tap turns it round.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SortChips(
                            SortFields(
                                fields = listOfNotNull(
                                    ProcessSort.Cpu,
                                    ProcessSort.Mem,
                                    ProcessSort.Disk.takeIf { viewModel.processDiskReported },
                                    ProcessSort.Gpu.takeIf { viewModel.processGpuReported },
                                ),
                                choice = SortChoice(viewModel.shownProcessSort, viewModel.processSortDirection),
                                naturalUp = { false },
                                label = { stringResource(it.label) },
                                onChoose = viewModel::sortProcessesBy,
                                tag = { "processes.sort.${it.settingValue}" },
                            ),
                        )
                    }
                    Text(stringResource(R.string.procs, simProcesses.size), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!viewModel.processesLoading && simProcesses.isEmpty()) item(key = "empty") {
                // Every host runs *something*, so an empty list after a read is the parse failing, not
                // an idle machine; "no processes" would be a confident false statement about the host.
                Box(Modifier.fillMaxWidth().fillParentMaxHeight(0.5f), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.the_process_list_came_back_empty),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("monitor.processes.empty"),
                    )
                }
            }
            uniqueItems(simProcesses, key = { it.pid }) { proc ->
                val isExpanded = viewModel.expandedProcessPid == proc.pid
                OmniCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem(fadeInSpec = OmniMotion.effects(), placementSpec = OmniMotion.listPlacement, fadeOutSpec = OmniMotion.effects())
                        .clickable {
                            viewModel.expandedProcessPid = if (isExpanded) null else proc.pid
                        }
                ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(proc.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    if (proc.state.isNotBlank()) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        OmniBadge(proc.state, color = if (proc.state == "R") OmniTheme.status.ok else OmniTheme.status.info)
                                    }
                                }
                                Text(
                                    stringResource(R.string.pid, proc.pid, proc.owner) + (if (proc.uptime.isNotBlank()) " · up ${proc.uptime}" else ""),
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                // A share of the whole machine, 0-100, like the host CPU card; the cores' worth
                                // is the second line ("12% · 0.5 core"). Without a core count the raw
                                // per-core figure says so ("350% of one core") rather than pass for a share.
                                val cores = if (proc.cpuNormalised && !proc.cpu.isNaN()) UsageShare.formatTenths(proc.cpuCores) else null
                                ProcessStat(
                                    when {
                                        proc.cpu.isNaN() -> "—"
                                        proc.cpuNormalised -> "${UsageShare.formatTenths(proc.cpu)}%"
                                        else -> stringResource(R.string.process_cpu_of_one_core, proc.cpu.roundToInt())
                                    },
                                    if (cores != null && cores != "0") {
                                        stringResource(R.string.cpu_2) + " · " + stringResource(
                                            if (proc.cpuCores > 1f) R.string.process_cpu_cores_many else R.string.process_cpu_cores,
                                            cores,
                                        )
                                    } else stringResource(R.string.cpu_2),
                                    busy = proc.cpu > 20f,
                                )
                                ProcessStat("${UsageShare.formatTenths(UsageShare.clamp(proc.mem))}%", stringResource(R.string.mem_2), busy = proc.mem > 20f)
                                if (viewModel.processDiskReported) {
                                    ProcessStat(
                                        proc.disk?.let { "${RemoteParsers.humanBytes(it.totalBytesPerSecond)}/s" } ?: "—",
                                        stringResource(R.string.disk_2),
                                        busy = (proc.disk?.totalBytesPerSecond ?: 0L) > 10L * 1024 * 1024,
                                    )
                                }
                                if (viewModel.processGpuReported) {
                                    ProcessStat(
                                        proc.gpu?.let { "${it.roundToInt()}%" } ?: "—",
                                        stringResource(R.string.gpu_2),
                                        busy = (proc.gpu ?: 0f) > 20f,
                                    )
                                }
                            }
                        }

                        if (isExpanded) {
                            androidx.compose.material3.HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Text(stringResource(R.string.virtual_memory_size_vms, proc.vms), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            proc.disk?.let { disk ->
                                Text(
                                    stringResource(
                                        R.string.disk_read_write_per_second,
                                        RemoteParsers.humanBytes(disk.readBytesPerSecond),
                                        RemoteParsers.humanBytes(disk.writeBytesPerSecond),
                                    ),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                            ) {
                                val wordings = killWordings(windows)
                                fun askKill(kill: KillWording) {
                                    confirm.ask(
                                        confirm.str(kill.title),
                                        confirm.str(kill.message, proc.pid, proc.name),
                                        confirmLabel = confirm.str(kill.confirm),
                                    ) {
                                        viewModel.killProcess(proc.pid, kill.signal)
                                        viewModel.expandedProcessPid = null
                                    }
                                }
                                val end = wordings.first()
                                OmniActionButton(
                                    label = stringResource(end.button),
                                    onClick = { askKill(end) },
                                    containerColor = end.color,
                                    small = true,
                                    modifier = Modifier.testTag("monitor.process.${proc.pid}.end"),
                                )
                                ActionMenuButton(
                                    testTag = "monitor.process.${proc.pid}.menu",
                                    actions = wordings.drop(1).map { kill ->
                                        MenuAction(
                                            label = stringResource(kill.button),
                                            testTag = "monitor.process.${proc.pid}.force",
                                            destructive = true,
                                            onClick = { askKill(kill) },
                                        )
                                    },
                                )
                            }
                        }
                }
            }
        }
    }
}

@Composable
fun ServicesTab(viewModel: AppViewModel, srv: ServerEntity) {
    SafeLaunchedEffect(srv.id) { viewModel.loadServices() }
    val simServices = viewModel.services
    // One stream at a time: a second tap superseded (cancelled and restarted) the command that
    // was still running, so the row's controls wait for it instead.
    val busy = viewModel.actionStreamRunning
    val confirm = rememberConfirm()
    ConfirmHost(confirm)

    Column(modifier = Modifier.fillMaxSize()) {
        val servicesError = viewModel.servicesError
        if (servicesError != null && simServices.isEmpty() && !viewModel.servicesLoading) {
            RemoteErrorPanel(
                title = stringResource(R.string.monitor_services_failed),
                error = servicesError,
                hint = null,
                onRetry = { viewModel.loadServices() },
            )
            return@Column
        }
        if (viewModel.servicesUnsupported && simServices.isEmpty() && !viewModel.servicesLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.this_host_runs_neither_systemd_nor),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("monitor.services.unsupported"),
                )
            }
            return@Column
        }
        if (viewModel.servicesLoading && simServices.isEmpty()) {
            LoadingState()
        } else if (viewModel.servicesLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }
        OverflowLazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!viewModel.servicesLoading && simServices.isEmpty()) item { EmptyState(stringResource(R.string.no_services_returned)) }
            uniqueItems(simServices, key = { it.name }) { svc ->
                OmniCard(modifier = Modifier.fillMaxWidth().animateItem(fadeInSpec = OmniMotion.effects(), placementSpec = OmniMotion.listPlacement, fadeOutSpec = OmniMotion.effects())) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    StatusDot(online = svc.status == "running", size = 8.dp, contentDescription = svc.status)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(svc.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, fontFamily = OmniFonts.mono)
                                }
                                Text(svc.desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }

                            OmniBadge(
                                svc.subState,
                                color = when(svc.subState) {
                                    "active" -> OmniTheme.status.ok
                                    "failed" -> OmniTheme.status.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                        ) {
                            // Anything not running may still be restarted: "dead" is also an active one-shot.
                            val restart = {
                                confirm.ask(
                                    confirm.str(R.string.restart_3, svc.name),
                                    confirm.str(R.string.service_restart_explained, svc.name),
                                    confirmLabel = confirm.str(R.string.restart),
                                ) { viewModel.runServiceCommand(svc.name, "restart") }
                            }
                            if (svc.status == "running") {
                                OmniActionButton(
                                    label = stringResource(R.string.restart),
                                    onClick = restart,
                                    small = true,
                                    enabled = !busy,
                                    modifier = Modifier.testTag("monitor.service.${svc.name}.restart"),
                                )
                                OmniActionButton(
                                    label = stringResource(R.string.stop),
                                    onClick = {
                                        confirm.ask(
                                            confirm.str(R.string.stop_3, svc.name),
                                            confirm.str(R.string.service_stop_explained, svc.name),
                                            confirmLabel = confirm.str(R.string.stop),
                                        ) { viewModel.runServiceCommand(svc.name, "stop") }
                                    },
                                    containerColor = OmniTheme.status.error,
                                    small = true,
                                    enabled = !busy,
                                    modifier = Modifier.testTag("monitor.service.${svc.name}.stop"),
                                )
                            } else {
                                OmniActionButton(
                                    label = stringResource(R.string.start),
                                    onClick = { viewModel.runServiceCommand(svc.name, "start") },
                                    containerColor = OmniTheme.status.ok,
                                    small = true,
                                    enabled = !busy,
                                    modifier = Modifier.testTag("monitor.service.${svc.name}.start"),
                                )
                            }
                            ActionMenuButton(
                                testTag = "monitor.service.${svc.name}.menu",
                                actions = listOfNotNull(
                                    // journalctl is the only source with a unit filter; Windows has none.
                                    if (RemoteCommands.hasUnixShell(viewModel.knownOs(srv))) MenuAction(
                                        label = stringResource(R.string.logs),
                                        testTag = "monitor.service.${svc.name}.logs",
                                        onClick = { viewModel.openServiceLogs(svc.name) },
                                    ) else null,
                                    if (svc.status != "running") MenuAction(
                                        label = stringResource(R.string.restart),
                                        testTag = "monitor.service.${svc.name}.restart",
                                        enabled = !busy,
                                        onClick = restart,
                                    ) else null,
                                    if (svc.enabled) MenuAction(
                                        label = stringResource(R.string.disable),
                                        testTag = "monitor.service.${svc.name}.disable",
                                        destructive = true,
                                        enabled = !busy,
                                        onClick = {
                                            confirm.ask(confirm.str(R.string.disable_2, svc.name), confirm.str(R.string.stop_from_starting_at_boot, svc.name), confirmLabel = confirm.str(R.string.disable)) {
                                                viewModel.runServiceCommand(svc.name, "disable")
                                            }
                                        },
                                    ) else MenuAction(
                                        label = stringResource(R.string.enable),
                                        testTag = "monitor.service.${svc.name}.enable",
                                        enabled = !busy,
                                        onClick = { viewModel.runServiceCommand(svc.name, "enable") },
                                    ),
                                ),
                            )
                        }
                }
            }
        }
    }
}

@Composable
fun LogsTab(viewModel: AppViewModel) {
    val loadedLogs = viewModel.logs

    // Pull real journalctl output; refresh every 5s while "LIVE" is on and the activity is
    // resumed — a stopped screen must not keep issuing journalctl loads in the background.
    var resumed by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    SafeLaunchedEffect(viewModel.selectedServerId, viewModel.logFilterType, viewModel.logUnitFilter, viewModel.isLogsLive, resumed) {
        if (!resumed) return@SafeLaunchedEffect
        while (true) {
            viewModel.loadLogs(viewModel.logFilterType)
            if (!viewModel.isLogsLive) break
            delay(5000)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (viewModel.logsLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                val filters = listOf(
                    "ALL" to R.string.all,
                    "INFO" to R.string.log_level_info,
                    "WARN" to R.string.log_level_warn,
                    "ERROR" to R.string.log_level_error,
                )
                filters.forEach { (flt, label) ->
                    FilterChip(
                        selected = viewModel.logFilterType == flt,
                        onClick = { viewModel.logFilterType = flt },
                        label = { Text(stringResource(label), fontSize = 11.sp) },
                        modifier = Modifier.testTag("monitor.logs.filter.$flt"),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.live), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Switch(
                    checked = viewModel.isLogsLive,
                    onCheckedChange = { viewModel.isLogsLive = it },
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
        viewModel.logUnitFilter?.let { unit ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.logs_for_unit, unit), fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { viewModel.clearLogUnitFilter() }) { Text(stringResource(R.string.clear)) }
            }
        }

        val logsError = viewModel.logsError
        if (logsError != null && loadedLogs.isEmpty()) {
            RemoteErrorPanel(
                title = stringResource(R.string.monitor_logs_failed),
                error = logsError,
                hint = null,
                onRetry = { viewModel.loadLogs(viewModel.logFilterType) },
            )
        } else if (viewModel.logsUnsupported && loadedLogs.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (viewModel.logUnitFilter != null) R.string.no_journalctl_for_unit_logs else R.string.no_readable_log_source),
                    color = OmniBlackPane.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(24.dp),
                )
            }
        } else if (loadedLogs.isEmpty() && !viewModel.logsAnswered) {
            LoadingState()
        } else if (loadedLogs.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when {
                        viewModel.logFilterType != "ALL" -> stringResource(R.string.no_log_entries_at_level, RemoteCommands.JOURNAL_LINES)
                        viewModel.logUnitFilter != null -> stringResource(R.string.no_log_entries_for_unit)
                        else -> stringResource(R.string.no_log_entries)
                    },
                    color = OmniBlackPane.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(24.dp),
                )
            }
        } else
        SelectionContainer(modifier = Modifier.fillMaxWidth().weight(1f)) {
            // journalctl lists oldest first, so the newest entries are at the end: follow them.
            OverflowLazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .padding(8.dp),
                state = rememberTailFollowingLazyListState(loadedLogs),
            ) {
                items(loadedLogs) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Text(
                            text = "[${entry.time}]",
                            color = OmniBlackPane.muted,
                            fontFamily = OmniFonts.mono,
                            fontSize = 11.sp,
                            modifier = Modifier.width(72.dp)
                        )
                        Text(
                            text = entry.level.padEnd(5),
                            color = when (entry.level) {
                                "ERROR" -> OmniBlackPane.status.error
                                "WARN" -> OmniBlackPane.status.warn
                                else -> OmniBlackPane.status.info
                            },
                            fontSize = 11.sp,
                            fontFamily = OmniFonts.mono,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(48.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${entry.source}: ${entry.message}",
                                color = Color.White,
                                fontFamily = OmniFonts.mono,
                                fontSize = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Monitor's live memory: how much is in use of [metrics] (null while none has arrived), its gauge and its chart. */
@Composable
internal fun MemoryOccupancyCard(metrics: HostMetrics?, points: List<Float>, timestamps: List<Long>) {
    OmniCard(modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.memory_occupancy), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            if (metrics != null) stringResource(R.string.of_occupied, RemoteParsers.humanBytes(metrics.memUsedBytes), RemoteParsers.humanBytes(metrics.memTotalBytes), metrics.memPercent.roundToInt()) else stringResource(R.string.current_memory_unavailable),
            fontSize = 14.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        // Normal, warning or critical by how full memory is now, the gauge and the chart alike.
        val level = usageLevelColor(metrics?.memPercent ?: 0f, OmniTheme.status)
        GaugeBar(value = metrics?.memPercent ?: 0f, color = level, height = 7.dp, modifier = Modifier.testTag(MEMORY_GAUGE_TAG))
        Spacer(modifier = Modifier.height(12.dp))
        MetricLineChart(
            points = points,
            timestamps = timestamps,
            color = level,
            label = stringResource(R.string.ram_utilisation),
            unit = "%",
            modifier = Modifier.testTag(MEMORY_CHART_TAG),
        )
    }
}

internal const val MEMORY_GAUGE_TAG = "monitor.memory.gauge"
internal const val MEMORY_CHART_TAG = "monitor.memory.chart"

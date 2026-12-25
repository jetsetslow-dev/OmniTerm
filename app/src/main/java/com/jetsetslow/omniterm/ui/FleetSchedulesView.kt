package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.automation.FleetSchedules
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.commandDangerHits
import com.jetsetslow.omniterm.data.HostTags
import com.jetsetslow.omniterm.data.FleetScheduleTiming
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.UnattendedScripts
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import java.text.DateFormatSymbols
import java.util.Locale

/**
 * Fleet's Schedules tab: each schedule with when it runs next and how its last run went, a switch
 * to pause it, Run now, and its editor. Its runs are in Broadcast's history as Scheduled.
 *
 * Idea credit: Termix's Automations (scheduled runs across hosts).
 */
@Composable
internal fun FleetSchedulesView(viewModel: AppViewModel, allHosts: List<ServerEntity>) {
    val schedules by viewModel.fleetSchedules.collectAsStateWithLifecycle()
    val scripts by viewModel.quickScripts.collectAsStateWithLifecycle()
    // The delete confirm is VM-held (pendingFleetScheduleDelete): rotation rebuilds this
    // view around it instead of losing it.
    // Each card's own Run now outcome, said on the card it belongs to (not one notice at
    // the list top). They are the ViewModel's (fleetScheduleRunNowOutcomes), so a
    // rotation cannot vanish one from its card.

    OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize().testTag("fleet.schedules")) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.fleet_schedules_intro), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(
                    onClick = {
                        viewModel.openFleetScheduleEditor(
                            FleetScheduleEntity(name = "", scriptId = 0, mode = viewModel.broadcastTargets.mode.name),
                        )
                    },
                    modifier = Modifier.testTag("fleet.schedules.new"),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text(stringResource(R.string.fleet_schedule_new))
                }
                if (schedules.isEmpty()) {
                    Text(stringResource(R.string.fleet_schedules_empty), fontSize = 12.sp, modifier = Modifier.testTag("fleet.schedules.empty"))
                }
            }
        }
        uniqueItems(schedules, key = { it.id }) { schedule ->
            FleetScheduleCard(
                viewModel, schedule, scripts.firstOrNull { it.id == schedule.scriptId }, allHosts,
                runNowBusy = viewModel.fleetScheduleRunNowBusy[schedule.id] == true,
                runNowOutcome = viewModel.fleetScheduleRunNowOutcomes[schedule.id],
                onRunNow = { viewModel.runFleetScheduleNow(schedule.id) },
                onEdit = { viewModel.openFleetScheduleEditor(schedule) },
                onDelete = { viewModel.beginFleetScheduleDelete(schedule) },
            )
        }
    }

    viewModel.fleetScheduleEditorDrafts.current?.let { draft ->
        FleetScheduleEditor(
            viewModel, draft,
            scripts.filter { it.availableForFleet || it.id == draft.initial.scriptId }, allHosts,
            onDismiss = { viewModel.closeFleetScheduleEditor(draft) },
        )
    }
    viewModel.pendingFleetScheduleDelete?.let { schedule ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelFleetScheduleDelete() },
            title = { Text(stringResource(R.string.fleet_schedule_delete_title)) },
            text = { Text(stringResource(R.string.fleet_schedule_delete_body, schedule.name), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmFleetScheduleDelete() },
                    modifier = Modifier.testTag("fleet.schedule.delete.confirm"),
                ) { Text(stringResource(R.string.delete), color = OmniTheme.status.error) }
            },
            dismissButton = { TextButton(onClick = { viewModel.cancelFleetScheduleDelete() }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun FleetScheduleCard(
    viewModel: AppViewModel,
    schedule: FleetScheduleEntity,
    script: QuickScriptEntity?,
    allHosts: List<ServerEntity>,
    runNowBusy: Boolean,
    runNowOutcome: FleetSchedules.RunNowOutcome?,
    onRunNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val tag = "fleet.schedule.${schedule.id}"
    val toggleLabel = stringResource(R.string.fleet_schedule_toggle_cd, schedule.name)
    OmniCard(modifier = Modifier.fillMaxWidth().testTag(tag), ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(schedule.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    script?.name ?: if (viewModel.quickScriptsRead) {
                        stringResource(R.string.fleet_schedule_script_gone)
                    } else {
                        stringResource(R.string.billing_checking)
                    },
                    fontSize = 12.sp,
                    color = if (script == null && viewModel.quickScriptsRead) OmniTheme.status.error else MaterialTheme.colorScheme.onSurface,
                )
                Text(scheduleTiming(schedule), fontSize = 12.sp, modifier = Modifier.testTag("$tag.timing"))
                Text(
                    savedTargetsSummary(FleetTargets.of(schedule), allHosts),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (!schedule.enabled) stringResource(R.string.fleet_schedule_off)
                    else schedule.nextRunAt?.let { stringResource(R.string.fleet_schedule_next, formatShortDateTime(it)) }.orEmpty(),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("$tag.next"),
                )
            }
            Switch(
                checked = schedule.enabled,
                onCheckedChange = { viewModel.setFleetScheduleEnabled(schedule.id, it) },
                modifier = Modifier.testTag("$tag.toggle").semantics { contentDescription = toggleLabel },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onRunNow,
                enabled = !runNowBusy && script != null,
                modifier = Modifier.testTag("$tag.run"),
            ) { Text(stringResource(R.string.fleet_schedule_run_now)) }
            GroupedActionMenuButton(
                groups = listOf(
                    MenuGroup(
                        null,
                        listOf(MenuAction(stringResource(R.string.edit), "$tag.edit", onClick = onEdit)),
                    ),
                    MenuGroup(
                        R.string.action_group_remove,
                        listOf(
                            MenuAction(stringResource(R.string.delete), "$tag.delete", destructive = true, onClick = onDelete),
                        ),
                    ),
                ),
                testTag = "$tag.more",
                description = stringResource(R.string.more_actions_for, schedule.name),
            )
        }
        if (runNowBusy) {
            Text(stringResource(R.string.fleet_schedule_running), fontSize = 12.sp, color = OmniTheme.status.info, modifier = Modifier.testTag("$tag.running"))
        }
        runNowOutcome?.let { outcome ->
            val (text, color) = when (outcome) {
                FleetSchedules.RunNowOutcome.STARTED -> R.string.fleet_schedule_started to OmniTheme.status.info
                FleetSchedules.RunNowOutcome.ALREADY_RUNNING -> R.string.fleet_schedule_already_running to OmniTheme.status.warn
                FleetSchedules.RunNowOutcome.REFUSED -> R.string.fleet_schedule_not_started to OmniTheme.status.error
            }
            Text(stringResource(text), fontSize = 12.sp, color = color, modifier = Modifier.testTag("$tag.notice"))
        }
        val lastAt = schedule.lastRunAt
        val lastOutcome = schedule.lastOutcome
        if (lastAt != null && lastOutcome != null) {
            Text(stringResource(R.string.fleet_schedule_last), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            TokenUseRow(lastAt, lastOutcome, schedule.lastDetail, schedule.lastRunKey, viewModel::openFleetRun, tag = "$tag.last")
        }
    }
}

/**
 * What saving a schedule whose [targets] match no host right now should do: hosts picked by id
 * that are gone will never come back under that id, so saving is blocked; a group or tag that
 * matches nothing today may match later, so it only warns.
 */
internal enum class FleetScheduleZeroHosts { NONE, BLOCK_EXPLICIT, WARN_GROUP_OR_TAG }

internal fun fleetScheduleZeroHosts(targets: FleetTargets, hostsNow: Int): FleetScheduleZeroHosts = when {
    hostsNow > 0 || targets.isEmpty -> FleetScheduleZeroHosts.NONE
    targets.mode == FleetTargetMode.Servers -> FleetScheduleZeroHosts.BLOCK_EXPLICIT
    else -> FleetScheduleZeroHosts.WARN_GROUP_OR_TAG
}

/** When [schedule] runs, in a line: "Every 30 minutes", "Every day at 03:00", "Every Monday at 03:00". */
@Composable
internal fun scheduleTiming(schedule: FleetScheduleEntity): String {
    val time = FleetScheduleTiming.formatTime(schedule.minuteOfDay)
    return when (schedule.repeat) {
        FleetScheduleTiming.EVERY -> schedule.everyMinutes.let { minutes ->
            if (minutes % 60 == 0) pluralStringResource(R.plurals.fleet_schedule_every_hours, minutes / 60, minutes / 60)
            else pluralStringResource(R.plurals.fleet_schedule_every_minutes, minutes, minutes)
        }
        FleetScheduleTiming.WEEKLY -> stringResource(R.string.fleet_schedule_weekly_at, dayName(schedule.dayOfWeek, short = false), time)
        else -> stringResource(R.string.fleet_schedule_daily_at, time)
    }
}

/** Day [day], 1 Monday to 7 Sunday, in the phone's language. DateFormatSymbols counts from Sunday, 1. */
private fun dayName(day: Int, short: Boolean): String {
    val symbols = DateFormatSymbols.getInstance(Locale.getDefault())
    return (if (short) symbols.shortWeekdays else symbols.weekdays)[day.coerceIn(1, 7) % 7 + 1]
}

/**
 * A schedule's editor: its name, its script (one that may run with nobody there), its hosts
 * (picked here with Broadcast's own picker, or taken from Broadcast's picks or a saved set),
 * when it repeats, and its notification.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FleetScheduleEditor(
    viewModel: AppViewModel,
    draft: FleetScheduleDraft,
    scripts: List<QuickScriptEntity>,
    allHosts: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    val sets by viewModel.fleetTargetSets.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    // Every field below is the draft's own state (see FleetScheduleDraft): rotation
    // rebuilds this editor around the same unsaved picks instead of seeding afresh.
    var name by draft.nameState
    var scriptId by draft.scriptIdState
    var targets by draft.targetsState
    var repeat by draft.repeatState
    var everyMinutes by draft.everyMinutesState
    var timeText by draft.timeTextState
    var dayOfWeek by draft.dayOfWeekState
    var notify by draft.notifyState
    // Nothing picked yet: the hosts are the next thing to choose, so the picker is already open.
    var targetsExpanded by rememberSaveable { mutableStateOf(targets.isEmpty) }
    // The script picker is VM-held (fleetScheduleScriptPickerOpen): rotation with it open
    // rebuilds this editor around it instead of dropping back to the form.
    val confirm = rememberVmConfirm(viewModel, "fleet.schedule.editor")
    ConfirmHost(confirm)
    val dirty = draft.isDirty()
    val discardSubject = stringResource(R.string.discard_subject_schedule)
    fun attemptDismiss() {
        if (draft.saving) return
        if (dirty) {
            confirm.askDiscardUnsavedEdits(discardSubject) { onDismiss() }
        } else {
            onDismiss()
        }
    }

    val script = scripts.firstOrNull { it.id == scriptId }
    // Remembered on the script: the danger scan otherwise reruns on every recomposition.
    val problem = remember(script) {
        script?.let { UnattendedScripts.problem(it, commandDangerHits(it.command), UnattendedScripts.Runner.SCHEDULE) }
    }
    val minuteOfDay = FleetScheduleTiming.parseTime(timeText)
    val needsTime = repeat != FleetScheduleTiming.EVERY
    val hostsNow = allHosts.count(targets::matches)
    // The picker lists the groups and tags the fleet actually has, plus this schedule's own
    // picks, so a group whose hosts all left can still be unpicked here.
    val targetGroups = (allHosts.mapNotNull { it.groupName?.takeIf { group -> group.isNotBlank() } } + targets.groups)
        .distinct().sorted()
    val targetTags = fleetTagChoices(HostTags.all(allHosts), targets.tags)
    val zeroHosts = fleetScheduleZeroHosts(targets, hostsNow)
    val canSave = name.isNotBlank() && script != null && problem == null && !targets.isEmpty &&
        zeroHosts != FleetScheduleZeroHosts.BLOCK_EXPLICIT && (!needsTime || minuteOfDay != null)

    AlertDialog(
        onDismissRequest = { attemptDismiss() },
        title = { Text(stringResource(if (draft.entityId == 0) R.string.fleet_schedule_new else R.string.fleet_schedule_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                draft.errorText?.let {
                    Text(it, fontSize = 12.sp, color = OmniTheme.status.error, modifier = Modifier.testTag("fleet.schedule.save.error"))
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(FleetTargets.MAX_NAME) },
                    label = { Text(stringResource(R.string.fleet_schedule_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("fleet.schedule.name"),
                )

                Text(stringResource(R.string.fleet_schedule_script), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                OutlinedButton(onClick = { viewModel.openFleetScheduleScriptPicker() }, modifier = Modifier.fillMaxWidth().testTag("fleet.schedule.script")) {
                    Text(script?.name ?: stringResource(R.string.fleet_schedule_pick_script), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                problem?.let { Text(it, fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("fleet.schedule.problem")) }
                Text(stringResource(R.string.fleet_schedules_unattended), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                Text(stringResource(R.string.fleet_schedule_hosts), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                val targetsSummary =
                    if (targets.isEmpty) stringResource(R.string.fleet_schedule_no_targets)
                    else pluralStringResource(R.plurals.fleet_schedule_hosts_now, hostsNow, savedTargetsSummary(targets, allHosts), hostsNow)
                val targetsToggleLabel =
                    stringResource(if (targetsExpanded) R.string.fleet_schedule_targets_hide else R.string.fleet_schedule_targets_change)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("fleet.schedule.targets")
                        .clickable(role = Role.Button, onClickLabel = targetsToggleLabel) { targetsExpanded = !targetsExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(targetsSummary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(
                        targetsToggleLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (zeroHosts == FleetScheduleZeroHosts.BLOCK_EXPLICIT) {
                    Text(
                        stringResource(R.string.fleet_schedule_no_hosts_blocked),
                        fontSize = 12.sp,
                        color = OmniTheme.status.error,
                        modifier = Modifier.testTag("fleet.schedule.zero.blocked"),
                    )
                } else if (zeroHosts == FleetScheduleZeroHosts.WARN_GROUP_OR_TAG) {
                    Text(
                        stringResource(R.string.fleet_schedule_no_hosts_later),
                        fontSize = 12.sp,
                        color = OmniTheme.status.warn,
                        modifier = Modifier.testTag("fleet.schedule.zero.warn"),
                    )
                }
                if (targetsExpanded) {
                    // The same picker Broadcast uses, driven by this editor's own state: picking
                    // hosts for a schedule must not mean leaving for Broadcast and coming back
                    // (owner, 2026-12-12). Every fleet host is pickable here — the pick is
                    // resolved when the schedule runs, not now.
                    FleetTargetPicker(
                        targets = targets,
                        onTargetsChange = { targets = it },
                        srvList = allHosts,
                        profiles = profiles,
                        groups = targetGroups,
                        tags = targetTags,
                        offlinePicks = emptyList(),
                        pickable = { true },
                        onlineHosts = viewModel::allOnlineHosts,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val broadcast = viewModel.broadcastTargets
                        AssistChip(
                            onClick = { targets = broadcast },
                            enabled = !broadcast.isEmpty,
                            label = { Text(stringResource(R.string.fleet_schedule_use_broadcast), fontSize = 12.sp) },
                            modifier = Modifier.testTag("fleet.schedule.targets.broadcast"),
                        )
                        sets.forEach { set ->
                            AssistChip(
                                onClick = { targets = FleetTargets.of(set) },
                                label = { Text(set.name, fontSize = 12.sp) },
                                modifier = Modifier.testTag("fleet.schedule.targets.set.${set.id}"),
                            )
                        }
                    }
                    Text(stringResource(R.string.fleet_schedule_hosts_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Text(stringResource(R.string.fleet_schedule_repeat), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in FleetScheduleTiming.REPEATS) {
                        FilterChip(
                            selected = repeat == choice,
                            onClick = { repeat = choice },
                            label = {
                                Text(
                                    stringResource(
                                        when (choice) {
                                            FleetScheduleTiming.EVERY -> R.string.fleet_schedule_repeat_every
                                            FleetScheduleTiming.WEEKLY -> R.string.fleet_schedule_repeat_weekly
                                            else -> R.string.fleet_schedule_repeat_daily
                                        },
                                    ),
                                    fontSize = 12.sp,
                                )
                            },
                            modifier = Modifier.testTag("fleet.schedule.repeat.$choice").heightIn(min = 48.dp),
                        )
                    }
                }
                if (repeat == FleetScheduleTiming.EVERY) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (minutes in FleetScheduleTiming.EVERY_MINUTES) {
                            FilterChip(
                                selected = everyMinutes == minutes,
                                onClick = { everyMinutes = minutes },
                                label = {
                                    Text(
                                        if (minutes % 60 == 0) stringResource(R.string.fleet_schedule_hours, minutes / 60)
                                        else stringResource(R.string.fleet_schedule_minutes, minutes),
                                        fontSize = 12.sp,
                                    )
                                },
                                modifier = Modifier.testTag("fleet.schedule.every.$minutes").heightIn(min = 48.dp),
                            )
                        }
                    }
                } else {
                    if (repeat == FleetScheduleTiming.WEEKLY) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (day in 1..7) {
                                FilterChip(
                                    selected = dayOfWeek == day,
                                    onClick = { dayOfWeek = day },
                                    label = { Text(dayName(day, short = true), fontSize = 12.sp) },
                                    modifier = Modifier.testTag("fleet.schedule.day.$day").heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = timeText,
                        onValueChange = { timeText = it.take(5) },
                        label = { Text(stringResource(R.string.fleet_schedule_time)) },
                        isError = minuteOfDay == null,
                        supportingText = if (minuteOfDay == null) {
                            { Text(stringResource(R.string.fleet_schedule_time_invalid)) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("fleet.schedule.time"),
                    )
                }
                Text(stringResource(R.string.fleet_schedules_timing_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                RunNotifyPicker(notify, { notify = it }, "fleet.schedule.notify")
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // In view-model scope: success drops the draft itself, so this
                    // editor needs no dismiss call of its own from here.
                    viewModel.saveFleetScheduleDraft(
                        draft,
                        draft.initial.copy(
                            name = name,
                            scriptId = scriptId,
                            repeat = repeat,
                            everyMinutes = everyMinutes,
                            minuteOfDay = minuteOfDay ?: draft.initial.minuteOfDay,
                            dayOfWeek = dayOfWeek,
                            notify = notify,
                        ),
                        targets,
                    )
                },
                enabled = canSave && !draft.saving,
                modifier = Modifier.testTag("fleet.schedule.save"),
            ) { Text(stringResource(if (draft.saving) R.string.saving else R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = { attemptDismiss() }, enabled = !draft.saving) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
    if (viewModel.fleetScheduleScriptPickerOpen) {
        SortedScriptPickerDialog(
            title = stringResource(R.string.automation_pick_script),
            scripts = scripts,
            emptyText = stringResource(R.string.no_scripts_saved_yet),
            onPickScriptId = {
                scriptId = it
                viewModel.closeFleetScheduleScriptPicker()
            },
            onDismiss = { viewModel.closeFleetScheduleScriptPicker() },
        )
    }
}

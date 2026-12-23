package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/** [state]'s word and dot. Stopped is a choice, not a fault, so it is grey unless [failed]. */
@Composable
private fun stateLook(state: StackState, failed: Boolean): Pair<String, DotState> = when (state) {
    StackState.RUNNING -> stringResource(R.string.stack_state_running) to if (failed) DotState.Warning else DotState.Online
    StackState.PARTLY -> stringResource(R.string.stack_state_partly) to DotState.Warning
    StackState.UNHEALTHY -> stringResource(R.string.stack_state_unhealthy) to DotState.Offline
    StackState.RESTARTING -> stringResource(R.string.stack_state_restarting) to DotState.Warning
    StackState.PAUSED -> stringResource(R.string.stack_state_paused) to DotState.Warning
    StackState.STOPPED -> stringResource(R.string.stack_state_stopped) to if (failed) DotState.Offline else DotState.Unknown
    StackState.DOWN -> stringResource(R.string.down) to DotState.Unknown
}

/** One container's state in words: its exit code when it ended with an error, the runtime's own word for a status not known here. */
@Composable
private fun containerLook(container: SimContainer): Pair<String, DotState> {
    val failed = HostChecks.containerProblem(container) != null
    val code = container.exitCode
    return when (container.status.lowercase()) {
        "running", "restarting", "paused" -> stateLook(stackState(listOf(container)), failed)
        "exited" -> if (failed && code != null) stringResource(R.string.stack_state_exited, code) to DotState.Offline
        else stateLook(StackState.STOPPED, false)
        "created" -> stringResource(R.string.stack_state_not_started) to DotState.Unknown
        else -> container.status to DotState.Unknown
    }
}

/** A dot and [text] in one line that wraps rather than cuts: state never rests on colour alone. */
@Composable
private fun StateLine(text: String, dot: DotState, detail: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusDot(dot, size = 8.dp, contentDescription = "")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, color = if (dot == DotState.Unknown) MaterialTheme.colorScheme.onSurfaceVariant else dotColor(dot))
            if (!detail.isNullOrEmpty()) {
                Text(detail, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** What a stack's card can do. The screen decides how each is confirmed; the card only offers them. */
internal class StackCardCallbacks(
    val onAction: (String) -> Unit,
    val onEdit: () -> Unit,
    val onForget: () -> Unit,
    val onPorts: () -> Unit,
    val onToggleServices: () -> Unit,
    /** Opens the images with an update. */
    val onImageUpdates: () -> Unit = {},
)

/**
 * A stack: its name, state and folder, the facts worth a look, two actions its state calls for
 * plus Edit, and every other one under More. [content] holds the services while they are open.
 */
@Composable
internal fun StackCard(
    stack: StackSummary,
    servicesExpanded: Boolean,
    /** False while an action or a deploy runs: a second stream would cancel the first. */
    actionsEnabled: Boolean,
    editEnabled: Boolean,
    editLoading: Boolean,
    callbacks: StackCardCallbacks,
    /** The images of its containers that have an update, by name. */
    updates: List<String> = emptyList(),
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val tag = "infra.stack.${stack.runtime}.${stack.name}"
    OmniCard(modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StackHeading(stack)
            StackFacts(stack, tag, updates, callbacks)
            if (stack.canCompose) {
                StackActions(stack, tag, actionsEnabled, editEnabled, editLoading, callbacks)
            } else if (stack.down != null) {
                // Without its folder Compose can do nothing, but the entry can still be forgotten.
                OmniActionButton(
                    label = stringResource(R.string.forget),
                    onClick = callbacks.onForget,
                    role = OmniButtonRole.Text,
                    modifier = Modifier.testTag("$tag.forget"),
                )
            }
            if (stack.services.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                StackServicesToggle(stack, servicesExpanded, callbacks.onToggleServices)
                content()
            }
        }
    }
}

@Composable
private fun StackHeading(stack: StackSummary) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(
            if (stack.isStandalone) Icons.Filled.ViewInAr else Icons.Filled.Layers,
            contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 1.dp).size(20.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (stack.isStandalone) stringResource(R.string.standalone_containers) else stack.name,
                    fontWeight = FontWeight.Bold, fontSize = 16.sp, fontFamily = OmniFonts.ui,
                )
                RuntimeTag(stack.runtime)
            }
            val (word, dot) = stateLook(stack.state, stack.needsAttention)
            StateLine(
                if (stack.state == StackState.DOWN) word else stringResource(R.string.stack_state_count, word, stack.running, stack.containers.size),
                dot,
            )
            Text(
                when {
                    stack.isStandalone -> stringResource(R.string.standalone_containers_note)
                    stack.canCompose -> stack.workingDir
                    else -> stringResource(R.string.no_compose_metadata_for_stack_actions)
                },
                fontSize = 12.sp, lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = if (stack.canCompose) OmniFonts.mono else OmniFonts.ui,
            )
        }
    }
}

/** Which image has an update and the ports, both to open, and restarts when there were any. Nothing is shown for a zero. */
@Composable
private fun StackFacts(stack: StackSummary, tag: String, updates: List<String>, callbacks: StackCardCallbacks) {
    if (stack.down != null) {
        Text(
            stringResource(R.string.taken_down_its_containers_and_networks),
            fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    if (updates.isEmpty() && stack.portRows.isEmpty() && stack.restarts <= 0) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (updates.isNotEmpty()) {
            FactChip(
                stringResource(R.string.image_update_short, someNames(updates.map(::shortImageName), max = 1)),
                Modifier.testTag("$tag.imageUpdate"), color = MaterialTheme.colorScheme.primary, onClick = callbacks.onImageUpdates,
            )
        }
        if (stack.portRows.isNotEmpty()) {
            val shown = stack.ports.take(MAX_PORTS_SHOWN).joinToString(", ")
            val more = stack.ports.size - MAX_PORTS_SHOWN
            FactChip(
                when {
                    shown.isEmpty() -> stringResource(R.string.stack_ports_internal)
                    more > 0 -> stringResource(R.string.stack_ports_more, shown, more)
                    else -> stringResource(R.string.stack_ports, shown)
                },
                Modifier.testTag("$tag.ports"), onClick = callbacks.onPorts,
            )
        }
        if (stack.restarts > 0) {
            OmniBadge(pluralStringResource(R.plurals.stack_restarts, stack.restarts, stack.restarts), color = OmniTheme.status.warn, singleLine = false)
        }
    }
}

/** A fact that opens more about it: bordered, with an arrow, and a full 48 dp to tap. */
@Composable
internal fun FactChip(label: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, if (color.isSpecified) color else MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = color, modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
    }
}

private const val MAX_PORTS_SHOWN = 3

@Composable
private fun StackActions(
    stack: StackSummary,
    tag: String,
    enabled: Boolean,
    editEnabled: Boolean,
    editLoading: Boolean,
    callbacks: StackCardCallbacks,
) {
    val shown = stackCardActions(stack.state)
    val labels = (STACK_READ_ONLY_ACTIONS + STACK_MUTATING_ACTIONS).toMap()
    HostStatusActions {
        shown.forEach { action ->
            OmniActionButton(
                label = stringResource(labels.getValue(action)),
                onClick = { callbacks.onAction(action) },
                enabled = enabled,
                role = if (action == "up") OmniButtonRole.Filled else OmniButtonRole.Tonal,
                containerColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("$tag.$action"),
            )
        }
        OmniActionButton(
            label = stringResource(R.string.edit),
            onClick = callbacks.onEdit,
            enabled = editEnabled,
            loading = editLoading,
            role = OmniButtonRole.Tonal,
            containerColor = MaterialTheme.colorScheme.primary,
            contentDescription = stringResource(R.string.edit_in_builder),
            modifier = Modifier.testTag("$tag.edit"),
        )
        var open by remember { mutableStateOf(false) }
        Box {
            OmniActionButton(
                label = stringResource(R.string.more_actions),
                onClick = { open = true },
                role = OmniButtonRole.Text,
                contentDescription = stringResource(R.string.more_actions_for, stack.name),
                modifier = Modifier.testTag("$tag.more"),
            )
            val groups = if (stack.down != null) {
                listOf(MenuGroup(StackActionGroup.REMOVE.titleRes, listOf(
                    MenuAction(stringResource(R.string.forget), "$tag.forget", destructive = true, onClick = callbacks.onForget),
                )))
            } else {
                val rest = labels.keys.filter { it !in shown }.groupBy(::stackActionGroup)
                StackActionGroup.entries.map { group ->
                    MenuGroup(group.titleRes, rest[group].orEmpty().map { action ->
                        MenuAction(
                            stringResource(labels.getValue(action)), "$tag.$action", enabled,
                            destructive = group == StackActionGroup.REMOVE,
                        ) { callbacks.onAction(action) }
                    })
                }
            }
            ActionMenu(open, groups) { open = false }
        }
    }
}

@Composable
private fun StackServicesToggle(stack: StackSummary, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = stringResource(if (expanded) R.string.collapse_containers else R.string.expand_containers),
            tint = MaterialTheme.colorScheme.primary,
        )
        val count = stack.services.size
        // The age is the least urgent fact, so it shares this line; it goes under the count when both do not fit.
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(
                pluralStringResource(if (stack.isStandalone) R.plurals.stack_containers else R.plurals.stack_services, count, count),
                fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 10.dp),
            )
            stack.createdOn?.let {
                Text(stringResource(R.string.stack_created_on, it), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** What a service's row and menus can do; the screen confirms and runs them. */
internal class StackServiceCallbacks(
    val onContainerAction: (SimContainer, ContainerAction) -> Unit,
    val onContainerLogs: (SimContainer) -> Unit,
    val onContainerFollow: (SimContainer) -> Unit,
    val onContainerStats: (SimContainer) -> Unit,
    val onShell: (SimContainer) -> Unit,
    /** Logs of every container of the service; true follows them. */
    val onLogs: (Boolean) -> Unit,
    val onScale: () -> Unit,
    val onRestartAll: () -> Unit,
    val onStopAll: () -> Unit,
    val onRemoveAll: () -> Unit,
)

/**
 * One service. With a single container the two are one row, and one set of actions; with several,
 * the service's row holds what acts on all of them and each container has a row below it.
 */
@Composable
internal fun StackServiceRows(
    service: StackService,
    runtime: String,
    canCompose: Boolean,
    actionsEnabled: Boolean,
    callbacks: StackServiceCallbacks,
    /** The images of its containers that have an update, by name. */
    updates: List<String> = emptyList(),
) {
    val scale = MenuAction(stringResource(R.string.scale), "infra.service.$runtime.${service.name}.scale", actionsEnabled, onClick = callbacks.onScale)
    val only = service.containers.singleOrNull()
    if (only != null) {
        ContainerRow(only, service.name, runtime, actionsEnabled, callbacks, extra = if (canCompose) listOf(scale) else emptyList(), updates = updates)
        return
    }
    val (word, dot) = stateLook(service.state, service.needsAttention)
    val tag = "infra.service.$runtime.${service.name}"
    val groups = listOf(
        MenuGroup(StackActionGroup.VIEW.titleRes, buildList {
            if (canCompose) {
                add(MenuAction(stringResource(R.string.service_logs), "$tag.logs", actionsEnabled) { callbacks.onLogs(false) })
                add(MenuAction(stringResource(R.string.follow_service), "$tag.follow", actionsEnabled) { callbacks.onLogs(true) })
            }
            service.shellContainer?.let { add(MenuAction(stringResource(R.string.shell), "$tag.shell") { callbacks.onShell(it) }) }
        }),
        MenuGroup(StackActionGroup.RUN.titleRes, buildList {
            add(MenuAction(stringResource(R.string.restart_all), "$tag.restart", actionsEnabled, onClick = callbacks.onRestartAll))
            if (service.containers.any { ContainerAction.STOP in containerActions(it.status) }) {
                add(MenuAction(stringResource(R.string.stop_all), "$tag.stop", actionsEnabled, onClick = callbacks.onStopAll))
            }
            if (canCompose) add(scale)
        }),
        MenuGroup(StackActionGroup.REMOVE.titleRes, listOf(
            MenuAction(stringResource(R.string.remove_all), "$tag.remove", actionsEnabled, destructive = true, onClick = callbacks.onRemoveAll),
        )),
    )
    Column {
        MenuRow(service.name, stringResource(R.string.stack_state_count, word, service.running, service.containers.size), dot, service.ports.joinToString(", "), tag, groups, updates = updates)
        service.containers.forEach { container ->
            Box(Modifier.padding(start = 14.dp)) {
                ContainerRow(container, container.name, runtime, actionsEnabled, callbacks)
            }
        }
    }
}

@Composable
private fun ContainerRow(
    container: SimContainer,
    title: String,
    runtime: String,
    enabled: Boolean,
    callbacks: StackServiceCallbacks,
    extra: List<MenuAction> = emptyList(),
    updates: List<String> = emptyList(),
) {
    val tag = "infra.container.$runtime.${container.id}"
    val (word, dot) = containerLook(container)
    val valid = containerActions(container.status)
    // The one action on the row itself: get it going again, or else read what it says.
    val primary = valid.firstOrNull { it == ContainerAction.START || it == ContainerAction.UNPAUSE }
        ?.takeIf { container.status.lowercase() in setOf("exited", "created", "paused") }
    fun MutableList<MenuAction>.addAll(group: StackActionGroup, label: (ContainerAction) -> String) =
        valid.filter { it.group == group && it != primary }.forEach { action ->
            add(MenuAction(label(action), "$tag.${action.verb}", enabled, destructive = group == StackActionGroup.REMOVE) { callbacks.onContainerAction(container, action) })
        }
    val labels = ContainerAction.entries.associateWith { stringResource(it.labelRes) }
    val logs = stringResource(R.string.logs)
    val groups = listOf(
        MenuGroup(StackActionGroup.VIEW.titleRes, buildList {
            if (primary != null) add(MenuAction(logs, "$tag.logs", enabled) { callbacks.onContainerLogs(container) })
            add(MenuAction(stringResource(R.string.stack_action_follow), "$tag.follow", enabled) { callbacks.onContainerFollow(container) })
            if (container.status == "running") {
                add(MenuAction(stringResource(R.string.stats), "$tag.stats", enabled) { callbacks.onContainerStats(container) })
                add(MenuAction(stringResource(R.string.shell), "$tag.shell") { callbacks.onShell(container) })
            }
        }),
        MenuGroup(StackActionGroup.RUN.titleRes, buildList { addAll(StackActionGroup.RUN, labels::getValue); addAll(extra) }),
        MenuGroup(StackActionGroup.REMOVE.titleRes, buildList { addAll(StackActionGroup.REMOVE, labels::getValue) }),
    )
    val ports = publishedPorts(container.ports).joinToString(", ")
    MenuRow(
        // The update line names the image already.
        title, word, dot, ports.ifEmpty { container.image.takeIf { updates.isEmpty() }.orEmpty() }, tag, groups, updates,
        details = {
            Text(container.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(container.image, fontSize = 12.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (container.ports.isNotBlank() && container.ports != "—") {
                Text(container.ports, fontSize = 12.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) {
        OmniActionButton(
            label = primary?.let(labels::getValue) ?: logs,
            onClick = { if (primary != null) callbacks.onContainerAction(container, primary) else callbacks.onContainerLogs(container) },
            enabled = enabled,
            role = OmniButtonRole.Text,
            modifier = Modifier.testTag("$tag.${primary?.verb ?: "logs"}"),
        )
    }
}

/** A dense row — name, state, one more fact — whose tap and ⋮ both open its menu. */
@Composable
private fun MenuRow(
    title: String,
    state: String,
    dot: DotState,
    fact: String,
    tag: String,
    groups: List<MenuGroup>,
    updates: List<String> = emptyList(),
    details: (@Composable () -> Unit)? = null,
    action: @Composable () -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("$tag.row").clickable(role = Role.Button) { open = true },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, fontFamily = OmniFonts.ui)
            StateLine(state, dot, fact)
            if (updates.isNotEmpty()) {
                Text(
                    stringResource(R.string.image_update_for, updates.joinToString(", ")),
                    fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("$tag.imageUpdate"),
                )
            }
        }
        action()
        Box {
            MoreIconButton("$tag.more", stringResource(R.string.more_actions_for, title)) { open = true }
            ActionMenu(open, groups, details) { open = false }
        }
    }
}

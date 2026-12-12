package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.R

@Composable
internal fun TerminalTypingBanner(viewModel: AppViewModel, session: ShellSession) {
    val typing = viewModel.terminalTyping
    if (!typing.enabled) return
    val selected = viewModel.activeSessions.filter { it.id in typing.selectedIds }
    val receiving = selected.count { typing.exclusion(it) == null }
    val leftOut = typing.exclusion(session)
    val label = pluralStringResource(R.plurals.typing_to_terminals, receiving, receiving) +
        if (session.id !in typing.selectedIds) " · " + stringResource(R.string.typing_not_selected)
        else if (leftOut != null) " · " + stringResource(R.string.typing_left_out, leftOut) else ""
    Surface(color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth().testTag("terminal.typing.banner.${session.id}")
            // A real button for assistive tech (role + the same words as its label), at least
            // the 48.dp touch floor — it used to be a ~28.dp clickable strip TalkBack read as
            // unlabelled text.
            .semantics {
                role = Role.Button
                contentDescription = label
            }
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button) { viewModel.showTerminalTypingPicker = true }) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
internal fun TerminalTypingPicker(viewModel: AppViewModel) {
    if (!viewModel.showTerminalTypingPicker) return
    val typing = viewModel.terminalTyping
    val sessions = viewModel.activeSessions.toList()
    // Keyed on the live session set and selection: a picker left composed across a session
    // opening/closing (or an external selection change) must re-seed instead of applying the
    // stale ids it captured when it first appeared.
    var picked by remember(sessions.map { it.id }, typing.selectedIds) { mutableStateOf(typing.selectedIds) }
    fun dismiss() { viewModel.showTerminalTypingPicker = false }
    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text(stringResource(R.string.type_to_terminals)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.typing_warning))
                TextButton(onClick = { picked = sessions.map { it.id }.toSet() },
                    modifier = Modifier.testTag("terminal.typing.all")) {
                    Text(stringResource(R.string.typing_all_open))
                }
                sessions.forEach { session ->
                    val reason = typing.exclusion(session)
                    // The row itself is the checkbox (one TalkBack stop with state); the boxed
                    // control inside is drawn only, with no semantics of its own.
                    Row(Modifier.fillMaxWidth().testTag("terminal.typing.pick.${session.id}")
                        .toggleable(value = session.id in picked, role = Role.Checkbox) { on ->
                            picked = if (on) picked + session.id else picked - session.id
                        }) {
                        Checkbox(checked = session.id in picked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(session.serverName)
                            Text(reason?.let { stringResource(R.string.typing_left_out, it) }
                                ?: if (session.id in typing.selectedIds) stringResource(R.string.typing_receiving)
                                else stringResource(R.string.typing_available), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.selectTerminalTyping(picked); dismiss() },
                enabled = picked.isNotEmpty(), modifier = Modifier.testTag("terminal.typing.apply")) {
                Text(stringResource(R.string.typing_use_selection))
            }
        },
        dismissButton = {
            Row {
                if (typing.enabled) TextButton(onClick = { viewModel.stopTerminalTyping(); dismiss() },
                    modifier = Modifier.testTag("terminal.typing.stop")) { Text(stringResource(R.string.turn_off)) }
                TextButton(onClick = { dismiss() }) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

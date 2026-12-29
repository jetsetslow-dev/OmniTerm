package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.HostTool
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteTmuxSession
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts

/** Hosts ⋮ › Attach existing tmux…: the tmux sessions running on a host, to attach one here. */
@Composable
fun AttachTmuxDialog(viewModel: AppViewModel) {
    val srv = viewModel.tmuxAttachServer ?: return
    val listing = viewModel.tmuxAttachListing
    var renameOldName by rememberSaveable { mutableStateOf<String?>(null) }
    renameOldName?.let { oldName ->
        TmuxRenameDialog(viewModel, srv, oldName) { renameOldName = null }
    }
    Dialog(onDismissRequest = viewModel::dismissAttachTmux, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).fillMaxWidth().testTag("tmux.attach.dialog"),
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.tmux_sessions_on, srv.name), style = MaterialTheme.typography.titleLarge)
                val sessions = listing.sessions
                val error = listing.error
                when {
                    listing.loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.listing_tmux_sessions), fontSize = OmniTextSize.Dense)
                    }
                    error != null -> Text(
                        error,
                        color = OmniTheme.status.error,
                        fontSize = OmniTextSize.Dense,
                        modifier = Modifier.testTag("tmux.attach.error"),
                    )
                    sessions == null -> HostToolNotice(viewModel, srv, HostTool.Tmux, stringResource(R.string.tmux_is_not_installed_on, srv.name)) {
                        viewModel.refreshAttachTmux()
                    }
                    sessions.isEmpty() -> Text(
                        stringResource(R.string.no_tmux_sessions_are_running_on, srv.name),
                        fontSize = OmniTextSize.Dense,
                        modifier = Modifier.testTag("tmux.attach.none"),
                    )
                    else -> {
                        Text(stringResource(R.string.attaching_joins_the_session_itself), fontSize = OmniTextSize.Meta)
                        OverflowLazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            uniqueItems(sessions, key = { it.name }) { session ->
                                TmuxSessionRow(viewModel, srv, session) { renameOldName = session.name }
                            }
                        }
                    }
                }
                Row(Modifier.align(Alignment.End)) {
                    TextButton(
                        onClick = viewModel::refreshAttachTmux,
                        enabled = !listing.loading,
                        modifier = Modifier.testTag("tmux.attach.refresh"),
                    ) { Text(stringResource(R.string.refresh_2)) }
                    TextButton(onClick = viewModel::dismissAttachTmux, modifier = Modifier.testTag("tmux.attach.close")) {
                        Text(stringResource(R.string.close))
                    }
                }
            }
        }
    }
}

/** Why a typed tmux name was refused, in the user's words. Shared by the rename and new-session fields. */
@Composable
internal fun tmuxNameProblemText(problem: RemoteCommands.TmuxSessionNameProblem): String = when (problem) {
    RemoteCommands.TmuxSessionNameProblem.Blank -> stringResource(R.string.tmux_name_blank)
    RemoteCommands.TmuxSessionNameProblem.LeadingDash -> stringResource(R.string.tmux_name_leading_dash)
    RemoteCommands.TmuxSessionNameProblem.InvalidCharacter -> stringResource(R.string.tmux_name_invalid_chars)
    RemoteCommands.TmuxSessionNameProblem.Reserved -> stringResource(R.string.tmux_name_reserved)
}

@Composable
private fun TmuxSessionRow(viewModel: AppViewModel, srv: ServerEntity, session: RemoteTmuxSession, onRename: () -> Unit) {
    val attachable = RemoteCommands.isAttachableTmuxName(session.name)
    val windows = if (session.windows == 1) {
        stringResource(R.string.tmux_one_window)
    } else {
        stringResource(R.string.tmux_windows, session.windows)
    }
    val state = when {
        viewModel.isTmuxSessionOpen(srv.id, session.name) -> stringResource(R.string.tmux_open_here)
        session.attachedClients > 0 -> stringResource(R.string.tmux_attached_elsewhere)
        else -> stringResource(R.string.tmux_detached)
    }
    OmniCard(
        modifier = Modifier.fillMaxWidth().testTag("tmux.attach.session.${session.name}"),

        onClick = if (attachable) {
            {
                viewModel.attachHostTmuxSession(session)
                viewModel.navigateTo(Screen.Shell)
            }
        } else {
            null
        },
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(session.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono, fontSize = OmniTextSize.Body)
                Text(
                    listOf(windows, state, ageText(R.string.started_ago, R.string.started_just_now, session.createdAtMs)).joinToString(" · "),
                    fontSize = OmniTextSize.Meta,
                    fontFamily = OmniFonts.mono,
                )
                if (!attachable) {
                    Text(stringResource(R.string.rename_this_tmux_session_to_attach), fontSize = OmniTextSize.Meta, color = OmniTheme.status.warn)
                }
            }
            TextButton(
                onClick = onRename,
                enabled = !viewModel.tmuxRenameBusy,
                modifier = Modifier.heightIn(min = 48.dp).testTag("tmux.attach.rename.${session.name}"),
            ) {
                Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.rename))
            }
        }
    }
}

/**
 * Renames one host session: the current name prefilled (the field survives rotation), a refused
 * name explained in place instead of being silently rewritten, and the dialog kept open on failure
 * so the reason can be read. Success closes it; the model refreshes the list behind.
 */
@Composable
private fun TmuxRenameDialog(viewModel: AppViewModel, srv: ServerEntity, oldName: String, onDismiss: () -> Unit) {
    var text by rememberSaveable(oldName) { mutableStateOf(oldName) }
    var attempted by rememberSaveable(oldName) { mutableStateOf(false) }
    var failure by rememberSaveable(oldName) { mutableStateOf<String?>(null) }
    val busy = viewModel.tmuxRenameBusy
    val validation = RemoteCommands.validateTmuxSessionName(text)
    val shownProblem = (validation as? RemoteCommands.TmuxSessionNameValidation.Invalid)?.problem
        ?.takeIf { attempted }
    val nameTakenText = stringResource(R.string.tmux_name_taken, text.trim(), srv.name)
    val renameUnconfirmedText = stringResource(R.string.tmux_rename_unconfirmed, oldName, srv.name)
    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).fillMaxWidth().testTag("tmux.rename.dialog"),
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 8.dp,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(12.dp).heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.rename_tmux_session), style = MaterialTheme.typography.titleLarge)
                Text(oldName, fontFamily = OmniFonts.mono, fontSize = OmniTextSize.Body, color = OmniTheme.status.muted)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; failure = null },
                    label = { Text(stringResource(R.string.tmux_session_name)) },
                    singleLine = true,
                    enabled = !busy,
                    isError = shownProblem != null || failure != null,
                    supportingText = {
                        when {
                            shownProblem != null -> Text(tmuxNameProblemText(shownProblem))
                            failure != null -> Text(failure!!)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("tmux.rename.field"),
                )
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.tmux_rename_busy), fontSize = OmniTextSize.Dense)
                    }
                }
                Row(Modifier.align(Alignment.End)) {
                    TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.testTag("tmux.rename.cancel")) {
                        Text(stringResource(R.string.cancel))
                    }
                    TextButton(
                        onClick = {
                            attempted = true
                            when (val v = RemoteCommands.validateTmuxSessionName(text)) {
                                is RemoteCommands.TmuxSessionNameValidation.Invalid -> Unit
                                is RemoteCommands.TmuxSessionNameValidation.Valid ->
                                    viewModel.renameTmuxSession(srv, oldName, v.name) { result ->
                                        when (result) {
                                            TmuxRenameResult.Renamed, TmuxRenameResult.AlreadyNamed -> onDismiss()
                                            is TmuxRenameResult.Invalid -> attempted = true
                                            TmuxRenameResult.NameTaken -> failure = nameTakenText
                                            is TmuxRenameResult.NotConfirmed -> failure = listOfNotNull(
                                                renameUnconfirmedText,
                                                result.reason?.takeIf { it.isNotBlank() },
                                            ).joinToString("\n")
                                        }
                                    }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("tmux.rename.confirm"),
                    ) { Text(stringResource(R.string.rename)) }
                }
            }
        }
    }
}

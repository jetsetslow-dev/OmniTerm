package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.SudoFailure
import com.jetsetslow.omniterm.data.SudoPasswordSource
import com.jetsetslow.omniterm.data.SudoPasswords
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/** The host editor's own sudo password, and whose is used while the host has none: its [profile]'s. */
@Composable
internal fun HostSudoPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    hasStored: Boolean,
    forgetStored: Boolean,
    onForgetStoredChange: (Boolean) -> Unit,
    profile: CredentialProfileEntity?,
) {
    Column(Modifier.fillMaxWidth()) {
        StoredSecretField(
            value = value,
            onValueChange = onValueChange,
            label = stringResource(R.string.sudo_password_optional),
            hasStored = hasStored,
            forgetStored = forgetStored,
            onForgetStoredChange = onForgetStoredChange,
        )
        val fromProfile = SudoPasswords.source(profile) as? SudoPasswordSource.Profile
        if (fromProfile != null && value.isBlank() && (!hasStored || forgetStored)) {
            Text(
                stringResource(if (fromProfile.unreadable) R.string.profile_sudo_password_unreadable else R.string.uses_profile_sudo_password, fromProfile.name),
                fontSize = OmniTextSize.Meta,
                color = if (fromProfile.unreadable) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp).testTag("server.sudo.source"),
            )
        }
    }
}

/** A credential profile's sudo password, in its create and edit dialogs, with what it is for. */
@Composable
internal fun ProfileSudoPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    hasStored: Boolean = false,
    forgetStored: Boolean = false,
    onForgetStoredChange: (Boolean) -> Unit = {},
    storedUnreadable: Boolean = false,
) {
    Column(Modifier.fillMaxWidth()) {
        StoredSecretField(
            value = value,
            onValueChange = onValueChange,
            label = stringResource(R.string.sudo_password_optional),
            hasStored = hasStored,
            forgetStored = forgetStored,
            onForgetStoredChange = onForgetStoredChange,
            storedUnreadable = storedUnreadable,
        )
        Text(
            stringResource(R.string.profile_sudo_password_use),
            fontSize = OmniTextSize.Meta,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** Where the sudo password of the saved host [serverId] comes from now. */
@Composable
internal fun sudoPasswordSource(viewModel: AppViewModel, serverId: Int?): SudoPasswordSource {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val srv = servers.firstOrNull { it.id == serverId } ?: return SudoPasswordSource.None
    return SudoPasswords.source(srv, profiles.firstOrNull { it.id == SudoPasswords.linkedProfileId(srv) })
}

/**
 * What to offer after sudo refused on [serverId]: its label and the step that opens the host's
 * editor at the password. Null when another password would not help.
 */
@Composable
internal fun sudoPasswordAction(viewModel: AppViewModel, serverId: Int?, failure: SudoFailure?): Pair<String, () -> Unit>? {
    if (serverId == null || (failure != SudoFailure.PasswordNeeded && failure != SudoFailure.WrongPassword)) return null
    val label = if (sudoPasswordSource(viewModel, serverId) == SudoPasswordSource.None) R.string.add_sudo_password else R.string.change_sudo_password
    return stringResource(label) to { viewModel.sudoPasswordHostId = serverId }
}

/** [sudoPasswordAction] as a button; [onOpen] runs first, to close what it sits in. */
@Composable
internal fun SudoPasswordButton(viewModel: AppViewModel, serverId: Int?, failure: SudoFailure?, onOpen: () -> Unit = {}) {
    sudoPasswordAction(viewModel, serverId, failure)?.let { (label, open) ->
        TextButton(onClick = { onOpen(); open() }, modifier = Modifier.testTag("sudo.password.button")) { Text(label) }
    }
}

/** Files' error line, with the way to the sudo password when that is what stopped it. */
@Composable
internal fun SftpErrorText(viewModel: AppViewModel) {
    val error = viewModel.sftpError ?: return
    Column(Modifier.padding(bottom = 6.dp)) {
        Text(error, color = OmniTheme.status.error, fontSize = OmniTextSize.Dense, fontFamily = OmniFonts.mono)
        SudoPasswordButton(viewModel, viewModel.selectedServerId, viewModel.sftpSudoFailure)
    }
}

/** The host editor that [sudoPasswordAction] opens, over whatever screen the failure is on. */
@Composable
internal fun SudoPasswordHostEditor(viewModel: AppViewModel) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val srv = servers.firstOrNull { it.id == viewModel.sudoPasswordHostId } ?: return
    AddServerSheet(viewModel, serverToEdit = srv, initialTab = HostEditorTab.Credentials) { viewModel.sudoPasswordHostId = null }
}

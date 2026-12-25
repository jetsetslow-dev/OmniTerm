package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.shares.ShareHostLinks
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * An SFTP share's "Use a saved host": picks the host whose address and login the share uses, and
 * while one is picked ([linkedId]) says which, with Unlink.
 */
@Composable
internal fun ShareHostLinkFields(
    servers: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    linkedId: Int?,
    onPick: (Int) -> Unit,
    onUnlink: () -> Unit,
) {
    if (servers.isNotEmpty()) {
        HostPickerField(
            label = stringResource(R.string.use_a_saved_host),
            servers = servers,
            profiles = profiles,
            selectedIds = setOfNotNull(linkedId),
            singleSelect = true,
            onToggle = onPick,
            modifier = Modifier.fillMaxWidth().testTag("share.savedHost"),
        )
    }
    if (linkedId == null) return
    val host = servers.firstOrNull { it.id == linkedId }
    Column(Modifier.fillMaxWidth().testTag("share.host.linked")) {
        Text(
            shareHostLabel(host),
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = if (host == null) OmniTheme.status.error else MaterialTheme.colorScheme.onSurface,
        )
        if (host != null) {
            Text(stringResource(R.string.share_uses_host_detail), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(
            onClick = onUnlink,
            modifier = Modifier.align(Alignment.End).defaultMinSize(minHeight = 48.dp).testTag("share.host.unlink"),
        ) { Text(stringResource(R.string.jump_unlink), fontSize = 12.sp) }
    }
}

/** "Uses host X", or that the host is gone. */
@Composable
private fun shareHostLabel(host: ServerEntity?): String =
    host?.let { stringResource(R.string.share_uses_host, HostDisplay.name(it)) } ?: stringResource(R.string.share_host_missing)

/** What a share's card says about its login when it has none of its own: the host it uses, or that it needs one. Null otherwise. */
@Composable
internal fun shareLoginNote(share: NetworkShareEntity, servers: List<ServerEntity>): String? {
    val linkedId = ShareHostLinks.linkedId(share)
    return when {
        linkedId != null -> shareHostLabel(servers.firstOrNull { it.id == linkedId })
        ShareHostLinks.needsLogin(share) -> stringResource(R.string.share_needs_login)
        else -> null
    }
}

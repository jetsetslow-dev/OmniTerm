package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.Composable
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.shares.ShareHostLinks
import com.jetsetslow.omniterm.text.TextIds as R
import com.jetsetslow.omniterm.text.stringResource

/**
 * An SFTP share's "Use a saved host": picks the host whose address and login the share uses, and
 * while one is picked ([linkedId]) says which, with Unlink.
 */
@Composable
fun ShareHostLinkFields(
    servers: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    linkedId: Int?,
    onPick: (Int) -> Unit,
    onUnlink: () -> Unit,
) {
    SavedHostLinkFields(
        servers, profiles, linkedId, "share",
        detail = stringResource(R.string.share_uses_host_detail),
        missing = stringResource(R.string.share_host_missing),
        onPick = onPick,
        onUnlink = onUnlink,
    )
}

/** What a share's card says about its login when it has none of its own: the host it uses, or that it needs one. Null otherwise. */
@Composable
fun shareLoginNote(share: NetworkShareEntity, servers: List<ServerEntity>): String? {
    val linkedId = ShareHostLinks.linkedId(share)
    return when {
        linkedId != null -> usesHostLabel(servers.firstOrNull { it.id == linkedId }, stringResource(R.string.share_host_missing))
        ShareHostLinks.needsLogin(share) -> stringResource(R.string.share_needs_login)
        else -> null
    }
}

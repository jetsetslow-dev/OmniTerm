package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.ServerEntity

/** `user@host:port`, with an IPv6 literal in brackets so the port is not read as part of the address. */
internal fun hostEndpoint(user: String, host: String, port: Int): String {
    val shown = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
    return "$user@$shown:$port"
}

/** How a card shows the way a host signs in, as the kind of label [HostCredentialChips] resolves to strings. */
internal enum class HostAuthKind { Password, Key, KeyUnset, Profile, ProfileUnset }

internal fun hostAuthKind(server: ServerEntity, profile: CredentialProfileEntity?): Pair<HostAuthKind, String> = when (server.authType) {
    "key" -> server.authKeyAlias?.takeIf { it.isNotBlank() }?.let { HostAuthKind.Key to it } ?: (HostAuthKind.KeyUnset to "")
    "profile" -> profile?.profileName?.takeIf { it.isNotBlank() }?.let { HostAuthKind.Profile to it } ?: (HostAuthKind.ProfileUnset to "")
    else -> HostAuthKind.Password to ""
}

/**
 * The credentials line of a host card. Nothing is dropped to an ellipsis: the endpoint wraps, and
 * the sign-in method, jump host and (via [leading]/[trailing]) tunnel, group and tags are chips in
 * a wrapping row, and a chip wider than the card wraps inside itself. No value is ever ellipsized,
 * however long the key, profile or jump host name, or the font scale.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HostCredentialLines(
    server: ServerEntity,
    profile: CredentialProfileEntity?,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
    showEndpoint: Boolean = true,
    chipGap: androidx.compose.ui.unit.Dp = 4.dp,
    jumpHost: ServerEntity? = null,
) {
    val user = HostCredentials.loginName(server, profile)
    val (kind, name) = remember(server.authType, server.authKeyAlias, profile) { hostAuthKind(server, profile) }
    val authLabel = when (kind) {
        HostAuthKind.Password -> stringResource(R.string.host_auth_password)
        HostAuthKind.Key -> stringResource(R.string.host_auth_key, name)
        HostAuthKind.KeyUnset -> stringResource(R.string.host_auth_key_missing)
        HostAuthKind.Profile -> stringResource(R.string.host_auth_profile, name)
        HostAuthKind.ProfileUnset -> stringResource(R.string.host_auth_profile_missing)
    }
    // A linked jump host by its current name: the address kept beside the link can be out of date.
    val via = jumpHost?.name ?: HostDisplay.sensitive("${server.proxyHost}:${server.proxyPort}")
    val jumpLabel = when {
        server.proxyType == "ssh" && server.proxyHost.isNotBlank() -> stringResource(R.string.host_via_ssh_jump, via)
        server.proxyType == "http" && server.proxyHost.isNotBlank() -> stringResource(R.string.host_via_http_proxy, via)
        server.proxyType == "socks5" && server.proxyHost.isNotBlank() -> stringResource(R.string.host_via_socks_proxy, via)
        server.proxyCommand.isNotBlank() -> stringResource(R.string.host_via_proxy_command)
        else -> null
    }
    Column(modifier.fillMaxWidth()) {
        if (showEndpoint) {
            Text(
                text = hostEndpoint(user, HostDisplay.host(server), server.port),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(chipGap),
        ) {
            leading()
            OmniBadge(authLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, singleLine = false)
            jumpLabel?.let { OmniBadge(it, color = MaterialTheme.colorScheme.onSurfaceVariant, singleLine = false) }
            trailing()
        }
    }
}

/**
 * The action buttons under a host's status message (SSH anyway / PING / Retry ...). They wrap onto
 * further lines instead of sharing a row with the message, so at large font scales neither the
 * message nor a button label is squeezed into an ellipsis.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun HostStatusActions(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.FlowRowScope.() -> Unit) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        content = content,
    )
}

/** "Online - <reason>" in the error colour, full width, its [detail] right under it, then Retry. */
@Composable
fun HostAuthFailedRow(message: String, retryLabel: String, detail: String? = null, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = OmniTheme.status.error, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            message,
            color = OmniTheme.status.error, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
    }
    detail?.let {
        Text(
            it,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp, fontFamily = OmniFonts.mono,
            modifier = Modifier.padding(start = 22.dp, top = 2.dp),
        )
    }
    HostStatusActions {
        OmniActionButton(label = retryLabel, onClick = onRetry, containerColor = OmniTheme.status.error, small = true)
    }
}

/** The `user@host:port` a card shows for [server] (the effective login, IPv6 bracketed). */
internal fun hostEndpointOf(server: ServerEntity, profile: CredentialProfileEntity?): String =
    hostEndpoint(HostCredentials.loginName(server, profile), HostDisplay.host(server), server.port)

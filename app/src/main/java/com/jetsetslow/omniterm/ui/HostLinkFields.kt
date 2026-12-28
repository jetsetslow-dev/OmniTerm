package com.jetsetslow.omniterm.ui

import android.content.res.Resources
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.DeviceHostLinks
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * "Use a saved host" (`<tagPrefix>.savedHost`) for something that takes its address from one, and
 * while one is picked ([linkedId]) which it is (`<tagPrefix>.host.linked`): [detail] says what comes
 * from it, [missing] that it is gone, [notes] what else to know of it, then Unlink.
 */
@Composable
internal fun SavedHostLinkFields(
    servers: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    linkedId: Int?,
    tagPrefix: String,
    detail: String,
    missing: String,
    onPick: (Int) -> Unit,
    onUnlink: () -> Unit,
    notes: @Composable (ServerEntity) -> Unit = {},
) {
    if (servers.isNotEmpty()) {
        HostPickerField(
            label = stringResource(R.string.use_a_saved_host),
            servers = servers,
            profiles = profiles,
            selectedIds = setOfNotNull(linkedId),
            singleSelect = true,
            onToggle = onPick,
            modifier = Modifier.fillMaxWidth().testTag("$tagPrefix.savedHost"),
        )
    }
    if (linkedId == null) return
    val host = servers.firstOrNull { it.id == linkedId }
    Column(Modifier.fillMaxWidth().testTag("$tagPrefix.host.linked")) {
        Text(
            usesHostLabel(host, missing),
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            color = if (host == null) OmniTheme.status.error else MaterialTheme.colorScheme.onSurface,
        )
        if (host != null) {
            Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            notes(host)
        }
        TextButton(
            onClick = onUnlink,
            modifier = Modifier.align(Alignment.End).defaultMinSize(minHeight = 48.dp).testTag("$tagPrefix.host.unlink"),
        ) { Text(stringResource(R.string.jump_unlink), fontSize = 12.sp) }
    }
}

/** "Uses host X", or [missing] when it is gone. */
@Composable
internal fun usesHostLabel(host: ServerEntity?, missing: String): String =
    host?.let { stringResource(R.string.share_uses_host, HostDisplay.name(it)) } ?: missing

/** Why an entry for [what] linked to [hostId] cannot be reached as that host is among [servers], for the user; null when it can. */
internal fun deviceHostProblem(resources: Resources, hostId: Int?, servers: List<ServerEntity>, what: String): String? =
    when (DeviceHostLinks.problem(hostId, servers)) {
        null -> null
        DeviceHostLinks.Problem.HOST_GONE -> resources.getString(R.string.device_host_missing)
        DeviceHostLinks.Problem.HOST_BEHIND_HOP ->
            resources.getString(R.string.device_host_behind_hop, servers.firstOrNull { it.id == hostId }?.let(HostDisplay::name).orEmpty(), what)
    }

/**
 * [SavedHostLinkFields] for an SNMP device or Proxmox server ([what]), which takes the host's address
 * and tunnel only: says when the host cannot carry it (`<tagPrefix>.host.problem`), else what the
 * host's tunnel means for it ([tunnelNote], with the tunnel's name). [use] is what a tunnel must
 * carry for it, null when none has to.
 */
@Composable
internal fun DeviceHostLinkFields(
    servers: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    tunnels: List<TunnelEntity>,
    linkedId: Int?,
    tagPrefix: String,
    what: String,
    tunnelNote: Int,
    use: TunnelUse?,
    onPick: (Int) -> Unit,
    onUnlink: () -> Unit,
) {
    val resources = LocalResources.current
    SavedHostLinkFields(
        servers, profiles, linkedId, tagPrefix,
        detail = stringResource(R.string.device_uses_host_detail),
        missing = stringResource(R.string.device_host_missing),
        onPick = onPick,
        onUnlink = onUnlink,
    ) { host ->
        val tunnel = tunnels.firstOrNull { it.id == host.tunnelId }
        val problem = deviceHostProblem(resources, host.id, servers, what)
            ?: tunnel?.takeIf { use != null && !TunnelRules.carries(it.kind, use) }?.let { stringResource(R.string.device_host_access_tunnel, it.name, what) }
        if (problem != null) {
            Text(problem, fontSize = 11.sp, color = OmniTheme.status.error, modifier = Modifier.testTag("$tagPrefix.host.problem"))
        } else if (tunnel != null) {
            Text(stringResource(tunnelNote, tunnel.name), fontSize = 11.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("$tagPrefix.host.tunnel"))
        }
    }
}

/** The draft slot key for editing entry [id]; a new one already linked to a host ([hostId]) has its own per host, so it never reopens another's. */
internal fun deviceDraftKey(kind: String, id: Int, hostId: Int?): String =
    if (id == 0 && hostId != null) "$kind:0:$hostId" else "$kind:$id"

/** The name an entry called [name] has after picking [host]: that host's, unless the user typed one. [previousId] is the host it was linked to. */
internal fun nameWithHost(name: String, previousId: Int?, host: ServerEntity, servers: List<ServerEntity>): String {
    val filled = name.isBlank() || name == servers.firstOrNull { it.id == previousId }?.name
    return if (filled) host.name.ifBlank { host.host } else name
}

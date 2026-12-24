package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.JumpHostLinks
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * The saved-host jump picker the host editor and Quick connect share. While the jump is manual it
 * offers "Use a saved host…"; while it is linked ([linkedId] set) it shows "Via <host name>" with
 * Change and Unlink, or that the linked host no longer exists. [servers] are every saved host (to
 * name the linked one), [candidates] those that may be picked. [onPick] gets the chosen host; the
 * caller links it (an SSH jump) or copies its address (an HTTP or SOCKS proxy). [ownTunnelId] is the
 * VPN tunnel the edited host itself uses, which also carries the first hop.
 */
@Composable
internal fun SavedJumpHostPicker(
    servers: List<ServerEntity>,
    candidates: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    linkedId: Int?,
    onPick: (ServerEntity) -> Unit,
    onUnlink: () -> Unit,
    tagPrefix: String,
    ownTunnelId: Int? = null,
) {
    var showPicker by remember { mutableStateOf(false) }
    if (linkedId != null) {
        val linked = servers.firstOrNull { it.id == linkedId }
        Column(Modifier.fillMaxWidth().testTag("$tagPrefix.jump.linked")) {
            Text(
                linked?.let { stringResource(R.string.jump_via_host, it.name) } ?: stringResource(R.string.jump_host_missing),
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = if (linked == null) OmniTheme.status.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("$tagPrefix.jump.via"),
            )
            if (linked != null) {
                Text(
                    "${HostDisplay.userAtHost(linked, profiles)}:${linked.port}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.jump_via_host_detail),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // On this host's own tunnel ([ownTunnelId]) it is dialled at its address through that tunnel.
                val through = JumpHostLinks.addressFrom(linked, ownTunnelId).through
                if (through.isNotEmpty()) {
                    Text(
                        stringResource(R.string.jump_via_host_through_tunnel, through),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("$tagPrefix.jump.tunnelHost"),
                    )
                }
                // One hop, through this host's own tunnel: another route of the linked host's is not used.
                if (linked.proxyType != "none" || (linked.tunnelId != null && linked.tunnelId != ownTunnelId)) {
                    Text(
                        stringResource(R.string.jump_via_host_own_route_unused),
                        fontSize = 11.sp,
                        color = OmniTheme.status.warn,
                        modifier = Modifier.testTag("$tagPrefix.jump.ownRoute"),
                    )
                }
            }
            // Under the text, not beside it: there large text had a column one word wide.
            FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (candidates.isNotEmpty()) {
                    TextButton(
                        onClick = { showPicker = true },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("$tagPrefix.jump.change"),
                    ) { Text(stringResource(R.string.jump_change), fontSize = 12.sp) }
                }
                TextButton(
                    onClick = onUnlink,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("$tagPrefix.jump.unlink"),
                ) { Text(stringResource(R.string.jump_unlink), fontSize = 12.sp) }
            }
        }
    } else if (candidates.isNotEmpty()) {
        TextButton(
            onClick = { showPicker = true },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("$tagPrefix.proxyHost.pick"),
        ) { Text(stringResource(R.string.use_a_saved_host), fontSize = 12.sp) }
    }
    if (showPicker) {
        HostPickerDialog(
            title = stringResource(R.string.use_a_saved_host_as_jump),
            servers = candidates,
            profiles = profiles,
            selectedIds = linkedId?.let { setOf(it) } ?: emptySet(),
            onToggle = { id ->
                candidates.find { it.id == id }?.let(onPick)
                showPicker = false
            },
            singleSelect = true,
            allHostsOption = false,
            isSelectable = { true },
            onSelectAll = null,
            onClear = null,
            onDismiss = { showPicker = false },
        )
    }
}

/** The saved host [server]'s SSH jump is linked to, as it is now, or null when it has none. */
@Composable
internal fun linkedJumpHost(viewModel: AppViewModel, server: ServerEntity): ServerEntity? {
    val id = JumpHostLinks.linkedId(server) ?: return null
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    return servers.firstOrNull { it.id == id }
}

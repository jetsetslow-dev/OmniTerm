package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.WolTargetEntity

/** The one action a compact card keeps beside its status (Retry, SSH ...). */
@Composable
internal fun HostCompactAction(label: String, color: Color, onClick: () -> Unit) {
    OmniActionButton(label = label, onClick = onClick, containerColor = color, small = true)
}

/**
 * The body of a Hosts card in [HostListDensity.Compact]: name and `user@host:port` flow on one line
 * (wrapping where they do not fit, never cut), every credential and tag chip in one wrapping row,
 * and the status collapsed to a mark, a short text and the primary action. Tapping the status row
 * opens the full message ([detail]) and [moreActions]; nothing is ellipsized in either state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HostCompactBody(
    server: ServerEntity,
    profile: CredentialProfileEntity?,
    identity: Color,
    state: DotState,
    multiSelect: Boolean,
    checked: Boolean,
    onMore: () -> Unit,
    statusText: String,
    statusColor: Color,
    warning: Boolean,
    detail: String?,
    action: (@Composable () -> Unit)?,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    moreActions: (@Composable () -> Unit)? = null,
    jumpHost: ServerEntity? = null,
) {
    var open by rememberSaveable(server.id) { mutableStateOf(false) }
    val expandable = detail != null || moreActions != null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (multiSelect) {
            Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
            Spacer(Modifier.width(4.dp))
        } else {
            IdentitySwatch(identity)
            Spacer(Modifier.width(8.dp))
        }
        StatusMark(state = state)
        Spacer(Modifier.width(8.dp))
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(server.name, fontWeight = FontWeight.SemiBold, fontFamily = OmniFonts.ui, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(hostEndpointOf(server, profile), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onMore, modifier = Modifier.testTag("server.actions.${server.id}")) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.actions))
        }
    }
    HostCredentialLines(server, profile, showEndpoint = false, chipGap = 2.dp, leading = leading, trailing = trailing, jumpHost = jumpHost)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val toggle = stringResource(R.string.host_status_details)
        Row(
            Modifier
                .weight(1f)
                .clickable(enabled = expandable, onClickLabel = toggle) { open = !open }
                .semantics { if (expandable) contentDescription = statusText },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (warning) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = statusColor, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(statusText, fontSize = 12.sp, color = statusColor, fontWeight = if (warning) FontWeight.Bold else null)
        }
        action?.invoke()
    }
    if (open && detail != null) {
        Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
    }
    if (open && moreActions != null) HostStatusActions { moreActions() }
}

/** The group badge and the first few tags (plus "+N"), shared by both card densities. */
@Composable
internal fun HostGroupAndTagBadges(server: ServerEntity) {
    server.groupName?.takeIf { it.isNotBlank() }?.let { groupName ->
        OmniBadge(groupName, color = MaterialTheme.colorScheme.onSurfaceVariant, singleLine = false)
    }
    // The first few tags; search finds a host by any of them.
    val allTags = com.jetsetslow.omniterm.data.HostTags.parse(server.tags)
    allTags.take(HOST_CARD_TAGS).forEach { tag ->
        OmniBadge("#$tag", color = MaterialTheme.colorScheme.onSurfaceVariant, singleLine = false)
    }
    if (allTags.size > HOST_CARD_TAGS) {
        OmniBadge("+${allTags.size - HOST_CARD_TAGS}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Compact body wired to the view model: works out the status text, detail and primary action. */
@Composable
internal fun HostCompactServerBody(
    viewModel: AppViewModel,
    server: ServerEntity,
    profiles: List<CredentialProfileEntity>,
    wolTargets: List<WolTargetEntity>,
    confirm: ConfirmController,
    identity: Color,
    state: DotState,
    onMore: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val probed = viewModel.probedServerIds.containsKey(server.id)
    val retry: @Composable () -> Unit = {
        HostCompactAction(stringResource(R.string.retry), OmniTheme.status.error) { viewModel.refreshServer(server.id) }
    }
    val wake: @Composable () -> Unit = { HostWakeButton(viewModel, server, wolTargets, confirm, offerSetUp = true) }
    val canWake = wolTargetFor(server, wolTargets) != null
    val waking = server.id in viewModel.wakingHosts
    val notes = server.notes.takeIf { it.isNotBlank() }
    val offlineDetail = stringResource(R.string.automatic_ssh_check_failed) + ": " +
        stringResource(R.string.automatic_ssh_check_failed_detail, HostDisplay.host(server), server.port)
    val text: String
    val color: Color
    val warning: Boolean
    var detail: String? = null
    var action: (@Composable () -> Unit)? = null
    var moreActions: (@Composable () -> Unit)? = null
    when {
        server.status == "online" && server.authStatus == "failed" -> {
            text = stringResource(R.string.online, sshFailureSummary(server.authError)); color = OmniTheme.status.error; warning = true
            detail = server.authError; action = retry
        }
        server.status == "connecting" || (server.autoRefresh && !probed) -> {
            text = hostCheckingText(viewModel, server.id); color = muted; warning = false
        }
        server.status == "online" -> {
            text = "${server.lastLatency}ms"; color = if (server.authStatus == "ok") OmniTheme.status.ok else muted; warning = false
        }
        !server.autoRefresh -> {
            text = if (waking) stringResource(R.string.wake_sent_checking) else stringResource(R.string.auto_refresh_off)
            color = muted; warning = false
            action = {
                HostCompactAction(stringResource(R.string.ssh), OmniTheme.status.info) {
                    viewModel.selectedServerId = server.id
                    viewModel.connectTerminal()
                }
            }
            if (canWake) moreActions = wake
        }
        else -> {
            text = if (waking) stringResource(R.string.wake_sent_checking) else viewModel.offlineLabel(server.id)
            color = if (waking) OmniTheme.status.info else OmniTheme.status.error; warning = false
            detail = offlineDetail
            // Waking a host that is down comes first; Retry moves into the opened details.
            action = if (canWake) wake else retry
            moreActions = when {
                canWake -> retry
                viewModel.tunnelDownReasons[server.id] == null -> wake
                else -> null
            }
        }
    }
    val full = listOfNotNull(detail, notes).joinToString("\n").ifBlank { null }
    HostCompactBody(
        server = server,
        profile = profiles.firstOrNull { it.id == server.authProfileId },
        identity = identity,
        state = state,
        multiSelect = viewModel.isMultiSelectMode,
        checked = viewModel.selectedServerIdsForBulk.contains(server.id),
        onMore = onMore,
        statusText = text,
        statusColor = color,
        warning = warning,
        detail = full,
        action = action,
        moreActions = moreActions,
        leading = { TunnelRouteBadge(server.id, nameMaxWidth = androidx.compose.ui.unit.Dp.Infinity) },
        trailing = { HostGroupAndTagBadges(server) },
        jumpHost = linkedJumpHost(viewModel, server),
    )
}

/** The density choice under the Hosts sort menu: the current one is bold with a tick. */
@Composable
internal fun HostDensityMenuItems(viewModel: AppViewModel, close: () -> Unit) {
    androidx.compose.material3.Text(
        stringResource(R.string.host_density_menu),
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
    HostListDensity.entries.forEach { density ->
        val on = viewModel.hostDensity == density
        androidx.compose.material3.DropdownMenuItem(
            text = { Text(stringResource(density.label), fontWeight = if (on) FontWeight.Bold else null) },
            trailingIcon = if (on) {{ Icon(androidx.compose.material.icons.Icons.Filled.Check, contentDescription = null) }} else null,
            onClick = { close(); viewModel.updateHostDensity(density) },
            modifier = Modifier.testTag("hosts.density.${density.settingValue}").semantics { selected = on },
        )
    }
}

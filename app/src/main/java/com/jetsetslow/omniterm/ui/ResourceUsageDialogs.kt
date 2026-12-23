package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ResourceUsage
import com.jetsetslow.omniterm.data.ResourceUser
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SharedResource
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity

/**
 * Deleting a key, credential profile or tunnel ([resource], shown as [name]). While anything uses it
 * the dialog refuses and lists what does, each one tappable to edit it right here; as soon as nothing
 * does (the list follows the database), it asks [title]/[body] and deletes. The repository checks
 * again in the delete's own transaction, so a user added meanwhile still stops it.
 */
@Composable
internal fun DeleteSharedResourceDialog(
    viewModel: AppViewModel,
    resource: SharedResource,
    name: String,
    title: String,
    body: String,
    onDismiss: () -> Unit,
    onDeleted: () -> Unit,
) {
    val rows by viewModel.usageRows.collectAsStateWithLifecycle()
    var deleting by remember(resource) { mutableStateOf(false) }
    // What the delete itself refused with, until the list catches up: a user edited away must not stay listed.
    var refusedWith by remember(resource, rows) { mutableStateOf<List<ResourceUser>>(emptyList()) }
    val users = rows?.let { ResourceUsage.usageOf(resource, it) }
    val blockers = users?.filter { it.direct }?.ifEmpty { refusedWith }
    val editors = rememberUsageEditors(viewModel)

    when {
        users == null || blockers == null -> CheckingUsageDialog(onDismiss)
        blockers.isNotEmpty() -> AlertDialog(
            modifier = Modifier.testTag("usage.dialog"),
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.in_use_cannot_delete, name)) },
            text = {
                Column(Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.in_use_used_by), fontWeight = FontWeight.Bold)
                    UsageUserList(users.ifEmpty { blockers }, editors::open)
                    Text(
                        stringResource(R.string.in_use_change_first),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("usage.refused"),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("usage.close")) { Text(stringResource(R.string.close)) }
            },
        )
        else -> AlertDialog(
            modifier = Modifier.testTag("usage.confirm"),
            onDismissRequest = { if (!deleting) onDismiss() },
            title = { Text(title) },
            text = {
                Text(body, modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()).testTag("usage.confirm.message"))
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    modifier = Modifier.testTag("usage.delete"),
                    onClick = {
                        deleting = true
                        viewModel.deleteSharedResource(resource) { left ->
                            deleting = false
                            if (left.isEmpty()) onDeleted() else refusedWith = left
                        }
                    },
                ) {
                    if (deleting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(enabled = !deleting, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
    }
    editors.Show()
}

/** What uses [resource] ([name]), for a list's "Used by N hosts": each one tappable to edit it here. */
@Composable
internal fun ResourceUsageDialog(viewModel: AppViewModel, resource: SharedResource, name: String, onDismiss: () -> Unit) {
    val rows by viewModel.usageRows.collectAsStateWithLifecycle()
    val users = rows?.let { ResourceUsage.usageOf(resource, it) }
    val editors = rememberUsageEditors(viewModel)
    if (users == null) {
        CheckingUsageDialog(onDismiss)
    } else {
        AlertDialog(
            modifier = Modifier.testTag("usage.dialog"),
            onDismissRequest = onDismiss,
            title = { Text(name) },
            text = {
                Column(Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (users.isEmpty()) {
                        Text(stringResource(R.string.in_use_nothing))
                    } else {
                        Text(stringResource(R.string.in_use_used_by), fontWeight = FontWeight.Bold)
                        UsageUserList(users, editors::open)
                        Text(stringResource(R.string.in_use_listing_hint), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("usage.close")) { Text(stringResource(R.string.close)) }
            },
        )
    }
    editors.Show()
}

@Composable
private fun CheckingUsageDialog(onDismiss: () -> Unit) {
    AlertDialog(
        modifier = Modifier.testTag("usage.checking"),
        onDismissRequest = onDismiss,
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.in_use_checking))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun UsageUserList(users: List<ResourceUser>, onOpen: (ResourceUser) -> Unit) {
    users.forEach { user ->
        TextButton(
            onClick = { onOpen(user) },
            modifier = Modifier.fillMaxWidth().testTag("usage.user.${user.kind.name.lowercase()}.${user.id}"),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(user.name, fontWeight = FontWeight.Bold)
                val kind = stringResource(
                    when (user.kind) {
                        ResourceUser.Kind.HOST -> R.string.in_use_kind_host
                        ResourceUser.Kind.PROFILE -> R.string.in_use_kind_profile
                        ResourceUser.Kind.SHARE -> R.string.in_use_kind_share
                        ResourceUser.Kind.SNMP_DEVICE -> R.string.in_use_kind_snmp
                        ResourceUser.Kind.PROXMOX_SERVER -> R.string.in_use_kind_proxmox
                        ResourceUser.Kind.KUBE_CLUSTER -> R.string.in_use_kind_kube
                        ResourceUser.Kind.TELNET_HOST -> R.string.in_use_kind_telnet
                    },
                )
                val via = user.via?.let { " · " + stringResource(R.string.in_use_via, it) }.orEmpty()
                Text(kind + via, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Opens a [ResourceUser]'s own editor over the dialog that lists it, the same one its screen uses,
 * so the user changes it without leaving. Each editor gets the full saved row from the ViewModel,
 * never the secret-blanked usage row, so saving it keeps its passwords. Which editor is open is
 * kept as a key in saved state (never a secret), and the editor's work lives where that editor
 * normally keeps it ([KeyedEditorDraftSlot], the share draft, or the editor's own saved fields),
 * so a rotation rebuilds both instead of closing them.
 */
private class UsageEditors(private val viewModel: AppViewModel, private val openKey: MutableState<String?>) {
    private sealed interface Open {
        data class Host(val server: ServerEntity) : Open
        data class Profile(val profile: CredentialProfileEntity) : Open
        data object Share : Open
        data class Snmp(val draft: SnmpDeviceDraft) : Open
        data class Proxmox(val draft: ProxmoxServerDraft) : Open
        data class Kube(val cluster: KubeClusterEntity) : Open
        data class Telnet(val host: TelnetHostEntity) : Open
    }

    var servers: List<ServerEntity> = emptyList()
    var profiles: List<CredentialProfileEntity> = emptyList()
    var shares: List<NetworkShareEntity> = emptyList()
    var snmpDevices: List<SnmpDeviceEntity> = emptyList()
    var proxmoxServers: List<ProxmoxServerEntity> = emptyList()
    var kubeClusters: List<KubeClusterEntity> = emptyList()
    var telnetHosts: List<TelnetHostEntity> = emptyList()

    private fun open(): Open? {
        val key = openKey.value ?: return null
        val id = key.substringAfter(':').toIntOrNull() ?: return null
        return when (key.substringBefore(':')) {
            "host" -> servers.find { it.id == id }?.let(Open::Host)
            "profile" -> profiles.find { it.id == id }?.let(Open::Profile)
            "share" -> shares.find { it.id == id }
                ?.takeIf { viewModel.shareDialogDraft?.draftKey == "share:$id" }?.let { Open.Share }
            "snmp" -> viewModel.snmpDeviceDrafts.current?.takeIf { it.key == key }?.let(Open::Snmp)
            "proxmox" -> viewModel.proxmoxServerDrafts.current?.takeIf { it.key == key }?.let(Open::Proxmox)
            "kube" -> kubeClusters.find { it.id == id }?.let(Open::Kube)
            "telnet" -> telnetHosts.find { it.id == id }?.let(Open::Telnet)
            else -> null
        }
    }

    fun open(user: ResourceUser) {
        openKey.value = when (user.kind) {
            ResourceUser.Kind.HOST -> "host:${user.id}"
            ResourceUser.Kind.PROFILE -> "profile:${user.id}"
            // The share editor lives on the ViewModel's draft; it refuses while another is open.
            ResourceUser.Kind.SHARE -> shares.find { it.id == user.id }?.takeIf { viewModel.beginShareDialog(it) }?.let { "share:${it.id}" }
            ResourceUser.Kind.SNMP_DEVICE -> snmpDevices.find { it.id == user.id }?.let { device ->
                viewModel.openSnmpDeviceEditor(device)
                "snmp:${device.id}"
            }
            ResourceUser.Kind.PROXMOX_SERVER -> proxmoxServers.find { it.id == user.id }?.let { server ->
                viewModel.openProxmoxServerEditor(server)
                "proxmox:${server.id}"
            }
            ResourceUser.Kind.KUBE_CLUSTER -> "kube:${user.id}"
            ResourceUser.Kind.TELNET_HOST -> "telnet:${user.id}"
        }
    }

    @Composable
    fun Show() {
        val done = { openKey.value = null }
        when (val now = open()) {
            null -> Unit
            is Open.Host -> AddServerSheet(viewModel = viewModel, serverToEdit = now.server, onDismiss = done)
            is Open.Profile -> EditCredentialProfileDialog(viewModel, now.profile, onDismiss = done) { ok, _ -> if (ok) done() }
            Open.Share -> {
                ShareEditorDialog(viewModel)
                val editing = viewModel.shareDialogDraft != null
                SafeLaunchedEffect(editing) { if (!editing) done() }
            }
            is Open.Snmp -> SnmpDeviceDialog(viewModel, now.draft) {
                viewModel.closeSnmpDeviceEditor(now.draft)
                done()
            }
            is Open.Proxmox -> ProxmoxServerDialog(viewModel, now.draft) {
                viewModel.closeProxmoxServerEditor(now.draft)
                done()
            }
            is Open.Kube -> KubeClusterEditDialog(viewModel, now.cluster, done)
            is Open.Telnet -> TelnetHostEditDialog(viewModel, now.host, done)
        }
    }
}

@Composable
private fun rememberUsageEditors(viewModel: AppViewModel): UsageEditors {
    val openKey = rememberSaveable { mutableStateOf<String?>(null) }
    val editors = remember(viewModel) { UsageEditors(viewModel, openKey) }
    // Collected while the dialog shows, so a tap finds the full saved row at once.
    editors.servers = viewModel.servers.collectAsStateWithLifecycle().value
    editors.profiles = viewModel.profiles.collectAsStateWithLifecycle().value
    editors.shares = viewModel.networkShares.collectAsStateWithLifecycle().value
    editors.snmpDevices = viewModel.snmpDevices.collectAsStateWithLifecycle().value
    editors.proxmoxServers = viewModel.proxmoxServers.collectAsStateWithLifecycle().value
    editors.kubeClusters = viewModel.kubeClusters.collectAsStateWithLifecycle().value
    editors.telnetHosts = viewModel.telnetHosts.collectAsStateWithLifecycle().value
    return editors
}

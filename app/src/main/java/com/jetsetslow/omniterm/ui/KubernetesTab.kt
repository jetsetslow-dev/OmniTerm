package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.KubeConfigFile
import com.jetsetslow.omniterm.data.KubeContextConfig
import com.jetsetslow.omniterm.data.Kube
import com.jetsetslow.omniterm.data.KubeDeployment
import com.jetsetslow.omniterm.data.KubeHealth
import com.jetsetslow.omniterm.data.KubeNode
import com.jetsetslow.omniterm.data.KubePod
import com.jetsetslow.omniterm.data.KubeService
import com.jetsetslow.omniterm.data.KubeSnapshot
import com.jetsetslow.omniterm.data.KubeView
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.tunnel.TunnelUse
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts

/**
 * The Containers screen's Kubernetes tab: the cluster that the kubectl on [srv] reaches, with its
 * pods, deployments, services and nodes, in the context and namespace picked for this host.
 */
@Composable
internal fun KubernetesTab(viewModel: AppViewModel, srv: ServerEntity) {
    val id = srv.id
    val key = viewModel.kubeKey(id)
    val snapshot = viewModel.kubeSnapshots[key]
    val error = viewModel.kubeErrors[key]
    SafeLaunchedEffect(key) {
        if (viewModel.kubeSnapshots[key] == null && viewModel.kubeLoading[key] != true) viewModel.loadKubernetes(srv)
    }
    Column(Modifier.fillMaxSize()) {
        // Always shown, so a host without kubectl can still reach a saved cluster or import one.
        KubeSourcePicker(viewModel, srv)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                error != null -> KubeErrorPanel(viewModel, id, error)
                snapshot == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                else -> KubeCluster(viewModel, id, snapshot)
            }
        }
    }
}

/** Which cluster the tab shows: the host's kubectl or a saved one; also imports, edits and removes saved ones. */
@Composable
private fun KubeSourcePicker(viewModel: AppViewModel, srv: ServerEntity) {
    val clusters by viewModel.kubeClusters.collectAsStateWithLifecycle()
    val cluster = viewModel.kubeCluster(srv.id)
    val confirm = rememberVmConfirm(viewModel, "kube.source")
    ConfirmHost(confirm)
    var open by remember { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<Int?>(null) }
    // The parsed contexts and a parse error live in the view model (memory only — they carry
    // client keys and tokens, so never saved-instance-state; after process death the file is
    // picked again). Holding them there, rather than in a plain remember here, is what lets the
    // dialog below — and its saveable picks and addresses — survive rotation at all.
    val importing = viewModel.kubeImportContexts(srv.id)
    val importError = viewModel.kubeImportError(srv.id)
    val pickKubeconfig = rememberTextFilePicker { text ->
        try {
            viewModel.setKubeImportContexts(srv.id, KubeConfigFile.parse(text))
        } catch (e: KubeConfigFile.Invalid) {
            viewModel.setKubeImportError(srv.id, e.message)
        }
    }
    val viaHost = stringResource(R.string.kube_via_host, srv.name)
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("kube.source")) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.kube_cluster), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(cluster?.name ?: viaHost, fontSize = 12.sp, fontFamily = OmniFonts.mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        OverflowDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(viaHost, fontSize = 13.sp) },
                onClick = {
                    open = false
                    viewModel.setKubeSource(srv.id, null)
                },
                modifier = Modifier.testTag("kube.source.host"),
            )
            clusters.forEach { saved ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(saved.name, fontFamily = OmniFonts.mono, fontSize = 13.sp)
                            Text(saved.server, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    onClick = {
                        open = false
                        viewModel.setKubeSource(srv.id, saved.id)
                    },
                    modifier = Modifier.testTag("kube.source.cluster.${saved.name}"),
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.kube_import_kubeconfig), fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Filled.UploadFile, contentDescription = null) },
                onClick = {
                    open = false
                    pickKubeconfig()
                },
                modifier = Modifier.testTag("kube.source.import"),
            )
            if (cluster != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.kube_edit_cluster, cluster.name), fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    onClick = {
                        open = false
                        editingId = cluster.id
                    },
                    modifier = Modifier.testTag("kube.source.edit"),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.kube_remove_cluster, cluster.name), color = OmniTheme.status.error, fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = OmniTheme.status.error) },
                    onClick = {
                        open = false
                        confirm.ask(
                            confirm.str(R.string.kube_remove_cluster_title),
                            confirm.str(R.string.kube_remove_cluster_message, cluster.name),
                            confirmLabel = confirm.str(R.string.remove),
                        ) { viewModel.deleteKubeCluster(cluster.id) }
                    },
                    modifier = Modifier.testTag("kube.source.remove"),
                )
            }
        }
    }
    clusters.firstOrNull { it.id == editingId }?.let { saved ->
        KubeClusterEditDialog(viewModel, saved) { editingId = null }
    }
    importing?.let { contexts ->
        KubeImportDialog(viewModel, contexts, onDismiss = { viewModel.clearKubeImport(srv.id) }) { picked, tunnelId ->
            viewModel.clearKubeImport(srv.id)
            viewModel.saveKubeClusters(srv.id, picked, tunnelId)
        }
    }
    importError?.let { message ->
        AlertDialog(
            onDismissRequest = { viewModel.setKubeImportError(srv.id, null) },
            title = { Text(stringResource(R.string.kube_import_title)) },
            text = { Text(message, Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { viewModel.setKubeImportError(srv.id, null) }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/**
 * Edits a saved cluster: its name, its API server's address and the VPN tunnel it goes through.
 * Its credentials and namespace stay as imported.
 */
@Composable
internal fun KubeClusterEditDialog(viewModel: AppViewModel, start: KubeClusterEntity, onDone: () -> Unit) {
    var name by rememberSaveable(start.id) { mutableStateOf(start.name) }
    var server by rememberSaveable(start.id) { mutableStateOf(start.server) }
    var tunnelId by rememberSaveable(start.id) { mutableStateOf(start.tunnelId) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun save() {
        saving = true
        viewModel.updateKubeCluster(start, name, server, tunnelId) { why ->
            saving = false
            if (why == null) onDone() else error = why
        }
    }
    fun hasChanges() = name != start.name || server != start.server || tunnelId != start.tunnelId
    DeviceFormDialog(stringResource(R.string.kube_edit_title), "kube.edit", error, saving, ::hasChanges, ::save, onDone) {
        OutlinedTextField(
            name, { name = it; error = null }, label = { Text(stringResource(R.string.snmp_name)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("kube.edit.field.name"),
        )
        OutlinedTextField(
            server, { server = it.trim(); error = null }, label = { Text(stringResource(R.string.kube_address)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("kube.edit.field.server"),
        )
        TunnelChoice(viewModel, tunnelId, { tunnelId = it }, stringResource(R.string.tunnel_only_note), "kube.edit", use = TunnelUse.OTHER)
    }
}

/**
 * Picks which of a kubeconfig's contexts to save, with each one's address editable: a kubeconfig
 * written on the cluster's own machine often names 127.0.0.1, which the phone cannot reach. The
 * VPN tunnel picked here is saved with them; no cluster is contacted before that.
 */
@Composable
internal fun KubeImportDialog(
    viewModel: AppViewModel,
    contexts: List<KubeContextConfig>,
    onDismiss: () -> Unit,
    onSave: (List<KubeContextConfig>, tunnelId: Int?) -> Unit,
) {
    var tunnelId by rememberSaveable(contexts) { mutableStateOf<Int?>(null) }
    // Saveable so rotating (or process death) with the dialog open keeps the picks and the edited
    // addresses: both are plain strings. The contexts themselves stay out of saved state (above).
    var chosen by rememberSaveable(
        contexts,
        saver = listSaver(save = { it.value.toList() }, restore = { mutableStateOf(it.toSet()) }),
    ) { mutableStateOf(contexts.filter { it.unsupported == null }.map { it.name }.toSet()) }
    var addresses by rememberSaveable(
        contexts,
        saver = listSaver<MutableState<Map<String, String>>, String>(
            save = { state -> state.value.entries.flatMap { listOf(it.key, it.value) } },
            restore = { saved ->
                mutableStateOf(saved.chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] })
            },
        ),
    ) { mutableStateOf(contexts.associate { it.name to it.server }) }
    // The same strict check the parser and the save boundary use, not a prefix test: an address
    // with a space in it starts with https:// too, and only fails later, in the HTTP stack.
    fun validAddress(name: String) = KubeConfigFile.isValidServerAddress(addresses[name].orEmpty(), requireHttps = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kube_import_title)) },
        text = {
            Column(Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                Text(
                    stringResource(
                        if (contexts.any { it.unsupported == null }) R.string.kube_import_explainer else R.string.kube_import_none,
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                contexts.forEach { context ->
                    val usable = context.unsupported == null
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Checkbox(
                            checked = context.name in chosen,
                            onCheckedChange = { on -> chosen = if (on) chosen + context.name else chosen - context.name },
                            enabled = usable,
                            modifier = Modifier.testTag("kube.import.pick.${context.name}"),
                        )
                        Text(context.name, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono, fontSize = 13.sp)
                    }
                    if (!usable) {
                        Text(context.unsupported.orEmpty(), fontSize = 11.sp, color = OmniTheme.status.error)
                    } else if (context.name in chosen) {
                        OutlinedTextField(
                            value = addresses[context.name].orEmpty(),
                            onValueChange = { addresses = addresses + (context.name to it) },
                            label = { Text(stringResource(R.string.kube_address)) },
                            singleLine = true,
                            isError = !validAddress(context.name),
                            supportingText = if (validAddress(context.name)) null else ({ Text(stringResource(R.string.kube_address_error)) }),
                            modifier = Modifier.fillMaxWidth().testTag("kube.import.address.${context.name}"),
                        )
                    }
                }
                if (contexts.any { it.unsupported == null }) {
                    Spacer(Modifier.height(8.dp))
                    TunnelChoice(viewModel, tunnelId, { tunnelId = it }, stringResource(R.string.tunnel_only_note), "kube.import", use = TunnelUse.OTHER)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(contexts.filter { it.name in chosen }.map { it.copy(server = addresses[it.name].orEmpty().trim().trimEnd('/')) }, tunnelId) },
                enabled = chosen.isNotEmpty() && chosen.all(::validAddress),
                modifier = Modifier.testTag("kube.import.save"),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun KubeErrorPanel(viewModel: AppViewModel, serverId: Int, error: String) {
    val hint = Kube.hint(error)
    RemoteErrorPanel(
        title = stringResource(R.string.kube_could_not_reach_cluster),
        error = error,
        onRetry = { viewModel.loadKubernetes(viewModel.servers.value.firstOrNull { it.id == serverId }) },
        hint = when {
            error == Kube.NO_KUBECTL -> stringResource(R.string.kube_install_hint)
            hint == Kube.Hint.K3sRootOnly -> stringResource(R.string.kube_k3s_root_only_hint)
            hint == Kube.Hint.NoCluster -> stringResource(R.string.kube_no_cluster_hint)
            else -> null
        },
    ) {
        if (hint == Kube.Hint.K3sRootOnly) {
            Text(
                Kube.K3S_COPY_CONFIG,
                fontFamily = OmniFonts.mono,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
            TextButton(onClick = { viewModel.kubeCopyK3sConfig(serverId) }, modifier = Modifier.testTag("kube.copyK3sConfig")) {
                Text(stringResource(R.string.kube_copy_k3s_config))
            }
        }
    }
}

@Composable
private fun KubeCluster(viewModel: AppViewModel, serverId: Int, snapshot: KubeSnapshot) {
    val scope = viewModel.kubeScope(serverId)
    val loading = viewModel.kubeLoading[viewModel.kubeKey(serverId)] == true
    // A saved cluster is one context already; only a host's kubectl offers others.
    val viaHost = viewModel.kubeCluster(serverId) == null
    // Ages count from when the lists arrived, like the rest of what they show.
    val now = remember(snapshot) { System.currentTimeMillis() }
    var search by remember(serverId) { mutableStateOf("") }
    val query = search.trim()
    fun matches(name: String, namespace: String = "") =
        query.isBlank() || name.contains(query, ignoreCase = true) || namespace.contains(query, ignoreCase = true)
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val setup = snapshot.setup
            val current = setup.currentContext
            if (viaHost) KubePicker(
                label = stringResource(R.string.kube_context),
                value = scope.context ?: current ?: stringResource(R.string.kube_no_context),
                options = setup.contexts.map { name ->
                    // The current context is picked by naming none, so kubectl's own choice is followed.
                    (if (name == current) null else name) to
                        if (name == current) stringResource(R.string.kube_current_context, name) else name
                },
                onPick = { viewModel.setKubeContext(serverId, it) },
                tag = "kube.context",
                modifier = Modifier.weight(1f),
            )
            KubePicker(
                label = stringResource(R.string.kube_namespace),
                value = scope.namespace.ifBlank { stringResource(R.string.kube_all_namespaces) },
                options = listOf("" to stringResource(R.string.kube_all_namespaces)) + snapshot.namespaces.map { it to it },
                onPick = { viewModel.setKubeNamespace(serverId, it.orEmpty()) },
                tag = "kube.namespace",
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { viewModel.kubeEvents(serverId) }, enabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning, modifier = Modifier.testTag("kube.events")) {
                Icon(Icons.AutoMirrored.Filled.EventNote, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.kube_events), fontSize = 12.sp)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScrollWithIndicators(rememberScrollState(), arrowStrip = true).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KubeView.entries.forEach { view ->
                val count = when (view) {
                    KubeView.Pods -> snapshot.pods.size
                    KubeView.Deployments -> snapshot.deployments.size
                    KubeView.Services -> snapshot.services.size
                    KubeView.Nodes -> snapshot.nodes.size
                }
                FilterChip(
                    selected = scope.view == view,
                    onClick = { viewModel.setKubeView(serverId, view) },
                    // A view nobody has opened yet has no count to show — its empty list means
                    // "not fetched", not "nothing there", so the chip carries no number until then.
                    label = {
                        Text(
                            if (view in snapshot.loadedViews) {
                                stringResource(R.string.kube_view_count, stringResource(view.label), count)
                            } else {
                                stringResource(view.label)
                            },
                            fontSize = 12.sp,
                        )
                    },
                    modifier = Modifier.testTag("kube.view.${view.name}").heightIn(min = 48.dp),
                )
            }
            if (loading) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        OmniFilterField(
            value = search,
            onValueChange = { search = it },
            placeholder = stringResource(R.string.search),
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("k8s.search"),
        )
        val viewError = snapshot.errors[scope.view]
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (viewError != null) {
                KubeErrorPanel(viewModel, serverId, viewError)
            } else if (scope.view !in snapshot.loadedViews) {
                // This view's list is still on its way (or about to be asked for): say so here
                // instead of showing the empty not-yet-fetched list as an empty cluster.
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                when (scope.view) {
                    KubeView.Pods -> PodList(viewModel, serverId, snapshot.pods.filter { matches(it.name, it.namespace) }, now)
                    KubeView.Deployments -> DeploymentList(viewModel, serverId, snapshot.deployments.filter { matches(it.name, it.namespace) }, now)
                    KubeView.Services -> ServiceList(viewModel, serverId, snapshot.services.filter { matches(it.name, it.namespace) })
                    KubeView.Nodes -> NodeList(viewModel, serverId, snapshot.nodes.filter { matches(it.name) }, now)
                }
            }
        }
    }
}

private val KubeView.label: Int
    get() = when (this) {
        KubeView.Pods -> R.string.kube_view_pods
        KubeView.Deployments -> R.string.kube_view_deployments
        KubeView.Services -> R.string.kube_view_services
        KubeView.Nodes -> R.string.kube_view_nodes
    }

@Composable
private fun healthColor(health: KubeHealth): Color = when (health) {
    KubeHealth.Ok -> OmniTheme.status.ok
    KubeHealth.Progressing -> OmniTheme.status.warn
    KubeHealth.Failed -> OmniTheme.status.error
    KubeHealth.Idle -> MaterialTheme.colorScheme.outline
}

/** A labelled value that opens a menu of [options] (value to pick, text shown). */
@Composable
private fun KubePicker(
    label: String,
    value: String,
    options: List<Pair<String?, String>>,
    onPick: (String?) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag(tag)) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, fontSize = 12.sp, fontFamily = OmniFonts.mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        OverflowDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (pick, text) ->
                DropdownMenuItem(
                    text = { Text(text, fontFamily = OmniFonts.mono, fontSize = 13.sp) },
                    onClick = {
                        open = false
                        onPick(pick)
                    },
                    modifier = Modifier.testTag("$tag.option.${pick.orEmpty()}"),
                )
            }
        }
    }
}

@Composable
private fun EmptyList(text: String) {
    Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun KubeCardHeader(name: String, detail: String, state: String, stateColor: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.Bold, fontSize = 14.sp, fontFamily = OmniFonts.mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) {
                Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(state, fontWeight = FontWeight.Bold, color = stateColor, fontSize = 13.sp)
    }
}

@Composable
private fun KubeLine(text: String) {
    Text(text, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KubeActions(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun PodList(viewModel: AppViewModel, serverId: Int, pods: List<KubePod>, now: Long) {
    val confirm = rememberVmConfirm(viewModel, "kube.pods")
    ConfirmHost(confirm)
    // While an action stream runs — or a Compose deploy runs anywhere, the same shared
    // gate Containers uses — every button that would start another stream is disabled.
    val streaming = viewModel.actionStreamRunning || viewModel.composeDeployRunning
    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pods.isEmpty()) item { EmptyList(stringResource(R.string.kube_no_pods)) }
        uniqueItems(pods, key = { "${it.namespace}/${it.name}" }) { pod ->
            val color = healthColor(pod.health)
            val tag = "kube.pod.${pod.namespace}.${pod.name}"
            OmniCard(modifier = Modifier.fillMaxWidth().testTag(tag), ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    KubeCardHeader(
                        name = pod.name,
                        detail = listOf(pod.namespace, pod.node, pod.ip).filter { it.isNotBlank() }.joinToString(" · "),
                        state = pod.status,
                        stateColor = color,
                    )
                    KubeLine(stringResource(R.string.kube_pod_line, pod.ready, pod.total, pod.restarts, Kube.age(pod.startedAt, now)))
                    KubeActions {
                        OmniActionButton(stringResource(R.string.logs), onClick = { viewModel.kubePodLogs(serverId, pod) }, small = true, enabled = !streaming, modifier = Modifier.testTag("$tag.logs"))
                        PodShellButton(tag = tag, enabled = pod.status == "Running", containers = pod.containers) { container ->
                            viewModel.kubeExec(serverId, pod, container)
                        }
                        OmniActionButton(stringResource(R.string.kube_describe), onClick = { viewModel.kubeDescribe(serverId, "pod", pod.namespace, pod.name) }, small = true, enabled = !streaming, modifier = Modifier.testTag("$tag.describe"))
                        var open by remember { mutableStateOf(false) }
                        Box {
                            MoreIconButton("$tag.more", stringResource(R.string.more_actions_for, pod.name)) { open = true }
                            ActionMenu(
                                expanded = open,
                                groups = listOf(
                                    MenuGroup(
                                        R.string.action_group_view,
                                        buildList {
                                            add(MenuAction(stringResource(R.string.follow), "$tag.follow", enabled = !streaming) { viewModel.kubePodLogs(serverId, pod, follow = true) })
                                            if (pod.restarts > 0) {
                                                add(MenuAction(stringResource(R.string.kube_previous_logs), "$tag.previous", enabled = !streaming) { viewModel.kubePodLogs(serverId, pod, previous = true) })
                                            }
                                        },
                                    ),
                                    MenuGroup(
                                        R.string.action_group_remove,
                                        listOf(
                                            MenuAction(stringResource(R.string.delete), "$tag.delete", enabled = !streaming, destructive = true) {
                                                // Bound to this host+cluster at open, as Scale is (U4-9): a
                                                // source switch meanwhile refuses instead of deleting a
                                                // same-named pod on the new source's cluster.
                                                val boundKey = viewModel.kubeKey(serverId)
                                                confirm.ask(
                                                    confirm.str(R.string.kube_delete_pod_title),
                                                    confirm.str(R.string.kube_delete_pod_message, pod.name, pod.namespace),
                                                    confirmLabel = confirm.str(R.string.delete),
                                                ) { viewModel.kubeDeletePod(serverId, pod, expectedServerId = serverId, expectedKubeKey = boundKey) }
                                            },
                                        ),
                                    ),
                                ),
                                onDismiss = { open = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Opens a shell in a pod; with several containers it asks which first. */
@Composable
private fun PodShellButton(tag: String, enabled: Boolean, containers: List<String>, onOpen: (String?) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        OmniActionButton(
            stringResource(R.string.shell),
            onClick = { if (containers.size > 1) choosing = true else onOpen(null) },
            containerColor = OmniTheme.status.ok,
            small = true,
            enabled = enabled,
            modifier = Modifier.testTag("$tag.shell"),
        )
        OverflowDropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            Text(
                stringResource(R.string.kube_choose_container),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            containers.forEach { container ->
                DropdownMenuItem(
                    text = { Text(container, fontFamily = OmniFonts.mono, fontSize = 13.sp) },
                    onClick = {
                        choosing = false
                        onOpen(container)
                    },
                )
            }
        }
    }
}

@Composable
private fun DeploymentList(viewModel: AppViewModel, serverId: Int, deployments: List<KubeDeployment>, now: Long) {
    val confirm = rememberVmConfirm(viewModel, "kube.deployments")
    ConfirmHost(confirm)
    val streaming = viewModel.actionStreamRunning || viewModel.composeDeployRunning
    // The Scale dialog is VM-held (pendingKubeScale), bound to its host+cluster key at open:
    // rotation keeps the dialog and its binding, and kubeAction refuses if either changed.
    viewModel.pendingKubeScale?.let { target ->
        ScaleDialog(target.deployment, streaming = streaming, onDismiss = { viewModel.cancelKubeScale() }) { replicas ->
            viewModel.confirmKubeScale(replicas)
        }
    }
    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (deployments.isEmpty()) item { EmptyList(stringResource(R.string.kube_no_deployments)) }
        uniqueItems(deployments, key = { "${it.namespace}/${it.name}" }) { deployment ->
            val color = healthColor(deployment.health)
            val tag = "kube.deployment.${deployment.namespace}.${deployment.name}"
            OmniCard(modifier = Modifier.fillMaxWidth().testTag(tag), ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    KubeCardHeader(
                        name = deployment.name,
                        detail = deployment.namespace,
                        state = "${deployment.ready}/${deployment.desired}",
                        stateColor = color,
                    )
                    KubeLine(
                        stringResource(
                            R.string.kube_deployment_line,
                            deployment.upToDate,
                            deployment.available,
                            Kube.age(deployment.createdAt, now),
                        ),
                    )
                    if (deployment.images.isNotEmpty()) {
                        Text(
                            deployment.images.joinToString(", "),
                            fontSize = 11.sp,
                            fontFamily = OmniFonts.mono,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    KubeActions {
                        OmniActionButton(stringResource(R.string.logs), onClick = { viewModel.kubeDeploymentLogs(serverId, deployment) }, small = true, enabled = !streaming, modifier = Modifier.testTag("$tag.logs"))
                        OmniActionButton(
                            stringResource(R.string.scale),
                            onClick = { viewModel.beginKubeScale(deployment, serverId) },
                            containerColor = OmniTheme.status.ok, small = true, enabled = !streaming,
                            modifier = Modifier.testTag("$tag.scale"),
                        )
                        var open by remember { mutableStateOf(false) }
                        Box {
                            MoreIconButton("$tag.more", stringResource(R.string.more_actions_for, deployment.name)) { open = true }
                            ActionMenu(
                                expanded = open,
                                groups = listOf(
                                    MenuGroup(
                                        R.string.action_group_view,
                                        listOf(MenuAction(stringResource(R.string.kube_describe), "$tag.describe", enabled = !streaming) { viewModel.kubeDescribe(serverId, "deployment", deployment.namespace, deployment.name) }),
                                    ),
                                    MenuGroup(
                                        R.string.action_group_run,
                                        listOf(
                                            MenuAction(stringResource(R.string.restart), "$tag.restart", enabled = !streaming) {
                                                val boundKey = viewModel.kubeKey(serverId)
                                                confirm.ask(
                                                    confirm.str(R.string.kube_restart_title),
                                                    confirm.str(R.string.kube_restart_message, deployment.name),
                                                    confirmLabel = confirm.str(R.string.restart),
                                                    destructive = false,
                                                ) { viewModel.kubeRestart(serverId, deployment, expectedServerId = serverId, expectedKubeKey = boundKey) }
                                            },
                                        ),
                                    ),
                                ),
                                onDismiss = { open = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScaleDialog(deployment: KubeDeployment, streaming: Boolean, onDismiss: () -> Unit, onScale: (Int) -> Unit) {
    var text by rememberSaveable(deployment.namespace, deployment.name) { mutableStateOf(deployment.desired.toString()) }
    val replicas = text.toIntOrNull()?.takeIf { it in 0..Kube.MAX_REPLICAS }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kube_scale_title, deployment.name)) },
        text = {
            OverflowDialogBody {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter(Char::isDigit).take(4) },
                    label = { Text(stringResource(R.string.kube_replicas)) },
                    singleLine = true,
                    isError = replicas == null,
                    supportingText = if (replicas == null) {
                        { Text(stringResource(R.string.kube_replicas_error, Kube.MAX_REPLICAS)) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("kube.scale.replicas"),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { replicas?.let(onScale) }, enabled = replicas != null && !streaming, modifier = Modifier.testTag("kube.scale.confirm")) {
                Text(stringResource(R.string.scale))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ServiceList(viewModel: AppViewModel, serverId: Int, services: List<KubeService>) {
    val streaming = viewModel.actionStreamRunning || viewModel.composeDeployRunning
    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (services.isEmpty()) item { EmptyList(stringResource(R.string.kube_no_services)) }
        uniqueItems(services, key = { "${it.namespace}/${it.name}" }) { service ->
            OmniCard(modifier = Modifier.fillMaxWidth().testTag("kube.service.${service.namespace}.${service.name}"), ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    KubeCardHeader(name = service.name, detail = service.namespace, state = service.type, stateColor = OmniTheme.status.info)
                    if (service.clusterIp.isNotBlank() && service.clusterIp != "None") {
                        KubeLine(stringResource(R.string.kube_cluster_ip, service.clusterIp))
                    }
                    if (service.ports.isNotEmpty()) KubeLine(stringResource(R.string.kube_ports, service.ports.joinToString(", ")))
                    if (service.external.isNotEmpty()) KubeLine(stringResource(R.string.kube_external, service.external.joinToString(", ")))
                    KubeActions {
                        OmniActionButton(stringResource(R.string.kube_describe), onClick = { viewModel.kubeDescribe(serverId, "service", service.namespace, service.name) }, small = true, enabled = !streaming)
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeList(viewModel: AppViewModel, serverId: Int, nodes: List<KubeNode>, now: Long) {
    val confirm = rememberVmConfirm(viewModel, "kube.nodes")
    ConfirmHost(confirm)
    val streaming = viewModel.actionStreamRunning || viewModel.composeDeployRunning
    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (nodes.isEmpty()) item { EmptyList(stringResource(R.string.kube_no_nodes)) }
        uniqueItems(nodes, key = { it.name }) { node ->
            val color = healthColor(node.health)
            OmniCard(modifier = Modifier.fillMaxWidth().testTag("kube.node.${node.name}"), ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    KubeCardHeader(
                        name = node.name,
                        detail = listOf(node.internalIp, node.version).filter { it.isNotBlank() }.joinToString(" · "),
                        state = stringResource(
                            when {
                                !node.ready -> R.string.kube_node_not_ready
                                !node.schedulable -> R.string.kube_scheduling_disabled
                                else -> R.string.kube_node_ready
                            },
                        ),
                        stateColor = color,
                    )
                    if (node.roles.isNotEmpty()) {
                        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            node.roles.forEach { OmniBadge(it, color = OmniTheme.status.info) }
                        }
                    }
                    KubeLine(
                        listOf(node.os, node.cpu, node.memory, stringResource(R.string.kube_age, Kube.age(node.createdAt, now)))
                            .filter { it.isNotBlank() }.joinToString(" · "),
                    )
                    KubeActions {
                        OmniActionButton(stringResource(R.string.kube_describe), onClick = { viewModel.kubeDescribe(serverId, "node", null, node.name) }, small = true, enabled = !streaming)
                        if (node.schedulable) {
                            OmniActionButton(
                                stringResource(R.string.kube_cordon),
                                onClick = {
                                    val boundKey = viewModel.kubeKey(serverId)
                                    confirm.ask(
                                        confirm.str(R.string.kube_cordon_title),
                                        confirm.str(R.string.kube_cordon_message, node.name),
                                        confirmLabel = confirm.str(R.string.kube_cordon),
                                    ) { viewModel.kubeCordon(serverId, node, cordon = true, expectedServerId = serverId, expectedKubeKey = boundKey) }
                                },
                                containerColor = OmniTheme.status.warn,
                                small = true,
                                enabled = !streaming,
                            )
                        } else {
                            OmniActionButton(
                                stringResource(R.string.kube_uncordon),
                                onClick = {
                                    val boundKey = viewModel.kubeKey(serverId)
                                    confirm.ask(
                                        confirm.str(R.string.kube_uncordon_title),
                                        confirm.str(R.string.kube_uncordon_message, node.name),
                                        confirmLabel = confirm.str(R.string.kube_uncordon),
                                        destructive = false,
                                    ) { viewModel.kubeCordon(serverId, node, cordon = false, expectedServerId = serverId, expectedKubeKey = boundKey) }
                                },
                                containerColor = OmniTheme.status.ok,
                                small = true,
                                enabled = !streaming,
                            )
                        }
                    }
                }
            }
        }
    }
}

package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.data.*
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.jetsetslow.omniterm.R

// Infra sub-tab indices, named because two of them are referenced from outside the tab row itself:
// opening a stack jumps to the builder, and Back out of the builder returns to the stack list.
internal const val INFRA_TAB_STACKS = 0
internal const val INFRA_TAB_BUILDER = 1
internal const val INFRA_TAB_COUNT = 5

// Infrastructure is partitioned into four sections (owner, Dec 11-12): Ansible runs and
// Terraform configs are automation executed from the selected host, the Containers
// section keeps the runtime tabs (stacks, builder, images, volumes, networks), and
// Kubernetes is its own section alongside them.
internal const val INFRA_SECTION_ANSIBLE = 0
internal const val INFRA_SECTION_CONTAINERS = 1
internal const val INFRA_SECTION_TERRAFORM = 2
internal const val INFRA_SECTION_KUBERNETES = 3

@Composable
fun InfraScreen(viewModel: AppViewModel) {
    // Kept while offline: Compose drafts remain editable. Load the real container runtime state
    // whenever the host changes.
    val srv = screenHost(viewModel) { if (it != null) viewModel.loadDocker() }

    val typing = typingInLandscape()
    Column(modifier = Modifier.fillMaxSize()) {
        // Online hosts, like the other tabs, plus the host in use and any offline host still holding
        // an unsaved Compose draft, so switching away never strands that draft.
        if (!typing) ServerSelectorBar(
            viewModel,
            overrideServer = srv,
            onlineOnly = true,
            alsoOffer = { it.id == srv?.id || viewModel.hasUnsavedComposeDraft(it.id) },
            onServerChange = { viewModel.loadDocker() },
        )
        // An automation run lives in the ViewModel, so its trace renders once here for every
        // Infra section (Containers/Kubernetes included), not only inside the Ansible/Terraform
        // views that started it; its dialog is mounted at the foot of this Column.
        AutomationBusyBanner(viewModel)
        // A refused second run attempt, at this level alongside the banner: it used to
        // render only inside the Ansible/Terraform views that started the refused run.
        AutomationAlreadyRunningNotice(viewModel)
        if (srv == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_online_hosts_available_container_data), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // A finished run's dialog must stay reachable with no host selected (the
            // run lives in the ViewModel): render it before this early return too.
            if (viewModel.automationOutputVisible) AutomationRunDialog(viewModel) { viewModel.hideAutomationOutput() }
            return@Column
        }

        // Reload belongs to Containers and Kubernetes (the Ansible/Terraform lists are live
        // flows; reloading Docker there did nothing visible). While a load runs the button
        // spins and stops.
        if (!typing && (viewModel.infraSection == INFRA_SECTION_CONTAINERS || viewModel.infraSection == INFRA_SECTION_KUBERNETES)) Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.infra_title, srv.name), fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
            val refreshing = if (viewModel.infraSection == INFRA_SECTION_KUBERNETES) {
                viewModel.isKubernetesLoading(srv)
            } else {
                viewModel.dockerLoading
            }
            IconButton(
                onClick = {
                    if (viewModel.infraSection == INFRA_SECTION_KUBERNETES) viewModel.loadKubernetes(srv, refreshAll = true) else viewModel.loadDocker()
                },
                enabled = !refreshing,
                modifier = Modifier.testTag("infra.reload"),
            ) {
                if (refreshing) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.reload))
                }
            }
        }
        // Scrolls: with larger text the last chip was left a sliver and broke its label by letter.
        if (!typing) Row(
            modifier = Modifier.fillMaxWidth().horizontalScrollWithIndicators(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = viewModel.infraSection == INFRA_SECTION_ANSIBLE,
                onClick = { viewModel.infraSection = INFRA_SECTION_ANSIBLE },
                label = { Text(stringResource(R.string.infra_section_ansible)) },
                modifier = Modifier.testTag("infra.section.ansible").heightIn(min = 48.dp),
            )
            FilterChip(
                selected = viewModel.infraSection == INFRA_SECTION_CONTAINERS,
                onClick = { viewModel.infraSection = INFRA_SECTION_CONTAINERS },
                label = { Text(stringResource(R.string.infra_section_containers)) },
                modifier = Modifier.testTag("infra.section.containers").heightIn(min = 48.dp),
            )
            FilterChip(
                selected = viewModel.infraSection == INFRA_SECTION_KUBERNETES,
                onClick = { viewModel.infraSection = INFRA_SECTION_KUBERNETES },
                label = { Text(stringResource(R.string.kubernetes)) },
                modifier = Modifier.testTag("infra.section.kubernetes").heightIn(min = 48.dp),
            )
            FilterChip(
                selected = viewModel.infraSection == INFRA_SECTION_TERRAFORM,
                onClick = { viewModel.infraSection = INFRA_SECTION_TERRAFORM },
                label = { Text(stringResource(R.string.infra_section_terraform)) },
                modifier = Modifier.testTag("infra.section.terraform").heightIn(min = 48.dp),
            )
        }
        val pages = rememberSubtabPages(viewModel.activeInfraTab, INFRA_TAB_COUNT) { viewModel.activeInfraTab = it }
        // The runtime subtabs belong to Containers only; Ansible, Kubernetes and Terraform
        // are single pages under their section chips.
        if (!typing && viewModel.infraSection == INFRA_SECTION_CONTAINERS) SubtabRow(
            pages,
            scrollable = true,
            edgePadding = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Tab(selected = viewModel.activeInfraTab == 0, onClick = { viewModel.activeInfraTab = 0 }) { Text(stringResource(R.string.stacks), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 1) }
            Tab(selected = viewModel.activeInfraTab == 1, onClick = { viewModel.activeInfraTab = 1 }) { Text(stringResource(R.string.builder), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 1) }
            Tab(selected = viewModel.activeInfraTab == 2, onClick = { viewModel.activeInfraTab = 2 }) { Text(stringResource(R.string.images), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 1) }
            Tab(selected = viewModel.activeInfraTab == 3, onClick = { viewModel.activeInfraTab = 3 }) { Text(stringResource(R.string.volumes), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 1) }
            Tab(selected = viewModel.activeInfraTab == 4, onClick = { viewModel.activeInfraTab = 4 }) { Text(stringResource(R.string.networks), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), maxLines = 1) }
        }

        when (viewModel.infraSection) {
            INFRA_SECTION_ANSIBLE -> Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                AnsiblePlaybooksView(viewModel, srv)
            }
            INFRA_SECTION_TERRAFORM -> Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                TerraformConfigsView(viewModel, srv)
            }
            // A cluster's hosts often run no Docker at all, so this section ignores the container lists' state.
            INFRA_SECTION_KUBERNETES -> Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                KubernetesTab(viewModel, srv)
            }
            else -> SubtabPager(pages, Modifier.fillMaxWidth().weight(1f)) { page ->
            Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                when {
                    page == INFRA_TAB_BUILDER ->
                        ComposeBuilder(viewModel)
                    // Only a page with nothing to show yet waits on a spinner: a reload of a host
                    // running no containers kept Images, Volumes and Networks, and their scroll.
                    infraPageWaits(page, viewModel.dockerLoading, viewModel.dockerContainers, viewModel.dockerImages, viewModel.dockerVolumes, viewModel.dockerNetworks) ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    viewModel.dockerError != null ->
                        ContainerRuntimeError(viewModel.dockerError!!, onRetry = { viewModel.loadDocker() })
                    else -> when (page) {
                        0 -> StacksView(viewModel, viewModel.dockerContainers)
                        2 -> ImageList(viewModel, viewModel.dockerImages)
                        3 -> VolumeList(viewModel, viewModel.dockerVolumes)
                        4 -> NetworkList(viewModel, viewModel.dockerNetworks)
                        else -> StacksView(viewModel, viewModel.dockerContainers)
                    }
                }
            }
            }
        }
        if (viewModel.automationOutputVisible) AutomationRunDialog(viewModel) { viewModel.hideAutomationOutput() }
    }
}

/**
 * Whether Containers' list [page] shows a spinner while the lists load: only when the list it shows
 * is empty. It used to follow the containers alone, so on a host running none every reload swapped
 * Images, Volumes and Networks for a spinner and lost their scroll position (#164's backlog).
 */
internal fun infraPageWaits(page: Int, loading: Boolean, containers: List<*>, images: List<*>, volumes: List<*>, networks: List<*>): Boolean =
    loading && when (page) {
        2 -> images
        3 -> volumes
        4 -> networks
        else -> containers
    }.isEmpty()

@Composable
private fun ContainerRuntimeError(error: String, onRetry: (() -> Unit)? = null) = RemoteErrorPanel(
    title = stringResource(R.string.could_not_query_containers),
    error = error,
    hint = stringResource(R.string.is_docker_or_podman_installed_and),
    onRetry = onRetry,
)

/** A failed remote query: [title], the [error] as the host said it (selectable and copyable), and a [hint]. */
@Composable
internal fun RemoteErrorPanel(
    title: String,
    error: String,
    hint: String?,
    onRetry: (() -> Unit)? = null,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val copyToClipboard = rememberClipboardCopy()
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = OmniTheme.status.error, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(8.dp))
        Text(title, fontWeight = FontWeight.Bold)
        Box(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 96.dp, max = 220.dp)
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black)
                .verticalScrollWithIndicators(scroll)
                .padding(10.dp),
        ) {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(
                    error,
                    fontSize = 11.sp,
                    color = Color.White,
                    fontFamily = OmniFonts.mono,
                )
            }
        }
        if (onRetry != null) {
            TextButton(onClick = onRetry, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.retry))
            }
        }
        TextButton(
            onClick = { copyToClipboard(error) },
            modifier = Modifier.padding(top = 4.dp),
        ) {
            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.copy_error))
        }
        if (hint != null) Text(hint,
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
        )
        extra()
    }
}

/**
 * DOCKER/PODMAN badge. A host running both lists each runtime's resources side by side — the same
 * `repo:tag` pulled into each, a `bridge` network per runtime — and nothing else on those rows says
 * which one owns the entry. Stacks already carried this badge; images, volumes and networks now
 * render the identical one.
 */
/** A stack card's top row: its name, runtime and folder, and on the right its [state] above [stateLabel]. */
@Composable
private fun StackCardHeader(
    name: String,
    runtime: String,
    iconTint: Color,
    folder: String,
    state: String,
    stateColor: Color,
    stateLabel: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Layers, contentDescription = null, tint = iconTint)
            Spacer(Modifier.width(12.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, fontWeight = FontWeight.Bold, fontSize = 16.sp, fontFamily = OmniFonts.mono)
                    Spacer(Modifier.width(6.dp))
                    RuntimeTag(runtime)
                }
                Text(
                    folder,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = OmniFonts.mono,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(state, fontWeight = FontWeight.Bold, color = stateColor)
            Text(stateLabel, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RuntimeTag(runtime: String) {
    if (runtime.isBlank()) return
    OmniBadge(
        runtime.uppercase(),
        color = if (runtime == "podman") OmniTheme.status.accent else OmniTheme.status.info,
    )
}

@Composable
private fun StacksView(viewModel: AppViewModel, containers: List<SimContainer>) {
    val scope = rememberSafeCoroutineScope("InfraScreen")
    // The DOWN/Scale/Ports dialog targets are VM-held with their host captured at open
    // (viewModel.pendingStackDown & friends): rotation keeps them, and a host switch
    // mid-dialog confirms against the captured host, whose guard then refuses.
    var editBuilderError by remember { mutableStateOf<String?>(null) }
    val hostChangedMessage = stringResource(R.string.action_skipped_host_changed)
    val copyToClipboard = rememberClipboardCopy()
    val confirm = rememberVmConfirm(viewModel, "infra.stacks")
    ConfirmHost(confirm)
    val containerConfirm = rememberVmConfirm(viewModel, "infra.containers")
    ContainerActionConfirmHost(containerConfirm)
    val stacks = remember(containers) {
        containers.groupBy { it.runtime to it.group }.map { (key, list) ->
            val (runtime, name) = key
            val portDetails = list
                .filter { it.ports != "—" }
                .map { ContainerPortDetail(it.name, it.composeService.ifBlank { it.name.substringBefore('_') }, it.ports) }
            StackSummary(
                name = name,
                runtime = runtime,
                total = list.size,
                running = list.count { it.status == "running" },
                unhealthy = list.count { it.health == "unhealthy" },
                restarting = list.count { it.status == "restarting" },
                restartCount = list.sumOf { it.restartCount },
                exposedPorts = portDetails.size,
                portDetails = portDetails,
                oldestCreatedAt = list.mapNotNull { it.createdAt.takeIf(String::isNotBlank) }.minOrNull().orEmpty(),
                // Podman/podman-compose frequently sets the config_files label but NOT
                // working_dir; the helper falls back to the first absolute config file's parent
                // directory — the directory `compose` would `cd` into anyway.
                workingDir = com.jetsetslow.omniterm.data.RemoteParsers.composeStackWorkingDir(
                    list.firstOrNull { it.composeWorkingDir.isNotBlank() }?.composeWorkingDir.orEmpty(),
                    list.firstOrNull { it.composeConfigFiles.isNotBlank() }?.composeConfigFiles.orEmpty(),
                ),
                configFiles = list.firstOrNull { it.composeConfigFiles.isNotBlank() }?.composeConfigFiles.orEmpty(),
                services = list.groupBy { it.composeService.ifBlank { it.name.substringBefore('_') } }
                    .map { (service, serviceContainers) ->
                        StackService(
                            name = service.ifBlank { "service" },
                            total = serviceContainers.size,
                            running = serviceContainers.count { it.status == "running" },
                            unhealthy = serviceContainers.count { it.health == "unhealthy" },
                            containerId = serviceContainers.firstOrNull { it.status == "running" }?.id ?: serviceContainers.firstOrNull()?.id.orEmpty(),
                            containers = serviceContainers.map {
                                StackContainer(
                                    id = it.id,
                                    name = it.name,
                                    status = it.status,
                                    ports = it.ports,
                                )
                            },
                        )
                    }
                    .sortedBy { it.name },
            )
        }
    }
    // Stacks known to the app-side registry with no containers in `ps -a` — downed via
    // `compose down`. The VM already diffs against the live list; the extra filter here only
    // covers the window between a stack action and the next refresh landing.
    val downedStacks = viewModel.downedStacks.filter { d -> stacks.none { it.runtime == d.runtime && it.name == d.project } }
    if (stacks.isEmpty() && downedStacks.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.no_compose_stacks_found), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        return
    }
    // The row whose Edit-in-Builder read is in flight ("host:runtime:name"): its button spins
    // and every Edit button waits, so a double tap cannot race two reads into the Builder.
    var openingStackKey by remember { mutableStateOf<String?>(null) }
    // One action-panel stream (or one deploy) at a time, everywhere on this surface: every
    // streaming button — mutating and read-only alike — disables while either runs, because a
    // second stream would cancel the first (the ViewModel refuses the same tap as a backstop).
    val streamsBlocked = viewModel.actionStreamRunning || viewModel.composeDeployRunning || viewModel.stackProfilesResolving
    // Resolve the ABSOLUTE path of the exact compose file the stack's labels reported and load it
    // into the visual builder. Shared by live and downed stacks — the file outlives the containers.
    // [expectedServerId] is the card's host captured at the tap: the read runs on it, and if the
    // selection moved on while it was in flight nothing is seeded and the Builder does not open.
    suspend fun openStackInBuilder(project: String, workingDir: String, configFiles: String, runtime: String, expectedServerId: Int?) {
        val openingKey = "$expectedServerId:$runtime:$project"
        if (openingStackKey != null) return
        openingStackKey = openingKey
        try {
            val firstConfig = configFiles.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            val composePath = when {
                firstConfig.startsWith("/") -> firstConfig
                firstConfig.isNotEmpty() -> "${workingDir.trimEnd('/')}/$firstConfig"
                else -> "${workingDir.trimEnd('/')}/docker-compose.yml"
            }
            val yaml = viewModel.readComposeFile(composePath, expectedServerId)
            if (viewModel.selectedServer?.id != expectedServerId) {
                editBuilderError = hostChangedMessage
                return
            }
            if (yaml != null && yaml.isNotBlank()) {
                val seeded = viewModel.beginComposeDraft(parseDockerComposeYaml(
                    yaml, project,
                    workingDir = workingDir,
                    fileName = composePath.substringAfterLast('/'),
                    composeFilePath = composePath,
                    composeConfigFiles = configFiles,
                    runtime = runtime,
                ), expectedServerId = expectedServerId)
                if (seeded) {
                    editBuilderError = null
                    viewModel.activeInfraTab = INFRA_TAB_BUILDER
                } else {
                    editBuilderError = hostChangedMessage
                }
            } else {
                editBuilderError = viewModel.composeFileReadError ?: "Could not read compose file: $composePath"
            }
        } finally {
            if (openingStackKey == openingKey) openingStackKey = null
        }
    }
    // Which stacks have their service list open, per host (see AppViewModel.expandedStacks). Held
    // above the rows for the same reason as the container list: per-item `remember` dies when the
    // row scrolls out of the LazyColumn viewport, so an expanded stack collapsed itself as soon as
    // the user scrolled past it.
    val host = viewModel.selectedServer?.id
    val imageUpdateReport = host?.let { viewModel.imageUpdateReports[it] }
    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The last image check found updates: say so here too, and lead to Images.
        if (imageUpdateReport != null) {
            item {
                ImageUpdatesBanner(imageUpdateReport) { viewModel.activeInfraTab = 2 }
            }
        }
        editBuilderError?.let { msg ->
            item {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(OmniTheme.status.error.copy(alpha = 0.12f))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = OmniTheme.status.error, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    androidx.compose.foundation.text.selection.SelectionContainer(
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick = { copyToClipboard(msg) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.copy_error), modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        val stackKeys = LazyKeys.uniqueKeys(stacks.map { "${it.runtime}:${it.name}" })
        stacks.forEachIndexed { stackIndex, stack ->
            val canCompose = stack.name != "standalone" && stack.workingDir.isNotBlank()
            val expandedKey = "${stack.runtime}:${stack.name}"
            val servicesExpanded = viewModel.expandedStacks.isPicked(host, expandedKey)
            item(key = stackKeys[stackIndex]) {
            OmniCard(modifier = Modifier.fillMaxWidth().testTag("infra.stack.${stack.runtime}.${stack.name}"), ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    StackCardHeader(
                        name = stack.name,
                        runtime = stack.runtime,
                        iconTint = OmniTheme.status.info,
                        folder = if (canCompose) stack.workingDir else stringResource(R.string.no_compose_metadata_for_stack_actions),
                        state = "${stack.running}/${stack.total}",
                        stateColor = if (stack.running == stack.total) OmniTheme.status.ok else OmniTheme.status.error,
                        stateLabel = stringResource(R.string.running),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.End, modifier = Modifier.fillMaxWidth()) {
                        if (canCompose) {
                            OmniActionButton(label = stringResource(R.string.edit_in_builder), containerColor = OmniTheme.status.accent, modifier = Modifier.fillMaxWidth(), enabled = openingStackKey == null && !streamsBlocked, loading = openingStackKey == "$host:${stack.runtime}:${stack.name}", onClick = {
                                scope.launch { openStackInBuilder(stack.name, stack.workingDir, stack.configFiles, stack.runtime, expectedServerId = host) }
                            })
                        }
                        // Compose lifecycle actions need a working dir + config files to run.
                        // Only show them when the stack actually exposes that metadata, so a
                        // standalone group (or a runtime that hides the labels) never presents
                        // buttons that can only fail with a "no compose metadata" message.
                        if (canCompose) {
                        StackActionRow(
                            stack = stack,
                            actions = STACK_READ_ONLY_ACTIONS,
                            // Read-only taps wait too: a second stream would cancel the running
                            // one (an Update killed by a stray Logs tap), so every streaming
                            // button disables while a stream or a deploy runs.
                            enabled = !streamsBlocked,
                            onAction = { action ->
                                viewModel.dockerStackAction(
                                    stack.name, stack.workingDir, stack.configFiles, action,
                                    runtime = stack.runtime,
                                    profiles = viewModel.cachedStackProfiles(host, stack.runtime, stack.name, stack.workingDir, stack.configFiles) ?: emptyList(),
                                    expectedServerId = host,
                                )
                            },
                        )
                        StackActionRow(
                            stack = stack,
                            actions = STACK_MUTATING_ACTIONS,
                            enabled = !streamsBlocked,
                            onAction = { action ->
                                // One rule for the whole row, held in StackActions.kt: anything that
                                // changes the host warns first. DOWN is the single exemption because
                                // its dialog also carries the remove-orphans choice.
                                if (action == STACK_ACTION_WITH_ITS_OWN_DIALOG) {
                                    viewModel.beginStackDown(stack.name, stack.workingDir, stack.configFiles, stack.runtime, host)
                                } else {
                                    val run = {
                                        viewModel.dockerStackAction(
                                            stack.name, stack.workingDir, stack.configFiles, action,
                                            runtime = stack.runtime,
                                            profiles = viewModel.cachedStackProfiles(host, stack.runtime, stack.name, stack.workingDir, stack.configFiles) ?: emptyList(),
                                            expectedServerId = host,
                                        )
                                    }
                                    val warning = stackActionConfirm(action, stack.name, stack.workingDir)
                                    if (warning == null) run()
                                    else confirm.ask(
                                        confirm.str(warning.titleRes, stack.name),
                                        confirm.str(
                                            warning.messageRes,
                                            if (warning.messageUsesWorkingDir) stack.workingDir else stack.name,
                                        ),
                                        confirmLabel = confirm.str(warning.confirmRes),
                                    ) { run() }
                                }
                            },
                        )
                        }
                    }
                    StackHealthSummary(stack, onPortsClick = {
                        viewModel.beginStackPorts(
                            stack.name, host,
                            stack.portDetails.map { AppViewModel.PendingStackPortRow(it.service, it.container, it.ports) },
                        )
                    })
                    if (stack.services.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(role = Role.Button) { viewModel.expandedStacks.toggle(host, expandedKey) }
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (servicesExpanded) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = if (servicesExpanded) stringResource(R.string.collapse_containers) else stringResource(R.string.expand_containers),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    stringResource(R.string.service_s_containers, stack.services.size, stack.running, stack.total),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                if (servicesExpanded) stringResource(R.string.hide) else stringResource(R.string.show),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        // Each service/container is an indented nested card so it visibly belongs
                        // to this stack rather than reading as one flat list. Past the same
                        // threshold the Compose builder virtualizes at, a plain Column would
                        // compose every service row inside this one lazy item (a 400-service
                        // stack froze the tab) — those services are emitted as items of THIS
                        // list below the card instead (see after the card): a nested
                        // same-direction lazy list traps every drag that starts on it.
                        if (servicesExpanded && stack.services.size <= LARGE_STACK_SERVICE_THRESHOLD) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                stack.services.forEach { service ->
                                    StackServiceCard(viewModel, stack, service, canCompose, host, confirm, containerConfirm) {
                                        viewModel.beginStackScale(
                                            stack.name, stack.workingDir, stack.configFiles, service.name,
                                            stack.runtime, host, service.running,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
            // Large expanded service lists ride this outer list (see the card above), indented
            // to belong to the stack card they follow.
            if (servicesExpanded && stack.services.size > LARGE_STACK_SERVICE_THRESHOLD) {
                uniqueItems(stack.services, key = { "${stack.runtime}:${stack.name}:${it.name}" }) { service ->
                    Box(Modifier.fillMaxWidth().padding(start = 12.dp)) {
                        StackServiceCard(viewModel, stack, service, canCompose, host, confirm, containerConfirm) {
                            viewModel.beginStackScale(
                                stack.name, stack.workingDir, stack.configFiles, service.name,
                                stack.runtime, host, service.running,
                            )
                        }
                    }
                }
            }
        }
        // ── Downed stacks: known to the registry, zero containers on the host ──
        uniqueItems(downedStacks, key = { "down-${it.runtime}-${it.project}" }) { stack ->
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    StackCardHeader(
                        name = stack.project,
                        runtime = stack.runtime,
                        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                        folder = stack.workingDir,
                        state = stringResource(R.string.down),
                        stateColor = OmniTheme.status.error,
                        stateLabel = stringResource(R.string.str_0_containers),
                    )
                    Text(stringResource(R.string.taken_down_its_containers_and_networks),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OmniActionButton(label = stringResource(R.string.up_d), containerColor = OmniTheme.status.ok, modifier = Modifier.fillMaxWidth(), enabled = !streamsBlocked, onClick = {
                            confirm.ask(
                                confirm.str(R.string.bring_up, stack.project),
                                confirm.str(R.string.run_compose_up_d_from_containers, stack.workingDir),
                                confirmLabel = confirm.str(R.string.up_d),
                            ) { viewModel.bringUpDownedStack(stack) }
                        })
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            OmniActionButton(label = stringResource(R.string.edit_in_builder), containerColor = OmniTheme.status.accent, modifier = Modifier.weight(1f), enabled = openingStackKey == null && !streamsBlocked, loading = openingStackKey == "$host:${stack.runtime}:${stack.project}", onClick = {
                                scope.launch { openStackInBuilder(stack.project, stack.workingDir, stack.configFiles, stack.runtime, expectedServerId = host) }
                            })
                            OmniActionButton(label = stringResource(R.string.forget), containerColor = OmniTheme.status.error, modifier = Modifier.weight(1f), onClick = {
                                confirm.ask(
                                    confirm.str(R.string.forget_2, stack.project),
                                    confirm.str(R.string.remove_this_stack_from_omniterm_s),
                                    confirmLabel = confirm.str(R.string.forget),
                                ) { viewModel.forgetDownedStack(stack) }
                            })
                        }
                    }
                }
            }
        }
    }

    // Stack action output streams into the global ActionStreamDialog (mounted in AppCoreScaffold).
    // The dialog targets are the ViewModel's, captured with their host at open: the checkbox
    // state is keyed by that host+stack (remember(hostId)), and confirming runs against the
    // captured host — the verb's guard refuses if the selection moved on meanwhile.
    viewModel.pendingStackDown?.let { pending ->
        var pendingDownRemoveOrphans by remember(pending.serverId, pending.project) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { viewModel.cancelStackDown() },
            title = { Text(stringResource(R.string.run_compose_down)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.this_will_stop_and_remove_the, pending.project),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.toggleable(
                            value = pendingDownRemoveOrphans,
                            role = Role.Checkbox,
                            onValueChange = { pendingDownRemoveOrphans = it },
                        ),
                    ) {
                        Checkbox(
                            checked = pendingDownRemoveOrphans,
                            onCheckedChange = null,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                        Spacer(Modifier.width(4.dp))
                        Column {
                            Text(stringResource(R.string.remove_orphans), fontFamily = OmniFonts.mono, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.also_removes_containers_for_services_no),
                                fontSize = 11.sp,
                                color = OmniTheme.status.warn,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !streamsBlocked,
                    onClick = { viewModel.confirmStackDown(pendingDownRemoveOrphans) },
                ) { Text(stringResource(R.string.down), color = OmniTheme.status.error) }
            },
            dismissButton = { TextButton(onClick = { viewModel.cancelStackDown() }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    viewModel.pendingStackScale?.let { target ->
        var replicas by remember(target) { mutableStateOf(target.running.coerceAtLeast(1).toString()) }
        // Scaling to 0 is a legitimate way to stop a service, so the floor is 0. An empty field used
        // to silently re-send the current count, making Scale look like it did nothing.
        val replicasError = countError(replicas, min = 0, max = 999)
        AlertDialog(
            onDismissRequest = { viewModel.cancelStackScale() },
            title = { Text(stringResource(R.string.scale_2, target.service)) },
            text = {
                OutlinedTextField(
                    value = replicas,
                    onValueChange = { replicas = it.filter(Char::isDigit).take(3) },
                    label = { Text(stringResource(R.string.replicas)) },
                    singleLine = true,
                    colors = omniTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                    isError = replicasError != null,
                    supportingText = replicasError?.let { { Text(it.resolve()) } },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = replicasError == null && !streamsBlocked,
                    onClick = {
                        val count = replicas.trim().toIntOrNull() ?: return@TextButton
                        viewModel.confirmStackScale(count)
                    }
                ) { Text(stringResource(R.string.scale)) }
            },
            dismissButton = { TextButton(onClick = { viewModel.cancelStackScale() }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    viewModel.pendingStackPorts?.let { ports ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelStackPorts() },
            title = { Text(stringResource(R.string.ports, ports.project)) },
            text = {
                if (ports.rows.isEmpty()) {
                    Text(stringResource(R.string.no_published_ports_were_reported_for), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ports.rows.forEach { detail ->
                            Column {
                                Text("${detail.service} · ${detail.container}", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Text(detail.ports, fontFamily = OmniFonts.mono, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.cancelStackPorts() }) { Text(stringResource(R.string.close)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StackActionRow(
    stack: StackSummary,
    actions: List<Pair<String, Int>>,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        actions.forEach { (action, labelRes) ->
            OmniActionButton(
                label = stringResource(labelRes),
                enabled = enabled,
                onClick = { onAction(action) },
                containerColor = when (action) {
                    "down", "removeOrphans" -> OmniTheme.status.error
                    "up" -> OmniTheme.status.ok
                    "pull", "restart", "update" -> OmniTheme.status.warn
                    else -> OmniTheme.status.info
                },
                small = true,
            )
        }
    }
}

@Composable
private fun StackHealthSummary(stack: StackSummary, onPortsClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MetricBar("${stack.unhealthy}", stringResource(R.string.metric_unhealthy), modifier = Modifier.weight(1f), color = if (stack.unhealthy > 0) OmniTheme.status.error else OmniTheme.status.ok)
        MetricBar("${stack.restartCount}", stringResource(R.string.metric_restarts), modifier = Modifier.weight(1f), color = if (stack.restartCount > 0) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant)
        MetricBar(
            "${stack.exposedPorts}", stringResource(R.string.metric_ports),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button) { onPortsClick() },
            color = OmniTheme.status.info,
        )
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stack.oldestCreatedAt.take(10).ifBlank { "—" },
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = OmniFonts.mono,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                maxLines = 1,
            )
            Text(stringResource(R.string.created), color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.1.sp)
        }
    }
}

/** Long container names and confirmation text scroll; actions remain outside the viewport. */
@Composable
internal fun ContainerActionConfirmHost(controller: ConfirmController) {
    val request = controller.pending ?: return
    val scroll = rememberScrollState()
    AlertDialog(
        modifier = Modifier.testTag("infra.container.confirm"),
        onDismissRequest = { controller.dismiss() },
        text = {
            Column(Modifier.heightIn(max = 200.dp).verticalScrollWithIndicators(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(request.title, style = MaterialTheme.typography.headlineSmall)
                Text(request.message)
            }
        },
        confirmButton = {
            TextButton(onClick = { controller.confirm() }) {
                Text(request.confirmLabel, color = OmniTheme.status.error)
            }
        },
        dismissButton = { TextButton(onClick = { controller.dismiss() }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Above this many services an expanded stack renders its rows in a lazy list (see StacksView). */
private const val LARGE_STACK_SERVICE_THRESHOLD = 40

/**
 * One expanded service's nested card: its containers' and the service's actions. Every mutating
 * action carries [expectedServerId] — the host this list was loaded for, captured when the row
 * composed — so a host switch between tap and confirmation refuses instead of landing the action
 * on the newly selected host. Every streaming button (mutating and logs/follow alike) is
 * disabled while an action-panel job or a deploy runs (a second stream would cancel the
 * first); shells stay tappable — they open a terminal, they do not stream to the panel.
 */
@Composable
private fun StackServiceCard(
    viewModel: AppViewModel,
    stack: StackSummary,
    service: StackService,
    canCompose: Boolean,
    expectedServerId: Int?,
    confirm: ConfirmController,
    containerConfirm: ConfirmController,
    onScale: () -> Unit,
) {
    OmniCard(modifier = Modifier.fillMaxWidth()) {
        StackServiceRow(
            service = service,
            canCompose = canCompose,
            runtime = stack.runtime,
            actionsEnabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning && !viewModel.stackProfilesResolving,
            streamingEnabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning && !viewModel.stackProfilesResolving,
            onContainerAction = { container, action ->
                val verb = action.replaceFirstChar { it.uppercase() }
                containerConfirm.ask(
                    "$verb ${container.name}?",
                    if (action == "remove") containerConfirm.str(R.string.stop_and_remove_only_this_container)
                    else containerConfirm.str(R.string.only_this_container_other_containers_in, verb),
                    confirmLabel = verb,
                ) { viewModel.dockerAction(container.id, action, stack.runtime, expectedServerId = expectedServerId) }
            },
            onContainerLogs = { container -> viewModel.dockerContainerLogs(container.id, container.name, stack.runtime, expectedServerId = expectedServerId) },
            onContainerFollow = { container -> viewModel.dockerContainerFollowLogs(container.id, container.name, stack.runtime, expectedServerId = expectedServerId) },
            onContainerShell = { container -> viewModel.openDockerExecShell(container.id, stack.runtime, expectedServerId = expectedServerId) },
            onLogs = { follow ->
                viewModel.dockerStackServiceAction(
                    stack.name,
                    stack.workingDir,
                    stack.configFiles,
                    service.name,
                    if (follow) "followLogs" else "serviceLogs",
                    runtime = stack.runtime,
                    profiles = viewModel.cachedStackProfiles(expectedServerId, stack.runtime, stack.name, stack.workingDir, stack.configFiles) ?: emptyList(),
                    expectedServerId = expectedServerId,
                )
            },
            onRestart = {
                confirm.ask(
                    confirm.str(R.string.restart_2, service.name),
                    confirm.str(R.string.restart_all_current_containers_for_this, service.total, stack.name),
                    confirmLabel = confirm.str(R.string.restart),
                ) { viewModel.dockerStackServiceAction(stack.name, stack.workingDir, stack.configFiles, service.name, "serviceRestart", runtime = stack.runtime, expectedServerId = expectedServerId) }
            },
            onStop = {
                confirm.ask(
                    confirm.str(R.string.stop_2, service.name),
                    confirm.str(R.string.stop_all_current_containers_for_this, service.total, stack.name),
                    confirmLabel = confirm.str(R.string.stop),
                ) { viewModel.dockerStackServiceAction(stack.name, stack.workingDir, stack.configFiles, service.name, "serviceStop", runtime = stack.runtime, expectedServerId = expectedServerId) }
            },
            onShell = { viewModel.openDockerExecShell(service.containerId, stack.runtime, expectedServerId = expectedServerId) },
            onScale = onScale,
            onRemove = {
                confirm.ask(
                    confirm.str(R.string.remove_2, service.name),
                    confirm.str(R.string.stop_and_remove_all_current_containers, service.total, stack.name),
                    confirmLabel = confirm.str(R.string.remove),
                ) { viewModel.dockerStackServiceAction(stack.name, stack.workingDir, stack.configFiles, service.name, "serviceRemove", runtime = stack.runtime, expectedServerId = expectedServerId) }
            },
        )
    }
}

@Composable
private fun StackServiceRow(
    service: StackService,
    canCompose: Boolean,
    runtime: String,
    actionsEnabled: Boolean = true,
    // False while an action-panel stream or a deploy runs: Logs/Follow stream to the same
    // panel, so they wait with the mutating buttons instead of cancelling the running job.
    streamingEnabled: Boolean = true,
    onContainerAction: (StackContainer, String) -> Unit,
    onContainerLogs: (StackContainer) -> Unit,
    onContainerShell: (StackContainer) -> Unit,
    onContainerFollow: (StackContainer) -> Unit,
    onLogs: (Boolean) -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
    onShell: () -> Unit,
    onScale: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(online = service.running > 0 && service.unhealthy == 0, size = 7.dp, contentDescription = "")
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(service.name, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Text(stringResource(R.string.running_3, service.running, service.total), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
            }
        }
        service.containers.forEach { c ->
            Column(Modifier.fillMaxWidth().padding(start = 15.dp)) {
                Text("${c.name} · ${c.status}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, fontFamily = OmniFonts.mono)
                Text(stringResource(R.string.ports_2, c.ports), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, fontFamily = OmniFonts.mono)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((action, label) in listOf("start" to "Start", "stop" to "Stop", "restart" to "Restart", "pause" to "Pause", "unpause" to "Unpause", "remove" to "Remove")) {
                        OmniActionButton(label, onClick = { onContainerAction(c, action) }, small = true, enabled = actionsEnabled,
                            modifier = Modifier.testTag("infra.container.$runtime.${c.id}.$action"),
                            containerColor = if (action in listOf("stop", "remove")) OmniTheme.status.error else OmniTheme.status.warn)
                    }
                    OmniActionButton(stringResource(R.string.logs), onClick = { onContainerLogs(c) }, containerColor = OmniTheme.status.info, small = true, enabled = streamingEnabled)
                    OmniActionButton(stringResource(R.string.follow), onClick = { onContainerFollow(c) }, containerColor = OmniTheme.status.info, small = true, enabled = streamingEnabled)
                    OmniActionButton(stringResource(R.string.shell), onClick = { onContainerShell(c) }, containerColor = OmniTheme.status.accent, small = true)
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (canCompose) {
                OmniActionButton(stringResource(R.string.service_logs), onClick = { onLogs(false) }, containerColor = OmniTheme.status.info, small = true, enabled = streamingEnabled)
                OmniActionButton(stringResource(R.string.follow_service), onClick = { onLogs(true) }, containerColor = OmniTheme.status.info, small = true, enabled = streamingEnabled)
                OmniActionButton(stringResource(R.string.scale), onClick = onScale, containerColor = OmniTheme.status.ok, small = true, enabled = actionsEnabled)
            }
            OmniActionButton(stringResource(R.string.restart_all), onClick = onRestart, containerColor = OmniTheme.status.warn, small = true, enabled = actionsEnabled)
            OmniActionButton(stringResource(R.string.shell_2), onClick = onShell, containerColor = OmniTheme.status.accent, small = true)
            OmniActionButton(stringResource(R.string.stop_all), onClick = onStop, containerColor = OmniTheme.status.error, small = true, enabled = actionsEnabled)
            OmniActionButton(stringResource(R.string.remove_all), onClick = onRemove, containerColor = OmniTheme.status.error, small = true, enabled = actionsEnabled)
        }
    }
}

private data class StackSummary(
    val name: String,
    val runtime: String,
    val total: Int,
    val running: Int,
    val unhealthy: Int,
    val restarting: Int,
    val restartCount: Int,
    val exposedPorts: Int,
    val portDetails: List<ContainerPortDetail>,
    val oldestCreatedAt: String,
    val workingDir: String,
    val configFiles: String,
    val services: List<StackService>,
)

private data class StackService(
    val name: String,
    val total: Int,
    val running: Int,
    val unhealthy: Int,
    val containerId: String,
    val containers: List<StackContainer>,
)

private data class StackContainer(val id: String, val name: String, val status: String, val ports: String)
private data class ContainerPortDetail(val container: String, val service: String, val ports: String)
/**
 * The top of the images and volumes lists: multi-select, remove the picked ones, prune the unused
 * ones. Both removals ask first.
 */
@Composable
private fun PruneListHeader(
    confirm: ConfirmController,
    selecting: Boolean,
    onToggleSelecting: () -> Unit,
    @StringRes removeTitle: Int,
    @StringRes removeMessage: Int,
    pickedCount: Int,
    onRemovePicked: () -> Unit,
    @StringRes pruneTitle: Int,
    @StringRes pruneMessage: Int,
    onPrune: () -> Unit,
    // False while an action-panel job runs: prune/remove would cancel its stream.
    mutatingEnabled: Boolean = true,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onToggleSelecting) {
            Text(if (selecting) stringResource(R.string.cancel_selection) else stringResource(R.string.multi_select_2))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (selecting && pickedCount > 0) {
                Button(
                    enabled = mutatingEnabled,
                    onClick = {
                        confirm.ask(confirm.str(removeTitle), confirm.str(removeMessage, pickedCount), confirmLabel = confirm.str(R.string.remove)) {
                            onRemovePicked()
                        }
                    },
                    colors = statusButtonColors(OmniTheme.status.error)
                ) { Text(stringResource(R.string.delete_selected)) }
            }
            Button(
                enabled = mutatingEnabled,
                onClick = {
                    confirm.ask(confirm.str(pruneTitle), confirm.str(pruneMessage), confirmLabel = confirm.str(R.string.prune)) { onPrune() }
                },
                colors = statusButtonColors(OmniTheme.status.warn),
            ) { Text(stringResource(R.string.prune_unused)) }
        }
    }
}

@Composable
private fun ImageList(viewModel: AppViewModel, images: List<SimDockerImage>) {
    val confirm = rememberVmConfirm(viewModel, "infra.images")
    ConfirmHost(confirm)

    // The picks belong to the host shown: see AppViewModel.imageSelection.
    val server = viewModel.selectedServer
    val selection = viewModel.imageSelection
    // A row is one tag of an image (`docker images` lists an image once per tag), and removing a
    // row removes that tag only: picks and row keys go by row.
    fun rowKey(img: SimDockerImage) = "${img.runtime}:${img.id}:${img.repository}:${img.tag}"
    val isSelectionMode = selection.isSelecting(server?.id)
    val picked = images.filter { selection.isPicked(server?.id, rowKey(it)) }

    // A removal Docker or Podman refused because containers use the image: name them and ask again
    // before forcing it.
    val refused = viewModel.imagesInUse?.takeIf { it.server.id == server?.id }
    SafeLaunchedEffect(refused) {
        if (refused != null) {
            viewModel.imagesInUse = null
            val message = buildString {
                append(confirm.str(
                    R.string.image_in_use_message,
                    refused.images.joinToString(", ", transform = RemoteCommands::dockerImageRemoveTarget),
                    refused.containers.joinToString(", "),
                ))
                if (refused.images.any { it.runtime != "podman" }) append(" ").append(confirm.str(R.string.image_in_use_docker))
                if (refused.images.any { it.runtime == "podman" }) append(" ").append(confirm.str(R.string.image_in_use_podman))
            }
            confirm.ask(confirm.str(R.string.image_in_use), message, confirmLabel = confirm.str(R.string.remove_anyway)) {
                viewModel.removeDockerImages(refused.images, refused.server, force = true, endPicking = false)
            }
        }
    }

    val updates = server?.id?.let { viewModel.imageUpdateReports[it] }
    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ImageUpdatesHeader(
                updates,
                checking = server?.id in viewModel.imageUpdatesChecking,
                onCheck = viewModel::checkImageUpdates,
            )
        }
        item {
            PruneListHeader(
                confirm = confirm,
                selecting = isSelectionMode,
                onToggleSelecting = { selection.toggleSelecting(server?.id) },
                removeTitle = R.string.remove_images,
                removeMessage = R.string.permanently_remove_images,
                pickedCount = picked.size,
                onRemovePicked = { viewModel.removeDockerImages(picked, server) },
                pruneTitle = R.string.prune_unused_images,
                pruneMessage = R.string.remove_all_images_not_currently_used,
                onPrune = { viewModel.dockerPruneImages(expectedServerId = server?.id) },
                mutatingEnabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning,
            )
        }
        if (images.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.no_images_found_on_this_host), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        uniqueItems(images, key = ::rowKey) { img ->
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (isSelectionMode) {
                        Checkbox(checked = img in picked, onCheckedChange = { selection.toggle(server?.id, rowKey(img)) })
                    }
                    Column(modifier = Modifier.weight(1f).padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${img.repository}:${img.tag}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(stringResource(R.string.id, img.id), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono)
                            updates?.images?.firstOrNull { ImageUpdates.matches(it, img.runtime, img.repository, img.tag) }?.let { ImageUpdateLine(it, Modifier.testTag("images.update.${img.runtime}.${img.repository}:${img.tag}")) }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(img.size, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = OmniTheme.status.info)
                            Text(if (img.inUse) stringResource(R.string.in_use) else stringResource(R.string.unused), fontSize = 10.sp, color = if (img.inUse) OmniTheme.status.ok else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(img.created, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(6.dp))
                            RuntimeTag(img.runtime)
                        }
                        OmniActionButton(
                            label = stringResource(R.string.remove),
                            enabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning,
                            onClick = {
                                val target = RemoteCommands.dockerImageRemoveTarget(img)
                                val message = if (target == img.id) confirm.str(R.string.remove_untagged_image, img.id)
                                else confirm.str(R.string.remove_image_tag, target)
                                confirm.ask(confirm.str(R.string.remove_image), message, confirmLabel = confirm.str(R.string.remove)) {
                                    viewModel.removeDockerImages(listOf(img), server, endPicking = false)
                                }
                            },
                            modifier = Modifier.testTag("images.remove.${img.runtime}.${img.repository}:${img.tag}"),
                            containerColor = OmniTheme.status.error,
                            small = true
                        )
                    }
                }
            }
        }
    }
}
}

/**
 * Containers → Images: when the host's images were last checked against their registries, how
 * many have an update, and the button that checks again now. A tap always checks afresh;
 * the button is busy while a check runs and enabled otherwise.
 */
@Composable
internal fun ImageUpdatesBanner(report: ImageUpdates.Report, onClick: () -> Unit) {
    val imageUpdates = ImageUpdates.count(report).toInt()
    if (imageUpdates > 0) {
        Text(
            pluralStringResource(R.plurals.image_updates_banner, imageUpdates, imageUpdates),
            fontSize = 13.sp,
            color = OmniTheme.status.warn,
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(OmniTheme.status.warn.copy(alpha = 0.12f))
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(12.dp)
                .testTag("stacks.imageUpdates"),
        )
    }
}

@Composable
internal fun ImageUpdatesHeader(report: ImageUpdates.Report?, checking: Boolean, onCheck: () -> Unit) {
    val imageUpdates = report?.let(ImageUpdates::count)?.toInt() ?: 0
    OmniCard(modifier = Modifier.fillMaxWidth().testTag("images.updates")) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val line = when {
                    checking -> stringResource(R.string.image_updates_checking)
                    report == null -> stringResource(R.string.image_updates_not_checked_yet)
                    report.problem != null -> stringResource(R.string.image_not_checked, report.problem)
                    else -> pluralStringResource(R.plurals.image_updates_found, imageUpdates, imageUpdates)
                }
                Text(line, fontSize = 13.sp, color = if (imageUpdates > 0) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurface)
                if (report != null && !checking) {
                    Text(
                        ageText(R.string.image_updates_checked_ago, R.string.image_updates_checked_just_now, report.checkedAt),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OmniActionButton(
                label = stringResource(R.string.image_updates_check),
                onClick = onCheck,
                enabled = !checking,
                small = true,
                modifier = Modifier.testTag("images.updates.check"),
            )
        }
    }
}

/** What the last check found for one image: an update, up to date, or why it was not checked. */
@Composable
private fun ImageUpdateLine(status: ImageUpdates.Status, modifier: Modifier = Modifier) {
    val (text, color) = when (status.state) {
        ImageUpdates.State.UPDATE -> stringResource(R.string.image_update_available) to OmniTheme.status.warn
        ImageUpdates.State.CURRENT -> stringResource(R.string.image_up_to_date) to OmniTheme.status.ok
        ImageUpdates.State.NOT_CHECKED -> stringResource(R.string.image_not_checked, status.reason) to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(text, fontSize = 11.sp, color = color, fontWeight = if (status.state == ImageUpdates.State.UPDATE) FontWeight.Bold else null, modifier = modifier)
}

@Composable
private fun VolumeList(viewModel: AppViewModel, volumes: List<SimDockerVolume>) {
    val confirm = rememberVmConfirm(viewModel, "infra.volumes")
    ConfirmHost(confirm)

    // The picks belong to the host shown: see AppViewModel.volumeSelection.
    val server = viewModel.selectedServer
    val selection = viewModel.volumeSelection
    viewModel.volumesInUse?.takeIf { it.server.id == server?.id }?.let { blocked ->
        AlertDialog(
            onDismissRequest = viewModel::clearVolumesInUse,
            title = { Text(stringResource(R.string.volume_in_use)) },
            text = {
                Column(modifier = Modifier.heightIn(max = 420.dp).verticalScrollWithIndicators(rememberScrollState())) {
                    val users = blocked.users
                    if (users == null) {
                        Text(stringResource(R.string.volume_users_unknown))
                    } else {
                        users.forEach { (volume, containers) ->
                            Text(stringResource(R.string.volume_used_by, volume, containers.joinToString(", ")))
                        }
                        Text(stringResource(R.string.volume_in_use_hint))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::clearVolumesInUse, modifier = Modifier.testTag("volumes.in_use.close")) { Text(stringResource(R.string.close)) }
            },
        )
    }
    fun volumeKey(vol: SimDockerVolume) = "${vol.runtime}:${vol.name}"
    val isSelectionMode = selection.isSelecting(server?.id)
    val picked = volumes.filter { selection.isPicked(server?.id, volumeKey(it)) }

    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            PruneListHeader(
                confirm = confirm,
                selecting = isSelectionMode,
                onToggleSelecting = { selection.toggleSelecting(server?.id) },
                removeTitle = R.string.remove_volumes,
                removeMessage = R.string.permanently_remove_volumes,
                pickedCount = picked.size,
                onRemovePicked = { viewModel.removeDockerVolumes(picked, server) },
                pruneTitle = R.string.prune_unused_volumes,
                pruneMessage = R.string.remove_all_volumes_not_used_by,
                onPrune = { viewModel.dockerPruneVolumes(expectedServerId = server?.id) },
                mutatingEnabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning,
            )
        }
        if (volumes.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.no_volumes_found_on_this_host), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        uniqueItems(volumes, key = { volumeKey(it) }) { vol ->
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (isSelectionMode) {
                        Checkbox(checked = vol in picked, onCheckedChange = { selection.toggle(server?.id, volumeKey(vol)) })
                    }
                    Column(modifier = Modifier.weight(1f).padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(vol.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(stringResource(R.string.driver, vol.driver), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono)
                        }
                        if (vol.size.isNotBlank()) {
                            Text(vol.size, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 8.dp))
                        }
                        StatusDot(online = vol.inUse, size = 8.dp, contentDescription = "")
                        Spacer(Modifier.width(4.dp))
                        Text(if (vol.inUse) stringResource(R.string.in_use) else stringResource(R.string.unused), fontSize = 10.sp, color = if (vol.inUse) OmniTheme.status.ok else OmniTheme.status.error, fontWeight = FontWeight.Bold)
                    }
                    if (vol.mountpoint.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(vol.mountpoint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RuntimeTag(vol.runtime)
                        OmniActionButton(
                            label = stringResource(R.string.remove),
                            enabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning,
                            onClick = {
                                if (vol.inUse) viewModel.removeDockerVolumes(listOf(vol), server, knownInUse = true)
                                else confirm.ask(confirm.str(R.string.remove_volume), confirm.str(R.string.permanently_remove_volume, vol.name), confirmLabel = confirm.str(R.string.remove)) {
                                    viewModel.removeDockerVolumes(listOf(vol), server)
                                }
                            },
                            containerColor = OmniTheme.status.error,
                            small = true
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun NetworkList(viewModel: AppViewModel, networks: List<SimDockerNetwork>) {
    val confirm = rememberVmConfirm(viewModel, "infra.networks")
    ConfirmHost(confirm)
    // The host this list belongs to, for the expected-host guard on prune/remove below.
    val server = viewModel.selectedServer

    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(
                    enabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning,
                    onClick = {
                        confirm.ask(
                            confirm.str(R.string.prune_unused_networks),
                            confirm.str(R.string.remove_all_networks_not_used_by),
                            confirmLabel = confirm.str(R.string.prune),
                        ) { viewModel.dockerPruneNetworks(expectedServerId = server?.id) }
                    },
                    colors = statusButtonColors(OmniTheme.status.warn),
                ) { Text(stringResource(R.string.prune_unused)) }
            }
        }
        if (networks.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.no_networks_found_on_this_host), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        uniqueItems(networks, key = { "${it.runtime}:${it.id}" }) { net ->
            val isBuiltin = net.name in setOf("bridge", "host", "none")
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(net.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(stringResource(R.string.driver_2, net.driver), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono)
                        }
                        OmniBadge(label = net.driver, color = when (net.driver) {
                            "bridge" -> OmniTheme.status.info
                            "host" -> OmniTheme.status.accent
                            "overlay" -> OmniTheme.status.ok
                            "macvlan", "ipvlan" -> OmniTheme.status.warn
                            else -> OmniTheme.status.info
                        })
                    }
                    if (net.subnet.isNotBlank() || net.gateway.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (net.subnet.isNotBlank()) Text(stringResource(R.string.subnet, net.subnet), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono)
                            if (net.gateway.isNotBlank()) Text(stringResource(R.string.gw, net.gateway), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.mono)
                        }
                    }
                    if (net.containerCount > 0) {
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(R.string.container, net.containerCount, if (net.containerCount != 1) "s" else ""), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(net.id.take(12), fontSize = 10.sp, color = MaterialTheme.colorScheme.outline, fontFamily = OmniFonts.mono)
                            Spacer(Modifier.width(6.dp))
                            RuntimeTag(net.runtime)
                        }
                        if (!isBuiltin) {
                            OmniActionButton(
                                label = stringResource(R.string.remove),
                                enabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning,
                                onClick = {
                                    confirm.ask(confirm.str(R.string.remove_network), confirm.str(R.string.permanently_remove_network, net.name), confirmLabel = confirm.str(R.string.remove)) {
                                        viewModel.dockerNetworkAction(net.id, "remove", net.runtime, expectedServerId = server?.id)
                                    }
                                },
                                containerColor = OmniTheme.status.error,
                                small = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

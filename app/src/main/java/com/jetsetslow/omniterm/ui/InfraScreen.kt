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
import androidx.compose.foundation.lazy.rememberLazyListState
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
        if (!typing) {
            val sections = listOf(
                INFRA_SECTION_ANSIBLE to OmniSection(stringResource(R.string.infra_section_ansible), "infra.section.ansible"),
                INFRA_SECTION_CONTAINERS to OmniSection(stringResource(R.string.infra_section_containers), "infra.section.containers"),
                INFRA_SECTION_KUBERNETES to OmniSection(stringResource(R.string.kubernetes), "infra.section.kubernetes"),
                INFRA_SECTION_TERRAFORM to OmniSection(stringResource(R.string.infra_section_terraform), "infra.section.terraform"),
            )
            OmniSectionChips(
                sections.map { it.second },
                selected = sections.indexOfFirst { it.first == viewModel.infraSection },
                onSelect = { viewModel.infraSection = sections[it].first },
                modifier = Modifier.padding(horizontal = 12.dp),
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
@Composable
internal fun RuntimeTag(runtime: String) {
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
    // Live stacks and the ones known to the app-side registry with no containers in `ps -a` —
    // downed via `compose down`, or taken away — in one list, ordered by name.
    val stacks = remember(containers, viewModel.downedStacks) { stackSummaries(containers, viewModel.downedStacks) }
    if (stacks.isEmpty()) {
        EmptyState(stringResource(R.string.no_compose_stacks_found), icon = Icons.Filled.Layers)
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
    fun runStackAction(stack: StackSummary, action: String) {
        stack.down?.let { downed ->
            confirm.ask(
                confirm.str(R.string.bring_up, stack.name),
                confirm.str(R.string.run_compose_up_d_from_containers, stack.workingDir),
                confirmLabel = confirm.str(R.string.stack_action_up),
            ) { viewModel.bringUpDownedStack(downed) }
            return
        }
        // DOWN is the single exemption from the shared warning (StackActions.kt), because its
        // dialog also carries the remove-orphans choice.
        if (action == STACK_ACTION_WITH_ITS_OWN_DIALOG) {
            viewModel.beginStackDown(stack.name, stack.workingDir, stack.configFiles, stack.runtime, host)
            return
        }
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
            confirm.str(warning.messageRes, if (warning.messageUsesWorkingDir) stack.workingDir else stack.name),
            confirmLabel = confirm.str(warning.confirmRes),
        ) { run() }
    }
    // An open stack's services: problems first as they were when it was opened, so a row does not
    // move under the finger while a container flaps between states; and what they are narrowed to.
    val heldOrder = remember(host) { mutableMapOf<String, List<String>>() }
    val filters = remember(host) { mutableStateMapOf<String, String>() }
    fun shownServices(stack: StackSummary): List<StackService> {
        val names = heldOrder[stack.key]?.takeIf { it.size == stack.services.size && it.toSet() == stack.services.mapTo(mutableSetOf()) { s -> s.name } }
            ?: problemsFirst(stack.services).map { it.name }.also { heldOrder[stack.key] = it }
        val place = names.withIndex().associate { it.value to it.index }
        val query = filters[stack.key].orEmpty().takeIf { stack.services.size > SERVICE_FILTER_THRESHOLD }.orEmpty()
        return stack.services.filter { it.matches(query) }.sortedBy { place[it.name] }
    }
    @Composable
    fun ServiceRows(stack: StackSummary, service: StackService) = StackServiceRows(
        service, stack.runtime, stack.canCompose, actionsEnabled = !streamsBlocked,
        callbacks = serviceCallbacks(viewModel, stack, service, host, confirm, containerConfirm),
    )
    val listState = rememberLazyListState()
    val stackItems = mutableMapOf<String, Int>()
    OverflowLazyColumn(modifier = Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var emitted = 0
        // The last image check found updates: say so here too, and lead to Images.
        if (imageUpdateReport != null) {
            emitted++
            item {
                ImageUpdatesBanner(imageUpdateReport) { viewModel.activeInfraTab = 2 }
            }
        }
        if (editBuilderError != null) emitted++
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
        emitted++
        item(key = "stacks-summary") {
            StacksSummaryLine(stacks) { target ->
                scope.launch { stackItems[target.key]?.let { listState.animateScrollToItem(it) } }
            }
        }
        if (streamsBlocked) {
            emitted++
            item(key = "stacks-busy") { StacksBusyNotice() }
        }
        val stackKeys = LazyKeys.uniqueKeys(stacks.map { (if (it.down != null) "down-" else "") + it.key })
        stacks.forEachIndexed { stackIndex, stack ->
            val servicesExpanded = stack.services.isNotEmpty() && viewModel.expandedStacks.isPicked(host, stack.key)
            if (!servicesExpanded) heldOrder.remove(stack.key)
            // Past the threshold the Compose builder virtualizes at, one lazy item composing every
            // service froze the tab (a 400-service stack), so those are items of THIS list below
            // the card: a nested same-direction lazy list traps every drag that starts on it.
            val large = stack.services.size > LARGE_STACK_SERVICE_THRESHOLD
            stackItems[stack.key] = emitted++
            item(key = stackKeys[stackIndex]) {
                StackCard(
                    stack = stack,
                    servicesExpanded = servicesExpanded,
                    actionsEnabled = !streamsBlocked,
                    editEnabled = openingStackKey == null && !streamsBlocked,
                    editLoading = openingStackKey == "$host:${stack.runtime}:${stack.name}",
                    callbacks = StackCardCallbacks(
                        onAction = { runStackAction(stack, it) },
                        onEdit = {
                            scope.launch { openStackInBuilder(stack.name, stack.workingDir, stack.configFiles, stack.runtime, expectedServerId = host) }
                        },
                        onForget = {
                            confirm.ask(
                                confirm.str(R.string.forget_2, stack.name),
                                confirm.str(R.string.remove_this_stack_from_omniterm_s),
                                confirmLabel = confirm.str(R.string.forget),
                            ) { stack.down?.let(viewModel::forgetDownedStack) }
                        },
                        onPorts = { viewModel.beginStackPorts(stack.name, host, stack.portRows) },
                        onToggleServices = { viewModel.expandedStacks.toggle(host, stack.key) },
                    ),
                ) {
                    if (servicesExpanded) {
                        if (stack.services.size > SERVICE_FILTER_THRESHOLD) {
                            OmniFilterField(
                                filters[stack.key].orEmpty(), { filters[stack.key] = it }, stringResource(R.string.filter_services),
                                Modifier.fillMaxWidth().testTag("infra.stack.${stack.runtime}.${stack.name}.filter"),
                            )
                        }
                        val shown = shownServices(stack)
                        if (shown.isEmpty()) {
                            Text(
                                stringResource(R.string.filter_services_none, filters[stack.key].orEmpty().trim()),
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (!large) {
                            Column {
                                shown.forEachIndexed { index, service ->
                                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    key(service.name) { ServiceRows(stack, service) }
                                }
                            }
                        }
                    }
                }
            }
            if (servicesExpanded && large) {
                val shown = shownServices(stack)
                emitted += shown.size
                uniqueItems(shown, key = { "${stack.key}:${it.name}" }) { service ->
                    OmniCard(Modifier.fillMaxWidth().padding(start = 12.dp), contentPadding = 8.dp) { ServiceRows(stack, service) }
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

/** How many stacks there are, and how many need a look: a tap goes from one of those to the next. */
@Composable
private fun StacksSummaryLine(stacks: List<StackSummary>, onShow: (StackSummary) -> Unit) {
    val count = stacks.count { !it.isStandalone }
    val problems = stacks.filter { it.needsAttention }
    var next by remember(problems.map { it.key }) { mutableIntStateOf(0) }
    FlowRow(
        Modifier.fillMaxWidth().testTag("infra.stacks.summary"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (count == 0) stringResource(R.string.stacks_none) else pluralStringResource(R.plurals.stacks_count, count, count),
            fontSize = 14.sp, fontWeight = FontWeight.Medium,
        )
        if (problems.isNotEmpty()) {
            FactChip(pluralStringResource(R.plurals.stacks_need_attention, problems.size, problems.size), Modifier.testTag("infra.stacks.attention")) {
                onShow(problems[next % problems.size])
                next++
            }
        }
    }
}

/** Why every action on this screen is greyed out. */
@Composable
private fun StacksBusyNotice() {
    Row(
        Modifier.fillMaxWidth().testTag("infra.stacks.busy"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.stacks_action_running), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

/** A filter field joins an open stack's services when it has more than this many. */
private const val SERVICE_FILTER_THRESHOLD = 8

/**
 * What one service's actions run. Every mutating one asks first and carries [expectedServerId] —
 * the host this list was loaded for, captured when the row composed — so a host switch between tap
 * and confirmation refuses instead of landing the action on the newly selected host. Shells stay
 * tappable while a stream runs: they open a terminal, they do not stream to the panel.
 */
private fun serviceCallbacks(
    viewModel: AppViewModel,
    stack: StackSummary,
    service: StackService,
    expectedServerId: Int?,
    confirm: ConfirmController,
    containerConfirm: ConfirmController,
): StackServiceCallbacks {
    fun run(action: String) = viewModel.dockerStackServiceAction(
        stack.name, stack.workingDir, stack.configFiles, service.name, action, runtime = stack.runtime, expectedServerId = expectedServerId,
    )
    fun askForAll(titleRes: Int, messageRes: Int, labelRes: Int, action: String) = confirm.ask(
        confirm.str(titleRes, service.name),
        confirm.str(messageRes, service.containers.size, stack.name),
        confirmLabel = confirm.str(labelRes),
    ) { run(action) }
    return StackServiceCallbacks(
        onContainerAction = { container, action ->
            val verb = containerConfirm.str(action.labelRes)
            containerConfirm.ask(
                containerConfirm.str(R.string.container_action_title, verb, container.name),
                if (action == ContainerAction.REMOVE) containerConfirm.str(R.string.stop_and_remove_only_this_container)
                else containerConfirm.str(R.string.only_this_container_other_containers_in, verb),
                confirmLabel = verb,
            ) { viewModel.dockerAction(container.id, action.verb, stack.runtime, expectedServerId = expectedServerId) }
        },
        onContainerLogs = { viewModel.dockerContainerLogs(it.id, it.name, stack.runtime, expectedServerId = expectedServerId) },
        onContainerFollow = { viewModel.dockerContainerFollowLogs(it.id, it.name, stack.runtime, expectedServerId = expectedServerId) },
        onShell = { viewModel.openDockerExecShell(it.id, stack.runtime, expectedServerId = expectedServerId) },
        onLogs = { follow ->
            viewModel.dockerStackServiceAction(
                stack.name, stack.workingDir, stack.configFiles, service.name,
                if (follow) "followLogs" else "serviceLogs",
                runtime = stack.runtime,
                profiles = viewModel.cachedStackProfiles(expectedServerId, stack.runtime, stack.name, stack.workingDir, stack.configFiles) ?: emptyList(),
                expectedServerId = expectedServerId,
            )
        },
        onScale = {
            viewModel.beginStackScale(stack.name, stack.workingDir, stack.configFiles, service.name, stack.runtime, expectedServerId, service.running)
        },
        onRestartAll = { askForAll(R.string.restart_2, R.string.restart_all_current_containers_for_this, R.string.restart, "serviceRestart") },
        onStopAll = { askForAll(R.string.stop_2, R.string.stop_all_current_containers_for_this, R.string.stop, "serviceStop") },
        onRemoveAll = { askForAll(R.string.remove_2, R.string.stop_and_remove_all_current_containers, R.string.remove, "serviceRemove") },
    )
}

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
                                confirm.ask(confirm.str(R.string.remove_volume), confirm.str(R.string.permanently_remove_volume, vol.name), confirmLabel = confirm.str(R.string.remove)) {
                                    viewModel.dockerVolumeAction(vol.name, "remove", vol.runtime, expectedServerId = server?.id)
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

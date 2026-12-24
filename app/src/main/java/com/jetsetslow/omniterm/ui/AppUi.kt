package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.UsageShare
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import android.content.res.Resources
import com.jetsetslow.omniterm.ui.theme.OmniColors
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniMotion
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.appcompat.app.AppCompatActivity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import com.jetsetslow.omniterm.billing.LicenseController
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.billing.LicenseState

import com.jetsetslow.omniterm.billing.createLicenseController
import com.jetsetslow.omniterm.data.BiometricCryptoGate
import com.jetsetslow.omniterm.data.DeviceCredentialGate
import com.jetsetslow.omniterm.data.HostDependentCounts
import com.jetsetslow.omniterm.data.HostTags
import com.jetsetslow.omniterm.data.OpenAlerts
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.JumpHostLinks
import com.jetsetslow.omniterm.data.jumpHostFields
import com.jetsetslow.omniterm.data.missingCredentialMessage
import com.jetsetslow.omniterm.data.SshConfigFile
import com.jetsetslow.omniterm.data.SshConfigParser
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.ui.theme.OmniBlackPane

fun Context.getActivity(): AppCompatActivity? = when (this) {
    is AppCompatActivity -> this
    is ContextWrapper -> baseContext.getActivity()
    else -> null
}

/** A host's saved identity, or a stable ID-based automatic choice, in the current theme's tone. */
@Composable
fun getServerColor(server: ServerEntity): Color = getServerColor(server, MaterialTheme.colorScheme.surface)

fun getServerColor(server: ServerEntity, background: Color): Color =
    OmniColors.serverAccent(server.serverColor, server.id, background)

/**
 * The colour assigned to host [serverId] among [servers], for a card that holds only the host's id
 * (a broadcast result, a terminal session). Colouring by name ignored the colour the user picked.
 */
@Composable
fun hostAccent(servers: List<ServerEntity>, serverId: Int): Color =
    hostAccent(servers, serverId, MaterialTheme.colorScheme.surface)

fun hostAccent(servers: List<ServerEntity>, serverId: Int, background: Color): Color =
    servers.firstOrNull { it.id == serverId }?.let { getServerColor(it, background) }
        ?: OmniColors.hostColor(serverId, background)

/**
 * Hides the soft keyboard and clears focus. Every action that starts output calls it, so the
 * keyboard does not cover the output it started, and focus does not bring it back once a dialog
 * over the field closes.
 */
@Composable
fun rememberDismissKeyboard(): () -> Unit {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    return remember(keyboard, focus) {
        {
            focus.clearFocus(force = true)
            keyboard?.hide()
        }
    }
}

/**
 * Reusable host picker (mirrors the Monitor screen's selector) so SFTP, Containers, etc. all
 * let the user choose which server they're acting on. [onServerChange] fires after the selection
 * changes so callers can reload their data.
 */
/** The host bar's name line (every [ServerSelectorBar]). */
const val HOST_BAR_NAME_TAG = "hostbar.name"

/** A host name wraps this far on the host bar and the Fleet card; one longer still must not fill the screen. */
internal const val HOST_NAME_MAX_LINES = 3

/** The host bar's user@host line under the name. */
const val HOST_BAR_DETAIL_TAG = "hostbar.detail"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServerSelectorBar(
    viewModel: AppViewModel,
    overrideServer: ServerEntity? = null,
    onlineOnly: Boolean = false,
    // With [onlineOnly], an offline host this returns true for is offered too, marked offline.
    alsoOffer: (ServerEntity) -> Boolean = { false },
    onServerChange: () -> Unit = {},
    allowSplitSelection: Boolean = false,
    onOpenSplit: (List<Int>) -> Unit = {},
    leadingContent: (@Composable RowScope.() -> Unit)? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
    // Rendered on its own row under the host info so action chips never squeeze out the
    // name/user@host/latency text (used by the terminal's SPLIT/OPEN/BG/DISC actions).
    secondRowContent: (@Composable RowScope.() -> Unit)? = null,
    // Replaces the "user@host · latency" line, for a terminal session that is no saved host.
    subtitle: String? = null,
    // The connection whose tunnel the badge names (a terminal's own, on Term); null: any of the host's.
    routeUse: String? = null,
    // Extra facts for the detail line under the name, after user@host (Monitor's "Updated" time).
    detailContent: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val selectableServers = if (onlineOnly) servers.filter { viewModel.isPickableHost(it) || alsoOffer(it) } else servers
    val srv = overrideServer
        ?: selectableServers.find { it.id == viewModel.selectedServerId }
        ?: selectableServers.firstOrNull()
    if (srv == null) {
        Text(
            if (onlineOnly) stringResource(R.string.no_online_hosts_available_right_now) else stringResource(R.string.no_server_selected_add_or_pick),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val splitSelection = remember { mutableStateListOf<Int>() }
    SafeLaunchedEffect(selectableServers.map { it.id }) {
        splitSelection.removeAll { selectedId -> selectableServers.none { it.id == selectedId } }
    }
    val accent = getServerColor(srv)
    // A host being re-checked shows "…", as on the Hosts list, rather than a moment of "offline".
    // Not checked by itself: says so rather than "offline", which no check of its own found.
    val pausedUnchecked = !srv.autoRefresh && srv.status != "online" && !viewModel.probedServerIds.containsKey(srv.id)
    val latency = when {
        srv.status == "online" -> "${srv.lastLatency}ms"
        viewModel.isPickableHost(srv) -> "…"
        pausedUnchecked -> stringResource(R.string.auto_refresh_off).lowercase()
        else -> viewModel.offlineLabel(srv.id).lowercase()
    }
    // Anchor width, so the dropdown spans the full bar instead of wrapping its widest row.
    val density = LocalDensity.current
    var anchorWidth by remember { mutableStateOf(0.dp) }
    fun toggleSplitServer(serverId: Int) {
        if (serverId in splitSelection) {
            splitSelection.remove(serverId)
        } else if (splitSelection.size < 2) {
            splitSelection.add(serverId)
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .onGloballyPositioned { anchorWidth = with(density) { it.size.width.toDp() } },
    ) {
        Column {
            // Outlined, chevroned control so it clearly reads as a host picker. The name has the
            // first line to itself, so it is always readable (owner, 2026-12-14: on a tunnel host
            // it was cut to a few letters, worst on Monitor); the tunnel, auto refresh and
            // user@host sit on the lines under it, wrapping at large text sizes rather than
            // cutting the name or the host line.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                    .clickable {
                        if (allowSplitSelection && splitSelection.isEmpty()) {
                            listOfNotNull(viewModel.multiSshSession1, viewModel.multiSshSession2)
                                .map { it.serverId }
                                .distinct()
                                .take(2)
                                .forEach(splitSelection::add)
                            if (splitSelection.isEmpty()) splitSelection.add(srv.id)
                        }
                        expanded = true
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leadingContent != null) {
                    leadingContent()
                }
                HostStatusMark(
                    identity = accent,
                    state = when {
                        viewModel.isPickableHost(srv) -> DotState.Online
                        pausedUnchecked -> DotState.Unknown
                        else -> DotState.Offline
                    },
                )
                // Wrapped, the name and the address took up to half of a very low screen; the picker this opens has them whole.
                val low = screenIsLow(400f)
                val connection: @Composable RowScope.() -> Unit = {
                    // Monitor, Term, Files and Containers: how this host's connection goes, if through a tunnel.
                    TunnelRouteBadge(srv.id, use = routeUse)
                    // Whether OmniTerm checks this host by itself; a terminal that is no saved host has no such choice.
                    if (srv.id > 0 && subtitle == null) AutoRefreshMark(srv.autoRefresh, Modifier.testTag("hostbar.autoRefresh"))
                    Text(
                        subtitle ?: "${HostDisplay.userAtHost(srv, profiles)} · $latency",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (low) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                        modifier = (if (low) Modifier.weight(1f, fill = false) else Modifier).testTag(HOST_BAR_DETAIL_TAG),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        srv.name,
                        fontWeight = FontWeight.Bold,
                        fontFamily = OmniFonts.mono,
                        fontSize = 16.sp,
                        maxLines = if (low) 1 else HOST_NAME_MAX_LINES,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(HOST_BAR_NAME_TAG),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                        maxLines = if (low) 1 else Int.MAX_VALUE,
                    ) {
                        // One item on a very low screen: cut to the line, and what follows is shown only where it still fits.
                        if (low) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { connection() } else connection()
                        if (detailContent != null) detailContent()
                    }
                }
                if (trailingContent != null) {
                    trailingContent()
                } else {
                    Text(stringResource(R.string.host), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent, letterSpacing = 1.sp)
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.switch_host), tint = accent)
                }
            }
            if (secondRowContent != null) {
                // Action chips span the full bar width (each weights itself) — no dead space.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    secondRowContent()
                }
            }
        }
        OverflowDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = if (anchorWidth > 0.dp) Modifier.width(anchorWidth) else Modifier,
        ) {
            selectableServers.forEach { s ->
                val checkedForSplit = s.id in splitSelection
                // The bar's own state: merely unchecked (auto refresh off, never probed) is unknown, not offline.
                val pausedUnchecked = !s.autoRefresh && s.status != "online" && !viewModel.probedServerIds.containsKey(s.id)
                DropdownMenuItem(
                    text = { Text("${HostDisplay.name(s)} — ${HostDisplay.userAtHost(s, profiles)}", fontFamily = OmniFonts.mono) },
                    leadingIcon = { HostStatusMark(identity = getServerColor(s), state = when {
                        s.status == "online" -> DotState.Online
                        pausedUnchecked -> DotState.Unknown
                        else -> DotState.Offline
                    }) },
                    trailingIcon = if (!allowSplitSelection && !viewModel.isPickableHost(s)) {
                        { Text(stringResource(if (pausedUnchecked) R.string.auto_refresh_off else R.string.host_picker_offline), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    } else if (allowSplitSelection) {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (checkedForSplit) {
                                    Text(
                                        "P${splitSelection.indexOf(s.id) + 1}",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                Checkbox(
                                    checked = checkedForSplit,
                                    enabled = checkedForSplit || splitSelection.size < 2,
                                    onCheckedChange = { toggleSplitServer(s.id) },
                                    modifier = Modifier.semantics {
                                        contentDescription = if (checkedForSplit) {
                                            "Remove ${s.name} from pane ${splitSelection.indexOf(s.id) + 1}"
                                        } else {
                                            "Add ${s.name} to split panes"
                                        }
                                    },
                                )
                            }
                        }
                    } else null,
                    onClick = {
                        if (allowSplitSelection) {
                            toggleSplitServer(s.id)
                        } else {
                            expanded = false
                            if (s.id != viewModel.selectedServerId) {
                                viewModel.selectedServerId = s.id
                                onServerChange()
                            }
                        }
                    },
                )
            }
            if (allowSplitSelection) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = {
                        Text(
                            if (splitSelection.size == 2) stringResource(R.string.load_selected_hosts_into_panes) else stringResource(R.string.select_two_hosts_for_the_panes),
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    leadingIcon = { Icon(Icons.Filled.VerticalSplit, contentDescription = null) },
                    trailingIcon = { Text("${splitSelection.size}/2", fontFamily = OmniFonts.mono) },
                    enabled = splitSelection.size == 2,
                    onClick = {
                        val selected = splitSelection.toList()
                        expanded = false
                        onOpenSplit(selected)
                    },
                )
            }
        }
    }
}

/**
 * Global live-output panel for any button-triggered remote action (service/container/process/script).
 * Mounted once at the scaffold level so it overlays whichever tab launched the action.
 */
@Composable
fun ActionStreamDialog(viewModel: AppViewModel) {
    // Read from the screen, not from inside the dialog, so it reaches the field that has focus.
    val dismissKeyboard = rememberDismissKeyboard()
    if (!viewModel.actionStreamRunning && viewModel.actionStreamOutput.isBlank()) return
    // Output has started: the keyboard must not cover it, whichever screen started the action.
    SafeLaunchedEffect(Unit) { dismissKeyboard() }
    val copyToClipboard = rememberClipboardCopy()
    AlertDialog(
        onDismissRequest = {
            // While still streaming, ignore back/outside-tap so ongoing output isn't lost.
            if (!viewModel.actionStreamRunning) viewModel.closeActionStream()
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (viewModel.actionStreamRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(viewModel.actionStreamTitle.ifBlank { "Output" }, fontFamily = OmniFonts.mono, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (viewModel.actionStreamOutput.isNotBlank()) {
                    IconButton(onClick = { copyToClipboard(viewModel.actionStreamOutput) }, modifier = Modifier.testTag("stream.copy")) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.copy), modifier = Modifier.size(16.dp))
                    }
                }
            }
        },
        text = {
            StreamOutputBox(
                viewModel.actionStreamOutput,
                modifier = Modifier.height(300.dp),
                placeholder = if (viewModel.actionStreamRunning) stringResource(R.string.running_2) else null,
                look = StreamOutputLook.Terminal,
            )
        },
        confirmButton = {
            TextButton(onClick = { viewModel.closeActionStream() }) {
                // Closing stops a command that is still running, so the button says so.
                Text(stringResource(if (viewModel.actionStreamRunning) R.string.cancel else R.string.close))
            }
        },
    )
}

/**
 * Explains a host's current health score: which metrics deducted points (with the tier and
 * threshold each crossed) per the configured scoring rules. Shared by the Servers/Monitor rings.
 */
@Composable
fun HealthBreakdownDialog(viewModel: AppViewModel, server: ServerEntity, onDismiss: () -> Unit) {
    val breakdown = viewModel.healthBreakdown(server)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.health_score, server.name)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (breakdown.score < 0) stringResource(R.string.health_unavailable) else stringResource(R.string.score_100, breakdown.score), fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                HorizontalDivider()
                when {
                    breakdown.score < 0 -> Text(stringResource(R.string.waiting_for_verified_cpu_memory_and))
                    breakdown.offline ->
                        Text(stringResource(R.string.host_is_offline_or_unreachable_score), color = OmniTheme.status.error, fontSize = 14.sp)
                    breakdown.healthy ->
                        Text(stringResource(R.string.all_metrics_within_healthy_thresholds_no), color = OmniTheme.status.ok, fontSize = 14.sp)
                    else -> {
                        Text(stringResource(R.string.starting_from_100_the_following_deductions), fontSize = 14.sp)
                        breakdown.factors.forEach { f ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(f.label, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                Text("-${f.penalty}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = OmniTheme.status.error)
                            }
                        }
                    }
                }
                HorizontalDivider()
                Text(stringResource(R.string.thresholds_and_weights_are_editable_in), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** A queued destructive-action confirmation. */
data class ConfirmRequest(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val destructive: Boolean,
    val onConfirm: () -> Unit,
    val onCancel: () -> Unit = {},
    /** A checkbox under the message, unticked by default; [onConfirmOption] receives its state. */
    val optionLabel: String? = null,
    val onConfirmOption: (Boolean) -> Unit = {},
)

/** Holds the pending confirmation for a screen; `ask` queues one, `ConfirmHost` renders it. */
class ConfirmController {
    var pending by mutableStateOf<ConfirmRequest?>(null)
        private set

    /** The checkbox of a request made with [askWithOption]. */
    var optionChecked by mutableStateOf(false)

    /**
     * The screen's current resources, refreshed by [rememberConfirm] on every composition so a
     * locale or configuration change is followed. `ask` is called from click handlers, where
     * `stringResource` is not available, so its text is resolved through [str].
     */
    internal var resources: Resources? = null

    /** A string resource for an `ask` call; formatted like [Resources.getString]. */
    fun str(@StringRes id: Int, vararg args: Any): String =
        checkNotNull(resources) { "ConfirmController.str needs a controller from rememberConfirm()" }
            .getString(id, *args)

    /** A plural string resource for an `ask` call; formatted like [Resources.getQuantityString]. */
    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        checkNotNull(resources) { "ConfirmController.plural needs a controller from rememberConfirm()" }
            .getQuantityString(id, count, *args)

    fun ask(
        title: String,
        message: String,
        confirmLabel: String = "Confirm",
        destructive: Boolean = true,
        onCancel: () -> Unit = {},
        onConfirm: () -> Unit,
    ) {
        pending = ConfirmRequest(title, message, confirmLabel, destructive, onConfirm, onCancel)
    }

    /** Like [ask], with an unticked checkbox labelled [optionLabel] whose state goes to [onConfirm]. */
    fun askWithOption(
        title: String,
        message: String,
        optionLabel: String,
        confirmLabel: String = "Confirm",
        destructive: Boolean = true,
        onConfirm: (Boolean) -> Unit,
    ) {
        optionChecked = false
        pending = ConfirmRequest(
            title, message, confirmLabel, destructive,
            onConfirm = {}, optionLabel = optionLabel, onConfirmOption = onConfirm,
        )
    }

    fun dismiss() {
        val request = pending ?: return
        pending = null
        request.onCancel()
    }

    fun confirm() {
        val request = pending ?: return
        pending = null
        if (request.optionLabel != null) request.onConfirmOption(optionChecked) else request.onConfirm()
    }
}

@Composable
fun rememberConfirm(): ConfirmController {
    val resources = LocalResources.current
    return remember { ConfirmController() }.also { it.resources = resources }
}

/**
 * The ViewModel-held confirm controller for [tag] (see AppViewModel.confirmController):
 * rotation rebuilds the screen around its queued request instead of losing the confirm.
 * Resources refresh on every composition, as [rememberConfirm] does.
 */
@Composable
fun rememberVmConfirm(viewModel: AppViewModel, tag: String): ConfirmController {
    val resources = LocalResources.current
    return viewModel.confirmController(tag).also { it.resources = resources }
}

/** Renders the queued confirmation dialog (if any). Place once per screen. */
@Composable
fun ConfirmHost(controller: ConfirmController) {
    val req = controller.pending ?: return
    AlertDialog(
        onDismissRequest = { controller.dismiss() },
        title = { Text(req.title) },
        text = {
            val option = req.optionLabel
            // A long message (a host's dependent rows, say) scrolls under a cap instead of
            // pushing the buttons off a small screen.
            Column(Modifier.heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())) {
                Text(req.message)
                if (option != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .toggleable(
                                value = controller.optionChecked,
                                role = Role.Checkbox,
                                onValueChange = { controller.optionChecked = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = controller.optionChecked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                        Spacer(Modifier.width(8.dp))
                        Text(option)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                controller.confirm()
            }, modifier = Modifier.testTag("confirm.ok")) {
                Text(req.confirmLabel, color = if (req.destructive) OmniTheme.status.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = { controller.dismiss() }, modifier = Modifier.testTag("confirm.cancel")) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Warns, before saving, that [hosts] behind an edited jump host can no longer reach it through
 * their VPN tunnel: Cancel keeps the saved rows, Save anyway saves the edit.
 */
@Composable
private fun JumpCutOffDialog(hosts: List<ServerEntity>, tagPrefix: String, onDismiss: () -> Unit, onSaveAnyway: () -> Unit) {
    val (namesId, namesArgs) = listedHostNames(hosts.map { it.name })
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("$tagPrefix.jumpCutOff.dialog"),
        title = { Text(stringResource(R.string.jump_host_change_cut_off_title)) },
        text = {
            Text(stringResource(R.string.jump_host_change_cut_off_message, stringResource(namesId, *namesArgs.toTypedArray())))
        },
        confirmButton = {
            Button(onClick = onSaveAnyway, modifier = Modifier.testTag("$tagPrefix.jumpCutOff.save")) {
                Text(stringResource(R.string.save_anyway))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("$tagPrefix.jumpCutOff.cancel")) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** Asks before discarding unsaved edits to [subject] ("this schedule", say), then runs [onDiscard]. */
fun ConfirmController.askDiscardUnsavedEdits(subject: String, onDiscard: () -> Unit) {
    ask(
        str(R.string.discard_changes),
        str(R.string.you_have_unsaved_edits_to_discard, subject),
        confirmLabel = str(R.string.discard),
    ) { onDiscard() }
}

/**
 * Asks before [onConfirm] when saving keeps less history than is saved now: a shorter metrics
 * retention and a smaller alert history limit both delete stored history. One dialog covers
 * both, naming each limit that shrinks.
 */
fun ConfirmController.askHistoryLimitShrink(
    savedRetentionDays: Int,
    newRetentionDays: Int,
    savedAlertHistoryLimit: Int,
    newAlertHistoryLimit: Int,
    onConfirm: () -> Unit,
) {
    val retentionDays = newRetentionDays.takeIf { it < savedRetentionDays }
    val alertHistoryEntries = newAlertHistoryLimit.takeIf { it < savedAlertHistoryLimit }
    if (retentionDays == null && alertHistoryEntries == null) {
        onConfirm()
        return
    }
    val title = retentionDays?.let { plural(R.plurals.retention_shrink_title, it, it) }
        ?: plural(R.plurals.alert_history_shrink_title, newAlertHistoryLimit, newAlertHistoryLimit)
    val message = buildList {
        if (retentionDays != null) add(plural(R.plurals.retention_shrink_message, retentionDays, retentionDays))
        if (alertHistoryEntries != null) {
            add(plural(R.plurals.alert_history_shrink_message, alertHistoryEntries, alertHistoryEntries))
        }
    }.joinToString("\n\n")
    ask(title, message, confirmLabel = str(R.string.delete_older_history)) { onConfirm() }
}

/**
 * Host names as a dialog lists them, with the string resource for them: up to three are named,
 * then "and N more". A composable reads it with stringResource, a click handler with
 * [ConfirmController.str].
 */
internal fun listedHostNames(names: List<String>): Pair<Int, List<Any>> = when {
    names.size <= 1 -> R.string.listed_names_one to listOf(names.firstOrNull().orEmpty())
    names.size == 2 -> R.string.listed_names_two to listOf(names[0], names[1])
    names.size == 3 -> R.string.listed_names_three to listOf(names[0], names[1], names[2])
    else -> R.string.listed_names_and_more to listOf(names.take(3).joinToString(", "), names.size - 3)
}

/**
 * The host delete dialog's text: [lead], then what else OmniTerm deletes with the hosts. Counted
 * rows are listed only when there are some.
 */
internal fun hostDeleteMessage(confirm: ConfirmController, lead: String, counts: HostDependentCounts): String {
    fun line(count: Int, one: Int, many: Int): String? = when (count) {
        0 -> null
        1 -> confirm.str(one)
        else -> confirm.str(many, count)
    }
    val lines = listOfNotNull(
        line(counts.bookmarks, R.string.one_files_bookmark, R.string.n_files_bookmarks),
        line(counts.tunnels, R.string.one_saved_tunnel, R.string.n_saved_tunnels),
        line(counts.alertRules, R.string.one_alert_rule, R.string.n_alert_rules),
        line(counts.savedTmuxSessions, R.string.one_saved_tmux_session, R.string.n_saved_tmux_sessions),
        line(counts.composeStacks, R.string.one_recorded_compose_stack, R.string.n_recorded_compose_stacks),
        line(counts.ansiblePlaybooks, R.string.one_ansible_playbook, R.string.n_ansible_playbooks),
        line(counts.terraformConfigs, R.string.one_terraform_config, R.string.n_terraform_configs),
        line(counts.trustedHostKeys, R.string.one_trusted_host_key, R.string.n_trusted_host_keys),
        confirm.str(R.string.monitoring_and_alert_history_and_launcher_shortcuts),
    )
    val (namesId, namesArgs) = listedHostNames(counts.jumpDependentNames)
    val jumpNote = when (counts.jumpDependentNames.size) {
        0 -> null
        1 -> confirm.str(R.string.one_jump_dependent_kept_manual, *namesArgs.toTypedArray())
        else -> confirm.str(
            R.string.n_jump_dependents_kept_manual,
            counts.jumpDependentNames.size,
            confirm.str(namesId, *namesArgs.toTypedArray()),
        )
    }
    return lead + "\n\n" + confirm.str(R.string.also_deleted_from_omniterm) + "\n" +
        lines.joinToString("\n") { "• $it" } + jumpNote?.let { "\n\n$it" }.orEmpty()
}

/** Shows the system biometric prompt as the dialog opens, when biometrics unlock the app. */
@Composable
internal fun BiometricPromptOnShow(
    viewModel: AppViewModel,
    key: Any = Unit,
    @StringRes title: Int,
    @StringRes subtitle: Int,
    onAuthenticated: () -> Unit,
    onUnavailable: () -> Unit = {},
    onError: () -> Unit = {},
) {
    val context = LocalContext.current
    SafeLaunchedEffect(key) {
        if (viewModel.useBiometrics) {
            context.getActivity()?.let { activity ->
                BiometricCryptoGate.authenticate(
                    activity = activity,
                    title = activity.getString(title),
                    subtitle = activity.getString(subtitle),
                    onAuthenticated = onAuthenticated,
                    onUnavailable = onUnavailable,
                    onError = onError,
                )
            }
        }
    }
}

/**
 * One digit-only PIN entry field with an optional error, for the PIN setup, change and reset
 * dialogs. [onValueChange] receives the filtered value (digits only, at most 8).
 */
@Composable
internal fun PinEntryField(
    value: String,
    onValueChange: (String) -> Unit,
    @StringRes label: Int,
    modifier: Modifier = Modifier,
    testTagValue: String? = null,
    isError: Boolean = false,
    errorText: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.filter(Char::isDigit).take(8)) },
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        visualTransformation = PasswordVisualTransformation(),
        isError = isError,
        supportingText = if (isError && errorText != null) {
            { Text(errorText) }
        } else {
            null
        },
        singleLine = true,
        modifier = if (testTagValue != null) modifier.testTag(testTagValue) else modifier,
    )
}

/** The app PIN field of a confirmation dialog, with why the last PIN was refused beneath it. */
@Composable
internal fun AppPinField(pin: String, onPinChange: (String) -> Unit, error: String?) {
    OmniSecretField(
        value = pin,
        onValueChange = onPinChange,
        label = { Text(stringResource(R.string.pin)) },
        keyboardType = KeyboardType.NumberPassword,
        modifier = Modifier.fillMaxWidth(),
    )
    error?.let { Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
}

/**
 * The check before every privileged (sudo) action staged in `viewModel.pendingSudoAction`, then
 * runs or cancels it (see [SensitiveActionDialog]).
 */
@Composable
fun SudoAuthDialog(viewModel: AppViewModel) {
    val pending = viewModel.pendingSudoAction ?: return
    SensitiveActionDialog(
        viewModel = viewModel,
        key = pending,
        title = R.string.authenticate_for_sudo,
        question = pending.question ?: stringResource(R.string.run_this_with_sudo_on, pending.hostName),
        biometricSubtitle = R.string.confirm_to_run_the_privileged_action,
        noScreenLockText = R.string.sudo_asks_without_a_screen_lock,
        onCancel = { viewModel.cancelPendingSudoAction(pending) },
        onAuthenticated = { viewModel.confirmPendingSudoAction(pending) },
        confirmTag = "sudo.confirm.continue",
    )
}

/**
 * App Lock's own check: its biometrics when they are on, or its PIN, with the PIN's attempt limits.
 * [text] says what the check is for.
 */
@Composable
internal fun AppLockAuthDialog(
    viewModel: AppViewModel,
    key: Any,
    @StringRes title: Int,
    text: String,
    @StringRes biometricTitle: Int,
    @StringRes biometricSubtitle: Int,
    onCancel: () -> Unit,
    onAuthenticated: () -> Unit,
) {
    var pin by remember(key) { mutableStateOf("") }
    var error by remember(key) { mutableStateOf<String?>(null) }
    val scope = rememberSafeCoroutineScope("AppUi")
    val unavailableText = stringResource(R.string.device_credential_unavailable)
    val failedText = stringResource(R.string.authentication_failed)
    BiometricPromptOnShow(
        viewModel, key, biometricTitle, biometricSubtitle, onAuthenticated,
        onUnavailable = { error = unavailableText },
        onError = { error = failedText },
    )
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(title)) },
        text = {
            // Capped and scrolling like the neighbouring dialogs: a long question at font
            // scale 2 would otherwise push the PIN field and buttons off a small screen.
            Column(Modifier.heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())) {
                Text(text, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                AppPinField(pin, onPinChange = { pin = it; error = null }, error = error)
            }
        },
        confirmButton = {
            // The PBKDF2 verify runs off the main thread (see the ViewModel): while it runs the
            // confirm is disabled, so a double-tap cannot queue a second counted attempt.
            TextButton(
                onClick = {
                    scope.launch {
                        val err = viewModel.verifyPinForSensitiveAction(pin)
                        if (err == null) onAuthenticated() else error = err
                    }
                },
                enabled = !viewModel.pinVerificationBusy,
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The check before a sensitive action, asked afresh for each one ([key] identifies it): App Lock's
 * biometrics or PIN while App Lock is on; otherwise the phone's own fingerprint, face or screen
 * lock; and on a phone with no screen lock, a plain question ([question], with [noScreenLockText]).
 * [onAuthenticated] runs only after one of them, never unasked; nothing is refused outright.
 */
@Composable
internal fun SensitiveActionDialog(
    viewModel: AppViewModel,
    key: Any,
    @StringRes title: Int,
    question: String,
    @StringRes biometricSubtitle: Int,
    @StringRes noScreenLockText: Int,
    onCancel: () -> Unit,
    onAuthenticated: () -> Unit,
    confirmTag: String = "sensitive.confirm.continue",
    @StringRes biometricTitle: Int = title,
) {
    val context = LocalContext.current
    val cancel = @Composable { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } }

    if (viewModel.sudoAuthUsesAppLock) {
        AppLockAuthDialog(viewModel, key, title, question, biometricTitle, biometricSubtitle, onCancel, onAuthenticated)
        return
    }

    val deviceLock = remember(key) { DeviceCredentialGate.isAvailable(context) }
    if (deviceLock) {
        var deviceError by remember(key) { mutableStateOf<String?>(null) }
        val unavailableText = stringResource(R.string.device_credential_unavailable)
        val failedText = stringResource(R.string.authentication_failed)
        val askDevice = {
            deviceError = null
            context.getActivity()?.let { activity ->
                DeviceCredentialGate.authenticate(
                    activity,
                    activity.getString(biometricTitle),
                    question,
                    onAuthenticated = { onAuthenticated() },
                    onUnavailable = { deviceError = unavailableText },
                    onError = { message -> deviceError = message?.takeIf { it.isNotBlank() } ?: failedText },
                )
            }
        }
        SafeLaunchedEffect(key) { askDevice() }
        AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(title)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())) {
                    Text(question, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.use_your_screen_lock_to_continue), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    deviceError?.let {
                        Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { askDevice() }) { Text(stringResource(R.string.unlock)) } },
            dismissButton = cancel,
        )
    } else {
        AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(title)) },
            // The question is capped and scrolling here too, like the other branches: as a
            // dialog title it was uncapped and pushed the buttons off a small screen.
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())) {
                    Text(question, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(noScreenLockText), fontSize = 14.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = onAuthenticated, modifier = Modifier.testTag(confirmTag)) {
                    Text(stringResource(R.string.continue_label))
                }
            },
            dismissButton = cancel,
        )
    }
}

@Composable
fun MainAppScreen(viewModel: AppViewModel) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // The tab and subtabs travel with the activity's saved state: Android closing OmniTerm in the
    // background reopens it there, not on Hosts. Read before anything returns early.
    rememberSaveable(
        saver = Saver<AppViewModel, String>(save = { it.navSnapshot() }, restore = { viewModel.also { vm -> vm.restoreNav(it) } }),
    ) { viewModel.also { it.restoreNav(null) } }
    // Sub-tabs are assigned from many places; one observer gives each change its step in the Back history.
    SafeLaunchedEffect(viewModel) {
        snapshotFlow { viewModel.shownLocation() }.collect { viewModel.noteLocation() }
    }
    if (!viewModel.securitySettingsLoaded) {
        Box(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }
    var backPressDisabledTime by remember { mutableStateOf(0L) }
    var showExitDialog by remember { mutableStateOf(false) }
    val fullScreenEditorHost = remember { FullScreenEditorHost() }
    // Back twice closes OmniTerm: App Lock asks again on the next open, even inside its window.
    // MainActivity says so again when it finishes; saying it first covers a late destroy.
    fun exitApp() {
        AppLockGrace.noteUserExit(context)
        context.getActivity()?.finish()
    }

    val locked = viewModel.isAppLocked && viewModel.isAppLockEnabled
    // On the lock screen Back only leaves, as Home does: nothing behind the lock moves or closes.
    BackHandler(enabled = locked) { context.getActivity()?.moveTaskToBack(true) }
    BackHandler(
        enabled = !locked && fullScreenEditorHost.content == null &&
            viewModel.edittingSftpFile == null && viewModel.edittingShareFile == null &&
            viewModel.imagePreview == null,
    ) {
        if (!viewModel.navigateBack()) {
            val currentTime = System.currentTimeMillis()
            if (currentTime - backPressDisabledTime < 2000) {
                if (viewModel.activeSessions.any { it.isConnected }) {
                    showExitDialog = true
                } else {
                    exitApp()
                }
            } else {
                backPressDisabledTime = currentTime
                android.widget.Toast.makeText(context, resources.getString(R.string.press_back_again_to_exit), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    if (showExitDialog && !locked) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text(stringResource(R.string.exit_omniterm)) },
            text = { Text(stringResource(R.string.exiting_will_terminate_all_active_background), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.closeAllSessions()
                        showExitDialog = false
                        exitApp()
                    }
                ) {
                    Text(stringResource(R.string.terminate_exit), color = OmniTheme.status.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // Scroll positions, filters and open forms wait behind the lock, as they do behind another tab.
    val unlockedState = rememberSaveableStateHolder()
    if (locked) {
        PinLockGateway(viewModel)
    } else {
        SafeLaunchedEffect(viewModel.terminalLeaveNotice) {
            viewModel.consumeTerminalLeaveNotice()?.let { message ->
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        SafeLaunchedEffect(viewModel.hostEditNotice) {
            viewModel.consumeHostEditNotice()?.let { message ->
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        // A refusal while an action stream owns the panel: a Toast, never the stream's output.
        SafeLaunchedEffect(viewModel.actionStreamRefusalNotice) {
            viewModel.consumeActionStreamRefusalNotice()?.let { message ->
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        CompositionLocalProvider(LocalFullScreenEditorHost provides fullScreenEditorHost) {
            unlockedState.SaveableStateProvider("app") { AppCoreScaffold(viewModel) }
        }

        // Global first-connect host key approval: must overlay every screen AND every dialog
        // (Add Server's Test Connection blocks on it), so it lives here, not in ShellScreen.
        HostKeyApprovalDialog(viewModel)

        // A host's one-time code or other sign-in question, for the same reason.
        InteractiveAuthDialog(viewModel)

        // A security key's touch (signing in, or making a key), for the same reason.
        SecurityKeyDialog(viewModel)

        // First-connect tmux install prompt for persistent-session hosts.
        TmuxInstallDialog(viewModel)

        // Warn (but allow) when connecting to a host whose last probe found it offline. Hosted here
        // so it overlays both the terminal screen and the server-list connect action.
        OfflineConnectDialog(viewModel)

        // An ssh:// link another app opened, over whatever screen is showing.
        SshLinkDialog(viewModel)
        KeyInstallDialog(viewModel)
        // An AI assistant asking to run something, over whatever screen is showing.
        McpApprovalDialog(viewModel)

        // Full-screen SFTP text editor, hosted here at the top of the Activity window rather than
        // inside SftpScreen. SftpScreen lives under AppCoreScaffold's content Box, which calls
        // consumeWindowInsets() — so any editor placed there sees a zero IME inset and its bottom
        // action bar slides under the keyboard. Hosting it here (above that Scaffold, in the raw
        // Activity window with real WindowInsets.ime) is what actually keeps the Save/Discard bar
        // pinned above the soft keyboard. This replaces the old Compose Dialog, whose separate
        // window had unreliable IME insets across devices.
        viewModel.edittingSftpFile?.let { editingFile ->
            val editorConfirm = rememberConfirm()
            SftpFileEditor(
                file = editingFile,
                saving = viewModel.sftpSaving,
                error = viewModel.sftpError,
                sudo = viewModel.sftpSudo,
                onToggleSudo = { viewModel.toggleSftpSudo() },
                onSave = { buffer ->
                    viewModel.sftpSaveText(editingFile, buffer) {
                        // Only dismiss once the save is verified persisted on the remote.
                        viewModel.edittingSftpFile = null
                        viewModel.edittingSftpFilePath = ""
                        viewModel.sftpEditorDraft.clear()
                    }
                },
                onDismiss = {
                    viewModel.edittingSftpFile = null
                    viewModel.edittingSftpFilePath = ""
                    viewModel.sftpEditorDraft.clear()
                },
                confirm = editorConfirm,
                highlightLimit = viewModel.editorHighlightLimit,
                draftSlot = viewModel.sftpEditorDraft,
                linkOpenInApp = viewModel.linkOpenInApp,
            )
            ConfirmHost(editorConfirm)
        }

        // Full-screen editor for a network-share text file — same host rationale as the SFTP editor
        // above (must sit over the Scaffold so its action bar clears the keyboard). Shares can't
        // elevate, so there's no sudo toggle.
        viewModel.edittingShareFile?.let { editingFile ->
            val shareEditorConfirm = rememberConfirm()
            SftpFileEditor(
                file = editingFile,
                saving = viewModel.shareSaving,
                error = viewModel.shareError,
                sudo = false,
                onToggleSudo = {},
                onSave = { buffer ->
                    viewModel.shareSaveText(editingFile, buffer) {
                        viewModel.edittingShareFile = null
                        viewModel.shareEditorDraft.clear()
                    }
                },
                onDismiss = {
                    viewModel.edittingShareFile = null
                    viewModel.shareEditorDraft.clear()
                },
                confirm = shareEditorConfirm,
                highlightLimit = viewModel.editorHighlightLimit,
                showSudo = false,
                draftSlot = viewModel.shareEditorDraft,
                linkOpenInApp = viewModel.linkOpenInApp,
            )
            ConfirmHost(shareEditorConfirm)
        }

        // In-app image viewer for a remote file (SFTP or share) — same Activity-level hosting as
        // the editors so it overlays every screen.
        viewModel.imagePreview?.let { preview ->
            ImagePreviewOverlay(preview = preview, onClose = { viewModel.closeImagePreview() })
        }

        // Compose/YAML editors are requested from inside the Containers screen but rendered here,
        // alongside the already-hoisted SFTP/share editors, so they receive the whole Activity
        // window and the real IME insets.
        fullScreenEditorHost.content?.invoke()
    }
}

/**
 * First-connect prompt to install tmux on a host configured for persistent sessions. Nothing runs
 * until the user taps Install; the install command (distro-detected, sudo via stdin) streams its
 * output live. The user can also connect once without persistence, or cancel.
 */
@Composable
fun TmuxInstallDialog(viewModel: AppViewModel) {
    val srv = viewModel.tmuxInstallPromptServer ?: return
    val installing = viewModel.tmuxInstalling
    val output = viewModel.tmuxInstallOutput
    AlertDialog(
        onDismissRequest = { if (!installing) viewModel.dismissTmuxInstallPrompt() },
        title = { Text(stringResource(R.string.install_tmux_on, srv.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.this_host_is_set_to_use),
                    fontSize = 13.sp,
                )
                Text(
                    stringResource(R.string.install_runs_the_appropriate_package_manager),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (output != null) {
                    StreamOutputBox(output, modifier = Modifier.heightIn(max = 180.dp), placeholder = stringResource(R.string.stream_starting))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.installTmuxAndConnect() }, enabled = !installing) {
                Text(if (installing) stringResource(R.string.installing) else stringResource(R.string.install_tmux))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { viewModel.connectWithoutPersistence() }, enabled = !installing) {
                    Text(stringResource(R.string.connect_non_resumable))
                }
                TextButton(onClick = { viewModel.dismissTmuxInstallPrompt() }, enabled = !installing) {
                    Text(stringResource(R.string.cancel))
                }
            }
        },
    )
}

/**
 * A ping or traceroute of a host from this device, opened from its card or its ⋮ menu whatever its
 * status. Output streams into a scrolling box that follows it; the address is masked like
 * everywhere else when sensitive info is hidden.
 */
@Composable
fun HostCheckDialog(viewModel: AppViewModel) {
    val request = viewModel.hostCheck ?: return
    val srv = request.server
    val running = viewModel.hostCheckRunning
    val lines = viewModel.hostCheckLines.map { line ->
        if (HostDisplay.hideSensitiveInfo) {
            line.replace(srv.host, HostDisplay.host(srv)).replace(IPV4_ADDRESS, "•••")
        } else {
            line
        }
    }
    // Its ping or trace runs while the pop-up is open, and stops when the pop-up or the app goes.
    StopPingWhenLeft { why -> viewModel.stopHostCheck(why) }
    AlertDialog(
        onDismissRequest = { viewModel.closeHostCheck() },
        title = {
            Text(
                when (request.kind) {
                    HostCheck.Ping -> stringResource(R.string.ping_host, HostDisplay.name(srv))
                    HostCheck.Traceroute -> stringResource(R.string.traceroute_to, HostDisplay.name(srv))
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when (request.kind) {
                        HostCheck.Ping -> stringResource(R.string.pings_are_sent_from_this_device)
                        HostCheck.Traceroute -> stringResource(R.string.traces_each_network_hop_from_this)
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (request.kind == HostCheck.Ping) {
                    // The pop-up's own count, remembered; Run again uses what is typed.
                    PingCountField(viewModel.hostPingCount, { viewModel.hostPingCount = it })
                    PingProgressLine(viewModel.hostPing)
                }
                StreamOutputBox(
                    failureHighlighted(
                        lines,
                        if (request.kind == HostCheck.Ping) ::isPingFailureLine else ::isTracerouteFailureLine,
                    ),
                    modifier = Modifier.heightIn(min = 120.dp, max = 320.dp),
                    placeholder = stringResource(R.string.running_2),
                )
            }
        },
        confirmButton = {
            if (running) {
                TextButton(onClick = { viewModel.stopHostCheck() }) { Text(stringResource(R.string.stop)) }
            } else {
                val count = viewModel.hostPingCount.trim().toIntOrNull()
                TextButton(
                    onClick = { viewModel.runHostCheck(srv, request.kind, count.takeIf { request.kind == HostCheck.Ping }) },
                    enabled = request.kind != HostCheck.Ping || pingCountError(viewModel.hostPingCount) == null,
                    modifier = Modifier.testTag("hostCheck.again"),
                ) { Text(stringResource(R.string.run_again)) }
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.closeHostCheck() }) { Text(stringResource(R.string.close)) }
        },
    )
}

private val IPV4_ADDRESS = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")

@Composable
fun OfflineConnectDialog(viewModel: AppViewModel) {
    val srv = viewModel.offlineConnectPromptServer ?: return
    AlertDialog(
        onDismissRequest = { viewModel.dismissOfflineConnectPrompt() },
        title = { Text(stringResource(R.string.host_appears_offline)) },
        text = {
            OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.didn_t_answer_on_its_ssh, HostDisplay.name(srv), HostDisplay.host(srv), srv.port),
                    fontSize = 13.sp,
                )
                Text(stringResource(R.string.the_status_may_be_out_of),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.connectTerminalConfirmedOffline() }) {
                Text(stringResource(R.string.connect_anyway))
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.dismissOfflineConnectPrompt() }) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
fun PinLockGateway(viewModel: AppViewModel) {
    val context = LocalContext.current

    // Single biometric trigger reused by auto-prompt and the "Use biometrics" button.
    val triggerBiometric: () -> Unit = {
        context.getActivity()?.let { activity ->
            BiometricCryptoGate.authenticate(
                activity = activity,
                title = activity.getString(R.string.unlock_omniterm),
                subtitle = activity.getString(R.string.authenticate_to_continue),
                onAuthenticated = { viewModel.launchBiometricSuccessUnlock() },
                onUnavailable = {
                    viewModel.lockScreenError = activity.getString(R.string.device_credential_unavailable)
                },
                onError = {
                    viewModel.lockScreenError = activity.getString(R.string.authentication_failed)
                },
            )
        }
    }

    // When biometrics is the chosen method, present the system prompt automatically on entry AND on
    // every later resume. Entry alone is not enough: leaving the app while the lock screen is up
    // makes the framework cancel its prompt, but this composable is never disposed (the Activity
    // only stops), so an entry-keyed effect would not re-fire and the user came back to a bare PIN
    // screen. Re-prompting is safe against loops — BiometricCryptoGate is single-flight and a
    // user-cancelled prompt leaves the Activity resumed, so no ON_RESUME follows it.
    // An unreadable stored PIN (its Keystore key is gone) keeps App Lock on: no PIN entry can ever
    // match, so the only way forward is the phone's own screen lock, then a fresh PIN.
    var showPinReset by remember { mutableStateOf(false) }
    val triggerPinReset: () -> Unit = {
        context.getActivity()?.let { activity ->
            DeviceCredentialGate.authenticate(
                activity,
                activity.getString(R.string.reset_pin_with_screen_lock),
                activity.getString(R.string.authenticate_to_reset_pin),
                onAuthenticated = { showPinReset = true },
                onUnavailable = {
                    viewModel.lockScreenError = activity.getString(R.string.device_credential_unavailable)
                },
                onError = { message ->
                    viewModel.lockScreenError = message?.takeIf { it.isNotBlank() }
                        ?: activity.getString(R.string.authentication_failed)
                },
            )
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel.useBiometrics) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && viewModel.useBiometrics) {
                triggerBiometric()
            }
        }
        // Registering below RESUMED replays up to the current state, so this also covers first entry.
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        // Scrolls: with the phone sideways the keyboard leaves less than the title, PIN field and
        // Unlock need, and a fixed column squeezed Unlock, its last child, to no height at all.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .verticalScrollWithIndicators(rememberScrollState())
                .padding(24.dp)
        ) {
            Text(stringResource(R.string.omniterm),
                fontSize = 42.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = OmniFonts.mono,
                color = Color.White,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            Text(
                text = viewModel.lockScreenError
                    ?: if (viewModel.pinStorageUnreadable) {
                        stringResource(R.string.pin_storage_unreadable)
                    } else {
                        "Enter PIN to unlock"
                    },
                color = if (viewModel.lockScreenError != null || viewModel.pinStorageUnreadable) {
                    OmniBlackPane.status.error
                } else {
                    OmniBlackPane.muted
                },
                fontSize = 16.sp,
                // A polite live region: a wrong-PIN error or a lockout appearing here is announced
                // by TalkBack instead of only changing colour on a screen whose focus is the PIN
                // field. Assertive would interrupt whatever the user is hearing; polite queues.
                modifier = Modifier
                    .padding(bottom = 28.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )

            if (viewModel.pinStorageUnreadable) {
                if (remember { DeviceCredentialGate.isAvailable(context) }) {
                    Button(
                        onClick = triggerPinReset,
                        modifier = Modifier.fillMaxWidth(0.75f),
                    ) { Text(stringResource(R.string.reset_pin_with_screen_lock)) }
                } else {
                    Text(
                        stringResource(R.string.pin_reset_no_screen_lock),
                        color = OmniBlackPane.muted,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(0.75f),
                    )
                }
            } else {
                // System keyboard PIN entry (no custom keypad).
                OmniSecretField(
                    value = viewModel.currentPinInput,
                    onValueChange = { input ->
                        viewModel.lockScreenError = null
                        viewModel.currentPinInput = input
                    },
                    filter = { input -> input.filter { it.isDigit() }.take(8) },
                    label = { Text(stringResource(R.string.pin)) },
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                    onImeAction = { viewModel.submitPinCode() },
                    colors = omniTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(0.75f),
                )

                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = { viewModel.submitPinCode() },
                    enabled = viewModel.currentPinInput.isNotEmpty() && !viewModel.pinVerificationBusy,
                    modifier = Modifier.fillMaxWidth(0.75f),
                ) { Text(stringResource(R.string.unlock)) }

                if (viewModel.useBiometrics) {
                    Spacer(modifier = Modifier.height(12.dp))
                    BiometricUnlockButton(onClick = triggerBiometric)
                }
            }
        }
    }

    if (showPinReset) {
        var newPin by remember { mutableStateOf("") }
        var confirmPin by remember { mutableStateOf("") }
        val newPinValid = newPin.length in 4..8
        val pinMismatch = confirmPin.isNotEmpty() && confirmPin != newPin
        AlertDialog(
            onDismissRequest = { showPinReset = false },
            title = { Text(stringResource(R.string.reset_pin_with_screen_lock)) },
            text = {
                OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PinEntryField(
                        value = newPin,
                        onValueChange = { newPin = it },
                        label = R.string.pin_4_8_digits,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "lock.reset.newPin",
                        isError = newPin.isNotEmpty() && !newPinValid,
                        errorText = stringResource(R.string.pin_setup_error),
                    )
                    PinEntryField(
                        value = confirmPin,
                        onValueChange = { confirmPin = it },
                        label = R.string.pin_setup_confirm_label,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "lock.reset.confirmPin",
                        isError = pinMismatch,
                        errorText = stringResource(R.string.pin_mismatch_error),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newPinValid && confirmPin == newPin,
                    onClick = {
                        viewModel.launchReplaceUnreadablePin(newPin) { replaced ->
                            if (replaced) showPinReset = false
                        }
                    },
                ) { Text(stringResource(R.string.save_pin)) }
            },
            dismissButton = {
                TextButton(onClick = { showPinReset = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** High-contrast in-app biometric affordance; the subsequent prompt and its glyph are OS-owned. */
@Composable
fun BiometricUnlockButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, OmniTheme.status.info),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
    ) {
        Icon(
            Icons.Filled.Fingerprint,
            contentDescription = stringResource(R.string.use_fingerprint_to_unlock),
            tint = OmniTheme.status.info,
            modifier = Modifier.size(28.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(stringResource(R.string.use_biometrics), color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalMaterialApi::class, ExperimentalLayoutApi::class)
@Composable
fun AppCoreScaffold(viewModel: AppViewModel) {
    val context = LocalContext.current
    val licenseController = remember(context) { createLicenseController(context) }
    DisposableEffect(licenseController) {
        licenseController.start()
        onDispose { licenseController.close() }
    }
    // Re-query owned purchases every time the app returns to the foreground (Google's guidance):
    // catches purchases finalized while backgrounded, out-of-app/promo redemptions, refunds, and
    // revocations. Quiet — no "Checking…" UI; the Restore button stays the explicit path.
    androidx.lifecycle.compose.LifecycleResumeEffect(licenseController) {
        licenseController.onResume()
        onPauseOrDispose { }
    }
    val licenseState by licenseController.state.collectAsStateWithLifecycle()
    SafeLaunchedEffect(licenseState.enabled, licenseState.unlock) {
        viewModel.updateLicenseEntitlement(licenseState.enabled, licenseState.unlock)
    }
    // Upsell/ads gating: nothing monetization-related is shown while Billing is still resolving
    // (so a paying user never flashes the free-tier UI). The free-plan banner and ad are shown
    // from first launch — including a fresh zero-host install — so the free-tier limit is disclosed
    // up front rather than only surfacing when the user hits it.
    val showMonetizationUi = licenseState.enabled && !licenseState.loading

    val navServers = stringResource(R.string.nav_servers)
    val navFleet = stringResource(R.string.nav_fleet)
    val navMonitor = stringResource(R.string.nav_monitor)
    val navTerm = stringResource(R.string.nav_term)
    val navFiles = stringResource(R.string.nav_files)
    val navContainers = stringResource(R.string.nav_containers)
    val navContainersFull = stringResource(R.string.nav_containers_full)
    val navTools = stringResource(R.string.nav_tools)
    val navItems = remember(navServers, navFleet, navMonitor, navTerm, navFiles, navContainers, navContainersFull, navTools) {
        listOf(
            OmniNavItem(Screen.Servers, navServers, Icons.Filled.Dns),
            OmniNavItem(Screen.Fleet, navFleet, Icons.Filled.Hub),
            OmniNavItem(Screen.Monitor, navMonitor, Icons.Filled.Speed),
            OmniNavItem(Screen.Shell, navTerm, Icons.Filled.Terminal),
            // The screen is more than SFTP now (transfers, cross-endpoint bookmarks, SMB/FTP/
            // WebDAV shares) — "Files" names what it does; SFTP is its first subtab.
            OmniNavItem(Screen.SFTP, navFiles, Icons.Filled.FolderZip),
            OmniNavItem(Screen.Infra, navContainers, Icons.Filled.Layers, navContainersFull),
            OmniNavItem(Screen.Tools, navTools, Icons.Filled.Build),
        )
    }
    val current = viewModel.currentScreen
    // Narrow subscription: the scaffold only needs "is anything configured", not the list
    // itself — collecting the whole list recomposed the scaffold on every telemetry emission.
    val hasConfiguredServers by viewModel.hasConfiguredServers.collectAsStateWithLifecycle()
    fun activeFor(key: Any) = key == current || (key == Screen.Tools && isToolSubScreen(current))
    val alerts by viewModel.activeAlerts.collectAsStateWithLifecycle()
    val visibleAlertCount = if (viewModel.alertsEnabled) {
        val now = System.currentTimeMillis()
        alerts.count { OpenAlerts.isFiring(it, now) }
    } else {
        0
    }
    // A landscape software keyboard can consume over half of the physical display. Keeping both
    // global bars mounted in that state left the terminal with zero drawable rows (and made split
    // panes effectively unusable). Terminal-local controls remain available; the global chrome
    // returns as soon as the IME closes.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val landscapeIme = typingInLandscape()
    val compactTerminalIme = viewModel.currentScreen == Screen.Shell && landscapeIme
    // A phone in landscape has tablet width but very little height. Keeping the 52dp app bar, the
    // free-plan banner, the ad and the bottom navigation left Fleet's broadcast no room at all, so
    // the destinations and global actions move to a scrollable side rail instead.
    val landscapeRail = landscape && !compactTerminalIme
    val showFreePlan = showMonetizationUi && !licenseState.unlocked
    val showAd = showMonetizationUi && !licenseState.adsRemoved

    val pullRefreshState = rememberPullRefreshState(
        refreshing = viewModel.isRefreshing,
        onRefresh = { viewModel.refreshCurrentScreen() }
    )

    Scaffold(
        topBar = {
            if (!compactTerminalIme && !landscapeRail) Column {
                OmniAppBar(
                    alertCount = visibleAlertCount,
                    keepScreenOn = viewModel.isKeepScreenOnEnabled,
                    onHome = { viewModel.navigateTo(Screen.Servers) },
                    onAlerts = { viewModel.openAlertsPopup() },
                    onToggleKeepScreenOn = { viewModel.requestKeepScreenOnToggle() },
                )
                // Pull-to-refresh is a global gesture, so its failure has to be reported globally.
                // This banner previously existed only inside ToolsScreen, which meant a refresh
                // that failed on the Servers list -- where the gesture is used most -- said nothing.
                ManualRefreshErrorBanner(viewModel, Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                // Not while hosts are selected: on a low screen it took the room of the selection's actions.
                if (showFreePlan && !(viewModel.currentScreen == Screen.Servers && viewModel.isMultiSelectMode)) {
                    FreePlanBanner(licenseState, licenseController)
                }
            }
        },
        bottomBar = {
            if (!compactTerminalIme && !landscapeRail) Column {
                if (showAd) {
                    AdBanner()
                }
                OmniBottomNav(
                    items = navItems,
                    isActive = { activeFor(it) },
                    onNavigate = { viewModel.navigateTo(it as Screen) },
                )
            }
        },
    ) { innerPadding ->
        val allowGlobalGestures = viewModel.currentScreen != Screen.Shell
        val swipeMotion = rememberSwipeMotion()
        swipeMotion.screenTarget = { forward -> viewModel.swipeScreenTarget(forward) }
        swipeMotion.leaveScreen = { forward -> viewModel.swipeToScreen(forward) }
        // The rail and the ad come and go beside the screen, never around it: the screen keeps its
        // place in the tree, so rotating or opening the keyboard keeps its fields and focus.
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // Mark the scaffold padding as consumed so child imePadding() (terminal) does
                // not double-count the bottom bar / nav bar and leave a black gap by the keyboard.
                .consumeWindowInsets(innerPadding)
                // Every screen ends at the keyboard, as the Flutter app's do: the bars stay behind
                // it, and a field or button near the bottom (Fleet's Run) is no longer covered.
                .imePadding()
        ) {
            if (landscapeRail) {
                OmniLandscapeNav(
                    items = navItems,
                    isActive = { activeFor(it) },
                    onNavigate = { viewModel.navigateTo(it as Screen) },
                    alertCount = visibleAlertCount,
                    keepScreenOn = viewModel.isKeepScreenOnEnabled,
                    showFreePlan = showFreePlan,
                    onHome = { viewModel.navigateTo(Screen.Servers) },
                    onAlerts = { viewModel.openAlertsPopup() },
                    onToggleKeepScreenOn = { viewModel.requestKeepScreenOnToggle() },
                    onUnlock = { context.getActivity()?.let(licenseController::launchPurchase) },
                )
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (landscapeRail) {
                    ManualRefreshErrorBanner(viewModel, Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .then(if (allowGlobalGestures) Modifier.pullRefresh(pullRefreshState) else Modifier)
                        // Swipe horizontally to page between subtabs and, at the edges, adjacent top tabs.
                        .then(if (allowGlobalGestures) Modifier.swipeTabs(swipeMotion) else Modifier)
                ) {
                    CompositionLocalProvider(LocalSwipeMotion provides swipeMotion) {
                    // The tabs keep where the user left them; a screen opened on top of one keeps it
                    // only while Back can still return to it.
                    ScreenSwipeHost(
                        viewModel.currentScreen,
                        swipeMotion,
                        keep = { it in viewModel.swipeNavOrder || it in viewModel.screenHistory },
                    ) { screen ->
                    when (screen) {
                        Screen.Servers -> ServersMainView(viewModel)
                        Screen.Fleet -> FleetScreen(viewModel)
                        Screen.Monitor -> MonitorScreen(viewModel)
                        Screen.Shell -> ShellScreen(viewModel)
                        Screen.SFTP -> SftpScreen(viewModel)
                        Screen.Infra -> InfraScreen(viewModel)
                        // Tools Screen inside Servers tab context
                        Screen.Tools -> ToolsScreen(viewModel)
                        Screen.Alerts -> AlertsToolView(viewModel)
                        Screen.QuickScripts -> QuickScriptsToolView(viewModel)
                        Screen.Network -> NetworkToolView(viewModel)
                        Screen.AuthKeys -> AuthKeysToolView(viewModel)
                        Screen.Backup -> BackupToolView(viewModel)
                        Screen.HealthScoring -> HealthScoringToolView(viewModel)
                        Screen.Settings -> SettingsToolView(viewModel)
                        Screen.About -> AboutToolView(viewModel)
                        Screen.Automation -> AutomationToolView(viewModel)
                        Screen.Mcp -> McpToolView(viewModel)
                        Screen.VpnTunnels -> VpnTunnelsToolView(viewModel)
                        Screen.Proxmox -> ProxmoxToolView(viewModel)
                        Screen.Snmp -> SnmpToolView(viewModel)
                    }
                    }
                    }

                    // In a landscape terminal the IME intentionally hides both global bars to preserve
                    // usable rows. Keep alerts independently reachable even in that compact state.
                    if (compactTerminalIme) {
                        TerminalAlertsButton(
                            count = visibleAlertCount,
                            keysHeight = { viewModel.terminalKeysHeightPx },
                            onClick = { viewModel.openAlertsPopup() },
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                    }

                    if (allowGlobalGestures) {
                        PullRefreshIndicator(
                            refreshing = viewModel.isRefreshing,
                            state = pullRefreshState,
                            modifier = Modifier.align(Alignment.TopCenter),
                            backgroundColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                    }

                    // Global live-output panel for any button-triggered remote action, regardless of tab.
                    ActionStreamDialog(viewModel)

                    // Global, navigation-free incident panel. It intentionally overlays Shell as well as
                    // ordinary tabs so alert triage never invokes the terminal disconnect/background gate.
                    if (viewModel.showAlertsPopup) {
                        AlertsPopup(
                            viewModel = viewModel,
                            onDismiss = { viewModel.closeAlertsPopup() },
                        )
                    }

                    // An alert's runbook, in Fleet's Broadcast over whatever screen asked for it.
                    RunbookPopup(viewModel)
                    if (viewModel.tunnelsPopupOpen) {
                        ToolPopup(stringResource(R.string.vpn_title), "vpn.popup", onDismiss = { viewModel.tunnelsPopupOpen = false }) {
                            Box(Modifier.fillMaxWidth().fillMaxHeight()) { VpnTunnelsToolView(viewModel, inPopup = true) }
                        }
                    }

                    // Biometric/PIN gate for privileged (sudo) actions, shown when one is staged.
                    SudoAuthDialog(viewModel)

                    // Reaching the threshold is advisory: do not interrupt foreground work until the user
                    // explicitly accepts the power-saving actions.
                    if (viewModel.showBatterySaverDialog) {
                        AlertDialog(
                            onDismissRequest = viewModel::dismissBatterySaverPrompt,
                            title = { Text(stringResource(R.string.battery_saver_available)) },
                            text = {
                                Text(
                                    stringResource(R.string.battery_reached_threshold_omniterm_can_release, viewModel.batterySaverEngagedAtPct, viewModel.batterySaverThresholdPct),
                                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = viewModel::confirmBatterySaver) { Text(stringResource(R.string.start_saving)) }
                            },
                            dismissButton = {
                                TextButton(onClick = viewModel::dismissBatterySaverPrompt) { Text(stringResource(R.string.battery_saver_not_now)) }
                            },
                        )
                    }

                    // Toolbar and automatic leave actions share the same persistence feedback as navigation.
                    if (!viewModel.showDisconnectTerminalDialog &&
                        (viewModel.isLeavingTerminalSessions || viewModel.terminalLeaveError != null)) {
                        AlertDialog(
                            onDismissRequest = {
                                if (!viewModel.isLeavingTerminalSessions) viewModel.dismissTerminalLeaveError()
                            },
                            title = { Text(if (viewModel.isLeavingTerminalSessions) stringResource(R.string.saving_session_recovery) else stringResource(R.string.session_recovery_not_saved)) },
                            text = {
                                Column(Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                                    if (viewModel.isLeavingTerminalSessions) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth())
                                        Text(stringResource(R.string.saving_resumable_sessions_please_wait))
                                    }
                                    viewModel.terminalLeaveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                }
                            },
                            confirmButton = {
                                if (!viewModel.isLeavingTerminalSessions) {
                                    TextButton(onClick = { viewModel.dismissTerminalLeaveError() }) { Text(stringResource(R.string.close)) }
                                }
                            },
                        )
                    }

                    // Disconnect dialog safety check
                    if (viewModel.showKeepScreenOnBatteryWarning) {
                        AlertDialog(
                            onDismissRequest = { viewModel.showKeepScreenOnBatteryWarning = false },
                            title = { Text(stringResource(R.string.keep_screen_on)) },
                            text = { Text(stringResource(R.string.keeping_the_screen_on_prevents_display), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        viewModel.isKeepScreenOnEnabled = true
                                        viewModel.showKeepScreenOnBatteryWarning = false
                                    }
                                ) {
                                    Text(stringResource(R.string.enable))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { viewModel.showKeepScreenOnBatteryWarning = false }) {
                                    Text(stringResource(R.string.cancel))
                                }
                            },
                        )
                    }

                    // Disconnect dialog safety check
                    if (viewModel.showDisconnectTerminalDialog) {
                        val sessions = viewModel.pendingTerminalNavigationSessions
                        val count = sessions.size
                        val allPersistent = sessions.isNotEmpty() && sessions.all { it.persistent }
                        val hasPersistent = sessions.any { it.persistent }
                        val hasNormal = sessions.any { !it.persistent }
                        val connecting = viewModel.pendingTerminalNavigationIncludesConnectAttempt
                        AlertDialog(
                            onDismissRequest = { if (!viewModel.isLeavingTerminalSessions) viewModel.cancelTerminalNavigation() },
                            title = {
                                Text(
                                    when {
                                        count > 1 -> stringResource(R.string.terminal_disconnect_title_multiple, count)
                                        allPersistent -> stringResource(R.string.terminal_disconnect_title_persistent)
                                        connecting && count == 0 -> stringResource(R.string.terminal_disconnect_title_connecting)
                                        else -> stringResource(R.string.terminal_disconnect_title_active)
                                    }
                                )
                            },
                            text = {
                                Column(Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                                Text(
                                    when {
                                        count == 1 && allPersistent ->
                                            stringResource(R.string.terminal_disconnect_body_persistent, sessions.first().serverName)
                                        count > 1 && hasPersistent && hasNormal ->
                                            stringResource(R.string.terminal_disconnect_body_mixed)
                                        count > 1 && allPersistent ->
                                            stringResource(R.string.terminal_disconnect_body_both_persistent)
                                        count > 1 ->
                                            stringResource(R.string.terminal_disconnect_body_multiple)
                                        connecting && count == 0 ->
                                            stringResource(R.string.terminal_disconnect_body_cancel_connecting)
                                        connecting ->
                                            stringResource(R.string.terminal_disconnect_body_connecting)
                                        else ->
                                            stringResource(R.string.terminal_disconnect_body_single)
                                    }
                                )
                                    if (viewModel.isLeavingTerminalSessions) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth())
                                        Text(stringResource(R.string.saving_resumable_sessions_please_wait))
                                    }
                                    viewModel.terminalLeaveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    enabled = !viewModel.isLeavingTerminalSessions,
                                    onClick = { viewModel.completeTerminalNavigation(disconnect = true) }
                                ) {
                                    Text(
                                        when {
                                            connecting && count == 0 -> stringResource(R.string.terminal_disconnect_cancel_connection)
                                            count > 1 -> stringResource(R.string.disconnect_all)
                                            else -> stringResource(R.string.disconnect)
                                        },
                                        color = OmniTheme.status.error,
                                    )
                                }
                            },
                            dismissButton = {
                                // No row around these two: the dialog then puts them under each other when they do not fit.
                                TextButton(
                                    enabled = !viewModel.isLeavingTerminalSessions,
                                    onClick = { viewModel.completeTerminalNavigation(disconnect = false) }
                                ) {
                                    Text(
                                        when {
                                            connecting && count == 0 -> stringResource(R.string.terminal_continue_in_background)
                                            allPersistent -> stringResource(R.string.terminal_leave_resumable)
                                            hasPersistent && hasNormal -> stringResource(R.string.terminal_keep_sessions)
                                            else -> stringResource(R.string.terminal_send_to_background)
                                        }
                                    )
                                }
                                TextButton(
                                    enabled = !viewModel.isLeavingTerminalSessions,
                                    onClick = { viewModel.cancelTerminalNavigation() }
                                ) {
                                    Text(stringResource(R.string.stay))
                                }
                            }
                        )
                    }

                    viewModel.pendingDisconnectSessionId?.let { sessionId ->
                        val session = viewModel.activeSessions.find { it.id == sessionId }
                        AlertDialog(
                            onDismissRequest = { viewModel.cancelPendingDisconnect() },
                            title = { Text(if (session?.persistent == true) stringResource(R.string.terminate_tmux_session) else stringResource(R.string.disconnect_session)) },
                            text = {
                                Text(
                                    if (session?.persistent == true) {
                                        stringResource(R.string.terminal_disconnect_persistent_session_body)
                                    } else {
                                        stringResource(
                                            R.string.terminal_disconnect_session_body,
                                            session?.serverName ?: stringResource(R.string.this_terminal_session),
                                        )
                                    },
                                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                                )
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        viewModel.disconnectSession(sessionId)
                                        viewModel.cancelPendingDisconnect()
                                    }
                                ) {
                                    Text(if (session?.persistent == true) stringResource(R.string.terminate) else stringResource(R.string.disconnect), color = OmniTheme.status.error)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { viewModel.cancelPendingDisconnect() }) { Text(stringResource(R.string.cancel)) }
                            },
                        )
                    }

                    if (viewModel.pendingDisconnectAllSessions) {
                        AlertDialog(
                            onDismissRequest = { viewModel.cancelPendingDisconnect() },
                            title = { Text(stringResource(R.string.disconnect_all_sessions)) },
                            text = { Text(stringResource(R.string.disconnect_all_active_terminal_sessions_any), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        viewModel.closeAllSessions()
                                        viewModel.cancelPendingDisconnect()
                                    }
                                ) {
                                    Text(stringResource(R.string.disconnect_all), color = OmniTheme.status.error)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { viewModel.cancelPendingDisconnect() }) { Text(stringResource(R.string.cancel)) }
                            },
                        )
                    }

                    viewModel.savedSessionPendingRemoval?.let { saved ->
                        SavedSessionRemovalDialog(viewModel, saved)
                    }

                    if (viewModel.hostLimitReconciliationRequired) {
                        HostLimitReconciliationDialog(viewModel)
                    }
                    viewModel.hostLimitNotice?.let { notice ->
                        AlertDialog(
                            onDismissRequest = { viewModel.dismissHostLimitNotice() },
                            text = { Text(notice, Modifier.verticalScrollWithIndicators(rememberScrollState())) },
                            confirmButton = {
                                TextButton(onClick = { viewModel.dismissHostLimitNotice() }) { Text(stringResource(R.string.ok)) }
                            },
                        )
                    }

                    // Android 17 gates all direct local TCP/UDP traffic behind a runtime permission.
                    // Prompt after a host exists (or when entering a network tool), so a fresh install
                    // gets the request in context rather than at launch.
                    val context = androidx.compose.ui.platform.LocalContext.current
                    var hasLocalNetworkPermission by remember {
                        mutableStateOf(
                            android.os.Build.VERSION.SDK_INT < 37 ||
                                ContextCompat.checkSelfPermission(
                                    context,
                                    android.Manifest.permission.ACCESS_LOCAL_NETWORK,
                                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        )
                    }
                    var localNetworkPromptDismissed by rememberSaveable { mutableStateOf(false) }
                    val localNetworkPermissionLauncher =
                        androidx.activity.compose.rememberLauncherForActivityResult(
                            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                        ) { granted ->
                            hasLocalNetworkPermission = granted
                            if (!granted) localNetworkPromptDismissed = true
                        }
                    val needsLocalNetworkAccess =
                        android.os.Build.VERSION.SDK_INT >= 37 &&
                            !hasLocalNetworkPermission &&
                            (
                                hasConfiguredServers ||
                                    current in setOf(Screen.Network, Screen.SFTP, Screen.Fleet, Screen.Monitor)
                            )

                    // Background-session permissions are separate and only become relevant for an active
                    // keep-alive session. They are asked about once; the answer is kept in settings.
                    var needsPermissions by remember { mutableStateOf(false) }
                    // Registered here, not in the dialog: answering closes the dialog, and Android's
                    // answer to the request must still reach a screen that is listening.
                    val requestKeepAlivePermissions = rememberKeepAlivePermissionRequest(viewModel)
                    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                    val backgroundKeepAlive = viewModel.isBackgroundKeepAlive
                    val activeSessionCount = viewModel.activeSessions.size
                    fun refreshPermissionNeed() {
                        needsPermissions = backgroundKeepAlive && activeSessionCount > 0 && keepAlivePermissionsMissing(context)
                    }
                    // The lifecycle observer is installed after the Activity's initial ON_RESUME. React to
                    // in-app state changes too, otherwise enabling keep-alive for an already-connected
                    // session stays silent until an unrelated background/foreground cycle.
                    SafeLaunchedEffect(backgroundKeepAlive, activeSessionCount) { refreshPermissionNeed() }
                    DisposableEffect(lifecycleOwner, backgroundKeepAlive, activeSessionCount) {
                        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                                refreshPermissionNeed()
                                if (android.os.Build.VERSION.SDK_INT >= 37) {
                                    hasLocalNetworkPermission =
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            android.Manifest.permission.ACCESS_LOCAL_NETWORK,
                                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                }
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }

                    if (
                        needsLocalNetworkAccess &&
                        !localNetworkPromptDismissed &&
                        !viewModel.hostLimitReconciliationRequired
                    ) {
                        LocalNetworkPermissionDialog(
                            onGrant = {
                                localNetworkPermissionLauncher.launch(
                                    android.Manifest.permission.ACCESS_LOCAL_NETWORK
                                )
                            },
                            onNotNow = { localNetworkPromptDismissed = true },
                        )
                    } else if (needsPermissions && !viewModel.keepAlivePromptAnswered) {
                        FirstRunDialog(
                            onGrant = {
                                viewModel.answerKeepAlivePrompt(grant = true)
                                requestKeepAlivePermissions()
                            },
                            onNotNow = { viewModel.answerKeepAlivePrompt(grant = false) },
                        )
                    }
                }
                // A landscape keyboard leaves no height to spare: the ad steps aside while the user
                // types, as all of the global chrome does in the terminal, and returns with the bars.
                if (landscapeRail && showAd && !landscapeIme) {
                    AdBanner()
                }
            }
        }
    }
}

@Composable
private fun LocalNetworkPermissionDialog(
    onGrant: () -> Unit,
    onNotNow: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onNotNow,
        title = { Text(stringResource(R.string.local_network_access)) },
        text = {
            Text(
                stringResource(R.string.local_network_access_explanation),
                Modifier.verticalScrollWithIndicators(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(onClick = onGrant) {
                Text(stringResource(R.string.allow_nearby_devices))
            }
        },
        dismissButton = {
            TextButton(onClick = onNotNow) {
                Text(stringResource(R.string.not_now))
            }
        },
    )
}

/**
 * Removes a saved tmux session: Forget drops it from this device only, End session stops it on
 * its server first. A failed End keeps the dialog open with the reason, so a server that no longer
 * answers can still be cleared with Forget.
 */
@Composable
private fun SavedSessionRemovalDialog(viewModel: AppViewModel, saved: PersistentSessionEntity) {
    val ending = viewModel.isEndingSavedSession
    AlertDialog(
        onDismissRequest = { viewModel.cancelSavedSessionRemoval() },
        title = { Text(stringResource(R.string.remove_saved_session)) },
        text = {
            OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        R.string.forget_removes_it_from_this_device_only,
                        displayTmuxSessionName(saved.tmuxName),
                        saved.serverName,
                    ),
                )
                viewModel.savedSessionRemovalError?.let { error ->
                    Text(error, color = OmniTheme.status.error, fontSize = 13.sp)
                }
                if (ending) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = !ending, onClick = { viewModel.endSavedSession(saved.serverId, saved.tmuxName) }) {
                Text(stringResource(R.string.end_session), color = if (ending) Color.Unspecified else OmniTheme.status.error)
            }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !ending, onClick = { viewModel.forgetSavedSession(saved.serverId, saved.tmuxName) }) {
                    Text(stringResource(R.string.forget))
                }
                TextButton(enabled = !ending, onClick = { viewModel.cancelSavedSessionRemoval() }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        },
    )
}

@Composable
internal fun HostLimitReconciliationDialog(viewModel: AppViewModel) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val removal = viewModel.hostLimitRemoval
    val running = viewModel.hostLimitRemovalRunning
    val selectedId = viewModel.hostLimitKeepId
    // Read again when a host is added, renamed or deleted meanwhile, not on every status change.
    SafeLaunchedEffect(servers.map { it.id to it.name }) { viewModel.chooseHostToKeep() }
    var endTmuxSessions by rememberSaveable { mutableStateOf(false) }
    val tmuxCount = viewModel.tmuxSessionsOnHosts(removal?.hosts?.keys.orEmpty()).size
    val confirm = rememberConfirm()
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.choose_host_to_keep)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 420.dp).verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    viewModel.hostLimitReconciliationReason,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Above the choices, so a long list of hosts cannot push it out of sight.
                val others = servers.size - 1
                if (others > 0) {
                    Text(
                        when {
                            viewModel.hostLimitRemovalChanged -> stringResource(R.string.host_limit_list_changed)
                            others == 1 -> stringResource(R.string.host_limit_one_other_deleted)
                            else -> stringResource(R.string.host_limit_n_others_deleted, others)
                        },
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                servers.forEach { server ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .selectable(selected = selectedId == server.id, enabled = !running, role = Role.RadioButton) {
                                viewModel.chooseHostToKeep(server.id)
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selectedId == server.id,
                            onClick = null,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                        Column(Modifier.weight(1f)) {
                            Text(server.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${HostDisplay.userAtHost(server, profiles)}:${server.port}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                // The same text the delete dialogs show, from the same counts.
                Text(
                    if (removal == null) {
                        stringResource(R.string.host_limit_reading_list)
                    } else {
                        hostDeleteMessage(
                            confirm,
                            stringResource(R.string.host_limit_hosts_deleted) + "\n" + removal.hosts.values.joinToString("\n") { "• $it" },
                            removal.counts,
                        ) + "\n\n" + stringResource(R.string.host_limit_what_stays)
                    },
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("host.limit.removal"),
                )
                if (tmuxCount > 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .toggleable(
                                value = endTmuxSessions,
                                enabled = !running,
                                role = Role.Checkbox,
                                onValueChange = { endTmuxSessions = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = endTmuxSessions, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (tmuxCount == 1) {
                                stringResource(R.string.also_end_the_tmux_session_on_the_removed_hosts)
                            } else {
                                stringResource(R.string.also_end_the_tmux_sessions_on_the_removed_hosts, tmuxCount)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = removal != null && !running,
                onClick = {
                    removal?.let { viewModel.keepOnlyHostAfterLimitChange(it, endTmuxSessions = endTmuxSessions && tmuxCount > 0) }
                },
            ) { Text(stringResource(if (running) R.string.host_limit_deleting else R.string.keep_selected)) }
        },
    )
}

/** The Hosts header's largest share of the screen's height; the list has the rest. */
private const val HOSTS_HEADER_SHARE = 0.6f

/** The free plan banner's largest share of a low screen once it is opened there; it scrolls. */
private const val FREE_PLAN_SHARE = 0.4f

@Composable
internal fun FreePlanBanner(state: LicenseState, controller: LicenseController) {
    val context = LocalContext.current
    // On a small phone with large text the offers left the screen under them no height at all:
    // there the banner is one line, and a tap opens the rest.
    val low = screenIsLow()
    var opened by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    // A billing problem is the last line: whoever has scrolled down to the buttons sees it appear.
    SafeLaunchedEffect(state.message) {
        if (state.message != null && scroll.value > 0) scroll.showEndOnceLaidOut()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightAtMost(FREE_PLAN_SHARE, leaving = 400.dp)
            .background(OmniTheme.status.info.copy(alpha = 0.12f))
            .border(1.dp, OmniTheme.status.info.copy(alpha = 0.28f))
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .verticalScrollWithIndicators(scroll),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = if (!low) Modifier else Modifier
                    .clickable(
                        onClickLabel = stringResource(if (opened) R.string.collapse else R.string.expand),
                        role = Role.Button,
                    ) { opened = !opened }
                    .heightIn(min = 40.dp)
                    .testTag("freePlan.open"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.WorkspacePremium, contentDescription = null, tint = OmniTheme.status.info, modifier = Modifier.size(18.dp))
                Text(
                    // Reflect what the free build actually is: ad-supported and limited to 1 host until
                    // ads are removed; once ads are gone it's just the host/credential limit.
                    if (state.adsRemoved) {
                        stringResource(R.string.free_play_store_build_limits)
                    } else {
                        stringResource(R.string.free_ad_supported_build_limits)
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (low && !opened) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (low) Icon(if (opened) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = OmniTheme.status.info)
            }
            if (low && !opened) return@Column
            // Unlock is the one primary offer; Restore and Remove ads are secondary and sit on their
            // own line below it instead of competing with it at the same weight.
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = { context.getActivity()?.let(controller::launchPurchase) },
                    enabled = !state.loading,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(
                        when {
                            state.loading -> stringResource(R.string.billing_checking_dots)
                            state.productPrice != null -> stringResource(R.string.unlock_unlimited_format, state.productPrice)
                            else -> stringResource(R.string.unlock_unlimited)
                        },
                        fontSize = 11.sp,
                    )
                }
            }
            // FlowRow so the two secondary buttons wrap on narrow screens instead of clipping when
            // prices make them too wide.
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.Center,
            ) {
            // Re-queries owned purchases from Play — the "Restore purchase" path for reinstalls
            // and new devices.
            TextButton(
                onClick = { controller.refresh() },
                enabled = !state.loading,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(stringResource(R.string.restore), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Cheaper ads-only removal. Its only entry point in the app — shown next to the full
            // Unlock here (not as a separate bottom strip) so the ad area stays just ad + nav. Hidden
            // once ads are already removed (or the user fully unlocked).
            if (!state.adsRemoved) {
                TextButton(
                    onClick = { context.getActivity()?.let(controller::launchAdRemovalPurchase) },
                    enabled = !state.loading,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(
                        when {
                            state.loading -> stringResource(R.string.billing_checking)
                            state.adRemovalPrice != null -> stringResource(R.string.remove_ads_format, state.adRemovalPrice)
                            else -> stringResource(R.string.remove_ads)
                        },
                        fontSize = 11.sp,
                        color = OmniTheme.status.ok,
                    )
                }
            }
            }
        }
        // Billing problems (Play unavailable, purchase failed, restore failed) were previously
        // swallowed; surface them where the purchase buttons live.
        state.message?.takeIf { !low || opened }?.let { msg ->
            Text(
                msg,
                fontSize = 11.sp,
                color = OmniTheme.status.warn,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** The strip above the navigation bar that holds the ad, whatever it shows; without height in a build that has none. */
internal const val AD_SLOT_TAG = "ad.slot"

@Composable
private fun AdBanner() {
    Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).testTag(AD_SLOT_TAG)) {
        // Just the ad — a single anchored adaptive banner (Play Store build only; nothing in the
        // source-available build). The "Remove ads" purchase lives in the top FreePlanBanner alongside
        // "Unlock unlimited", so the bottom is only the ad + nav with no empty upsell strip.
        FlavorAdBanner(modifier = Modifier.fillMaxWidth())
    }
}

/**
 * Whether what keeps background sessions reliable is missing: notification access (Android 13 and
 * later) or the battery-optimization exemption.
 */
fun keepAlivePermissionsMissing(context: android.content.Context): Boolean {
    val hasNotif = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
    val pm = context.getSystemService(android.os.PowerManager::class.java)
    val hasBatt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    return !hasNotif || !hasBatt
}

/**
 * Asks for notification access, then opens Android's battery-optimization list; returns the action
 * that starts it. Remember it in a composable that stays on screen until Android answers: the
 * keep-alive question's dialog closes as soon as it is answered.
 */
@Composable
fun rememberKeepAlivePermissionRequest(viewModel: AppViewModel): () -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun launchBatteryOptimizationSettings() {
        // Open Android's neutral settings list. Requesting a direct package exemption requires a
        // policy-sensitive manifest permission and is unnecessary for a user-controlled choice.
        runCatching {
            context.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
        }
    }

    val notificationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            // The service may already be running from a session that was backgrounded before the
            // runtime grant. Android does not retroactively reveal that blocked notification, so
            // repost the current session payload immediately after permission is granted.
            viewModel.startKeepAliveService()
            launchBatteryOptimizationSettings()
        } else {
            runCatching {
                context.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}")
                    )
                )
            }
        }
    }
    return {
        val needsNotificationPermission = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchBatteryOptimizationSettings()
        }
    }
}

/**
 * Settings' way to change the answer to "Keep sessions active in background?": what is missing,
 * and Grant Permissions, re-read each time Settings is shown again (after Android's own screens).
 */
@Composable
fun KeepAlivePermissionsRow(viewModel: AppViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val request = rememberKeepAlivePermissionRequest(viewModel)
    var missing by remember { mutableStateOf(keepAlivePermissionsMissing(context)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        missing = keepAlivePermissionsMissing(context)
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(
            stringResource(if (missing) R.string.keep_alive_permissions_missing else R.string.keep_alive_permissions_granted),
            fontSize = 10.sp,
            color = if (missing) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (missing) {
            TextButton(onClick = {
                viewModel.answerKeepAlivePrompt(grant = true)
                request()
            }) { Text(stringResource(R.string.grant_permissions)) }
        }
    }
}

/** "Keep sessions active in background?": asked once, when a kept-alive session lacks permissions. */
@Composable
fun FirstRunDialog(onGrant: () -> Unit, onNotNow: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNotNow,
        title = { Text(stringResource(R.string.keep_sessions_active_in_background)) },
        text = {
            OverflowDialogBody {
                Text(stringResource(R.string.notification_access_and_a_battery_optimization))
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.please_tap_below_to_grant_them), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(onClick = onGrant) {
                Text(stringResource(R.string.grant_permissions))
            }
        },
        dismissButton = { TextButton(onClick = onNotNow) { Text(stringResource(R.string.not_now)) } },
    )
}

fun isToolSubScreen(screen: Screen): Boolean {
    return screen in listOf(
        Screen.Tools, Screen.Alerts, Screen.QuickScripts, Screen.Network,
        Screen.AuthKeys, Screen.Backup, Screen.HealthScoring, Screen.Settings, Screen.About, Screen.Automation, Screen.Mcp, Screen.VpnTunnels, Screen.Proxmox, Screen.Snmp,
    )
}

/** The bulk-edit dialog's choices, held by the ViewModel across rotation (see [KeyedEditorDraftSlot]). */
@Stable
class BulkEditDraft {
    val key: String = "bulk-edit"
    val groupTextState = mutableStateOf("")
    val tagsTextState = mutableStateOf("")
    val colorTouchedState = mutableStateOf(false)
    val colorChoiceState = mutableStateOf("Default")
    val credentialProfileIdState = mutableStateOf<Int?>(null)
    val credentialKeyAliasState = mutableStateOf<String?>(null)
    val tunnelTouchedState = mutableStateOf(false)
    val tunnelChoiceState = mutableStateOf<Int?>(null)
    val keepAliveChoiceState = mutableStateOf<Int?>(null)
    val inFleetChoiceState = mutableStateOf<Boolean?>(null)
    val autoRefreshChoiceState = mutableStateOf<Boolean?>(null)
    val persistentChoiceState = mutableStateOf<Boolean?>(null)
    val compressionChoiceState = mutableStateOf<Boolean?>(null)
    val agentForwardingChoiceState = mutableStateOf<Boolean?>(null)
    val notesTextState = mutableStateOf("")

    /** Whether any field is set to something other than "don't change". */
    fun isDirty(): Boolean = groupTextState.value.isNotBlank() || tagsTextState.value.isNotBlank() ||
        colorTouchedState.value || credentialProfileIdState.value != null || credentialKeyAliasState.value != null ||
        tunnelTouchedState.value || keepAliveChoiceState.value != null || inFleetChoiceState.value != null ||
        autoRefreshChoiceState.value != null || persistentChoiceState.value != null ||
        compressionChoiceState.value != null || agentForwardingChoiceState.value != null || notesTextState.value.isNotBlank()
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ServersMainView(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    // Back with hosts selected clears the selection (one press); it never reaches the exit prompt.
    // Composed inside MainAppScreen's handler, so it is asked first.
    BackHandler(enabled = viewModel.isMultiSelectMode || viewModel.selectedServerIdsForBulk.isNotEmpty()) {
        viewModel.clearBulkSelect()
    }
    val srvList by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var sshConfigFile by remember { mutableStateOf<SshConfigFile?>(null) }
    val pickSshConfig = rememberTextFilePicker { text -> sshConfigFile = SshConfigParser.parse(text) }
    // The "New host" static launcher shortcut lands here with a one-shot request flag.
    SafeLaunchedEffect(viewModel.addServerSheetRequested) {
        if (viewModel.addServerSheetRequested) {
            viewModel.addServerSheetRequested = false
            showAddSheet = true
        }
    }
    // The open edit/duplicate sheet is held by host id (saveable, so a rotation or process
    // death reopens it) and resolved from the loaded hosts: an entity itself is not saveable.
    var editingServerId by rememberSaveable { mutableStateOf<Int?>(null) }
    // Source host for a "Duplicate": opens the add-sheet pre-filled from it (see AddServerSheet).
    var duplicatingFromId by rememberSaveable { mutableStateOf<Int?>(null) }
    val editingServer = editingServerId?.let { id -> srvList.firstOrNull { it.id == id } }
    val duplicatingFrom = duplicatingFromId?.let { id -> srvList.firstOrNull { it.id == id } }
    var selectedForActionSheet by remember { mutableStateOf<ServerEntity?>(null) }
    // A host's stored history, which needs no connection, so it opens for an offline host too.
    var historyFor by remember { mutableStateOf<ServerEntity?>(null) }
    var showBulkGroupDialog by remember { mutableStateOf(false) }
    var bulkGroupName by remember { mutableStateOf("") }
    // The bulk-edit dialog's open state is the ViewModel's (bulkEditDialogOpen): a
    // rotation reopens it with its running progress instead of stranding the edit.
    var showServerFilter by remember { mutableStateOf(false) }
    var scoreDialogServer by remember { mutableStateOf<ServerEntity?>(null) }
    val hostLimitReached = viewModel.hasHostLimit && srvList.size >= viewModel.hostLimit
    val wolTargets by viewModel.wolTargets.collectAsStateWithLifecycle()
    val copyWithConfirmation = rememberCopyWithConfirmation()
    val confirm = rememberVmConfirm(viewModel, "hosts.delete")
    ConfirmHost(confirm)
    val scope = rememberSafeCoroutineScope("AppUi")
    // One dialog for deleting one host or several. It lists what goes with them, and offers to end
    // their tmux sessions only when there are some: it otherwise promises the remote machine is
    // left alone.
    fun askToDeleteHosts(ids: Set<Int>, title: String, lead: String, tmuxOne: Int, tmuxMany: Int, delete: (endTmux: Boolean) -> Unit) {
        scope.launch {
            val message = hostDeleteMessage(confirm, lead, viewModel.hostDeletionCounts(ids))
            val tmuxCount = viewModel.tmuxSessionsOnHosts(ids).size
            if (tmuxCount == 0) {
                confirm.ask(title, message, confirmLabel = confirm.str(R.string.delete)) { delete(false) }
            } else {
                confirm.askWithOption(
                    title,
                    message,
                    optionLabel = if (tmuxCount == 1) confirm.str(tmuxOne) else confirm.str(tmuxMany, tmuxCount),
                    confirmLabel = confirm.str(R.string.delete),
                ) { endTmux -> delete(endTmux) }
            }
        }
    }

    // Filter vocabularies and counts, shared by the title line, the active-filter row and
    // the filter dialog, so none of the three can drift from the others.
    val totalHosts = srvList.size
    val onlineHosts = srvList.count { it.status == "online" }
    // A host with auto refresh off is offline only when a check the user asked for found it so.
    val offlineHosts = srvList.count { it.status == "offline" && (it.autoRefresh || viewModel.probedServerIds.containsKey(it.id)) }
    // "Other" is the residual the first two chips don't cover: connecting hosts and
    // auto-refresh-off hosts that were never probed (they are not proven offline).
    val otherHosts = totalHosts - onlineHosts - offlineHosts
    val statusChips = listOf(
        Triple("All", stringResource(R.string.term_sessions_all_hosts), totalHosts),
        Triple("Online", stringResource(R.string.online_3), onlineHosts),
        Triple("Offline", stringResource(R.string.offline), offlineHosts),
        Triple("Other", stringResource(R.string.servers_chip_other), otherHosts),
    )
    val distinctGroups = remember(srvList) {
        srvList.mapNotNull { it.groupName?.takeIf { group -> group.isNotBlank() } }.distinct().sorted()
    }
    val distinctTags = remember(srvList) { HostTags.all(srvList) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // At most this share of a low screen, and it scrolls there: the list always keeps room, and
            // no action of the selection bar is left without any.
            val headerScroll = rememberScrollState()
            SafeLaunchedEffect(viewModel.isMultiSelectMode, headerScroll.maxValue) {
                if (viewModel.isMultiSelectMode && headerScroll.maxValue != Int.MAX_VALUE) headerScroll.scrollTo(headerScroll.maxValue)
            }
            Column(modifier = Modifier.heightAtMost(HOSTS_HEADER_SHARE).verticalScrollWithIndicators(headerScroll)) {
                // Direction A: a title line with the online count and the freshness count, on one row.
                // The freshness count lives here, not in the search toolbar: crowded out of the
                // field's width, the placeholder wrapped to two lines there.
                OmniTitleSummaryBar(stringResource(R.string.servers)) {
                    Text(stringResource(R.string.online_2, onlineHosts, totalHosts), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = OmniFonts.ui)
                    UpdatedAgoText(viewModel.lastTelemetryStartMs, short = true, intervalMs = viewModel.telemetryIntervalMs)
                }

                // Filter, sort, card density, multi-select and add. Filtering lives behind the
                // funnel (owner, 2026-12-12: hundreds of hosts need more than a search box and two
                // chip rows); active filters show as removable chips under this row.
                HostsToolbar(viewModel, addEnabled = !hostLimitReached, onFilter = { showServerFilter = true }, onAdd = { showAddSheet = true })

                if (hostLimitReached && !viewModel.isMultiSelectMode) {
                    Text(stringResource(R.string.free_play_store_build_is_limited),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }

                // Active filters, removable here; the full controls live behind the funnel above.
                if (viewModel.activeServerFilterCount > 0) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (viewModel.serverSearchText.isNotBlank()) {
                            ActiveFilterChip(
                                label = "“${viewModel.serverSearchText.trim()}”",
                                tag = "servers.filter.active.search",
                            ) { viewModel.serverSearchText = "" }
                        }
                        if (viewModel.serversStatusChip != "All") {
                            ActiveFilterChip(
                                label = when (viewModel.serversStatusChip) {
                                    "Online" -> stringResource(R.string.online_3)
                                    "Offline" -> stringResource(R.string.offline)
                                    else -> stringResource(R.string.servers_chip_other)
                                },
                                tag = "servers.filter.active.status",
                            ) { viewModel.serversStatusChip = "All" }
                        }
                        viewModel.selectedGroupChips.forEach { group ->
                            ActiveFilterChip(
                                label = group,
                                tag = "servers.filter.active.group.$group",
                            ) { viewModel.selectedGroupChips = viewModel.selectedGroupChips - group }
                        }
                        viewModel.selectedTagChips.forEach { tag ->
                            ActiveFilterChip(
                                label = "#$tag",
                                tag = "servers.filter.active.tag.$tag",
                            ) { viewModel.selectedTagChips = viewModel.selectedTagChips - tag }
                        }
                        TextButton(
                            onClick = { viewModel.clearServerFilters() },
                            modifier = Modifier.testTag("servers.filter.clear_all"),
                        ) { Text(stringResource(R.string.clear)) }
                    }
                }

                // Bulk actions for the current multi-select set.
                if (viewModel.isMultiSelectMode) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { viewModel.clearBulkSelect() }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                                Text(
                                    text = stringResource(R.string.servers_selected, viewModel.selectedServerIdsForBulk.size),
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    enabled = viewModel.selectedServerIdsForBulk.isNotEmpty(),
                                    onClick = {
                                        val ids = viewModel.selectedServerIdsForBulk.toSet()
                                        askToDeleteHosts(
                                            ids,
                                            title = if (ids.size == 1) confirm.str(R.string.delete_one_host) else confirm.str(R.string.delete_n_hosts, ids.size),
                                            lead = confirm.str(R.string.remove_these_host_connections_and_their),
                                            tmuxOne = R.string.also_end_the_tmux_session_on_the_removed_hosts,
                                            tmuxMany = R.string.also_end_the_tmux_sessions_on_the_removed_hosts,
                                        ) { endTmux -> viewModel.deleteSelectedServers(endTmuxSessions = endTmux) }
                                    },
                                    modifier = Modifier.testTag("bulk.delete"),
                                ) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = stringResource(R.string.delete_selected),
                                        tint = if (viewModel.selectedServerIdsForBulk.isNotEmpty()) OmniTheme.status.error else OmniTheme.status.muted,
                                    )
                                }
                            }
                            // Its own line, and it wraps, so no action is squeezed beside the count.
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = { viewModel.selectAllServers() }) { Text(stringResource(R.string.select_all)) }
                                TextButton(
                                    enabled = viewModel.selectedServerIdsForBulk.isNotEmpty(),
                                    onClick = { viewModel.openBulkEditDialog() },
                                    modifier = Modifier.testTag("bulk.edit"),
                                ) { Text(stringResource(R.string.bulk_edit_hosts)) }
                                TextButton(
                                    enabled = viewModel.selectedServerIdsForBulk.isNotEmpty() && !viewModel.bulkTestRunning,
                                    onClick = { viewModel.testSelectedHosts() },
                                    modifier = Modifier.testTag("bulk.test"),
                                ) { Text(stringResource(R.string.bulk_test_hosts)) }
                                Button(
                                    enabled = viewModel.selectedServerIdsForBulk.isNotEmpty(),
                                    onClick = {
                                        bulkGroupName = viewModel.selectedGroupChips.singleOrNull().orEmpty()
                                        showBulkGroupDialog = true
                                    },
                                    modifier = Modifier.testTag("bulk.group"),
                                ) { Text(stringResource(R.string.group)) }
                            }
                        }
                    }
                }
            }

            // Srv Cards Layout Feed. derivedStateOf caches the filter/sort across unrelated
            // recompositions; it recomputes when the list, search, group or sort inputs change,
            // or when the health/live snapshot reads inside the sort lambdas change.
            val filteredList by remember(srvList, viewModel.serverSearchText, viewModel.selectedGroupChips, viewModel.selectedTagChips, viewModel.serversTagsMatchAll, viewModel.serversStatusChip, viewModel.hostSort, viewModel.hostSortDirection) {
                derivedStateOf {
                    sortHosts(
                        filterHosts(
                            srvList,
                            searchText = viewModel.serverSearchText,
                            groups = viewModel.selectedGroupChips,
                            statusChip = viewModel.serversStatusChip,
                            probedIds = viewModel.probedServerIds.keys,
                            tags = viewModel.selectedTagChips,
                            tagsAll = viewModel.serversTagsMatchAll,
                        ),
                        viewModel.hostSort,
                        health = { viewModel.currentHealthScore(it) },
                        live = { viewModel.currentMetricsForServer(it.id) },
                        direction = viewModel.hostSortDirection,
                    )
                }
            }

            // Outside the empty-list branch: a filter that shows no hosts for a moment (the Online
            // chip while the last online host is re-checked) must not throw the position away.
            val hostListState = rememberTopAnchoredLazyListState(
                order = Triple(HostOrder(viewModel.hostSort, viewModel.hostSortDirection), viewModel.serverSearchText, viewModel.selectedGroupChips),
                keys = filteredList.map { it.id },
            )
            if (filteredList.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Dns, contentDescription = null, modifier = Modifier.size(64.dp), tint = OmniTheme.status.muted)
                        Spacer(modifier = Modifier.height(8.dp))
                        if (srvList.isEmpty()) {
                            // True first run (no hosts at all): a short checklist instead of a
                            // bare "not found", so a beginner knows what they need before tapping +.
                            Text(stringResource(R.string.connect_your_first_server), fontWeight = FontWeight.Bold)
                            Column(
                                horizontalAlignment = Alignment.Start,
                                modifier = Modifier.padding(top = 8.dp, start = 32.dp, end = 32.dp),
                            ) {
                                listOf(
                                    "1.  An SSH server must be running on it (on most Linux: sudo apt install openssh-server)",
                                    "2.  Find its IP address or hostname (e.g. 192.168.1.50)",
                                    "3.  Have your username and password — or an SSH key — ready",
                                    "4.  On first connect, OmniTerm shows the server's key fingerprint so you can verify it",
                                ).forEach {
                                    Text(
                                        it,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 2.dp),
                                    )
                                }
                            }
                        } else {
                            Text(stringResource(R.string.no_servers_found), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(
                            onClick = { showAddSheet = true },
                            modifier = Modifier.padding(top = 16.dp),
                            enabled = !hostLimitReached,
                        ) {
                            Text(stringResource(R.string.add_host_server))
                        }
                        if (hostLimitReached) {
                            Text(stringResource(R.string.free_play_store_build_is_limited),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 8.dp, start = 24.dp, end = 24.dp),
                            )
                        }
                    }
                }
            } else {
                OverflowLazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                        .testTag("hosts.list"),
                    state = hostListState,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Stable keys: only the cards whose host actually changed recompose on the
                    // 15-second telemetry ticks.
                    uniqueItems(filteredList, key = { it.id }) { server ->
                        val identityColor = getServerColor(server)
                        // Live metrics for THIS host — populated for every reachable host by
                        // the concurrent telemetry loop, so all cards show real host measurements.
                        val liveMetrics = viewModel.currentMetricsForServer(server.id)
                        val compact = viewModel.hostDensity == HostListDensity.Compact
                        val pausedUnchecked = !server.autoRefresh && !viewModel.probedServerIds.containsKey(server.id)
                        val dotState = when {
                            server.status == "connecting" -> DotState.Warning
                            server.status != "online" && pausedUnchecked -> DotState.Unknown
                            server.status != "online" -> DotState.Offline
                            liveMetrics == null -> DotState.Unknown
                            else -> DotState.Online
                        }
                        // The same card the Monitor screen uses: tone step, hairline border; 12 dp padding (8 dp compact).
                        OmniCard(
                            contentPadding = if (compact) 8.dp else 12.dp,
                            modifier = Modifier
                                // A re-sort (or a host coming or going) moves the cards to their new places.
                                .animateItem(fadeInSpec = OmniMotion.effects(), placementSpec = OmniMotion.listPlacement, fadeOutSpec = OmniMotion.effects())
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {
                                        if (viewModel.isMultiSelectMode) {
                                            viewModel.toggleBulkSelectServer(server.id)
                                        } else {
                                            viewModel.selectedServerId = server.id
                                            viewModel.navigateTo(Screen.Monitor)
                                        }
                                    },
                                    onLongClick = {
                                        if (!viewModel.isMultiSelectMode) {
                                            viewModel.isMultiSelectMode = true
                                            viewModel.toggleBulkSelectServer(server.id)
                                        }
                                    }
                                )
                        ) {
                            // Compact is its own body (HostCompactBody); the comfortable body below is unchanged.
                            if (compact) {
                                HostCompactServerBody(viewModel, server, profiles, wolTargets, confirm, identityColor, dotState) { selectedForActionSheet = server }
                            } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                            if (viewModel.isMultiSelectMode) {
                                                // Decorative: the card's combinedClickable toggles bulk selection.
                                                Checkbox(
                                                    checked = viewModel.selectedServerIdsForBulk.contains(server.id),
                                                    onCheckedChange = null,
                                                    modifier = Modifier.clearAndSetSemantics {},
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                            }
                                            // The swatch carries the host's colour; the dot only its state.
                                            if (!viewModel.isMultiSelectMode) {
                                                IdentitySwatch(identityColor)
                                                Spacer(modifier = Modifier.width(8.dp))
                                            }
                                            StatusMark(state = dotState)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            // The name wraps rather than truncates; the credentials
                                            // (endpoint, sign-in method, jump host) sit under it, in
                                            // HostCredentialLines, so none of them competes for this line.
                                            Text(
                                                text = server.name,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = OmniFonts.ui,
                                                fontSize = 16.sp,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        IconButton(onClick = { selectedForActionSheet = server }, modifier = Modifier.testTag("server.actions.${server.id}")) {
                                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.actions))
                                        }
                                    }

                                    HostCredentialLines(
                                        server = server,
                                        profile = profiles.firstOrNull { it.id == server.authProfileId },
                                        modifier = Modifier.padding(bottom = 4.dp),
                                        leading = { TunnelRouteBadge(server.id, nameMaxWidth = Dp.Infinity) },
                                        trailing = { HostGroupAndTagBadges(server) },
                                        jumpHost = linkedJumpHost(viewModel, server),
                                    )

                                    // Latency, health score and the quick actions, on their own
                                    // line under the name/address instead of crowding the name.
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            val probed = viewModel.probedServerIds.containsKey(server.id)
                                            AutoRefreshMark(server.autoRefresh, Modifier.testTag("server.autoRefresh.${server.id}"))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = when {
                                                    server.status == "online" -> "${server.lastLatency}ms"
                                                    server.status == "connecting" && viewModel.tunnelDownReasons[server.id] == null -> "…"
                                                    // Not checked by itself: nothing is being waited for.
                                                    !server.autoRefresh && !probed -> ""
                                                    !probed -> "…"
                                                    else -> viewModel.offlineLabel(server.id)
                                                },
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            val healthScore = viewModel.currentHealthScore(server)
                                            val healthDescription = if (healthScore < 0) stringResource(R.string.health_unavailable_waiting) else stringResource(R.string.health_score_out_of_100, healthScore)
                                            val showHealthDetailsLabel = stringResource(R.string.show_health_details)
                                            Box(
                                                // One labelled button for assistive tech: the
                                                // score as its label (the child's own description
                                                // is cleared so it does not announce twice) and
                                                // the details dialog as its click action.
                                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .semantics(mergeDescendants = true) {
                                                        role = Role.Button
                                                        contentDescription = healthDescription
                                                    }
                                                    .clickable(role = Role.Button, onClickLabel = showHealthDetailsLabel) { scoreDialogServer = server },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                HealthScoreText(score = healthScore, modifier = Modifier.clearAndSetSemantics {})
                                            }
                                        }
                                        if (server.status == "online") {
                                            Row {
                                                IconButton(onClick = {
                                                    viewModel.selectedServerId = server.id
                                                    viewModel.connectTerminal()
                                                    if (viewModel.offlineConnectPromptServer == null) {
                                                        viewModel.navigateTo(Screen.Shell)
                                                    }
                                                }) {
                                                    Icon(Icons.Filled.Terminal, contentDescription = stringResource(R.string.open_terminal_console))
                                                }
                                                IconButton(onClick = {
                                                    viewModel.selectedServerId = server.id
                                                    viewModel.activeSftpTab = 1
                                                    viewModel.navigateTo(Screen.SFTP)
                                                }) {
                                                    Icon(Icons.Filled.FolderOpen, contentDescription = stringResource(R.string.open_host_files))
                                                }
                                            }
                                        }
                                    }

                                    // Host notes (if documented) — shown below the connection line.
                                    if (server.notes.isNotBlank()) {
                                        Text(
                                            text = server.notes,
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                        )
                                    }

                                    if (!server.autoRefresh) AutoRefreshOffLine(viewModel, server)

                                    // Online + auth OK → show real gauges (hardcoded values removed).
                                    // Online + auth FAILED → show the actual error, no fake metrics.
                                    if (server.status == "online" && server.authStatus == "failed") {
                                        // Host reachable but SSH failed: lead with the category
                                        // (login vs trust vs network), raw error underneath.
                                        Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                                            HostAuthFailedRow(
                                                message = stringResource(R.string.online, sshFailureSummary(server.authError)),
                                                retryLabel = stringResource(R.string.retry),
                                                detail = server.authError,
                                                onRetry = { viewModel.refreshServer(server.id) },
                                            )
                                        }
                                    } else if (server.status == "online" && liveMetrics == null) {
                                        Text(viewModel.metricsErrorsById[server.id] ?: "Waiting for verified metrics…", color = OmniTheme.status.muted, fontSize = 12.sp)
                                        OmniActionButton(label = stringResource(R.string.retry), onClick = { viewModel.refreshServer(server.id) }, small = true)
                                    } else if (server.status == "online") {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            val cpuPct = UsageShare.clamp(liveMetrics?.cpuPercent ?: 0f)
                                            val ramPct = UsageShare.clamp(liveMetrics?.memPercent ?: 0f)
                                            val diskPct = UsageShare.clamp(liveMetrics?.diskPercent ?: 0f)
                                            MetricBar(
                                                value = "${cpuPct.toInt()}%",
                                                label = "CPU",
                                                modifier = Modifier.weight(1f),
                                                color = usageLevelColor(cpuPct, OmniTheme.status, normal = MaterialTheme.colorScheme.onSurface),
                                                percent = cpuPct,
                                            )
                                            MetricBar(
                                                value = "${ramPct.toInt()}%",
                                                label = "RAM",
                                                modifier = Modifier.weight(1f),
                                                color = usageLevelColor(ramPct, OmniTheme.status, normal = MaterialTheme.colorScheme.onSurface),
                                                percent = ramPct,
                                            )
                                            MetricBar(
                                                value = "${diskPct.toInt()}%",
                                                label = "DISK",
                                                modifier = Modifier.weight(1f),
                                                color = usageLevelColor(diskPct, OmniTheme.status, normal = MaterialTheme.colorScheme.onSurface),
                                                percent = diskPct,
                                            )
                                            liveMetrics?.cpuTempC?.let { temperatureC ->
                                                MetricBar(
                                                    value = "${celsiusToDisplay(temperatureC, viewModel.measurementSystem).toInt()}${temperatureUnit(viewModel.measurementSystem)}",
                                                    label = stringResource(R.string.temp_2),
                                                    modifier = Modifier.weight(1f),
                                                    color = usageLevelColor(temperatureC, OmniTheme.status, normal = MaterialTheme.colorScheme.onSurface),
                                                    percent = temperatureC,
                                                )
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            StatusDot(if (server.authStatus == "ok") DotState.Online else DotState.Warning, size = 5.dp, contentDescription = "")
                                            Text(
                                                if (server.authStatus == "ok") stringResource(R.string.authenticated) else stringResource(R.string.online_ssh_not_verified_yet),
                                                color = if (server.authStatus == "ok") OmniTheme.status.ok else OmniTheme.status.warn,
                                                fontFamily = OmniFonts.mono, fontSize = 11.sp,
                                            )
                                            // Terminal/Files/Docker/Ping live as header icons and
                                            // action-sheet entries (Direction A host row), not buttons.
                                        }
                                    } else if (server.status != "connecting" && !server.autoRefresh) {
                                        // Auto refresh off: no error from checks the user turned off,
                                        // just the ways to reach it now.
                                        HostWakeNote(viewModel, server.id)
                                        HostStatusActions(Modifier.testTag("server.paused.${server.id}")) {
                                            HostWakeButton(viewModel, server, wolTargets, confirm)
                                            OmniActionButton(
                                                label = stringResource(R.string.ssh),
                                                onClick = {
                                                    viewModel.selectedServerId = server.id
                                                    viewModel.connectTerminal()
                                                    if (viewModel.offlineConnectPromptServer == null) viewModel.navigateTo(Screen.Shell)
                                                },
                                                small = true,
                                                modifier = Modifier.testTag("server.paused.ssh.${server.id}"),
                                            )
                                            OmniActionButton(
                                                label = stringResource(R.string.ping_2),
                                                onClick = {
                                                    dismissKeyboard()
                                                    viewModel.runHostCheck(server, HostCheck.Ping)
                                                },
                                                small = true,
                                            )
                                            OmniActionButton(
                                                label = stringResource(R.string.refresh),
                                                onClick = { viewModel.refreshServer(server.id) },
                                                small = true,
                                                modifier = Modifier.testTag("server.paused.refresh.${server.id}"),
                                            )
                                        }
                                    } else if (server.status == "connecting" || !viewModel.probedServerIds.containsKey(server.id)) {
                                        // Covers an explicit "connecting" state AND the window
                                        // after app start before the first probe has finished —
                                        // the DB says "offline" then only because of the startup
                                        // reset, which used to read as a false Offline. When the host
                                        // already carries a tunnel-down reason it stays shown: the
                                        // check is progress, not a different state, so it must not
                                        // hide why the host is offline while it runs.
                                        Column {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(hostCheckingText(viewModel, server.id), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            viewModel.tunnelDownReasons[server.id]?.let { tunnelDown ->
                                                TunnelDownNotice(tunnelDown, "server.tunnelDown.${server.id}") { viewModel.navigateTo(Screen.VpnTunnels) }
                                            }
                                        }
                                    } else {
                                        // Message on the full width, actions wrapping below it: at large
                                        // font sizes neither the text nor a button label is squeezed.
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            Column(modifier = Modifier.fillMaxWidth()) {
                                                HostWakeNote(viewModel, server.id)
                                                val tunnelDown = viewModel.tunnelDownReasons[server.id]
                                                if (tunnelDown != null) {
                                                    // The host was not tried: its tunnel carries nothing. Say why, and where to fix it.
                                                    TunnelDownNotice(tunnelDown, "server.tunnelDown.${server.id}") { viewModel.tunnelsPopupOpen = true }
                                                } else {
                                                Text(stringResource(R.string.automatic_ssh_check_failed), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = OmniTheme.status.error)
                                                Text(
                                                    stringResource(
                                                        R.string.automatic_ssh_check_failed_detail,
                                                        HostDisplay.host(server),
                                                        server.port,
                                                    ),
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                }
                                                viewModel.lastSeenAt[server.id]?.let { seenAt ->
                                                    Text(
                                                        ageText(R.string.last_seen_ago, R.string.last_seen_just_now, seenAt),
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                            HostStatusActions {
                                                HostWakeButton(viewModel, server, wolTargets, confirm, offerSetUp = viewModel.tunnelDownReasons[server.id] == null)
                                                OmniActionButton(
                                                    label = stringResource(R.string.ssh_anyway),
                                                    onClick = {
                                                        viewModel.selectedServerId = server.id
                                                        viewModel.connectTerminal()
                                                    },
                                                        small = true,
                                                )
                                                OmniActionButton(
                                                    label = stringResource(R.string.ping_2),
                                                    onClick = {
                                                        dismissKeyboard()
                                                        viewModel.runHostCheck(server, HostCheck.Ping)
                                                    },
                                                        small = true,
                                                )
                                                OmniActionButton(
                                                    label = stringResource(R.string.retry),
                                                    onClick = { viewModel.refreshServer(server.id) },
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
            }
        }

        scoreDialogServer?.let { s ->
            HealthBreakdownDialog(viewModel, s) { scoreDialogServer = null }
        }

        HostCheckDialog(viewModel)
        SystemSpecsDialog(viewModel)
        AttachTmuxDialog(viewModel)

        if (showAddSheet) {
            // Non-null only when the sheet was opened from a LAN scan result: seeds the address and
            // a suggested name, nothing else. Consumed on dismiss so reopening the sheet by hand
            // does not resurrect a stale scanned address.
            AddServerSheet(
                viewModel = viewModel,
                serverToEdit = null,
                prefillAddress = viewModel.pendingNewServerPrefill,
                onImportSshConfig = {
                    showAddSheet = false
                    viewModel.consumeNewServerPrefill()
                    pickSshConfig()
                },
            ) {
                showAddSheet = false
                viewModel.consumeNewServerPrefill()
            }
        }
        sshConfigFile?.let { file ->
            SshConfigImportDialog(viewModel, file) { sshConfigFile = null }
        }

        editingServer?.let { s ->
            AddServerSheet(viewModel = viewModel, serverToEdit = s) { editingServerId = null }
        }

        duplicatingFrom?.let { s ->
            AddServerSheet(viewModel = viewModel, serverToEdit = null, prefillFrom = s) { duplicatingFromId = null }
        }

        historyFor?.let { srv -> MetricHistoryDialog(viewModel, srv, getServerColor(srv)) { historyFor = null } }
        // Host ellipsis parameters selector actions drawer drawer
        selectedForActionSheet?.let { srv ->
            val close = { selectedForActionSheet = null }
            val unixShell = RemoteCommands.hasUnixShell(viewModel.knownOs(srv))
            val wolAction = hostWolMenuAction(srv, wolTargets)
            AlertDialog(
                onDismissRequest = close,
                title = { Text(srv.name, fontWeight = FontWeight.Bold) },
                text = {
                    val groups = listOf(
                        MenuGroup(null, listOf(
                            MenuAction(
                                label = stringResource(R.string.open_terminal_console),
                                testTag = "hosts.open_terminal",
                                onClick = {
                                    viewModel.selectedServerId = srv.id
                                    viewModel.connectTerminal()
                                    // If the offline warning gate fired, stay here: confirming it
                                    // navigates to the terminal itself.
                                    if (viewModel.offlineConnectPromptServer == null) viewModel.navigateTo(Screen.Shell)
                                },
                            ),
                            MenuAction(
                                label = stringResource(R.string.edit_server_configuration),
                                testTag = "hosts.edit",
                                onClick = { editingServerId = srv.id },
                            ),
                        )),
                        MenuGroup(R.string.action_group_view, listOf(
                            MenuAction(
                                label = stringResource(R.string.monitor_live_metrics),
                                onClick = {
                                    viewModel.selectedServerId = srv.id
                                    viewModel.navigateTo(Screen.Monitor)
                                },
                            ),
                            MenuAction(
                                label = stringResource(R.string.history),
                                testTag = "hosts.history",
                                onClick = { historyFor = srv },
                            ),
                            MenuAction(
                                label = stringResource(R.string.infrastructure_containers),
                                onClick = {
                                    viewModel.selectedServerId = srv.id
                                    viewModel.navigateTo(Screen.Infra)
                                },
                            ),
                            MenuAction(
                                label = stringResource(R.string.system_specs),
                                enabled = viewModel.isPickableHost(srv),
                                onClick = { viewModel.openSystemSpecs(srv) },
                            ),
                        )),
                        MenuGroup(R.string.connect, listOfNotNull(
                            if (unixShell) MenuAction(
                                label = stringResource(R.string.attach_existing_tmux),
                                testTag = "hosts.attach_tmux",
                                enabled = viewModel.isPickableHost(srv),
                                onClick = { viewModel.openAttachTmux(srv) },
                            ) else null,
                            MenuAction(
                                label = stringResource(if (wolAction is HostWolMenuAction.Wake) R.string.wake_wake_on_lan else R.string.set_up_wake_on_lan),
                                testTag = "hosts.wake_on_lan",
                                onClick = {
                                    when (wolAction) {
                                        is HostWolMenuAction.Wake -> confirmAndWake(confirm, viewModel, wolAction.target, context)
                                        HostWolMenuAction.SetUp -> viewModel.beginWolSetupForHost(srv)
                                    }
                                },
                            ),
                            if (unixShell) MenuAction(
                                label = stringResource(R.string.key_install_on_this_host),
                                testTag = "hosts.install_key",
                                onClick = { viewModel.openKeyInstall(serverId = srv.id) },
                            ) else null,
                        )),
                        MenuGroup(R.string.diagnose, listOf(
                            MenuAction(
                                label = stringResource(R.string.ping_from_this_device),
                                onClick = {
                                    dismissKeyboard()
                                    viewModel.runHostCheck(srv, HostCheck.Ping)
                                },
                            ),
                            MenuAction(
                                label = stringResource(R.string.traceroute_from_this_device),
                                onClick = {
                                    dismissKeyboard()
                                    viewModel.runHostCheck(srv, HostCheck.Traceroute)
                                },
                            ),
                        )),
                        MenuGroup(R.string.action_group_manage, listOf(
                            // Off: OmniTerm leaves this host alone (no polling, alert checks, schedules or
                            // reconnects) until the user reaches it; for a host known to be off.
                            MenuAction(
                                label = stringResource(if (srv.autoRefresh) R.string.auto_refresh_turn_off else R.string.auto_refresh_turn_on),
                                testTag = "hosts.auto_refresh",
                                onClick = { viewModel.setAutoRefresh(srv.id, !srv.autoRefresh) },
                            ),
                            MenuAction(
                                label = stringResource(R.string.copy_ssh_command),
                                onClick = { viewModel.copySshCommand(srv, copyWithConfirmation) },
                            ),
                            MenuAction(
                                label = stringResource(R.string.pin_to_home_screen),
                                onClick = { ShortcutHelper.pinServerShortcut(context, srv) },
                            ),
                            MenuAction(
                                label = stringResource(R.string.duplicate_host_reuse_credentials),
                                // Opens a new-host draft from this host's non-secret fields, never its passwords.
                                // Nothing is saved until the user confirms.
                                onClick = { duplicatingFromId = srv.id },
                            ),
                        )),
                        MenuGroup(R.string.action_group_remove, listOf(
                            MenuAction(
                                label = stringResource(R.string.delete_server_host_connection),
                                testTag = "hosts.delete",
                                destructive = true,
                                onClick = {
                                    askToDeleteHosts(
                                        setOf(srv.id),
                                        title = confirm.str(R.string.delete_2, srv.name),
                                        lead = confirm.str(R.string.remove_this_host_connection_and_its),
                                        tmuxOne = R.string.also_end_its_tmux_session_on_the_server,
                                        tmuxMany = R.string.also_end_its_tmux_sessions_on_the_server,
                                    ) { endTmux -> viewModel.deleteServer(srv, endTmuxSessions = endTmux) }
                                },
                            ),
                        )),
                    )
                    Column(Modifier.heightIn(max = 480.dp).verticalScrollWithIndicators(rememberScrollState())) {
                        ActionMenuItems(groups, close)
                    }
                },
                confirmButton = {
                    TextButton(onClick = close) { Text(stringResource(R.string.dismiss)) }
                }
            )
        }

        if (showBulkGroupDialog) {
            val existingGroups = (listOf("Default") + srvList.mapNotNull { it.groupName?.takeIf { g -> g.isNotBlank() } }).distinct()
            var groupMenuOpen by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { showBulkGroupDialog = false },
                title = { Text(stringResource(R.string.assign_group)) },
                text = {
                    OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(pluralStringResource(R.plurals.selected_server_s_will_be_moved, viewModel.selectedServerIdsForBulk.size, viewModel.selectedServerIdsForBulk.size))
                        Box {
                            OutlinedTextField(
                                value = bulkGroupName,
                                onValueChange = { bulkGroupName = it },
                                label = { Text(stringResource(R.string.group_name)) },
                                singleLine = true,
                                trailingIcon = {
                                    IconButton(onClick = { groupMenuOpen = true }) {
                                        Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.pick_existing_group))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OverflowDropdownMenu(expanded = groupMenuOpen, onDismissRequest = { groupMenuOpen = false }) {
                                existingGroups.forEach { g ->
                                    DropdownMenuItem(text = { Text(g) }, onClick = { bulkGroupName = g; groupMenuOpen = false })
                                }
                            }
                        }
                        Text(stringResource(R.string.pick_an_existing_group_or_type), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            // Piecemeal N6: only close on a started assign. A refusal (another
                            // bulk edit running) or an empty selection keeps this dialog open
                            // and surfaces via the host-edit notice toast — never a silent no-op.
                            if (viewModel.assignGroupToBulk(bulkGroupName)) {
                                showBulkGroupDialog = false
                                bulkGroupName = ""
                            }
                        }
                    ) { Text(stringResource(R.string.apply)) }
                },
                dismissButton = {
                    TextButton(onClick = { showBulkGroupDialog = false }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }

        // Bulk edit (owner, 2026-12-12): the editor's settings for a whole selection, except
        // the per-host identity (name, address, port, username) and typed secrets. Every
        // field starts at "don't change"; only what the user sets is applied.
        if (viewModel.bulkEditDialogOpen) {
            val bulkKeys by viewModel.keys.collectAsStateWithLifecycle()
            val bulkProfiles by viewModel.profiles.collectAsStateWithLifecycle()
            val savedTunnels by viewModel.tunnels.collectAsStateWithLifecycle()
            val accessHostnames by viewModel.accessHostnames.collectAsStateWithLifecycle()
            val bulkHosts by viewModel.servers.collectAsStateWithLifecycle()
            val withheldTunnels = tunnelsNotForAll(savedTunnels, accessHostnames, bulkHosts.filter { it.id in viewModel.selectedServerIdsForBulk }, bulkHosts)
            val bulkTunnels = savedTunnels - withheldTunnels.toSet()
            val draft = checkNotNull(viewModel.bulkEditDrafts.current) { "the bulk-edit dialog is open without its draft" }
            // Hosts that go through a selected jump host and would stop reaching it through their Access tunnel.
            var bulkCutOff by remember { mutableStateOf<List<ServerEntity>>(emptyList()) }
            var groupText by draft.groupTextState
            var tagsText by draft.tagsTextState
            var colorTouched by draft.colorTouchedState
            var colorChoice by draft.colorChoiceState
            var credentialProfileId by draft.credentialProfileIdState
            var credentialKeyAlias by draft.credentialKeyAliasState
            var tunnelTouched by draft.tunnelTouchedState
            var tunnelChoice by draft.tunnelChoiceState
            var keepAliveChoice by draft.keepAliveChoiceState
            var inFleetChoice by draft.inFleetChoiceState
            var autoRefreshChoice by draft.autoRefreshChoiceState
            var persistentChoice by draft.persistentChoiceState
            var compressionChoice by draft.compressionChoiceState
            var agentForwardingChoice by draft.agentForwardingChoiceState
            var notesText by draft.notesTextState
            val editDirty = draft.isDirty()
            val confirm = rememberVmConfirm(viewModel, "bulk.edit")
            ConfirmHost(confirm)
            val discardSubject = stringResource(R.string.discard_subject_bulk_edit)
            fun attemptDismiss() {
                if (viewModel.bulkEditRunning) {
                    viewModel.cancelBulkEdit()
                    viewModel.closeBulkEditDialog()
                } else if (editDirty) {
                    confirm.askDiscardUnsavedEdits(discardSubject) { viewModel.closeBulkEditDialog() }
                } else {
                    viewModel.closeBulkEditDialog()
                }
            }
            fun bulkEditOf() = BulkHostEdit(
                groupName = groupText.takeIf { it.isNotBlank() },
                serverColor = if (colorTouched) colorChoice else null,
                addTags = tagsText,
                credentialProfileId = credentialProfileId,
                credentialKeyAlias = credentialKeyAlias,
                tunnelTouched = tunnelTouched,
                tunnelId = tunnelChoice,
                keepAlive = keepAliveChoice,
                notes = notesText.takeIf { it.isNotBlank() },
                inFleet = inFleetChoice,
                autoRefresh = autoRefreshChoice,
                persistentSession = persistentChoice,
                compression = compressionChoice,
                agentForwarding = agentForwardingChoice,
            )
            fun applyBulkEdit() {
                viewModel.applyBulkEditToSelected(bulkEditOf(), onFinished = { viewModel.closeBulkEditDialog() })
            }
            AlertDialog(
                onDismissRequest = { attemptDismiss() },
                title = { Text(stringResource(R.string.bulk_edit_title)) },
                text = {
                    Column(
                        modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(stringResource(R.string.servers_selected, viewModel.selectedServerIdsForBulk.size))
                        if (viewModel.bulkEditRunning) {
                            // The dialog stays open while the edit applies: progress is visible
                            // and Cancel (below) stops the run instead of abandoning it.
                            val fraction = if (viewModel.bulkEditTotal > 0) {
                                viewModel.bulkEditDone.toFloat() / viewModel.bulkEditTotal
                            } else 0f
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth().testTag("bulk.editProgress"),
                            )
                            Text(stringResource(R.string.bulk_edit_applying, viewModel.bulkEditDone, viewModel.bulkEditTotal))
                        }
                        viewModel.bulkEditRefusedMessage?.let { refused ->
                            Text(refused, color = OmniTheme.status.error, fontSize = 12.sp)
                        }
                        OutlinedTextField(
                            value = groupText,
                            onValueChange = { groupText = it },
                            label = { Text(stringResource(R.string.group_name)) },
                            supportingText = { Text(stringResource(R.string.bulk_group_blank_help)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("bulk.group"),
                        )
                        OutlinedTextField(
                            value = tagsText,
                            onValueChange = { tagsText = it },
                            label = { Text(stringResource(R.string.bulk_add_tags)) },
                            supportingText = { Text(stringResource(R.string.bulk_add_tags_help)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("bulk.tags"),
                        )
                        Text(stringResource(R.string.accent_color), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !colorTouched,
                                onClick = { colorTouched = false },
                                label = { Text(stringResource(R.string.bulk_edit_dont_change)) },
                                modifier = Modifier.testTag("bulk.color.keep"),
                            )
                            FilterChip(
                                selected = colorTouched,
                                onClick = { colorTouched = true },
                                label = { Text(stringResource(R.string.bulk_edit_change)) },
                                modifier = Modifier.testTag("bulk.color.change"),
                            )
                        }
                        if (colorTouched) {
                            HostColorPicker(selectedColor = colorChoice, onColorSelected = { colorChoice = it })
                        }
                        Text(stringResource(R.string.credentials), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                                .selectable(
                                    selected = credentialProfileId == null && credentialKeyAlias == null,
                                    role = Role.RadioButton,
                                ) { credentialProfileId = null; credentialKeyAlias = null }
                                .padding(vertical = 4.dp),
                        ) {
                            RadioButton(
                                selected = credentialProfileId == null && credentialKeyAlias == null,
                                onClick = null,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.bulk_edit_dont_change))
                        }
                        if (bulkProfiles.isNotEmpty()) {
                            Text(stringResource(R.string.select_credentials_profile))
                            OverflowLazyColumn(modifier = Modifier.height(100.dp)) {
                                items(bulkProfiles) { profile ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                            .selectable(
                                                selected = credentialProfileId == profile.id,
                                                role = Role.RadioButton,
                                            ) { credentialProfileId = profile.id; credentialKeyAlias = null }
                                            .padding(vertical = 4.dp),
                                    ) {
                                        RadioButton(
                                            selected = credentialProfileId == profile.id,
                                            onClick = null,
                                            modifier = Modifier.clearAndSetSemantics {},
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column {
                                            Text(profile.profileName)
                                            Text(stringResource(R.string.user, profile.username), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                        if (bulkKeys.isNotEmpty()) {
                            Text(stringResource(R.string.select_keypair_alias))
                            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                bulkKeys.forEach { key ->
                                    ElevatedFilterChip(
                                        selected = credentialKeyAlias == key.alias,
                                        onClick = { credentialKeyAlias = key.alias; credentialProfileId = null },
                                        label = { Text(key.alias) },
                                    )
                                }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !tunnelTouched,
                                onClick = { tunnelTouched = false },
                                label = { Text(stringResource(R.string.bulk_edit_dont_change)) },
                                modifier = Modifier.testTag("bulk.tunnel.keep"),
                            )
                            FilterChip(
                                selected = tunnelTouched,
                                onClick = { tunnelTouched = true },
                                label = { Text(stringResource(R.string.bulk_edit_change)) },
                                modifier = Modifier.testTag("bulk.tunnel.change"),
                            )
                        }
                        if (tunnelTouched) {
                            VpnTunnelPicker(
                                tunnels = bulkTunnels,
                                selected = tunnelChoice,
                                onSelect = { tunnelChoice = it },
                                tunnelHost = "",
                                onTunnelHostChange = {},
                                tagPrefix = "bulk",
                                showTunnelHost = false,
                                noneSetUp = savedTunnels.isEmpty(),
                            )
                            if (withheldTunnels.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.bulk_tunnel_access_withheld, withheldTunnels.joinToString(", ") { it.name }),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("bulk.tunnel.withheld"),
                                )
                            }
                            Text(stringResource(R.string.bulk_tunnel_note), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(stringResource(R.string.keep_alive_interval))
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(
                                selected = keepAliveChoice == null,
                                onClick = { keepAliveChoice = null },
                                label = { Text(stringResource(R.string.bulk_edit_dont_change)) },
                            )
                            listOf(10, 20, 30, 60, 120).forEach { seconds ->
                                FilterChip(
                                    selected = keepAliveChoice == seconds,
                                    onClick = { keepAliveChoice = seconds },
                                    label = { Text("${seconds}s") },
                                )
                            }
                        }
                        BulkTriStateRow(
                            stringResource(R.string.server_in_fleet),
                            stringResource(R.string.server_in_fleet_detail),
                            inFleetChoice,
                        ) { inFleetChoice = it }
                        BulkTriStateRow(
                            stringResource(R.string.server_auto_refresh),
                            stringResource(R.string.server_auto_refresh_detail),
                            autoRefreshChoice,
                        ) { autoRefreshChoice = it }
                        BulkTriStateRow(
                            stringResource(R.string.persistent_session_tmux),
                            stringResource(R.string.runs_shells_inside_tmux_so_a),
                            persistentChoice,
                        ) { persistentChoice = it }
                        BulkTriStateRow(
                            stringResource(R.string.use_ssh_payload_compression),
                            null,
                            compressionChoice,
                        ) { compressionChoice = it }
                        BulkTriStateRow(
                            stringResource(R.string.forward_ssh_agent_ssh_a),
                            stringResource(R.string.lets_onward_ssh_hops_from_this),
                            agentForwardingChoice,
                        ) { agentForwardingChoice = it }
                        OutlinedTextField(
                            value = notesText,
                            onValueChange = { notesText = it },
                            label = { Text(stringResource(R.string.server_notes)) },
                            supportingText = { Text(stringResource(R.string.bulk_notes_blank_help)) },
                            modifier = Modifier.fillMaxWidth().testTag("bulk.notes"),
                            minLines = 2,
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = editDirty && viewModel.selectedServerIdsForBulk.isNotEmpty() && !viewModel.bulkEditRunning,
                        onClick = {
                            val edit = bulkEditOf()
                            val after = bulkHosts.map { if (it.id in viewModel.selectedServerIdsForBulk) edit.applyTo(it) else it }
                            val cutOff = cutOffHosts(
                                after.filter { it.id in viewModel.selectedServerIdsForBulk },
                                bulkHosts,
                                accessHostnames.orEmpty(),
                            )
                            if (cutOff.isEmpty()) applyBulkEdit() else bulkCutOff = cutOff
                            // The dialog stays open with progress while the run applies; it
                            // closes from onFinished (all saved or some skipped — the skipped
                            // report dialog follows), or from Cancel below.
                        },
                        modifier = Modifier.testTag("bulk.apply"),
                    ) { Text(viewModel.selectedServerIdsForBulk.size.let { pluralStringResource(R.plurals.bulk_edit_apply, it, it) }) }
                },
                dismissButton = {
                    TextButton(onClick = { attemptDismiss() }) { Text(stringResource(R.string.cancel)) }
                },
            )
            if (bulkCutOff.isNotEmpty()) {
                JumpCutOffDialog(
                    hosts = bulkCutOff,
                    tagPrefix = "bulk",
                    onDismiss = { bulkCutOff = emptyList() },
                    onSaveAnyway = {
                        bulkCutOff = emptyList()
                        applyBulkEdit()
                    },
                )
            }
        }

        val bulkEditSkipped = viewModel.bulkEditSkippedNames
        if (bulkEditSkipped.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { viewModel.bulkEditSkippedNames = emptyList() },
                title = { Text(stringResource(R.string.bulk_edit_skipped_title)) },
                text = { Text(stringResource(R.string.bulk_edit_skipped_body, bulkEditSkipped.joinToString(", ")), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
                confirmButton = {
                    TextButton(onClick = { viewModel.bulkEditSkippedNames = emptyList() }) {
                        Text(stringResource(R.string.ok))
                    }
                },
            )
        }

        if (viewModel.bulkTestRunning || viewModel.bulkTestResults.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { viewModel.dismissBulkTestResults() },
                title = { Text(stringResource(R.string.bulk_test_title)) },
                text = {
                    Column(
                        modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        viewModel.bulkTestResults.forEach { result ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (result.error == null) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = OmniTheme.status.ok,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = null,
                                        tint = OmniTheme.status.error,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(result.serverName)
                                    if (result.error != null) {
                                        Text(result.error, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        if (viewModel.bulkTestRunning) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(
                                        R.string.bulk_test_testing,
                                        viewModel.bulkTestResults.size,
                                        viewModel.bulkTestTotal,
                                    ),
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.bulk_test_trust_note),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.dismissBulkTestResults() }) {
                        Text(stringResource(R.string.close))
                    }
                },
            )
        }

        if (showServerFilter) {
            AlertDialog(
                onDismissRequest = { showServerFilter = false },
                title = { Text(stringResource(R.string.servers_filter_title)) },
                text = {
                    Column(
                        modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = viewModel.serverSearchText,
                            onValueChange = { viewModel.serverSearchText = it },
                            // Search covers name, address, group and tags (hostMatchesSearch).
                            placeholder = { Text(stringResource(R.string.servers_search_placeholder)) },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.search)) },
                            trailingIcon = {
                                if (viewModel.serverSearchText.isNotEmpty()) {
                                    IconButton(onClick = { viewModel.serverSearchText = "" }) {
                                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear))
                                    }
                                }
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("servers.filter.search"),
                            shape = RoundedCornerShape(8.dp),
                            colors = omniTextFieldColors(),
                        )
                        Text(stringResource(R.string.servers_filter_status), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            statusChips.forEach { (value, label, count) ->
                                FilterChip(
                                    selected = viewModel.serversStatusChip == value,
                                    onClick = { viewModel.serversStatusChip = value },
                                    label = { Text("$label ($count)") },
                                    modifier = Modifier.testTag("servers.filter.status.$value"),
                                )
                            }
                        }
                        if (distinctGroups.isNotEmpty()) {
                            Text(stringResource(R.string.groups), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                distinctGroups.forEach { group ->
                                    val picked = group in viewModel.selectedGroupChips
                                    ElevatedFilterChip(
                                        selected = picked,
                                        onClick = {
                                            viewModel.selectedGroupChips = if (picked) {
                                                viewModel.selectedGroupChips - group
                                            } else {
                                                viewModel.selectedGroupChips + group
                                            }
                                        },
                                        label = { Text("$group (${srvList.count { it.groupName == group }})") },
                                        modifier = Modifier.testTag("servers.filter.group.$group"),
                                    )
                                }
                            }
                        }
                        Text(stringResource(R.string.tags), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        if (distinctTags.isEmpty()) {
                            Text(stringResource(R.string.broadcast_no_tags), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                distinctTags.forEach { tag ->
                                    val picked = viewModel.selectedTagChips.any { it.equals(tag, ignoreCase = true) }
                                    ElevatedFilterChip(
                                        selected = picked,
                                        onClick = {
                                            viewModel.selectedTagChips = if (picked) {
                                                viewModel.selectedTagChips.filterNot { it.equals(tag, ignoreCase = true) }.toSet()
                                            } else {
                                                viewModel.selectedTagChips + tag
                                            }
                                        },
                                        label = { Text("$tag (${srvList.count { HostTags.has(it, tag) }})") },
                                        modifier = Modifier.testTag("servers.filter.tag.$tag"),
                                    )
                                }
                            }
                            if (viewModel.selectedTagChips.size > 1) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(stringResource(R.string.broadcast_tags_match), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FilterChip(
                                        selected = !viewModel.serversTagsMatchAll,
                                        onClick = { viewModel.serversTagsMatchAll = false },
                                        label = { Text(stringResource(R.string.broadcast_tags_any)) },
                                        modifier = Modifier.testTag("servers.filter.tags.any"),
                                    )
                                    FilterChip(
                                        selected = viewModel.serversTagsMatchAll,
                                        onClick = { viewModel.serversTagsMatchAll = true },
                                        label = { Text(stringResource(R.string.broadcast_tags_all)) },
                                        modifier = Modifier.testTag("servers.filter.tags.all"),
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showServerFilter = false }) { Text(stringResource(R.string.done)) }
                },
                dismissButton = {
                    TextButton(
                        onClick = { viewModel.clearServerFilters() },
                        modifier = Modifier.testTag("servers.filter.clear_all.dialog"),
                    ) { Text(stringResource(R.string.clear)) }
                },
            )
        }
    }
}

/**
 * One-line human classification of an SSH failure, so the hosts list can say WHAT went wrong
 * (login vs trust vs network) instead of a bare "Authentication failed". The raw error stays
 * visible underneath for diagnosis.
 */
internal fun sshFailureSummary(err: String?): String = when {
    err == null -> "SSH failed"
    err.contains("hostkey", true) || err.contains("host key", true) ||
        err.contains("UnknownHostKey", true) || err.contains("reject", true) -> "Host key not trusted"
    err.contains("auth", true) -> "Login failed"
    err.contains("timeout", true) || err.contains("timed out", true) -> "SSH timed out"
    err.contains("refused", true) -> "SSH connection refused"
    else -> "SSH error"
}

/**
 * Password input for the server editor that never displays a stored secret. When a value is
 * already saved ([hasStored]) and nothing has been typed, it explains that leaving the field
 * blank keeps the saved value and offers Forget to remove it on save — so the reveal toggle
 * can only ever expose text typed in this session.
 */
@Composable
private fun StoredSecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    hasStored: Boolean,
    forgetStored: Boolean,
    onForgetStoredChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    storedUnreadable: Boolean = false,
) {
    Column(modifier) {
        OmniPasswordField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            modifier = Modifier.fillMaxWidth(),
        )
        if (storedUnreadable && value.isEmpty()) {
            // The stored secret exists but this phone can no longer decrypt it: it reads blank
            // like "no password saved", so say plainly that blank does NOT keep a usable saved
            // password here — typing one again is the way back.
            Text(
                stringResource(R.string.stored_password_unreadable_retype),
                fontSize = 11.sp,
                color = OmniTheme.status.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (hasStored && value.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (forgetStored) stringResource(R.string.saved_password_will_be_removed_when)
                    else stringResource(R.string.a_password_is_saved_never_shown),
                    fontSize = 11.sp,
                    color = if (forgetStored) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onForgetStoredChange(!forgetStored) }) {
                    Text(if (forgetStored) stringResource(R.string.keep) else stringResource(R.string.forget), fontSize = 11.sp)
                }
            }
        }
    }
}

// Bottom sheet simulation layout component that allows connection/credential wizard splits
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddServerSheet(
    viewModel: AppViewModel,
    serverToEdit: ServerEntity?,
    // When set (and serverToEdit is null), this is a DUPLICATE: the form pre-fills the non-secret
    // fields from [prefillFrom] — the source's passwords are deliberately NOT loaded (they must be
    // retyped, so the reveal toggle can never expose a stored secret) — but the sheet stays in
    // add-mode. Nothing is written until the user saves, the save goes through addServer() as a
    // brand-new independent host, and the first-connect host-key trust gate is enforced
    // (testedOkSignature starts null) exactly like any new host. This guarantees the copy shares
    // no live state with its source.
    prefillFrom: ServerEntity? = null,
    // Address-only seed from a LAN scan result. Unlike [prefillFrom] this is NOT a host to copy —
    // it carries no credentials and no saved row, so the sheet stays an ordinary add form and every
    // validation and trust gate applies unchanged.
    prefillAddress: AppViewModel.NewServerPrefill? = null,
    // Offered on a blank new host only: picks an ssh_config file to import hosts from instead.
    onImportSshConfig: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val dismissKeyboard = rememberDismissKeyboard()
    var activeTab by rememberSaveable { mutableStateOf(0) } // 0: Connect, 1: Auth, 2: Adv

    // Source for pre-filling non-secret fields: the edited host, else a duplicate's source, else none.
    val src = serverToEdit ?: prefillFrom
    val isDuplicate = serverToEdit == null && prefillFrom != null

    // Form parameter captures. Non-secret fields are rememberSaveable, so a rotation or process
    // death keeps the form instead of silently discarding it. Passwords below stay plain
    // remember on purpose: saved instance state is persisted to disk, so a secret must never be
    // put in it (the same reason testedOkSignature, which contains the secrets, is not saveable).
    var name by rememberSaveable {
        mutableStateOf(
            when {
                isDuplicate -> "${src?.name} copy"
                src != null -> src.name
                else -> prefillAddress?.suggestedName ?: ""
            },
        )
    }
    var host by rememberSaveable { mutableStateOf(src?.host ?: prefillAddress?.host ?: "") }
    var port by rememberSaveable { mutableStateOf((src?.port ?: prefillAddress?.port ?: 22).toString()) }
    var user by rememberSaveable { mutableStateOf(src?.username ?: prefillAddress?.username ?: "") }
    var group by rememberSaveable { mutableStateOf(src?.groupName ?: "Default") }
    var tags by rememberSaveable { mutableStateOf(src?.tags.orEmpty()) }
    var inFleet by rememberSaveable { mutableStateOf(src?.inFleet ?: true) }
    var autoRefresh by rememberSaveable { mutableStateOf(src?.autoRefresh ?: true) }
    var serverColor by rememberSaveable { mutableStateOf(OmniColors.hostColorName(src?.serverColor ?: "Default")) }

    // Existing group labels (so a typo can't silently fork a new label).
    val allServers by viewModel.servers.collectAsStateWithLifecycle()
    val existingGroups = remember(allServers) {
        (listOf("Default") + allServers.mapNotNull { it.groupName }).distinct()
    }
    val existingTags = remember(allServers) { HostTags.all(allServers) }
    // Saved hosts offered as a jump/proxy host: never the host being edited (it cannot jump to
    // itself), nor one whose own jump hosts lead back to it (a loop).
    val proxyHostCandidates = remember(allServers, serverToEdit?.id) {
        val byId = allServers.associateBy { it.id }
        allServers.filter { candidate ->
            candidate.id != serverToEdit?.id && (
                serverToEdit == null ||
                    com.jetsetslow.omniterm.data.JumpHostLinks.loopProblem(serverToEdit.id, serverToEdit.name, candidate.id) { byId[it] } == null
                )
        }
    }

    // Auth vars
    var authType by rememberSaveable { mutableStateOf(src?.authType ?: "password") } // password, key, profile
    // Stored secrets are never loaded back into the form: an empty field on an EDIT means "keep the
    // saved value" (or "remove it" when the matching forget* flag is set), keeping saved passwords
    // out of the UI, and effectivePassword() falls back only to serverToEdit. A DUPLICATE therefore
    // starts with blank secret fields (there is no row to fall back to) and the source's passwords
    // are never loaded here, so its reveal toggle cannot expose them; the user retypes what the
    // copy needs. Secrets stay plain remember: never saveable (see above).
    var password by remember { mutableStateOf("") }
    var forgetPassword by rememberSaveable { mutableStateOf(false) }
    var selectedKey by rememberSaveable { mutableStateOf(src?.authKeyAlias ?: "") }
    var selectedProfileId by rememberSaveable { mutableStateOf<Int?>(src?.authProfileId) }
    var saveProfile by rememberSaveable { mutableStateOf(false) }
    val hasStoredPassword = !serverToEdit?.authPassword.isNullOrEmpty()
    val storedPasswordUnreadable = serverToEdit?.authPasswordUnreadable == true

    // Advanced vars
    var notes by rememberSaveable { mutableStateOf(src?.notes ?: "") }
    var keepAlive by rememberSaveable { mutableStateOf(src?.keepAlive?.toString() ?: "30") }
    var compression by rememberSaveable { mutableStateOf(src?.sshCompression ?: false) }
    var persistentSession by rememberSaveable { mutableStateOf(src?.persistentSession ?: false) }
    // Untouched, a host keeps following Settings' default (its stored null); only a toggle writes a choice.
    var tmuxControlMode by rememberSaveable {
        mutableStateOf(src?.let { viewModel.tmuxControlModeFor(it) } ?: viewModel.tmuxControlMode)
    }
    var tmuxControlModeTouched by rememberSaveable { mutableStateOf(false) }
    var agentForwarding by rememberSaveable { mutableStateOf(src?.agentForwarding ?: false) }
    var sudoPassword by remember { mutableStateOf("") }
    var forgetSudoPassword by rememberSaveable { mutableStateOf(false) }
    val hasStoredSudoPassword = !serverToEdit?.sudoPassword.isNullOrEmpty()
    var proxyType by rememberSaveable { mutableStateOf(src?.proxyType ?: "none") }
    var proxyHost by rememberSaveable { mutableStateOf(src?.proxyHost ?: "") }
    var proxyPort by rememberSaveable { mutableStateOf(src?.proxyPort?.takeIf { it > 0 }?.toString() ?: "") }
    var proxyUser by rememberSaveable { mutableStateOf(src?.proxyUser ?: "") }
    var proxyPassword by remember { mutableStateOf("") }
    var forgetProxyPassword by rememberSaveable { mutableStateOf(false) }
    val hasStoredProxyPassword = !serverToEdit?.proxyPassword.isNullOrEmpty()
    var proxyKeyAlias by rememberSaveable { mutableStateOf(src?.proxyKeyAlias ?: "") }
    // The saved host this one jumps through (a duplicate keeps its source's link); null = manual fields.
    var jumpHostId by rememberSaveable { mutableStateOf(src?.let { com.jetsetslow.omniterm.data.JumpHostLinks.linkedId(it) }) }
    var showGenerateKeyForHost by remember { mutableStateOf(false) }
    var showImportKeyForHost by remember { mutableStateOf(false) }
    var showGenerateJumpKey by remember { mutableStateOf(false) }
    var showImportJumpKey by remember { mutableStateOf(false) }
    var showCreateProfileForHost by remember { mutableStateOf(false) }
    var generatedForHost by remember { mutableStateOf<GeneratedKey?>(null) }
    var tunnelId by rememberSaveable { mutableStateOf(src?.tunnelId ?: prefillAddress?.tunnelId) }
    var tunnelHost by rememberSaveable { mutableStateOf(src?.tunnelHost ?: prefillAddress?.tunnelHost ?: "") }

    var errorText by remember { mutableStateOf<String?>(null) }
    var savingServer by remember { mutableStateOf(false) }
    var testingConnection by remember { mutableStateOf(false) }
    var testResultError by remember { mutableStateOf<String?>(null) }
    var testResultOk by remember { mutableStateOf(false) }
    var confirmDuplicateHost by remember { mutableStateOf<ServerEntity?>(null) }
    var confirmUnverifiedSave by remember { mutableStateOf(false) }
    // Hosts that go through this one and would stop reaching it through their Access tunnel.
    var jumpCutOff by remember { mutableStateOf<List<ServerEntity>>(emptyList()) }
    val coroutineScope = rememberSafeCoroutineScope("AppUi")

    DisposableEffect(Unit) {
        onDispose {
            password = ""
            sudoPassword = ""
            proxyPassword = ""
        }
    }

    val savedKeys by viewModel.keys.collectAsStateWithLifecycle()
    val savedProfiles by viewModel.profiles.collectAsStateWithLifecycle()
    // Collected here, outside the dialog: the dialog's window has a lifecycle of its own.
    val savedTunnels by viewModel.tunnels.collectAsStateWithLifecycle()
    val accessHostnames by viewModel.accessHostnames.collectAsStateWithLifecycle()

    // Resolve what each secret should be on save: typed text wins, otherwise the stored value is
    // kept unless the user asked to forget it. Also used by Test Connection so a blank field
    // (= keep saved) still tests with the real credential.
    fun effectivePassword() = when {
        password.isNotEmpty() -> password
        forgetPassword -> ""
        else -> serverToEdit?.authPassword ?: ""
    }
    fun effectiveSudoPassword() = when {
        sudoPassword.isNotEmpty() -> sudoPassword
        forgetSudoPassword -> ""
        else -> serverToEdit?.sudoPassword ?: ""
    }
    fun effectiveProxyPassword() = when {
        proxyPassword.isNotEmpty() -> proxyPassword
        forgetProxyPassword -> ""
        else -> serverToEdit?.proxyPassword ?: ""
    }

    // The linked jump host, when the proxy is an SSH jump through a saved host.
    fun linkedJump(): Int? = jumpHostId?.takeIf { proxyType == "ssh" }

    // A saved host's address, port and sign-in user into the proxy fields (never its password).
    fun fillJumpFields(fields: com.jetsetslow.omniterm.data.JumpHostFields) {
        proxyHost = fields.host
        proxyPort = fields.port.toString()
        proxyUser = fields.username
    }

    // Fingerprint of every connection-relevant field. Saving requires a successful Test
    // Connection for the CURRENT fingerprint so the first-connect host key approval can never
    // be skipped; editing cosmetic fields (name, group, colour, notes) never forces a retest,
    // and an existing host's stored config counts as already tested.
    fun connectionSignature() = listOf(
        host.trim(), port, user, authType, effectivePassword(), selectedKey,
        selectedProfileId?.toString() ?: "", proxyType, proxyHost.trim(), proxyPort, proxyUser,
        effectiveProxyPassword(), proxyKeyAlias, tunnelId?.toString() ?: "", tunnelHost.trim(),
        linkedJump()?.toString() ?: "",
    ).joinToString("\u0000")
    // Plain remember, never saveable: the signature contains the effective passwords.
    var testedOkSignature by remember {
        mutableStateOf(if (serverToEdit != null) connectionSignature() else null)
    }

    // Every problem in the draft, by tab: Save and the tabs run this one check. A tab's problems
    // show once the user has left it, and every tab's once Save was pressed.
    // A linked jump host is dialled, so checked and shown, at its own saved address, not the copy
    // kept beside the link, or at its address through the tunnel when it is on the one picked here.
    val linkedJumpRow = linkedJump()?.let { id -> allServers.firstOrNull { it.id == id } }
    val jumpAddress = linkedJumpRow?.host ?: proxyHost
    val firstHop = TunnelRules.firstHop(proxyType, proxyHost, host, tunnelHost, linkedJumpRow?.let { JumpHostLinks.addressFrom(it, tunnelId) })
    val problems = hostDraftProblems(
        name, host, port, user, authType, selectedProfileId, selectedKey, proxyType,
        jumpAddress, linkedJumpRow?.port?.toString() ?: proxyPort,
        accessProblem = accessProblem(accessHostnames?.get(tunnelId), host, tunnelHost, TunnelPickerText.HOST, firstHop.viaHop),
    )
    var checkedTabs by remember { mutableStateOf(emptySet<Int>()) }
    // Why Test could not run; it goes once the problem is fixed.
    var testRefusal by remember { mutableStateOf<UiText?>(null) }
    val testOkText = stringResource(R.string.editor_test_ok)
    val testResultText = testResultError?.let { stringResource(R.string.editor_test_failed, it) } ?: testOkText.takeIf { testResultOk }
    val shownTestResult = testRefusal?.takeIf { refusal -> problems.any { it.message == refusal } }?.resolve() ?: testResultText
    val hasChanges = rememberEditorChanges {
        listOf(
            name, host, port, user, group, tags, serverColor, authType, password, forgetPassword, selectedKey,
            selectedProfileId, saveProfile, notes, keepAlive, compression, persistentSession, tmuxControlMode,
            tmuxControlModeTouched, agentForwarding,
            sudoPassword, forgetSudoPassword, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword,
            forgetProxyPassword, proxyKeyAlias, tunnelId, tunnelHost, jumpHostId,
        )
    }

    fun goToTab(tab: Int) {
        checkedTabs = checkedTabs + activeTab
        errorText = null
        activeTab = tab
    }

    // A REAL SSH connection and credential test (not just a TCP ping) of the draft as it stands, from any tab.
    fun testDraft() {
        problems.firstOrNull { it.stopsTest }?.let { problem ->
            checkedTabs = checkedTabs + problem.tab.ordinal
            testRefusal = problem.message
            return
        }
        testRefusal = null
        testingConnection = true
        testResultError = null
        testResultOk = false
        // Bind the eventual OK to the fields as they were when the test
        // started — edits made while it runs still require a retest.
        val signatureAtStart = connectionSignature()
        dismissKeyboard()
        viewModel.testConnectionDraft(
            host = host, port = checkedPort(port), username = user,
            displayName = name.trim(),
            authType = authType, password = effectivePassword(),
            keyAlias = selectedKey, profileId = selectedProfileId,
            proxyType = proxyType, proxyHost = proxyHost,
            proxyPort = checkedProxyPort(proxyPort),
            proxyUser = proxyUser, proxyPassword = if (linkedJump() != null) "" else effectiveProxyPassword(),
            proxyKeyAlias = proxyKeyAlias.takeIf { it.isNotBlank() && proxyType == "ssh" && linkedJump() == null },
            tunnelId = tunnelId,
            tunnelHost = tunnelHost.takeIf { tunnelId != null }.orEmpty(),
            jumpHostId = linkedJump(),
            hostId = serverToEdit?.id ?: 0,
        ) { err ->
            testingConnection = false
            testResultError = err
            testResultOk = err == null
            if (err == null) testedOkSignature = signatureAtStart
        }
    }

    fun saveServerDraft() {
        if (savingServer) return
        savingServer = true
        if (serverToEdit != null) {
            viewModel.updateServer(
                serverToEdit.copy(
                    name = name,
                    host = host,
                    port = checkedPort(port),
                    username = user,
                    groupName = group,
                    tags = HostTags.format(HostTags.parse(tags)),
                    serverColor = serverColor,
                    authType = authType,
                    // Only password sign-in stores the host's own password: switching to a
                    // key or a profile clears whatever was typed or saved under password.
                    authPassword = if (authType == "password") effectivePassword() else null,
                    authKeyAlias = selectedKey,
                    authProfileId = selectedProfileId,
                    notes = notes,
                    keepAlive = keepAlive.toIntOrNull() ?: 30,
                    sshCompression = compression,
                    persistentSession = persistentSession,
                    tmuxControlMode = if (persistentSession && tmuxControlModeTouched) tmuxControlMode else serverToEdit.tmuxControlMode,
                    agentForwarding = agentForwarding,
                    sudoPassword = effectiveSudoPassword(),
                    proxyType = proxyType,
                    proxyHost = proxyHost,
                    proxyPort = checkedProxyPort(proxyPort),
                    proxyUser = proxyUser,
                    // A linked jump signs in with the jump host's own password, never a copy here.
                    proxyPassword = if (linkedJump() != null) "" else effectiveProxyPassword(),
                    proxyKeyAlias = proxyKeyAlias.takeIf { it.isNotBlank() && proxyType == "ssh" && linkedJump() == null },
                    jumpHostId = linkedJump(),
                    tunnelId = tunnelId,
                    tunnelHost = tunnelHost.trim().takeIf { tunnelId != null }.orEmpty(),
                    inFleet = inFleet,
                )
            ) { error ->
                savingServer = false
                // Through the host's own switch, which pauses or resumes its checks and alerts.
                if (error == null && autoRefresh != serverToEdit.autoRefresh) viewModel.setAutoRefresh(serverToEdit.id, autoRefresh)
                if (error == null) onDismiss() else errorText = error
            }
        } else {
            if (viewModel.hasHostLimit && allServers.size >= viewModel.hostLimit) {
                savingServer = false
                errorText = "The free Play Store build supports 1 saved host. Unlock OmniTerm to add unlimited hosts."
                return
            }
            viewModel.addServer(
                name = name,
                host = host,
                port = checkedPort(port),
                username = user,
                group = group,
                authType = authType,
                notes = notes,
                keepAlive = keepAlive.toIntOrNull() ?: 30,
                compression = compression,
                persistentSession = persistentSession,
                agentForwarding = agentForwarding,
                password = if (authType == "password") password else null,
                keyAlias = selectedKey,
                profileId = selectedProfileId,
                createProfile = saveProfile,
                serverColor = serverColor,
                sudoPassword = sudoPassword,
                proxyType = proxyType,
                proxyHost = proxyHost,
                proxyPort = checkedProxyPort(proxyPort),
                proxyUser = proxyUser,
                proxyPassword = if (linkedJump() != null) "" else proxyPassword,
                proxyKeyAlias = proxyKeyAlias.takeIf { it.isNotBlank() && proxyType == "ssh" && linkedJump() == null },
                jumpHostId = linkedJump(),
                tunnelId = tunnelId,
                tunnelHost = tunnelHost.trim().takeIf { tunnelId != null }.orEmpty(),
                tags = tags,
                inFleet = inFleet,
                autoRefresh = autoRefresh,
                tmuxControlMode = if (persistentSession && tmuxControlModeTouched) tmuxControlMode else null,
            ) { err ->
                savingServer = false
                if (err != null) {
                    errorText = err
                } else {
                    onDismiss()
                }
            }
        }
    }

    // After the connection check (passed, or deliberately skipped): warn about a reused address, then save.
    fun saveAfterVerification() {
        // Warn only about the same address on the same port: another host sharing the address
        // on a different port is a different endpoint, not a duplicate. (The identity-exact
        // collision is still refused outright in trySave/saveUniqueServer.)
        val duplicate = allServers.firstOrNull {
            it.id != (serverToEdit?.id ?: 0) && it.host.equals(host.trim(), ignoreCase = true) &&
                it.port == port.trim().toIntOrNull()
        }
        if (serverToEdit == null && duplicate != null) confirmDuplicateHost = duplicate else saveServerDraft()
    }

    // Save checks every tab, from any tab, and opens the first one with a problem.
    // [skipJumpWarning] is the "Save anyway" of the hosts-behind-it warning.
    fun trySave(skipJumpWarning: Boolean = false) {
        checkedTabs = HostEditorTab.entries.map { it.ordinal }.toSet()
        problems.firstOrNull()?.let { problem ->
            errorText = null
            activeTab = problem.tab.ordinal
            return
        }
        // The selected key/profile may have been deleted since this form (or the saved host)
        // picked it: refuse the save naming it, on the Credentials tab. The ViewModel repeats
        // this check against the database, so a deletion racing this form cannot slip through.
        missingCredentialMessage(
            authType, selectedKey, selectedProfileId, savedKeys, savedProfiles,
            proxyKeyAlias.takeIf { it.isNotBlank() && proxyType == "ssh" && linkedJump() == null },
        )?.let { message ->
            errorText = message
            activeTab = HostEditorTab.Credentials.ordinal
            return
        }
        // A linked jump host deleted since it was picked, or one whose own links now lead back here.
        com.jetsetslow.omniterm.data.JumpHostLinks.linkProblem(serverToEdit?.id ?: 0, name.trim(), linkedJump(), allServers)?.let { message ->
            errorText = message
            activeTab = HostEditorTab.Advanced.ordinal
            return
        }
        // Duplicate name, caught here with the message inline in the form instead of only
        // after the save attempt (the transaction in saveUniqueServer still enforces it).
        val nameClash = allServers.firstOrNull {
            it.id != (serverToEdit?.id ?: 0) && it.name.trim().equals(name.trim(), ignoreCase = true)
        }
        if (nameClash != null) {
            errorText = "A host named \"${nameClash.name}\" already exists. Choose another name."
            return
        }
        // Tags past the limits would be silently dropped at save; warn here instead.
        if (com.jetsetslow.omniterm.data.HostTags.wouldTruncate(tags)) {
            errorText = "Tags are limited to ${com.jetsetslow.omniterm.data.HostTags.MAX_TAGS} per host, " +
                "each up to ${com.jetsetslow.omniterm.data.HostTags.MAX_LENGTH} characters. " +
                "Shorten or remove tags so none are silently dropped."
            return
        }
        val candidate = ServerEntity(
            id = serverToEdit?.id ?: 0, name = name, host = host,
            port = checkedPort(port), username = user,
            authType = authType, authProfileId = selectedProfileId,
            tunnelId = tunnelId, tunnelHost = tunnelHost.trim().takeIf { tunnelId != null }.orEmpty(),
        )
        val identity = com.jetsetslow.omniterm.data.serverIdentity(candidate, savedProfiles)
        val sameLogin = if (identity == null) null else allServers.firstOrNull {
            it.id != candidate.id && com.jetsetslow.omniterm.data.serverIdentity(it, savedProfiles) == identity
        }
        // An edit that does not change the login identity cannot create a collision: rows that
        // already share an endpoint (e.g. a persistent-session twin) must stay editable.
        val savedIdentity = serverToEdit?.let { com.jetsetslow.omniterm.data.serverIdentity(it, savedProfiles) }
        if (sameLogin != null && identity != savedIdentity) {
            errorText = com.jetsetslow.omniterm.data.duplicateServerMessage(sameLogin.name)
            return
        }
        errorText = null
        // Hosts behind this one are dialled through it: an edit that leaves their Access tunnel
        // unable to reach it is named before it is saved.
        if (!skipJumpWarning) {
            val edited = serverToEdit?.copy(
                host = host,
                tunnelId = tunnelId,
                tunnelHost = tunnelHost.trim().takeIf { tunnelId != null }.orEmpty(),
            )
            val cutOff = edited?.let { cutOffHosts(listOf(it), allServers, accessHostnames.orEmpty()) }.orEmpty()
            if (cutOff.isNotEmpty()) {
                jumpCutOff = cutOff
                return
            }
        }
        // An untested configuration can still be saved, but only deliberately: a host
        // may be reachable through a route this phone's check cannot reproduce. The
        // real SSH handshake still asks to trust the host key on first connect.
        if (connectionSignature() != testedOkSignature) {
            confirmUnverifiedSave = true
            return
        }
        saveAfterVerification()
    }

    val editorTitle =
        if (isDuplicate) stringResource(R.string.duplicate_host)
        else if (serverToEdit == null) stringResource(R.string.add_linux_remote_host)
        else stringResource(R.string.edit_linux_remote_host)
    EditorDialog(
        title = null,
        hasChanges = hasChanges,
        saving = savingServer,
        onClose = onDismiss,
        actions = {
            EditorActionBar(
                onCancel = onDismiss,
                onSave = { trySave() },
                saveLabel = stringResource(if (serverToEdit != null) R.string.update_server else R.string.save_server),
                saving = savingServer,
                savingLabel = stringResource(R.string.saving_server),
                test = EditorTest(
                    onTest = { testDraft() },
                    running = testingConnection,
                    result = shownTestResult,
                    passed = shownTestResult == testOkText,
                ),
            )
        },
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScrollWithIndicators(rememberScrollState())
            ) {
                Text(editorTitle, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })
                if (onImportSshConfig != null && serverToEdit == null && prefillFrom == null && prefillAddress == null) {
                    TextButton(onClick = onImportSshConfig, modifier = Modifier.testTag("addHost.importSshConfig")) {
                        Icon(Icons.Filled.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.import_from_ssh_config_file))
                    }
                }
                EditorTabRow(
                    labels = HostEditorTab.entries.map { stringResource(it.label) },
                    selected = activeTab,
                    // A tab the user left with a problem on it is marked.
                    flagged = HostEditorTab.entries.filter { tab -> tab.ordinal in checkedTabs && problems.any { it.tab == tab } }
                        .map { it.ordinal }.toSet(),
                    onSelect = { goToTab(it) },
                    tags = HostEditorTab.entries.map { "serverForm.tab.${it.name.lowercase()}" },
                )

                Spacer(modifier = Modifier.height(16.dp))

                (errorText ?: problems.firstOrNull { it.tab.ordinal == activeTab && activeTab in checkedTabs }?.message?.resolve())?.let {
                    Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp).testTag("serverForm.problem"))
                }

                if (activeTab == 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.display_name_unique)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text(stringResource(R.string.ip_address_hostname)) }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true)
                        OutlinedTextField(
                            value = port,
                            onValueChange = { port = it.filter { c -> c.isDigit() } },
                            label = { Text(stringResource(R.string.ssh_port)) },
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            isError = portError(port) != null,
                            supportingText = portError(port)?.let { { Text(it.resolve()) } },
                        )
                        AccessPortNote(savedTunnels, tunnelId)

                        // Group label: pick an existing one (prevents typo-forked labels) or type a new one.
                        var groupMenuOpen by remember { mutableStateOf(false) }
                        Box {
                            OutlinedTextField(
                                value = group,
                                onValueChange = { group = it },
                                label = { Text(stringResource(R.string.group_optional)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                trailingIcon = {
                                    IconButton(onClick = { groupMenuOpen = true }) {
                                        Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.pick_existing_group))
                                    }
                                }
                            )
                            OverflowDropdownMenu(expanded = groupMenuOpen, onDismissRequest = { groupMenuOpen = false }) {
                                existingGroups.forEach { g ->
                                    DropdownMenuItem(text = { Text(g) }, onClick = { group = g; groupMenuOpen = false })
                                }
                            }
                        }

                        // Tags: any number, typed with commas; the fleet's other tags are a tap away.
                        OutlinedTextField(
                            value = tags,
                            onValueChange = { tags = it },
                            label = { Text(stringResource(R.string.host_tags)) },
                            supportingText = { Text(stringResource(R.string.host_tags_help)) },
                            modifier = Modifier.fillMaxWidth().testTag("server.tags"),
                            singleLine = true,
                        )
                        val typedTags = HostTags.parse(tags)
                        val offeredTags = existingTags.filter { tag -> typedTags.none { it.equals(tag, ignoreCase = true) } }
                        if (offeredTags.isNotEmpty()) {
                            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                offeredTags.forEach { tag ->
                                    AssistChip(
                                        onClick = { tags = HostTags.format(typedTags + tag) },
                                        label = { Text("+ $tag", fontSize = 12.sp) },
                                        modifier = Modifier.testTag("server.tags.add.$tag"),
                                    )
                                }
                            }
                        }
                        // Fleet's group, tag and All online picks, its lists and its runs include this
                        // host unless it is left out here (owner, 2026-12-08).
                        CheckboxRow(
                            inFleet, { inFleet = it }, stringResource(R.string.server_in_fleet),
                            detail = stringResource(R.string.server_in_fleet_detail), tag = "server.inFleet",
                        )
                        // Auto refresh was only in the host's ⋮ menu; the form shows it too.
                        CheckboxRow(
                            autoRefresh, { autoRefresh = it }, stringResource(R.string.server_auto_refresh),
                            detail = stringResource(R.string.server_auto_refresh_detail), tag = "server.autoRefresh",
                        )

                        HostColorPicker(selectedColor = serverColor, onColorSelected = { serverColor = it })
                    }
                } else if (activeTab == 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Username lives with credentials; a selected profile overrides it.
                        OutlinedTextField(
                            value = if (authType == "profile") savedProfiles.firstOrNull { it.id == selectedProfileId }?.username.orEmpty() else user,
                            onValueChange = { user = it },
                            label = { Text(stringResource(R.string.ssh_username)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = authType != "profile",
                            supportingText = if (authType == "profile") { { Text(stringResource(R.string.provided_by_the_selected_profile)) } } else null,
                        )
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(
                            verticalArrangement = Arrangement.Center,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            // The label picks too, not just the circle beside it.
                            listOf("password" to R.string.password, "key" to R.string.ssh_private_key, "profile" to R.string.profile).forEach { (type, label) ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .selectable(selected = authType == type, role = Role.RadioButton) { authType = type }
                                        .padding(end = 8.dp)
                                        .testTag("addHost.auth.$type"),
                                ) {
                                    RadioButton(
                                        selected = authType == type,
                                        onClick = null,
                                        modifier = Modifier.clearAndSetSemantics {},
                                    )
                                    Text(stringResource(label))
                                }
                            }
                        }

                        if (authType == "password") {
                            StoredSecretField(
                                value = password,
                                onValueChange = { password = it },
                                label = stringResource(R.string.ssh_password),
                                hasStored = hasStoredPassword,
                                forgetStored = forgetPassword,
                                onForgetStoredChange = { forgetPassword = it },
                                modifier = Modifier.fillMaxWidth(),
                                storedUnreadable = storedPasswordUnreadable,
                            )
                            CheckboxRow(
                                saveProfile, { saveProfile = it }, stringResource(R.string.save_securely_to_credential_store),
                                fontSize = 12.sp, labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (saveProfile) {
                                Text(stringResource(R.string.a_new_credentials_profile_will_be), fontSize = 11.sp, color = OmniTheme.status.ok, modifier = Modifier.padding(start = 12.dp))
                            } else {
                                Text(stringResource(R.string.either_way_the_password_is_stored),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                        } else if (authType == "key") {
                            // Generate or import a key right here (the same dialogs as Tools > Auth
                            // & keys); either becomes this host's key.
                            val keyActions = @Composable {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { showGenerateKeyForHost = true }) { Text(stringResource(R.string.host_generate_key)) }
                                    TextButton(onClick = { showImportKeyForHost = true }, modifier = Modifier.testTag("host.key.import")) {
                                        Text(stringResource(R.string.host_import_key))
                                    }
                                }
                            }
                            if (savedKeys.isEmpty()) {
                                Text(stringResource(R.string.no_ssh_keys_saved_yet_go), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                                keyActions()
                            } else {
                                Text(stringResource(R.string.select_keypair_alias))
                                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                                androidx.compose.foundation.layout.FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    savedKeys.forEach { key ->
                                        ElevatedFilterChip(
                                            selected = selectedKey == key.alias,
                                            onClick = { selectedKey = key.alias },
                                            label = { Text(key.alias) }
                                        )
                                    }
                                }
                                keyActions()
                            }
                        } else if (authType == "profile") {
                            if (savedProfiles.isEmpty()) {
                                Text(stringResource(R.string.no_credentials_profiles_found_go_to), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                                TextButton(onClick = { showCreateProfileForHost = true }) { Text(stringResource(R.string.host_new_profile)) }
                            } else {
                                Text(stringResource(R.string.select_credentials_profile))
                                OverflowLazyColumn(modifier = Modifier.height(100.dp)) {
                                    items(savedProfiles) { profile ->
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                                .selectable(selected = selectedProfileId == profile.id, role = Role.RadioButton) { selectedProfileId = profile.id }
                                                .padding(vertical = 4.dp)
                                        ) {
                                            RadioButton(
                                                selected = selectedProfileId == profile.id,
                                                onClick = null,
                                                modifier = Modifier.clearAndSetSemantics {},
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column {
                                                Text(profile.profileName)
                                                Text(stringResource(R.string.user, profile.username), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                                if (savedProfiles.firstOrNull { it.id == selectedProfileId }?.passwordUnreadable == true) {
                                    Text(
                                        stringResource(R.string.stored_password_unreadable_retype),
                                        color = OmniTheme.status.error,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text(stringResource(R.string.server_notes)) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                        Text(stringResource(R.string.keep_alive_interval))
                        val intervals = listOf("10s", "20s", "30s", "60s", "120s")
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            intervals.forEach { item ->
                                FilterChip(
                                    selected = keepAlive == item.replace("s", ""),
                                    onClick = { keepAlive = item.replace("s", "") },
                                    label = { Text(item) }
                                )
                            }
                        }
                        CheckboxRow(compression, { compression = it }, stringResource(R.string.use_ssh_payload_compression), tag = "server.compression")
                        CheckboxRow(
                            persistentSession, { persistentSession = it }, stringResource(R.string.persistent_session_tmux),
                            detail = stringResource(R.string.runs_shells_inside_tmux_so_a), tag = "server.persistent",
                        )
                        if (persistentSession) {
                            CheckboxRow(
                                tmuxControlMode,
                                {
                                    tmuxControlMode = it
                                    tmuxControlModeTouched = true
                                },
                                stringResource(R.string.start_new_sessions_in_control_mode),
                                tag = "server.tmuxControlMode",
                                trailing = {
                                    InfoHint(
                                        title = stringResource(R.string.control_mode_info_title),
                                        text = stringResource(R.string.control_mode_explanation),
                                    )
                                },
                            )
                        }
                        CheckboxRow(
                            agentForwarding, { agentForwarding = it }, stringResource(R.string.forward_ssh_agent_ssh_a),
                            detail = stringResource(R.string.lets_onward_ssh_hops_from_this), tag = "server.agentForwarding",
                        )
                        StoredSecretField(
                            value = sudoPassword,
                            onValueChange = { sudoPassword = it },
                            label = stringResource(R.string.sudo_password_optional),
                            hasStored = hasStoredSudoPassword,
                            forgetStored = forgetSudoPassword,
                            onForgetStoredChange = { forgetSudoPassword = it },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Spacer(Modifier.height(12.dp))
                        VpnTunnelPicker(
                            tunnels = savedTunnels,
                            selected = tunnelId,
                            onSelect = { tunnelId = it },
                            tunnelHost = tunnelHost,
                            onTunnelHostChange = { tunnelHost = it },
                            accessHostnames = accessHostnames,
                            ownAddress = host,
                            onOwnAddress = { host = it },
                            firstHop = firstHop,
                        )

                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.proxy_ssh_jump), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(vertical = 4.dp),
                        ) {
                            listOf("none" to "None", "http" to "HTTP", "socks5" to "SOCKS5", "ssh" to "SSH Jump").forEach { (key, label) ->
                                FilterChip(selected = proxyType == key, onClick = { proxyType = key }, label = { Text(label, fontSize = 11.sp) })
                            }
                        }
                        if (proxyType != "none") {
                            SavedJumpHostPicker(
                                servers = allServers,
                                candidates = proxyHostCandidates,
                                profiles = savedProfiles,
                                linkedId = linkedJump(),
                                onPick = { candidate ->
                                    // Resolve through the candidate's credential profile. An SSH jump
                                    // links the host, so later edits to it reach this one; its address
                                    // is kept beside the link only to show if it goes missing. No
                                    // password is ever copied into a form field.
                                    val fields = jumpHostFields(candidate, savedProfiles)
                                    fillJumpFields(fields)
                                    if (proxyType == "ssh") {
                                        jumpHostId = candidate.id
                                        proxyKeyAlias = ""
                                    } else {
                                        jumpHostId = null
                                        proxyKeyAlias = fields.keyAlias
                                    }
                                    // Also forget any previously saved proxy password, so an edit does not keep
                                    // it for a different jump host.
                                    proxyPassword = ""
                                    forgetProxyPassword = true
                                },
                                onUnlink = {
                                    // Unlinking keeps the jump host's current address as manual fields
                                    // (its key too, never its password), as deleting it would.
                                    linkedJumpRow?.let { target ->
                                        val fields = jumpHostFields(target, savedProfiles)
                                        fillJumpFields(fields)
                                        proxyKeyAlias = fields.keyAlias
                                    }
                                    jumpHostId = null
                                },
                                tagPrefix = "serverForm",
                                ownTunnelId = tunnelId,
                            )
                            if (linkedJumpRow != null) {
                                // Only a host on its jump host's own tunnel is dialled at that tunnel address now.
                                val tunnelAddressLost = JumpHostLinks.addressFrom(linkedJumpRow, tunnelId).through.isNotEmpty()
                                Text(
                                    stringResource(
                                        if (tunnelAddressLost) R.string.jump_unlink_loses_tunnel_address else R.string.jump_unlink_keeps_plain_address,
                                        linkedJumpRow.host,
                                    ),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("serverForm.jump.unlinkNote"),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        if (proxyType != "none" && linkedJump() == null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(value = proxyHost, onValueChange = { proxyHost = it }, label = { Text(stringResource(R.string.proxy_host)) }, modifier = Modifier.weight(2f), singleLine = true)
                                OutlinedTextField(
                                    value = proxyPort,
                                    onValueChange = { proxyPort = it.filter { c -> c.isDigit() } },
                                    label = { Text(stringResource(R.string.port)) },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    isError = proxyPort.isNotBlank() && portError(proxyPort) != null,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(value = proxyUser, onValueChange = { proxyUser = it }, label = { Text(if (proxyType == "ssh") stringResource(R.string.jump_user_optional) else stringResource(R.string.proxy_user_optional)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            Spacer(Modifier.height(8.dp))
                            StoredSecretField(
                                value = proxyPassword,
                                onValueChange = { proxyPassword = it },
                                label = if (proxyType == "ssh") stringResource(R.string.jump_password_optional) else stringResource(R.string.proxy_password_optional),
                                hasStored = hasStoredProxyPassword,
                                forgetStored = forgetProxyPassword,
                                onForgetStoredChange = { forgetProxyPassword = it },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (proxyType == "ssh") {
                                Spacer(Modifier.height(8.dp))
                                Text(stringResource(R.string.jump_host_key_optional), fontSize = 12.sp)
                                if (savedKeys.isEmpty()) {
                                    Text(stringResource(R.string.no_ssh_keys_saved_yet_go), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { showGenerateJumpKey = true }) { Text(stringResource(R.string.host_generate_key)) }
                                        TextButton(onClick = { showImportJumpKey = true }) { Text(stringResource(R.string.host_import_key)) }
                                    }
                                } else {
                                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                                    androidx.compose.foundation.layout.FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        savedKeys.forEach { key ->
                                            ElevatedFilterChip(
                                                selected = proxyKeyAlias == key.alias,
                                                // Tap again to deselect — key auth on the jump host is optional.
                                                onClick = { proxyKeyAlias = if (proxyKeyAlias == key.alias) "" else key.alias },
                                                label = { Text(key.alias) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    )

    if (showGenerateKeyForHost || showGenerateJumpKey) {
        GenerateKeyDialog(
            viewModel = viewModel,
            onDismiss = { showGenerateKeyForHost = false; showGenerateJumpKey = false },
            onGenerated = { generated ->
                if (showGenerateJumpKey) proxyKeyAlias = generated.alias else selectedKey = generated.alias
                generatedForHost = generated
            },
        )
    }
    if (showImportKeyForHost || showImportJumpKey) {
        ImportKeyDialog(
            viewModel = viewModel,
            onDismiss = { showImportKeyForHost = false; showImportJumpKey = false },
            onImported = { alias, _ ->
                if (showImportJumpKey) proxyKeyAlias = alias else selectedKey = alias
                showImportKeyForHost = false
                showImportJumpKey = false
            },
        )
    }
    if (showCreateProfileForHost) {
        CreateCredentialProfileDialog(
            viewModel = viewModel,
            onDismiss = { showCreateProfileForHost = false },
            onCreated = { newId, _ -> selectedProfileId = newId },
        )
    }
    generatedForHost?.let { generated ->
        GeneratedKeyDialog(viewModel = viewModel, generated = generated, onDismiss = { generatedForHost = null })
    }

    if (jumpCutOff.isNotEmpty()) {
        JumpCutOffDialog(
            hosts = jumpCutOff,
            tagPrefix = "serverForm",
            onDismiss = { jumpCutOff = emptyList() },
            onSaveAnyway = {
                jumpCutOff = emptyList()
                trySave(skipJumpWarning = true)
            },
        )
    }

    if (confirmUnverifiedSave) {
        val failedCheck = testResultError != null
        AlertDialog(
            onDismissRequest = { confirmUnverifiedSave = false },
            modifier = Modifier.testTag("serverForm.unverified.dialog"),
            title = { Text(if (failedCheck) stringResource(R.string.save_after_failed_check) else stringResource(R.string.save_without_testing)) },
            text = {
                Text(
                    if (failedCheck) {
                        "The automatic connection check did not succeed: $testResultText\n\n" +
                            "You can still save this host and use SSH ANYWAY. OmniTerm will ask you to " +
                            "approve its host key when an SSH server answers."
                    } else {
                        "This connection has not been tested. You can still save it and try SSH directly. " +
                            "OmniTerm will ask you to approve the host key when an SSH server answers."
                    },
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmUnverifiedSave = false
                    saveAfterVerification()
                }) { Text(stringResource(R.string.save_anyway)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnverifiedSave = false }) { Text(stringResource(R.string.review)) }
            },
        )
    }

    confirmDuplicateHost?.let { duplicate ->
        AlertDialog(
            onDismissRequest = { confirmDuplicateHost = null },
            title = { Text(stringResource(R.string.duplicate_ip_address)) },
            text = {
                Text(
                    stringResource(
                        R.string.duplicate_host_body,
                        HostDisplay.name(duplicate),
                        HostDisplay.host(duplicate),
                    ),
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmDuplicateHost = null
                    saveServerDraft()
                }) { Text(stringResource(R.string.save_anyway)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDuplicateHost = null }) { Text(stringResource(R.string.review)) }
            },
        )
    }
}

/** Why the last pull-to-refresh failed, until the user dismisses it. Nothing while it has not failed. */
@Composable
internal fun ManualRefreshErrorBanner(viewModel: AppViewModel, modifier: Modifier = Modifier) {
    val message = viewModel.manualRefreshError ?: return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(OmniTheme.status.error.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
            .padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, color = OmniTheme.status.error, fontSize = OmniTextSize.Meta, modifier = Modifier.weight(1f))
        IconButton(onClick = viewModel::dismissManualRefreshError) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dismiss_refresh_error), tint = OmniTheme.status.error)
        }
    }
}

/**
 * The host a host-scoped screen works on: the selected host, even while it is offline, else the
 * first online one, which then becomes the selection. With [onlineOnly] a screen does not open on
 * an offline host, but the one it already shows stays when it goes offline; the screen's host bar
 * must offer that host too. [onHostChange] runs each time that host changes, with null while there
 * is none.
 */
@Composable
internal fun screenHost(
    viewModel: AppViewModel,
    onlineOnly: Boolean = false,
    savedHosts: State<List<ServerEntity>> = viewModel.servers.collectAsStateWithLifecycle(),
    onHostChange: (ServerEntity?) -> Unit = {},
): ServerEntity? {
    // Read once: the effect below runs later and must judge the same list [srv] was picked from. Hosts
    // read from the database in between made it take "none drawn yet" for "no host".
    val servers = savedHosts.value
    // The host shown here stays when a check finds it offline, also after a rotation or a restart:
    // a status change must never move the user to another host.
    var shownHostId by rememberSaveable { mutableStateOf<Int?>(null) }
    val explicitlySelected = servers.find {
        it.id == viewModel.selectedServerId && (!onlineOnly || viewModel.isPickableHost(it) || it.id == shownHostId)
    }
    val srv = explicitlySelected ?: servers.firstOrNull { viewModel.isPickableHost(it) }
    SafeLaunchedEffect(srv?.id, servers.isEmpty()) {
        // An empty list right after a start is one still being read, not "no hosts".
        if (servers.isEmpty() && viewModel.hasSavedHosts()) return@SafeLaunchedEffect
        if (srv != null && explicitlySelected == null && viewModel.selectedServerId != srv.id) {
            viewModel.selectServerAutomatically(srv.id)
        }
        if (srv != null) shownHostId = srv.id
        onHostChange(srv)
    }
    return srv
}

/**
 * A host with auto refresh off says so on its row, with what was last known of it and when: the
 * last check the user asked for, else when it was last seen, else that it has not been checked.
 */
@Composable
private fun AutoRefreshOffLine(viewModel: AppViewModel, server: ServerEntity) {
    val checkedAt = viewModel.lastCheckedAt[server.id]
    val seenAt = viewModel.lastSeenAt[server.id]
    val checked = checkedAt != null && viewModel.probedServerIds.containsKey(server.id)
    val known = when {
        checked && server.status == "online" ->
            ageText(R.string.auto_refresh_last_checked_ago, R.string.auto_refresh_last_checked_just_now, checkedAt!!)
        checked && server.status == "offline" ->
            ageText(R.string.auto_refresh_offline_checked_ago, R.string.auto_refresh_offline_checked_just_now, checkedAt!!)
        seenAt != null -> ageText(R.string.last_seen_ago, R.string.last_seen_just_now, seenAt)
        else -> stringResource(R.string.endpoint_not_checked_yet)
    }
    Text(
        stringResource(R.string.auto_refresh_off) + " · " + known,
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("server.autoRefreshOff.${server.id}"),
    )
}

/** The Hosts list's sort fields ([SortMenu]): each order's own way is the one it always had. */
/** One active Servers filter, shown under the toolbar so it can be seen and taken off. */
@Composable
internal fun ActiveFilterChip(label: String, tag: String, onRemove: () -> Unit) {
    FilterChip(
        selected = true,
        onClick = onRemove,
        label = { Text(label, fontSize = 11.sp) },
        trailingIcon = {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.clear), modifier = Modifier.size(14.dp))
        },
        modifier = Modifier.testTag(tag),
    )
}

/**
 * One switch in the bulk-edit dialog: a tick applies on, a cross off, and the dash (the start)
 * changes nothing. Tapping cycles dash → on → off → dash, back to changing nothing.
 */
@Composable
internal fun BulkTriStateRow(label: String, detail: String?, value: Boolean?, onChange: (Boolean?) -> Unit) {
    // One merged control: the row carries the tri-state semantics and the label merges into
    // it, so TalkBack reads label and state as one stop. A plain semantics(mergeDescendants)
    // on the row cannot do this alone — a parent cannot merge a merging (toggleable) child —
    // so the drawn checkbox's own semantics are cleared, as in CheckboxRow's pattern.
    val state = when (value) {
        null -> ToggleableState.Indeterminate
        true -> ToggleableState.On
        false -> ToggleableState.Off
    }
    val cycle = { onChange(when (value) { null -> true; true -> false; false -> null }) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.triStateToggleable(state = state, role = Role.Checkbox, onClick = cycle),
    ) {
        TriStateCheckbox(
            state = state,
            onClick = cycle,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Column {
            Text(label)
            if (detail != null) {
                Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

internal fun hostSortFields(viewModel: AppViewModel) = SortFields(
    fields = HostSort.entries,
    choice = SortChoice(viewModel.hostSort, viewModel.hostSortDirection),
    naturalUp = HostSort::naturalUp,
    label = { stringResource(it.label) },
    onChoose = { viewModel.updateHostSort(it.field, it.direction) },
    tag = { "hosts.sort.${it.settingValue}" },
)

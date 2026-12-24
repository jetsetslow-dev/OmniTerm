package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniMotion
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.data.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import com.jetsetslow.omniterm.R
import kotlinx.coroutines.delay

/** Fleet's tabs, in order: the tab bar and swiping between them both walk this list. */
internal enum class FleetTab(@StringRes val label: Int, val testTag: String) {
    Dashboard(R.string.dashboard, "fleet.tab.dashboard"),
    Broadcast(R.string.broadcast, "fleet.tab.broadcast"),
    Schedules(R.string.fleet_tab_schedules, "fleet.tab.schedules"),
}

@Composable
fun FleetScreen(viewModel: AppViewModel) {
    // Hosts left out of Fleet (their server form) are in none of its lists, counts or picks.
    val allServers by viewModel.servers.collectAsStateWithLifecycle()
    val srvList = remember(allServers) { fleetHosts(allServers) }
    val onlineSrvList = srvList.filter { viewModel.isPickableHost(it) }
    // Broadcast picks survive a host going offline, which is skipped until it is back; dropping it
    // meant a brief drop silently shrank the next run. Only a removed host, group or tag leaves the picks.
    SafeLaunchedEffect(srvList.map { Triple(it.id, it.groupName, it.tags) }) {
        val ids = srvList.mapTo(HashSet()) { it.id }
        viewModel.broadcastTargetServerIds.removeAll { it !in ids }
        viewModel.broadcastTargetGroups.removeAll { group ->
            srvList.none { it.groupName.orEmpty() == group }
        }
        viewModel.broadcastTargetTags.removeAll { tag -> srvList.none { HostTags.has(it, tag) } }
    }

    val pages = rememberSubtabPages(viewModel.fleetTabIndex, FleetTab.entries.size) { viewModel.fleetTabIndex = it }
    Column(modifier = Modifier.fillMaxSize()) {
        if (!typingInLandscape()) {
            FleetSummaryBar(viewModel, srvList)
            SubtabRow(pages, scrollableWhenOverflow = true, edgePadding = 0.dp) {
                FleetTab.entries.forEach { tab ->
                    Tab(
                        selected = viewModel.fleetTabIndex == tab.ordinal,
                        onClick = { viewModel.fleetTabIndex = tab.ordinal },
                        modifier = Modifier.testTag(tab.testTag),
                    ) { Text(stringResource(tab.label), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                }
            }
        }

        SubtabPager(pages, Modifier.fillMaxWidth().weight(1f)) { page ->
            Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                when (FleetTab.entries.getOrNull(page)) {
                    // Hosts with auto refresh off can be picked by name: OmniTerm does not check them, so it cannot say they are down.
                    FleetTab.Broadcast -> FleetBroadcastView(viewModel, srvList.filter { viewModel.isFleetPickable(it) }, allHosts = srvList)
                    FleetTab.Schedules -> FleetSchedulesView(viewModel, allHosts = srvList)
                    FleetTab.Dashboard, null -> FleetDashboardView(viewModel, onlineSrvList, allHosts = srvList)
                }
            }
        }
    }
}

/** Host counts for the fleet summary; [avgScore] is -1 while no host has a health score. */
private data class FleetTotals(val total: Int, val online: Int, val critical: Int, val avgScore: Int)

private fun fleetTotals(viewModel: AppViewModel, srvList: List<ServerEntity>) = FleetTotals(
    total = srvList.size,
    online = srvList.count { it.status == "online" },
    critical = srvList.count { it.status == "online" && viewModel.currentHealthScore(it) in 0..49 },
    avgScore = srvList.map { viewModel.currentHealthScore(it) }.filter { it >= 0 }.takeIf { it.isNotEmpty() }?.average()?.toInt() ?: -1,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FleetSummaryBar(viewModel: AppViewModel, srvList: List<ServerEntity>) {
    val (total, online, critical, avgScore) = fleetTotals(viewModel, srvList)

    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        // Wraps at large text sizes: the counts and the freshness text each move to another
        // line instead of squeezing it out of the row.
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("fleet.summary"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.fleet_2), fontWeight = FontWeight.SemiBold, fontFamily = OmniFonts.ui, fontSize = 16.sp)
                Text(stringResource(R.string.avg_score, if (avgScore < 0) "—" else avgScore), fontSize = 12.sp, color = healthScoreColor(avgScore), fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.online_2, online, total), fontSize = 12.sp, color = if (critical > 0) OmniTheme.status.error else OmniTheme.status.ok)
                if (critical > 0) {
                    Text("· " + stringResource(R.string.critical_count, critical), fontSize = 12.sp, color = OmniTheme.status.error, fontWeight = FontWeight.Bold)
                }
            }
            UpdatedAgoText(viewModel.lastTelemetryStartMs, intervalMs = viewModel.telemetryIntervalMs)
        }
    }
}

/** Fleet's dashboard: cards for the online hosts in [srvList], and totals over [allHosts]. */
@Composable
fun FleetDashboardView(viewModel: AppViewModel, srvList: List<ServerEntity>, allHosts: List<ServerEntity>) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    var scoreDialogServer by remember { mutableStateOf<ServerEntity?>(null) }
    OverflowLazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // Totals live once, in the summary status line above the tabs (no duplicate tiles).
        if (srvList.isEmpty()) {
            item {
                Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.no_online_hosts_available_fleet_details), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        uniqueItems(srvList, key = { it.id }) { s ->
            val accentColor = getServerColor(s)
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IdentitySwatch(accentColor)
                                Spacer(modifier = Modifier.width(8.dp))
                                StatusDot(online = s.status == "online", size = 8.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(s.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, fontFamily = OmniFonts.ui, maxLines = HOST_NAME_MAX_LINES, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                TunnelRouteBadge(s.id, modifier = Modifier.padding(start = 6.dp))
                            }
                            Text(text = "${HostDisplay.userAtHost(s, profiles)}:${s.port}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        Box(
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clickable { scoreDialogServer = s },
                            contentAlignment = Alignment.Center,
                        ) {
                            HealthScoreText(score = viewModel.currentHealthScore(s))
                        }
                    }

                    if (s.status == "online") {
                        Spacer(modifier = Modifier.height(10.dp))
                        // Labelled CPU% line chart (axes + current value).
                        MetricLineChart(
                            points = viewModel.fetchCachedSparkline(s.id),
                            timestamps = viewModel.fetchCachedSparklineTimestamps(s.id),
                            color = MaterialTheme.colorScheme.primary,
                            label = stringResource(R.string.cpu_2),
                            unit = "%",
                        )

                        // Single-host diagnostics have their own visible output; never overwrite Broadcast.
                        FleetHostQuickChecks(viewModel, s)
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    val uptime = uptimeLine(s.status == "online", viewModel.hostMetricsById[s.id]?.uptimeSeconds)
                    val upHours = ((viewModel.hostMetricsById[s.id]?.uptimeSeconds ?: 0L) / 3600L).toInt()
                    val haveData = uptime != null
                    // Derived from the host's reported kernel uptime (= time since last boot). We can
                    // place the boot/reboot within the window; earlier than that is genuinely unknown
                    // (we weren't observing). No fabricated 24/7 history, no always-on app needed.
                    Text(
                        uptime ?: stringResource(R.string.fleet_uptime_no_data),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        repeat(24) { i ->
                            // i = 0 is 24h ago … 23 is the current hour.
                            val hoursAgo = 23 - i
                            val color = when {
                                !haveData -> OmniTheme.status.muted.copy(alpha = 0.25f)              // unknown
                                upHours > hoursAgo -> OmniTheme.status.ok.copy(alpha = 0.85f) // up this hour
                                upHours == hoursAgo -> OmniTheme.status.warn.copy(alpha = 0.8f)  // booted this hour
                                else -> OmniTheme.status.muted.copy(alpha = 0.25f)                    // before boot: unknown
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(1f.dp))
                                    .background(color)
                            )
                        }
                    }
            }
        }
    }
    scoreDialogServer?.let { s ->
        HealthBreakdownDialog(viewModel, s) { scoreDialogServer = null }
    }
}

/** One host's quick checks: Uptime on the card, Disk space and Processes in its menu. */
@Composable
private fun FleetHostQuickChecks(viewModel: AppViewModel, s: ServerEntity) {
    // One tap runs one check: a second tap superseded the running one, so they wait for it.
    val busy = viewModel.actionStreamRunning
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OmniActionButton(
            label = stringResource(R.string.uptime_label),
            modifier = Modifier.testTag("fleet.host.${s.id}.uptime"),
            onClick = { viewModel.runQuickCheck(s, RemoteCommands.QuickCheck.Uptime) },
            small = true,
            enabled = !busy,
        )
        GroupedActionMenuButton(
            groups = listOf(
                MenuGroup(
                    R.string.action_group_view,
                    listOf(
                        MenuAction(stringResource(R.string.fleet_quick_check_disk), "fleet.host.${s.id}.df", enabled = !busy) {
                            viewModel.runQuickCheck(s, RemoteCommands.QuickCheck.Disk)
                        },
                        MenuAction(stringResource(R.string.fleet_quick_check_processes), "fleet.host.${s.id}.ps", enabled = !busy) {
                            viewModel.runQuickCheck(s, RemoteCommands.QuickCheck.Processes)
                        },
                    ),
                ),
            ),
            testTag = "fleet.host.${s.id}.more",
            description = stringResource(R.string.more_actions_for, s.name),
        )
    }
}

@Composable
fun FleetBroadcastView(
    viewModel: AppViewModel,
    srvList: List<ServerEntity>,
    allHosts: List<ServerEntity> = srvList,
    // Where a manual Run from this view comes from in the run history (FleetRunHistory.SOURCE_*):
    // the runbook popup passes SOURCE_RUNBOOK so its host runs even when left out of Fleet (U4-11).
    runSource: String = FleetRunHistory.SOURCE_FLEET,
) {
    val confirm = rememberVmConfirm(viewModel, "fleet.broadcast")
    ConfirmHost(confirm)
    val quickScripts by viewModel.quickScripts.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    // The push dialog (+ its frozen target snapshot), the run-history dialog and the
    // clear-outputs confirm are VM-held (fleetPushDialogOpen/fleetRunHistoryOpen/
    // confirmClearBroadcastOutputs): rotation rebuilds Broadcast around them.
    // A run's notification, or a token's use, opens it in the history.
    SafeLaunchedEffect(viewModel.openFleetRunKey) { if (viewModel.openFleetRunKey != null) viewModel.openFleetRunHistory() }
    var showPresetPicker by rememberSaveable { mutableStateOf(false) }
    var showPresetEditor by rememberSaveable { mutableStateOf(false) }
    var showSaved by rememberSaveable { mutableStateOf(false) }
    val commandPresets = quickScripts
        .filter { it.availableForFleet }
        .sortedWith(compareBy<QuickScriptEntity> { it.sortOrder }.thenBy { it.name.lowercase() })
    // A picked group stays listed while all its hosts are offline, so it can be unpicked.
    val groups = (srvList.mapNotNull { it.groupName?.takeIf { group -> group.isNotBlank() } } + viewModel.broadcastTargetGroups)
        .distinct().sorted()
    // Likewise a picked tag (Locale.ROOT folding, HostTags' own identity — see fleetTagChoices).
    val tags = fleetTagChoices(HostTags.all(srvList), viewModel.broadcastTargetTags)
    val targets = viewModel.broadcastTargets
    // Picked hosts that are offline right now: they stay picked, and a run skips them.
    val offlinePicks = allHosts.filter { host -> !viewModel.isFleetPickable(host) && targets.matches(host) }
    val selectedTargetCount = viewModel.fleetRunHosts(targets, allHosts).size
    // Stop always works; Run needs a command and at least one online target.
    val canRunOrStop = viewModel.isBroadcastExecuting ||
        (viewModel.broadcastCommandText.isNotBlank() && selectedTargetCount > 0)
    val dismissKeyboard = rememberDismissKeyboard()
    var controlsExpanded by remember { mutableStateOf(true) }

    SafeLaunchedEffect(viewModel.broadcastResults.size) {
        if (viewModel.broadcastResults.isNotEmpty()) controlsExpanded = false
    }

    // Expanded output cards, by server id. Cards start collapsed, so a run on many hosts shows every
    // host's status at once and a card opens only when its output is wanted. Held here, not per
    // item: LazyColumn drops item state once a card scrolls out of view, which would collapse a card
    // the user opened as soon as they scrolled. Held only while Broadcast is shown, so coming back
    // from another tab or screen finds every card collapsed again. Only the user tapping a card
    // header writes to it.
    val expandedOutputs = remember { mutableStateMapOf<Int, Boolean>() }
    // Which cards show: every host, or the ones a text or "Failed only" leaves.
    var outputFilter by remember { mutableStateOf(FleetOutputFilter()) }
    // Why the last Share failed, beside the outputs it shares (a toast was all it said before).
    var shareFailure by remember { mutableStateOf<String?>(null) }
    val shownResults by remember { derivedStateOf { outputFilter.apply(viewModel.broadcastResults) } }

    // A new broadcast, or cleared outputs, starts every card collapsed again, and shows every host.
    SafeLaunchedEffect(viewModel.isBroadcastExecuting, viewModel.broadcastResults.isEmpty()) {
        if (viewModel.isBroadcastExecuting || viewModel.broadcastResults.isEmpty()) {
            expandedOutputs.clear()
            outputFilter = FleetOutputFilter()
            shareFailure = null
        }
    }

    fun openPresetEditor() {
        showPresetPicker = false
        showPresetEditor = true
    }

    // The saved script the command came from, while the command still is that script.
    val activePreset = viewModel.broadcastPreset?.takeIf { it.command == viewModel.broadcastCommandText }
    // A command with {{placeholders}} asks for its values before the confirmation: the hosts it will
    // run on, and the picked hosts the script's target leaves out.
    // paramsRequest itself is VM-held (broadcastParamsRequest), as the push/history dialogs are.

    // The hosts a run goes to, as its confirmation lists them: each host, what a retry keeps, how a
    // rolling run takes them, and the picked hosts left out while offline. A retry ([retry], not
    // null) runs as its run did, whatever the switches say now.
    fun StringBuilder.appendRunTargets(targets: List<ServerEntity>, retry: FleetRunOptions?) {
        val skipped = if (retry != null) emptyList() else offlinePicks
        val stopOnFailure = retry?.stopOnFailure ?: viewModel.broadcastStopOnFailure
        val failurePercent = retry?.failurePercent ?: viewModel.broadcastFailurePercent
        val batchSize = (retry?.batchSize ?: viewModel.broadcastBatchSize).takeIf { it in 1 until targets.size }
        appendLine()
        targets.forEach { appendLine("• ${HostDisplay.name(it)} (${HostDisplay.userAtHost(it, profiles)})") }
        if (retry != null) {
            appendLine()
            appendLine(confirm.str(R.string.broadcast_retry_keeps_others))
        }
        if (batchSize != null) {
            appendLine()
            appendLine(
                when {
                    !stopOnFailure -> confirm.str(R.string.broadcast_rolling_confirm, batchSize)
                    failurePercent == 0 -> confirm.str(R.string.broadcast_rolling_stop_confirm, batchSize)
                    else -> confirm.str(R.string.broadcast_rolling_threshold_confirm, batchSize, failurePercent)
                },
            )
        }
        if (skipped.isNotEmpty()) {
            appendLine()
            appendLine(confirm.str(R.string.broadcast_skipped_offline, skipped.joinToString(", ") { HostDisplay.name(it) }))
        }
    }

    // Shows exactly what will run where, and runs that exact list on confirm. A retry ([retry]: how
    // its run ran) runs the command again on hosts that did not succeed and keeps the other cards;
    // [onRetry] starts it, the cards' run's retry unless given (a run from the history).
    fun confirmBroadcast(
        cmd: String,
        targets: List<ServerEntity>,
        mismatched: List<ServerEntity>,
        values: Map<String, String>,
        retry: FleetRunOptions? = null,
        source: String = FleetRunHistory.SOURCE_FLEET,
        mismatchedScript: QuickScriptEntity? = activePreset,
        onRetry: (List<Int>) -> Unit = { viewModel.retryFailedBroadcastHosts(it) },
    ) {
        val shown = if (values.isEmpty()) cmd else ScriptParams.preview(cmd, values)
        val danger = fleetCommandDangerWarning(shown)
        val plural = if (targets.size == 1) "" else "s"
        // A restricted script keeps hosts it has not probed yet (ScriptFilters), unchecked
        // against its target: name them here, as offline picks are named, so the user sees
        // the risk before confirming. Execution is unchanged: they were picked by hand.
        val unprobed = if (mismatchedScript != null && !scriptTargetsAnyHost(mismatchedScript)) {
            targets.filter { viewModel.knownOs(it).isBlank() }
        } else {
            emptyList()
        }
        // A retry runs as its run did, whatever the switches say now.
        val sudo = retry?.sudo ?: viewModel.broadcastSudo
        val inTmux = retry?.inTmux ?: (viewModel.broadcastInTmux && !sudo)
        confirm.ask(
            title = confirm.str(if (retry != null) R.string.broadcast_retry_title else R.string.run_on_host, targets.size, plural),
            message = buildString {
                appendLine(viewModel.fleetPrompt(sudo) + shown)
                if (ScriptParams.usesHostVars(cmd)) appendLine(confirm.str(R.string.broadcast_host_vars))
                appendRunTargets(targets, retry)
                if (mismatched.isNotEmpty() && mismatchedScript != null) {
                    appendLine()
                    appendLine(
                        confirm.str(
                            R.string.broadcast_skipped_target,
                            scriptTargetLabel(mismatchedScript),
                            mismatched.joinToString(", ") { HostDisplay.name(it) },
                        ),
                    )
                }
                if (unprobed.isNotEmpty() && mismatchedScript != null) {
                    appendLine()
                    appendLine(
                        confirm.str(
                            R.string.broadcast_unchecked_hosts,
                            scriptTargetLabel(mismatchedScript),
                            unprobed.joinToString(", ") { HostDisplay.name(it) },
                        ),
                    )
                }
                appendLine()
                if (sudo) {
                    appendLine(confirm.str(R.string.broadcast_sudo_confirm))
                    appendLine()
                }
                appendLine(confirm.str(if (inTmux) R.string.broadcast_tmux_confirm else R.string.broadcast_drop_warning))
                if (danger != null) {
                    appendLine()
                    append("⚠ $danger")
                }
            }.trimEnd(),
            confirmLabel = confirm.str(R.string.run),
            destructive = danger != null,
        ) {
            if (retry != null) onRetry(targets.map { it.id })
            else viewModel.runFleetBroadcast(cmd, targets.map { it.id }, values, source = source, sudo = sudo, frozenNames = targets.associate { it.id to HostDisplay.name(it) })
        }
    }

    // The file [push] goes to [targets]; a retry ([retry]: how its run ran) pushes the run's file
    // again to the hosts it failed on.
    fun confirmPush(push: FleetPush, targets: List<ServerEntity>, retry: FleetRunOptions? = null) {
        val plural = if (targets.size == 1) "" else "s"
        confirm.ask(
            title = confirm.str(if (retry != null) R.string.fleet_push_retry_title else R.string.fleet_push_confirm_title, targets.size, plural),
            message = buildString {
                appendLine(confirm.str(R.string.fleet_push_confirm, push.fileName, formatBytes(push.size), push.destination))
                appendRunTargets(targets, retry)
                if (retry?.sudo ?: viewModel.broadcastSudo) {
                    appendLine()
                    appendLine(confirm.str(R.string.fleet_push_sudo_confirm))
                }
                appendLine()
                append(confirm.str(R.string.fleet_push_replaces))
            }.trimEnd(),
            confirmLabel = confirm.str(R.string.fleet_push_run),
            destructive = false,
        ) {
            if (retry != null) {
                viewModel.retryFailedBroadcastHosts(targets.map { it.id })
            } else {
                viewModel.runFleetPush(targets.map { it.id }, targets.associate { it.id to HostDisplay.name(it) })
                viewModel.closeFleetPushDialog()
                viewModel.clearFleetPushPick()
            }
        }
    }

    // Retries [ids] of the cards' run (one card's hosts, or every host that did not succeed) after
    // the confirmation, as the run ran.
    fun confirmRetryFailed(ids: List<Int> = viewModel.broadcastRetryableIds) {
        if (viewModel.isBroadcastExecuting) return
        // Every host named, offline now or not: a retry is asked for by host, and shows what it met.
        val byId = allHosts.associateBy { it.id }
        val targets = ids.mapNotNull(byId::get)
        if (targets.isEmpty() || viewModel.lastBroadcastCommand.isBlank()) return
        val push = viewModel.lastBroadcastPush
        val options = viewModel.lastBroadcastOptions
        if (push != null) confirmPush(push, targets, retry = options)
        else confirmBroadcast(viewModel.lastBroadcastCommand, targets, emptyList(), viewModel.lastBroadcastParams, retry = options)
    }

    // Retries [ids] of [run] from the history after the confirmation, as it ran: on the cards' run,
    // as there; otherwise the run takes the cards. A saved script's hosts of another system are
    // left out and named, as a run leaves them out.
    fun confirmHistoryRetry(run: FleetRunEntity, ids: List<Int>) {
        if (viewModel.isBroadcastExecuting) return
        if (viewModel.isOnBroadcastCards(run.runKey)) {
            confirmRetryFailed(ids)
            return
        }
        val byId = allHosts.associateBy { it.id }
        val picked = ids.mapNotNull(byId::get)
        val script = run.scriptName?.let { name -> quickScripts.firstOrNull { it.name == name && it.command.trim() == run.command } }
        val mismatched = fleetHostsScriptSkips(script, picked, viewModel.hostMetricsById)
        val targets = picked - mismatched.toSet()
        if (targets.isEmpty()) return
        confirmBroadcast(
            run.command, targets, mismatched, emptyMap(), retry = FleetRunOptions.of(run), mismatchedScript = script,
            onRetry = { viewModel.retryFleetRunHosts(run, it) },
        )
    }

    // Snapshot the targets at tap time; group membership/online status is not re-resolved after the
    // dialog.
    // [source] names where the run came from in the run history: Run, or an alert's runbook.
    fun confirmAndRunBroadcast(source: String = FleetRunHistory.SOURCE_FLEET) {
        val cmd = viewModel.broadcastCommandText.trim()
        if (cmd.isBlank() || viewModel.isBroadcastExecuting) return
        dismissKeyboard()
        val picked = viewModel.fleetRunHosts(viewModel.broadcastTargets, allHosts)
        if (picked.isEmpty()) return
        val mismatched = fleetHostsScriptSkips(activePreset, picked, viewModel.hostMetricsById)
        val targets = picked - mismatched.toSet()
        if (targets.isEmpty()) {
            confirm.ask(
                title = confirm.str(R.string.broadcast_no_matching_hosts_title),
                message = confirm.str(
                    R.string.broadcast_no_matching_hosts,
                    activePreset?.name.orEmpty(),
                    activePreset?.let(::scriptTargetLabel).orEmpty(),
                ),
                confirmLabel = confirm.str(R.string.close),
                destructive = false,
            ) {}
            return
        }
        if (ScriptParams.hasParams(cmd)) viewModel.beginBroadcastParams(BroadcastParamsRequest(targets, mismatched, source))
        else confirmBroadcast(cmd, targets, mismatched, emptyMap(), source = source)
    }

    viewModel.broadcastParamsRequest?.let { (targets, mismatched, source) ->
        val cmd = viewModel.broadcastCommandText.trim()
        // An unprobed host could still be Windows, so its values must suit both shells.
        val shells = targets.flatMap { host ->
            viewModel.knownOs(host).takeIf { it.isNotBlank() }
                ?.let { listOf(ScriptParams.shellFor(it)) } ?: ScriptParams.Shell.entries
        }.toSet()
        ScriptParamsDialog(
            title = activePreset?.name ?: stringResource(R.string.command),
            command = cmd,
            shells = shells,
            onDismiss = { viewModel.cancelBroadcastParams() },
            onSubmit = { values ->
                viewModel.cancelBroadcastParams()
                confirmBroadcast(cmd, targets, mismatched, values, source = source)
            },
        )
    }

    // The inputs stay above an output list that scrolls on its own, and scroll themselves within the
    // room the outputs leave. Run stays outside them, so it is never scrolled away or left under the
    // keyboard or the ad banner. Below a usable height (the keyboard open in a short window) the tab
    // becomes one scrolling page with a fixed-height output pane, and Run sits at its foot.
    val header = @Composable {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.broadcast_controls), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    pluralStringResource(R.plurals.target_s, selectedTargetCount, selectedTargetCount, if (viewModel.broadcastCommandText.isBlank()) stringResource(R.string.fleet_broadcast_no_command) else viewModel.broadcastCommandText),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { controlsExpanded = !controlsExpanded }) {
                Icon(
                    if (controlsExpanded) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = if (controlsExpanded) stringResource(R.string.collapse_controls) else stringResource(R.string.expand_controls),
                )
            }
            GroupedActionMenuButton(
                groups = listOf(
                    MenuGroup(
                        R.string.action_group_command,
                        listOf(
                            MenuAction(stringResource(R.string.presets), "fleet.broadcast.presets") { showPresetPicker = true },
                            MenuAction(
                                stringResource(R.string.save_command),
                                "fleet.broadcast.save_command",
                                enabled = viewModel.broadcastCommandText.isNotBlank(),
                            ) { openPresetEditor() },
                        ),
                    ),
                    MenuGroup(
                        R.string.action_group_targets,
                        listOf(MenuAction(stringResource(R.string.broadcast_saved_targets), "broadcast.targets.saved") { showSaved = true }),
                    ),
                    MenuGroup(
                        R.string.action_group_run,
                        listOf(
                            MenuAction(
                                stringResource(R.string.fleet_push_button),
                                "fleet.broadcast.push",
                                enabled = !viewModel.isBroadcastExecuting && selectedTargetCount > 0,
                            ) {
                                dismissKeyboard()
                                viewModel.openFleetPushDialog(viewModel.fleetRunHosts(viewModel.broadcastTargets, allHosts))
                            },
                        ),
                    ),
                    MenuGroup(
                        R.string.action_group_remove,
                        listOf(
                            MenuAction(
                                stringResource(R.string.clear_outputs),
                                "fleet.broadcast.clear_outputs",
                                enabled = viewModel.broadcastResults.isNotEmpty() && !viewModel.isBroadcastExecuting,
                                destructive = true,
                            ) { viewModel.beginClearBroadcastOutputs() },
                        ),
                    ),
                ),
                testTag = "fleet.broadcast.more",
                description = stringResource(R.string.more_actions_for, stringResource(R.string.broadcast_controls)),
            )
        }
    }
    val inputs = @Composable {
        Spacer(modifier = Modifier.height(8.dp))
        if (commandPresets.isNotEmpty()) {
            Text(stringResource(R.string.command_presets), fontWeight = FontWeight.Bold)
            OverflowLazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                uniqueItems(commandPresets, key = { it.id }) { preset ->
                    FilterChip(
                        selected = activePreset?.id == preset.id,
                        onClick = {
                            viewModel.broadcastCommandText = preset.command
                            viewModel.broadcastPreset = preset
                        },
                        label = { Text(preset.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.testTag("fleet.broadcast.preset.${preset.id}"),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = viewModel.broadcastCommandText,
            onValueChange = { viewModel.broadcastCommandText = it },
            label = { Text(stringResource(R.string.command)) },
            placeholder = { Text(stringResource(R.string.enter_bash_command_script_here)) },
            prefix = { Text("$ ", fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold) },
            textStyle = LocalTextStyle.current.copy(fontFamily = OmniFonts.mono, fontSize = 14.sp),
            modifier = Modifier.fillMaxWidth().testTag("fleet.broadcast.command"),
            // Multi-line scripts run as written; a single-line field flattened them.
            minLines = 1,
            maxLines = 6,
            shape = RoundedCornerShape(8.dp),
            colors = omniTextFieldColors()
        )
        BroadcastTargetPicker(viewModel, srvList, groups, tags, offlinePicks)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("fleet.broadcast.tmux")
                .toggleable(
                    value = viewModel.broadcastInTmux && !viewModel.broadcastSudo,
                    // A sudo password cannot be handed to a command in tmux, so the two do not combine.
                    enabled = !viewModel.isBroadcastExecuting && !viewModel.broadcastSudo,
                    role = Role.Switch,
                    onValueChange = viewModel::updateBroadcastInTmux,
                )
                .padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.run_in_tmux), fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.run_in_tmux_explained),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = viewModel.broadcastInTmux && !viewModel.broadcastSudo,
                onCheckedChange = null,
                enabled = !viewModel.isBroadcastExecuting && !viewModel.broadcastSudo,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        BroadcastSudoSwitch(viewModel, R.string.broadcast_sudo, R.string.broadcast_sudo_explained, "fleet.broadcast.sudo")
        BroadcastRollingControls(viewModel)
    }
    if (viewModel.fleetPushDialogOpen) {
        FleetPushDialog(
            viewModel = viewModel,
            targetCount = viewModel.fleetPushSnapshot.size,
            onPush = {
                val push = viewModel.fleetPushPick?.copy(destination = viewModel.fleetPushDestination.trim().ifEmpty { "~/" })
                if (push != null && viewModel.fleetPushSnapshot.isNotEmpty()) confirmPush(push, viewModel.fleetPushSnapshot)
            },
            onDismiss = {
                viewModel.closeFleetPushDialog()
                viewModel.clearFleetPushPick()
            },
        )
    }
    val runButton = @Composable {
        if (controlsExpanded) {
            OmniActionButton(
                label = if (viewModel.isBroadcastExecuting) stringResource(R.string.fleet_stop_broadcast)
                else pluralStringResource(R.plurals.fleet_run_on_hosts_count, selectedTargetCount, selectedTargetCount),
                onClick = { if (viewModel.isBroadcastExecuting) viewModel.stopFleetBroadcast() else confirmAndRunBroadcast(runSource) },
                modifier = Modifier.fillMaxWidth().testTag("fleet.broadcast.run"),
                containerColor = if (viewModel.isBroadcastExecuting) OmniTheme.status.error else OmniTheme.status.info,
                enabled = canRunOrStop,
            )
        } else {
            OmniActionButton(
                label = if (viewModel.isBroadcastExecuting) stringResource(R.string.fleet_stop_label)
                else stringResource(R.string.fleet_run_count, selectedTargetCount),
                onClick = { if (viewModel.isBroadcastExecuting) viewModel.stopFleetBroadcast() else confirmAndRunBroadcast(runSource) },
                modifier = Modifier.fillMaxWidth().testTag("fleet.broadcast.run"),
                containerColor = if (viewModel.isBroadcastExecuting) OmniTheme.status.error else OmniTheme.status.info,
                small = true,
                enabled = canRunOrStop,
            )
        }
    }
    val context = LocalContext.current
    val outputsHeader = @Composable {
        Column {
        // Once a run ends: retry the hosts that did not succeed, share every card as text, or clear.
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.execution_outputs), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                val historyLabel = stringResource(R.string.fleet_history)
                Text(
                    historyLabel,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
                        .clickable(role = Role.Button, onClickLabel = historyLabel) { viewModel.openFleetRunHistory() }
                        .padding(vertical = 4.dp).testTag("fleet.history"),
                )
            if (viewModel.broadcastResults.isNotEmpty() && !viewModel.isBroadcastExecuting) {
                    val retryable = viewModel.broadcastRetryableIds.size
                    if (retryable > 0) {
                        val retryLabel = stringResource(R.string.broadcast_retry_failed, retryable)
                        Text(
                            retryLabel,
                            fontSize = 11.sp,
                            color = OmniTheme.status.warn,
                            modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
                                .clickable(role = Role.Button, onClickLabel = retryLabel) { confirmRetryFailed() }
                                .padding(vertical = 4.dp).testTag("fleet.broadcast.retry"),
                        )
                    }
                    val shareLabel = stringResource(R.string.broadcast_share_output)
                    Text(
                        shareLabel,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
                            .clickable(role = Role.Button, onClickLabel = shareLabel) { shareFailure = shareFleetReport(context, viewModel.broadcastReport()) }
                            .padding(vertical = 4.dp).testTag("fleet.broadcast.share"),
                    )
            }
            }
        }
        shareFailure?.let { message ->
            OmniCard(modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("fleet.broadcast.share.error")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.broadcast_share_failed, message),
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        color = OmniTheme.status.error,
                    )
                    TextButton(onClick = { shareFailure = null }) { Text(stringResource(R.string.dismiss)) }
                }
            }
        }
        // A sudo run cancelled at its check was confirmed and then dropped: say so here, where
        // its outputs would have been (the check itself is already gone).
        viewModel.fleetSudoCancelledNotice?.let { notice ->
            OmniCard(modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("fleet.sudo.cancelled")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, modifier = Modifier.weight(1f), fontSize = 12.sp, color = OmniTheme.status.error)
                    TextButton(onClick = viewModel::dismissFleetSudoCancelledNotice) { Text(stringResource(R.string.dismiss)) }
                }
            }
        }
        // With one host there is nothing to narrow down.
        if (viewModel.broadcastResults.size > 1) {
            FleetOutputFilterBar(outputFilter, { outputFilter = it }, shown = shownResults.size, total = viewModel.broadcastResults.size)
        }
        }
    }
    val outputs = @Composable { modifier: Modifier ->
        OverflowLazyColumn(
            modifier = modifier.fillMaxWidth().padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            if (shownResults.isEmpty()) item {
                EmptyState(
                    stringResource(
                        if (viewModel.broadcastResults.isEmpty()) R.string.broadcast_no_output else R.string.no_matching_broadcast_results,
                    ),
                )
            }
            uniqueItems(FleetOutputGroups.group(shownResults), key = { it.first().serverId }) { same ->
                val item = same.first()
                BroadcastResultCard(
                    hosts = same,
                    allHosts = allHosts,
                    expanded = expandedOutputs[item.serverId] == true,
                    onToggle = { expandedOutputs[item.serverId] = expandedOutputs[item.serverId] != true },
                    keptChars = BROADCAST_OUTPUT_MAX_CHARS,
                    modifier = Modifier.animateItem(fadeInSpec = OmniMotion.effects(), placementSpec = OmniMotion.listPlacement, fadeOutSpec = OmniMotion.effects()),
                ) { accent ->
                    BroadcastHostFooter(viewModel, item, accent)
                    // A failed host's own Retry; a card of hosts that failed the same way retries them all.
                    if (!viewModel.isBroadcastExecuting && item.didNotSucceed) {
                        FleetRetryButton(same.size, accent, Modifier.testTag("fleet.output.${item.serverId}.retry")) {
                            confirmRetryFailed(same.map { it.serverId })
                        }
                    }
                }
            }
        }
    }
    val pageScroll = rememberScrollState()
    val inputsScroll = rememberScrollState()
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The headers and Run grow with the text size, so the room kept for them grows too.
        val inputsMaxHeight = (maxHeight - 210.dp * fontScale).coerceAtLeast(0.dp)
        // Opening the keyboard switches between the two, so they share one tree and differ only in
        // modifiers: rebuilding the focused command field would drop focus and close the keyboard.
        val onePage = maxHeight < 320.dp
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).then(if (onePage) Modifier.verticalScrollWithIndicators(pageScroll) else Modifier)) {
                header()
                if (controlsExpanded) {
                    Column(
                        if (onePage) Modifier else
                            Modifier.heightIn(max = inputsMaxHeight).verticalScrollWithIndicators(inputsScroll),
                    ) {
                        inputs()
                    }
                }
                if (!onePage) {
                    if (controlsExpanded) Spacer(modifier = Modifier.height(20.dp))
                    runButton()
                }
                Spacer(modifier = Modifier.height(8.dp))
                outputsHeader()
                outputs(if (onePage) Modifier.height(160.dp) else Modifier.weight(1f))
            }
            if (onePage) {
                Spacer(modifier = Modifier.height(8.dp))
                runButton()
            }
        }
    }

    // An alert's runbook (AppViewModel.openRunbook) asks to run through the Run button's own
    // confirmation once the hosts have loaded. A host that is offline stays picked with the
    // command filled in, for Run once it is back, rather than asking later out of the blue.
    SafeLaunchedEffect(viewModel.pendingRunbookConfirm, allHosts, srvList) {
        if (!viewModel.pendingRunbookConfirm) return@SafeLaunchedEffect
        if (allHosts.none { it.id in viewModel.broadcastTargetServerIds }) return@SafeLaunchedEffect
        viewModel.pendingRunbookConfirm = false
        if (srvList.any { it.id in viewModel.broadcastTargetServerIds }) confirmAndRunBroadcast(FleetRunHistory.SOURCE_RUNBOOK)
    }

    if (showPresetPicker) {
        ScriptPickerDialog(
            title = stringResource(R.string.choose_fleet_script),
            scripts = commandPresets,
            emptyText = stringResource(R.string.no_fleet_presets_saved_yet),
            onPick = { preset ->
                if (preset != null) {
                    viewModel.broadcastCommandText = preset.command
                    viewModel.broadcastPreset = preset
                }
                showPresetPicker = false
            },
            onDismiss = { showPresetPicker = false },
        )
    }

    if (showPresetEditor) {
        SharedScriptEditorDialog(
            existing = null,
            title = stringResource(R.string.save_script),
            initialCommand = viewModel.broadcastCommandText,
            initialCategory = "Fleet",
            defaultAvailableForQuick = false,
            defaultAvailableForFleet = true,
            onDismiss = { showPresetEditor = false },
            onSave = { draft ->
                viewModel.addQuickScript(
                    draft.emoji,
                    draft.name,
                    draft.command,
                    "cyan",
                    false,
                    draft.category,
                    availableForQuick = draft.availableForQuick,
                    availableForFleet = draft.availableForFleet,
                    targetOs = draft.targetOs,
                    targetSystem = draft.targetSystem,
                    notes = draft.notes,
                )
                showPresetEditor = false
            },
        )
    }

    if (showSaved) SavedTargetsDialog(viewModel) { showSaved = false }

    if (viewModel.fleetRunHistoryOpen) {
        FleetRunHistoryDialog(
            viewModel,
            allHosts,
            onDismiss = { viewModel.closeFleetRunHistory() },
            onRetry = { run, ids ->
                viewModel.closeFleetRunHistory()
                confirmHistoryRetry(run, ids)
            },
        )
    }

    if (viewModel.confirmClearBroadcastOutputs) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelClearBroadcastOutputs() },
            title = { Text(stringResource(R.string.clear_broadcast_output)) },
            text = { Text(stringResource(R.string.this_clears_the_visible_fleet_broadcast), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmClearBroadcastOutputs() },
                ) { Text(stringResource(R.string.clear), color = OmniTheme.status.error) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelClearBroadcastOutputs() }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** A Run waiting for its `{{placeholder}}` values: the hosts it runs on, those it leaves out, and its history source. */
data class BroadcastParamsRequest(
    val targets: List<ServerEntity>,
    val mismatched: List<ServerEntity>,
    val source: String,
)

/**
 * Whether Fleet's next command, or push, goes through sudo ([AppViewModel.broadcastSudo]): one
 * switch, shown with the command and in the push dialog under the words that fit each.
 */
@Composable
private fun BroadcastSudoSwitch(viewModel: AppViewModel, @androidx.annotation.StringRes label: Int, @androidx.annotation.StringRes explained: Int, tag: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .toggleable(
                value = viewModel.broadcastSudo,
                enabled = !viewModel.isBroadcastExecuting,
                role = Role.Switch,
                onValueChange = viewModel::updateBroadcastSudo,
            )
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), fontWeight = FontWeight.Bold)
            Text(stringResource(explained), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = viewModel.broadcastSudo,
            onCheckedChange = null,
            enabled = !viewModel.isBroadcastExecuting,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/**
 * Rolling runs: how many hosts start at a time, and whether failures stop the run: any, or more
 * than a share of the hosts. Credit: Komodo's batch deploys (moghtech/komodo#1080), and Ansible's
 * max_fail_percentage for the share.
 */
@Composable
private fun BroadcastRollingControls(viewModel: AppViewModel) {
    val idle = !viewModel.isBroadcastExecuting
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(stringResource(R.string.broadcast_rolling), fontWeight = FontWeight.Bold)
        Text(
            stringResource(R.string.broadcast_rolling_explained),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Wraps at large text sizes instead of pushing the last sizes off the screen.
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.broadcast_batch_size_label), fontSize = 12.sp, modifier = Modifier.padding(end = 2.dp))
            BROADCAST_BATCH_SIZES.forEach { size ->
                FilterChip(
                    selected = viewModel.broadcastBatchSize == size,
                    onClick = { viewModel.updateBroadcastBatchSize(size) },
                    enabled = idle,
                    label = { Text(if (size == 0) stringResource(R.string.broadcast_batch_all) else size.toString(), fontSize = 12.sp) },
                    modifier = Modifier.testTag("fleet.broadcast.batch.$size"),
                )
            }
        }
        if (viewModel.broadcastBatchSize > 0) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .testTag("fleet.broadcast.stop_on_failure")
                    .toggleable(
                        value = viewModel.broadcastStopOnFailure,
                        enabled = idle,
                        role = Role.Switch,
                        onValueChange = viewModel::updateBroadcastStopOnFailure,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.broadcast_stop_on_failure), fontSize = 13.sp)
                    Text(
                        if (viewModel.broadcastStopOnFailure && viewModel.broadcastFailurePercent > 0) {
                            stringResource(R.string.broadcast_stop_over_threshold_explained, viewModel.broadcastFailurePercent)
                        } else {
                            stringResource(R.string.broadcast_stop_on_failure_explained)
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = viewModel.broadcastStopOnFailure,
                    onCheckedChange = null,
                    enabled = idle,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (viewModel.broadcastStopOnFailure) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.broadcast_failures_allowed), fontSize = 12.sp, modifier = Modifier.padding(end = 2.dp))
                    BROADCAST_FAILURE_PERCENTS.forEach { percent ->
                        FilterChip(
                            selected = viewModel.broadcastFailurePercent == percent,
                            onClick = { viewModel.updateBroadcastFailurePercent(percent) },
                            enabled = idle,
                            label = {
                                Text(
                                    if (percent == 0) stringResource(R.string.broadcast_failures_none) else stringResource(R.string.broadcast_failures_percent, percent),
                                    fontSize = 12.sp,
                                )
                            },
                            modifier = Modifier.testTag("fleet.broadcast.failures.$percent"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun BroadcastTargetPicker(
    viewModel: AppViewModel,
    srvList: List<ServerEntity>,
    groups: List<String>,
    tags: List<String>,
    offlinePicks: List<ServerEntity>,
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    FleetTargetPicker(
        targets = viewModel.broadcastTargets,
        profiles = profiles,
        onTargetsChange = { updated ->
            viewModel.broadcastTargetMode = updated.mode
            if (viewModel.broadcastTargetServerIds.toSet() != updated.serverIds) {
                viewModel.broadcastTargetServerIds.clear()
                viewModel.broadcastTargetServerIds.addAll(updated.serverIds)
            }
            if (viewModel.broadcastTargetGroups.toSet() != updated.groups) {
                viewModel.broadcastTargetGroups.clear()
                viewModel.broadcastTargetGroups.addAll(updated.groups)
            }
            if (viewModel.broadcastTargetTags.toList() != updated.tags) {
                viewModel.broadcastTargetTags.clear()
                viewModel.broadcastTargetTags.addAll(updated.tags)
            }
            viewModel.broadcastTagsMatchAll = updated.allTags
        },
        srvList = srvList,
        groups = groups,
        tags = tags,
        offlinePicks = offlinePicks,
        pickable = viewModel::isFleetPickable,
        onlineHosts = viewModel::allOnlineHosts,
    )
}

/**
 * The target picker Broadcast and the schedule editor share (owner, 2026-12-12: schedules
 * could not pick hosts at all — only take Broadcast's picks or a saved set, so picking meant
 * leaving Schedules for Broadcast and coming back). Controlled: it renders [targets] and
 * reports every change through [onTargetsChange]; Broadcast backs it with its ViewModel
 * lists, a schedule with its editor state. Broadcast offers its saved sets from its
 * header menu; a schedule takes a set through its own quick-pick chips instead.
 * [pickable] decides which hosts a tap may newly pick: Broadcast only online-known
 * ones, a schedule every host, since it runs later.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun FleetTargetPicker(
    targets: FleetTargets,
    onTargetsChange: (FleetTargets) -> Unit,
    srvList: List<ServerEntity>,
    profiles: List<CredentialProfileEntity>,
    groups: List<String>,
    tags: List<String>,
    offlinePicks: List<ServerEntity>,
    pickable: (ServerEntity) -> Boolean,
    onlineHosts: (List<ServerEntity>) -> List<ServerEntity>,
) {
    val mode = targets.mode
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(8.dp)
    ) {
        // The choices go under the title where they do not fit beside it, so the last one is never cut.
        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.broadcast_targets),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((choice, label) in listOf(
                    FleetTargetMode.Servers to R.string.servers,
                    FleetTargetMode.Groups to R.string.groups,
                    FleetTargetMode.Tags to R.string.tags,
                )) {
                    FilterChip(
                        selected = mode == choice,
                        onClick = { onTargetsChange(targets.copy(mode = choice)) },
                        label = { Text(stringResource(label), fontSize = 11.sp) },
                        modifier = Modifier.testTag("broadcast.targets.${choice.name.lowercase()}"),
                    )
                }
            }
        }

        if (mode != FleetTargetMode.Tags || !targets.isEmpty) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                if (mode != FleetTargetMode.Tags) {
                    val allLabel = if (mode == FleetTargetMode.Servers) {
                        stringResource(R.string.all_online)
                    } else {
                        stringResource(R.string.all_groups)
                    }
                    Text(
                        allLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
                            .clickable(role = Role.Button, onClickLabel = allLabel) {
                                if (mode == FleetTargetMode.Servers) {
                                    onTargetsChange(targets.copy(serverIds = onlineHosts(srvList).map { it.id }.toSet()))
                                } else {
                                    onTargetsChange(targets.copy(groups = groups.toSet()))
                                }
                            }
                    )
                }
                if (!targets.isEmpty) {
                    val clearLabel = stringResource(R.string.clear)
                    Text(
                        clearLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = OmniTheme.status.error,
                        modifier = Modifier.testTag("fleet.targets.clear")
                            .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
                            .clickable(role = Role.Button, onClickLabel = clearLabel) {
                                onTargetsChange(targets.copy(serverIds = emptySet(), groups = emptySet(), tags = emptyList()))
                            },
                    )
                }
            }
        }

        if (mode == FleetTargetMode.Tags) {
            FleetTagPicker(
                tags = tags,
                pickedTags = targets.tags,
                tagsAll = targets.allTags,
                onToggleTag = { tag ->
                    val picked = targets.tags.any { it.equals(tag, ignoreCase = true) }
                    onTargetsChange(
                        targets.copy(
                            tags = if (picked) {
                                targets.tags.filterNot { it.equals(tag, ignoreCase = true) }
                            } else {
                                targets.tags + tag
                            },
                        ),
                    )
                },
                onTagsAllChange = { onTargetsChange(targets.copy(allTags = it)) },
                srvList = srvList,
                onlineHosts = onlineHosts,
            )
        } else if (mode == FleetTargetMode.Servers) {
            // A dialog picker instead of a horizontal chip strip: with more than a few hosts the
            // strip hides most of the fleet offscreen, so selection state becomes invisible.
            HostPickerField(
                label = stringResource(R.string.target_hosts),
                servers = srvList + offlinePicks,
                profiles = profiles,
                selectedIds = targets.serverIds,
                onToggle = { id ->
                    onTargetsChange(
                        targets.copy(
                            serverIds = if (id in targets.serverIds) targets.serverIds - id else targets.serverIds + id,
                        ),
                    )
                },
                isSelectable = pickable,
                onSelectAll = {
                    onTargetsChange(targets.copy(serverIds = onlineHosts(srvList).map { it.id }.toSet()))
                },
                onClear = { onTargetsChange(targets.copy(serverIds = emptySet())) },
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            // Groups stay as chips (there are few of them), but wrapped so all remain visible.
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                groups.forEach { group ->
                    val isChecked = group in targets.groups
                    ElevatedFilterChip(
                        selected = isChecked,
                        onClick = {
                            onTargetsChange(
                                targets.copy(groups = if (isChecked) targets.groups - group else targets.groups + group),
                            )
                        },
                        label = {
                            Text("$group (${onlineHosts(srvList).count { it.groupName == group }})", fontFamily = OmniFonts.mono, fontSize = 11.sp)
                        },
                    )
                }
            }
        }

        // Direction A: current picks as removable chips, so the dialog picker's state is
        // visible (and undoable) without reopening it. Only the active mode's picks show —
        // dormant picks from other modes stay in their pickers, not in this strip.
        // Removing calls the same toggles.
        val pickedHostsPlus = srvList + offlinePicks
        val pickedChips: List<Pair<String, () -> Unit>> =
            (if (mode == FleetTargetMode.Servers) {
                targets.serverIds.mapNotNull { id ->
                    val host = pickedHostsPlus.firstOrNull { it.id == id } ?: return@mapNotNull null
                    val label = if (pickable(host)) host.name else "${host.name} (offline)"
                    label to { onTargetsChange(targets.copy(serverIds = targets.serverIds - id)); Unit }
                }
            } else {
                emptyList()
            }) +
                (if (mode == FleetTargetMode.Groups) {
                    targets.groups.map { group ->
                        group to { onTargetsChange(targets.copy(groups = targets.groups - group)); Unit }
                    }
                } else {
                    emptyList()
                }) +
                (if (mode == FleetTargetMode.Tags) {
                    targets.tags.map { tag ->
                        tag to {
                            onTargetsChange(targets.copy(tags = targets.tags.filterNot { it.equals(tag, ignoreCase = true) }))
                            Unit
                        }
                    }
                } else {
                    emptyList()
                })
        if (pickedChips.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                pickedChips.forEach { (label, onRemove) ->
                    FilterChip(
                        selected = true,
                        onClick = onRemove,
                        label = { Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_target, label), modifier = Modifier.size(14.dp))
                        },
                    )
                }
            }
        }
    }
}

/** Tags as chips, each with how many online hosts carry it, and whether a host needs any or all of them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FleetTagPicker(
    tags: List<String>,
    pickedTags: List<String>,
    tagsAll: Boolean,
    onToggleTag: (String) -> Unit,
    onTagsAllChange: (Boolean) -> Unit,
    srvList: List<ServerEntity>,
    onlineHosts: (List<ServerEntity>) -> List<ServerEntity>,
) {
    if (tags.isEmpty()) {
        Text(
            stringResource(R.string.broadcast_no_tags),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp).testTag("broadcast.tags.none"),
        )
        return
    }
    FlowRow(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        tags.forEach { tag ->
            val picked = pickedTags.any { it.equals(tag, ignoreCase = true) }
            ElevatedFilterChip(
                selected = picked,
                onClick = { onToggleTag(tag) },
                label = {
                    Text("$tag (${onlineHosts(srvList).count { HostTags.has(it, tag) }})", fontFamily = OmniFonts.mono, fontSize = 11.sp)
                },
                modifier = Modifier.testTag("broadcast.tag.$tag"),
            )
        }
    }
    if (pickedTags.size > 1) {
        Row(modifier = Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.broadcast_tags_match), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilterChip(
                selected = !tagsAll,
                onClick = { onTagsAllChange(false) },
                label = { Text(stringResource(R.string.broadcast_tags_any), fontSize = 11.sp) },
                modifier = Modifier.testTag("broadcast.tags.any"),
            )
            FilterChip(
                selected = tagsAll,
                onClick = { onTagsAllChange(true) },
                label = { Text(stringResource(R.string.broadcast_tags_all), fontSize = 11.sp) },
                modifier = Modifier.testTag("broadcast.tags.all"),
            )
        }
    }
}

/** Fleet's saved target sets: tap one to pick its targets, save the current ones, or delete one. */
@Composable
private fun SavedTargetsDialog(viewModel: AppViewModel, onDismiss: () -> Unit) {
    val sets by viewModel.fleetTargetSets.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }
    val canSave = name.isNotBlank() && !viewModel.broadcastTargets.isEmpty
    val confirm = rememberVmConfirm(viewModel, "fleet.saved_targets")
    ConfirmHost(confirm)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.saved_targets_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                if (sets.isEmpty()) {
                    Text(stringResource(R.string.saved_targets_empty), fontSize = 12.sp, modifier = Modifier.testTag("saved_targets.empty"))
                }
                sets.forEach { set ->
                    val targets = FleetTargets.of(set)
                    OmniCard(
                        modifier = Modifier.fillMaxWidth().testTag("saved_targets.${set.id}"),
                        onClick = {
                            viewModel.loadFleetTargetSet(set)
                            onDismiss()
                        },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(set.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text(
                                    savedTargetsSummary(targets, servers),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ActionMenuButton(
                                actions = listOf(
                                    MenuAction(
                                        stringResource(R.string.delete),
                                        "saved_targets.${set.id}.delete",
                                        destructive = true,
                                    ) {
                                        confirm.ask(
                                            confirm.str(R.string.saved_targets_delete_title),
                                            confirm.str(R.string.saved_targets_delete_body, set.name),
                                            confirmLabel = confirm.str(R.string.delete),
                                        ) { viewModel.deleteFleetTargetSet(set.id) }
                                    },
                                ),
                                testTag = "saved_targets.${set.id}.more",
                                description = stringResource(R.string.more_actions_for, set.name),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(FleetTargets.MAX_NAME) },
                    label = { Text(stringResource(R.string.saved_targets_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("saved_targets.name"),
                )
                Text(stringResource(R.string.saved_targets_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    viewModel.saveFleetTargetSet(name)
                    name = ""
                },
                enabled = canSave,
                modifier = Modifier.testTag("saved_targets.save"),
            ) { Text(stringResource(R.string.saved_targets_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** What a saved set picks, in a line: its hosts by name, its groups, or its tags and how they combine. */
@Composable
internal fun savedTargetsSummary(targets: FleetTargets, servers: List<ServerEntity>): String = when (targets.mode) {
    FleetTargetMode.Servers -> servers.filter { it.id in targets.serverIds }.joinToString(", ") { it.name }
        .ifEmpty { stringResource(R.string.saved_targets_no_hosts) }
    FleetTargetMode.Groups -> stringResource(R.string.saved_targets_groups, targets.groups.sorted().joinToString(", "))
    FleetTargetMode.Tags -> stringResource(
        if (targets.allTags) R.string.saved_targets_tags_all else R.string.saved_targets_tags_any,
        targets.tags.joinToString(", "),
    )
}

/**
 * Picks a file on the phone and where it goes on each host. [onPush] goes on to the confirmation,
 * which lists the hosts; nothing is sent before it.
 */
@Composable
private fun FleetPushDialog(viewModel: AppViewModel, targetCount: Int, onPush: () -> Unit, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::pickFleetPushFile) }
    val pick = viewModel.fleetPushPick
    val destinationOk = FleetPush.validDestination(viewModel.fleetPushDestination)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.fleet_push_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                OutlinedButton(
                    onClick = { picker.launchOrTell(arrayOf("*/*"), context) },
                    enabled = !viewModel.fleetPushReading,
                    modifier = Modifier.fillMaxWidth().testTag("fleet.push.choose"),
                ) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(if (pick == null) R.string.fleet_push_choose else R.string.fleet_push_choose_other))
                }
                when {
                    viewModel.fleetPushReading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.fleet_push_reading), fontSize = 12.sp)
                    }
                    pick != null -> Text(
                        "${pick.fileName} · ${formatBytes(pick.size)}",
                        fontFamily = OmniFonts.mono,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("fleet.push.file"),
                    )
                }
                viewModel.fleetPushError?.let {
                    Text(it, color = OmniTheme.status.error, fontSize = 12.sp, modifier = Modifier.testTag("fleet.push.error"))
                }
                OutlinedTextField(
                    value = viewModel.fleetPushDestination,
                    onValueChange = { viewModel.fleetPushDestination = it },
                    label = { Text(stringResource(R.string.fleet_push_destination)) },
                    singleLine = true,
                    isError = !destinationOk,
                    supportingText = {
                        Text(stringResource(if (destinationOk) R.string.fleet_push_destination_help else R.string.fleet_push_bad_destination))
                    },
                    modifier = Modifier.fillMaxWidth().testTag("fleet.push.destination"),
                )
                BroadcastSudoSwitch(viewModel, R.string.fleet_push_sudo, R.string.fleet_push_sudo_explained, "fleet.push.sudo")
            }
        },
        confirmButton = {
            TextButton(
                onClick = onPush,
                enabled = pick != null && destinationOk && !viewModel.fleetPushReading && targetCount > 0,
                modifier = Modifier.testTag("fleet.push.next"),
            ) { Text(stringResource(R.string.fleet_push_to_hosts, targetCount)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Compact line chart with a labelled Y axis (0..[maxY]), baseline gridlines, the current value,
 * and real endpoint timestamps — so the trend reads clearly instead of being a bare line.
 *
 * With a [window] (start and end times) the points are placed by their time in it, each standing
 * for [bucketMs]: a stretch with no data breaks the line and is shaded, a lone point is a dot, and
 * the labels are the window's ends. Without one, points are evenly spaced (a live sparkline).
 * [countText] replaces the "N samples" heading, and the chart is read out as what it holds.
 */
@Composable
fun MetricLineChart(
    points: List<Float>,
    timestamps: List<Long> = emptyList(),
    modifier: Modifier = Modifier,
    color: Color = OmniTheme.status.info,
    label: String = "CPU",
    unit: String = "%",
    maxY: Float = 100f,
    window: Pair<Long, Long>? = null,
    bucketMs: Long = HOUR_MS,
    countText: String? = null,
) {
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    // The Y labels get the room they need at this font scale: at font 1.8 a fixed 28 dp gutter cut
    // "100" to "10", and three labels no longer fit the 56 dp height. Measured with the style the
    // labels are drawn in, at the font's own line height: the theme's is for body text, and three of
    // those are taller than the chart at any size. The chart and its endpoint labels start after the
    // same width.
    val axisStyle = LocalTextStyle.current.copy(fontSize = 10.sp, lineHeight = TextUnit.Unspecified, fontFamily = OmniFonts.mono)
    val measurer = rememberTextMeasurer()
    val axisLabels = listOf("${maxY.toInt()}", "${(maxY / 2).toInt()}", "0").map { measurer.measure(it, axisStyle) }
    val density = LocalDensity.current
    val axisWidth = with(density) { (axisLabels.maxOf { it.size.width } + 4.dp.roundToPx()).toDp().coerceAtLeast(28.dp) }
    val chartHeight = with(density) { axisLabels.sumOf { it.size.height }.toDp().coerceAtLeast(56.dp) }
    val endpointLabels = remember(timestamps, window) {
        chartEndpointLabels(window?.let { listOf(it.first, it.second) } ?: timestamps)
    }
    val layout = remember(points, timestamps, window, bucketMs, maxY) {
        window?.let { (start, end) ->
            chartLayout(points.zip(timestamps) { value, ts -> TimedMetricPoint(ts, value) }, start, end, bucketMs, maxY)
        }
    }
    // Tap/drag inspection: the nearest reading to the touch, shown in the header and marked
    // on the chart. Cleared when the data changes under the finger. Window-mode points are
    // resolved once per data change (not per drag event); live sparklines resolve by index.
    val timedPoints = remember(points, timestamps, window) {
        window?.let { (start, end) ->
            points.zip(timestamps) { value, ts -> TimedMetricPoint(ts, value) }
                .filter { it.timestamp in start..end }
                .sortedBy { it.timestamp }
        } ?: emptyList()
    }
    var inspected by remember(points, timestamps, window) { mutableStateOf<InspectedChartPoint?>(null) }
    fun inspectAt(fraction: Float): InspectedChartPoint? {
        val f = fraction.coerceIn(0f, 1f)
        if (window != null) {
            return nearestTimedChartPoint(timedPoints, window.first, window.second, maxY, f)
        }
        if (points.size < 2) return null
        val index = (f * (points.size - 1)).roundToInt().coerceIn(0, points.size - 1)
        return InspectedChartPoint(
            x = index.toFloat() / (points.size - 1),
            y = (points[index] / maxY).coerceIn(0f, 1f),
            value = points[index],
            timestamp = timestamps.getOrNull(index),
        )
    }
    val inspectedPoint = inspected
    val inspectedTime = remember(inspectedPoint?.timestamp, window, timestamps) {
        inspectedPoint?.timestamp?.let { ts ->
            val span = window?.let { it.second - it.first }
                ?: if (timestamps.size >= 2) timestamps.last() - timestamps.first() else 0L
            val pattern = when {
                span >= DAY_MS -> "MMM d HH:mm"
                span < HOUR_MS -> "HH:mm:ss"
                else -> "HH:mm"
            }
            SimpleDateFormat(pattern, Locale.getDefault()).apply { timeZone = TimeZone.getDefault() }.format(Date(ts))
        }
    }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            // "1 samples" is the first thing shown after connecting to a host, which is exactly
            // when someone is deciding whether this app is careful.
            Text(
                "$label · ${countText ?: "${points.size} ${if (points.size == 1) "sample" else "samples"}"}",
                fontSize = 10.sp,
                color = axisColor,
                fontFamily = OmniFonts.mono,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                if (inspectedPoint != null) {
                    val base = "${inspectedPoint.value.toInt()}$unit"
                    if (inspectedTime != null) "$base · $inspectedTime" else base
                } else {
                    points.lastOrNull()?.let { "${it.toInt()}$unit" } ?: "—"
                },
                fontSize = 10.sp, color = color, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (inspectedPoint != null) {
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                } else {
                    Modifier
                },
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth().height(chartHeight)) {
            Column(
                Modifier.fillMaxHeight().width(axisWidth).padding(end = 4.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${maxY.toInt()}", style = axisStyle, color = axisColor, softWrap = false)
                Text("${(maxY / 2).toInt()}", style = axisStyle, color = axisColor, softWrap = false)
                Text("0", style = axisStyle, color = axisColor, softWrap = false)
            }
            val grid = OmniTheme.status.grid
            val gapShade = grid.copy(alpha = 0.3f)
            val description = layout?.let {
                stringResource(
                    R.string.history_chart_description,
                    label,
                    countText ?: points.size.toString(),
                    pluralStringResource(R.plurals.history_runs, it.segments.size, it.segments.size),
                )
            }
            val described = if (description != null) Modifier.semantics { contentDescription = description } else Modifier
            var chartModifier = Modifier.fillMaxHeight().weight(1f).then(described)
            if (points.isNotEmpty() && (window == null || timedPoints.isNotEmpty())) {
                chartModifier = chartModifier
                    .pointerInput(points, timestamps, window, maxY) {
                        detectTapGestures { offset -> inspected = inspectAt(offset.x / size.width) }
                    }
                    .pointerInput(points, timestamps, window, maxY) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset -> inspected = inspectAt(offset.x / size.width) },
                            onHorizontalDrag = { change, _ ->
                                val hit = inspectAt(change.position.x / size.width)
                                if (hit != null) {
                                    inspected = hit
                                    change.consume()
                                }
                            },
                        )
                    }
            }
            Canvas(chartModifier) {
                // Spans with no data, under everything else.
                layout?.gaps?.forEach { (from, to) ->
                    drawRect(gapShade, topLeft = Offset(from * size.width, 0f), size = Size((to - from) * size.width, size.height))
                }
                // Baseline gridlines at 0 / 50 / 100.
                listOf(0f, 0.5f, 1f).forEach { f ->
                    val y = size.height * f
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                }
                if (layout != null) {
                    val stroke = 1.5.dp.toPx()
                    layout.segments.forEach { run ->
                        if (run.size == 1) {
                            val p = run.single()
                            drawCircle(color, radius = stroke * 1.5f, center = Offset(p.x * size.width, size.height - p.y * size.height))
                        } else {
                            val path = Path()
                            run.forEachIndexed { i, p ->
                                val x = p.x * size.width
                                val y = size.height - p.y * size.height
                                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(path, color = color, style = Stroke(width = stroke))
                        }
                    }
                } else if (points.size > 1) {
                    val path = Path()
                    val dx = size.width / (points.size - 1)
                    points.forEachIndexed { i, p ->
                        val x = i * dx
                        val y = size.height - (p / maxY).coerceIn(0f, 1f) * size.height
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color = color, style = Stroke(width = 1.5.dp.toPx()))
                }
                inspected?.let { p ->
                    val x = p.x * size.width
                    val y = size.height - p.y * size.height
                    drawLine(color.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                    drawCircle(color.copy(alpha = 0.25f), radius = 5.dp.toPx(), center = Offset(x, y))
                    drawCircle(color, radius = 3.dp.toPx(), center = Offset(x, y))
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = axisWidth),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(endpointLabels.first, fontSize = 10.sp, color = axisColor, fontFamily = OmniFonts.mono)
            Text(endpointLabels.second, fontSize = 10.sp, color = axisColor, fontFamily = OmniFonts.mono)
        }
    }
}

/**
 * Under a broadcast card's output: why the host ended as it did or what it waits for, and what can
 * be done about it (reconnect to a dropped tmux run, attach to a running one, or deal with a host
 * that has no tmux).
 */
@Composable
private fun BroadcastHostFooter(viewModel: AppViewModel, item: BroadcastResultItem, accent: Color) {
    item.note?.let {
        Text(
            it,
            fontSize = 11.sp,
            color = accent,
            modifier = Modifier.padding(top = 6.dp).testTag("fleet.broadcast.${item.serverId}.note"),
        )
    }
    val actions = buildList {
        when (item.status) {
            BroadcastStatus.Reconnecting -> add(stringResource(R.string.reconnect_now) to { viewModel.reconnectBroadcastHost(item.serverId) })
            BroadcastStatus.Detached -> add(stringResource(R.string.reconnect) to { viewModel.reconnectBroadcastHost(item.serverId) })
            BroadcastStatus.Running -> if (item.tmuxRunId != null) {
                add(stringResource(R.string.attach) to { viewModel.attachBroadcastTmux(item.serverId) })
            }
            BroadcastStatus.NeedsTmux -> {
                add(stringResource(R.string.install_tool, "tmux") to { viewModel.installTmuxForBroadcast(item.serverId) })
                add(stringResource(R.string.run_without_tmux) to { viewModel.runBroadcastHostWithoutTmux(item.serverId) })
            }
            BroadcastStatus.Success, BroadcastStatus.Failure, BroadcastStatus.Waiting, BroadcastStatus.NotRun -> Unit
        }
    }
    if (actions.isNotEmpty()) {
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.forEach { (label, onClick) -> OmniActionButton(label = label, onClick = onClick, containerColor = accent, small = true) }
        }
    }
}

/**
 * Retry on a result card whose hosts did not succeed: "Retry" for one host, "Retry these 3" for a
 * card of [count] hosts that failed the same way (owner, 2026-12-04: "retry individually as well as
 * retry all failed").
 */
@Composable
private fun FleetRetryButton(count: Int, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(Modifier.padding(top = 6.dp)) {
        OmniActionButton(
            label = if (count == 1) stringResource(R.string.broadcast_retry_host) else stringResource(R.string.broadcast_retry_group, count),
            onClick = onClick,
            containerColor = accent,
            small = true,
            modifier = modifier,
        )
    }
}

/** Shares a Fleet run's [report] (the live run's or one from the history) as text and a file; returns the failure's message, or null when it shared. */
private fun shareFleetReport(context: android.content.Context, report: String): String? =
    runCatching {
        TextShare.share(
            context,
            report,
            subject = context.resources.getString(R.string.broadcast_share_subject),
            fileName = "omniterm-fleet-run.txt",
            chooserTitle = context.resources.getString(R.string.broadcast_share_chooser),
            cacheFolder = "shared-text",
        )
    }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }

/** A host's status colour on its result card. */
@Composable
private fun broadcastAccent(status: BroadcastStatus): Color = when (status) {
    BroadcastStatus.Running -> OmniTheme.status.info
    BroadcastStatus.Success -> OmniTheme.status.ok
    BroadcastStatus.Failure -> OmniTheme.status.error
    BroadcastStatus.Reconnecting, BroadcastStatus.Detached, BroadcastStatus.NeedsTmux, BroadcastStatus.NotRun -> OmniTheme.status.warn
    BroadcastStatus.Waiting -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * Narrows a run's result cards, in Broadcast and in the run history: a text to find in a host's
 * name, output or note, and the hosts that did not succeed only. Says how many of the hosts show.
 */
@Composable
private fun FleetOutputFilterBar(filter: FleetOutputFilter, onChange: (FleetOutputFilter) -> Unit, shown: Int, total: Int) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OmniFilterField(
                value = filter.query,
                onValueChange = { onChange(filter.copy(query = it)) },
                placeholder = stringResource(R.string.fleet_outputs_search),
                modifier = Modifier.weight(1f).testTag("fleet.outputs.search"),
            )
            FilterChip(
                selected = filter.failedOnly,
                onClick = { onChange(filter.copy(failedOnly = !filter.failedOnly)) },
                label = { Text(stringResource(R.string.fleet_outputs_failed_only), fontSize = 12.sp) },
                modifier = Modifier.testTag("fleet.outputs.failed"),
            )
        }
        if (filter.isOn) {
            Text(
                if (shown == 0) stringResource(R.string.fleet_outputs_none_match) else pluralStringResource(R.plurals.fleet_outputs_showing, total, shown, total),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp).testTag("fleet.outputs.showing"),
            )
        }
    }
}

/**
 * A result, in Broadcast and in the run history: the host's name, or for [hosts] that ended the
 * same way ([FleetOutputGroups]) their count and each name in its host colour; the status; the
 * output when [expanded] (at most [keptChars] of it kept); and [footer] in the status colour below.
 */
@Composable
private fun BroadcastResultCard(
    hosts: List<BroadcastResultItem>,
    allHosts: List<ServerEntity>,
    expanded: Boolean,
    onToggle: () -> Unit,
    keptChars: Int,
    modifier: Modifier = Modifier,
    footer: @Composable (accent: Color) -> Unit,
) {
    val item = hosts.first()
    val shared = hosts.size > 1
    val accent = broadcastAccent(item.status)
    // Direction A: a hairline output row, not a card. One line collapsed; expanded keeps
    // the same output box and footer actions.
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("fleet.output.${item.serverId}")
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).clickable(onClick = onToggle),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = if (expanded) stringResource(R.string.collapse_output) else stringResource(R.string.expand_output),
                    tint = MaterialTheme.colorScheme.primary,
                )
                if (!shared) {
                    IdentitySwatch(hostAccent(allHosts, item.serverId, MaterialTheme.colorScheme.surface))
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    if (shared) pluralStringResource(R.plurals.broadcast_same_result, hosts.size, hosts.size) else item.serverName,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    fontFamily = OmniFonts.ui,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!shared) TunnelRouteBadge(item.serverId, modifier = Modifier.padding(start = 6.dp), compact = true)
                // A retry's result says which attempt on its hosts it is.
                if (item.attempt > 1) {
                    Text(
                        stringResource(R.string.broadcast_attempt, item.attempt),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp).testTag("fleet.output.${item.serverId}.attempt"),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (item.status == BroadcastStatus.Running || item.status == BroadcastStatus.Reconnecting) {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = accent)
                }
                Text(
                    stringResource(item.status.label),
                    fontSize = 10.sp,
                    color = accent,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        if (shared) {
            Text(
                hosts.joinToString(", ") { it.serverName },
                fontSize = 12.sp,
                fontFamily = OmniFonts.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp).testTag("fleet.output.${item.serverId}.hosts"),
            )
        }
        if (expanded) {
            val placeholder = stringResource(
                when (item.status) {
                    BroadcastStatus.Running, BroadcastStatus.Reconnecting -> R.string.broadcast_waiting_for_output
                    BroadcastStatus.Waiting -> R.string.broadcast_waiting_for_batch
                    BroadcastStatus.Success -> R.string.broadcast_done_no_output
                    else -> R.string.broadcast_no_output
                },
            )
            val truncatedLine = stringResource(R.string.broadcast_output_truncated, keptChars)
            StreamOutputBox(
                buildString {
                    if (item.truncated) appendLine(truncatedLine)
                    append(item.output.ifBlank { placeholder })
                },
                modifier = Modifier.heightIn(min = 72.dp, max = 260.dp),
                look = StreamOutputLook.Terminal,
                fontSize = 12.sp,
            )
        }
        footer(accent)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(top = 10.dp))
    }
}

/** A run's result as the history list words it: "3 of 4 succeeded". */
@Composable
private fun fleetRunOutcome(summary: FleetRunSummary): String =
    stringResource(R.string.fleet_history_succeeded, summary.succeeded, summary.hosts)

@Composable
private fun fleetRunSourceLabel(source: String): String? = when (source) {
    FleetRunHistory.SOURCE_RETRY -> stringResource(R.string.fleet_history_source_retry)
    FleetRunHistory.SOURCE_RUNBOOK -> stringResource(R.string.fleet_history_source_runbook)
    FleetRunHistory.SOURCE_AUTOMATION -> stringResource(R.string.fleet_history_source_automation)
    FleetRunHistory.SOURCE_MCP -> stringResource(R.string.fleet_history_source_mcp)
    FleetRunHistory.SOURCE_SCHEDULE -> stringResource(R.string.fleet_history_source_schedule)
    FleetRunHistory.SOURCE_ALERT -> stringResource(R.string.fleet_history_source_alert)
    else -> null
}

/**
 * The history's filters, in the order they are offered: a retry counts as a Broadcast run, and a
 * runbook an alert ran on its own as a runbook.
 */
private val FLEET_RUN_GROUPS = listOf(
    FleetRunHistory.SOURCE_FLEET, FleetRunHistory.SOURCE_SCHEDULE, FleetRunHistory.SOURCE_RUNBOOK, FleetRunHistory.SOURCE_AUTOMATION,
    FleetRunHistory.SOURCE_MCP,
)

private fun fleetRunGroup(source: String): String = when (source) {
    FleetRunHistory.SOURCE_RETRY -> FleetRunHistory.SOURCE_FLEET
    FleetRunHistory.SOURCE_ALERT -> FleetRunHistory.SOURCE_RUNBOOK
    else -> source
}

/** A run's line in the history: when, how it went (or how far it is), and who started it. */
@Composable
private fun fleetRunLine(summary: FleetRunSummary): String = listOfNotNull(
    formatShortDateTime(summary.run.startedAt),
    if (summary.running > 0) stringResource(R.string.fleet_history_running, summary.hosts - summary.running, summary.hosts)
    else fleetRunOutcome(summary),
    fleetRunSourceLabel(summary.run.source),
).joinToString(" · ")

/**
 * Fleet's run history: the newest [FleetRunHistory.KEEP_RUNS] runs, kept on this device only. A
 * run another app or an AI assistant started shows while it runs. A run opens to its hosts'
 * results, to share, delete, or put back into Broadcast; [AppViewModel.openFleetRunKey] opens one
 * straight away.
 */
@Composable
internal fun FleetRunHistoryDialog(
    viewModel: AppViewModel,
    allHosts: List<ServerEntity>,
    onDismiss: () -> Unit,
    // Null where Fleet's own Run confirmation is not at hand (an alert's run, opened from the
    // alerts popup): the run's details show without Retry, which Fleet offers.
    onRetry: ((FleetRunEntity, List<Int>) -> Unit)?,
    // The run to open at once, and what to do once it is open: Fleet's own request by default.
    openRunKey: String? = viewModel.openFleetRunKey,
    onOpened: () -> Unit = viewModel::consumeOpenFleetRun,
) {
    val runs by viewModel.fleetRunHistory.collectAsStateWithLifecycle()
    // The open run and the clear confirm are VM-held (fleetHistoryOpenRunId/
    // pendingFleetHistoryClear): rotation rebuilds this dialog around them.
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    SafeLaunchedEffect(Unit) { viewModel.endStaleLiveRuns() }
    val wanted = openRunKey
    SafeLaunchedEffect(wanted, runs) {
        if (wanted == null || runs.isEmpty()) return@SafeLaunchedEffect
        val match = runs.firstOrNull { it.run.runKey == wanted }
        if (match != null) {
            viewModel.openFleetHistoryRun(match.run.id)
        } else {
            // A run saved a moment ago can reach this list just after it opens. Each new list
            // restarts this wait, so the run opens when it arrives; it ends at the limit, and the
            // list stays, for a run that is gone. Without it the list opened in the run's place.
            delay(OPEN_RUN_WAIT_MS)
        }
        onOpened()
    }
    // Leaving the history clears the VM-held open run, so the next open starts at the list
    // (the details' Back button returns to it via openFleetHistoryRun(null) instead).
    val dismissHistory = {
        viewModel.openFleetHistoryRun(null)
        onDismiss()
    }
    val open = viewModel.fleetHistoryOpenRunId?.let { id -> runs.firstOrNull { it.run.id == id } }
    if (open != null) {
        FleetRunDetailsDialog(viewModel, open, allHosts, onBack = { viewModel.openFleetHistoryRun(null) }, onDone = dismissHistory, onRetry = onRetry)
        return
    }
    AlertDialog(
        onDismissRequest = dismissHistory,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.fleet_history_title), modifier = Modifier.weight(1f))
                if (runs.isNotEmpty()) {
                    ActionMenuButton(
                        actions = listOf(
                            MenuAction(stringResource(R.string.fleet_history_clear), "fleet.history.clear", destructive = true) {
                                viewModel.beginFleetHistoryClear()
                            },
                        ),
                        testTag = "fleet.history.more",
                        description = stringResource(R.string.more_actions_for, stringResource(R.string.fleet_history_title)),
                    )
                }
            }
        },
        text = {
            val groups = FLEET_RUN_GROUPS.filter { group -> runs.any { fleetRunGroup(it.run.source) == group } }
            val shown = runs.filter { filter == null || fleetRunGroup(it.run.source) == filter }
            if (runs.isEmpty()) {
                Text(stringResource(R.string.fleet_history_empty), modifier = Modifier.testTag("fleet.history.empty"))
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (groups.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = filter == null,
                            onClick = { filter = null },
                            label = { Text(stringResource(R.string.fleet_history_filter_all), fontSize = 12.sp) },
                            modifier = Modifier.testTag("fleet.history.filter.all"),
                        )
                        for (group in groups) {
                            FilterChip(
                                selected = filter == group,
                                onClick = { filter = group },
                                label = {
                                    Text(
                                        fleetRunSourceLabel(group) ?: stringResource(R.string.fleet_history_filter_fleet),
                                        fontSize = 12.sp,
                                    )
                                },
                                modifier = Modifier.testTag("fleet.history.filter.$group"),
                            )
                        }
                    }
                }
                if (shown.isEmpty()) {
                    Text(stringResource(R.string.fleet_history_filter_empty), modifier = Modifier.testTag("fleet.history.filter.empty"))
                }
                OverflowLazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).testTag("fleet.history.list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    uniqueItems(shown, key = { it.run.id }) { summary ->
                        val accent = when {
                            summary.running > 0 -> OmniTheme.status.info
                            summary.hosts > 0 && summary.succeeded == summary.hosts -> OmniTheme.status.ok
                            summary.succeeded == 0 -> OmniTheme.status.error
                            else -> OmniTheme.status.warn
                        }
                        OmniCard(
                            modifier = Modifier.fillMaxWidth().testTag("fleet.history.run.${summary.run.id}"),

                            onClick = { viewModel.openFleetHistoryRun(summary.run.id) },
                        ) {
                            Text(
                                summary.run.pushedFile?.let { viewModel.fleetPushHeading(it, summary.run.command) }
                                    ?: summary.run.scriptName ?: summary.run.command.lineSequence().first(),
                                fontFamily = if (summary.run.scriptName == null && summary.run.pushedFile == null) OmniFonts.mono else null,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(fleetRunLine(summary), fontSize = 11.sp, color = accent)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismissHistory) { Text(stringResource(R.string.close)) } },
    )
    if (viewModel.pendingFleetHistoryClear) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelFleetHistoryClear() },
            title = { Text(stringResource(R.string.fleet_history_clear_title)) },
            text = { Text(stringResource(R.string.fleet_history_clear_message), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmFleetHistoryClear() },
                    modifier = Modifier.testTag("fleet.history.clear.confirm"),
                ) { Text(stringResource(R.string.clear), color = OmniTheme.status.error) }
            },
            dismissButton = { TextButton(onClick = { viewModel.cancelFleetHistoryClear() }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * One run from the history: its command, when it ran, and each host's result, each attempt of a
 * retried host. Its hosts whose last attempt did not succeed can be retried ([onRetry]), one card's
 * or all of them, whoever started the run, when it can be run again as it ran ([FleetRetry.problem]).
 */
@Composable
private fun FleetRunDetailsDialog(
    viewModel: AppViewModel,
    summary: FleetRunSummary,
    allHosts: List<ServerEntity>,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onRetry: ((FleetRunEntity, List<Int>) -> Unit)?,
) {
    val run = summary.run
    val context = LocalContext.current
    // Followed, not read once: a run another app started fills in as its hosts finish.
    val hosts by remember(run.id) { viewModel.fleetRunResultsFlow(run.id) }.collectAsStateWithLifecycle<List<BroadcastResultItem>?>(null)
    val running = summary.running > 0
    // A result by its host and attempt: a retried host has one for each.
    val expanded = remember(run.id) { mutableStateMapOf<String, Boolean>() }
    val retryProblem = if (viewModel.isOnBroadcastCards(run.runKey)) null else FleetRetry.problem(run)
    val canRetry = onRetry != null && !running && !viewModel.isBroadcastExecuting && retryProblem == null
    val hostIds = remember(allHosts) { allHosts.mapTo(HashSet()) { it.id } }
    var filter by remember(run.id) { mutableStateOf(FleetOutputFilter()) }
    // Why the last Share failed, kept in the dialog it was tapped in.
    var shareFailure by remember(run.id) { mutableStateOf<String?>(null) }
    // The delete confirm is VM-held (pendingFleetRunDeleteId, keyed by this run's id).
    AlertDialog(
        onDismissRequest = onBack,
        title = { Text(run.scriptName ?: stringResource(R.string.fleet_history_run_title)) },
        text = {
            OverflowLazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("fleet.history.details"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    if (run.pushedFile != null) {
                        Text(viewModel.fleetPushHeading(run.pushedFile, run.command), fontSize = 12.sp)
                    } else {
                        Text(viewModel.fleetPrompt(run.sudo) + run.command, fontFamily = OmniFonts.mono, fontSize = 12.sp)
                    }
                    Text(
                        listOfNotNull(
                            if (running) {
                                stringResource(R.string.fleet_history_running_since, formatDateTime(run.startedAt))
                            } else {
                                stringResource(
                                    R.string.fleet_history_ran_at,
                                    formatDateTime(run.startedAt),
                                    formatTook(run.finishedAt - run.startedAt),
                                )
                            },
                            fleetRunSourceLabel(run.source),
                            if (run.sudo) stringResource(R.string.fleet_history_sudo) else null,
                        ).joinToString(" · "),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (run.pushedFile == null && ScriptParams.hasParams(run.command)) {
                        Text(
                            stringResource(R.string.fleet_history_values_not_kept),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    val retryableAll = hosts?.let(FleetRetry::retryable).orEmpty()
                    // A run's host may have been deleted or left out of Fleet since: only the ones here can run.
                    val retryable = retryableAll.filter { it.serverId in hostIds }
                    val retryCards = hosts?.let { loaded ->
                        FleetOutputGroups.group(loaded).count { card ->
                            card.any { it.didNotSucceed && FleetRetry.isLatest(it, loaded) && it.serverId in hostIds }
                        }
                    } ?: 0
                    if (onRetry == null && retryable.isNotEmpty() && !running) {
                        // Opened over the alerts: a retry needs Fleet's Run confirmation.
                        Text(
                            stringResource(R.string.fleet_history_retry_in_fleet),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp).testTag("fleet.history.retry.inFleet"),
                        )
                    }
                    if (onRetry != null && retryableAll.isNotEmpty() && !running) {
                        if (retryProblem != null) {
                            Text(
                                stringResource(retryProblem),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp).testTag("fleet.history.retry.problem"),
                            )
                        } else if (retryCards == 0) {
                            Text(
                                stringResource(R.string.fleet_retry_no_hosts),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp).testTag("fleet.history.retry.gone"),
                            )
                        } else if (retryCards > 1) {
                            Row(Modifier.padding(top = 6.dp)) {
                                OmniActionButton(
                                    label = stringResource(R.string.broadcast_retry_failed, retryable.size),
                                    onClick = { onRetry(run, retryable.map { it.serverId }) },
                                    containerColor = OmniTheme.status.warn,
                                    small = true,
                                    enabled = canRetry,
                                    modifier = Modifier.testTag("fleet.history.retry"),
                                )
                            }
                        }
                    }
                }
                val loaded = hosts
                if (loaded == null) {
                    item { CircularProgressIndicator(modifier = Modifier.size(20.dp)) }
                } else {
                    val shown = filter.apply(loaded)
                    if (loaded.size > 1) {
                        item { FleetOutputFilterBar(filter, { filter = it }, shown = shown.size, total = loaded.size) }
                    }
                    uniqueItems(FleetOutputGroups.group(shown), key = { "${it.first().serverId}.${it.first().attempt}" }) { same ->
                        val item = same.first()
                        val key = "${item.serverId}.${item.attempt}"
                        BroadcastResultCard(
                            hosts = same,
                            allHosts = allHosts,
                            expanded = expanded[key] == true,
                            onToggle = { expanded[key] = expanded[key] != true },
                            keptChars = FleetRunHistory.OUTPUT_CHARS,
                        ) { accent ->
                            item.note?.let { Text(it, fontSize = 11.sp, color = accent, modifier = Modifier.padding(top = 6.dp)) }
                            // Only a host's last attempt is retried, and only on a host that is still here.
                            val again = same.filter { it.didNotSucceed && FleetRetry.isLatest(it, loaded) && it.serverId in hostIds }
                            if (canRetry && again.isNotEmpty()) {
                                FleetRetryButton(again.size, accent, Modifier.testTag("fleet.history.output.${item.serverId}.retry")) {
                                    onRetry?.invoke(run, again.map { it.serverId })
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { hosts?.let { loaded -> shareFailure = shareFleetReport(context, viewModel.fleetRunReport(run, loaded)) } },
                enabled = hosts != null,
                modifier = Modifier.testTag("fleet.history.share"),
            ) { Text(stringResource(R.string.share)) }
        },
        dismissButton = {
            Row {
                GroupedActionMenuButton(
                    groups = listOf(
                        MenuGroup(
                            R.string.action_group_run,
                            buildList {
                                // A push's file is not kept, so only a command can be used again.
                                if (run.pushedFile == null) {
                                    add(
                                        MenuAction(
                                            stringResource(R.string.fleet_history_load),
                                            "fleet.history.load",
                                            enabled = hosts != null && !viewModel.isBroadcastExecuting,
                                        ) {
                                            viewModel.loadFleetRunIntoBroadcast(run, hosts.orEmpty().map { it.serverId })
                                            onDone()
                                        },
                                    )
                                }
                            },
                        ),
                        MenuGroup(
                            R.string.action_group_remove,
                            listOf(
                                // A run still going would only save itself again; it can go once it ends.
                                MenuAction(
                                    stringResource(R.string.delete),
                                    "fleet.history.delete",
                                    enabled = !running,
                                    destructive = true,
                                ) { viewModel.beginFleetRunDelete(run.id) },
                            ),
                        ),
                    ),
                    testTag = "fleet.history.details.more",
                    description = stringResource(R.string.more_actions_for, run.scriptName ?: stringResource(R.string.fleet_history_run_title)),
                )
                TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            }
        },
    )
    shareFailure?.let { message ->
        AlertDialog(
            onDismissRequest = { shareFailure = null },
            text = { Text(stringResource(R.string.broadcast_share_failed, message), modifier = Modifier.testTag("fleet.history.share.error")) },
            confirmButton = { TextButton(onClick = { shareFailure = null }) { Text(stringResource(R.string.close)) } },
        )
    }
    if (viewModel.pendingFleetRunDeleteId == run.id) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelFleetRunDelete() },
            title = { Text(stringResource(R.string.fleet_history_delete_title)) },
            text = { Text(stringResource(R.string.fleet_history_delete_message), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    // Deletes and returns to the list (confirmFleetRunDelete clears the open run).
                    onClick = { viewModel.confirmFleetRunDelete() },
                    modifier = Modifier.testTag("fleet.history.delete.confirm"),
                ) { Text(stringResource(R.string.delete), color = OmniTheme.status.error) }
            },
            dismissButton = { TextButton(onClick = { viewModel.cancelFleetRunDelete() }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * Heuristic check for commands that commonly destroy data or take hosts down. Returns a warning
 * string for the broadcast confirmation dialog, or null when nothing suspicious matched. This is
 * a guard rail, not a sandbox — an empty result does not mean the command is safe.
 */
internal fun fleetCommandDangerWarning(command: String): String? {
    val hits = commandDangerHits(command)
    if (hits.isEmpty()) return null
    return "This command looks destructive (${hits.joinToString(", ")}) and will run on every host listed above."
}

/** How long History waits for a run it was asked to open that is not in its list yet. */
private const val OPEN_RUN_WAIT_MS = 3_000L

/**
 * The 24 h uptime line for a host, or null when it has no usable metrics to draw: derived from
 * the host's reported kernel uptime, so nothing before the boot is claimed.
 */
internal fun uptimeLine(online: Boolean, uptimeSeconds: Long?): String? {
    if (!online || uptimeSeconds == null) return null
    val hours = (uptimeSeconds / 3600L).toInt()
    return when {
        hours >= 24 -> "24H UPTIME · up >24h"
        hours >= 1 -> "24H UPTIME · booted ${hours}h ago"
        else -> "24H UPTIME · booted ${(uptimeSeconds / 60L).coerceAtLeast(1L)}m ago"
    }
}

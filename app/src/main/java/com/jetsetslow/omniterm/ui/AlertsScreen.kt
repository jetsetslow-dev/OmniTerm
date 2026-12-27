package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.*
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import kotlin.math.roundToInt

@Composable
fun AlertsToolView(viewModel: AppViewModel) {
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    // 0: Firing alerts, 1: Rules Config, 2: History — VM-held so the global swipe gesture can page it.
    val shownTab = viewModel.activeAlertsTab
    val pages = rememberSubtabPages(shownTab, 4) { viewModel.activeAlertsTab = it }
    val alerts by viewModel.activeAlerts.collectAsStateWithLifecycle()
    val alertHistory by viewModel.alertHistory.collectAsStateWithLifecycle()
    val rules by viewModel.alertRules.collectAsStateWithLifecycle()
    val serversList by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val scripts by viewModel.quickScripts.collectAsStateWithLifecycle()
    val snmpDevices by viewModel.snmpDevices.collectAsStateWithLifecycle()
    val proxmoxServers by viewModel.proxmoxServers.collectAsStateWithLifecycle()
    val deviceNames = rememberDeviceNames(viewModel)
    val measurementSystem = viewModel.measurementSystem

    // A runbook's run opens here, over the alerts, rather than on Fleet's screen: [shownRun] keeps
    // the history open, [runToOpen] opens that run's details once.
    var shownRun by remember { mutableStateOf<String?>(null) }
    var runToOpen by remember { mutableStateOf<String?>(null) }
    if (shownRun != null) {
        FleetRunHistoryDialog(
            viewModel, serversList,
            onDismiss = { shownRun = null; runToOpen = null },
            onRetry = null,
            openRunKey = runToOpen,
            onOpened = { runToOpen = null },
        )
    }
    // Rules still fire with notifications blocked, but nothing reaches the shade — a working feature
    // the user cannot see. Re-read on every resume so returning from system settings updates it.
    val context = LocalContext.current
    val (notificationsAllowed, askForNotifications) = rememberNotificationAccess()
    // A mute can expire without a database emission (for example while the host is offline), so a
    // lightweight minute tick keeps the Active/Muted partition honest even with no telemetry.
    val now by rememberResumedMinuteTick()


    ToolScaffold(
        viewModel = viewModel,
        title = stringResource(R.string.alerts_center),
        onAdd = if (shownTab == 1) { { viewModel.openAlertRuleEditor(null) } } else null
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            ColumnAboveList {
                // Honest scope: rules are evaluated by the in-app telemetry poller, so alerts only
                // fire while OmniTerm is open. There is no background/push delivery.
                OmniCard(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.in_app_monitoring), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(
                                    if (viewModel.alertsEnabled) stringResource(R.string.global_alerts_are_on) else stringResource(R.string.global_alerts_are_off),
                                    fontSize = 11.sp,
                                    color = if (viewModel.alertsEnabled) MaterialTheme.colorScheme.onSurfaceVariant else OmniTheme.status.error,
                                )
                            }
                            Switch(
                                checked = viewModel.alertsEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.saveAlertsEnabled(enabled)
                                    // Asked when alerts are turned on, so the system prompt arrives with
                                    // the context that explains it. Turning alerts off asks nothing.
                                    if (enabled) askForNotifications()
                                },
                            )
                        }
                        Text(
                            stringResource(R.string.rules_are_checked_on_each_metrics),
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        AlertForwardingRow(viewModel)
                    }
                }

                AlertNotificationBlockedNote(viewModel.alertsEnabled, notificationsAllowed)

                ManualRefreshErrorBanner(viewModel, Modifier.padding(bottom = 8.dp))
            }

            val visibleAlerts = alerts.filter { OpenAlerts.isFiring(it, now) }
            val acknowledgedAlerts = alerts.filter { OpenAlerts.isAcknowledged(it, now) }
            val mutedAlerts = alerts.filter { OpenAlerts.isMuted(it, now) }
            val pausedAlerts = alerts.filter { OpenAlerts.isPaused(it) }

            SubtabRow(pages, scrollableWhenOverflow = true) {
                Tab(selected = shownTab == 0, onClick = { viewModel.activeAlertsTab = 0 }) { Text(stringResource(R.string.active, visibleAlerts.size), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                Tab(selected = shownTab == 1, onClick = { viewModel.activeAlertsTab = 1 }) { Text(stringResource(R.string.rules), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                Tab(selected = shownTab == 2, onClick = { viewModel.activeAlertsTab = 2 }) { Text(stringResource(R.string.history), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                Tab(selected = shownTab == 3, onClick = { viewModel.activeAlertsTab = 3 }) { Text(stringResource(R.string.health_scoring), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SubtabPager(pages, Modifier.fillMaxWidth().weight(1f)) { activeTab ->
                Column(modifier = Modifier.fillMaxSize()) {
                    if (activeTab == 0) {
                        if (visibleAlerts.isEmpty() && mutedAlerts.isEmpty() && pausedAlerts.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.no_active_alert_incidents), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                                if (visibleAlerts.isNotEmpty()) {
                                    item {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(onClick = { viewModel.acknowledgeAllAlerts() }) { Text(stringResource(R.string.ack_all)) }
                                        }
                                    }
                                }
                                items(visibleAlerts) { alert ->
                                    val srv = serversList.find { it.id == alert.serverId }
                                    val accentColor = if (alert.acknowledged) OmniTheme.status.muted
                                                      else if (alert.severity == "CRITICAL") OmniTheme.status.error
                                                      else OmniTheme.status.warn
                                    OmniCard(modifier = Modifier.fillMaxWidth().alpha(if (alert.acknowledged) 0.6f else 1f), ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(alert.metricName, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (alert.acknowledged) OmniTheme.status.muted else Color.Unspecified)
                                                }
                                                Text(if (alert.acknowledged) stringResource(R.string.acknowledged) else alert.severity,
                                                    color = if (alert.acknowledged) OmniTheme.status.muted else if (alert.severity == "CRITICAL") OmniTheme.status.error else OmniTheme.status.warn,
                                                    fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                                            }
                                            Text(
                                                stringResource(R.string.threshold_current, alertMetricDisplay(alert.metricName, alert.thresholdValue, measurementSystem, threshold = true), alertMetricDisplay(alert.metricName, alert.currentValue, measurementSystem)),
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                deviceNames[alert.serverId]?.let { stringResource(R.string.alert_device_subject, it) } ?: stringResource(R.string.server, srv?.name ?: "server"),
                                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            val runbook = rules.find { it.id == alert.ruleId }?.runbookScriptId
                                                ?.let { id -> scripts.find { it.id == id } }
                                            alert.runbookRunKey?.let { runKey ->
                                                Text(
                                                    stringResource(R.string.alert_runbook_ran, runbook?.name ?: stringResource(R.string.alert_runbook)),
                                                    fontSize = 12.sp,
                                                    color = OmniTheme.status.info,
                                                    modifier = Modifier
                                                        .clickable {
                                                            shownRun = runKey
                                                            runToOpen = runKey
                                                        }
                                                        .padding(vertical = 4.dp)
                                                        .testTag("alert.runbook.ran"),
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                                if (runbook != null && alert.serverId > 0) {
                                                    TextButton(
                                                        onClick = { viewModel.openRunbook(alert.ruleId, alert.serverId) },
                                                        modifier = Modifier.testTag("alert.runbook"),
                                                    ) { Text(stringResource(R.string.alert_runbook_run, runbook.name), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                                }
                                                if (!alert.acknowledged) {
                                                    TextButton(onClick = { viewModel.acknowledgeAlert(alert.id) }) { Text(stringResource(R.string.acknowledge)) }
                                                }
                                                TextButton(onClick = { viewModel.muteAlertForOneHour(alert.id) }) { Text(stringResource(R.string.mute_1h)) }
                                            }
                                        }
                                    }
                                }
                                if (mutedAlerts.isNotEmpty()) {
                                    item {
                                        Text(stringResource(R.string.muted_incidents),
                                            fontWeight = FontWeight.Bold,
                                            color = OmniTheme.status.accent,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                                        )
                                    }
                                    items(mutedAlerts) { alert ->
                                        val srv = serversList.find { it.id == alert.serverId }
                                        OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                                    Text(alert.metricName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                                    Text(stringResource(R.string.muted), color = OmniTheme.status.accent, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                                                }
                                                Text(
                                                    deviceNames[alert.serverId]?.let { stringResource(R.string.alert_device_subject, it) } ?: stringResource(R.string.server_2, srv?.name ?: "server"),
                                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                Text(stringResource(R.string.until, formatShortDateTime(alert.mutedUntil)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                                    TextButton(onClick = { viewModel.unmuteAlert(alert.id) }) { Text(stringResource(R.string.unmute)) }
                                                }
                                            }
                                        }
                                    }
                                }
                                pausedIncidents(pausedAlerts, serversList, deviceNames, measurementSystem)
                                if (acknowledgedAlerts.isNotEmpty()) {
                                    item {
                                        Text(
                                            pluralStringResource(R.plurals.acknowledged_incident_s_hidden_until_recovery, acknowledgedAlerts.size, acknowledgedAlerts.size),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    } else if (activeTab == 1) {
                        OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                            item {
                                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(stringResource(R.string.default_alert_rules), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                            Text(
                                                stringResource(R.string.cpu_memory_disk_90_latency_250ms, formatTemperature(80f, measurementSystem)),
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Switch(
                                            checked = viewModel.alertPresetsEnabled,
                                            onCheckedChange = { on ->
                                                if (on) {
                                                    confirm.ask(
                                                        confirm.str(R.string.enable_default_rules),
                                                        confirm.str(R.string.this_creates_editable_all_hosts_alert),
                                                        confirmLabel = confirm.str(R.string.enable),
                                                        destructive = false,
                                                    ) {
                                                        viewModel.toggleAlertPresets(true)
                                                    }
                                                } else {
                                                    confirm.ask(
                                                        confirm.str(R.string.disable_default_rules),
                                                        confirm.str(R.string.this_removes_the_default_cpu_memory),
                                                        confirmLabel = confirm.str(R.string.disable),
                                                    ) {
                                                        viewModel.toggleAlertPresets(false)
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            if (rules.isEmpty()) item { EmptyState(stringResource(R.string.no_alert_rules)) }
                            items(rules) { r ->
                                val srv = serversList.find { it.id == r.serverId }
                                // A rule for one host carries that host's colour; one for all hosts has none.
                                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(r.metricName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                            val targetName = if (r.serverId == 0) "All Hosts" else srv?.name ?: deviceNames[r.serverId] ?: "host"
                                            val shownThreshold = alertMetricDisplay(r.metricName, r.thresholdValue, measurementSystem, threshold = true)
                                            Text(
                                                when (r.metricName) {
                                                    EndpointChecks.TLS_EXPIRY -> stringResource(R.string.tls_rule_summary, targetName, shownThreshold)
                                                    // Every timed check alerts the same way: a failure, or a slow reply.
                                                    EndpointChecks.URL_CHECK, EndpointChecks.PING, EndpointChecks.TCP_PORT, EndpointChecks.DNS_CHECK ->
                                                        stringResource(R.string.url_rule_summary, targetName, shownThreshold, r.triggerWindow)
                                                    HostChecks.SCRUB_AGE -> stringResource(R.string.host_check_rule_summary_scrub, targetName, shownThreshold)
                                                    HostChecks.BACKUP_AGE -> stringResource(R.string.host_check_rule_summary_backup, targetName, shownThreshold)
                                                    in HostChecks.ALL -> when {
                                                        !HostChecks.isYesNo(r.metricName) -> stringResource(R.string.threshold_for, targetName, shownThreshold, r.triggerWindow)
                                                        r.triggerWindow == "0m" -> stringResource(R.string.host_check_rule_summary_now, targetName)
                                                        else -> stringResource(R.string.host_check_rule_summary_after, targetName, r.triggerWindow)
                                                    }
                                                    DeviceChecks.SNMP_UPS_BATTERY_LOW -> stringResource(R.string.device_rule_summary_battery, targetName, shownThreshold, r.triggerWindow)
                                                    in DeviceChecks.ALL ->
                                                        if (r.triggerWindow == "0m") stringResource(R.string.host_check_rule_summary_now, targetName)
                                                        else stringResource(R.string.host_check_rule_summary_after, targetName, r.triggerWindow)
                                                    else -> stringResource(R.string.threshold_for, targetName, shownThreshold, r.triggerWindow)
                                                },
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            if (r.metricName == HostChecks.SCRIPT_CHECK) {
                                                val name = ScriptChecks.scriptId(r)?.let { id -> scripts.find { it.id == id }?.name }
                                                Text(
                                                    stringResource(R.string.script_check_rule_script, name ?: stringResource(R.string.script_check_no_script)),
                                                    fontSize = 11.sp,
                                                    color = if (name == null) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            r.runbookScriptId?.let { id -> scripts.find { it.id == id } }?.let { book ->
                                                Text(
                                                    stringResource(if (r.runbookAuto) R.string.alert_rule_runbook_auto else R.string.alert_rule_runbook, book.name),
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            if (!r.enabled) {
                                                Text(stringResource(R.string.alert_rule_off_note), fontSize = 11.sp, color = OmniTheme.status.warn)
                                            } else if (EndpointChecks.isEndpointMetric(r.metricName)) {
                                                RuleCheckLines(r, serversList, viewModel.endpointCheckResults) { EndpointChecks.breached(r, it) }
                                            } else if (HostChecks.isHostCheck(r.metricName)) {
                                                RuleCheckLines(r, serversList, viewModel.hostCheckResults) { HostChecks.breached(r.metricName, it, r.thresholdValue) }
                                            } else if (DeviceChecks.isDeviceCheck(r.metricName)) {
                                                DeviceRuleCheckLine(r, viewModel.hostCheckResults[r.id to r.serverId])
                                            }
                                            if (r.notes.isNotBlank()) {
                                                Text(r.notes, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                                            }
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            // A rule can be paused, and one restored switched off turned on.
                                            val onLabel = stringResource(R.string.alert_rule_on)
                                            Switch(
                                                checked = r.enabled,
                                                onCheckedChange = { viewModel.updateAlertRule(r.copy(enabled = it)) },
                                                modifier = Modifier.testTag("alertRule.enabled.${r.id}").semantics { contentDescription = onLabel },
                                            )
                                            IconButton(onClick = { viewModel.openAlertRuleEditor(r) }) {
                                                Icon(Icons.Filled.Edit, stringResource(R.string.edit_rule_cd), tint = OmniTheme.status.info)
                                            }
                                            IconButton(onClick = {
                                                confirm.ask(confirm.str(R.string.delete_rule), confirm.str(R.string.delete_the_alert_rule_for, r.metricName, srv?.name ?: deviceNames[r.serverId] ?: "this host"), confirmLabel = confirm.str(R.string.delete)) {
                                                    viewModel.deleteAlertRule(r)
                                                }
                                            }) {
                                                Icon(Icons.Filled.Delete, stringResource(R.string.delete_rule_cd), tint = OmniTheme.status.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else if (activeTab == 2) {
                        if (alertHistory.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.no_alert_history_yet), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                                item {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = {
                                            confirm.ask(confirm.str(R.string.clear_history_3), confirm.str(R.string.delete_all_alert_history), confirmLabel = confirm.str(R.string.clear)) {
                                                viewModel.clearAlertHistory()
                                            }
                                        }) { Text(stringResource(R.string.clear_history)) }
                                    }
                                }
                                items(alertHistory) { item ->
                                    val accent = when {
                                        item.status == "muted" -> OmniTheme.status.accent
                                        item.status == "resolved" -> OmniTheme.status.ok
                                        item.severity == "CRITICAL" -> OmniTheme.status.error
                                        else -> OmniTheme.status.warn
                                    }
                                    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(item.metricName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                                    Text(item.serverName, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                                Text(item.status.uppercase(), color = accent, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                            }
                                            Text(
                                                stringResource(R.string.current_threshold_2, alertMetricDisplay(item.metricName, item.currentValue, measurementSystem), alertMetricDisplay(item.metricName, item.thresholdValue, measurementSystem, threshold = true)) +
                                                    item.severity,
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                stringResource(R.string.triggered_recorded, formatShortDateTime(item.triggeredTime), formatShortDateTime(item.historyTime)),
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            // When its host's auto refresh paused it, and when the next check after resumed it.
                                            if (item.pausedAt > 0) {
                                                Text(
                                                    if (item.resumedAt >= item.pausedAt) {
                                                        stringResource(R.string.alert_history_paused_resumed, formatShortDateTime(item.pausedAt), formatShortDateTime(item.resumedAt))
                                                    } else {
                                                        stringResource(R.string.alert_history_paused, formatShortDateTime(item.pausedAt))
                                                    },
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.testTag("alertHistory.paused.${item.activeAlertId}"),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxSize().verticalScrollWithIndicators(rememberScrollState())) {
                            HealthScoringCard(viewModel)
                        }
                    }
                }
            }
        }
    }

    AlertRuleEditorDialog(viewModel)

}

/**
 * The target field of a phone-side check: its [label], an example as [placeholder], and a [hint]
 * shown while it is blank, or always when [hintAlways].
 */
private class EndpointTargetField(val label: Int, val placeholder: String, val hint: Int?, val hintAlways: Boolean = false)

private fun endpointTargetField(metricName: String): EndpointTargetField = when (metricName) {
    EndpointChecks.TLS_EXPIRY -> EndpointTargetField(R.string.tls_target_label, "example.com:443", R.string.tls_target_blank_hint)
    EndpointChecks.PING -> EndpointTargetField(R.string.ping_target_label, "192.168.1.1", R.string.ping_target_blank_hint)
    EndpointChecks.TCP_PORT -> EndpointTargetField(R.string.tcp_target_label, "5432 or db.lan:5432", R.string.tcp_target_hint, hintAlways = true)
    EndpointChecks.DNS_CHECK -> EndpointTargetField(R.string.dns_target_label, "nas.lan or nas.lan@192.168.1.1", R.string.dns_target_hint, hintAlways = true)
    else -> EndpointTargetField(R.string.url_target_label, "https://example.com/health", null)
}

/** The hint under the metric picker for a host check, or null for other metrics. */
private fun hostCheckHint(metricName: String): Int? = when (metricName) {
    HostChecks.HOST_OFFLINE -> R.string.host_check_hint_offline
    HostChecks.FAILED_SERVICES -> R.string.host_check_hint_failed_services
    HostChecks.CONTAINER_PROBLEMS -> R.string.host_check_hint_containers
    HostChecks.STORAGE_HEALTH -> R.string.host_check_hint_storage
    HostChecks.SCRUB_AGE -> R.string.host_check_hint_scrub
    HostChecks.UPS_ON_BATTERY -> R.string.host_check_hint_ups
    HostChecks.REBOOT_REQUIRED -> R.string.host_check_hint_reboot
    HostChecks.SCRIPT_CHECK -> R.string.host_check_hint_script
    HostChecks.BACKUP_AGE -> R.string.host_check_hint_backup
    HostChecks.IMAGE_UPDATES -> R.string.host_check_hint_images
    else -> null
}

/** The hint under the metric picker for a device check, or null for other metrics. */
private fun deviceCheckHint(metricName: String): Int? = when (metricName) {
    DeviceChecks.SNMP_INTERFACE_DOWN -> R.string.device_check_hint_interface
    DeviceChecks.SNMP_UPS_ON_BATTERY -> R.string.device_check_hint_on_battery
    DeviceChecks.SNMP_UPS_BATTERY_LOW -> R.string.device_check_hint_battery_low
    DeviceChecks.PROXMOX_BACKUP_FAILED -> R.string.device_check_hint_backup
    DeviceChecks.PROXMOX_GUEST_STOPPED -> R.string.device_check_hint_guests
    else -> null
}

/** What a device check last saw, or that it has not been checked yet. A breaching reading shows in amber. */
@Composable
private fun DeviceRuleCheckLine(rule: AlertRuleEntity, result: EndpointChecks.Result?) {
    val picked = DeviceChecks.picked(rule.target)
    // Guests are kept by VM ID.
    val watched = picked.joinToString(", ") { if (DeviceChecks.isProxmox(rule.metricName)) "VM $it" else it }.ifEmpty { null }
    val over = result?.value?.let { DeviceChecks.breached(rule.metricName, it, rule.thresholdValue) } == true
    Text(
        listOfNotNull(watched, result?.summary ?: stringResource(R.string.endpoint_not_checked_yet)).joinToString(" · "),
        fontSize = 11.sp,
        color = if (over) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("alertRule.check.${rule.id}"),
    )
}

/**
 * The fields of a Backup Age rule: the tool, then what it reads and the password, each labelled
 * for that tool. [error] is why the rule cannot be saved yet.
 */
@Composable
private fun BackupTargetFields(
    target: BackupChecks.Target,
    onTarget: (BackupChecks.Target) -> Unit,
    secret: String,
    onSecret: (String) -> Unit,
    error: String?,
) {
    val tool = target.tool
    Text(stringResource(R.string.backup_tool))
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BackupChecks.Tool.entries.forEach { t ->
            FilterChip(selected = tool == t, onClick = { onTarget(target.copy(tool = t)) }, label = { Text(t.label) })
        }
    }
    val (placeholder, filterLabel, filterPlaceholder) = when (tool) {
        BackupChecks.Tool.RESTIC -> Triple("/srv/restic or sftp:nas:/restic", R.string.backup_filter_restic, "nas")
        BackupChecks.Tool.BORG -> Triple("/srv/borg or ssh://nas/./borg", R.string.backup_filter_borg, "nas-*")
        BackupChecks.Tool.PBS -> Triple("backup@pbs@pbs.lan:store", R.string.backup_filter_pbs, "vm/100")
        BackupChecks.Tool.VZDUMP -> Triple("/var/lib/vz/dump", R.string.backup_filter_vzdump, "100")
    }
    OutlinedTextField(
        value = target.repository,
        onValueChange = { onTarget(target.copy(repository = it.replace("\n", ""))) },
        label = { Text(stringResource(if (tool == BackupChecks.Tool.VZDUMP) R.string.backup_dump_folder else R.string.backup_repository)) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        isError = error != null,
        supportingText = (error ?: if (tool == BackupChecks.Tool.VZDUMP) stringResource(R.string.backup_dump_folder_hint) else null)?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth().testTag("alertRule.backup.repository"),
    )
    OutlinedTextField(
        value = target.filter,
        onValueChange = { onTarget(target.copy(filter = it.replace("\n", ""))) },
        label = { Text(stringResource(filterLabel)) },
        placeholder = { Text(filterPlaceholder) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("alertRule.backup.filter"),
    )
    if (tool != BackupChecks.Tool.VZDUMP) {
        OutlinedTextField(
            value = target.settingsFile,
            onValueChange = { onTarget(target.copy(settingsFile = it.replace("\n", ""))) },
            label = { Text(stringResource(R.string.backup_settings_file)) },
            placeholder = { Text("/etc/restic/env") },
            singleLine = true,
            supportingText = { Text(stringResource(R.string.backup_settings_file_hint)) },
            modifier = Modifier.fillMaxWidth().testTag("alertRule.backup.settings"),
        )
    }
    if (tool == BackupChecks.Tool.PBS) {
        OutlinedTextField(
            value = target.fingerprint,
            onValueChange = { onTarget(target.copy(fingerprint = it.replace("\n", ""))) },
            label = { Text(stringResource(R.string.backup_fingerprint)) },
            singleLine = true,
            supportingText = { Text(stringResource(R.string.backup_fingerprint_hint)) },
            modifier = Modifier.fillMaxWidth().testTag("alertRule.backup.fingerprint"),
        )
    }
    if (tool != BackupChecks.Tool.VZDUMP) {
        OmniPasswordField(
            value = secret,
            onValueChange = { onSecret(it.replace("\n", "")) },
            label = stringResource(if (tool == BackupChecks.Tool.PBS) R.string.backup_password_pbs else R.string.backup_password),
            modifier = Modifier.fillMaxWidth().testTag("alertRule.backup.password"),
        )
        Text(stringResource(R.string.backup_password_hint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * What a TLS, URL or host-check rule last saw on each of its hosts, a few hosts at most. A rule
 * for all hosts names each host; a rule for one host just says what it saw. A reading [breached]
 * accepts shows in amber.
 */
@Composable
private fun RuleCheckLines(
    rule: AlertRuleEntity,
    servers: List<ServerEntity>,
    results: Map<Pair<Int, Int>, EndpointChecks.Result>,
    breached: (Float) -> Boolean,
) {
    val hosts = servers.filter { rule.serverId == 0 || it.id == rule.serverId }
    val seen = hosts.mapNotNull { host -> results[rule.id to host.id]?.let { host to it } }
    Column(Modifier.testTag("alertRule.check.${rule.id}")) {
        if (seen.isEmpty()) {
            Text(
                listOfNotNull(
                    if (rule.metricName == HostChecks.BACKUP_AGE) backupRuleLabel(rule) else rule.target.ifBlank { null },
                    stringResource(R.string.endpoint_not_checked_yet),
                ).joinToString(" · "),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        seen.take(3).forEach { (host, result) ->
            val over = result.value?.let(breached) == true
            Text(
                (if (rule.serverId == 0) "${host.name}: " else "") +
                    listOf(result.target, result.summary).filter { it.isNotBlank() }.joinToString(" · "),
                fontSize = 11.sp,
                color = if (over) OmniTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (seen.size > 3) {
            Text("+${seen.size - 3}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


@Composable
fun AlertRuleEditorDialog(viewModel: AppViewModel) {
    viewModel.alertRuleDrafts.current?.let { draft ->
        val confirm = rememberConfirm()
        ConfirmHost(confirm)
        val scripts by viewModel.quickScripts.collectAsStateWithLifecycle()
        val serversList by viewModel.servers.collectAsStateWithLifecycle()
        val snmpDevices by viewModel.snmpDevices.collectAsStateWithLifecycle()
        val proxmoxServers by viewModel.proxmoxServers.collectAsStateWithLifecycle()
        val profiles by viewModel.profiles.collectAsStateWithLifecycle()
        val deviceNames = rememberDeviceNames(viewModel)
        val measurementSystem = viewModel.measurementSystem
        val existing = draft.initial
        // Creating supports multiple hosts (one rule per host, or id 0 = "All hosts"); editing an
        // existing rule keeps its single-host identity, so the picker becomes single-select.
        val selectedSrvIds = draft.selectedSrvIds
        var metricSelect by draft.metricSelectState
        var threshInput by draft.threshInputState
        var severitySelect by draft.severitySelectState
        var windowSelect by draft.windowSelectState
        var notesInput by draft.notesInputState
        var targetInput by draft.targetInputState
        var pingCountInput by draft.pingCountInputState
        var mountInput by draft.mountInputState
        var checkScriptId by draft.checkScriptIdState
        var backupTarget by draft.backupTargetState
        var backupSecret by draft.backupSecretState
        var runbookId by draft.runbookIdState
        var runbookAuto by draft.runbookAutoState
        var runbookNotify by draft.runbookNotifyState
        // A device check is about one SNMP device or Proxmox server ([AlertSubjects]), not a host.
        var deviceSubject by draft.deviceSubjectState
        val pickedItems = draft.pickedItems
        val deviceMetric = DeviceChecks.isDeviceCheck(metricSelect)
        val deviceError = when {
            !deviceMetric -> null
            deviceSubject == null -> stringResource(R.string.alert_rule_pick_device)
            else -> DeviceChecks.problem(metricSelect, DeviceChecks.encodePicked(pickedItems))
        }
        var pickingCheckScript by draft.pickingCheckScriptState
        var pickingRunbook by draft.pickingRunbookState
        var mountMenuOpen by remember { mutableStateOf(false) }
        val sortedScripts = scripts.sortedWith(compareBy<QuickScriptEntity> { it.name.lowercase() }.thenBy { it.id })
        val checkScript = checkScriptId?.let { id -> scripts.find { it.id == id } }
        val runbook = runbookId?.let { id -> scripts.find { it.id == id } }
        // A rule whose threshold silently fell back to a default is a rule that never fires when the
        // user expects it to, so refuse to save instead of guessing.
        val thresholdError = alertThresholdError(threshInput, metricSelect, measurementSystem)
        val targetError = alertTargetError(metricSelect, targetInput, selectedSrvIds)
        val pingCountError = alertPingCountError(metricSelect, pingCountInput)
        // A check runs unattended every minute, so only a script that reads can be one. The
        // danger scan is remembered on the command: it runs on every recomposition otherwise.
        val checkScriptHits = remember(checkScript?.command) {
            checkScript?.let { commandDangerHits(it.command) }.orEmpty()
        }
        val scriptError = if (metricSelect == HostChecks.SCRIPT_CHECK) {
            ScriptChecks.problem(checkScript, checkScriptHits)
        } else {
            null
        }
        val backupError = if (metricSelect == HostChecks.BACKUP_AGE) BackupChecks.problem(backupTarget) else null
        // Likewise a runbook the alert runs on its own.
        val runbookHits = remember(runbook?.command) {
            runbook?.let { commandDangerHits(it.command) }.orEmpty()
        }
        val runbookError = runbook?.takeIf { runbookAuto }
            ?.let { UnattendedScripts.problem(it, runbookHits, UnattendedScripts.Runner.ALERT) }
        val discardSubject = stringResource(R.string.discard_subject_alert_rule)
        val alertRuleDirty = draft.isDirty()
        fun attemptDismissAlertRule() {
            if (alertRuleDirty) {
                confirm.askDiscardUnsavedEdits(discardSubject) { viewModel.closeAlertRuleEditor(draft) }
            } else {
                viewModel.closeAlertRuleEditor(draft)
            }
        }

        AlertDialog(
            onDismissRequest = { attemptDismissAlertRule() },
            title = { Text(if (existing == null) stringResource(R.string.add_alert_rule_trigger) else stringResource(R.string.edit_alert_rule)) },
            text = {
                // Fourteen metrics, a hint and the fields outgrow a phone screen: scroll, so the
                // last fields are never cut off.
                Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!deviceMetric) HostPickerField(
                        label = if (existing == null) "Hosts" else "Host",
                        servers = serversList,
                        profiles = profiles,
                        selectedIds = selectedSrvIds.toSet(),
                        singleSelect = existing != null,
                        allHostsOption = true,
                        onToggle = { id ->
                            if (existing != null) {
                                selectedSrvIds.clear(); selectedSrvIds.add(id)
                            } else if (id == 0) {
                                // "All hosts" is exclusive of concrete picks.
                                selectedSrvIds.clear(); selectedSrvIds.add(0)
                            } else {
                                selectedSrvIds.remove(0)
                                if (!selectedSrvIds.remove(id)) selectedSrvIds.add(id)
                            }
                        },
                    )
                    fun selectMetric(opt: String) {
                        if (metricSelect == opt) return
                        metricSelect = opt
                        threshInput = when (opt) {
                            "Latency" -> "250"
                            "Temperature" ->
                                celsiusToDisplay(80f, measurementSystem).toString()
                            EndpointChecks.TLS_EXPIRY -> "14"
                            EndpointChecks.URL_CHECK -> "2000"
                            EndpointChecks.PING -> "200"
                            EndpointChecks.TCP_PORT -> "1000"
                            EndpointChecks.DNS_CHECK -> "500"
                            in HostChecks.ALL -> HostChecks.defaultThreshold(opt).roundToInt().toString()
                            in DeviceChecks.ALL -> DeviceChecks.defaultThreshold(opt).roundToInt().toString()
                            else -> "90"
                        }
                        // A device of the other kind, and its items, do not carry over.
                        if (DeviceChecks.isSnmp(opt) != (deviceSubject?.let { AlertSubjects.kind(it) } == AlertSubjects.Kind.SNMP)) {
                            deviceSubject = null
                        }
                        if (deviceSubject == null) {
                            deviceSubject = when {
                                DeviceChecks.isSnmp(opt) -> snmpDevices.singleOrNull()?.let { AlertSubjects.snmp(it.id) }
                                DeviceChecks.isDeviceCheck(opt) -> proxmoxServers.singleOrNull()?.let { AlertSubjects.proxmox(it.id) }
                                else -> null
                            }
                        }
                        pickedItems.clear()
                        // A certificate's expiry needs no sustained window; host
                        // checks have their own; the others start from five minutes.
                        windowSelect = when {
                            HostChecks.isHostCheck(opt) -> HostChecks.defaultWindow(opt)
                            DeviceChecks.isDeviceCheck(opt) -> DeviceChecks.defaultWindow(opt)
                            opt == EndpointChecks.TLS_EXPIRY -> "0m"
                            windowSelect == "0m" -> "5m"
                            else -> windowSelect
                        }
                    }
                    AlertMetricPicker(
                        selected = metricSelect,
                        hostMetrics = listOf(
                            "CPU Usage", "Memory Usage", "Disk Usage", "Latency", "Temperature",
                        ) + HostChecks.ALL,
                        endpointMetrics = listOf(
                            EndpointChecks.TLS_EXPIRY, EndpointChecks.URL_CHECK,
                            EndpointChecks.PING, EndpointChecks.TCP_PORT, EndpointChecks.DNS_CHECK,
                        ),
                        // Device checks once there is a device to check (or the rule is one already).
                        deviceMetrics =
                            (if (snmpDevices.isNotEmpty() || DeviceChecks.isSnmp(existing?.metricName.orEmpty())) DeviceChecks.SNMP else emptyList()) +
                                (if (proxmoxServers.isNotEmpty() || DeviceChecks.isProxmox(existing?.metricName.orEmpty())) DeviceChecks.PROXMOX else emptyList()),
                        onSelect = ::selectMetric,
                    )
                    // CPU temperature comes from the host's thermal sensors, which plenty of hosts
                    // (most VMs and containers) simply don't expose. The rule is harmless there, it
                    // just never evaluates — say so rather than let it look silently broken.
                    if (metricSelect == "Temperature") {
                        Text(
                            stringResource(R.string.only_triggers_on_hosts_that_report),
                            fontSize = 11.sp,
                            color = OmniTheme.status.warn,
                        )
                    }
                    (hostCheckHint(metricSelect) ?: deviceCheckHint(metricSelect))?.let { hint ->
                        Text(stringResource(hint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (deviceMetric) {
                        DeviceRuleFields(
                            viewModel = viewModel,
                            metricName = metricSelect,
                            subject = deviceSubject,
                            onSubject = { if (it != deviceSubject) { deviceSubject = it; pickedItems.clear() } },
                            picked = pickedItems,
                            error = deviceError,
                        )
                    }
                    if (metricSelect == HostChecks.SCRIPT_CHECK) {
                        ScriptChoiceField(
                            label = stringResource(R.string.script_check_script),
                            choice = checkScript?.let { "${it.emoji} ${it.name}" } ?: stringResource(R.string.script_check_pick),
                            error = scriptError?.takeIf { checkScript != null },
                            tag = "alertRule.script",
                            onClick = { pickingCheckScript = true },
                        )
                    }
                    if (metricSelect == HostChecks.BACKUP_AGE) {
                        BackupTargetFields(backupTarget, { backupTarget = it }, backupSecret, { backupSecret = it }, backupError)
                    }
                    if (EndpointChecks.isEndpointMetric(metricSelect)) {
                        val field = endpointTargetField(metricSelect)
                        OutlinedTextField(
                            value = targetInput,
                            onValueChange = { targetInput = it },
                            label = { Text(stringResource(field.label)) },
                            placeholder = { Text(field.placeholder) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("alertRule.target"),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            isError = targetError != null,
                            supportingText = (targetError ?: field.hint?.takeIf { targetInput.isBlank() || field.hintAlways }?.let { stringResource(it) })
                                ?.let { { Text(it) } },
                        )
                        if (metricSelect == EndpointChecks.PING) {
                            CountField(
                                value = pingCountInput,
                                onValueChange = { pingCountInput = it },
                                label = stringResource(R.string.ping_count_check_label),
                                error = pingCountError,
                                tag = "alertRule.pingCount",
                                hint = stringResource(R.string.ping_count_check_hint),
                                maxDigits = 2,
                            )
                        }
                        Text(
                            stringResource(R.string.endpoint_checked_from_phone),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (metricSelect == "Disk Usage") {
                        val mountOptions = alertMountOptions(
                            viewModel.hostMetricsById.mapValues { (_, metrics) -> metrics.disks.map { it.mount } },
                            selectedSrvIds,
                        )
                        Box {
                            OutlinedTextField(
                                value = mountInput,
                                onValueChange = { mountInput = it },
                                label = { Text(stringResource(R.string.alert_rule_mount)) },
                                singleLine = true,
                                trailingIcon = if (mountOptions.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { mountMenuOpen = true }, modifier = Modifier.testTag("alertRule.mount.pick")) {
                                            Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.alert_rule_mount))
                                        }
                                    }
                                } else null,
                                modifier = Modifier.fillMaxWidth().testTag("alertRule.mount"),
                            )
                            OverflowDropdownMenu(expanded = mountMenuOpen && mountOptions.isNotEmpty(), onDismissRequest = { mountMenuOpen = false }) {
                                mountOptions.forEach { opt ->
                                    DropdownMenuItem(text = { Text(opt) }, onClick = { mountInput = opt; mountMenuOpen = false })
                                }
                            }
                        }
                    }
                    // A yes-or-no check alerts on "yes"; its threshold is fixed at 0.
                    if (!HostChecks.isYesNo(metricSelect) && !DeviceChecks.isYesNo(metricSelect)) {
                        OutlinedTextField(
                            value = threshInput,
                            onValueChange = { threshInput = it },
                            label = { Text(stringResource(R.string.threshold_value, alertMetricUnit(metricSelect, measurementSystem))) },
                            modifier = Modifier.fillMaxWidth().testTag("alertRule.threshold"),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            isError = thresholdError != null,
                            supportingText = thresholdError?.let { { Text(it) } },
                        )
                        alertHealthTiers(metricSelect, viewModel.healthConfig, measurementSystem)?.let { tiers ->
                            Text(
                                stringResource(R.string.alert_health_tiers, tiers.highAt, tiers.criticalAt),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    // Facts that hold until fixed (an old scrub, a pending reboot) alert at once.
                    if (metricSelect != EndpointChecks.TLS_EXPIRY && !(HostChecks.isHostCheck(metricSelect) && HostChecks.defaultWindow(metricSelect) == "0m") &&
                        !(deviceMetric && DeviceChecks.defaultWindow(metricSelect) == "0m")
                    ) {
                        AlertWindowPicker(selected = windowSelect, onSelect = { windowSelect = it })
                    }
                    Text(stringResource(R.string.alert_severity))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = severitySelect == "CRITICAL",
                            onClick = { severitySelect = "CRITICAL" },
                            label = { Text(stringResource(R.string.alert_severity_critical)) },
                            modifier = Modifier.testTag("alertRule.severity.critical"),
                        )
                        FilterChip(
                            selected = severitySelect == "WARNING",
                            onClick = { severitySelect = "WARNING" },
                            label = { Text(stringResource(R.string.alert_severity_warning)) },
                            modifier = Modifier.testTag("alertRule.severity.warning"),
                        )
                    }
                    // A runbook runs on a host; a device has none to run it on.
                    if (!deviceMetric) ScriptChoiceField(
                        label = stringResource(R.string.alert_runbook),
                        choice = runbook?.let { "${it.emoji} ${it.name}" } ?: stringResource(R.string.alert_runbook_none),
                        hint = stringResource(R.string.alert_runbook_hint),
                        tag = "alertRule.runbook",
                        onClick = { pickingRunbook = true },
                    )
                    if (runbook != null && !deviceMetric) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.alert_runbook_auto), fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Switch(
                                checked = runbookAuto,
                                onCheckedChange = { runbookAuto = it },
                                modifier = Modifier.testTag("alertRule.runbook.auto"),
                            )
                        }
                        if (runbookAuto) {
                            Text(stringResource(R.string.alert_runbook_auto_help), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            runbookError?.let {
                                Text(it, fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("alertRule.runbook.problem"))
                            }
                            RunNotifyPicker(runbookNotify, { runbookNotify = it }, "alertRule.runbook.notify")
                        }
                    }
                    OutlinedTextField(
                        value = notesInput,
                        onValueChange = { notesInput = it },
                        label = { Text(stringResource(R.string.notes_optional)) },
                        placeholder = { Text(stringResource(R.string.why_this_rule_exists_what_it)) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = (deviceMetric || selectedSrvIds.isNotEmpty()) && thresholdError == null && targetError == null && scriptError == null &&
                        runbookError == null && backupError == null && deviceError == null && pingCountError == null,
                    onClick = {
                        val enteredThreshold = threshInput.trim().toFloatOrNull() ?: return@Button
                        val thresh = if (metricSelect == "Temperature") {
                            displayTemperatureToCelsius(enteredThreshold, measurementSystem)
                        } else {
                            enteredThreshold
                        }
                        val target = when {
                            DeviceChecks.picksItems(metricSelect) -> DeviceChecks.encodePicked(pickedItems)
                            EndpointChecks.isEndpointMetric(metricSelect) -> targetInput.trim()
                            metricSelect == HostChecks.SCRIPT_CHECK -> checkScriptId?.toString().orEmpty()
                            metricSelect == HostChecks.BACKUP_AGE -> BackupChecks.encode(backupTarget)
                            else -> ""
                        }
                        // Only a backup check keeps a password; vzdump files need none.
                        val secret = if (metricSelect == HostChecks.BACKUP_AGE && backupTarget.tool != BackupChecks.Tool.VZDUMP) {
                            backupSecret.substringBefore('\n')
                        } else {
                            ""
                        }
                        val pings = if (metricSelect == EndpointChecks.PING) pingCountInput.trim().toIntOrNull() ?: 1 else 1
                        val mount = alertMountPoint(metricSelect, mountInput)
                        // A runbook deleted while the dialog was open is not saved.
                        val runbookToSave = runbook?.id?.takeIf { !deviceMetric }
                        val autoToSave = runbookAuto && runbookToSave != null
                        val device = deviceSubject
                        if (deviceMetric && device != null) {
                            if (existing == null) {
                                viewModel.addAlertRule(device, metricSelect, mount, thresh, severitySelect, windowSelect, notesInput.trim(), target)
                            } else {
                                viewModel.updateAlertRule(existing.copy(serverId = device, metricName = metricSelect, mountPoint = mount, thresholdValue = thresh, severity = severitySelect, triggerWindow = windowSelect, notes = notesInput.trim(), target = target, runbookScriptId = null, runbookAuto = false, secret = ""))
                            }
                        } else if (existing == null) {
                            // One rule per picked host ("All hosts" collapses to a single id-0 rule).
                            val targets = if (0 in selectedSrvIds) listOf(0) else selectedSrvIds.toList()
                            targets.forEach { srvId ->
                                viewModel.addAlertRule(srvId, metricSelect, mount, thresh, severitySelect, windowSelect, notesInput.trim(), target, runbookToSave, autoToSave, runbookNotify, secret, pings)
                            }
                        } else {
                            viewModel.updateAlertRule(existing.copy(serverId = selectedSrvIds.first(), metricName = metricSelect, mountPoint = mount, thresholdValue = thresh, severity = severitySelect, triggerWindow = windowSelect, notes = notesInput.trim(), target = target, runbookScriptId = runbookToSave, runbookAuto = autoToSave, runbookNotify = runbookNotify, secret = secret, pingCount = pings))
                        }
                        viewModel.closeAlertRuleEditor(draft)
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { attemptDismissAlertRule() }) { Text(stringResource(R.string.cancel)) }
            }
        )
        if (pickingCheckScript) {
            ScriptPickerDialog(
                title = stringResource(R.string.script_check_pick),
                scripts = sortedScripts,
                emptyText = stringResource(R.string.no_scripts_saved_yet),
                onPick = { picked -> picked?.let { checkScriptId = it.id }; pickingCheckScript = false },
                onDismiss = { pickingCheckScript = false },
            )
        }
        if (pickingRunbook) {
            ScriptPickerDialog(
                title = stringResource(R.string.alert_runbook),
                scripts = sortedScripts,
                emptyText = stringResource(R.string.no_scripts_saved_yet),
                onPick = { picked -> runbookId = picked?.id; pickingRunbook = false },
                onDismiss = { pickingRunbook = false },
                noneLabel = stringResource(R.string.alert_runbook_none),
            )
        }
    }
}

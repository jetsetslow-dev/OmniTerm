package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.TERMINAL_SCHEMES
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.jetsetslow.omniterm.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLocale
import com.jetsetslow.omniterm.data.BiometricCryptoGate
import com.jetsetslow.omniterm.data.DeviceCredentialGate
import com.jetsetslow.omniterm.data.ssh.SkKeyType
import com.jetsetslow.omniterm.data.ssh.SshCertificate
import java.io.InputStream
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.jetsetslow.omniterm.R

/**
 * Display unit for an alert metric: thresholds are percentages except latency, temperature, the
 * phone-side checks and the host checks.
 */
private fun alertMetricUnit(metricName: String, system: MeasurementSystem): String = when (metricName) {
    "Latency", EndpointChecks.URL_CHECK, EndpointChecks.PING, EndpointChecks.TCP_PORT, EndpointChecks.DNS_CHECK -> "ms"
    "Temperature" -> temperatureUnit(system)
    EndpointChecks.TLS_EXPIRY, HostChecks.SCRUB_AGE -> "days"
    HostChecks.BACKUP_AGE -> "hours"
    in HostChecks.ALL -> "count"
    DeviceChecks.SNMP_UPS_BATTERY_LOW -> "%"
    in DeviceChecks.ALL -> "count"
    else -> "%"
}

/** Health-scoring tiers shown beside an alert threshold, in the metric's own unit. */
internal data class AlertHealthTiers(val highAt: String, val criticalAt: String)

/**
 * The high and critical tiers at which [metricName] lowers a host's health score, or null when the
 * metric is not part of that score.
 */
internal fun alertHealthTiers(
    metricName: String,
    config: HealthScoringConfig,
    system: MeasurementSystem,
): AlertHealthTiers? {
    val tiers = when (metricName) {
        "CPU Usage" -> config.cpu
        "Memory Usage" -> config.mem
        "Disk Usage" -> config.disk
        "Latency" -> config.latency
        else -> return null
    }
    val unit = alertMetricUnit(metricName, system)
    return AlertHealthTiers("${tiers.highAt.fmtTier()}$unit", "${tiers.criticalAt.fmtTier()}$unit")
}

/**
 * Validates a typed alert threshold, in the unit currently shown to the user.
 *
 * Returns null when [input] is a usable threshold, otherwise the reason to surface on the field.
 * Percentage metrics are capped at 100 because a rule above it can never fire.
 */
internal fun alertThresholdError(
    input: String,
    metricName: String,
    system: MeasurementSystem,
): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return "Enter a threshold value"
    val value = trimmed.toFloatOrNull() ?: return "Enter a number"
    if (!value.isFinite()) return "Enter a number"
    return when (metricName) {
        "Latency" -> if (value <= 0f) "Must be greater than 0 ms" else null
        EndpointChecks.TLS_EXPIRY -> if (value < 1f) "Must be 1 day or more" else null
        EndpointChecks.URL_CHECK, EndpointChecks.PING, EndpointChecks.TCP_PORT, EndpointChecks.DNS_CHECK -> {
            val limit = EndpointChecks.timeoutMs(metricName) ?: EndpointChecks.URL_TIMEOUT_MS
            when {
                value <= 0f -> "Must be greater than 0 ms"
                value >= limit -> "Must be under $limit ms, when a check gives up"
                else -> null
            }
        }
        "Temperature" -> {
            // Compare in Celsius so the bound holds in either unit system.
            val celsius = displayTemperatureToCelsius(value, system)
            if (celsius <= -273.15f) "Below absolute zero" else null
        }
        HostChecks.BACKUP_AGE -> if (value < 1f) "Must be 1 hour or more" else null
        in HostChecks.ALL -> if (value < 0f) "Must be 0 or more" else null
        DeviceChecks.SNMP_UPS_BATTERY_LOW -> if (value < 1f || value > 100f) "Must be from 1 to 100" else null
        in DeviceChecks.ALL -> null
        else -> when {
            value < 0f -> "Must be 0 or more"
            value > 100f -> "Must be 100 or less"
            else -> null
        }
    }
}

/**
 * Validates what a phone-side check connects to, against the hosts the rule is for. Null when it
 * is usable, otherwise the reason. Other metrics take no target.
 *
 * A typed address is one endpoint, so it belongs to one host: on "All hosts" or several hosts it
 * would be checked, and alert, once per host. A bare TCP port and a bare DNS name are checked on
 * each host's own address, so they suit any number of hosts.
 */
/**
 * What is wrong with a ping check's count as typed, or null: 1 to [EndpointChecks.MAX_PING_COUNT].
 * Nothing typed is no count; other checks take none.
 */
internal fun alertPingCountError(metricName: String, input: String): String? {
    if (metricName != EndpointChecks.PING) return null
    // A count with no problem is null too, so `?.let(…) ?: "required"` refused a valid one.
    return EndpointChecks.pingCountProblem(input.trim().toIntOrNull())
}

/** The mount a rule saves: the entered one trimmed, "/" when blank. Only a Disk rule saves one. */
internal fun alertMountPoint(metricName: String, input: String): String =
    if (metricName == "Disk Usage") input.trim().ifEmpty { "/" } else "/"

/** Last-seen mounts offered for [hostIds] (0 is all hosts): trimmed, blank-free, deduped. */
internal fun alertMountOptions(mountsByHost: Map<Int, List<String>>, hostIds: Collection<Int>): List<String> {
    val lists = if (0 in hostIds) mountsByHost.values else hostIds.mapNotNull { mountsByHost[it] }
    return lists.flatMap { it }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}

internal fun alertTargetError(metricName: String, target: String, hostIds: Collection<Int>): String? {
    if (!EndpointChecks.isEndpointMetric(metricName)) return null
    val trimmed = target.trim()
    // Stands in for each host's own address, which the checks use when the target names none.
    val anyHost = "host.invalid"
    val perHost = when (metricName) {
        EndpointChecks.URL_CHECK -> {
            if (trimmed.isEmpty()) return "Enter the address to check"
            if (EndpointChecks.checkUrl(trimmed) == null) return "Enter a web address, like https://example.com/health"
            false
        }
        EndpointChecks.PING -> {
            if (trimmed.isNotEmpty() && EndpointChecks.pingHost(trimmed) == null) return "Enter one host name or address"
            trimmed.isEmpty()
        }
        EndpointChecks.TCP_PORT -> {
            if (trimmed.isEmpty()) return "Enter a port, or host:port"
            if (EndpointChecks.tcpEndpoint(trimmed, anyHost) == null) return "Enter a port from 1 to 65535, or host:port"
            trimmed.toIntOrNull() != null
        }
        EndpointChecks.DNS_CHECK -> {
            if (trimmed.isEmpty()) return "Enter the name to look up"
            if (EndpointChecks.dnsTarget(trimmed, anyHost) == null) return "Enter a name, or name@server"
            '@' !in trimmed
        }
        else -> {
            if (trimmed.isNotEmpty() && EndpointChecks.tlsEndpoint(trimmed, hostAddress = "") == null) {
                return "Enter a host, host:port or URL"
            }
            trimmed.isEmpty()
        }
    }
    if (!perHost && (hostIds.size != 1 || 0 in hostIds)) return "Pick the one host this address belongs to"
    return null
}

/**
 * An alert value as the user reads it. A phone-side reading says what was seen ("12 days left",
 * "HTTP 503", "no reply"); its threshold ([threshold] true) is a plain amount.
 */
private fun alertMetricDisplay(
    metricName: String,
    canonicalValue: Float,
    system: MeasurementSystem,
    threshold: Boolean = false,
): String = when {
    metricName == "Temperature" -> formatTemperature(canonicalValue, system, decimals = 1)
    EndpointChecks.isEndpointMetric(metricName) ->
        if (threshold) {
            "${canonicalValue.roundToInt()} ${alertMetricUnit(metricName, system)}"
        } else {
            EndpointChecks.describe(metricName, canonicalValue)
        }
    HostChecks.isHostCheck(metricName) -> when {
        !threshold -> HostChecks.describe(metricName, canonicalValue)
        metricName == HostChecks.SCRUB_AGE -> "${canonicalValue.roundToInt()} days"
        metricName == HostChecks.BACKUP_AGE -> BackupChecks.age(canonicalValue)
        else -> canonicalValue.roundToInt().toString()
    }
    DeviceChecks.isDeviceCheck(metricName) -> when {
        !threshold -> DeviceChecks.describe(metricName, canonicalValue)
        metricName == DeviceChecks.SNMP_UPS_BATTERY_LOW -> "${canonicalValue.roundToInt()}%"
        else -> canonicalValue.roundToInt().toString()
    }
    else -> "$canonicalValue${alertMetricUnit(metricName, system)}"
}

private val APP_LOCK_TIMEOUT_PRESETS = listOf(
    "Immediately" to 0L,
    "30s" to 30_000L,
    "1 min" to 60_000L,
    "5 min" to 300_000L,
)

internal fun copySensitiveClipboard(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    label: String,
    text: String,
) {
    val manager = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
    val clip = android.content.ClipData.newPlainText(label, text)
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    manager.setPrimaryClip(clip)
    scope.launch {
        delay(60_000)
        val stillSame = runCatching {
            manager.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() == text
        }.getOrDefault(false)
        if (stillSame) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                manager.clearPrimaryClip()
            } else {
                manager.setPrimaryClip(android.content.ClipData.newPlainText("", ""))
            }
        }
    }
}

/** The Tools tiles: destination, label string resource, icon. Text that sends the user to "Tools → …" names one of these labels. */
internal val toolsItems = listOf(
    Triple(Screen.Alerts, R.string.tools_alerts_rules, Icons.Filled.Notifications),
    Triple(Screen.QuickScripts, R.string.scripts, Icons.Filled.Code),
    Triple(Screen.Network, R.string.tools_network_tools, Icons.Filled.Lan),
    Triple(Screen.AuthKeys, R.string.tools_auth_keys, Icons.Filled.Key),
    Triple(Screen.Backup, R.string.tools_app_backup, Icons.Filled.Backup),
    Triple(Screen.HealthScoring, R.string.health_scoring, Icons.Filled.MonitorHeart),
    Triple(Screen.Automation, R.string.tools_automation, Icons.Filled.SmartToy),
    Triple(Screen.Mcp, R.string.tools_ai_assistants, Icons.Filled.Hub),
    Triple(Screen.VpnTunnels, R.string.vpn_title, Icons.Filled.VpnLock),
    Triple(Screen.Snmp, R.string.snmp_title, Icons.Filled.Router),
    Triple(Screen.Proxmox, R.string.proxmox_title, Icons.Filled.ViewInAr),
    Triple(Screen.Settings, R.string.tools_settings, Icons.Filled.Settings),
    Triple(Screen.About, R.string.tools_about_omniterm, Icons.Filled.Info)
)

/** The preset-scripts toggle card shared by the Homelab and Fleet-defaults script tabs. */
@Composable
private fun ScriptPresetToggleCard(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    OmniCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    subtitle,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
fun ToolsScreen(viewModel: AppViewModel) {

    Column(modifier = Modifier.fillMaxSize()) {
        SectionHeader(stringResource(R.string.tools_utilities))

        // Direction A: tools as a hairline list, not an icon-tile grid. Icon and label both
        // keep the tool's name as their semantics (tests navigate by them).
        OverflowLazyColumn(modifier = Modifier.fillMaxSize()) {
            items(toolsItems) { (scr, labelRes, icon) ->
                val label = stringResource(labelRes)
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .clickable { viewModel.navigateTo(scr) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

// Wrapper for sub-tool headers to return back to grid easily
@Composable
fun ToolScaffold(
    viewModel: AppViewModel,
    title: String,
    onAdd: (() -> Unit)? = null,
    addEnabled: Boolean = true,
    modifier: Modifier = Modifier,
    // False where the tool shows in a popup ([ToolPopup]), whose own title and Close stand in for it.
    header: Boolean = true,
    content: @Composable () -> Unit
) {
    Column(modifier = modifier.fillMaxSize()) {
        // Slim inline header (no card) so tool screens don't waste vertical real estate.
        if (header) Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { viewModel.closeTool() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp, fontFamily = OmniFonts.ui, modifier = Modifier.weight(1f))

            if (onAdd != null) {
                IconButton(onClick = onAdd, enabled = addEnabled) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.add),
                        tint = if (addEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    )
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            content()
        }
    }
}

// 7.1 ALERTS TOOL PANEL
/**
 * The current time, refreshed every minute while the activity is resumed; read it with `by` so
 * the caller recomposes on each tick. Refreshing at the top of each tick (rather than after the
 * delay) means returning from the background re-evaluates firing/muted windows at once instead
 * of up to a minute late, and a stopped screen ticks never.
 */
@Composable
private fun rememberResumedMinuteTick(): State<Long> {
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    var resumed by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    SafeLaunchedEffect(Unit, resumed) {
        if (!resumed) return@SafeLaunchedEffect
        while (true) {
            now.longValue = System.currentTimeMillis()
            delay(60_000)
        }
    }
    return now
}

/**
 * Compact global incident view used by the app-bar badge. It owns no navigation and exposes the
 * same immediate incident actions as the full Alerts Center, plus a host refresh for quick
 * verification after remediation.
 */
@Composable
fun AlertsPopup(
    viewModel: AppViewModel,
    onDismiss: () -> Unit,
) {
    val alerts by viewModel.activeAlerts.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val now by rememberResumedMinuteTick()
    val active = alerts.filter { OpenAlerts.isFiring(it, now) }
    val muted = alerts.filter { OpenAlerts.isMuted(it, now) }
    val paused = alerts.filter { OpenAlerts.isPaused(it) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .heightIn(max = 560.dp),
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                AlertPopupHeader(
                    activeCount = active.size,
                    mutedCount = muted.size,
                    onAcknowledgeAll = viewModel::acknowledgeAllAlerts,
                    onDismiss = onDismiss,
                )

                ManualRefreshErrorBanner(viewModel, Modifier.padding(vertical = 6.dp))

                if (active.isEmpty() && muted.isEmpty() && paused.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(stringResource(R.string.no_active_alert_incidents), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    AlertPopupIncidentList(
                        active = active,
                        muted = muted,
                        paused = paused,
                        servers = servers,
                        deviceNames = rememberDeviceNames(viewModel),
                        measurementSystem = viewModel.measurementSystem,
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                        selectedId = viewModel.alertsPopupSelectedId,
                        onAcknowledge = viewModel::acknowledgeAlert,
                        onMute = viewModel::muteAlertForOneHour,
                        onUnmute = viewModel::unmuteAlert,
                        onRefresh = viewModel::refreshAlertSubject,
                    )
                }

                HorizontalDivider(Modifier.padding(top = 12.dp))
                Text(stringResource(R.string.rules_and_incident_history_are_available),
                    modifier = Modifier.padding(top = 10.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = OmniTextSize.Meta,
                )
            }
        }
    }
}

@Composable
fun AlertPopupHeader(
    activeCount: Int,
    mutedCount: Int,
    onAcknowledgeAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.NotificationsActive,
            contentDescription = null,
            tint = OmniTheme.status.error,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.active_alerts), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.firing_muted, activeCount, mutedCount),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = OmniTextSize.Meta,
            )
        }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close_alerts_popup))
        }
    }

    if (activeCount > 0) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onAcknowledgeAll) {
                Text(stringResource(R.string.acknowledge_all), fontSize = OmniTextSize.Meta)
            }
        }
    }
}

@Composable
fun AlertPopupIncidentList(
    active: List<ActiveAlertEntity>,
    muted: List<ActiveAlertEntity>,
    servers: List<ServerEntity>,
    paused: List<ActiveAlertEntity> = emptyList(),
    measurementSystem: MeasurementSystem = MeasurementSystem.Metric,
    onAcknowledge: (Int) -> Unit,
    onMute: (Int) -> Unit,
    onUnmute: (Int) -> Unit,
    onRefresh: (Int) -> Unit,
    modifier: Modifier = Modifier,
    deviceNames: Map<Int, String> = emptyMap(),
    selectedId: Int? = null,
) {
    val state = rememberTopAnchoredLazyListState(
        order = Unit,
        keys = active.map { "active-${it.id}" } + muted.map { "muted-${it.id}" } + paused.map { "paused-${it.id}" },
    )
    // A notification's incident is brought into view once, as soon as it is listed. Later changes to
    // the list leave the user where they scrolled, and without a selection nothing scrolls.
    val shownIds = active.map { it.id } +
        (if (muted.isNotEmpty()) listOf(null) else emptyList()) + muted.map { it.id } +
        (if (paused.isNotEmpty()) listOf(null) else emptyList()) + paused.map { it.id }
    val selectedIndex = if (selectedId == null) -1 else shownIds.indexOf(selectedId)
    SafeLaunchedEffect(selectedId, selectedIndex >= 0) {
        if (selectedIndex >= 0) state.scrollToItem(selectedIndex)
    }
    OverflowLazyColumn(
        modifier = modifier.testTag("alerts-popup-list"),
        // An alert that fires while the list is open joins it at the top: shown there, not above.
        state = state,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        uniqueItems(active, key = { "active-${it.id}" }) { alert ->
            AlertPopupIncidentCard(
                alert = alert,
                server = servers.find { it.id == alert.serverId },
                subjectName = deviceNames[alert.serverId],
                measurementSystem = measurementSystem,
                muted = false,
                onAcknowledge = { onAcknowledge(alert.id) },
                onMuteToggle = { onMute(alert.id) },
                onRefresh = { if (alert.serverId != 0) onRefresh(alert.serverId) },
            )
        }
        if (muted.isNotEmpty()) {
            item(key = "muted-heading") {
                Text(stringResource(R.string.muted_incidents),
                    fontWeight = FontWeight.Bold,
                    fontSize = OmniTextSize.Dense,
                    color = OmniTheme.status.accent,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                )
            }
        }
        uniqueItems(muted, key = { "muted-${it.id}" }) { alert ->
            AlertPopupIncidentCard(
                alert = alert,
                server = servers.find { it.id == alert.serverId },
                subjectName = deviceNames[alert.serverId],
                measurementSystem = measurementSystem,
                muted = true,
                onAcknowledge = null,
                onMuteToggle = { onUnmute(alert.id) },
                onRefresh = { if (alert.serverId != 0) onRefresh(alert.serverId) },
            )
        }
        pausedIncidents(paused, servers, deviceNames, measurementSystem)
    }
}

/**
 * The open alerts paused while their host's auto refresh is off ([OpenAlerts]), under their own
 * heading: listed, marked paused, but sending nothing and counted nowhere. One list for the alerts
 * pop-up and the Alerts screen.
 */
internal fun LazyListScope.pausedIncidents(
    paused: List<ActiveAlertEntity>,
    servers: List<ServerEntity>,
    deviceNames: Map<Int, String>,
    measurementSystem: MeasurementSystem,
) {
    if (paused.isEmpty()) return
    item(key = "paused-heading") {
        Text(
            stringResource(R.string.paused_incidents),
            fontWeight = FontWeight.Bold,
            color = OmniTheme.status.muted,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )
    }
    uniqueItems(paused, key = { "paused-${it.id}" }) { alert ->
        val server = servers.find { it.id == alert.serverId }
        OmniCard(modifier = Modifier.fillMaxWidth().testTag("alert.paused.${alert.id}"), ) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(alert.metricName, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(stringResource(R.string.alert_paused), color = OmniTheme.status.muted, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                }
                Text(
                    stringResource(
                        R.string.current_threshold,
                        server?.name ?: deviceNames[alert.serverId] ?: "Server",
                        alertMetricDisplay(alert.metricName, alert.currentValue, measurementSystem),
                        alertMetricDisplay(alert.metricName, alert.thresholdValue, measurementSystem, threshold = true),
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Off, it waits for auto refresh; back on, for the host's next check.
                Text(
                    stringResource(
                        if (server?.autoRefresh == false) R.string.alert_paused_auto_refresh_off else R.string.alert_paused_until_checked,
                        formatShortDateTime(alert.pausedAt),
                    ),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("alert.paused.note.${alert.id}"),
                )
            }
        }
    }
}

@Composable
fun AlertPopupIncidentCard(
    alert: ActiveAlertEntity,
    server: ServerEntity?,
    measurementSystem: MeasurementSystem = MeasurementSystem.Metric,
    muted: Boolean,
    subjectName: String? = null,
    onAcknowledge: (() -> Unit)?,
    onMuteToggle: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = when {
        muted -> OmniTheme.status.accent
        alert.severity == "CRITICAL" -> OmniTheme.status.error
        else -> OmniTheme.status.warn
    }
    OmniCard(modifier = modifier.fillMaxWidth(), ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(alert.metricName, fontWeight = FontWeight.Bold, fontSize = OmniTextSize.Dense)
                Text(
                    if (muted) stringResource(R.string.muted) else alert.severity,
                    color = accent,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = OmniTextSize.Tag,
                )
            }
            Text(
                stringResource(R.string.current_threshold, server?.name ?: subjectName ?: "Server", alertMetricDisplay(alert.metricName, alert.currentValue, measurementSystem), alertMetricDisplay(alert.metricName, alert.thresholdValue, measurementSystem, threshold = true)),
                fontSize = OmniTextSize.Meta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (muted) {
                Text(
                    stringResource(R.string.muted_until, formatShortDateTime(alert.mutedUntil)),
                    fontSize = OmniTextSize.Tag,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                // refreshServer() writes "connecting" for the host before probing, so the popup can
                // show the probe is in flight instead of the button appearing to do nothing.
                val refreshing = server?.status == "connecting"
                TextButton(onClick = onRefresh, enabled = alert.serverId != 0 && !refreshing) {
                    if (refreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(stringResource(R.string.refresh), fontSize = OmniTextSize.Meta)
                }
                if (onAcknowledge != null) {
                    TextButton(onClick = onAcknowledge) {
                        Text(stringResource(R.string.acknowledge), fontSize = OmniTextSize.Meta)
                    }
                }
                TextButton(onClick = onMuteToggle) {
                    Text(if (muted) stringResource(R.string.unmute) else stringResource(R.string.mute_1h), fontSize = OmniTextSize.Meta)
                }
            }
        }
    }
}

/** The saved SNMP devices and Proxmox servers by their alert subject ([AlertSubjects]), with their names. */
@Composable
internal fun rememberDeviceNames(viewModel: AppViewModel): Map<Int, String> {
    val snmp by viewModel.snmpDevices.collectAsStateWithLifecycle()
    val proxmox by viewModel.proxmoxServers.collectAsStateWithLifecycle()
    return remember(snmp, proxmox) {
        snmp.associate { AlertSubjects.snmp(it.id) to it.name } + proxmox.associate { AlertSubjects.proxmox(it.id) to it.name }
    }
}

/** The alerts firing now about device [subject] ([AlertSubjects]), as one line; nothing when none. */
@Composable
internal fun DeviceAlertsLine(viewModel: AppViewModel, subject: Int, tag: String) {
    val alerts by viewModel.activeAlerts.collectAsStateWithLifecycle()
    val now = System.currentTimeMillis()
    val firing = alerts.filter { it.serverId == subject && OpenAlerts.isFiring(it, now) }
        .map { it.metricName }.distinct()
    if (firing.isEmpty()) return
    Text(
        stringResource(R.string.device_alerts_firing, firing.joinToString(", ")),
        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OmniTheme.status.error,
        modifier = Modifier.testTag(tag),
    )
}

/**
 * Says that alerts are on but cannot reach the notification shade. Renders nothing otherwise, so the
 * normal Alerts screen is unchanged.
 */
@Composable
internal fun AlertNotificationBlockedNote(alertsEnabled: Boolean, notificationsAllowed: Boolean) {
    if (!alertsEnabled || notificationsAllowed) return
    OmniCard(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), ) {
        Text(
            stringResource(R.string.notifications_are_blocked_for_omniterm_rules),
            fontSize = 11.sp,
            color = OmniTheme.status.warn,
            modifier = Modifier.testTag("alerts.notificationWarning"),
        )
    }
}

/** Whether a fired alert can reach the notification shade (app-level switch and, on 13+, the permission). */
internal fun alertNotificationsAllowed(context: android.content.Context): Boolean =
    androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()

/**
 * Whether Android shows OmniTerm's notifications now, read again on every return to the app, and the
 * question to allow them: Android 13 and later asks once it is missing, older versions have none.
 */
@Composable
internal fun rememberNotificationAccess(): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(alertNotificationsAllowed(context)) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) allowed = alertNotificationsAllowed(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { allowed = alertNotificationsAllowed(context) }
    return allowed to {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && !alertNotificationsAllowed(context)) {
            launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** The alert rule editor's work, held by the ViewModel across rotation (see [KeyedEditorDraftSlot]). */
@Stable
class AlertRuleDraft(val initial: AlertRuleEntity?, measurementSystem: MeasurementSystem) {
    val key: String = "alert-rule:${initial?.id ?: 0}"
    val selectedSrvIds: SnapshotStateList<Int> = mutableStateListOf(initial?.serverId?.takeIf { it >= 0 } ?: 0)
    val metricSelectState = mutableStateOf(initial?.metricName ?: "CPU Usage")
    private val seedThreshInput: String = initial?.let {
        val shown = if (it.metricName == "Temperature") celsiusToDisplay(it.thresholdValue, measurementSystem) else it.thresholdValue
        shown.toString()
    } ?: "80"
    val threshInputState = mutableStateOf(seedThreshInput)
    val severitySelectState = mutableStateOf(initial?.severity ?: "CRITICAL")
    val windowSelectState = mutableStateOf(initial?.triggerWindow ?: "5m")
    val notesInputState = mutableStateOf(initial?.notes ?: "")
    val targetInputState = mutableStateOf(initial?.target ?: "")
    val pingCountInputState = mutableStateOf((initial?.pingCount ?: 1).toString())
    val mountInputState = mutableStateOf(initial?.mountPoint ?: "/")
    private val seedCheckScriptId: Int? = initial?.takeIf { it.metricName == HostChecks.SCRIPT_CHECK }?.let(ScriptChecks::scriptId)
    val checkScriptIdState = mutableStateOf(seedCheckScriptId)
    private val seedBackupTarget: BackupChecks.Target =
        initial?.takeIf { it.metricName == HostChecks.BACKUP_AGE }?.let { BackupChecks.decode(it.target) }
            ?: BackupChecks.Target(BackupChecks.Tool.RESTIC, "")
    val backupTargetState = mutableStateOf(seedBackupTarget)
    val backupSecretState = mutableStateOf(initial?.secret.orEmpty())
    val runbookIdState = mutableStateOf(initial?.runbookScriptId)
    val runbookAutoState = mutableStateOf(initial?.runbookAuto ?: false)
    val runbookNotifyState = mutableStateOf(RunNotify.of(initial?.runbookNotify))
    private val seedDeviceSubject: Int? = initial?.serverId?.takeIf { AlertSubjects.isDevice(it) }
    val deviceSubjectState = mutableStateOf(seedDeviceSubject)
    private val seedPickedItems: List<String> = DeviceChecks.picked(initial?.target.orEmpty())
    val pickedItems: SnapshotStateList<String> = mutableStateListOf<String>().apply { addAll(seedPickedItems) }
    val pickingCheckScriptState = mutableStateOf(false)
    val pickingRunbookState = mutableStateOf(false)

    /** Whether the draft differs from the rule it opened from. */
    fun isDirty(): Boolean = selectedSrvIds.toList() != listOf(initial?.serverId?.takeIf { it >= 0 } ?: 0) ||
        metricSelectState.value != (initial?.metricName ?: "CPU Usage") ||
        threshInputState.value != seedThreshInput ||
        severitySelectState.value != (initial?.severity ?: "CRITICAL") ||
        windowSelectState.value != (initial?.triggerWindow ?: "5m") ||
        notesInputState.value != (initial?.notes ?: "") ||
        targetInputState.value != (initial?.target ?: "") ||
        pingCountInputState.value != (initial?.pingCount ?: 1).toString() ||
        mountInputState.value != (initial?.mountPoint ?: "/") ||
        checkScriptIdState.value != seedCheckScriptId ||
        backupTargetState.value != seedBackupTarget ||
        backupSecretState.value != initial?.secret.orEmpty() ||
        runbookIdState.value != initial?.runbookScriptId ||
        runbookAutoState.value != (initial?.runbookAuto ?: false) ||
        runbookNotifyState.value != RunNotify.of(initial?.runbookNotify) ||
        deviceSubjectState.value != seedDeviceSubject ||
        pickedItems.toList() != seedPickedItems
}

@Composable
fun AlertsToolView(viewModel: AppViewModel) {
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    // 0: Firing alerts, 1: Rules Config, 2: History — VM-held so the global swipe gesture can page it.
    val shownTab = viewModel.activeAlertsTab
    val pages = rememberSubtabPages(shownTab, 3) { viewModel.activeAlertsTab = it }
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

            SubtabRow(pages) {
                Tab(selected = shownTab == 0, onClick = { viewModel.activeAlertsTab = 0 }) { Text(stringResource(R.string.active, visibleAlerts.size), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                Tab(selected = shownTab == 1, onClick = { viewModel.activeAlertsTab = 1 }) { Text(stringResource(R.string.rules), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                Tab(selected = shownTab == 2, onClick = { viewModel.activeAlertsTab = 2 }) { Text(stringResource(R.string.history), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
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
                    } else {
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
                    }
                }
            }
        }
    }

    viewModel.alertRuleDrafts.current?.let { draft ->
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
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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

/**
 * A rule-editor field that names the script chosen for it and opens a [ScriptPickerDialog] when
 * tapped, with an [error] or a [hint] under it.
 */
@Composable
internal fun ScriptChoiceField(
    label: String,
    choice: String,
    tag: String,
    onClick: () -> Unit,
    error: String? = null,
    hint: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label)
        OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag(tag)) {
            Text(choice, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        (error ?: hint)?.let {
            Text(
                it,
                fontSize = 11.sp,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("$tag.note"),
            )
        }
    }
}



/**
 * The alert rule's metric choice, grouped by where the metric comes from: the host's own
 * figures and checks, the phone-side endpoint checks, and the SNMP/Proxmox device checks.
 */
@Composable
internal fun AlertMetricPicker(
    selected: String,
    hostMetrics: List<String>,
    endpointMetrics: List<String>,
    deviceMetrics: List<String>,
    onSelect: (String) -> Unit,
) {
    ChoiceRow(
        label = stringResource(R.string.select_metric_key),
        current = selected,
        groups = listOf(
            MenuGroup(R.string.host, hostMetrics.map { metricOption(it, selected, onSelect) }),
            MenuGroup(R.string.alert_metric_group_endpoint, endpointMetrics.map { metricOption(it, selected, onSelect) }),
            MenuGroup(R.string.alert_rule_device, deviceMetrics.map { metricOption(it, selected, onSelect) }),
        ),
        testTag = "alertRule.metric",
    )
}

private fun metricOption(metric: String, current: String, onSelect: (String) -> Unit) =
    MenuAction(label = metric, testTag = "alertRule.metric.option.$metric", selected = metric == current) { onSelect(metric) }

/** How long a reading must hold before the rule alerts. */
@Composable
internal fun AlertWindowPicker(selected: String, onSelect: (String) -> Unit) {
    ChoiceRow(
        label = stringResource(R.string.trigger_window_label),
        current = selected,
        groups = listOf(MenuGroup(null, listOf("2m", "5m", "10m", "15m").map { opt ->
            MenuAction(opt, selected = opt == selected) { onSelect(opt) }
        })),
        testTag = "alertRule.window",
    )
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

/**
 * A device check's fields: the device (SNMP or Proxmox, as [metricName] needs), then for Interface
 * Down and Guest Stopped the interfaces or guests to watch, from the device's last reading (read now
 * when there is none). Items picked before and no longer listed stay, to be unpicked.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceRuleFields(
    viewModel: AppViewModel,
    metricName: String,
    subject: Int?,
    onSubject: (Int) -> Unit,
    picked: MutableList<String>,
    error: String?,
) {
    val snmpDevices by viewModel.snmpDevices.collectAsStateWithLifecycle()
    val proxmoxServers by viewModel.proxmoxServers.collectAsStateWithLifecycle()
    val snmp = DeviceChecks.isSnmp(metricName)
    var reload by remember { mutableStateOf(0) }
    val devices = if (snmp) snmpDevices.map { AlertSubjects.snmp(it.id) to it.name } else proxmoxServers.map { AlertSubjects.proxmox(it.id) to it.name }
    Text(stringResource(R.string.alert_rule_device))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("alertRule.devices")) {
        devices.forEach { (id, name) ->
            FilterChip(selected = subject == id, onClick = { onSubject(id) }, label = { Text(name) }, modifier = Modifier.testTag("alertRule.device.$id"))
        }
    }
    if (subject == null || !DeviceChecks.picksItems(metricName)) {
        error?.let { Text(it, fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("alertRule.device.problem")) }
        return
    }
    val deviceId = AlertSubjects.deviceId(subject)
    // Items as (what the rule keeps, what the chip says): an interface by name, a guest by VM ID.
    val (items, reading) = if (snmp) {
        val r = viewModel.snmpReadings[deviceId]
        val snap = (r?.outcome as? SnmpDevices.Outcome.Answered)?.snapshot
        snap?.interfaces?.map { it.name to it.name + if (it.alias.isNotBlank()) " (${it.alias})" else "" } to
            ((r?.outcome as? SnmpDevices.Outcome.Failed)?.reason ?: if (deviceId in viewModel.snmpPolling) "" else null)
    } else {
        val v = viewModel.proxmoxViews[deviceId]
        v?.overview?.guests?.filter { !it.template }?.map { it.vmid.toString() to it.label } to (v?.error ?: v?.untrusted?.message ?: if (v?.loading == true) "" else null)
    }
    SafeLaunchedEffect(subject, reload) {
        if (items == null) {
            if (snmp) snmpDevices.find { it.id == deviceId }?.let(viewModel::pollSnmpDevice)
            else proxmoxServers.find { it.id == deviceId }?.let(viewModel::refreshProxmox)
        }
    }
    Text(stringResource(if (snmp) R.string.alert_rule_items_interfaces else R.string.alert_rule_items_guests))
    val shown = items.orEmpty() + picked.filter { p -> items.orEmpty().none { it.first == p } }.map { it to it }
    if (items == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (reading.isNullOrEmpty()) stringResource(R.string.alert_rule_device_reading) else stringResource(R.string.script_check_unknown, reading),
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
            )
            if (!reading.isNullOrEmpty()) {
                OmniActionButton(stringResource(R.string.retry), { reload++ }, small = true, modifier = Modifier.testTag("alertRule.device.retry"))
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("alertRule.items")) {
        shown.forEach { (key, label) ->
            FilterChip(
                selected = key in picked,
                onClick = { if (!picked.remove(key)) picked.add(key) },
                label = { Text(label) },
                modifier = Modifier.testTag("alertRule.item.$key"),
            )
        }
    }
    error?.let { Text(it, fontSize = 12.sp, color = OmniTheme.status.warn, modifier = Modifier.testTag("alertRule.device.problem")) }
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

/** What a Backup Age rule reads, as its rule line names it: "restic: /srv/restic". */
internal fun backupRuleLabel(rule: AlertRuleEntity): String? {
    if (rule.metricName != HostChecks.BACKUP_AGE) return null
    val target = BackupChecks.decode(rule.target) ?: return null
    val where = target.repository.ifBlank { target.settingsFile }
    return listOf(target.tool.label + if (where.isNotBlank()) ": $where" else "", target.filter).filter { it.isNotBlank() }.joinToString(" · ")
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

/** A preset toggle-off dialog's text: [base], and — only when there are some — the tokens and schedules that use the family's scripts and what happens to them. */
private fun presetOffMessage(confirm: ConfirmController, base: String, tokens: Int, schedules: Int): String {
    if (tokens == 0 && schedules == 0) return base
    val lines = listOfNotNull(
        when (tokens) {
            0 -> null
            1 -> confirm.str(R.string.preset_off_token_one)
            else -> confirm.str(R.string.preset_off_tokens_many, tokens)
        },
        when (schedules) {
            0 -> null
            1 -> confirm.str(R.string.preset_off_schedule_one)
            else -> confirm.str(R.string.preset_off_schedules_many, schedules)
        },
        confirm.str(R.string.preset_off_restored),
    )
    return base + "\n\n" + lines.joinToString("\n")
}

// 7.2 CUSTOM SCRIPTS PORTAL PANEL
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuickScriptsToolView(viewModel: AppViewModel) {
    val confirm = rememberConfirm()
    val deleteScope = rememberSafeCoroutineScope("ScriptDelete")
    ConfirmHost(confirm)
    val scripts by viewModel.quickScripts.collectAsStateWithLifecycle()
    var showCreateScriptSheet by rememberSaveable { mutableStateOf(false) }
    // VM-held so the global swipe gesture can page between Quick scripts / Fleet commands.
    val shownScriptTab = viewModel.activeScriptsTab
    val pages = rememberSubtabPages(shownScriptTab, 2) { viewModel.activeScriptsTab = it }
    var createScriptTab by rememberSaveable { mutableStateOf(0) }
    // When non-null the add/edit dialog opens pre-filled to edit this existing script. Saved
    // by id and re-resolved from the VM's script list, so rotation keeps the editor open.
    var editScriptId by rememberSaveable { mutableStateOf<Int?>(null) }
    val editScript = editScriptId?.let { id -> scripts.firstOrNull { it.id == id } }
    // Text another app shared opens a new script with it as the command; it waits while another
    // editor is open, so a draft is never replaced.
    var sharedCommand by rememberSaveable { mutableStateOf("") }
    SafeLaunchedEffect(viewModel.pendingScriptText, showCreateScriptSheet, editScript) {
        if (!showCreateScriptSheet && editScript == null) {
            viewModel.takePendingScriptText()?.let { text ->
                sharedCommand = text
                createScriptTab = 0
                showCreateScriptSheet = true
            }
        }
    }

    ToolScaffold(
        viewModel = viewModel,
        title = stringResource(R.string.scripts),
        onAdd = {
            createScriptTab = shownScriptTab
            showCreateScriptSheet = true
        }
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                SubtabRow(pages) {
                    Tab(
                        selected = shownScriptTab == 0,
                        onClick = { viewModel.activeScriptsTab = 0 }
                    ) { Text(stringResource(R.string.quick_scripts), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                    Tab(
                        selected = shownScriptTab == 1,
                        onClick = { viewModel.activeScriptsTab = 1 }
                    ) { Text(stringResource(R.string.fleet_commands), fontSize = OmniTextSize.Dense, modifier = Modifier.padding(vertical = 8.dp)) }
                }
                SubtabPager(pages, Modifier.fillMaxWidth().weight(1f)) { activeScriptTab ->
                    Column(modifier = Modifier.fillMaxSize()) {
                        val visibleScripts = if (activeScriptTab == 0) {
                            scripts.filter { it.availableForQuick }
                        } else {
                            scripts.filter { it.availableForFleet }
                        }
                        // Group by category, preserving the DAO ordering (category, sortOrder, name) within each group.
                        val grouped = visibleScripts.groupBy { it.category.ifBlank { "General" } }

                        ColumnAboveList {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = if (activeScriptTab == 0) {
                                    stringResource(R.string.quick_scripts_explanation)
                                } else {
                                    stringResource(R.string.fleet_commands_explanation)
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                            Spacer(Modifier.height(8.dp))

                            if (activeScriptTab == 0) {
                                ScriptPresetToggleCard(
                                    title = stringResource(R.string.homelab_preset_scripts),
                                    subtitle = stringResource(R.string.proxmox_casaos_home_assistant_linux_and),
                                    checked = viewModel.homelabPresetsEnabled,
                                    onCheckedChange = { on ->
                                        if (on) {
                                            confirm.ask(
                                                confirm.str(R.string.enable_preset_scripts),
                                                confirm.str(R.string.this_adds_curated_quick_scripts_for),
                                                confirmLabel = confirm.str(R.string.enable),
                                                destructive = false,
                                            ) {
                                                viewModel.toggleHomelabPresets(true)
                                            }
                                        } else {
                                            // Counts fetch and confirm state are the ViewModel's:
                                            // a rotation or tab switch cannot cancel them away.
                                            viewModel.requestPresetOffConfirm(AppViewModel.PresetOffFamily.HOMELAB)
                                        }
                                    },
                                )
                            } else {
                                ScriptPresetToggleCard(
                                    title = stringResource(R.string.fleet_default_commands),
                                    subtitle = stringResource(R.string.cpu_ram_disk_services_logs_containers),
                                    checked = viewModel.fleetPresetsEnabled,
                                    onCheckedChange = { on ->
                                        if (on) {
                                            confirm.ask(
                                                confirm.str(R.string.enable_fleet_defaults),
                                                confirm.str(R.string.this_adds_built_in_fleet_broadcast),
                                                confirmLabel = confirm.str(R.string.enable),
                                                destructive = false,
                                            ) {
                                                viewModel.toggleFleetPresets(true)
                                            }
                                        } else {
                                            viewModel.requestPresetOffConfirm(AppViewModel.PresetOffFamily.FLEET)
                                        }
                                    },
                                )
                            }
                        }
                        // The preset-off confirm, from ViewModel-held state (see
                        // requestPresetOffConfirm): rotation rebuilds it with its counts.
                        viewModel.pendingPresetOffConfirm?.let { pending ->
                            val (titleRes, baseRes) = when (pending.family) {
                                AppViewModel.PresetOffFamily.HOMELAB ->
                                    R.string.disable_preset_scripts to R.string.this_removes_the_curated_preset_scripts
                                AppViewModel.PresetOffFamily.FLEET ->
                                    R.string.disable_fleet_defaults to R.string.this_removes_the_built_in_fleet
                            }
                            AlertDialog(
                                onDismissRequest = { viewModel.cancelPresetOffConfirm() },
                                title = { Text(stringResource(titleRes)) },
                                text = {
                                    Text(presetOffMessage(confirm, confirm.str(baseRes), pending.tokens, pending.schedules), Modifier.verticalScrollWithIndicators(rememberScrollState()))
                                },
                                confirmButton = {
                                    TextButton(onClick = { viewModel.confirmPresetOff() }) {
                                        Text(stringResource(R.string.disable))
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { viewModel.cancelPresetOffConfirm() }) {
                                        Text(stringResource(R.string.cancel))
                                    }
                                },
                            )
                        }
                        Spacer(Modifier.height(8.dp))

                        OverflowLazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp)
                        ) {
                            if (grouped.isEmpty() && viewModel.quickScriptsRead) {
                                item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                                    EmptyState(stringResource(if (activeScriptTab == 0) R.string.no_quick_scripts_yet else R.string.no_fleet_commands_yet))
                                }
                            }
                            grouped.forEach { (category, items) ->
                                item(key = "category-$category", span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                                    Text(
                                        text = category,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = OmniTheme.status.info,
                                        modifier = Modifier.padding(top = 8.dp)
                                    )
                                }
                                // LazyGridScope has no uniqueItems helper (that one is for LazyListScope), so
                                // uniquify the ids with LazyKeys and emit one keyed item per script, in order.
                                val scriptKeys = LazyKeys.uniqueKeys(items.map { it.id })
                                items.forEachIndexed { index, s ->
                                    item(key = scriptKeys[index]) {
                                        OmniCard(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 84.dp)
                                                .combinedClickable(
                                                    onClick = { editScriptId = s.id },
                                                    onLongClick = { editScriptId = s.id }
                                                )
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Row(verticalAlignment = Alignment.Top) {
                                                    Text(
                                                        text = "${s.emoji} ${s.name}",
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 14.sp,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    IconButton(
                                                        onClick = { editScriptId = s.id },
                                                        modifier = Modifier.size(48.dp)
                                                    ) {
                                                        Icon(Icons.Filled.Edit, stringResource(R.string.edit_script), tint = OmniTheme.status.info, modifier = Modifier.size(16.dp))
                                                    }
                                                    IconButton(
                                                        onClick = {
                                                            deleteScope.launch { confirm.askDeleteScript(viewModel, s) }
                                                        },
                                                        modifier = Modifier.size(48.dp)
                                                    ) {
                                                        Icon(Icons.Filled.Delete, stringResource(R.string.delete_script_cd), tint = OmniTheme.status.error, modifier = Modifier.size(16.dp))
                                                    }
                                                }
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    if (s.availableForQuick) OmniBadge("Quick", color = OmniTheme.status.ok)
                                                    if (s.availableForFleet) OmniBadge("Fleet", color = OmniTheme.status.info)
                                                    if (!s.targetOs.equals("Any", ignoreCase = true)) OmniBadge(s.targetOs, color = OmniTheme.status.warn)
                                                    if (!s.targetSystem.equals("Any", ignoreCase = true)) OmniBadge(s.targetSystem, color = OmniTheme.status.accent)
                                                }
                                                Spacer(Modifier.height(4.dp))
                                                Text(
                                                    text = s.command,
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    fontFamily = OmniFonts.mono,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (s.notes.isNotBlank()) {
                                                    Text(
                                                        text = s.notes,
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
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
            }
        }
    }

    if (showCreateScriptSheet || editScript != null) {
                val existing = editScript
                val knownCategories = scripts.map { it.category.ifBlank { "General" } }.distinct().sorted()
        val addingFleetCommand = existing == null && createScriptTab == 1
        SharedScriptEditorDialog(
            existing = existing,
            title = if (existing != null) "Edit script" else "Add script",
            initialCommand = if (existing == null) sharedCommand else "",
            initialCategory = if (addingFleetCommand) "Fleet" else "General",
            defaultAvailableForQuick = !addingFleetCommand,
            defaultAvailableForFleet = addingFleetCommand,
            knownCategories = knownCategories,
            onDismiss = { showCreateScriptSheet = false; editScriptId = null; sharedCommand = "" },
            onSave = { draft ->
                if (existing != null) {
                    viewModel.updateQuickScript(
                        existing.copy(
                            emoji = draft.emoji,
                            name = draft.name,
                            command = draft.command,
                            category = draft.category,
                            availableForQuick = draft.availableForQuick,
                            availableForFleet = draft.availableForFleet,
                            targetOs = draft.targetOs,
                            targetSystem = draft.targetSystem,
                            notes = draft.notes,
                        )
                    )
                } else {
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
                }
                showCreateScriptSheet = false
                editScriptId = null
                sharedCommand = ""
            }
        )
    }
}

// 7.2 UNIFIED NETWORK TOOLS (Host Scan · Ping · Traceroute · Port Scan · Wake-on-LAN)
//
// One tabbed screen for all device-side network utilities. The target host is shared across the
// Ping / Traceroute / Port Scan tabs via viewModel.portScannerTarget (a VM-level field that already
// persists across recomposition and tab switches), so a host discovered in Host Scan or typed in one
// tab carries into the others. WoL keeps its own saved-target model.
@Composable
fun NetworkToolView(viewModel: AppViewModel) {
    // Subtab index lives in the VM so the app's global horizontal-swipe gesture (swipeNavigate) can
    // page between these tabs the same way it does Monitor/Infra/SFTP/Fleet.
    val tab = viewModel.activeNetworkTab
    val tabs = listOf(stringResource(R.string.network_tab_host_scan), stringResource(R.string.network_tab_wake_on_lan), stringResource(R.string.ping), stringResource(R.string.traceroute), stringResource(R.string.network_tab_port_scan), stringResource(R.string.network_tab_dns_lookup), stringResource(R.string.network_tab_whois), stringResource(R.string.network_tab_speed_test), stringResource(R.string.network_tab_tunnels))
    val pages = rememberSubtabPages(tab, tabs.size) { viewModel.activeNetworkTab = it }

    ToolScaffold(viewModel, stringResource(R.string.tools_network_tools)) {
        Column(modifier = Modifier.fillMaxSize()) {
            SubtabRow(pages, scrollable = true, edgePadding = 0.dp, containerColor = Color.Transparent) {
                tabs.forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { viewModel.activeNetworkTab = i }, text = { Text(label, fontSize = 12.sp) })
                }
            }
            SubtabPager(pages, Modifier.fillMaxSize()) { page ->
                Box(modifier = Modifier.fillMaxSize()) {
                    when (page) {
                        0 -> HostScanPanel(viewModel)
                        1 -> WolTab(viewModel)
                        2 -> PingTab(viewModel)
                        3 -> TracerouteTab(viewModel)
                        4 -> PortScanTab(viewModel)
                        5 -> DnsLookupTab(viewModel)
                        6 -> WhoisTab(viewModel)
                        7 -> SpeedTestTab(viewModel)
                        else -> TunnelsTab(viewModel)
                    }
                }
            }
        }
    }
}

// ── Host Scan: rich subnet sweep (hostname, MAC + vendor, open common ports) ──
//
// Unlike the per-tool LanHostPicker (which only fills in that one tab's target field), a result here
// is not yet bound to any tool — the user has just found a device. So tapping one opens an action
// sheet offering every tool that takes an address, plus saving it as a real OmniTerm host. These
// shortcuts deliberately live only on this tab: on Ping/Traceroute/Port Scan the user already chose
// the tool, and the picker there is correctly scoped to that choice.
/**
 * Host Scan: on Network tools' first tab, and over SNMP devices' screen for Find devices
 * ([networkTools] false), where a found device's network tools are left out: they are Network
 * tools' own tabs, and would take the user off the screen they are on.
 */
@Composable
internal fun HostScanPanel(viewModel: AppViewModel, networkTools: Boolean = true) {
    // Reads the shared session cache: a sweep run from any picker shows up here, and the button
    // force-refreshes it for everyone. Parent of the pickers — same underlying scanHosts() sweep.
    val hosts = viewModel.hostScanResults
    val scanning = viewModel.isLanScanInProgress
    val progress = viewModel.lanScanProgress
    val pingsError = LanScan.pingsProblem(viewModel.hostScanPings.trim().toIntOrNull())
    var actionsFor by remember { mutableStateOf<AppViewModel.ScannedHost?>(null) }
    var adding by remember { mutableStateOf<ScanAdd?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }

    actionsFor?.let { host ->
        ScannedHostActionsSheet(
            viewModel = viewModel,
            host = host,
            networkTools = networkTools,
            onAdd = { adding = it },
            onDismiss = { actionsFor = null },
        )
    }
    // "Add as …" opens its form here, over the scan, as the feature's own screen would.
    adding?.let { add -> ScanAddForm(viewModel, add) { adding = null } }

    // One list for the controls and the results, so Scan, the progress and every device stay
    // reachable by scrolling with the advanced options open and the keyboard up.
    OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().padding(12.dp).testTag("hostScan.list")) {
        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                Text(stringResource(R.string.sweep_your_local_network_and_gather),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CountField(
                    value = viewModel.hostScanPings,
                    onValueChange = { viewModel.hostScanPings = it },
                    label = stringResource(R.string.host_scan_pings),
                    error = pingsError,
                    tag = "hostScan.pings",
                    maxDigits = 1,
                    enabled = !scanning,
                )
                TextButton(onClick = { advanced = !advanced }, modifier = Modifier.testTag("hostScan.advanced")) {
                    Icon(if (advanced) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.host_scan_advanced))
                }
                if (advanced) HostScanAdvancedOptions(viewModel, enabled = !scanning)
                if (scanning) {
                    OutlinedButton(
                        onClick = { viewModel.cancelLanScan() },
                        modifier = Modifier.fillMaxWidth().testTag("hostScan.cancel"),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.host_scan_cancel))
                    }
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { if (progress.total == 0) 0f else progress.done / progress.total.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            stringResource(R.string.host_scan_progress, progress.cidr, progress.done, progress.total),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("hostScan.progress"),
                        )
                    } else {
                        Text(stringResource(R.string.scanning_network), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Button(
                        onClick = { viewModel.startLanScan() },
                        modifier = Modifier.fillMaxWidth().testTag("hostScan.scan"),
                        enabled = viewModel.hostScanProblem() == null,
                    ) {
                        Icon(Icons.Filled.Lan, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (hosts.isEmpty()) stringResource(R.string.scan_network) else stringResource(R.string.rescan_network))
                    }
                    when (val outcome = viewModel.lanScanOutcome) {
                        null -> if (hosts.isEmpty()) {
                            Text(stringResource(R.string.no_hosts_yet_run_a_scan), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        else -> Text(
                            hostScanOutcomeText(outcome),
                            fontSize = 12.sp,
                            color = if (outcome is AppViewModel.LanScanOutcome.Refused) OmniTheme.status.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("hostScan.result"),
                        )
                    }
                }
            }
        }
        items(hosts) { host ->
            ScannedHostCard(
                host = host,
                trailingIcon = Icons.Filled.MoreVert,
                trailingDesc = "Actions for this host",
                onClick = { actionsFor = host },
                modifier = Modifier.testTag("hostScan.host.${host.ip}"),
            )
        }
    }
}

/**
 * Host Scan's advanced options: whether it looks for SNMP devices (and what that sends), and the
 * ports its SNMP, SSH and Proxmox VE checks use, for devices that answer on other ones.
 */
@Composable
private fun HostScanAdvancedOptions(viewModel: AppViewModel, enabled: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.host_scan_snmp), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(
                checked = viewModel.hostScanSnmp,
                onCheckedChange = { viewModel.hostScanSnmp = it },
                enabled = enabled,
                modifier = Modifier.testTag("hostScan.snmp"),
            )
        }
        Text(stringResource(R.string.host_scan_snmp_privacy), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        @Composable
        fun port(label: Int, value: String, onChange: (String) -> Unit, what: String, tag: String, on: Boolean = true) {
            val error = if (on) LanScan.portProblem(what, value) else null
            OutlinedTextField(
                value = value,
                onValueChange = { onChange(it.filter(Char::isDigit).take(5)) },
                label = { Text(stringResource(label)) },
                modifier = Modifier.fillMaxWidth().testTag(tag),
                enabled = enabled && on,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
            )
        }
        port(R.string.host_scan_snmp_port, viewModel.hostScanSnmpPort, { viewModel.hostScanSnmpPort = it }, "SNMP", "hostScan.port.snmp", viewModel.hostScanSnmp)
        port(R.string.host_scan_ssh_port, viewModel.hostScanSshPort, { viewModel.hostScanSshPort = it }, "SSH", "hostScan.port.ssh")
        port(R.string.host_scan_proxmox_port, viewModel.hostScanProxmoxPort, { viewModel.hostScanProxmoxPort = it }, "Proxmox VE", "hostScan.port.proxmox")
    }
}

/** Host Scan's result line: what the last scan found and where, where it was stopped, or why it did not run. */
@Composable
private fun hostScanOutcomeText(outcome: AppViewModel.LanScanOutcome): String = when (outcome) {
    is AppViewModel.LanScanOutcome.Found -> pluralStringResource(R.plurals.host_scan_found, outcome.count, outcome.count, outcome.cidr)
    is AppViewModel.LanScanOutcome.Cancelled ->
        pluralStringResource(R.plurals.host_scan_cancelled, outcome.count, outcome.done, outcome.total, outcome.cidr, outcome.count)
    is AppViewModel.LanScanOutcome.Refused -> outcome.reason
}

// Rich per-host card shared by the Host Scan tab and the LAN host-picker popup, so both surfaces
// show the same detail (status dot, IP, hostname, MAC + vendor, open ports) instead of the old
// cramped IP+MAC row.
@Composable
private fun ScannedHostCard(
    host: AppViewModel.ScannedHost,
    onClick: () -> Unit,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    trailingDesc: String? = null,
    trailingTint: Color = OmniTheme.status.info,
    modifier: Modifier = Modifier,
) {
    OmniCard(
        modifier = modifier.fillMaxWidth().clickable { onClick() },

    ) {
        // SelectionContainer so a long-press can copy an IP/hostname/MAC straight off the card;
        // plain taps still fall through to the card's clickable.
        SelectionContainer {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(if (host.isOnline) OmniTheme.status.ok else OmniTheme.status.error))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(host.ip, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono, modifier = Modifier.weight(1f))
                    if (trailingIcon != null) {
                        Icon(trailingIcon, contentDescription = trailingDesc, tint = trailingTint, modifier = Modifier.size(18.dp))
                    }
                }
                if (host.hostname.isNotBlank()) {
                    // Deliberately NOT routed through HostDisplay: a live LAN scan result the user
                    // just requested, not a saved endpoint — the address IS the result.
                    Text(host.hostname, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    buildString {
                        append(host.mac.ifBlank { "MAC unavailable" })
                        if (host.vendor.isNotBlank()) append(" · ${host.vendor}")
                    },
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (host.openPorts.isNotEmpty()) {
                    Text(
                        stringResource(R.string.open_ports, host.openPorts.joinToString(", ")),
                        fontSize = 11.sp, fontFamily = OmniFonts.mono, color = OmniTheme.status.ok,
                    )
                }
                ScannedHostBadges(host)
            }
        }
    }
}

/**
 * What the scan's discovery found on [host]: an SNMP agent (v2c answering "public", and its v3
 * engine), SSH and Proxmox VE, as badges, with the SNMP agent's name and engine below.
 */
@Composable
private fun ScannedHostBadges(host: AppViewModel.ScannedHost) {
    val snmp = host.snmp
    val badges = buildList {
        if (snmp?.v2c == true) add("snmp.v2c" to stringResource(R.string.host_scan_badge_snmp_v2c))
        if (snmp?.v3 == true) add("snmp.v3" to stringResource(R.string.host_scan_badge_snmp_v3))
        host.sshPort?.let { add("ssh" to stringResource(R.string.host_scan_badge_ssh, it)) }
        host.proxmoxPort?.let { add("proxmox" to stringResource(R.string.host_scan_badge_proxmox, it)) }
    }
    if (badges.isEmpty()) return
    // The tunnel badge's neutral accent: these say what a device runs, not how well.
    val color = tunnelBadgeColor(MaterialTheme.colorScheme)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        badges.forEach { (kind, label) ->
            Text(
                label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.testTag("hostScan.badge.${host.ip}.$kind").outlinedBadge(color),
            )
        }
    }
    snmp?.system?.let { system ->
        Text(
            listOf(system.name, system.description).filter { it.isNotBlank() }.joinToString(" · "),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("hostScan.snmp.${host.ip}"),
        )
    }
    snmp?.engineId?.let { engine ->
        Text(
            stringResource(R.string.host_scan_engine_id, engine.hex, engine.madeBy),
            fontSize = 11.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("hostScan.engine.${host.ip}"),
        )
    }
}

/**
 * What you can do with a host you just discovered. Every entry hands the address to an existing
 * feature, so the address never has to be retyped: "Add as …" opens that feature's form pre-filled
 * right here ([onAdd]; nothing is saved until the user saves, and the first-connect host-key trust
 * gate still applies), and with [networkTools] the network tools switch to their own tab of this
 * screen with the run already underway.
 */
@Composable
private fun ScannedHostActionsSheet(
    viewModel: AppViewModel,
    host: AppViewModel.ScannedHost,
    networkTools: Boolean,
    onAdd: (ScanAdd) -> Unit,
    onDismiss: () -> Unit,
) {
    val adds = remember(host) { viewModel.scanAdds(host) }
    val context = LocalContext.current
    val alreadySaved by viewModel.servers.collectAsStateWithLifecycle()
    val savedMatch = remember(alreadySaved, host.ip) { alreadySaved.firstOrNull { it.host == host.ip } }

    // Run the action first, then dismiss: the tool functions switch tabs, and dismissing first would
    // drop this composable mid-click.
    fun act(block: () -> Unit) {
        block()
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(host.displayName, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (host.hostname.isNotBlank()) {
                    Text(host.ip, fontSize = 12.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        text = {
            Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState())) {
                if (savedMatch != null) {
                    Text(
                        stringResource(R.string.already_saved_as, savedMatch.name),
                        fontSize = 12.sp,
                        color = OmniTheme.status.info,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                } else {
                    HostActionRow(
                        icon = Icons.Filled.AddCircle,
                        label = stringResource(R.string.add_as_omniterm_host),
                        detail = when {
                            host.sshPort != null -> stringResource(R.string.host_scan_ssh_open, host.sshPort)
                            22 in host.openPorts -> stringResource(R.string.host_scan_ssh_open, 22)
                            else -> stringResource(R.string.host_scan_add_host_detail, host.ip)
                        },
                        tint = OmniTheme.status.info,
                        tag = "hostScan.add.ssh",
                    ) { act { adds.firstOrNull { it is ScanAdd.Host }?.let(onAdd) } }
                }
                if (host.snmp != null) {
                    HostActionRow(
                        icon = Icons.Filled.Router,
                        label = stringResource(R.string.host_scan_add_snmp),
                        detail = stringResource(if (host.snmp.v2c) R.string.host_scan_add_snmp_v2c else R.string.host_scan_add_snmp_v3),
                        tint = OmniTheme.status.info,
                        tag = "hostScan.add.snmp",
                    ) { act { adds.firstOrNull { it is ScanAdd.Snmp }?.let(onAdd) } }
                }
                if (host.proxmoxPort != null) {
                    HostActionRow(
                        icon = Icons.Filled.Dns,
                        label = stringResource(R.string.host_scan_add_proxmox),
                        detail = stringResource(R.string.host_scan_add_proxmox_detail, host.proxmoxPort),
                        tint = OmniTheme.status.info,
                        tag = "hostScan.add.proxmox",
                    ) { act { adds.firstOrNull { it is ScanAdd.Proxmox }?.let(onAdd) } }
                }
                if (networkTools) {
                    val pingDetail = when (val count = viewModel.toolPingCountOrNull() ?: DEFAULT_PING_COUNT) {
                        0 -> stringResource(R.string.ping_scan_until_stopped)
                        else -> pluralStringResource(R.plurals.ping_scan_requests, count, count)
                    }
                    HostActionRow(Icons.Filled.NetworkPing, stringResource(R.string.ping), pingDetail, tag = "hostScan.tool.ping") {
                        act { viewModel.pingTargetFromScan(host.ip) }
                    }
                }

                HostActionRow(Icons.Filled.ContentCopy, stringResource(R.string.copy_ip_address), host.ip) {
                    act {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("IP address", host.ip))
                    }
                }

                val addAs = buildList {
                    if (networkTools && host.mac.isNotBlank()) add(MenuAction(
                        label = stringResource(R.string.add_as_wake_on_lan_target),
                        testTag = "hostScan.add.wol",
                    ) { act { viewModel.addWolTargetFromScan(host) } })
                }
                val diagnose = buildList {
                    if (networkTools) {
                        add(MenuAction(
                            label = stringResource(R.string.traceroute),
                            testTag = "hostScan.tool.traceroute",
                        ) { act { viewModel.tracerouteTargetFromScan(host.ip) } })
                        add(MenuAction(
                            label = stringResource(R.string.port_scan),
                            testTag = "hostScan.tool.portScan",
                        ) { act { viewModel.portScanTargetFromScan(host.ip, host.openPorts) } })
                        add(MenuAction(
                            label = stringResource(R.string.dns_lookup),
                            testTag = "hostScan.tool.dns",
                        ) { act { viewModel.dnsLookupTargetFromScan(host.displayName) } })
                    }
                }
                if (addAs.isNotEmpty() || diagnose.isNotEmpty()) {
                    var moreOpen by remember { mutableStateOf(false) }
                    Box {
                        HostActionRow(
                            icon = Icons.Filled.MoreHoriz,
                            label = stringResource(R.string.more_actions),
                            tag = "hostScan.more",
                        ) { moreOpen = true }
                        ActionMenu(
                            moreOpen,
                            listOf(
                                MenuGroup(R.string.add_as, addAs),
                                MenuGroup(R.string.diagnose, diagnose),
                            ),
                        ) { moreOpen = false }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun HostActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    detail: String? = null,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    tag: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp)
            if (detail != null) {
                Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ── Shared LAN host picker for Ping / Traceroute / Port Scan ──
// Unlike the Host Scan tab, these tabs are about acting on a target the user already has in mind, so
// the discovered-host list must NOT occupy the top of the view by default. Instead this is a single
// button that opens a popup on demand. Opening the popup reuses the session-shared scan cache when
// it's still fresh (no redundant sweep) and only re-scans when stale or forced. Picking a host sets
// portScannerTarget — the field all three tabs read — and closes the popup.
@Composable
private fun LanHostPicker(viewModel: AppViewModel, modifier: Modifier = Modifier) {
    val coroutineScope = rememberSafeCoroutineScope("ToolsScreen")
    var showPicker by remember { mutableStateOf(false) }

    OutlinedButton(
        onClick = {
            showPicker = true
            // Reuse a fresh cache; otherwise this kicks off a sweep the popup will show progress for.
            coroutineScope.launch { viewModel.refreshLanScan(force = false) }
        },
        modifier = modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Lan, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.pick_lan_host), fontSize = 12.sp)
    }

    if (showPicker) {
        LanHostPickerDialog(
            viewModel = viewModel,
            onDismiss = { showPicker = false },
            onPick = { ip ->
                viewModel.portScannerTarget = ip
                showPicker = false
            },
        )
    }
}

@Composable
private fun LanHostPickerDialog(
    viewModel: AppViewModel,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val hosts = viewModel.hostScanResults
    val isScanning = viewModel.isLanScanInProgress
    val coroutineScope = rememberSafeCoroutineScope("ToolsScreen")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pick_a_lan_host)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { coroutineScope.launch { viewModel.refreshLanScan(force = true) } },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isScanning,
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.scanning_network))
                    } else {
                        Text(if (hosts.isEmpty()) stringResource(R.string.scan_lan) else stringResource(R.string.rescan_lan), fontSize = 12.sp)
                    }
                }
                if (!isScanning && hosts.isEmpty()) {
                    Text(stringResource(R.string.no_hosts_yet_run_a_scan), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val outcome = viewModel.lanScanOutcome
                if (!isScanning && outcome is AppViewModel.LanScanOutcome.Refused) {
                    Text(outcome.reason, fontSize = 12.sp, color = OmniTheme.status.error, modifier = Modifier.testTag("lanPicker.outcome"))
                }
                OverflowLazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(hosts) { host ->
                        ScannedHostCard(
                            host = host,
                            onClick = { onPick(host.ip) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

/**
 * Saved-host fill for a single text target (Ping/Traceroute/Port Scan, DNS, WHOIS): pick a host
 * from the Servers list and its effective address fills the field — the tunnel address when the
 * host is reached through a tunnel, else its direct address. Any saved host is pickable, online
 * or not: these tools probe reachability themselves, so SSH state must not gate them. Manual
 * typing stays untouched; editing the field away from the picked address clears the pick.
 */
@Composable
private fun SavedHostTargetPicker(
    viewModel: AppViewModel,
    currentTarget: String,
    onPick: (String) -> Unit,
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    if (servers.isEmpty()) return
    // The route now, per saved host ([AppViewModel.effectiveHostAddress] over
    // HostRoute.tunnelNow): the tunnel address only while the tunnel is the way there —
    // on a Wi-Fi it is not needed on, the direct host. Re-resolved when the Wi-Fi changes.
    val wifi by CurrentWifi.state.collectAsStateWithLifecycle()
    // Seeded synchronously from the direct addresses (known at once), then refined
    // asynchronously by tunnel resolution below: an empty start flipped the picker's
    // highlight a beat after it composed.
    var effectiveById by remember(servers, wifi) {
        mutableStateOf(servers.associate { it.id to it.host })
    }
    SafeLaunchedEffect(servers, wifi) {
        effectiveById = servers.associate { it.id to viewModel.effectiveHostAddress(it) }
    }
    fun effectiveHost(srv: ServerEntity): String = effectiveById[srv.id] ?: srv.host
    var pickedId by remember { mutableStateOf<Int?>(null) }
    val picked = servers.firstOrNull { it.id == pickedId }
    val selectedIds = if (picked != null && effectiveHost(picked) == currentTarget) setOf(picked.id) else emptySet()
    HostPickerField(
        label = stringResource(R.string.target_hosts),
        servers = servers,
        profiles = profiles,
        selectedIds = selectedIds,
        singleSelect = true,
        onToggle = { id ->
            servers.find { it.id == id }?.let { srv ->
                pickedId = id
                onPick(effectiveHost(srv))
            }
        },
    )
}

/** Ping and Traceroute's target: pick a LAN host, pick a saved host, or type one. Shared with Port Scan's target. */
@Composable
private fun TargetHostFields(
    viewModel: AppViewModel,
    targetLabelRes: Int = R.string.hostname_or_ip_address,
    keyboardType: KeyboardType = KeyboardType.Uri,
) {
    LanHostPicker(viewModel)
    SavedHostTargetPicker(viewModel, viewModel.portScannerTarget) { viewModel.portScannerTarget = it }
    OutlinedTextField(
        value = viewModel.portScannerTarget,
        onValueChange = { viewModel.portScannerTarget = it },
        label = { Text(stringResource(targetLabelRes)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    )
}

// ── Ping (device-side ICMP) ──
@Composable
private fun PingTab(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    val run = viewModel.toolPing
    // A ping runs while this tab is on screen, and stops when it goes.
    StopPingWhenLeft { why -> viewModel.stopPing(why) }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ColumnAboveList(listBelow = run.lines.isNotEmpty(), spacing = 12.dp, endShownFor = true.takeIf { run.lines.isNotEmpty() }) {
            TargetHostFields(viewModel)
            PingCountField(viewModel.toolPingCount, { viewModel.toolPingCount = it })
            val count = viewModel.toolPingCountOrNull()
            Button(
                onClick = {
                    if (run.running) {
                        viewModel.stopPing()
                    } else {
                        dismissKeyboard()
                        viewModel.startPing(viewModel.portScannerTarget, count ?: return@Button)
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("ping.start"),
                enabled = run.running || (viewModel.portScannerTarget.isNotBlank() && count != null),
            ) {
                if (run.running) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stop))
                } else {
                    Text(stringResource(R.string.start_ping))
                }
            }
            PingProgressLine(run)
            Text(stringResource(R.string.pings_are_sent_from_this_device),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (run.lines.isNotEmpty()) {
            OmniCard(modifier = Modifier.fillMaxWidth().weight(1f)) {
                StreamOutputBox(
                    failureHighlighted(run.lines, ::isPingFailureLine),
                    modifier = Modifier.fillMaxSize(),
                    look = StreamOutputLook.Plain,
                )
            }
        }
    }
}

// ── Traceroute (device-side) ──
@Composable
private fun TracerouteTab(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    // A trace runs while this tab is on screen, and stops when it goes (as Ping does).
    StopPingWhenLeft { viewModel.stopTraceroute() }
    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val traced = viewModel.tracerouteLines.isNotEmpty()
        ColumnAboveList(listBelow = traced, spacing = 12.dp, endShownFor = true.takeIf { traced }) {
            TargetHostFields(viewModel)
            Button(
                onClick = {
                    if (viewModel.tracerouteRunning) {
                        viewModel.stopTraceroute()
                    } else {
                        dismissKeyboard()
                        viewModel.startTraceroute(viewModel.portScannerTarget)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = viewModel.tracerouteRunning || viewModel.portScannerTarget.isNotBlank(),
            ) {
                if (viewModel.tracerouteRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stop))
                } else {
                    Text(stringResource(R.string.start_traceroute))
                }
            }
            Text(stringResource(R.string.traces_each_network_hop_from_this),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (viewModel.tracerouteLines.isNotEmpty()) {
            OmniCard(modifier = Modifier.fillMaxWidth().weight(1f)) {
                StreamOutputBox(
                    failureHighlighted(viewModel.tracerouteLines, ::isTracerouteFailureLine),
                    modifier = Modifier.fillMaxSize(),
                    look = StreamOutputLook.Plain,
                )
            }
        }
    }
}

// ── Port Scan (uses the shared target host) ──
@Composable
private fun PortScanTab(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val scanned = viewModel.portScannerResults.isNotEmpty()
        ColumnAboveList(listBelow = scanned, spacing = 12.dp, endShownFor = viewModel.portScannerError ?: true.takeIf { scanned }) {
            TargetHostFields(
                viewModel,
                targetLabelRes = R.string.target_host_ip_scan_pointer,
                keyboardType = KeyboardType.Phone,
            )

            // Mirrors the ViewModel's filter: comma parts that parse in 1..65535, at least one of them.
            val rangeParts = viewModel.portScannerRange.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val rangeValid = rangeParts.isNotEmpty() && rangeParts.all { it.toIntOrNull() in 1..65535 }
            OutlinedTextField(
                value = viewModel.portScannerRange,
                onValueChange = { viewModel.portScannerRange = it },
                label = { Text(stringResource(R.string.ports_list_range_comma_split)) },
                modifier = Modifier.fillMaxWidth().testTag("portScan.range"),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                isError = !rangeValid,
                supportingText = if (!rangeValid) {
                    { Text(stringResource(R.string.port_scan_range_error)) }
                } else {
                    null
                }
            )

            Button(
                onClick = {
                    if (viewModel.isPortScannerScanning) {
                        viewModel.stopPortScanner()
                    } else {
                        dismissKeyboard()
                        viewModel.runPortScanner()
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("portScan.start"),
                enabled = viewModel.isPortScannerScanning || (viewModel.portScannerTarget.isNotBlank() && rangeValid)
            ) {
                if (viewModel.isPortScannerScanning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stop))
                } else {
                    Text(stringResource(R.string.initiate_range_scan))
                }
            }

            if (viewModel.portScannerError != null) {
                Text(
                    text = viewModel.portScannerError ?: "",
                    color = OmniTheme.status.error,
                    fontSize = 13.sp,
                    fontFamily = OmniFonts.mono,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
        }

        SelectionContainer(modifier = Modifier.weight(1f)) {
            val results = viewModel.portScannerResults
            OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    results.isEmpty() && !viewModel.isPortScannerScanning && viewModel.portScannerError == null ->
                        item { EmptyState(stringResource(R.string.port_scan_prompt)) }
                    viewModel.portScanFinished && results.isNotEmpty() && results.none { it.second.contains("Open") } ->
                        item { EmptyState(stringResource(R.string.no_open_ports_found)) }
                }
                items(results) { (port, status) ->
                    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(stringResource(R.string.port_2, port), fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
                            Text(status, color = if (status.contains("Open")) OmniTheme.status.ok else OmniTheme.status.muted, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

// ── Wake-on-LAN: inline LAN scanner (like the other tabs) + saved targets + add/edit dialog ──
//
// The LAN scanner lives in the tab body, mirroring the Ping/Traceroute/Port Scan LanHostPicker, so
// all five tabs discover hosts the same way. Tapping a scanned host opens the Add dialog pre-filled
// with that host's name, MAC, and broadcast segment. The Add dialog itself is now scan-free.
@Composable
private fun WolTab(viewModel: AppViewModel) {
    val targetComputers by viewModel.wolTargets.collectAsStateWithLifecycle()
    // The editor's draft lives in the ViewModel (WolDialogDraft): dialog visibility derives
    // from it, so typed edits (SecureOn included) survive rotation/recreation.
    // "Add as Wake-on-LAN target" on the Host Scan tab lands here: it switches to this tab and
    // leaves the device in the VM, because this composable does not exist yet at the moment of the
    // tap and so cannot be handed the device directly.
    SafeLaunchedEffect(viewModel.pendingWolPrefill) {
        viewModel.pendingWolPrefill?.let { device ->
            viewModel.beginWolDialog(null, device)
            viewModel.pendingWolPrefill = null
        }
    }
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WolLanScanner(
                viewModel = viewModel,
                onPick = { device -> viewModel.beginWolDialog(null, device) },
            )
        }
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.saved_targets), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { viewModel.beginWolDialog(null, null) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.wrapContentWidth(unbounded = true).height(48.dp)) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.add_target), fontSize = 12.sp, softWrap = false)
            }
        }
        OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            if (targetComputers.isEmpty()) item { EmptyState(stringResource(R.string.no_wol_targets)) }
            items(targetComputers) { target ->
                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            WolStatusDot(viewModel, target.ipAddress)
                            Column {
                                Text(target.name, fontWeight = FontWeight.Bold)
                                Text(
                                    buildString {
                                        append("MAC: ${HostDisplay.sensitive(target.macAddress)} · Port ${target.port}")
                                        if (target.ipAddress.isNotBlank() && !HostDisplay.hideSensitiveInfo) append(" · ${target.ipAddress}")
                                    },
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (target.notes.isNotBlank()) {
                                    Text(
                                        target.notes,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (target.lastWokenTime > 0L) {
                                    Text(
                                        stringResource(R.string.wol_last_woken, formatShortDateTime(target.lastWokenTime)),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                // A magic packet is a single UDP send, so a spinner would only
                                // flash; disabling while in flight is enough to stop double-taps.
                                enabled = !viewModel.wolSendRunning,
                                onClick = { confirmAndWake(confirm, viewModel, target, context) },
                                colors = statusButtonColors(OmniTheme.status.ok),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(48.dp),
                            ) {
                                Icon(Icons.Filled.Power, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.wake), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            IconButton(onClick = { viewModel.beginWolDialog(target, null) }) {
                                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit_wol_target), tint = OmniTheme.status.info)
                            }
                            IconButton(
                                onClick = {
                                    confirm.ask(
                                        confirm.str(R.string.delete_wol_target_2),
                                        confirm.str(R.string.delete_from_wake_on_lan_targets, target.name),
                                        confirmLabel = confirm.str(R.string.delete),
                                    ) { viewModel.deleteWolTarget(target) }
                                }
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete_wol_target), tint = OmniTheme.status.error)
                            }
                        }
                    }
                }
            }
        }
    }

    // Draft-driven (WolDialogDraft in the VM): fields read/write the draft, so a rotation
    // re-seeds from it instead of from the saved target/scan prefill. Seeds (edit target,
    // scanned host, manual broadcast default) are applied once by beginWolDialog.
    viewModel.wolDialogDraft?.let { draft ->
        val editing = draft.editingId > 0
        val name = draft.name
        val mac = draft.mac
        val broadcastIp = draft.broadcastIp
        val ipAddress = draft.ipAddress
        val port = draft.portText
        val notes = draft.notes
        val secureOnPassword = draft.secureOnPassword
        // Why the view model refused the last save; shown here and the editor stays open.
        val saveError = viewModel.wolDialogSaveError
        // A malformed MAC makes the magic packet unroutable, and a blank port used to fall back to 9
        // silently -- both save a target that simply never wakes the machine.
        val macError = macAddressError(mac)
        val broadcastError = broadcastIpError(broadcastIp)
        val wolPortError = portError(port)
        val secureOnFieldError = secureOnError(secureOnPassword)
        fun dismissEditor() {
            viewModel.dismissWolDialogDraft()
        }
        val discardSubject = stringResource(R.string.discard_subject_wol_target)
        val dirty = draft.isDirty()
        var macMenuOpen by remember { mutableStateOf(false) }
        fun attemptDismissEditor() {
            if (dirty) {
                confirm.askDiscardUnsavedEdits(discardSubject) { dismissEditor() }
            } else {
                dismissEditor()
            }
        }

        AlertDialog(
            onDismissRequest = { attemptDismissEditor() },
            title = { Text(if (!editing) stringResource(R.string.configure_wol_pointer) else stringResource(R.string.edit_wol_pointer)) },
            text = {
                Column(
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(value = name, onValueChange = { viewModel.updateWolDialogDraft(draft.copy(name = it)) }, label = { Text(stringResource(R.string.machine_name)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = mac,
                        onValueChange = { viewModel.updateWolDialogDraft(draft.copy(mac = it)) },
                        label = { Text(stringResource(R.string.mac_address_target)) },
                        modifier = Modifier.fillMaxWidth(),
                        isError = mac.isNotEmpty() && macError != null,
                        supportingText = (macError?.takeIf { mac.isNotEmpty() }?.resolve() ?: draft.macNote.takeIf { it.isNotEmpty() })
                            ?.let { { Text(it) } },
                        trailingIcon = if (draft.macCandidates.size > 1) {
                            {
                                Box {
                                    IconButton(onClick = { macMenuOpen = true }) {
                                        Icon(
                                            Icons.Filled.ArrowDropDown,
                                            contentDescription = stringResource(R.string.wol_host_mac_candidates),
                                        )
                                    }
                                    OverflowDropdownMenu(expanded = macMenuOpen, onDismissRequest = { macMenuOpen = false }) {
                                        draft.macCandidates.forEach { candidate ->
                                            DropdownMenuItem(
                                                text = { Text(candidate) },
                                                onClick = {
                                                    viewModel.updateWolDialogDraft(draft.copy(mac = candidate, macNote = ""))
                                                    macMenuOpen = false
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            null
                        },
                    )
                    OutlinedTextField(
                        value = broadcastIp,
                        onValueChange = { viewModel.updateWolDialogDraft(draft.copy(broadcastIp = it)) },
                        label = { Text(stringResource(R.string.broadcast_ip_network_segment)) },
                        modifier = Modifier.fillMaxWidth(),
                        // Not the phone pad: an IPv6 unicast target needs hex letters and ':'.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        isError = broadcastIp.isNotEmpty() && broadcastError != null,
                        supportingText = {
                            Text(
                                broadcastError?.takeIf { broadcastIp.isNotEmpty() }?.resolve()
                                    ?: stringResource(R.string.wol_broadcast_hint),
                            )
                        },
                    )
                    OutlinedTextField(value = ipAddress, onValueChange = { viewModel.updateWolDialogDraft(draft.copy(ipAddress = it)) }, label = { Text(stringResource(R.string.host_ip_address_for_online_status)) }, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true)
                    OutlinedTextField(
                        value = port,
                        onValueChange = { viewModel.updateWolDialogDraft(draft.copy(portText = it.filter { c -> c.isDigit() })) },
                        label = { Text(stringResource(R.string.udp_port)) },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        isError = wolPortError != null,
                        supportingText = wolPortError?.let { { Text(it.resolve()) } },
                    )
                    OmniPasswordField(
                        value = secureOnPassword,
                        onValueChange = { viewModel.updateWolDialogDraft(draft.copy(secureOnPassword = it)) },
                        label = stringResource(R.string.wol_secure_on_password),
                        modifier = Modifier.fillMaxWidth(),
                        isError = secureOnFieldError != null,
                        supportingText = secureOnFieldError?.let { error -> { Text(error.resolve()) } },
                    )
                    OutlinedTextField(value = notes, onValueChange = { viewModel.updateWolDialogDraft(draft.copy(notes = it)) }, label = { Text(stringResource(R.string.notes)) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    saveError?.let { error ->
                        Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        // Only a save the view model accepted dismisses (it clears the draft,
                        // password included): a refusal stays open on the reason instead of
                        // pretending the target saved. A target set up from a saved host is
                        // offered a wake straight away, through the one wake flow.
                        val fromHost = !editing && draft.hostId > 0
                        viewModel.saveWolDialogDraft(
                            onNewTarget = { target ->
                                if (fromHost) confirmAndWake(confirm, viewModel, target, context)
                            },
                        ) { }
                    },
                    enabled = name.isNotBlank() && broadcastIp.isNotBlank() &&
                        macError == null && broadcastError == null && wolPortError == null && secureOnFieldError == null,
                ) {
                    Text(if (!editing) stringResource(R.string.add_configuration) else stringResource(R.string.save_changes_2))
                }
            },
            dismissButton = {
                TextButton(onClick = { attemptDismissEditor() }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
}

// ── Live online-status dot for a saved WoL target. Polls the host IP (ICMP, ARP-cache fallback)
// every 10s while visible. Grey = no IP configured / checking; green = up; red = no response. ──
@Composable
private fun WolStatusDot(viewModel: AppViewModel, ip: String) {
    // null = unknown/checking, true = online, false = offline.
    var online by remember(ip) { mutableStateOf<Boolean?>(null) }
    // Keying on wolStatusRefreshTick restarts this effect when the WoL tab is pulled to refresh, so the
    // dot re-pings immediately instead of waiting out the rest of its 10s poll interval. The ping
    // loop itself runs only while resumed, so a backgrounded app stops probing every target.
    var resumed by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    SafeLaunchedEffect(ip, viewModel.wolStatusRefreshTick, resumed) {
        if (!resumed || ip.isBlank()) { if (ip.isBlank()) online = null; return@SafeLaunchedEffect }
        while (true) {
            online = viewModel.pingWolHost(ip)
            delay(10_000)
        }
    }
    val color = when (online) {
        true -> OmniTheme.status.ok
        false -> OmniTheme.status.error
        null -> OmniTheme.status.muted
    }
    Box(modifier = Modifier.padding(end = 10.dp).size(10.dp).clip(CircleShape).background(color))
}

// ── LAN scanner for the Wake-on-LAN tab. Like LanHostPicker, the discovered-host list lives in a
// popup (opened on demand) rather than inline, so it doesn't push the saved targets down the screen.
// Instead of setting a shared target, it hands the tapped host to [onPick] so the caller can open the
// Add-target dialog pre-filled from it.
@Composable
private fun WolLanScanner(viewModel: AppViewModel, onPick: (AppViewModel.ScannedWolDevice) -> Unit) {
    val coroutineScope = rememberSafeCoroutineScope("ToolsScreen")
    var showPicker by remember { mutableStateOf(false) }

    OutlinedButton(
        onClick = {
            showPicker = true
            // Reuse a fresh session-cached scan; only sweep when stale (see refreshLanScan).
            coroutineScope.launch { viewModel.refreshLanScan(force = false) }
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Lan, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.scan_lan_to_add_a_target), fontSize = 12.sp)
    }

    if (showPicker) {
        LanHostPickerDialog(
            viewModel = viewModel,
            onDismiss = { showPicker = false },
            onPick = { ip ->
                val host = viewModel.hostScanResults.firstOrNull { it.ip == ip }
                onPick(
                    AppViewModel.ScannedWolDevice(
                        name = host?.hostname?.ifBlank { "LAN Device" } ?: "LAN Device",
                        mac = host?.mac ?: "",
                        ip = ip,
                        isOnline = host?.isOnline ?: true,
                        broadcastIp = viewModel.wolBroadcastFor(ip),
                    )
                )
                showPicker = false
            },
        )
    }
}

// 7.5 CREDENTIAL KEYCHAINS PANEL

@Composable
fun AuthKeysToolView(viewModel: AppViewModel) {
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    val keysList by viewModel.keys.collectAsStateWithLifecycle()
    val profilesList by viewModel.profiles.collectAsStateWithLifecycle()
    // What uses each key, for its "Used by N hosts" line (ResourceUsage, the same count every
    // delete is refused by). Null until read, so nothing claims "unused" before it knows.
    val usageRows by viewModel.usageRows.collectAsStateWithLifecycle()
    var deletingProfileId by rememberSaveable { mutableStateOf<Int?>(null) }
    var deletingKeyAlias by rememberSaveable { mutableStateOf<String?>(null) }
    var usageKeyAlias by rememberSaveable { mutableStateOf<String?>(null) }
    var showCreateKey by remember { mutableStateOf(false) }
    var showCreateProfile by remember { mutableStateOf(false) }
    var showImportKeyDialog by remember { mutableStateOf(false) }
    var editProfile by remember { mutableStateOf<CredentialProfileEntity?>(null) }
    var editKey by remember { mutableStateOf<SshKeyEntity?>(null) }
    var authFeedback by remember { mutableStateOf("") }
    var authFeedbackOk by remember { mutableStateOf(true) }
    var showAuthOption by remember { mutableStateOf(false) }
    var generatedKeyResult by remember { mutableStateOf<GeneratedKey?>(null) }
    // The generated key is on a security key: its "private key" is a key file holding no secret.
    val context = LocalContext.current
    val clipboardScope = rememberSafeCoroutineScope("ToolsScreen")

    // Refresh trusted host keys once when the screen opens. Kept at the composable's top level (not
    // inside the LazyColumn item that renders them) so it fires once, instead of re-firing every time
    // that row scrolls back into composition.
    SafeLaunchedEffect(Unit) { viewModel.refreshKnownHosts() }

    // Play Store free tier allows a single saved credential (profiles + keys combined).
    val credentialLimitReached = viewModel.hasCredentialProfileLimit &&
        (profilesList.size + keysList.size) >= viewModel.credentialProfileLimit

    ToolScaffold(
        viewModel = viewModel,
        title = stringResource(R.string.auth_keys_profiles),
        onAdd = { showAuthOption = true },
        addEnabled = !credentialLimitReached
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize().padding(12.dp)) {

                if (credentialLimitReached) {
                    item {
                        Text(
                            viewModel.credentialProfileLimitMessage(),
                            color = OmniTheme.status.warn,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }

                if (authFeedback.isNotBlank()) {
                    item {
                        Text(
                            authFeedback,
                            color = if (authFeedbackOk) OmniTheme.status.ok else OmniTheme.status.error,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
                item { Text(stringResource(R.string.credential_profiles_username_password), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
                if (profilesList.isEmpty()) item { EmptyState(stringResource(R.string.no_credential_profiles)) }
                items(profilesList) { profile ->
                    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(profile.profileName, fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.user_auth, profile.username, profile.authType), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Row {
                                IconButton(modifier = Modifier.testTag("profile.edit.${profile.id}"), onClick = { editProfile = profile }) {
                                    Icon(Icons.Filled.Edit, stringResource(R.string.edit_profile_cd), tint = OmniTheme.status.info)
                                }
                                IconButton(modifier = Modifier.testTag("profile.delete.${profile.id}"), onClick = { deletingProfileId = profile.id }) {
                                    Icon(Icons.Filled.Delete, stringResource(R.string.delete_profile_cd), tint = OmniTheme.status.error)
                                }
                            }
                        }
                    }
                }

                item { Text(stringResource(R.string.ssh_keys), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp)) }
                if (keysList.isEmpty()) item { EmptyState(stringResource(R.string.no_ssh_keys_stored)) }
                items(keysList) { key ->
                    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(key.alias, fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.crypto_fingerprint, key.keyType, key.fingerprint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                usageRows?.let { rows ->
                                    val hosts = ResourceUsage.hostCount(SharedResource.Key(key.alias), rows)
                                    Text(
                                        pluralStringResource(R.plurals.used_by_hosts, hosts, hosts),
                                        fontSize = 11.sp,
                                        color = OmniTheme.status.info,
                                        modifier = Modifier.clickable { usageKeyAlias = key.alias }.testTag("authKeys.usedBy.${key.id}"),
                                    )
                                }
                                certificateSummary(key.certificate)?.let { (summary, problem) ->
                                    Text(
                                        summary,
                                        fontSize = 11.sp,
                                        color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("authKeys.certificate.${key.id}"),
                                    )
                                }
                            }
                            Row {
                                IconButton(onClick = { viewModel.openKeyInstall(keyAlias = key.alias) }, modifier = Modifier.testTag("authKeys.install.${key.id}")) {
                                    Icon(Icons.Filled.Upload, stringResource(R.string.key_install_on_hosts), tint = OmniTheme.status.accent)
                                }
                                IconButton(onClick = { editKey = key }) {
                                    Icon(Icons.Filled.Edit, stringResource(R.string.edit_key_cd), tint = OmniTheme.status.accent)
                                }
                                IconButton(modifier = Modifier.testTag("authKeys.delete.${key.id}"), onClick = { deletingKeyAlias = key.alias }) {
                                    Icon(Icons.Filled.Delete, stringResource(R.string.delete_key_cd), tint = OmniTheme.status.error)
                                }
                            }
                        }
                    }
                }

                item {
                    val hosts = viewModel.knownHosts
                    Column {
                        SectionHeader(stringResource(R.string.trusted_host_keys), modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                        if (hosts.isEmpty()) {
                            Text(stringResource(R.string.no_trusted_host_keys_yet), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                        } else {
                            hosts.forEach { kh ->
                                OmniCard(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), ) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            // KnownHost carries no user-given name, so there is nothing to
                                            // substitute — mask the address outright when hiding sensitive info.
                                            Text(HostDisplay.sensitive(kh.host), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            Text("${kh.keyType} · ${kh.fingerprint}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                                        }
                                        IconButton(onClick = {
                                            confirm.ask(confirm.str(R.string.remove_trusted_key), confirm.str(R.string.remove_the_trusted_ssh_host_key, HostDisplay.sensitive(kh.host)), confirmLabel = confirm.str(R.string.remove)) {
                                                viewModel.removeKnownHost(kh.host)
                                            }
                                        }) {
                                            Icon(Icons.Filled.Delete, stringResource(R.string.remove_trusted_key_cd), tint = OmniTheme.status.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAuthOption) {
        AlertDialog(
            onDismissRequest = { showAuthOption = false },
            title = { Text(stringResource(R.string.add_authentication_source)) },
            text = {
                OverflowDialogBody {
                    ListItem(modifier = Modifier.clickable { showAuthOption = false; showCreateProfile = true }) {
                        Text(stringResource(R.string.profile_user_pass))
                    }
                    ListItem(modifier = Modifier.clickable { showAuthOption = false; showCreateKey = true }) {
                        Text(stringResource(R.string.generate_ssh_key))
                    }
                    ListItem(modifier = Modifier.clickable { showAuthOption = false; showImportKeyDialog = true }) {
                        Text(stringResource(R.string.import_ssh_key))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAuthOption = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    if (showCreateProfile) {
        CreateCredentialProfileDialog(
            viewModel = viewModel,
            onDismiss = { showCreateProfile = false },
            onFeedback = { ok, msg -> authFeedbackOk = ok; authFeedback = msg },
        )
    }

    if (showCreateKey) {
        GenerateKeyDialog(
            viewModel = viewModel,
            onDismiss = { showCreateKey = false },
            onGenerated = { generatedKeyResult = it },
            onFinished = { ok, msg -> authFeedbackOk = ok; authFeedback = msg },
        )
    }

    if (showImportKeyDialog) {
        ImportKeyDialog(
            viewModel = viewModel,
            onDismiss = { showImportKeyDialog = false },
            onImported = { _, msg ->
                authFeedbackOk = true
                authFeedback = msg
                showImportKeyDialog = false
            },
        )
    }

    deletingProfileId?.let { id -> profilesList.firstOrNull { it.id == id } }?.let { profile ->
        DeleteSharedResourceDialog(
            viewModel = viewModel,
            resource = SharedResource.Profile(profile.id),
            name = profile.profileName,
            title = stringResource(R.string.delete_profile),
            body = stringResource(R.string.delete_credential_profile_unused, profile.profileName),
            onDismiss = { deletingProfileId = null },
            onDeleted = { deletingProfileId = null },
        )
    }
    deletingKeyAlias?.let { alias -> keysList.firstOrNull { it.alias == alias } }?.let { key ->
        DeleteSharedResourceDialog(
            viewModel = viewModel,
            resource = SharedResource.Key(key.alias),
            name = key.alias,
            title = stringResource(R.string.delete_key),
            body = stringResource(R.string.delete_ssh_key_unused, key.alias),
            onDismiss = { deletingKeyAlias = null },
            onDeleted = { deletingKeyAlias = null },
        )
    }
    usageKeyAlias?.let { alias -> keysList.firstOrNull { it.alias == alias } }?.let { key ->
        ResourceUsageDialog(viewModel, SharedResource.Key(key.alias), key.alias) { usageKeyAlias = null }
    }

    // Edit an existing credential profile (name / username / password).
    editProfile?.let { profile ->
        EditCredentialProfileDialog(viewModel, profile, onDismiss = { editProfile = null }) { ok, msg ->
            authFeedbackOk = ok
            authFeedback = msg
            if (ok) editProfile = null
        }
    }

    // Edit an existing SSH key: rename and/or replace the key material.
    editKey?.let { key ->
        var alias by remember(key.id) { mutableStateOf(key.alias) }
        var newPrivate by remember(key.id) { mutableStateOf("") }
        var newPublic by remember(key.id) { mutableStateOf("") }
        var passphrase by remember(key.id) { mutableStateOf("") }
        var certificate by remember(key.id) { mutableStateOf(key.certificate) }
        var editError by remember(key.id) { mutableStateOf<String?>(null) }
        val pickPrivateKey = rememberTextFilePicker { newPrivate = it }
        val pickCertificate = rememberTextFilePicker { certificate = it }
        val discardSubject = stringResource(R.string.discard_subject_key)
        val keyDirty = alias != key.alias || newPrivate.isNotBlank() || newPublic.isNotBlank() ||
            passphrase.isNotBlank() || certificate != key.certificate
        fun attemptDismissKeyEdit() {
            if (keyDirty) {
                confirm.askDiscardUnsavedEdits(discardSubject) { editKey = null }
            } else {
                editKey = null
            }
        }
        AlertDialog(
            onDismissRequest = { attemptDismissKeyEdit() },
            title = { Text(stringResource(R.string.edit_ssh_key)) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                ) {
                    OutlinedTextField(value = alias, onValueChange = { alias = it }, label = { Text(stringResource(R.string.key_alias_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.renaming_updates_every_host_and_profile),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    KeyTextField(
                        title = stringResource(R.string.replacement_private_key_optional),
                        value = newPrivate,
                        onValueChange = { newPrivate = it },
                        label = stringResource(R.string.begin_private_key),
                        height = 120.dp,
                        maxLines = 6,
                        pickLabel = stringResource(R.string.load_private_key_from_file),
                        pick = pickPrivateKey,
                    )
                    KeyTextField(
                        title = stringResource(R.string.replacement_public_key_optional),
                        value = newPublic,
                        onValueChange = { newPublic = it },
                        label = stringResource(R.string.ssh_leave_blank_to_auto_derive),
                        height = 80.dp,
                        maxLines = 3,
                    )
                    if (newPrivate.isNotBlank()) {
                        KeyPassphraseField(passphrase, { passphrase = it }, "authKeys.edit.passphrase")
                    }
                    CertificateField(certificate, { certificate = it }, pickCertificate, "authKeys.edit.certificate")
                    editError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("authKeys.edit.error"))
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = alias.isNotBlank(),
                    onClick = {
                        editError = null
                        val editedCertificate = certificate.takeIf { it.trim() != key.certificate.trim() || newPrivate.isNotBlank() }
                        viewModel.updateSshKey(key, alias, newPrivate, newPublic, passphrase, editedCertificate) { ok, msg ->
                            authFeedbackOk = ok
                            authFeedback = msg
                            if (ok) editKey = null else editError = msg
                        }
                    }
                ) { Text(stringResource(R.string.save_changes)) }
            },
            dismissButton = { TextButton(onClick = { attemptDismissKeyEdit() }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    generatedKeyResult?.let { generated ->
        GeneratedKeyDialog(viewModel = viewModel, generated = generated, onDismiss = { generatedKeyResult = null })
    }
}

/** A key's passphrase, asked for when importing it: OmniTerm stores the key opened, encrypted on the phone. */
/**
 * Edit a saved credential profile's name, username and (password profiles) password: from Tools >
 * Auth & keys, or from a "Used by" list naming it. [onFinished] gets each save's outcome; the
 * caller closes the dialog on success.
 */
@Composable
internal fun EditCredentialProfileDialog(
    viewModel: AppViewModel,
    profile: CredentialProfileEntity,
    onDismiss: () -> Unit,
    onFinished: (ok: Boolean, message: String) -> Unit,
) {
    var pName by rememberSaveable(profile.id) { mutableStateOf(profile.profileName) }
    var pUser by rememberSaveable(profile.id) { mutableStateOf(profile.username) }
    // A typed password stays plain remember: saved instance state is persisted to disk.
    var pPass by remember(profile.id) { mutableStateOf("") }
    var pKey by rememberSaveable(profile.id) { mutableStateOf(profile.keyAlias) }
    val savedKeys by viewModel.keys.collectAsStateWithLifecycle()
    var saving by remember(profile.id) { mutableStateOf(false) }
    var saveError by remember(profile.id) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.edit_credential_profile)) },
        text = {
            Column(modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = pName, onValueChange = { pName = it }, enabled = !saving, label = { Text(stringResource(R.string.profile_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = pUser, onValueChange = { pUser = it }, enabled = !saving, label = { Text(stringResource(R.string.username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (profile.authType == "password") {
                    OmniPasswordField(
                        value = pPass,
                        onValueChange = { if (!saving) pPass = it },
                        label = stringResource(R.string.password_leave_blank_to_keep_current),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(stringResource(R.string.key_profile_bound_to_key, pKey ?: "?"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // Another key can be chosen here, so a key only this profile uses can be let go of.
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        savedKeys.forEach { key ->
                            FilterChip(
                                selected = pKey == key.alias,
                                enabled = !saving,
                                onClick = { pKey = key.alias },
                                label = { Text(key.alias) },
                                modifier = Modifier.testTag("profile.key.${key.id}"),
                            )
                        }
                    }
                }
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("profile.save.error")) }
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && pName.isNotBlank() && pUser.isNotBlank(),
                onClick = {
                saving = true
                saveError = null
                viewModel.updateCredentialProfile(profile, pName, pUser, pPass, pKey) { ok, msg ->
                    saving = false
                    saveError = if (ok) null else msg
                    onFinished(ok, msg)
                }
            }) {
                if (saving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(if (saving) R.string.saving else R.string.save_changes))
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/**
 * Import an existing private key (pasted or from a file), shared by Tools > Auth & keys and the
 * host editor's key picker. [onImported] gets the saved alias and the result message; a failure
 * stays inside the dialog. The key text lives only in this dialog's memory, never in saved state.
 */
@Composable
internal fun ImportKeyDialog(viewModel: AppViewModel, onDismiss: () -> Unit, onImported: (alias: String, message: String) -> Unit) {
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    var importAlias by remember { mutableStateOf("") }
    var importedPrivateKey by remember { mutableStateOf("") }
    var importedPublicKey by remember { mutableStateOf("") }
    var importPassphrase by remember { mutableStateOf("") }
    var importedCertificate by remember { mutableStateOf("") }
    // Shown inside the dialog: the screen's feedback line sits behind it, so a failed import
    // otherwise looked like a Save button that did nothing.
    var importError by remember { mutableStateOf<String?>(null) }
    val pickPrivateKey = rememberTextFilePicker { importedPrivateKey = it }
    val pickPublicKey = rememberTextFilePicker { importedPublicKey = it }
    val pickCertificate = rememberTextFilePicker { importedCertificate = it }
    val discardSubject = stringResource(R.string.discard_subject_key)
    val importDirty = importAlias.isNotBlank() || importedPrivateKey.isNotBlank() ||
        importedPublicKey.isNotBlank() || importPassphrase.isNotBlank() || importedCertificate.isNotBlank()
    fun attemptDismissImport() {
        if (importDirty) {
            confirm.askDiscardUnsavedEdits(discardSubject) { onDismiss() }
        } else {
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = { attemptDismissImport() },
        title = { Text(stringResource(R.string.import_existing_ssh_key)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
            ) {
                Text(
                    stringResource(R.string.only_the_private_key_is_required),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(value = importAlias, onValueChange = { importAlias = it }, label = { Text(stringResource(R.string.key_custom_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

                KeyTextField(
                    title = stringResource(R.string.private_key_required),
                    value = importedPrivateKey,
                    onValueChange = { importedPrivateKey = it },
                    label = stringResource(R.string.begin_private_key),
                    height = 130.dp,
                    maxLines = 6,
                    pickLabel = stringResource(R.string.load_private_key_from_file),
                    pick = pickPrivateKey,
                )

                KeyTextField(
                    title = stringResource(R.string.public_key_optional),
                    value = importedPublicKey,
                    onValueChange = { importedPublicKey = it },
                    label = stringResource(R.string.ssh_rsa_aaaa_leave_blank_to),
                    height = 90.dp,
                    maxLines = 3,
                    pickLabel = stringResource(R.string.load_public_key_pub_from_file),
                    pick = pickPublicKey,
                )
                KeyPassphraseField(importPassphrase, { importPassphrase = it }, "authKeys.import.passphrase")
                CertificateField(importedCertificate, { importedCertificate = it }, pickCertificate, "authKeys.import.certificate")
                importError?.let { message ->
                    Text(
                        message,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("authKeys.import.error"),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = importAlias.isNotBlank() && importedPrivateKey.isNotBlank(),
                onClick = {
                    importError = null
                    viewModel.addSshKey(importAlias, "", importedPrivateKey, importedPublicKey, importPassphrase, importedCertificate) { ok, msg ->
                        if (ok) onImported(importAlias, msg) else importError = msg
                    }
                }
            ) {
                Text(stringResource(R.string.save_key))
            }
        },
        dismissButton = {
            TextButton(onClick = { attemptDismissImport() }) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun KeyPassphraseField(value: String, onValueChange: (String) -> Unit, tag: String) {
    Text(stringResource(R.string.key_passphrase_optional), fontWeight = FontWeight.Bold, fontSize = 14.sp)
    OmniPasswordField(
        value = value,
        onValueChange = onValueChange,
        label = stringResource(R.string.key_passphrase_optional),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
    Text(stringResource(R.string.key_passphrase_explainer), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A key's OpenSSH certificate: pasted, or loaded from its -cert.pub file. */
@Composable
private fun CertificateField(value: String, onValueChange: (String) -> Unit, pick: () -> Unit, tag: String) {
    KeyTextField(
        title = stringResource(R.string.ssh_certificate_optional),
        value = value,
        onValueChange = onValueChange,
        label = stringResource(R.string.ssh_certificate_hint),
        height = 90.dp,
        maxLines = 3,
        modifier = Modifier.testTag(tag),
        pickLabel = stringResource(R.string.load_certificate_from_file),
        pick = pick,
    )
    Text(stringResource(R.string.ssh_certificate_explainer), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Key text (a private or public key, a certificate) under its [title], pasted or loaded from a file with [pick]. */
@Composable
private fun KeyTextField(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    height: Dp,
    maxLines: Int,
    modifier: Modifier = Modifier,
    pickLabel: String? = null,
    pick: () -> Unit = {},
) {
    Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth().height(height),
        maxLines = maxLines,
    )
    if (pickLabel != null) {
        OutlinedButton(onClick = pick, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Folder, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(pickLabel)
        }
    }
}

/** What a key's [certificate] says about who and until when, and whether that is a problem now; null without one. */
@Composable
private fun certificateSummary(certificate: String): Pair<String, Boolean>? {
    if (certificate.isBlank()) return null
    val parsed = remember(certificate) { runCatching { SshCertificate.parse(certificate) }.getOrNull() } ?: return null
    val now = System.currentTimeMillis() / 1000
    val date = { seconds: Long -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(seconds * 1000)) }
    val who = parsed.principals.joinToString(", ").ifEmpty { stringResource(R.string.ssh_certificate_any_user) }
    return when {
        parsed.isExpired(now) -> stringResource(R.string.ssh_certificate_expired, date(parsed.validBefore)) to true
        parsed.isNotYetValid(now) -> stringResource(R.string.ssh_certificate_not_yet, date(parsed.validAfter)) to true
        parsed.validBefore == Long.MAX_VALUE -> stringResource(R.string.ssh_certificate_summary_forever, who) to false
        else -> stringResource(R.string.ssh_certificate_summary, who, date(parsed.validBefore)) to false
    }
}

// 7.7 BACKUPS SCHEDULERS PANEL
@Composable
private fun BackupSelectionFeedback(viewModel: AppViewModel) {
    if (viewModel.backupSelectionSaving) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.remembering_backup_selection), fontSize = 11.sp)
    }
    viewModel.backupSelectionError?.let {
        Text(it, color = OmniTheme.status.error, fontSize = 11.sp)
    }
}

@Composable
fun BackupToolView(viewModel: AppViewModel) {
    val importScope = rememberSafeCoroutineScope("ToolsScreen")
    var importReading by remember { mutableStateOf(false) }
    var importInspecting by remember { mutableStateOf(false) }
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    var showImportPasswordDialog by remember { mutableStateOf(false) }
    var showExportPasswordDialog by remember { mutableStateOf(false) }
    var showExportSelectionDialog by remember { mutableStateOf(false) }
    var showRestoreSelectionDialog by remember { mutableStateOf(false) }
    var pendingImportContent by remember { mutableStateOf("") }
    var pendingRestorePassword by remember { mutableStateOf("") }
    var pendingExportSelection by remember { mutableStateOf(BackupSelection()) }
    var restoreSelection by remember { mutableStateOf(BackupSelection()) }
    var restoreContents by remember { mutableStateOf<BackupContents?>(null) }
    var restoreHosts by remember { mutableStateOf<List<BackupHostOption>>(emptyList()) }
    var selectedRestoreHostIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var importPassword by remember { mutableStateOf("") }
    var exportPassword by remember { mutableStateOf("") }
    var pendingExportPassword by remember { mutableStateOf("") }
    // A confirmed restore waiting on its App Lock check (U3-1): held here, between the
    // plain restore confirmation and the restore itself, only while this phone has a PIN.
    var pendingLockAuthenticatedRestore by remember { mutableStateOf<PendingAuthenticatedRestore?>(null) }
    // While App Lock is on, an export first asks for App Lock / the device lock.
    var showExportAuthDialog by remember { mutableStateOf(false) }
    val exportSelection = viewModel.backupExportSelection
    fun setExportSelection(selection: BackupSelection) {
        viewModel.updateBackupExportSelection(selection)
    }

    fun cancelExport() {
        showExportSelectionDialog = false
        showExportPasswordDialog = false
        showExportAuthDialog = false
        viewModel.clearPendingBackupExport()
        exportPassword = ""
        pendingExportPassword = ""
        pendingExportSelection = BackupSelection()
        viewModel.reportBackupFeedback("Backup cancelled. Nothing was written.")
    }
    fun cancelRestore() {
        showImportPasswordDialog = false
        showRestoreSelectionDialog = false
        pendingImportContent = ""
        importPassword = ""
        pendingRestorePassword = ""
        restoreContents = null
        restoreHosts = emptyList()
        selectedRestoreHostIds = emptySet()
        viewModel.reportBackupFeedback("Restore cancelled. Nothing was changed.")
    }

    ToolScaffold(viewModel, stringResource(R.string.tools_app_backup)) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScrollWithIndicators(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.omniterm_app_backup), fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.exports_omniterm_s_own_configuration_saved),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.last_backup, if (viewModel.lastBackupExportTime <= 0L) "Never" else formatDateTime(viewModel.lastBackupExportTime)),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val context = LocalContext.current
                    val importBackupLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
                    ) { uri ->
                        if (uri != null && !importReading && !importInspecting) {
                            importReading = true
                            viewModel.reportBackupFeedback("")
                            importScope.launch {
                                try {
                                    val (content, needsPassword) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        val text = requireNotNull(context.contentResolver.openInputStream(uri)) {
                                            "The selected backup file could not be opened."
                                        }.use { readBackupTextLimited(it) }
                                        text to viewModel.backupNeedsPassword(text)
                                    }
                                    pendingImportContent = content
                                    if (needsPassword) {
                                        showImportPasswordDialog = true
                                    } else {
                                        importInspecting = true
                                        viewModel.inspectBackupContents(content, "") { ok, contents, msg ->
                                            if (ok && contents != null) {
                                                restoreContents = contents
                                                restoreSelection = backupSelectionFromContents(contents)
                                                viewModel.inspectBackupHosts(content, "") { hostsOk, hosts, hostsMsg ->
                                                    importInspecting = false
                                                    if (hostsOk) {
                                                        restoreHosts = hosts
                                                        selectedRestoreHostIds = preselectedRestoreHosts(hosts, viewModel)
                                                        showRestoreSelectionDialog = true
                                                    } else {
                                                        viewModel.reportBackupFeedback(hostsMsg, false)
                                                    }
                                                }
                                            } else {
                                                importInspecting = false
                                                viewModel.reportBackupFeedback(msg, false)
                                            }
                                        }
                                    }
                                } catch(e: Exception) {
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    pendingImportContent = ""
                                    viewModel.reportBackupFeedback(e.message ?: "Error reading backup file.", false)
                                } finally {
                                    importReading = false
                                }
                            }
                        } else if (uri == null) {
                            cancelRestore()
                        }
                    }

                    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
                        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
                    ) { uri ->
                        if (uri != null) {
                            viewModel.exportStagedBackup(uri, context)
                        } else {
                            cancelExport()
                        }
                    }

                    // The choices go to the ViewModel for as long as the picker is open: this
                    // screen's own state is gone if Android recreates it meanwhile.
                    fun openExportPicker(authenticated: Boolean) {
                        viewModel.stageBackupExport(
                            AppViewModel.PendingBackupExport(pendingExportPassword, pendingExportSelection, authenticated),
                        )
                        pendingExportPassword = ""
                        val opened = launcher.launchOrTell(
                            "omniterm_backup_${System.currentTimeMillis() / 1000}.json",
                            context,
                            R.string.no_app_saves_files,
                        )
                        if (!opened) viewModel.clearPendingBackupExport()
                    }

                    // While App Lock is on the export asks for App Lock / the device
                    // lock before the file picker opens; cancelling it writes nothing.
                    fun startExportPicker() {
                        if (viewModel.isAppLockEnabled) {
                            showExportAuthDialog = true
                        } else {
                            openExportPicker(authenticated = false)
                        }
                    }

                    Text(stringResource(R.string.tap_backup_to_choose_export_sections),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    BackupSelectionFeedback(viewModel)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Export and restore are mutually exclusive (one mutex in the view
                        // model): neither button starts while either operation runs, and the
                        // busy row below names the one in flight.
                        Button(
                            onClick = {
                                pendingExportSelection = exportSelection
                                showExportSelectionDialog = true
                            },
                            enabled = !viewModel.backupExportRunning && !viewModel.backupRestoreRunning,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.CloudUpload, contentDescription = stringResource(R.string.backup))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.backup), fontSize = 12.sp)
                        }

                        Button(
                            onClick = {
                                importBackupLauncher.launchOrTell(arrayOf("application/json", "*/*"), context)
                            },
                            enabled = !importReading && !importInspecting && !viewModel.backupExportRunning && !viewModel.backupRestoreRunning,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                        ) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = stringResource(R.string.restore_backup_2))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.restore), fontSize = 12.sp)
                        }
                    }

                    // Export and restore both run for seconds on a large backup, and their trigger
                    // is a file picker that has already closed by then — so surface the in-flight
                    // state here, where the result message also lands.
                    if (viewModel.backupExportRunning || viewModel.backupRestoreRunning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(if (viewModel.backupExportRunning) R.string.exporting else R.string.restoring),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (viewModel.backupFeedback.isNotEmpty()) {
                        Text(
                            viewModel.backupFeedback,
                            color = when (viewModel.backupFeedbackSuccess) {
                                true -> OmniTheme.status.ok
                                false -> OmniTheme.status.error
                                null -> OmniTheme.status.warn
                            },
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }

                    if (showExportSelectionDialog) {
                        AlertDialog(
                            onDismissRequest = { cancelExport() },
                            title = { Text(stringResource(R.string.backup_sections)) },
                            text = {
                                Column(
                                    modifier = Modifier.heightIn(max = 420.dp).verticalScrollWithIndicators(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    BackupSelectionFeedback(viewModel)
                                    BackupSelectionList(
                                        title = stringResource(R.string.choose_what_to_include),
                                        selection = pendingExportSelection,
                                        contents = null,
                                        onChange = {
                                            pendingExportSelection = it
                                            setExportSelection(it)
                                        },
                                    )
                                    Text(
                                        if (pendingExportSelection.hasSensitiveData()) stringResource(R.string.sensitive_sections_selected_backup_will_be) else stringResource(R.string.no_sensitive_sections_selected_backup_will),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    enabled = !pendingExportSelection.selectsNothing(),
                                    modifier = Modifier.testTag("backup.export.continue"),
                                    onClick = {
                                        showExportSelectionDialog = false
                                        if (pendingExportSelection.hasSensitiveData()) {
                                            showExportPasswordDialog = true
                                        } else {
                                            pendingExportPassword = ""
                                            startExportPicker()
                                        }
                                    }
                                ) {
                                    if (viewModel.backupSelectionSaving) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text(stringResource(R.string.continue_label))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { cancelExport() }) { Text(stringResource(R.string.cancel)) }
                            },
                        )
                    }

                    if (showExportPasswordDialog) {
                        AlertDialog(
                            onDismissRequest = { cancelExport() },
                            title = { Text(stringResource(R.string.encrypt_backup)) },
                            text = {
                                Column {
                                    Text(stringResource(R.string.sensitive_backup_sections_require_encryption_cho), fontSize = 12.sp)
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OmniPasswordField(
                                        value = exportPassword,
                                        onValueChange = { exportPassword = it },
                                        label = stringResource(R.string.passphrase_min_chars, BACKUP_PASSPHRASE_MIN_LENGTH),
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    enabled = exportPassword.length >= BACKUP_PASSPHRASE_MIN_LENGTH,
                                    onClick = {
                                        pendingExportPassword = exportPassword
                                        exportPassword = ""
                                        showExportPasswordDialog = false
                                        startExportPicker()
                                    }
                                ) { Text(stringResource(R.string.choose_location)) }
                            },
                            dismissButton = {
                                TextButton(onClick = { cancelExport() }) { Text(stringResource(R.string.cancel)) }
                            }
                        )
                    }

                    if (showExportAuthDialog) {
                        SensitiveActionDialog(
                            viewModel = viewModel,
                            key = "backup.export",
                            title = R.string.backup_export_auth_title,
                            question = stringResource(R.string.backup_export_auth_question),
                            biometricSubtitle = R.string.confirm_it_s_you,
                            noScreenLockText = R.string.backup_export_no_screen_lock,
                            onCancel = { cancelExport() },
                            onAuthenticated = {
                                showExportAuthDialog = false
                                openExportPicker(authenticated = true)
                            },
                            confirmTag = "backup.export.confirm",
                        )
                    }
                }
            }

            if (importReading || importInspecting) {
                BackupReadProgressDialog(
                    decrypting = importInspecting && pendingRestorePassword.isNotEmpty(),
                )
            }
            if (showImportPasswordDialog) {
                AlertDialog(
                    onDismissRequest = { cancelRestore() },
                    title = { Text(stringResource(R.string.encrypted_backup)) },
                    text = {
                        Column {
                            Text(stringResource(R.string.enter_the_password_to_decrypt_the))
                            Spacer(modifier = Modifier.height(8.dp))
                            OmniPasswordField(
                                value = importPassword,
                                onValueChange = { importPassword = it },
                                label = stringResource(R.string.password),
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = importPassword.isNotEmpty(),
                            onClick = {
                                val pwd = importPassword
                                val content = pendingImportContent
                                showImportPasswordDialog = false
                                importPassword = ""
                                pendingRestorePassword = pwd
                                importInspecting = true
                                viewModel.inspectBackupContents(content, pwd) { ok, contents, msg ->
                                    if (ok && contents != null) {
                                        restoreContents = contents
                                        restoreSelection = backupSelectionFromContents(contents)
                                        viewModel.inspectBackupHosts(content, pwd) { hostsOk, hosts, hostsMsg ->
                                            importInspecting = false
                                            if (hostsOk) {
                                                restoreHosts = hosts
                                                selectedRestoreHostIds = preselectedRestoreHosts(hosts, viewModel)
                                                showRestoreSelectionDialog = true
                                            } else {
                                                pendingImportContent = ""
                                                pendingRestorePassword = ""
                                                viewModel.reportBackupFeedback(hostsMsg, false)
                                            }
                                        }
                                    } else {
                                        importInspecting = false
                                        pendingImportContent = ""
                                        pendingRestorePassword = ""
                                        viewModel.reportBackupFeedback(msg, false)
                                    }
                                }
                            }
                        ) {
                            Text(stringResource(R.string.restore))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { cancelRestore() }) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                )
            }
            if (showRestoreSelectionDialog) {
                val contents = restoreContents
                AlertDialog(
                    onDismissRequest = {
                        cancelRestore()
                    },
                    title = { Text(stringResource(R.string.restore_backup)) },
                    text = {
                        Column(
                            modifier = Modifier.heightIn(max = 420.dp).verticalScrollWithIndicators(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.choose_what_to_restore_from_this), fontSize = 12.sp)
                            if (contents != null) {
                                BackupSelectionList(
                                    title = stringResource(R.string.available_sections),
                                    selection = restoreSelection,
                                    contents = contents,
                                    onChange = { restoreSelection = it },
                                )
                                if (restoreHosts.isNotEmpty() && restoreSelection.servers) {
                                    HorizontalDivider()
                                    BackupHostSelectionList(
                                        hosts = restoreHosts,
                                        selectedIds = selectedRestoreHostIds,
                                        onChange = { selectedRestoreHostIds = it },
                                        maxSelected = if (viewModel.hasHostLimit) viewModel.hostLimit else Int.MAX_VALUE,
                                    )
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = !restoreSelection.selectsNothing(),
                            modifier = Modifier.testTag("backup.restore.start"),
                            onClick = {
                                val content = pendingImportContent
                                val pwd = pendingRestorePassword
                                val selection = restoreSelection
                                val selectedHostIds = if (selection.servers) selectedRestoreHostIds else emptySet()
                                showRestoreSelectionDialog = false
                                pendingImportContent = ""
                                pendingRestorePassword = ""
                                restoreContents = null
                                restoreHosts = emptyList()
                                selectedRestoreHostIds = emptySet()
                                confirm.ask(
                                    confirm.str(R.string.restore_selected_data),
                                    confirm.str(R.string.restoring_selected_sections_will_add_matching),
                                    confirmLabel = confirm.str(R.string.restore),
                                    onCancel = { cancelRestore() },
                                ) {
                                    // U3-1: a PIN or the phone's screen lock (for an unreadable
                                    // PIN) is asked before the restore can replace this phone's
                                    // lock PIN; the ViewModel refuses an unauthenticated replacement too.
                                    when {
                                        viewModel.pinStorageUnreadable ->
                                            pendingLockAuthenticatedRestore =
                                                PendingAuthenticatedRestore(content, pwd, selection, selectedHostIds)
                                        viewModel.hasUsablePin ->
                                            pendingLockAuthenticatedRestore =
                                                PendingAuthenticatedRestore(content, pwd, selection, selectedHostIds)
                                        else -> viewModel.restoreEncryptedBackup(content, pwd, selection, selectedHostIds) { ok, msg ->
                                            viewModel.reportBackupFeedback(msg, ok)
                                        }
                                    }
                                }
                            }
                        ) { Text(stringResource(R.string.restore)) }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                cancelRestore()
                            }
                        ) { Text(stringResource(R.string.cancel)) }
                    }
                )
            }
            // U3-1: the check before the restore applies. An unreadable PIN needs the
            // phone's screen lock: no PIN entry can match it.
            pendingLockAuthenticatedRestore?.let { pending ->
                val onCancelRestore = {
                    pendingLockAuthenticatedRestore = null
                    cancelRestore()
                }
                val onAuthenticatedRestore = {
                    pendingLockAuthenticatedRestore = null
                    viewModel.restoreEncryptedBackup(
                        pending.content, pending.password, pending.selection, pending.selectedHostIds,
                        sensitiveActionAuthenticated = true,
                    ) { ok, msg ->
                        viewModel.reportBackupFeedback(msg, ok)
                    }
                }
                if (viewModel.pinStorageUnreadable) {
                    SensitiveActionDialog(
                        viewModel = viewModel,
                        key = "backup.restoreDevice",
                        title = R.string.authenticate_to_save,
                        question = stringResource(R.string.pin_storage_unreadable),
                        biometricSubtitle = R.string.confirm_it_s_you,
                        noScreenLockText = R.string.pin_reset_no_screen_lock,
                        onCancel = onCancelRestore,
                        onAuthenticated = onAuthenticatedRestore,
                    )
                } else {
                    SettingsSaveAuthDialog(
                        viewModel = viewModel,
                        onCancel = onCancelRestore,
                        onAuthenticated = onAuthenticatedRestore,
                    )
                }
            }
        }
    }
}

/** A restore confirmed on screen but not yet started, waiting on its App Lock check (U3-1). */
private class PendingAuthenticatedRestore(
    val content: String,
    val password: String,
    val selection: BackupSelection,
    val selectedHostIds: Set<Int>,
)

@Composable
internal fun BackupReadProgressDialog(decrypting: Boolean) {
    AlertDialog(
        modifier = Modifier.testTag("backup.readProgress"),
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(if (decrypting) stringResource(R.string.decrypting_backup) else stringResource(R.string.reading_backup)) },
        text = {
            OverflowDialogBody(modifier = Modifier.fillMaxWidth()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.this_may_take_a_little_while))
                }
            }
        },
        confirmButton = {},
    )
}

internal fun backupSelectionFromContents(contents: BackupContents): BackupSelection {
    val hasServers = contents.servers > 0
    val hasServerRows = backupHasServerRows(contents)
    val hasAlertRules = contents.alertRules > 0
    return BackupSelection(
        servers = hasServerRows,
        sshKeys = contents.sshKeys > 0,
        credentialProfiles = contents.credentialProfiles > 0,
        scripts = contents.scripts > 0,
        alertRules = contents.alertRules > 0,
        activeAlerts = contents.activeAlerts > 0 && hasServerRows && hasAlertRules,
        alertHistory = contents.alertHistory > 0,
        wolTargets = contents.wolTargets > 0,
        networkShares = contents.networkShares > 0,
        portForwards = contents.portForwards > 0 && hasServers,
        settings = contents.settings > 0,
        fleetHistory = contents.fleetRuns > 0,
        monitoringHistory = contents.monitoringPoints > 0 && hasServers,
        assistantLog = contents.assistantCalls > 0,
        automation = backupAutomationCount(contents) > 0 && hasServers,
    ).withReferentialClosure()
}

/**
 * Whether the Servers section has something to restore: hosts, or the entries saved with them that
 * need no host (DA-BACKUP-4). tmux sessions, stacks, playbooks, Terraform configurations and target
 * sets are left out, since they come back only on a host of the same backup.
 */
private fun backupHasServerRows(contents: BackupContents): Boolean =
    contents.servers + contents.vpnTunnels + contents.telnetHosts + contents.kubeClusters +
        contents.snmpDevices + contents.proxmoxServers > 0

/** What the Automation & AI assistants row counts, and what ticks it: tokens, the assistant's settings and Fleet's schedules. */
private fun backupAutomationCount(contents: BackupContents): Int =
    contents.automationGrants + contents.assistantSettings + contents.fleetSchedules

private fun preselectedRestoreHosts(hosts: List<BackupHostOption>, viewModel: AppViewModel): Set<Int> =
    preselectedRestoreHosts(
        hosts,
        if (viewModel.hasHostLimit) viewModel.hostLimit else Int.MAX_VALUE,
        viewModel.servers.value.map { it.host to it.port },
    )

/**
 * The hosts a restore starts with ticked: every one of [hosts] without a limit, otherwise no more
 * than [limit] allows. A host saved here already ([saved], address and port) needs no free place, so
 * it comes first; a new one is ticked only while a place is free, as the restore itself counts.
 */
internal fun preselectedRestoreHosts(hosts: List<BackupHostOption>, limit: Int, saved: List<Pair<String, Int>>): Set<Int> {
    if (limit == Int.MAX_VALUE) return hosts.mapTo(mutableSetOf()) { it.oldId }
    val (known, new) = hosts.partition { (it.host to it.port) in saved }
    return (known + new.take((limit - saved.size).coerceAtLeast(0))).take(limit.coerceAtLeast(1)).mapTo(mutableSetOf()) { it.oldId }
}

/** What travels with the servers in [contents], such as "2 VPN tunnels, 1 Telnet connection"; null with none. */
internal fun backupServerExtras(contents: BackupContents): String? = listOf(
    contents.vpnTunnels to "VPN tunnel",
    contents.telnetHosts to "Telnet connection",
    contents.kubeClusters to "Kubernetes cluster",
    contents.snmpDevices to "SNMP device",
    contents.proxmoxServers to "Proxmox server",
    contents.tmuxSessions to "tmux session",
    contents.composeStacks to "Compose stack",
    contents.ansiblePlaybooks to "Ansible playbook",
    contents.terraformConfigs to "Terraform configuration",
    contents.fleetTargetSets to "Fleet target set",
).filter { it.first > 0 }
    .joinToString(", ") { (count, what) -> "$count $what" + if (count == 1) "" else "s" }
    .ifEmpty { null }

@Composable
internal fun BackupSelectionList(
    title: String,
    selection: BackupSelection,
    contents: BackupContents?,
    onChange: (BackupSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        // A trailing "*" marks a section as sensitive: selecting it forces the backup to be encrypted
        // (see hasSensitiveData). Every section except Active alerts can carry secrets — hostnames,
        // keys, credentials, paths, command fragments — so they're all starred. The legend below
        // explains the marker once instead of repeating "(sensitive)" on every row.
        BackupSelectionRow("Servers *", contents?.servers, selection.servers, { onChange(selection.withServersSelected(it)) }, contents == null || backupHasServerRows(contents))
        val serverExtras = contents?.let(::backupServerExtras)
        Text(
            if (serverExtras != null) stringResource(R.string.backup_servers_bring, serverExtras)
            else stringResource(R.string.backup_servers_include),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 48.dp),
        )
        BackupSelectionRow("SSH keys *", contents?.sshKeys, selection.sshKeys, { onChange(selection.copy(sshKeys = it)) }, contents == null || contents.sshKeys > 0)
        BackupSelectionRow("Credential profiles *", contents?.credentialProfiles, selection.credentialProfiles, { onChange(selection.copy(credentialProfiles = it)) }, contents == null || contents.credentialProfiles > 0)
        BackupSelectionRow("Scripts *", contents?.scripts, selection.scripts, { onChange(selection.withScriptsSelected(it)) }, contents == null || contents.scripts > 0)
        BackupSelectionRow("Alert rules *", contents?.alertRules, selection.alertRules, { onChange(selection.withAlertRulesSelected(it)) }, contents == null || contents.alertRules > 0)
        BackupSelectionRow("Active alerts", contents?.activeAlerts, selection.activeAlerts, { onChange(selection.withActiveAlertsSelected(it)) }, contents == null || (contents.activeAlerts > 0 && contents.alertRules > 0 && backupHasServerRows(contents)))
        BackupSelectionRow("Alert history *", contents?.alertHistory, selection.alertHistory, { onChange(selection.withAlertHistorySelected(it)) }, contents == null || contents.alertHistory > 0)
        BackupSelectionRow("Wake on LAN *", contents?.wolTargets, selection.wolTargets, { onChange(selection.copy(wolTargets = it)) }, contents == null || contents.wolTargets > 0)
        BackupSelectionRow("Network shares *", contents?.networkShares, selection.networkShares, { onChange(selection.copy(networkShares = it)) }, contents == null || contents.networkShares > 0)
        BackupSelectionRow("SSH tunnels *", contents?.portForwards, selection.portForwards, { onChange(selection.withPortForwardsSelected(it)) }, contents == null || (contents.portForwards > 0 && contents.servers > 0))
        BackupSelectionRow("Settings & customizations *", contents?.settings, selection.settings, { onChange(selection.copy(settings = it)) }, contents == null || contents.settings > 0)
        Text(
            stringResource(R.string.backup_settings_include),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 48.dp),
        )
        BackupSelectionRow("Fleet history *", contents?.fleetRuns, selection.fleetHistory, { onChange(selection.copy(fleetHistory = it)) }, contents == null || contents.fleetRuns > 0)
        BackupSelectionRow("Monitoring history *", contents?.monitoringPoints, selection.monitoringHistory, { onChange(selection.withMonitoringHistorySelected(it)) }, contents == null || (contents.monitoringPoints > 0 && contents.servers > 0))
        BackupSelectionRow("AI assistant log *", contents?.assistantCalls, selection.assistantLog, { onChange(selection.copy(assistantLog = it)) }, contents == null || contents.assistantCalls > 0)
        val automationCount = contents?.let(::backupAutomationCount)
        BackupSelectionRow("Automation & AI assistants *", automationCount, selection.automation, { onChange(selection.withAutomationSelected(it)) }, contents == null || ((automationCount ?: 0) > 0 && contents.servers > 0))
        BackupSelectionRow("Crash logs *", contents?.crashLogs, selection.crashLogs, { onChange(selection.copy(crashLogs = it)) }, contents == null || contents.crashLogs > 0)
        if (selection.selectsNothing()) {
            Text(
                stringResource(if (contents == BackupContents()) R.string.backup_is_empty else R.string.backup_nothing_selected),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("backup.nothingSelected"),
            )
        }
        Text(stringResource(R.string.sensitive_selecting_forces_an_encrypted_backup),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(stringResource(R.string.alert_rules_and_history_include_servers),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BackupSelectionRow(
    label: String,
    count: Int?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    CheckboxRow(
        checked && enabled, onCheckedChange, if (count == null) label else "$label ($count)",
        modifier = modifier.fillMaxWidth(), enabled = enabled, fontSize = 12.sp,
    )
}

@Composable
internal fun BackupHostSelectionList(
    hosts: List<BackupHostOption>,
    selectedIds: Set<Int>,
    onChange: (Set<Int>) -> Unit,
    maxSelected: Int,
) {
    val effectiveMax = maxSelected.coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.hosts_to_restore), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        if (maxSelected != Int.MAX_VALUE) {
            Text(
                stringResource(R.string.free_play_store_restore_is_limited, effectiveMax, if (effectiveMax == 1) "" else "s"),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val leftOut = hosts.filter { it.oldId !in selectedIds }
        if (maxSelected != Int.MAX_VALUE && leftOut.isNotEmpty()) {
            Text(
                stringResource(R.string.restore_hosts_left_out, leftOut.joinToString(", ") { it.name }),
                fontSize = 11.sp,
                color = OmniTheme.status.warn,
                modifier = Modifier.testTag("backup.restore.leftOut"),
            )
        }
        hosts.forEach { host ->
            val checked = host.oldId in selectedIds
            val canAdd = checked || selectedIds.size < effectiveMax
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = checked,
                    enabled = canAdd,
                    onCheckedChange = { next ->
                        onChange(
                            if (next) {
                                if (selectedIds.size < effectiveMax) selectedIds + host.oldId else selectedIds
                            } else {
                                selectedIds - host.oldId
                            }
                        )
                    },
                )
                Column(Modifier.weight(1f)) {
                    Text(host.name, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // The name is already on the line above, so mask the address outright rather
                    // than substituting the name into it and printing the same string twice.
                    Text("${HostDisplay.sensitive(host.host)}:${host.port}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** A settings switch with its name and one line of explanation; [switchModifier] is the switch's own. */
@Composable
private fun SettingsSwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    switchModifier: Modifier = Modifier,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(detail, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = switchModifier)
    }
}

@Composable
fun SettingsToolView(viewModel: AppViewModel) {
    var pinSetupInput by remember { mutableStateOf("") }
    var pinSetupConfirmInput by remember { mutableStateOf("") }
    var pinSetupCurrentInput by remember { mutableStateOf("") }
    var pinSetupCurrentError by remember { mutableStateOf<String?>(null) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showSaveAuth by remember { mutableStateOf(false) }
    var showSaveAuthDevice by remember { mutableStateOf(false) }
    var showPinResetGate by remember { mutableStateOf(false) }
    var showPinResetForm by remember { mutableStateOf(false) }
    var pinResetError by remember { mutableStateOf<String?>(null) }
    val settingsScope = rememberSafeCoroutineScope("ToolsScreen")
    val settingsContext = LocalContext.current
    val pinResetDeviceAvailable = remember { DeviceCredentialGate.isAvailable(settingsContext) }
    // The screen-lock check that opens the PIN reset form (the lock screen's flow): only a
    // passed device credential replaces an unreadable stored PIN.
    val askDevicePinReset: () -> Unit = {
        pinResetError = null
        settingsContext.getActivity()?.let { activity ->
            DeviceCredentialGate.authenticate(
                activity,
                activity.getString(R.string.reset_pin_with_screen_lock),
                activity.getString(R.string.authenticate_to_reset_pin),
                onAuthenticated = { showPinResetGate = false; showPinResetForm = true },
                onUnavailable = { pinResetError = activity.getString(R.string.device_credential_unavailable) },
                onError = { message ->
                    pinResetError = message?.takeIf { it.isNotBlank() }
                        ?: activity.getString(R.string.authentication_failed)
                },
            )
        }
    }
    val confirm = rememberConfirm()
    ConfirmHost(confirm)

    // Staged drafts for all settings; applied to the ViewModel only on Save.
    var draftDark by rememberSaveable { mutableStateOf(viewModel.isDarkModeEnabled) }
    var draftAmoled by rememberSaveable { mutableStateOf(viewModel.isAmoledEnabled) }
    var draftHighlightLimit by rememberSaveable { mutableStateOf(viewModel.editorHighlightLimit) }
    var draftAccessibility by rememberSaveable { mutableStateOf(viewModel.isAccessibilityEnabled) }
    var draftTextScale by rememberSaveable { mutableStateOf(viewModel.textScale) }
    var draftMeasurementSystem by rememberSaveable {
        mutableStateOf(viewModel.measurementSystem.settingValue)
    }
    var draftIntervalSec by rememberSaveable { mutableStateOf((viewModel.telemetryIntervalMs / 1000).toInt()) }
    var draftKeepOn by rememberSaveable { mutableStateOf(viewModel.defaultKeepScreenOn) }
    var draftBgKeepAlive by rememberSaveable { mutableStateOf(viewModel.isBackgroundKeepAlive) }
    var draftKeepAwake by rememberSaveable { mutableStateOf(viewModel.isKeepAwakeEnabled) }
    var draftBatterySaver by rememberSaveable { mutableStateOf(viewModel.batterySaverEnabled) }
    var draftBatterySaverPct by rememberSaveable { mutableStateOf(viewModel.batterySaverThresholdPct) }
    var draftRetention by rememberSaveable { mutableStateOf(viewModel.metricsRetentionDays) }
    var draftAlertHistoryLimit by rememberSaveable { mutableStateOf(viewModel.alertHistoryLimit) }
    var draftTerminalFontSize by rememberSaveable { mutableStateOf(viewModel.terminalFontSize) }
    var draftTerminalTheme by rememberSaveable { mutableStateOf(viewModel.terminalTheme) }
    var draftTerminalScrollbackLimit by rememberSaveable { mutableStateOf(viewModel.terminalScrollbackLimit) }
    var draftSmartSwipe by rememberSaveable { mutableStateOf(viewModel.smartSwipeInput) }
    var draftLinkDetection by rememberSaveable { mutableStateOf(viewModel.terminalLinkDetection) }
    var draftTouchMouseClicks by rememberSaveable { mutableStateOf(viewModel.terminalTouchSendsMouseClicks) }
    var draftClipboardSync by rememberSaveable { mutableStateOf(viewModel.clipboardSyncFromHost) }
    var draftLinkInApp by rememberSaveable { mutableStateOf(viewModel.linkOpenInApp) }
    var draftTmuxControl by rememberSaveable { mutableStateOf(viewModel.tmuxControlMode) }
    var draftAppLock by rememberSaveable { mutableStateOf(viewModel.isAppLockEnabled) }
    val initialAppLockTimeoutDraft =
        AppLockTimeoutDraft.fromTimeout(viewModel.appLockBackgroundTimeoutMs)
    var draftAppLockTimeout by rememberSaveable { mutableStateOf(initialAppLockTimeoutDraft.timeoutMs) }
    var draftCustomLockValue by rememberSaveable {
        mutableStateOf(initialAppLockTimeoutDraft.customValue)
    }
    var draftCustomLockUnit by rememberSaveable {
        mutableStateOf(initialAppLockTimeoutDraft.customUnit)
    }
    var draftCustomLockSelected by rememberSaveable {
        mutableStateOf(initialAppLockTimeoutDraft.customSelected)
    }
    var draftBiometrics by rememberSaveable { mutableStateOf(viewModel.useBiometrics) }
    var draftBlockScreenshots by rememberSaveable { mutableStateOf(viewModel.isFlagSecureEnabled) }
    var draftHideSensitive by rememberSaveable { mutableStateOf(viewModel.hideSensitiveInfo) }
    var draftHideWidgetDetails by rememberSaveable { mutableStateOf(viewModel.hideWidgetDetails) }
    var draftSftpWarnFileCount by rememberSaveable { mutableStateOf(viewModel.sftpLargeBatchFileThreshold.toString()) }
    var draftSftpWarnGb by rememberSaveable { mutableStateOf((viewModel.sftpLargeBatchBytesThreshold / 1_000_000_000L).coerceAtLeast(1L).toString()) }
    val draftSftpWarnFileCountValue = draftSftpWarnFileCount.toIntOrNull()?.coerceIn(1, 10_000)
    val currentSftpWarnGb = (viewModel.sftpLargeBatchBytesThreshold / 1_000_000_000L).coerceAtLeast(1L)
    val draftSftpWarnGbValue = draftSftpWarnGb.toLongOrNull()?.coerceAtLeast(1L)
    val appLockTimeoutDraft = AppLockTimeoutDraft(
        timeoutMs = draftAppLockTimeout,
        customValue = draftCustomLockValue,
        customUnit = draftCustomLockUnit,
        customSelected = draftCustomLockSelected,
    )
    val customAppLockTimeout = appLockTimeoutDraft.customTimeoutMs
    val appLockTimeoutValid = !draftAppLock || appLockTimeoutDraft.isValid

    val dirty = draftDark != viewModel.isDarkModeEnabled ||
        draftAmoled != viewModel.isAmoledEnabled ||
        draftHighlightLimit != viewModel.editorHighlightLimit ||
        draftAccessibility != viewModel.isAccessibilityEnabled ||
        draftTextScale != viewModel.textScale ||
        draftMeasurementSystem != viewModel.measurementSystem.settingValue ||
        draftIntervalSec != (viewModel.telemetryIntervalMs / 1000).toInt() ||
        draftKeepOn != viewModel.defaultKeepScreenOn ||
        draftBgKeepAlive != viewModel.isBackgroundKeepAlive ||
        draftKeepAwake != viewModel.isKeepAwakeEnabled ||
        draftBatterySaver != viewModel.batterySaverEnabled ||
        draftBatterySaverPct != viewModel.batterySaverThresholdPct ||
        draftRetention != viewModel.metricsRetentionDays ||
        draftAlertHistoryLimit != viewModel.alertHistoryLimit ||
        draftTerminalFontSize != viewModel.terminalFontSize ||
        draftTerminalTheme != viewModel.terminalTheme ||
        draftTerminalScrollbackLimit != viewModel.terminalScrollbackLimit ||
        draftSmartSwipe != viewModel.smartSwipeInput ||
        draftLinkDetection != viewModel.terminalLinkDetection ||
        draftTouchMouseClicks != viewModel.terminalTouchSendsMouseClicks ||
        draftClipboardSync != viewModel.clipboardSyncFromHost ||
        draftLinkInApp != viewModel.linkOpenInApp ||
        draftTmuxControl != viewModel.tmuxControlMode ||
        draftAppLock != viewModel.isAppLockEnabled ||
        draftAppLockTimeout != viewModel.appLockBackgroundTimeoutMs ||
        !appLockTimeoutValid ||
        draftBiometrics != viewModel.useBiometrics ||
        draftBlockScreenshots != viewModel.isFlagSecureEnabled ||
        draftHideSensitive != viewModel.hideSensitiveInfo ||
        draftHideWidgetDetails != viewModel.hideWidgetDetails ||
        draftSftpWarnFileCountValue == null ||
        draftSftpWarnFileCountValue != viewModel.sftpLargeBatchFileThreshold ||
        draftSftpWarnGbValue == null ||
        draftSftpWarnGbValue != currentSftpWarnGb

    // Mirror dirty state to the ViewModel so navigation can guard against unsaved changes.
    SafeLaunchedEffect(dirty) { viewModel.settingsDirty = dirty }

    fun resetDrafts() {
        draftDark = viewModel.isDarkModeEnabled
        draftAmoled = viewModel.isAmoledEnabled
        draftHighlightLimit = viewModel.editorHighlightLimit
        draftAccessibility = viewModel.isAccessibilityEnabled
        draftTextScale = viewModel.textScale
        draftMeasurementSystem = viewModel.measurementSystem.settingValue
        draftIntervalSec = (viewModel.telemetryIntervalMs / 1000).toInt()
        draftKeepOn = viewModel.defaultKeepScreenOn
        draftBgKeepAlive = viewModel.isBackgroundKeepAlive
        draftKeepAwake = viewModel.isKeepAwakeEnabled
        draftBatterySaver = viewModel.batterySaverEnabled
        draftBatterySaverPct = viewModel.batterySaverThresholdPct
        draftRetention = viewModel.metricsRetentionDays
        draftAlertHistoryLimit = viewModel.alertHistoryLimit
        draftTerminalFontSize = viewModel.terminalFontSize
        draftTerminalTheme = viewModel.terminalTheme
        draftTerminalScrollbackLimit = viewModel.terminalScrollbackLimit
        draftSmartSwipe = viewModel.smartSwipeInput
        draftLinkDetection = viewModel.terminalLinkDetection
        draftTouchMouseClicks = viewModel.terminalTouchSendsMouseClicks
        draftClipboardSync = viewModel.clipboardSyncFromHost
        draftLinkInApp = viewModel.linkOpenInApp
        draftTmuxControl = viewModel.tmuxControlMode
        draftAppLock = viewModel.isAppLockEnabled
        AppLockTimeoutDraft.fromTimeout(viewModel.appLockBackgroundTimeoutMs).let { timeoutDraft ->
            draftAppLockTimeout = timeoutDraft.timeoutMs
            draftCustomLockValue = timeoutDraft.customValue
            draftCustomLockUnit = timeoutDraft.customUnit
            draftCustomLockSelected = timeoutDraft.customSelected
        }
        draftBiometrics = viewModel.useBiometrics
        draftBlockScreenshots = viewModel.isFlagSecureEnabled
        draftHideSensitive = viewModel.hideSensitiveInfo
        draftHideWidgetDetails = viewModel.hideWidgetDetails
        draftSftpWarnFileCount = viewModel.sftpLargeBatchFileThreshold.toString()
        draftSftpWarnGb = (viewModel.sftpLargeBatchBytesThreshold / 1_000_000_000L).coerceAtLeast(1L).toString()
    }

    fun applyDrafts() {
        if (draftDark != viewModel.isDarkModeEnabled) viewModel.saveDarkModeToggle(draftDark)
        if (draftAmoled != viewModel.isAmoledEnabled) viewModel.saveAmoledToggle(draftAmoled)
        if (draftHighlightLimit != viewModel.editorHighlightLimit) viewModel.saveEditorHighlightLimit(draftHighlightLimit)
        if (draftAccessibility != viewModel.isAccessibilityEnabled) viewModel.saveAccessibilityToggle(draftAccessibility)
        if (draftTextScale != viewModel.textScale) viewModel.saveTextScale(draftTextScale)
        if (draftMeasurementSystem != viewModel.measurementSystem.settingValue) {
            viewModel.saveMeasurementSystem(
                MeasurementSystem.fromSetting(draftMeasurementSystem)
            )
        }
        if (draftIntervalSec != (viewModel.telemetryIntervalMs / 1000).toInt()) viewModel.saveTelemetryInterval(draftIntervalSec)
        if (draftKeepOn != viewModel.defaultKeepScreenOn) viewModel.saveKeepScreenOnToggle(draftKeepOn)
        if (draftBgKeepAlive != viewModel.isBackgroundKeepAlive) viewModel.saveBackgroundKeepAliveToggle(draftBgKeepAlive)
        if (draftKeepAwake != viewModel.isKeepAwakeEnabled) viewModel.saveKeepAwakeToggle(draftKeepAwake)
        if (draftBatterySaver != viewModel.batterySaverEnabled) viewModel.saveBatterySaverEnabled(draftBatterySaver)
        if (draftBatterySaverPct != viewModel.batterySaverThresholdPct) viewModel.saveBatterySaverThreshold(draftBatterySaverPct)
        if (draftRetention != viewModel.metricsRetentionDays) viewModel.saveRetentionSetting(draftRetention)
        if (draftAlertHistoryLimit != viewModel.alertHistoryLimit) viewModel.saveAlertHistoryLimit(draftAlertHistoryLimit)
        if (draftTerminalFontSize != viewModel.terminalFontSize) viewModel.saveTerminalFontSize(draftTerminalFontSize)
        if (draftTerminalTheme != viewModel.terminalTheme) viewModel.saveTerminalTheme(draftTerminalTheme)
        if (draftTerminalScrollbackLimit != viewModel.terminalScrollbackLimit) viewModel.saveTerminalScrollbackLimit(draftTerminalScrollbackLimit)
        if (draftSmartSwipe != viewModel.smartSwipeInput) viewModel.saveSmartSwipeInput(draftSmartSwipe)
        if (draftLinkDetection != viewModel.terminalLinkDetection) viewModel.saveTerminalLinkDetection(draftLinkDetection)
        if (draftTouchMouseClicks != viewModel.terminalTouchSendsMouseClicks) viewModel.saveTerminalTouchSendsMouseClicks(draftTouchMouseClicks)
        if (draftClipboardSync != viewModel.clipboardSyncFromHost) viewModel.saveClipboardSyncFromHost(draftClipboardSync)
        if (draftLinkInApp != viewModel.linkOpenInApp) viewModel.saveLinkOpenInApp(draftLinkInApp)
        if (draftTmuxControl != viewModel.tmuxControlMode) viewModel.saveTmuxControlMode(draftTmuxControl)
        val nextSftpWarnCount = draftSftpWarnFileCountValue ?: viewModel.sftpLargeBatchFileThreshold
        val nextSftpWarnBytes = (draftSftpWarnGbValue ?: currentSftpWarnGb) * 1_000_000_000L
        if (nextSftpWarnCount != viewModel.sftpLargeBatchFileThreshold || nextSftpWarnBytes != viewModel.sftpLargeBatchBytesThreshold) {
            viewModel.saveSftpLargeBatchThresholds(nextSftpWarnCount, nextSftpWarnBytes)
            draftSftpWarnFileCount = nextSftpWarnCount.toString()
            draftSftpWarnGb = (nextSftpWarnBytes / 1_000_000_000L).toString()
        }
        if (!draftAppLock) draftBiometrics = false
        if (draftAppLock != viewModel.isAppLockEnabled) {
            if (draftAppLock) viewModel.saveAppLockToggle(true)
            else viewModel.removeSecurityPin()
        }
        if (draftAppLock && draftBiometrics != viewModel.useBiometrics) viewModel.saveBiometricsToggle(draftBiometrics)
        if (
            draftAppLock &&
            appLockTimeoutValid &&
            draftAppLockTimeout != viewModel.appLockBackgroundTimeoutMs
        ) {
            viewModel.saveAppLockBackgroundTimeout(draftAppLockTimeout)
        }
        if (draftBlockScreenshots != viewModel.isFlagSecureEnabled) viewModel.saveFlagSecureToggle(draftBlockScreenshots)
        if (draftHideSensitive != viewModel.hideSensitiveInfo) viewModel.saveHideSensitiveInfo(draftHideSensitive)
        if (draftHideWidgetDetails != viewModel.hideWidgetDetails) viewModel.saveHideWidgetDetails(draftHideWidgetDetails)
    }

    ToolScaffold(viewModel, stringResource(R.string.tools_app_settings)) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Security lock card applies immediately (it is the auth setup itself, not a draft).
                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingsCardHeader(
                            stringResource(R.string.settings_security_gate_title),
                            stringResource(R.string.settings_security_gate_subtitle),
                            OmniTheme.status.info,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.require_pin_to_unlock))
                            Switch(
                                checked = draftAppLock,
                                onCheckedChange = { on ->
                                    if (on) {
                                        // An unreadable stored PIN (`savedPin == ""`, not null)
                                        // must go to the screen-lock reset flow: arming the lock
                                        // on it would strand the next cold start fail-closed.
                                        when {
                                            viewModel.pinStorageUnreadable -> showPinResetGate = true
                                            viewModel.savedPin == null -> showPinDialog = true
                                            else -> draftAppLock = true
                                        }
                                    } else {
                                        draftAppLock = false
                                        draftBiometrics = false
                                    }
                                }
                            )
                        }

                        if (draftAppLock) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.unlock_with_biometrics))
                                val activity = LocalContext.current.getActivity()
                                Switch(
                                    checked = draftBiometrics,
                                    onCheckedChange = { on ->
                                        if (on && activity != null) {
                                            BiometricCryptoGate.authenticate(
                                                activity = activity,
                                                title = activity.getString(R.string.verify_biometrics),
                                                subtitle = activity.getString(R.string.authenticate_to_enable_biometric_unlock),
                                                onAuthenticated = { draftBiometrics = true },
                                            )
                                        } else {
                                            draftBiometrics = false
                                        }
                                    }
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    if (viewModel.pinStorageUnreadable) showPinResetGate = true else showPinDialog = true
                                }) { Text(stringResource(R.string.change_pin)) }
                                // Locks at once, whatever the time below. Unsaved changes here would be
                                // lost with the screen, so it waits until they are saved or discarded.
                                TextButton(
                                    onClick = { viewModel.lockApp() },
                                    enabled = viewModel.isAppLockEnabled && !dirty,
                                ) { Text(stringResource(R.string.lock_now)) }
                            }
                            if (viewModel.isAppLockEnabled && dirty) {
                                Text(
                                    stringResource(R.string.lock_now_after_saving),
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            Spacer(Modifier.height(8.dp))
                            ChoiceRow(
                                label = stringResource(R.string.lock_when_returning_after),
                                detail = stringResource(R.string.the_countdown_starts_once_omniterm_is),
                                current = if (draftCustomLockSelected) {
                                    stringResource(R.string.custom)
                                } else {
                                    APP_LOCK_TIMEOUT_PRESETS.firstOrNull { it.second == draftAppLockTimeout }?.first
                                        ?: stringResource(R.string.custom)
                                },
                                testTag = "settings.appLockTimeout",
                                groups = listOf(MenuGroup(null, APP_LOCK_TIMEOUT_PRESETS.map { (label, timeoutMs) ->
                                    MenuAction(label, selected = !draftCustomLockSelected && timeoutMs == draftAppLockTimeout) {
                                        val updated = appLockTimeoutDraft.selectPreset(timeoutMs)
                                        draftAppLockTimeout = updated.timeoutMs
                                        draftCustomLockSelected = updated.customSelected
                                    }
                                } + MenuAction(stringResource(R.string.custom), selected = draftCustomLockSelected) {
                                    val updated = appLockTimeoutDraft.selectCustom()
                                    draftAppLockTimeout = updated.timeoutMs
                                    draftCustomLockValue = updated.customValue
                                    draftCustomLockUnit = updated.customUnit
                                    draftCustomLockSelected = updated.customSelected
                                })),
                            )
                            if (draftCustomLockSelected) {
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = draftCustomLockValue,
                                        onValueChange = { input ->
                                            val updated = appLockTimeoutDraft.editCustomValue(input)
                                            draftCustomLockValue = updated.customValue
                                            draftAppLockTimeout = updated.timeoutMs
                                        },
                                        label = { Text(stringResource(R.string.custom_duration)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        isError = customAppLockTimeout == null,
                                        supportingText = if (customAppLockTimeout == null) {
                                            { Text(stringResource(R.string.choose_a_duration_up_to_24)) }
                                        } else {
                                            null
                                        },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    var unitMenuExpanded by remember { mutableStateOf(false) }
                                    Box {
                                        TextButton(onClick = { unitMenuExpanded = true }) {
                                            Text(draftCustomLockUnit)
                                        }
                                        OverflowDropdownMenu(
                                            expanded = unitMenuExpanded,
                                            onDismissRequest = { unitMenuExpanded = false },
                                        ) {
                                            listOf("Seconds", "Minutes", "Hours").forEach { unit ->
                                                DropdownMenuItem(
                                                    text = { Text(unit) },
                                                    onClick = {
                                                        val updated =
                                                            appLockTimeoutDraft.selectCustomUnit(unit)
                                                        draftCustomLockUnit = updated.customUnit
                                                        draftAppLockTimeout = updated.timeoutMs
                                                        unitMenuExpanded = false
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.block_screenshots))
                                Text(stringResource(R.string.hides_terminals_and_credentials_from_screenshots),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = draftBlockScreenshots,
                                onCheckedChange = { draftBlockScreenshots = it }
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        SettingsSwitchRow(
                            stringResource(R.string.hide_sensitive_info),
                            stringResource(R.string.replaces_ips_hostnames_with_host_names),
                            draftHideSensitive,
                        ) { draftHideSensitive = it }

                        Spacer(modifier = Modifier.height(12.dp))
                        SettingsSwitchRow(
                            stringResource(R.string.hide_widget_details),
                            stringResource(R.string.hide_widget_details_summary),
                            draftHideWidgetDetails,
                            Modifier.testTag("settings.hideWidgetDetails"),
                        ) { draftHideWidgetDetails = it }
                    }
                }

                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingsCardHeader(
                            stringResource(R.string.display_behavior),
                            stringResource(R.string.display_behavior_summary),
                            OmniTheme.status.ok,
                        )

                        ChoiceRow(
                            label = stringResource(R.string.measurement_system),
                            detail = stringResource(R.string.applies_to_temperatures_and_other_physical),
                            current = stringResource(
                                if (draftMeasurementSystem == MeasurementSystem.Metric.settingValue) R.string.metric else R.string.imperial,
                            ),
                            testTag = "settings.measurementSystem",
                            groups = listOf(MenuGroup(null, listOf(
                                MenuAction(stringResource(R.string.metric), selected = draftMeasurementSystem == MeasurementSystem.Metric.settingValue) {
                                    draftMeasurementSystem = MeasurementSystem.Metric.settingValue
                                },
                                MenuAction(stringResource(R.string.imperial), selected = draftMeasurementSystem == MeasurementSystem.Imperial.settingValue) {
                                    draftMeasurementSystem = MeasurementSystem.Imperial.settingValue
                                },
                            ))),
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.keep_device_screen_always_on))
                            Switch(checked = draftKeepOn, onCheckedChange = { draftKeepOn = it })
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.low_battery_saver))
                                Text(
                                    stringResource(R.string.below_the_threshold_unplugged_turn_off),
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = draftBatterySaver, onCheckedChange = { draftBatterySaver = it })
                        }
                        if (draftBatterySaver) {
                            Spacer(modifier = Modifier.height(6.dp))
                            ChoiceRow(
                                label = stringResource(R.string.low_battery_saver_threshold),
                                current = "$draftBatterySaverPct%",
                                testTag = "settings.batterySaverPct",
                                groups = listOf(MenuGroup(null, listOf(10, 15, 20, 30).map { pct ->
                                    MenuAction("$pct%", selected = pct == draftBatterySaverPct) { draftBatterySaverPct = pct }
                                })),
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Auto-refresh cadence for metrics (Servers/Fleet/Monitor) and the countdown rings.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(stringResource(R.string.auto_refresh_interval))
                                Text(stringResource(R.string.how_often_host_metrics_refresh), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            var intervalExpanded by remember { mutableStateOf(false) }
                            Box {
                                TextButton(onClick = { intervalExpanded = true }) { Text("${draftIntervalSec}s") }
                                OverflowDropdownMenu(expanded = intervalExpanded, onDismissRequest = { intervalExpanded = false }) {
                                    listOf(5, 10, 15, 30, 60, 120).forEach { secs ->
                                        DropdownMenuItem(
                                            text = { Text("${secs}s") },
                                            onClick = { draftIntervalSec = secs; intervalExpanded = false },
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Applies at once, like the Hosts sort: it is a view choice, not a setting to save.
                        ChoiceRow(
                            label = stringResource(R.string.host_density_title),
                            detail = stringResource(R.string.host_density_detail),
                            current = stringResource(viewModel.hostDensity.label),
                            testTag = "settings.hostDensity",
                            groups = listOf(MenuGroup(null, HostListDensity.entries.map { density ->
                                MenuAction(
                                    label = stringResource(density.label),
                                    testTag = "settings.hostDensity.${density.settingValue}",
                                        selected = density == viewModel.hostDensity,
                                ) { viewModel.updateHostDensity(density) }
                            })),
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(stringResource(R.string.theme_app_appearance))
                                Text(stringResource(R.string.use_system_or_override), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }

                            var expanded by remember { mutableStateOf(false) }
                            Box {
                                TextButton(onClick = { expanded = true }) {
                                    Text(stringResource(when (draftDark) { true -> R.string.theme_dark_short; false -> R.string.theme_light_short; null -> R.string.theme_system_short }))
                                }
                                OverflowDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.system_default)) }, onClick = { draftDark = null; expanded = false })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.dark_theme)) }, onClick = { draftDark = true; expanded = false })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.light_theme)) }, onClick = { draftDark = false; expanded = false })
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.amoled_black))
                                Text(stringResource(R.string.pure_black_surfaces_in_dark_mode),
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            // Only meaningful when dark mode can be active (System or Dark, not forced Light).
                            Switch(
                                checked = draftAmoled,
                                onCheckedChange = { draftAmoled = it },
                                enabled = draftDark != false,
                            )
                        }
                        if (draftDark == false) {
                            Text(
                                stringResource(R.string.amoled_needs_dark_mode),
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        val highlightOptions = listOf(
                            // 0 = off; the largest option is the enforced cap (users can only lower it).
                            0 to stringResource(R.string.settings_choice_off),
                            50_000 to stringResource(R.string.settings_choice_kb, 50),
                            100_000 to stringResource(R.string.settings_choice_kb, 100),
                            HIGHLIGHT_MAX_CHARS_CAP to stringResource(R.string.settings_choice_max),
                        )
                        ChoiceRow(
                            label = stringResource(R.string.editor_syntax_highlighting),
                            detail = stringResource(R.string.max_file_size_to_colourise_in),
                            // A limit saved by another version or restored from a backup may be none of these.
                            current = highlightOptions.firstOrNull { it.first == draftHighlightLimit }?.second
                                ?: stringResource(R.string.settings_choice_kb, draftHighlightLimit / 1_000),
                            testTag = "settings.highlightLimit",
                            groups = listOf(MenuGroup(null, highlightOptions.map { (value, label) ->
                                MenuAction(label, selected = value == draftHighlightLimit) { draftHighlightLimit = value }
                            })),
                        )

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.high_contrast_mode))
                                Text(stringResource(R.string.stronger_colors_and_borders_for_better),
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = draftAccessibility, onCheckedChange = { draftAccessibility = it })
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        val textScaleOptions = listOf(
                            "small" to stringResource(R.string.text_size_small),
                            "normal" to stringResource(R.string.text_size_default),
                            "large" to stringResource(R.string.text_size_large),
                        )
                        ChoiceRow(
                            label = stringResource(R.string.text_size),
                            detail = stringResource(R.string.scales_text_across_all_screens),
                            current = textScaleOptions.firstOrNull { it.first == draftTextScale }?.second ?: draftTextScale,
                            testTag = "settings.textScale",
                            groups = listOf(MenuGroup(null, textScaleOptions.map { (key, label) ->
                                MenuAction(label, selected = key == draftTextScale) { draftTextScale = key }
                            })),
                        )

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.keep_sessions_alive_in_background))
                                Text(stringResource(R.string.maintain_active_ssh_sftp_sessions_when), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = draftBgKeepAlive, onCheckedChange = { draftBgKeepAlive = it })
                        }
                        if (draftBgKeepAlive) KeepAlivePermissionsRow(viewModel)

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.keep_cpu_awake_for_sessions))
                                Text(stringResource(R.string.keep_cpu_awake_for_sessions_note), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = draftKeepAwake, onCheckedChange = { draftKeepAwake = it })
                        }
                    }
                }

                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingsCardHeader(
                            stringResource(R.string.background_checks),
                            stringResource(R.string.background_checks_card_summary),
                            OmniTheme.status.ok,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.background_checks_run_while_closed))
                                Text(
                                    stringResource(R.string.background_checks_summary),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            // Immediate, like the app-lock switch: the warning is the confirmation,
                            // so an unconfirmed turn-on must leave it off (the ViewModel refuses it).
                            Switch(
                                checked = viewModel.backgroundChecksEnabled,
                                onCheckedChange = { on ->
                                    if (!on) {
                                        viewModel.setBackgroundChecks(false)
                                    } else {
                                        confirm.ask(
                                            confirm.str(R.string.background_checks_warning_title),
                                            confirm.str(R.string.background_checks_warning),
                                            confirmLabel = confirm.str(R.string.background_checks_turn_on),
                                            destructive = false,
                                        ) { viewModel.setBackgroundChecks(true, warningConfirmed = true) }
                                    }
                                },
                            )
                        }
                    }
                }

                MetricsPruningCard(draftRetention, { draftRetention = it })

                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingsCardHeader(
                            stringResource(R.string.terminal_settings),
                            stringResource(R.string.terminal_settings_summary),
                            OmniTheme.status.accent,
                        )
                        Text(stringResource(R.string.font_size_sp, draftTerminalFontSize), fontSize = 12.sp)
                        IntSlider(draftTerminalFontSize, { draftTerminalFontSize = it }, 8..28, steps = 19)
                        ChoiceRow(
                            label = stringResource(R.string.theme),
                            current = TERMINAL_SCHEMES.firstOrNull { it.key == draftTerminalTheme }?.label ?: draftTerminalTheme,
                            testTag = "settings.terminalTheme",
                            groups = listOf(MenuGroup(null, TERMINAL_SCHEMES.map { scheme ->
                                MenuAction(scheme.label, selected = scheme.key == draftTerminalTheme) { draftTerminalTheme = scheme.key }
                            })),
                        )
                        Text(stringResource(R.string.scrollback_k_lines, draftTerminalScrollbackLimit / 1000), fontSize = 12.sp)
                        IntSlider(draftTerminalScrollbackLimit, { draftTerminalScrollbackLimit = it }, 1_000..50_000, steps = 48)
                        Text(stringResource(R.string.applies_to_new_terminal_sessions_existing),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(stringResource(R.string.smart_swipe_input))
                                Text(
                                    stringResource(R.string.lets_gesture_keyboards_correct_each_swiped),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = draftSmartSwipe, onCheckedChange = { draftSmartSwipe = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(stringResource(R.string.tmux_control_mode_experimental))
                                Text(
                                    stringResource(R.string.persistent_sessions_attach_with_tmux_s),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = draftTmuxControl, onCheckedChange = { draftTmuxControl = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(stringResource(R.string.tap_to_open_links))
                                Text(
                                    stringResource(R.string.detect_urls_in_terminal_output_including),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = draftLinkDetection, onCheckedChange = { draftLinkDetection = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(stringResource(R.string.touch_sends_mouse_clicks))
                                Text(
                                    stringResource(R.string.touch_sends_mouse_clicks_detail),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = draftTouchMouseClicks,
                                onCheckedChange = { draftTouchMouseClicks = it },
                                modifier = Modifier.testTag("settings.touchMouseClicks"),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(stringResource(R.string.clipboard_sync_from_host))
                                Text(
                                    stringResource(R.string.clipboard_sync_from_host_detail),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = draftClipboardSync, onCheckedChange = { draftClipboardSync = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(stringResource(R.string.open_links_in_app))
                                Text(
                                    stringResource(R.string.tapped_links_open_in_an_in),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = draftLinkInApp,
                                onCheckedChange = { draftLinkInApp = it },
                                enabled = draftLinkDetection,
                            )
                        }
                    }
                }

                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingsCardHeader(
                            stringResource(R.string.alert_history),
                            stringResource(R.string.alert_history_summary),
                            OmniTheme.status.error,
                        )
                        Text(stringResource(R.string.history_entries_per_host, draftAlertHistoryLimit))
                        IntSlider(draftAlertHistoryLimit, { draftAlertHistoryLimit = it }, 10..100, steps = 8, modifier = Modifier.testTag("alert.history.slider"))
                    }
                }

                OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingsCardHeader(
                            stringResource(R.string.sftp_transfer_warnings),
                            stringResource(R.string.sftp_transfer_warnings_summary),
                            OmniTheme.status.info,
                        )
                        OutlinedTextField(
                            value = draftSftpWarnFileCount,
                            onValueChange = { draftSftpWarnFileCount = it.filter(Char::isDigit).take(5) },
                            label = { Text(stringResource(R.string.warn_at_file_count)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftSftpWarnGb,
                            onValueChange = { draftSftpWarnGb = it.filter(Char::isDigit).take(4) },
                            label = { Text(stringResource(R.string.warn_at_total_download_size_gb)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Sticky Save / Cancel bar — always visible; disabled when there are no changes.
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { resetDrafts() },
                    enabled = dirty,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.cancel)) }
                Button(
                    onClick = {
                        // Turning App Lock off deletes the stored PIN outright. Re-auth already
                        // guards the save, but say plainly what is about to be destroyed.
                        val disablingAppLock = !draftAppLock && viewModel.isAppLockEnabled
                        // An unreadable stored PIN can never verify (and must not count
                        // throttle failures): saving goes through the device credential.
                        val save = {
                            when {
                                viewModel.pinStorageUnreadable -> showSaveAuthDevice = true
                                viewModel.savedPin == null -> applyDrafts()
                                else -> showSaveAuth = true
                            }
                        }
                        // A shorter history window or alert limit deletes stored history, so
                        // the warning comes before anything is saved; cancelling keeps every draft.
                        val saveWithHistoryCheck = {
                            confirm.askHistoryLimitShrink(
                                viewModel.metricsRetentionDays,
                                draftRetention,
                                viewModel.alertHistoryLimit,
                                draftAlertHistoryLimit,
                            ) { save() }
                        }
                        if (disablingAppLock) {
                            confirm.ask(
                                confirm.str(R.string.turn_off_app_lock),
                                confirm.str(R.string.this_deletes_your_saved_pin_and),
                                confirmLabel = confirm.str(R.string.turn_off),
                            ) { saveWithHistoryCheck() }
                        } else {
                            saveWithHistoryCheck()
                        }
                    },
                    enabled = dirty && appLockTimeoutValid,
                    modifier = Modifier.weight(1f),
                ) {
                    FitNavLabel(
                        stringResource(R.string.save_changes_2),
                        color = LocalContentColor.current,
                        fontFamily = OmniFonts.ui,
                        fontWeight = FontWeight.Medium,
                        maxSize = 14.sp,
                    )
                }
            }
        }
    }

    if (showPinDialog) {
        fun closePinDialog() {
            pinSetupInput = ""
            pinSetupConfirmInput = ""
            pinSetupCurrentInput = ""
            pinSetupCurrentError = null
            showPinDialog = false
        }
        // Changing a PIN that already exists asks for the current one first (verified in the
        // ViewModel); setting the first PIN keeps the plain new-PIN form.
        val hasExistingPin = !viewModel.savedPin.isNullOrBlank()
        val pinLengthValid = pinSetupInput.length in 4..8
        val pinMismatch = pinSetupConfirmInput.isNotEmpty() && pinSetupConfirmInput != pinSetupInput
        AlertDialog(
            onDismissRequest = { closePinDialog() },
            title = { Text(stringResource(R.string.configure_security_pin)) },
            text = {
                OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (viewModel.pinStorageUnreadable) {
                        Text(
                            stringResource(R.string.pin_storage_unreadable),
                            color = OmniTheme.status.error,
                            fontSize = 12.sp,
                        )
                    }
                    if (hasExistingPin) {
                        PinEntryField(
                            value = pinSetupCurrentInput,
                            onValueChange = { pinSetupCurrentInput = it; pinSetupCurrentError = null },
                            label = R.string.current_pin,
                            modifier = Modifier.fillMaxWidth(),
                            testTagValue = "settings.pinSetupCurrent",
                            isError = pinSetupCurrentError != null,
                            errorText = pinSetupCurrentError,
                        )
                    }
                    PinEntryField(
                        value = pinSetupInput,
                        onValueChange = { pinSetupInput = it },
                        label = R.string.pin_4_8_digits,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "settings.pinSetup",
                        isError = pinSetupInput.isNotEmpty() && !pinLengthValid,
                        errorText = stringResource(R.string.pin_setup_error),
                    )
                    PinEntryField(
                        value = pinSetupConfirmInput,
                        onValueChange = { pinSetupConfirmInput = it },
                        label = R.string.pin_setup_confirm_label,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "settings.pinSetupConfirm",
                        isError = pinMismatch,
                        errorText = stringResource(R.string.pin_mismatch_error),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = pinLengthValid && pinSetupConfirmInput == pinSetupInput &&
                        (!hasExistingPin || pinSetupCurrentInput.isNotEmpty()) &&
                        !viewModel.pinVerificationBusy,
                    onClick = {
                        if (pinLengthValid && pinSetupConfirmInput == pinSetupInput) {
                            settingsScope.launch {
                                val error = viewModel.savePinConfiguration(
                                    pinSetupInput,
                                    if (hasExistingPin) pinSetupCurrentInput else null,
                                )
                                if (error == null) {
                                    draftAppLock = true  // prevent applyDrafts from calling removeSecurityPin()
                                    draftBiometrics = false
                                    closePinDialog()
                                } else {
                                    pinSetupCurrentError = error
                                }
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.save_pin))
                }
            },
            dismissButton = {
                TextButton(onClick = { closePinDialog() }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (showSaveAuth) {
        SettingsSaveAuthDialog(
            viewModel = viewModel,
            onCancel = { showSaveAuth = false },
            onAuthenticated = { showSaveAuth = false; applyDrafts() },
        )
    }

    // Settings save with an unreadable stored PIN: no PIN entry can ever match the blank
    // sentinel, so the check is the phone's own screen lock (the sensitive-action dialog's
    // device path), never a PIN field counting failures.
    if (showSaveAuthDevice) {
        SensitiveActionDialog(
            viewModel = viewModel,
            key = "settingsSaveDevice",
            title = R.string.authenticate_to_save,
            question = stringResource(R.string.pin_storage_unreadable),
            biometricSubtitle = R.string.confirm_it_s_you,
            noScreenLockText = R.string.pin_reset_no_screen_lock,
            onCancel = { showSaveAuthDevice = false },
            onAuthenticated = { showSaveAuthDevice = false; applyDrafts() },
        )
    }

    if (showPinResetGate) {
        AlertDialog(
            onDismissRequest = { showPinResetGate = false },
            title = { Text(stringResource(R.string.reset_pin_with_screen_lock)) },
            text = {
                OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.pin_storage_unreadable), fontSize = 14.sp)
                    if (!pinResetDeviceAvailable) {
                        Text(stringResource(R.string.pin_reset_no_screen_lock), fontSize = 12.sp)
                    }
                    pinResetError?.let {
                        Text(it, color = OmniTheme.status.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                if (pinResetDeviceAvailable) {
                    Button(onClick = askDevicePinReset) {
                        Text(stringResource(R.string.reset_pin_with_screen_lock))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showPinResetGate = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (showPinResetForm) {
        var newPin by remember { mutableStateOf("") }
        var confirmPin by remember { mutableStateOf("") }
        val newPinValid = newPin.length in 4..8
        val pinMismatch = confirmPin.isNotEmpty() && confirmPin != newPin
        AlertDialog(
            onDismissRequest = { showPinResetForm = false },
            title = { Text(stringResource(R.string.reset_pin_with_screen_lock)) },
            text = {
                OverflowDialogBody(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PinEntryField(
                        value = newPin,
                        onValueChange = { newPin = it },
                        label = R.string.pin_4_8_digits,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "settings.pinResetNew",
                        isError = newPin.isNotEmpty() && !newPinValid,
                        errorText = stringResource(R.string.pin_setup_error),
                    )
                    PinEntryField(
                        value = confirmPin,
                        onValueChange = { confirmPin = it },
                        label = R.string.pin_setup_confirm_label,
                        modifier = Modifier.fillMaxWidth(),
                        testTagValue = "settings.pinResetConfirm",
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
                            if (replaced) {
                                draftAppLock = true
                                draftBiometrics = false
                                showPinResetForm = false
                            }
                        }
                    },
                ) { Text(stringResource(R.string.save_pin)) }
            },
            dismissButton = {
                TextButton(onClick = { showPinResetForm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    // Discard-changes prompt raised by the navigation guard when leaving with unsaved edits.
    if (viewModel.showSettingsDiscardDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelSettingsDiscard() },
            title = { Text(stringResource(R.string.discard_changes)) },
            text = { Text(stringResource(R.string.you_have_unsaved_settings_changes_leave), Modifier.verticalScrollWithIndicators(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { resetDrafts(); viewModel.discardSettingsAndLeave() }) {
                    Text(stringResource(R.string.discard), color = OmniTheme.status.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelSettingsDiscard() }) { Text(stringResource(R.string.keep_editing)) }
            },
        )
    }
}

/** The metrics pruning card, shared by Settings and a host's history popup: one slider, bound to whatever holds the value. */
@Composable
internal fun MetricsPruningCard(retention: Int, onRetentionChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    OmniCard(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            SettingsCardHeader(
                stringResource(R.string.metrics_data_pruning),
                stringResource(R.string.metrics_data_pruning_summary),
                OmniTheme.status.warn,
            )
            Text(pluralStringResource(R.plurals.retention_window_days, retention, retention))
            IntSlider(retention, onRetentionChange, 1..30, steps = 28, modifier = Modifier.testTag("metrics.pruning.slider"))
        }
    }
}



private fun readBackupTextLimited(input: InputStream, maxChars: Int = BACKUP_MAX_INPUT_CHARS): String =
    readTextLimited(input, maxChars, "Backup file is too large to import safely.")

/** PIN/biometric confirmation before applying staged settings (shown only when app lock is on). */
@Composable
private fun SettingsSaveAuthDialog(
    viewModel: AppViewModel,
    onCancel: () -> Unit,
    onAuthenticated: () -> Unit,
) {
    AppLockAuthDialog(
        viewModel = viewModel,
        key = Unit,
        title = R.string.authenticate_to_save,
        text = stringResource(R.string.enter_your_app_pin_to_apply),
        biometricTitle = R.string.authenticate_to_save_settings,
        biometricSubtitle = R.string.confirm_it_s_you,
        onCancel = onCancel,
        onAuthenticated = onAuthenticated,
    )
}

// 7.9 ABOUT DEVELOPER INFO PANEL
@Composable
fun AboutToolView(viewModel: AppViewModel) {
    var linkFeedback by remember { mutableStateOf("") }
    var diagFeedback by remember { mutableStateOf("") }
    val context = LocalContext.current
    val copyToClipboard = rememberClipboardCopy()
    // Advertising ID is flavor-resolved (Play Services in playStore; "N/A" in source-available) and the
    // lookup is a background IPC call, so fetch it once and hold the result for display + copy.
    var advertisingId by remember { mutableStateOf("…") }
    val noBrowserText = stringResource(R.string.no_browser_app_found)
    val diagnosticsCopiedText = stringResource(R.string.diagnostics_copied)
    SafeLaunchedEffect(Unit) { advertisingId = flavorAdvertisingId(context) }
    ToolScaffold(viewModel, stringResource(R.string.tools_about_omniterm)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollWithIndicators(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Filled.Hub, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.omniterm_terminal_console), fontWeight = FontWeight.Bold, fontSize = 20.sp, textAlign = TextAlign.Center)
            // Real version from the build — use this to confirm which APK is actually installed.
            Text(
                stringResource(R.string.version, com.jetsetslow.omniterm.BuildConfig.VERSION_NAME),
                fontSize = 12.sp,
                fontFamily = OmniFonts.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.build, com.jetsetslow.omniterm.BuildConfig.VERSION_CODE),
                fontSize = 11.sp,
                fontFamily = OmniFonts.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.build_source_available_for_noncommercial_use, com.jetsetslow.omniterm.BuildConfig.DISTRIBUTION_NAME) +
                    if (com.jetsetslow.omniterm.BuildConfig.FLAVOR == "playStore") {
                        stringResource(R.string.about_play_store_builds_text)
                    } else {
                        stringResource(R.string.about_source_builds_text)
                    },
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(24.dp))
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(stringResource(R.string.source_code_contributions), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text(stringResource(R.string.build_from_source_for_noncommercial_use),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    val aboutToolbarColor = MaterialTheme.colorScheme.surface.toArgb()
                    Button(
                        onClick = {
                            if (!openLink(context, GITHUB_URL, viewModel.linkOpenInApp, aboutToolbarColor)) {
                                linkFeedback = noBrowserText
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Code, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.view_on_github))
                    }
                    OutlinedButton(
                        onClick = {
                            if (!openLink(context, CODEBERG_URL, viewModel.linkOpenInApp, aboutToolbarColor)) {
                                linkFeedback = noBrowserText
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Code, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.view_on_codeberg))
                    }
                    OutlinedButton(
                        onClick = {
                            if (!openLink(context, "https://github.com/jetsetslow-dev/OmniTerm/blob/main/PRIVACY.md", viewModel.linkOpenInApp, aboutToolbarColor)) {
                                linkFeedback = noBrowserText
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.PrivacyTip, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.privacy_policy))
                    }
                    OutlinedButton(
                        onClick = {
                            if (!openLink(context, USER_GUIDE_URL, viewModel.linkOpenInApp, aboutToolbarColor)) {
                                linkFeedback = noBrowserText
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.MenuBook, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.user_guide))
                    }
                    Text(GITHUB_URL, fontSize = 11.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Text(CODEBERG_URL, fontSize = 11.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    if (linkFeedback.isNotEmpty()) {
                        Text(linkFeedback, color = OmniTheme.status.error, fontSize = 14.sp)
                    }
                }
            }

            // Device & diagnostics — surfaced so users can copy exact build/device details into a
            // support request without hitting a crash first. Mirrors the crash reporter's environment.
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SectionHeader(stringResource(R.string.device_diagnostics_heading))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                    DiagnosticRow(stringResource(R.string.about_diag_app_version), com.jetsetslow.omniterm.BuildConfig.VERSION_NAME)
                    DiagnosticRow(stringResource(R.string.about_diag_build), com.jetsetslow.omniterm.BuildConfig.VERSION_CODE.toString())
                    DiagnosticRow(stringResource(R.string.about_diag_distribution), com.jetsetslow.omniterm.BuildConfig.DISTRIBUTION_NAME)
                    DiagnosticRow(stringResource(R.string.about_diag_device), "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                    DiagnosticRow(stringResource(R.string.about_diag_android), "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
                    DiagnosticRow(stringResource(R.string.about_diag_abi), android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: stringResource(R.string.unknown_value))
                    DiagnosticRow(stringResource(R.string.about_diag_ad_id), advertisingId)
                    Spacer(modifier = Modifier.height(2.dp))
                    OutlinedButton(
                        onClick = {
                            copyToClipboard(deviceDiagnostics() + "\nAd ID: " + advertisingId)
                            diagFeedback = diagnosticsCopiedText
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.copy_diagnostics))
                    }
                    // Play Store builds only: revisit ad consent. The open-source flavor renders nothing.
                    FlavorAdPrivacyButton()
                    if (diagFeedback.isNotEmpty()) {
                        Text(diagFeedback, color = OmniTheme.status.ok, fontSize = 12.sp)
                    }
                }
            }

            CrashHistoryCard(viewModel.linkOpenInApp, MaterialTheme.colorScheme.surface.toArgb())
        }
    }
}

/**
 * About → Crash history. Lists past crashes recorded on-device (see [com.jetsetslow.omniterm.data.CrashLog])
 * so a crash that didn't recur at startup can still be reviewed and sent to GitHub. Each entry can be
 * opened to view its full trace, saved as a text file wherever the user picks, reported as a
 * prefilled GitHub issue in the browser, shared (full report attached), or copied. Nothing leaves
 * the device unless the user picks a destination.
 */
@Composable
private fun CrashHistoryCard(linkOpenInApp: Boolean, toolbarColor: Int) {
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    val context = LocalContext.current
    val resources = LocalResources.current
    val copyToClipboard = rememberClipboardCopy()
    val scope = rememberSafeCoroutineScope("ToolsScreen")
    var entries by remember { mutableStateOf(com.jetsetslow.omniterm.data.CrashLog.all(context)) }
    var expandedIndex by remember { mutableStateOf(-1) }
    var feedback by remember { mutableStateOf("") }
    var feedbackIsError by remember { mutableStateOf(false) }
    // The crash the save dialog is open for, by its time: it survives the screen being rebuilt.
    var savingTime by rememberSaveable { mutableStateOf<Long?>(null) }
    var saving by remember { mutableStateOf(false) }
    val saveFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val report = entries.firstOrNull { it.timeMs == savingTime }?.report
        savingTime = null
        if (uri == null || report == null) return@rememberLauncherForActivityResult
        saving = true
        feedbackIsError = false
        feedback = resources.getString(R.string.crash_report_saving)
        scope.launch {
            val failure = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.jetsetslow.omniterm.data.CrashLog.saveReport(context, uri, report) }.exceptionOrNull()
            }
            saving = false
            feedbackIsError = failure != null
            feedback = if (failure == null) resources.getString(R.string.crash_report_saved)
            else resources.getString(R.string.crash_report_not_saved, failure.message ?: failure.javaClass.simpleName)
        }
    }

    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionHeader(stringResource(R.string.crash_history))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

            if (entries.isEmpty()) {
                Text(stringResource(R.string.no_crashes_recorded_reports_appear_here),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    stringResource(R.string.recorded_release_traces_are_obfuscated_keep, entries.size),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                entries.forEachIndexed { index, entry ->
                    val expanded = expandedIndex == index
                    val time = remember(entry.timeMs) {
                        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                            .format(java.util.Date(entry.timeMs))
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                            .clickable { expandedIndex = if (expanded) -1 else index }
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.BugReport,
                                contentDescription = null,
                                tint = OmniTheme.status.error,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(time, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    entry.headline,
                                    fontSize = 12.sp,
                                    fontFamily = OmniFonts.mono,
                                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (expanded) stringResource(R.string.collapse) else stringResource(R.string.expand),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (expanded) {
                            Text(
                                entry.report,
                                fontSize = 10.sp,
                                fontFamily = OmniFonts.mono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = {
                                    savingTime = entry.timeMs
                                    try {
                                        saveFile.launch(com.jetsetslow.omniterm.data.CrashLog.reportFileName(entry.timeMs))
                                    } catch (_: android.content.ActivityNotFoundException) {
                                        savingTime = null
                                        feedbackIsError = true
                                        feedback = resources.getString(R.string.no_app_saves_files)
                                    }
                                },
                                enabled = !saving,
                                modifier = Modifier.fillMaxWidth().testTag("crashHistory.save"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Filled.Download, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.crash_save_as_file), fontSize = 12.sp)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        val url = com.jetsetslow.omniterm.data.CrashLog.issueUrl(entry.report)
                                        if (!openLink(context, url, linkOpenInApp, toolbarColor)) {
                                            copyToClipboard(entry.report)
                                            feedbackIsError = true
                                            feedback = resources.getString(R.string.crash_no_browser_report_copied)
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Filled.Code, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.report), fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        runCatching { com.jetsetslow.omniterm.data.CrashLog.shareReport(context, entry.report) }
                                            .onFailure {
                                                feedbackIsError = true
                                                feedback = "Couldn't open share sheet."
                                            }
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Filled.Share, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.share), fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        copyToClipboard(entry.report)
                                        feedbackIsError = false
                                        feedback = "Report copied to clipboard."
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Filled.ContentCopy, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.copy), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        confirm.ask(
                            confirm.str(R.string.clear_history_3),
                            confirm.str(R.string.crash_history_clear_text),
                            confirmLabel = confirm.str(R.string.clear),
                        ) {
                            com.jetsetslow.omniterm.data.CrashLog.clear(context)
                            entries = emptyList()
                            expandedIndex = -1
                            feedbackIsError = false
                            feedback = "Crash history cleared."
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Delete, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.clear_history_2))
                }
            }
            if (feedback.isNotEmpty()) {
                Text(
                    feedback,
                    color = if (feedbackIsError) OmniTheme.status.error else OmniTheme.status.ok,
                    fontSize = 12.sp,
                    modifier = Modifier.testTag("crashHistory.feedback"),
                )
            }
        }
    }
}

/**
 * Standardized header for a settings section card. The title is uppercased, accent-colored, and
 * letter-spaced so it reads as a section header rather than just another bold setting label, and a
 * divider visually separates it from the rows below. This is what makes headers (e.g. "Display
 * Behavior") clearly distinct from their sub-settings, which previously shared the same bold style.
 */
@Composable
internal fun SettingsCardHeader(title: String, subtitle: String, accent: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            title.uppercase(java.util.Locale.US),
            color = accent,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
            letterSpacing = 1.5.sp,
        )
        Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = accent.copy(alpha = 0.35f))
        Spacer(modifier = Modifier.height(10.dp))
    }
}

/** A label/value row for the device diagnostics card; value is monospace for easy scanning. */
@Composable
private fun DiagnosticRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier.fillMaxWidth()) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
        // weight + softWrap lets long values (e.g. the advertising ID) wrap instead of clipping.
        Text(value, fontSize = 13.sp, fontFamily = OmniFonts.mono, softWrap = true, modifier = Modifier.weight(1f))
    }
}

/**
 * Multi-line device/build summary for support requests. Kept in sync with the crash reporter's
 * environment block in MainActivity so a copied report and a copied diagnostics blob look alike.
 */
fun deviceDiagnostics(): String =
    "App version: ${com.jetsetslow.omniterm.BuildConfig.VERSION_NAME} " +
        "(${com.jetsetslow.omniterm.BuildConfig.VERSION_CODE}), ${com.jetsetslow.omniterm.BuildConfig.DISTRIBUTION_NAME}\n" +
        "Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, " +
        "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n" +
        "ABI: ${android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"}"

private const val GITHUB_URL = "https://github.com/jetsetslow-dev/OmniTerm"
private const val CODEBERG_URL = "https://codeberg.org/jetsetslow-dev/OmniTerm"
private const val USER_GUIDE_URL = "https://omniterm.jetsetslow.com/guide/"

private fun Float.fmtTier(): String =
    if (this == toLong().toFloat()) toLong().toString() else toString()

/** Holds the six editable strings for one metric's scoring tiers (stable across recomposition). */
private class TierFields(t: MetricTiers) {
    var warn by mutableStateOf(t.warnAt.fmtTier())
    var high by mutableStateOf(t.highAt.fmtTier())
    var crit by mutableStateOf(t.criticalAt.fmtTier())
    var warnPen by mutableStateOf(t.warnPenalty.toString())
    var highPen by mutableStateOf(t.highPenalty.toString())
    var critPen by mutableStateOf(t.criticalPenalty.toString())

    fun toTiers(d: MetricTiers) = MetricTiers(
        warn.toFloatOrNull() ?: d.warnAt, high.toFloatOrNull() ?: d.highAt, crit.toFloatOrNull() ?: d.criticalAt,
        warnPen.toIntOrNull() ?: d.warnPenalty, highPen.toIntOrNull() ?: d.highPenalty, critPen.toIntOrNull() ?: d.criticalPenalty,
    )
}

@Composable
private fun ScoreField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    onValue: (String) -> Unit,
) {
    val labelStyle = TextStyle(fontSize = OmniTextSize.Tag)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelWidth = with(density) { measurer.measure(label, labelStyle).size.width.toDp() }
    OutlinedTextField(
        value = value,
        onValueChange = { onValue(it.filter { ch -> ch.isDigit() || ch == '.' }) },
        label = {
            androidx.compose.foundation.text.BasicText(
                label,
                maxLines = 1,
                softWrap = false,
                style = labelStyle,
            )
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        // The field's 16 dp insets on each side, so a 10 sp label is never cut: the fields that no
        // longer fit side by side wrap instead.
        modifier = modifier.width(maxOf(82.dp, labelWidth + 32.dp)),
        isError = error != null,
    )
}

/**
 * Per-field errors for one metric's scoring tiers.
 *
 * Thresholds for percentage metrics are capped at 100; latency is milliseconds so it only has to be
 * positive. Penalties are points off a 100-point score, so they cannot exceed 100. Tiers must also
 * ascend (warn <= high <= critical) or the higher tiers are unreachable.
 */
private class TierErrors(f: TierFields, isPercent: Boolean) {
    val warn = if (isPercent) percentError(f.warn) else countError(f.warn, min = 1, max = 600_000)
    val high = if (isPercent) percentError(f.high) else countError(f.high, min = 1, max = 600_000)
    val crit = if (isPercent) percentError(f.crit) else countError(f.crit, min = 1, max = 600_000)
    val warnPen = percentError(f.warnPen)
    val highPen = percentError(f.highPen)
    val critPen = percentError(f.critPen)

    /** Non-null when the three thresholds are individually valid but out of order. */
    val order: String? = run {
        val w = f.warn.trim().toFloatOrNull()
        val h = f.high.trim().toFloatOrNull()
        val c = f.crit.trim().toFloatOrNull()
        if (w == null || h == null || c == null) null
        else if (w > h || h > c) "Thresholds must increase: warn <= high <= crit" else null
    }

    val firstError: UiText? = warn ?: high ?: crit ?: warnPen ?: highPen ?: critPen
}

/** Dedicated Tools section hosting the health-scoring editor. */
@Composable
fun HealthScoringToolView(viewModel: AppViewModel) {
    ToolScaffold(viewModel, stringResource(R.string.health_scoring)) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScrollWithIndicators(rememberScrollState()).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HealthScoringCard(viewModel)
        }
    }
}

/** Editor for the health-scoring thresholds and per-tier penalty weights. */
@Composable
private fun HealthScoringCard(viewModel: AppViewModel) {
    val cfg = viewModel.healthConfig
    val confirm = rememberConfirm()
    ConfirmHost(confirm)
    var resetKey by remember { mutableStateOf(0) }
    // Re-seed local fields when the persisted config changes (save/reset) but not while typing.
    val cpu = remember(resetKey, cfg) { TierFields(cfg.cpu) }
    val mem = remember(resetKey, cfg) { TierFields(cfg.mem) }
    val disk = remember(resetKey, cfg) { TierFields(cfg.disk) }
    val lat = remember(resetKey, cfg) { TierFields(cfg.latency) }

    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.health_scoring), fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.score_starts_at_100_each_metric),
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val cpuErrors = TierErrors(cpu, isPercent = true)
            val memErrors = TierErrors(mem, isPercent = true)
            val diskErrors = TierErrors(disk, isPercent = true)
            val latErrors = TierErrors(lat, isPercent = false)
            val scoringError = cpuErrors.firstError ?: memErrors.firstError
                ?: diskErrors.firstError ?: latErrors.firstError
            val scoringOrderError = cpuErrors.order ?: memErrors.order
                ?: diskErrors.order ?: latErrors.order

            @OptIn(ExperimentalLayoutApi::class)
            @Composable
            fun block(name: String, unit: String, f: TierFields, e: TierErrors) {
                Text(stringResource(R.string.threshold_then_penalty, name, unit), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 3) {
                    ScoreField("warn ≥", f.warn, error = e.warn?.resolve() ?: e.order) { f.warn = it }
                    ScoreField("high ≥", f.high, error = e.high?.resolve() ?: e.order) { f.high = it }
                    ScoreField("crit ≥", f.crit, error = e.crit?.resolve() ?: e.order) { f.crit = it }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 3) {
                    ScoreField("-pts", f.warnPen, error = e.warnPen?.resolve()) { f.warnPen = it }
                    ScoreField("-pts", f.highPen, error = e.highPen?.resolve()) { f.highPen = it }
                    ScoreField("-pts", f.critPen, error = e.critPen?.resolve()) { f.critPen = it }
                }
                (e.firstError?.resolve() ?: e.order)?.let {
                    Text(it, color = OmniTheme.status.error, fontSize = 11.sp)
                }
            }

            block("CPU", "%", cpu, cpuErrors)
            block("Memory", "%", mem, memErrors)
            block("Disk", "%", disk, diskErrors)
            block("Latency", "ms", lat, latErrors)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = scoringError == null && scoringOrderError == null, onClick = {
                    confirm.ask(
                        confirm.str(R.string.save_scoring_config),
                        confirm.str(R.string.replace_the_current_health_scoring_thresholds),
                        confirmLabel = confirm.str(R.string.save),
                        destructive = false,
                    ) {
                        viewModel.saveHealthConfig(
                            HealthScoringConfig(
                                cpu = cpu.toTiers(HealthScoringConfig.DEFAULT.cpu),
                                mem = mem.toTiers(HealthScoringConfig.DEFAULT.mem),
                                disk = disk.toTiers(HealthScoringConfig.DEFAULT.disk),
                                latency = lat.toTiers(HealthScoringConfig.DEFAULT.latency),
                            )
                        )
                    }
                }) { Text(stringResource(R.string.save_scoring)) }
                OutlinedButton(onClick = {
                    confirm.ask(
                        confirm.str(R.string.reset_to_defaults),
                        confirm.str(R.string.discard_your_custom_health_scoring_thresholds),
                        confirmLabel = confirm.str(R.string.reset),
                    ) { viewModel.resetHealthConfig(); resetKey++ }
                }) { Text(stringResource(R.string.reset_defaults)) }
            }
        }
    }
}

@Composable
private fun DnsLookupTab(viewModel: AppViewModel) {
    var dropdownExpanded by remember { mutableStateOf(false) }
    // PTR names an address's reverse record, so it is only offered for an IP-literal target;
    // runDnsLookup builds the reverse query name (in-addr.arpa / ip6.arpa) for it.
    val dnsTypes = listOf("A", "AAAA", "MX", "CNAME", "TXT", "NS") +
        if (isIpAddress(viewModel.dnsLookupTarget)) listOf("PTR") else emptyList()
    val dismissKeyboard = rememberDismissKeyboard()

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val answered = viewModel.dnsLookupResults.isNotEmpty()
        ColumnAboveList(listBelow = answered, spacing = 12.dp, endShownFor = viewModel.dnsLookupError ?: true.takeIf { answered }) {
            SavedHostTargetPicker(viewModel, viewModel.dnsLookupTarget) { viewModel.dnsLookupTarget = it }
            OutlinedTextField(
                value = viewModel.dnsLookupTarget,
                onValueChange = { viewModel.dnsLookupTarget = it },
                label = { Text(stringResource(R.string.domain_name_hostname)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = viewModel.dnsLookupType,
                    onValueChange = { },
                    readOnly = true,
                    label = { Text(stringResource(R.string.query_type)) },
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = { dropdownExpanded = true }) {
                            Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pick_type_cd))
                        }
                    }
                )
                OverflowDropdownMenu(expanded = dropdownExpanded, onDismissRequest = { dropdownExpanded = false }) {
                    dnsTypes.forEach { type ->
                        DropdownMenuItem(
                            text = { Text(type) },
                            onClick = {
                                viewModel.dnsLookupType = type
                                dropdownExpanded = false
                            }
                        )
                    }
                }
            }

            Button(
                onClick = {
                    if (viewModel.isDnsLookupRunning) {
                        viewModel.stopDnsLookup()
                    } else {
                        dismissKeyboard()
                        viewModel.runDnsLookup()
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("dns.start"),
                enabled = viewModel.isDnsLookupRunning || viewModel.dnsLookupTarget.isNotBlank()
            ) {
                if (viewModel.isDnsLookupRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stop))
                } else {
                    Text(stringResource(R.string.run_dns_query))
                }
            }

            if (viewModel.dnsLookupError != null) {
                Text(
                    text = viewModel.dnsLookupError ?: "",
                    color = OmniTheme.status.error,
                    fontSize = 13.sp,
                    fontFamily = OmniFonts.mono,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
        }

        SelectionContainer(modifier = Modifier.weight(1f)) {
            OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (viewModel.dnsLookupResults.isEmpty() && !viewModel.isDnsLookupRunning && viewModel.dnsLookupError == null) {
                    item { EmptyState(stringResource(R.string.dns_lookup_prompt)) }
                }
                items(viewModel.dnsLookupResults) { record ->
                    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(record.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                Text(record.type, color = OmniTheme.status.info, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(stringResource(R.string.value, record.value), fontSize = 13.sp, fontFamily = OmniFonts.mono)
                            Text(stringResource(R.string.ttl, record.ttl), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WhoisTab(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val answered = viewModel.whoisResult.isNotBlank()
        ColumnAboveList(listBelow = answered, spacing = 12.dp, endShownFor = viewModel.whoisError ?: true.takeIf { answered }) {
            SavedHostTargetPicker(viewModel, viewModel.whoisTarget) { viewModel.whoisTarget = it }
            OutlinedTextField(
                value = viewModel.whoisTarget,
                onValueChange = { viewModel.whoisTarget = it },
                label = { Text(stringResource(R.string.domain_name_or_ip_address)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )

            Button(
                onClick = {
                    if (viewModel.isWhoisRunning) {
                        viewModel.stopWhois()
                    } else {
                        dismissKeyboard()
                        viewModel.runWhois()
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("whois.start"),
                enabled = viewModel.isWhoisRunning || viewModel.whoisTarget.isNotBlank()
            ) {
                if (viewModel.isWhoisRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stop))
                } else {
                    Text(stringResource(R.string.run_whois_query))
                }
            }

            if (viewModel.whoisError != null) {
                Text(
                    text = viewModel.whoisError ?: "",
                    color = OmniTheme.status.error,
                    fontSize = 13.sp,
                    fontFamily = OmniFonts.mono,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
        }

        if (viewModel.whoisResult.isNotBlank()) {
            OmniCard(modifier = Modifier.fillMaxWidth().weight(1f)) {
                val scrollState = rememberScrollState()
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp)
                        .verticalScrollWithIndicators(scrollState)
                ) {
                    SelectionContainer {
                        Text(
                            text = viewModel.whoisResult,
                            fontSize = 11.sp,
                            fontFamily = OmniFonts.mono,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedTestTab(viewModel: AppViewModel) {
    val dismissKeyboard = rememberDismissKeyboard()
    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ColumnAboveList(listBelow = false, spacing = 12.dp, endShownFor = viewModel.speedTestError ?: true.takeIf { viewModel.isSpeedTestRunning }) {
            Text(stringResource(R.string.measures_this_device_s_download_throughput),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            var serverMenuOpen by remember { mutableStateOf(false) }
            val selectedServer = viewModel.speedTestServers.firstOrNull { it.second == viewModel.speedTestUrl }
            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = selectedServer?.first ?: "Custom URL",
                    onValueChange = { },
                    readOnly = true,
                    label = { Text(stringResource(R.string.test_server)) },
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = { serverMenuOpen = true }) {
                            Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pick_test_server_cd))
                        }
                    },
                )
                OverflowDropdownMenu(expanded = serverMenuOpen, onDismissRequest = { serverMenuOpen = false }) {
                    viewModel.speedTestServers.forEach { (label, url) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                viewModel.speedTestUrl = url
                                serverMenuOpen = false
                            },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = viewModel.speedTestUrl,
                onValueChange = { viewModel.speedTestUrl = it },
                label = { Text(stringResource(R.string.download_url)) },
                enabled = !viewModel.isSpeedTestRunning,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )

            // Live gauge card.
            val mbps = viewModel.speedTestMbps
            OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (mbps != null) String.format(LocalLocale.current.platformLocale, "%.1f", mbps) else "—",
                        fontSize = 44.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = OmniFonts.mono,
                        color = if (viewModel.isSpeedTestRunning) OmniTheme.status.info else OmniTheme.status.ok,
                    )
                    Text(stringResource(R.string.mbps), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(formatBytes(viewModel.speedTestBytes), fontSize = 14.sp, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.downloaded), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        viewModel.speedTestLatencyMs?.let { lat ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.ms, lat), fontSize = 14.sp, fontFamily = OmniFonts.mono, fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.time_to_first_byte), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    if (viewModel.isSpeedTestRunning) {
                        viewModel.cancelSpeedTest()
                    } else {
                        dismissKeyboard()
                        viewModel.runSpeedTest()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = viewModel.isSpeedTestRunning || viewModel.speedTestUrl.isNotBlank(),
                colors = if (viewModel.isSpeedTestRunning) statusButtonColors(OmniTheme.status.warn) else ButtonDefaults.buttonColors(),
            ) {
                if (viewModel.isSpeedTestRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stop))
                } else {
                    Text(stringResource(R.string.start_speed_test))
                }
            }

            if (viewModel.speedTestError != null) {
                Text(
                    text = viewModel.speedTestError ?: "",
                    color = OmniTheme.status.error,
                    fontSize = 13.sp,
                    fontFamily = OmniFonts.mono,
                )
            }
        }
    }
}

@Composable
private fun TunnelsTab(viewModel: AppViewModel) {
    val tunnels = viewModel.portForwards.collectAsStateWithLifecycle().value
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val editorDraft = viewModel.portForwardEditorDrafts.current
    val confirm = rememberConfirm()
    ConfirmHost(confirm)

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ColumnAboveList(spacing = 10.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.ssh_tunnels), fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                Button(
                    onClick = { viewModel.openPortForwardEditor(null, servers.firstOrNull()?.id ?: 0) },
                    enabled = servers.isNotEmpty(),
                ) {
                    Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.add))
                }
            }
            Text(stringResource(R.string.local_l_remote_r_and_dynamic),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (servers.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.add_an_ssh_host_first), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (tunnels.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_tunnels_yet_tap_add_to), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            OverflowLazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                uniqueItems(tunnels, key = { it.id }) { pf ->
                    val active = viewModel.isTunnelActive(pf.id)
                    val busy = viewModel.isTunnelBusy(pf.id)
                    val srvName = servers.find { it.id == pf.serverId }?.name ?: "(missing host)"
                    OmniCard(modifier = Modifier.fillMaxWidth(), ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(pf.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(
                                        tunnelSummary(pf),
                                        fontSize = 12.sp,
                                        fontFamily = OmniFonts.mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(R.string.via, srvName), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        // This forward's own connection: through the host's VPN tunnel, or not.
                                        TunnelRouteBadge(pf.serverId, modifier = Modifier.padding(start = 6.dp), use = LiveRoutes.forward(pf.id))
                                    }
                                }
                                if (busy) {
                                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                } else {
                                    Switch(checked = active, onCheckedChange = { viewModel.toggleTunnel(pf) })
                                }
                            }
                            viewModel.tunnelErrors[pf.id]?.let { err ->
                                Text(err, color = OmniTheme.status.error, fontSize = 11.sp, fontFamily = OmniFonts.mono, modifier = Modifier.padding(top = 4.dp))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                                TextButton(onClick = { viewModel.openPortForwardEditor(pf, servers.firstOrNull()?.id ?: 0) }, enabled = !active) { Text(stringResource(R.string.edit)) }
                                TextButton(onClick = {
                                    confirm.ask(confirm.str(R.string.delete_6, pf.name), confirm.str(R.string.remove_this_saved_tunnel_if_it), confirmLabel = confirm.str(R.string.delete)) {
                                        viewModel.deletePortForward(pf)
                                    }
                                }) { Text(stringResource(R.string.delete), color = OmniTheme.status.error) }
                            }
                        }
                    }
                }
            }
        }
    }

    editorDraft?.let { draft ->
        TunnelEditorDialog(
            viewModel = viewModel,
            draft = draft,
            servers = servers,
            onDismiss = { viewModel.closePortForwardEditor(draft) },
        )
    }
}

internal fun bindHostLanWarningRes(kind: String): Int =
    if (kind == "remote") R.string.bind_host_lan_warning_remote else R.string.bind_host_lan_warning

private fun tunnelSummary(pf: PortForwardEntity): String = when (pf.kind) {
    "remote" -> "-R ${pf.bindHost}:${pf.bindPort} → ${HostDisplay.sensitive(pf.destHost)}:${pf.destPort}"
    "dynamic" -> "-D ${pf.bindHost}:${pf.bindPort} (SOCKS5)"
    else -> "-L ${pf.bindHost}:${pf.bindPort} → ${HostDisplay.sensitive(pf.destHost)}:${pf.destPort}"
}

/** The SSH tunnel editor's work, held by the ViewModel across rotation (see [KeyedEditorDraftSlot]). */
@Stable
class PortForwardEditDraft(val initial: PortForwardEntity?, firstServerId: Int) {
    val key: String = "port-forward:${initial?.id ?: 0}"
    val nameState = mutableStateOf(initial?.name ?: "")
    val kindState = mutableStateOf(initial?.kind ?: "local")
    val serverIdState = mutableStateOf(initial?.serverId ?: firstServerId)
    val bindHostState = mutableStateOf(initial?.bindHost ?: "127.0.0.1")
    val bindPortState = mutableStateOf(initial?.bindPort?.toString() ?: "")
    val destHostState = mutableStateOf(initial?.destHost ?: "")
    val destPortState = mutableStateOf(initial?.destPort?.toString() ?: "")
    val autoStartState = mutableStateOf(initial?.autoStart ?: false)
    val errorState = mutableStateOf<String?>(null)
    val savingState = mutableStateOf(false)
    private val seed = fields()

    private fun fields(): List<Any?> = listOf(
        nameState.value, kindState.value, serverIdState.value, bindHostState.value,
        bindPortState.value, destHostState.value, destPortState.value, autoStartState.value,
    )

    fun hasChanges(): Boolean = fields() != seed
}

@Composable
private fun TunnelEditorDialog(
    viewModel: AppViewModel,
    draft: PortForwardEditDraft,
    servers: List<ServerEntity>,
    onDismiss: () -> Unit,
) {
    val existing = draft.initial
    var name by draft.nameState
    var kind by draft.kindState
    var serverId by draft.serverIdState
    var bindHost by draft.bindHostState
    var bindPort by draft.bindPortState
    var destHost by draft.destHostState
    var destPort by draft.destPortState
    var autoStart by draft.autoStartState
    var error by draft.errorState
    var saving by draft.savingState
    var serverMenu by remember { mutableStateOf(false) }
    var kindMenu by remember { mutableStateOf(false) }
    val confirm = rememberConfirm()

    // savePortForward() rejects these too, but surfacing them on the fields keeps Save disabled
    // instead of letting a tap fail. A dynamic (SOCKS) forward has no destination.
    val bindPortError = portError(bindPort)
    val destPortError = if (kind == "dynamic") null else portError(destPort)
    val destHostError = if (kind == "dynamic" || destHost.isNotBlank()) null else stringResource(R.string.field_required_label)
    val tunnelValid = name.isNotBlank() && bindPortError == null &&
        destPortError == null && destHostError == null

    EditorDialog(
        title = stringResource(if (existing == null) R.string.new_tunnel else R.string.edit_tunnel),
        hasChanges = draft::hasChanges,
        saving = saving,
        onClose = onDismiss,
        content = {
            Column(
                modifier = Modifier.verticalScrollWithIndicators(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())

                // Kind picker.
                Box {
                    OutlinedTextField(
                        value = when (kind) { "remote" -> stringResource(R.string.tunnel_kind_remote); "dynamic" -> stringResource(R.string.tunnel_kind_dynamic); else -> stringResource(R.string.tunnel_kind_local) },
                        onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.type)) },
                        trailingIcon = { IconButton(onClick = { kindMenu = true }) { Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pick_format, stringResource(R.string.type))) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OverflowDropdownMenu(expanded = kindMenu, onDismissRequest = { kindMenu = false }) {
                        listOf("local" to stringResource(R.string.tunnel_kind_local), "remote" to stringResource(R.string.tunnel_kind_remote), "dynamic" to stringResource(R.string.tunnel_kind_dynamic)).forEach { (k, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { kind = k; kindMenu = false })
                        }
                    }
                }

                // Server picker.
                Box {
                    OutlinedTextField(
                        value = servers.find { it.id == serverId }?.name ?: stringResource(R.string.select_host),
                        onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.ssh_host)) },
                        trailingIcon = { IconButton(onClick = { serverMenu = true }) { Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pick_format, stringResource(R.string.ssh_host))) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OverflowDropdownMenu(expanded = serverMenu, onDismissRequest = { serverMenu = false }) {
                        servers.forEach { s ->
                            DropdownMenuItem(text = { Text(s.name) }, onClick = { serverId = s.id; serverMenu = false })
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = bindHost, onValueChange = { bindHost = it }, label = { Text(if (kind == "remote") stringResource(R.string.remote_bind_host) else stringResource(R.string.bind_host)) }, singleLine = true, modifier = Modifier.weight(1.4f))
                    OutlinedTextField(
                        value = bindPort,
                        onValueChange = { bindPort = it.filter(Char::isDigit).take(5) },
                        label = { Text(stringResource(R.string.port)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                        isError = bindPortError != null,
                        supportingText = bindPortError?.let { { Text(it.resolve()) } },
                    )
                }
                if (!isLoopbackBind(bindHost)) {
                    Text(
                        stringResource(bindHostLanWarningRes(kind), bindHost.trim()),
                        color = OmniTheme.status.warn,
                        fontSize = 12.sp,
                    )
                }
                if (kind != "dynamic") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = destHost,
                            onValueChange = { destHost = it },
                            label = { Text(stringResource(R.string.dest_host)) },
                            singleLine = true,
                            modifier = Modifier.weight(1.4f),
                            isError = destHostError != null,
                            supportingText = destHostError?.let { { Text(it) } },
                        )
                        OutlinedTextField(
                            value = destPort,
                            onValueChange = { destPort = it.filter(Char::isDigit).take(5) },
                            label = { Text(stringResource(R.string.port)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            isError = destPortError != null,
                            supportingText = destPortError?.let { { Text(it.resolve()) } },
                        )
                    }
                }
                Text(
                    when (kind) {
                        "remote" -> stringResource(R.string.tunnel_help_remote)
                        "dynamic" -> stringResource(R.string.tunnel_help_dynamic)
                        else -> stringResource(R.string.tunnel_help_local)
                    },
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = autoStart, onCheckedChange = { autoStart = it })
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(stringResource(R.string.start_when_omniterm_opens), fontSize = 13.sp)
                        Text(stringResource(R.string.the_tunnel_remains_scoped_to_the),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                error?.let { Text(it, color = OmniTheme.status.error, fontSize = 12.sp) }
            }
        },
        actions = {
            fun doSave() {
                val pf = PortForwardEntity(
                    id = existing?.id ?: 0,
                    serverId = serverId,
                    name = name.trim(),
                    kind = kind,
                    bindHost = bindHost.trim().ifBlank { "127.0.0.1" },
                    bindPort = bindPort.trim().toIntOrNull() ?: return,
                    destHost = destHost.trim(),
                    destPort = destPort.trim().toIntOrNull() ?: 0,
                    autoStart = autoStart,
                )
                saving = true
                viewModel.savePortForward(pf) { err ->
                    if (err == null) {
                        onDismiss()
                    } else {
                        saving = false
                        error = err
                    }
                }
            }
            fun save() {
                val h = bindHost.trim().ifBlank { "127.0.0.1" }
                if (!isLoopbackBind(h)) {
                    confirm.ask(
                        title = confirm.str(R.string.bind_host_lan_confirm_title),
                        message = confirm.str(bindHostLanWarningRes(kind), h),
                        confirmLabel = confirm.str(R.string.save),
                    ) { doSave() }
                } else {
                    doSave()
                }
            }
            EditorActionBar(
                onCancel = onDismiss,
                onSave = ::save,
                saveLabel = stringResource(R.string.save),
                saving = saving,
                saveEnabled = tunnelValid,
                savingLabel = stringResource(R.string.saving),
            )
        },
    )
    ConfirmHost(confirm)
}

/** Asks before deleting [script], naming the tokens, check rules and schedules that go with it. */
private suspend fun ConfirmController.askDeleteScript(viewModel: AppViewModel, script: QuickScriptEntity) {
    val impact = viewModel.scriptDeleteImpact(script.id)
    val message = listOfNotNull(
        str(R.string.delete_quick_script, script.name),
        impact.tokens.takeIf { it > 0 }?.let { str(R.string.script_delete_tokens, it) },
        impact.checkRules.takeIf { it > 0 }?.let { str(R.string.script_delete_checks, it) },
        impact.schedules.takeIf { it > 0 }?.let { str(R.string.script_delete_schedules, it) },
    ).joinToString("\n")
    ask(str(R.string.delete_script), message, confirmLabel = str(R.string.delete)) { viewModel.deleteQuickScript(script) }
}

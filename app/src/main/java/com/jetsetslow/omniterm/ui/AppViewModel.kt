package com.jetsetslow.omniterm.ui

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jetsetslow.omniterm.MainActivity
import com.jetsetslow.omniterm.LongOperationNotifications
import com.jetsetslow.omniterm.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetUpdater
import com.jetsetslow.omniterm.automation.AlertRunbooks
import com.jetsetslow.omniterm.automation.FleetSchedules
import com.jetsetslow.omniterm.data.*
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.HostRoute
import com.jetsetslow.omniterm.data.AndroidLanLinks
import com.jetsetslow.omniterm.data.LanNetwork
import com.jetsetslow.omniterm.data.LanScan
import com.jetsetslow.omniterm.data.EndpointPortProbe
import com.jetsetslow.omniterm.data.PingEngine
import com.jetsetslow.omniterm.data.PortProbe
import com.jetsetslow.omniterm.data.SnmpDiscovery
import com.jetsetslow.omniterm.data.SnmpDiscoveryEngine
import com.jetsetslow.omniterm.data.SnmpFinding
import com.jetsetslow.omniterm.data.PingEvent
import com.jetsetslow.omniterm.data.phonePingEngine
import com.jetsetslow.omniterm.data.tracerouteHop
import kotlinx.coroutines.flow.toList
import com.jetsetslow.omniterm.data.tunnel.LiveRoute
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TailscaleNetwork
import com.jetsetslow.omniterm.data.tunnel.RouteChanges
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import com.jetsetslow.omniterm.data.tunnel.TailscaleSettings
import com.jetsetslow.omniterm.data.tunnel.TunnelCannotCarry
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks
import com.jetsetslow.omniterm.mcp.McpApprovals
import com.jetsetslow.omniterm.mcp.McpConfig
import com.jetsetslow.omniterm.mcp.McpServerState
import com.jetsetslow.omniterm.mcp.McpService
import com.jetsetslow.omniterm.data.serial.SerialParity
import com.jetsetslow.omniterm.data.serial.SerialSettings
import com.jetsetslow.omniterm.data.serial.SerialStopBits
import com.jetsetslow.omniterm.data.serial.UsbPermissionReceiver
import com.jetsetslow.omniterm.data.serial.UsbSerialAdapter
import com.jetsetslow.omniterm.data.serial.UsbSerialSession
import com.jetsetslow.omniterm.data.telnet.TelnetSession
import com.jetsetslow.omniterm.data.term.ByteStreamTerminalSession
import com.jetsetslow.omniterm.data.shares.RemoteFsClient
import com.jetsetslow.omniterm.data.shares.ShareClients
import com.jetsetslow.omniterm.data.shares.ShareRoute
import com.jetsetslow.omniterm.data.shares.ShareTunnelSockets
import com.jetsetslow.omniterm.data.shares.removeStagedFile
import com.jetsetslow.omniterm.data.ssh.INTERACTIVE_AUTH_CANCELLED
import com.jetsetslow.omniterm.data.ssh.InteractiveAuth
import com.jetsetslow.omniterm.data.ssh.InteractiveAuthRequest
import com.jetsetslow.omniterm.data.ssh.NEEDS_INTERACTIVE_AUTH
import com.jetsetslow.omniterm.data.ssh.NEEDS_SECURITY_KEY
import com.jetsetslow.omniterm.data.ssh.SecurityKeyAssertion
import com.jetsetslow.omniterm.data.ssh.SecurityKeySignRequest
import com.jetsetslow.omniterm.data.ssh.SkKeyType
import com.jetsetslow.omniterm.data.ssh.SshKeyMaterial
import com.jetsetslow.omniterm.data.ssh.SshWire
import com.jetsetslow.omniterm.data.ssh.sshCommandExit
import com.jetsetslow.omniterm.data.fido.SecurityKeyCtap
import com.yubico.yubikit.core.application.CommandState
import com.yubico.yubikit.fido.ctap.Ctap2Session
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.data.ssh.SSH_CONNECTION_LOST
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.data.term.TerminalSnapshot
import com.jetsetslow.omniterm.data.term.TmuxControlCommands
import com.jetsetslow.omniterm.data.term.TmuxControlEvent
import com.jetsetslow.omniterm.data.term.TmuxControlParser
import com.jetsetslow.omniterm.ui.theme.OmniColors
import androidx.compose.runtime.mutableStateMapOf
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import java.util.UUID

/** Notification channel for fired monitoring alerts (distinct from the session-service channel). */
private const val ALERT_CHANNEL_ID = "monitoring_alerts"

/** Where the serial settings used last are kept, as [formatSerialSettings] writes them. */
private const val SERIAL_SETTINGS_KEY = "serial_settings"

/** Serial settings as stored: "115200,8,None,One". */
internal fun formatSerialSettings(settings: SerialSettings): String =
    listOf(settings.baudRate, settings.dataBits, settings.parity.name, settings.stopBits.name).joinToString(",")

/** Stored serial settings, or null when [stored] is not what [formatSerialSettings] writes. */
internal fun parseSerialSettings(stored: String): SerialSettings? {
    val parts = stored.split(",")
    if (parts.size != 4) return null
    val baud = parts[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val dataBits = parts[1].toIntOrNull()?.takeIf { it in 5..8 } ?: return null
    val parity = SerialParity.entries.find { it.name == parts[2] } ?: return null
    val stopBits = SerialStopBits.entries.find { it.name == parts[3] } ?: return null
    return SerialSettings(baud, dataBits, parity, stopBits)
}

/** TLS and URL checks that may run at once; each can wait up to its timeout. */
private const val ENDPOINT_CHECK_PARALLELISM = 4

/** How long a failed terminal or tmux check waits for a running probe of the same host to finish. */
private const val PROBE_ORDER_WAIT_MS = 5_000L

/** Waits before the second and third try of a forwarded alert the server did not take. */
private val ALERT_FORWARD_RETRY_DELAYS_MS = listOf(5_000L, 30_000L)

/** Notification channel for the low-battery saver engaging. */
private const val BATTERY_SAVER_CHANNEL_ID = "battery_saver"

/**
 * Shortest passphrase a sensitive backup may be encrypted with.
 *
 * Public because the dialog that collects one has to advertise and enforce the *same* number. It
 * did not: the field was labelled "min 8 chars", its confirm button was gated on eight, and the
 * export then refused anything under twelve — after the document picker had already created the
 * file, so the user was left holding a 0-byte "backup" and an error. One constant, three call
 * sites, is what stops that recurring.
 */
const val BACKUP_PASSPHRASE_MIN_LENGTH = 12

/** Cap on the live action panel text: long-running streams keep only the most recent output. */
private const val ACTION_STREAM_MAX_CHARS = 200_000

/** Hard editor safety limit. Reads above it fail explicitly instead of silently truncating YAML. */
private const val COMPOSE_EDITOR_MAX_CHARS = 5_000_000

/** Longest edge of a decoded image preview: bounded memory and under the GPU texture limit. */
private const val IMAGE_PREVIEW_MAX_DIMENSION = 4096

/** How long a pane's `#{alternate_on}` answer stays fresh for touch-scroll routing. */
private const val PANE_ALT_CACHE_MS = 2_500L

/** Cap per host for Fleet Broadcast output; long-running commands keep the latest tail only. */
internal const val BROADCAST_OUTPUT_MAX_CHARS = 120_000

/** [AppViewModel.terminalConnectError]'s key for a failed connect that is no saved host's. */
private const val APP_WIDE_ERROR = Int.MIN_VALUE

/** Hosts a broadcast talks to at once, whatever the batch size. */
private const val BROADCAST_PARALLEL = 6

/** Rolling-run batch sizes Fleet offers; 0 runs every host at once. */
internal val BROADCAST_BATCH_SIZES = listOf(0, 1, 2, 5, 10)

/**
 * [hosts] in the batches a rolling run starts one after another, in the order given; one batch
 * when [batchSize] is 0 or covers them all.
 */
internal fun <T> broadcastBatches(hosts: List<T>, batchSize: Int): List<List<T>> =
    if (batchSize <= 0 || batchSize >= hosts.size) listOf(hosts) else hosts.chunked(batchSize)

/** The share of a rolling run's hosts that may fail before it stops: none, or one of these percentages. */
internal val BROADCAST_FAILURE_PERCENTS = listOf(0, 10, 25, 50)

/**
 * Whether [failed] of a run's [total] hosts is more than [percent] allows: any failure at 0,
 * otherwise more than that share of all the run's hosts. Ansible's max_fail_percentage counts each
 * batch; this counts the whole run, so it still means something one host at a time.
 */
internal fun broadcastFailuresExceed(failed: Int, total: Int, percent: Int): Boolean =
    if (percent <= 0) failed > 0 else failed * 100L > percent.toLong() * total

/** How many of a sudo run's hosts its confirmation names before "…". */
private const val SUDO_NAMED_HOSTS = 3

/** Default hard stop for one Fleet Broadcast run. */
private const val BROADCAST_TIMEOUT_MS = 10 * 60 * 1000L
/** How often a tmux broadcast host whose connection dropped is tried again, and for how long. */
private const val BROADCAST_RECONNECT_EVERY_MS = 15_000L
private const val BROADCAST_RECONNECT_FOR_MS = 30 * 60 * 1000L

/**
 * A preset is safe to omit from backup only when every persisted field still matches its canonical
 * row. Comparing only the command loses user changes such as a rename, visibility, or target OS.
 */
internal fun isPristinePresetScript(
    script: QuickScriptEntity,
    presets: List<QuickScriptEntity>,
): Boolean = presets.any { preset ->
    preset.presetKey != null &&
        script.presetKey == preset.presetKey &&
        script.copy(id = 0) == preset.copy(id = 0)
}

/** Alert window/enabled edits are customizations just as threshold and severity edits are. */
internal fun isPristinePresetRule(
    rule: AlertRuleEntity,
    presets: List<AlertRuleEntity>,
): Boolean = presets.any { preset ->
    preset.presetKey != null &&
        rule.presetKey == preset.presetKey &&
        rule.copy(id = 0) == preset.copy(id = 0)
}

/** Canonical fleet-wide alert defaults. Keep this list stable so preset ownership remains exact. */
internal val DEFAULT_ALERT_RULE_PRESETS: List<AlertRuleEntity> = listOf(
    AlertRuleEntity(serverId = 0, metricName = "CPU Usage", thresholdValue = 90f, severity = "CRITICAL", presetKey = "alert.cpu"),
    AlertRuleEntity(serverId = 0, metricName = "Memory Usage", thresholdValue = 90f, severity = "CRITICAL", presetKey = "alert.memory"),
    AlertRuleEntity(serverId = 0, metricName = "Disk Usage", thresholdValue = 90f, severity = "WARNING", presetKey = "alert.disk"),
    AlertRuleEntity(serverId = 0, metricName = "Latency", thresholdValue = 250f, severity = "WARNING", presetKey = "alert.latency"),
    AlertRuleEntity(serverId = 0, metricName = "Temperature", thresholdValue = 80f, severity = "WARNING", presetKey = "alert.temperature"),
)

private const val TERMINAL_INPUT_CHUNK_BYTES = 4096
private const val TERMINAL_INPUT_QUEUE_MAX_BYTES = 4 * 1024 * 1024
private const val CONTROL_PENDING_INPUT_MAX_BYTES = 1024 * 1024

/** Whether editing a rule invalidates its currently firing incident and breach timer. */
internal fun alertRuleEvaluationChanged(previous: AlertRuleEntity, next: AlertRuleEntity): Boolean =
    previous.serverId != next.serverId ||
        previous.metricName != next.metricName ||
        previous.mountPoint != next.mountPoint ||
        previous.thresholdValue != next.thresholdValue ||
        previous.severity != next.severity ||
        previous.triggerWindow != next.triggerWindow ||
        previous.enabled != next.enabled ||
        previous.target != next.target ||
        previous.secret != next.secret

/** Trusted Android system executables; never resolve process commands through an inherited PATH. */
internal val ANDROID_TRACEROUTE_BINARIES = listOf(
    "/system/bin/traceroute",
    "/system/xbin/traceroute",
)

/**
 * Network Tools subtab indices. Named because several surfaces now jump straight to a tool with a
 * target already loaded (the Host Scan action sheet, pull-to-refresh, launcher shortcuts), and bare
 * literals in those call sites made the tab order impossible to change safely.
 */
internal object NetworkTab {
    const val HOST_SCAN = 0
    const val WAKE_ON_LAN = 1
    const val PING = 2
    const val TRACEROUTE = 3
    const val PORT_SCAN = 4
    const val DNS_LOOKUP = 5
    const val WHOIS = 6
}

private const val BACKUP_SCHEMA_VERSION = 5
internal const val BACKUP_MAX_INPUT_CHARS = 20 * 1024 * 1024
private const val BACKUP_MAX_CIPHERTEXT_BYTES = 12 * 1024 * 1024
private const val BACKUP_MAX_PLAIN_BYTES = 32 * 1024 * 1024
private const val BACKUP_MAX_COLLECTION_ITEMS = 50_000
private const val BACKUP_MAX_JSON_DEPTH = 24
private const val BACKUP_MAX_FIELD_CHARS = 1024 * 1024
private const val BACKUP_MAX_KEY_CHARS = 256
private const val BACKUP_MIN_KDF_ITERATIONS = 100_000
private const val BACKUP_MAX_KDF_ITERATIONS = 1_000_000

internal fun validateBackupCryptoParameters(
    iterations: Int,
    saltSize: Int,
    ivSize: Int,
    ciphertextSize: Int,
    maxCiphertextBytes: Int = BACKUP_MAX_CIPHERTEXT_BYTES,
) {
    require(iterations in BACKUP_MIN_KDF_ITERATIONS..BACKUP_MAX_KDF_ITERATIONS) {
        "Backup KDF work factor is outside the supported safety range."
    }
    require(saltSize == 16) { "Invalid backup salt length." }
    require(ivSize == 12) { "Invalid backup IV length." }
    require(ciphertextSize in 16..maxCiphertextBytes) { "Invalid backup ciphertext length." }
}

internal fun gunzipBackupBounded(
    bytes: ByteArray,
    maxPlainBytes: Int = BACKUP_MAX_PLAIN_BYTES,
    maxCompressedBytes: Int = BACKUP_MAX_CIPHERTEXT_BYTES,
    maxExpansionRatio: Long = 200L,
): ByteArray {
    require(bytes.size <= maxCompressedBytes) { "Compressed backup is too large." }
    val ratioLimit = (bytes.size.toLong() * maxExpansionRatio)
        .coerceAtLeast(minOf(1024L * 1024L, maxPlainBytes.toLong()))
        .coerceAtMost(maxPlainBytes.toLong())
    val output = ByteArrayOutputStream(minOf(ratioLimit.toInt(), 64 * 1024))
    java.util.zip.GZIPInputStream(bytes.inputStream()).use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= ratioLimit && total <= maxPlainBytes) {
                "Backup expands beyond the safe restore limit."
            }
            output.write(buffer, 0, count)
        }
    }
    return output.toByteArray()
}

/**
 * Why a restore would refuse this export, or null when it reads it: the limits
 * [validateBackupCryptoParameters] and [gunzipBackupBounded] apply, checked before the file is
 * written. [payload] is what is written: [json] itself, or its encrypted envelope.
 */
internal fun backupTooLargeToRestore(
    json: String,
    payload: String,
    encrypted: Boolean,
    maxInputChars: Int = BACKUP_MAX_INPUT_CHARS,
    maxPlainBytes: Int = BACKUP_MAX_PLAIN_BYTES,
    maxCiphertextBytes: Int = BACKUP_MAX_CIPHERTEXT_BYTES,
): String? {
    val plainBytes = json.toByteArray(Charsets.UTF_8).size.toLong()
    // Base64 holds 3 bytes in every 4 characters.
    val ciphertextBytes = if (encrypted) org.json.JSONObject(payload).getString("data").length / 4 * 3L else 0L
    val (size, limit) = when {
        payload.length > maxInputChars -> payload.length.toLong() to maxInputChars.toLong()
        encrypted && plainBytes > maxPlainBytes -> plainBytes to maxPlainBytes.toLong()
        encrypted && ciphertextBytes > maxCiphertextBytes -> ciphertextBytes to maxCiphertextBytes.toLong()
        else -> return null
    }
    fun mb(bytes: Long) = String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
    return "This backup would be ${mb(size)}, more than a restore can read (${mb(limit)}), so it was not saved. " +
        "Untick Monitoring history or Fleet history, then export again."
}

internal fun validateBackupJsonNesting(text: String, maxDepth: Int = BACKUP_MAX_JSON_DEPTH) {
    var depth = 0
    var inString = false
    var escaped = false
    for (character in text) {
        if (inString) {
            when {
                escaped -> escaped = false
                character == '\\' -> escaped = true
                character == '"' -> inString = false
            }
        } else {
            when (character) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    require(depth <= maxDepth) { "Backup JSON is nested too deeply." }
                }
                '}', ']' -> depth--
            }
            require(depth >= 0) { "Backup JSON structure is malformed." }
        }
    }
    require(!inString && depth == 0) { "Backup JSON structure is incomplete." }
}

/** Cap on the SFTP transfer log; finished entries beyond this are dropped, in-flight ones never. */
private const val SFTP_TRANSFER_LOG_MAX = 50

/** Sentinel message for user-cancelled transfers; the Transfers tab renders it as its own state. */
const val TRANSFER_CANCELLED_MESSAGE = "Cancelled"

/** Cap on recursive SFTP search hits so a broad pattern can't flood the UI. */
private const val SFTP_SEARCH_MAX_HITS = 200

/** How often saved network-share availability is refreshed while the app is alive. */
private const val NETWORK_SHARE_PROBE_INTERVAL_MS = 60_000L

// Auto-reconnect backoff for dropped interactive sessions: 1s, 2s, 4s… capped at 30s, up to N tries.
// Slow Wi-Fi -> mobile handoffs can take well over a minute before the OS has a usable route again.
private const val RECONNECT_BASE_DELAY_MS = 1_000L
/** Tries a host's ping pop-up sends, as Tools → Ping does by default. */
/** A ping's count until the user picks one: today's 4 tries. */
internal const val DEFAULT_PING_COUNT = 4

/** The most tries a ping the user runs takes; 0 pings until stopped. */
internal const val MAX_INTERACTIVE_PING_COUNT = 9_999

private const val TOOL_PING_COUNT_KEY = "ping_count_tools"
private const val HOST_PING_COUNT_KEY = "ping_count_host"
private const val HOST_SCAN_PINGS_KEY = "host_scan_pings"
private const val HOST_SCAN_SNMP_KEY = "host_scan_snmp"
private const val HOST_SCAN_PORTS_KEY = "host_scan_ports"
private const val HOST_SORT_DIRECTION_KEY = "host_sort_direction"
private const val TERM_SESSION_SCOPE_KEY = "term_session_scope"

/** Orders for Monitor → Processes. Disk and GPU apply only when the host reports them. */
enum class ProcessSort { Cpu, Mem, Disk, Gpu }

/** [list] busiest first by [sort]; processes without a reading sort last. */
internal fun sortProcesses(list: List<SimProcess>, sort: ProcessSort): List<SimProcess> = when (sort) {
    ProcessSort.Cpu -> list.sortedByDescending { it.cpu }
    ProcessSort.Mem -> list.sortedByDescending { it.mem }
    ProcessSort.Disk -> list.sortedByDescending { it.disk?.totalBytesPerSecond ?: -1L }
    ProcessSort.Gpu -> list.sortedByDescending { it.gpu ?: -1f }
}

/** A device-side check the Hosts tab can run against a host. */
enum class HostCheck { Ping, Traceroute }

/**
 * Orders for the Hosts list, each also offered the other way round ([SortDirection]). Ties keep
 * the name order the list is loaded in.
 */
enum class HostSort(val settingValue: String) {
    Name("name"),
    Status("status"),
    Health("health"),
    Latency("latency"),
    Cpu("cpu"),
    Memory("memory");

    companion object {
        fun fromSetting(value: String?): HostSort = entries.firstOrNull { it.settingValue == value } ?: Name
    }
}

/** One entry of the Hosts sort menu: an order and its direction. */
data class HostOrder(val sort: HostSort, val direction: SortDirection) {
    companion object {
        /** The menu's entries: each order its own way first, then the other way. */
        val ALL: List<HostOrder> = HostSort.entries.flatMap { sort -> SortDirection.entries.map { HostOrder(sort, it) } }
    }
}

/** The notification of [ruleId]'s alert on [serverId]: posted, updated and cleared under this id. */
internal fun alertNotificationId(ruleId: Int, serverId: Int) = "alert_${ruleId}_$serverId".hashCode()

/**
 * [hosts] (loaded by name) in [sort] order, [direction] which way. Each order's own way
 * ([SortDirection.Natural]) is the one it always had: Name A to Z; Status online hosts first, then
 * those being checked, then offline ones; Health the lowest scores first, so hosts needing attention
 * lead; Latency fastest first; CPU and memory use highest first, from the reading each host's card
 * shows ([live]). [SortDirection.Reversed] turns each round. Hosts without a reading for the order
 * (no health score, not online for latency, no CPU or memory reading: offline, not checked yet, or
 * behind a tunnel that is down) come last either way.
 */
internal fun sortHosts(
    hosts: List<ServerEntity>,
    sort: HostSort,
    health: (ServerEntity) -> Int,
    live: (ServerEntity) -> HostMetrics?,
    direction: SortDirection = SortDirection.Natural,
): List<ServerEntity> =
    when (sort) {
        HostSort.Name -> if (direction == SortDirection.Reversed) hosts.asReversed() else hosts
        HostSort.Status -> hosts.sortedByReading(direction, highestFirst = false) {
            when (it.status) {
                "online" -> 0.0
                "connecting" -> 1.0
                else -> 2.0
            }
        }
        HostSort.Health -> hosts.sortedByReading(direction, highestFirst = false) { health(it).takeIf { score -> score >= 0 }?.toDouble() }
        HostSort.Latency -> hosts.sortedByReading(direction, highestFirst = false) { host -> host.lastLatency.takeIf { host.status == "online" }?.toDouble() }
        HostSort.Cpu -> hosts.sortedByReading(direction, highestFirst = true) { live(it)?.cpuPercent?.toDouble() }
        HostSort.Memory -> hosts.sortedByReading(direction, highestFirst = true) { host ->
            live(host)?.takeIf { it.memTotalBytes > 0 }?.memPercent?.toDouble()
        }
    }

/**
 * An OpenSSH command line reaching [srv] as [username], through its jump host or proxy when it has
 * one, for pasting into a terminal elsewhere. Carries no secrets.
 */
internal fun sshCommandFor(srv: ServerEntity, username: String): String {
    fun hostPort(host: String, port: Int) =
        if (port > 0 && port != 22) "${if (':' in host) "[$host]" else host}:$port" else host
    val parts = mutableListOf("ssh")
    when (srv.proxyType) {
        "ssh" -> if (srv.proxyHost.isNotBlank()) {
            parts += "-J"
            parts += (if (srv.proxyUser.isNotBlank()) "${srv.proxyUser}@" else "") + hostPort(srv.proxyHost, srv.proxyPort)
        }
        "socks5" -> if (srv.proxyHost.isNotBlank()) {
            parts += "-o"
            parts += "'ProxyCommand=nc -X 5 -x ${hostPort(srv.proxyHost, srv.proxyPort)} %h %p'"
        }
        "http" -> if (srv.proxyHost.isNotBlank()) {
            parts += "-o"
            parts += "'ProxyCommand=nc -X connect -x ${hostPort(srv.proxyHost, srv.proxyPort)} %h %p'"
        }
    }
    if (srv.port != 22) {
        parts += "-p"
        parts += srv.port.toString()
    }
    parts += "$username@${srv.host}"
    return parts.joinToString(" ")
}

data class HostCheckRequest(val server: ServerEntity, val kind: HostCheck)

/** Monitor's sub-tabs in the order shown. [AppViewModel.activeMonitorTab] indexes this list. */
enum class MonitorTab(val label: String) {
    Overview("Overview"),
    Specs("Specs"),
    Processes("Processes"),
    Services("Services"),
    Logs("Logs"),
    Scripts("Scripts"),
    Cron("CRON"),
}

/** What the specs screens show for one host: the last read, and whether another is under way. */
data class SystemSpecsState(
    val specs: SystemSpecs? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** The last read used sudo, so a refresh does too. */
    val elevated: Boolean = false,
)
private const val RECONNECT_MAX_DELAY_MS = 30_000L
private const val RECONNECT_MAX_ATTEMPTS = 12

/** Why a dropped terminal stopped reconnecting: its host wants an answer only the user can give. */
internal const val TERMINAL_NEEDS_INTERACTIVE_AUTH =
    "Connection lost. This host asks a sign-in question, such as a verification code: tap Retry to answer it."

/** Why a dropped terminal stopped reconnecting: its key is on a security key nobody was there to touch. */
internal const val TERMINAL_NEEDS_SECURITY_KEY =
    "Connection lost. This host signs in with a security key: tap Retry, then touch the key."

/**
 * How many dead-but-retryable sessions to keep around. Enough that a couple of simultaneous drops
 * (say both panes of a split) stay recoverable, few enough that they cannot accumulate unboundedly.
 */
private const val MAX_RETAINED_DEAD_SESSIONS = 3

/**
 * Decide whether a closed shell session was a CLEAN exit (the remote shell ran `exit`, so the
 * session should be torn down) versus an unexpected transport loss (network change/drop, so the
 * session should auto-reconnect instead).
 *
 * Any real, non-negative exit status counts as clean: the remote shell exited deliberately, whether
 * with `0` (`exit`) or non-zero (`exit 1`, a failed last command, etc.). A network drop leaves the
 * status as `-1` or `null` (the transport died before any `exit-status` message arrived), and must
 * NOT be mistaken for a clean exit — otherwise a momentary network change would silently kill the
 * terminal (and its tmux session) instead of reconnecting. Pulled out as a pure function so this
 * exact rule is unit-tested and can't regress.
 */
internal fun isCleanShellExit(exitStatus: Int?): Boolean = exitStatus != null && exitStatus >= 0

/**
 * Accept only an exact tmux presence answer. Transport failures can contain arbitrary text (even a
 * trailing "no") and must never be mistaken for proof that a recovery session disappeared.
 */
internal fun parseRemoteTmuxSessionPresence(raw: String): Boolean? = when (raw.trim()) {
    "yes" -> true
    "no" -> false
    else -> null
}

/**
 * A shell can report its remote EOF/exit status just before the output collector gets back to the
 * main thread and removes its [ShellSession]. During that short window [ShellSession.isConnected]
 * is stale. Navigation must not offer to disconnect/background that already-finished shell, or a
 * split view with one remaining host produces a second, bogus confirmation dialog.
 */
internal fun isLiveTerminalForNavigation(
    isConnected: Boolean,
    remoteExited: Boolean,
    exitStatus: Int?,
): Boolean = isConnected && !remoteExited && !isCleanShellExit(exitStatus)

internal data class TerminalNavigationCandidate(
    val id: String,
    val isConnected: Boolean,
    val reconnecting: Boolean,
    val userClosed: Boolean,
    val remoteExited: Boolean,
    val exitStatus: Int?,
)

internal enum class TerminalLeaveAction { DISCONNECT, LEAVE_RESUMABLE, SEND_TO_BACKGROUND }

/** One mixed split decision maps independently to the correct lifecycle action for each pane. */
internal fun terminalLeaveAction(persistent: Boolean, disconnect: Boolean): TerminalLeaveAction = when {
    disconnect -> TerminalLeaveAction.DISCONNECT
    persistent -> TerminalLeaveAction.LEAVE_RESUMABLE
    else -> TerminalLeaveAction.SEND_TO_BACKGROUND
}

/**
 * Return the foreground terminal ids that need one decision before navigation completes.
 * Background sessions are intentionally absent: only ids currently attached to the single pane or
 * either split pane are supplied. The result is stable, pane ordered, and de-duplicated so corrupt
 * or transitional pane references can never produce repeated confirmation work.
 */
internal fun terminalNavigationSessionIds(
    attachedIds: List<String?>,
    candidates: List<TerminalNavigationCandidate>,
): List<String> {
    val byId = candidates.associateBy { it.id }
    return attachedIds.filterNotNull().distinct().filter { id ->
        val session = byId[id] ?: return@filter false
        !session.userClosed &&
            !session.remoteExited &&
            !isCleanShellExit(session.exitStatus) &&
            (session.isConnected || session.reconnecting)
    }
}

/** What a restored host points at when its VPN tunnel was not in the backup: it connects nowhere until fixed. */
internal const val MISSING_TUNNEL_ID = -1

enum class Screen {
    Servers,
    Fleet,
    Monitor,
    Shell,
    SFTP,
    Infra,
    Tools,
    Alerts,
    QuickScripts,
    Network,
    AuthKeys,
    Backup,
    HealthScoring,
    Settings,
    About,
    Automation,
    Mcp,
    VpnTunnels,
    Proxmox,
    Snmp,
}

/** A one-shot action received from a notification, launcher shortcut, or home-screen widget. */
sealed interface ExternalLaunchRequest {
    data class ResumeSession(val sessionId: String) : ExternalLaunchRequest
    data class ConnectServer(val serverId: Int) : ExternalLaunchRequest
    data class OpenSplit(val firstServerId: Int, val secondServerId: Int) : ExternalLaunchRequest
    data class OpenShare(val shareId: Int) : ExternalLaunchRequest
    data object AddServer : ExternalLaunchRequest
    data object OpenSftp : ExternalLaunchRequest
    data object OpenTransfers : ExternalLaunchRequest
    data object OpenNetworkTools : ExternalLaunchRequest
    data object OpenFleet : ExternalLaunchRequest
    /** A schedule that could not run, from its notification. */
    data object OpenFleetSchedules : ExternalLaunchRequest
    /** A runbook an alert could not run, from its notification. */
    data object OpenAlerts : ExternalLaunchRequest
    /** A run another app or an AI assistant started, from its notification. */
    data class OpenFleetRun(val runKey: String) : ExternalLaunchRequest
    data object OpenInfra : ExternalLaunchRequest
    data object OpenBackup : ExternalLaunchRequest
    /** An alert's "Run" action: its rule's runbook on that host, after the usual confirmation. */
    data class OpenRunbook(val ruleId: Int, val serverId: Int) : ExternalLaunchRequest
    /** An `ssh://` link, text or files another app handed over; each opens a screen and waits. */
    data class FromApp(val incoming: com.jetsetslow.omniterm.incoming.Incoming) : ExternalLaunchRequest
}

/** [request], a host's sign-in questions, waiting in [AppViewModel.pendingInteractiveAuth] for the user's answers. */
class PendingInteractiveAuth(val hostName: String, val request: InteractiveAuthRequest) {
    internal val reply = CompletableDeferred<List<String>?>()
}

/** What a security key is wanted for: signing in to a saved host, or making a new SSH key. */
sealed interface SecurityKeyJob {
    data class SignIn(val hostName: String, val destination: String) : SecurityKeyJob

    /** A program on [hostName] asks through agent forwarding, signing in somewhere else [signingInAs] that user. */
    data class Forwarded(val hostName: String, val signingInAs: String?) : SecurityKeyJob
    data class Create(val alias: String, val type: SkKeyType) : SecurityKeyJob
}

/**
 * [job] waiting in [AppViewModel.pendingSecurityKey] for the user's security key; [SecurityKeyDialog]
 * finds the key over USB or NFC and runs [work] on it.
 */
class PendingSecurityKey(
    val job: SecurityKeyJob,
    /** Ask for the PIN before the first try: the key always wants it. */
    val pinUpFront: Boolean,
    internal val work: (Ctap2Session, CharArray?, CommandState) -> Any,
) {
    internal val reply = CompletableDeferred<Any?>()
}

sealed interface SshConnectionPhase {
    val label: String

    data object Connecting : SshConnectionPhase { override val label = "Connecting…" }
    data object Resolving : SshConnectionPhase { override val label = "Resolving target…" }
    data object AuthenticatingBastion : SshConnectionPhase { override val label = "Authenticating bastion…" }
    data object AuthenticatingTarget : SshConnectionPhase { override val label = "Authenticating target…" }
    data object OpeningChannel : SshConnectionPhase { override val label = "Opening channel…" }
}

sealed interface SshConnectionFailure {
    val userMessage: String

    data object Authentication : SshConnectionFailure {
        override val userMessage = "Authentication failed (bad key or password)"
    }
    data object Refused : SshConnectionFailure {
        override val userMessage = "Connection refused — the server isn't accepting SSH yet (it may still be booting). Try again in a moment."
    }
    data object Timeout : SshConnectionFailure {
        override val userMessage = "Connection timed out — the host didn't respond. Check it's powered on and reachable."
    }
    data object HostNotFound : SshConnectionFailure {
        override val userMessage = "Host not found — check the hostname or IP address."
    }
    data object NetworkUnreachable : SshConnectionFailure {
        override val userMessage = "Network unreachable — the host can't be reached from this network."
    }
    data object Dropped : SshConnectionFailure {
        // OpenSSH 9.8+ also drops new connections for a while after repeated failed sign-ins.
        override val userMessage = "Connection dropped during handshake — the server may not be ready yet, or it is briefly " +
            "turning this device away after failed sign-ins. Try again in a moment."
    }
    data object HostKeyVerification : SshConnectionFailure {
        override val userMessage = "Host key verification failed."
    }
    /**
     * The host's tunnel carries nothing now (it could not start, is not signed in, or is gone), so
     * the host was not tried at all: it is offline because of the tunnel. [userMessage] is the
     * tunnel's own reason, which names it and says what to fix.
     */
    data class TunnelDown(override val userMessage: String) : SshConnectionFailure
    data class Unknown(override val userMessage: String) : SshConnectionFailure
}

sealed interface TerminalConnectionState {
    data object Idle : TerminalConnectionState
    data class Connecting(val phase: SshConnectionPhase) : TerminalConnectionState
    data class Connected(val sessionId: String) : TerminalConnectionState
    data class Failed(val failure: SshConnectionFailure) : TerminalConnectionState
}

internal fun classifySshConnectionFailure(raw: String): SshConnectionFailure {
    val msg = raw.removePrefix("SSH Error:").trim()
    fun has(vararg needles: String) = needles.any { msg.contains(it, ignoreCase = true) }
    return when {
        // First: a tunnel's reason can itself say "timed out" or "refused", about the tunnel.
        TunnelManager.isTunnelDown(msg) -> SshConnectionFailure.TunnelDown(msg)
        has("Auth fail", "auth cancel", "USERAUTH fail") -> SshConnectionFailure.Authentication
        has("Connection refused") -> SshConnectionFailure.Refused
        has("timed out", "timeout", "socket is not established", "connection timed") -> SshConnectionFailure.Timeout
        has("UnknownHost", "Name or service not known", "nodename nor servname", "No address associated") ->
            SshConnectionFailure.HostNotFound
        has("Network is unreachable", "No route to host") -> SshConnectionFailure.NetworkUnreachable
        has("Connection reset", "Broken pipe", "connection closed by", "connection is closed by") -> SshConnectionFailure.Dropped
        has("reject HostKey", "HostKey has been changed") -> SshConnectionFailure.HostKeyVerification
        msg.isBlank() -> SshConnectionFailure.Unknown("Connection failed — the host didn't respond as expected.")
        else -> SshConnectionFailure.Unknown(msg)
    }
}

/**
 * Only failures that prove the target address or SSH listener could not be reached should make a
 * host offline. Authentication, host-key, protocol, and server-side disconnect failures all prove
 * that an SSH endpoint answered; presenting those hosts as "unreachable" hides the useful error and
 * can incorrectly prevent a user from trying a client that supports a different negotiation path.
 */
internal fun sshFailureProvesEndpointUnreachable(failure: SshConnectionFailure): Boolean = when (failure) {
    SshConnectionFailure.Refused,
    SshConnectionFailure.Timeout,
    SshConnectionFailure.HostNotFound,
    SshConnectionFailure.NetworkUnreachable,
    is SshConnectionFailure.TunnelDown -> true
    SshConnectionFailure.Authentication,
    SshConnectionFailure.Dropped,
    SshConnectionFailure.HostKeyVerification,
    is SshConnectionFailure.Unknown -> false
}

/** Live interactive SSH evidence is stronger than any second connection's probe failure. */
internal fun sshFailureShouldMarkHostOffline(
    failure: SshConnectionFailure,
    hasLiveSshSession: Boolean,
): Boolean = !hasLiveSshSession && sshFailureProvesEndpointUnreachable(failure)

/**
 * A target behind any configured proxy/jump host must not be judged by a direct socket probe. Nor
 * may one that goes through a VPN tunnel ([tunnelId]) be probed directly at all: such a host is never
 * dialled directly, and its address may be private or another machine on the phone's network.
 */
internal fun shouldProbeSshPortDirectly(proxyType: String, tunnelId: Int? = null): Boolean =
    tunnelId == null && proxyType.equals("none", ignoreCase = true)

internal fun classifySshConnectionPhase(raw: String, viaJumpHost: Boolean): SshConnectionPhase = when {
    raw.contains("resolv", ignoreCase = true) -> SshConnectionPhase.Resolving
    raw.contains("bastion", ignoreCase = true) || raw.contains("jump host", ignoreCase = true) ->
        SshConnectionPhase.AuthenticatingBastion
    raw.contains("target", ignoreCase = true) || raw.contains("authenticat", ignoreCase = true) ->
        SshConnectionPhase.AuthenticatingTarget
    raw.contains("channel", ignoreCase = true) -> SshConnectionPhase.OpeningChannel
    viaJumpHost && raw.contains("handshak", ignoreCase = true) -> SshConnectionPhase.AuthenticatingTarget
    else -> SshConnectionPhase.Connecting
}

/** Non-printable keys the terminal key-bar / hardware keyboard can send. */
enum class TermKey {
    ENTER, BACKSPACE, TAB, ESC,
    UP, DOWN, LEFT, RIGHT,
    HOME, END, INSERT, DELETE, PAGE_UP, PAGE_DOWN,
    F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12
}

/** Input policy shared by terminal UI implementations, including a future iOS presentation. */
internal fun terminalKeyAllowedInReadOnly(key: TermKey): Boolean =
    key == TermKey.PAGE_UP || key == TermKey.PAGE_DOWN

internal enum class TerminalClipboardPasteAction { EMPTY, BLOCKED_READ_ONLY, SEND, CONFIRM }

/** A paste longer than this many characters (Unicode code points) asks first. */
internal const val TERMINAL_PASTE_CONFIRM_CHARACTERS = 100

/**
 * Whether a paste waits for the user's answer before any of it is sent. The one rule for every way
 * text is pasted into a terminal: the Paste from clipboard button, a keyboard's clipboard or Paste,
 * a hardware keyboard's paste, and typing to several terminals.
 *
 * A line break presses Enter, and a shell without bracketed paste (sh, dash, BusyBox, older bash)
 * runs each line the moment it arrives, so a paste with one asks at any length. A short paste of one
 * line only lands on the command line, where nothing runs until the user presses Enter. One Enter on
 * its own is the keyboard's Enter key, not a paste.
 */
internal fun terminalPasteNeedsConfirmation(
    text: String,
    confirmThreshold: Int = TERMINAL_PASTE_CONFIRM_CHARACTERS,
): Boolean = text.codePointCount(0, text.length) > confirmThreshold ||
    (!isSingleTerminalEnter(text) && text.any { it == '\n' || it == '\r' })

/** Policy shared by the explicit terminal paste button and its unit tests. */
internal fun terminalClipboardPasteAction(
    text: String?,
    readOnly: Boolean,
    confirmThreshold: Int = TERMINAL_PASTE_CONFIRM_CHARACTERS,
): TerminalClipboardPasteAction = when {
    readOnly -> TerminalClipboardPasteAction.BLOCKED_READ_ONLY
    text.isNullOrEmpty() -> TerminalClipboardPasteAction.EMPTY
    terminalPasteNeedsConfirmation(text, confirmThreshold) -> TerminalClipboardPasteAction.CONFIRM
    else -> TerminalClipboardPasteAction.SEND
}

/** A tmux history capture is safe to adopt only into the exact grid generation it observed. */
internal fun terminalGeometryMatches(
    capturedCols: Int,
    capturedRows: Int,
    capturedGeneration: Long,
    currentCols: Int,
    currentRows: Int,
    currentGeneration: Long,
): Boolean = capturedCols == currentCols &&
    capturedRows == currentRows &&
    capturedGeneration == currentGeneration

enum class SftpTransferStatus { InProgress, Success, Failure }

enum class SftpSortOption(val label: String) {
    NameAsc("Name A-Z"),
    NameDesc("Name Z-A"),
    ModifiedAsc("Modified oldest"),
    ModifiedDesc("Modified newest"),
    SizeAsc("Size smallest"),
    SizeDesc("Size largest"),
    TypeFoldersFirst("Folders first"),
    TypeFilesFirst("Files first"),
}

data class SftpTransferItem(
    val id: String = UUID.randomUUID().toString(),
    val serverId: Int,
    val serverName: String,
    val direction: String,
    val name: String,
    val remotePath: String,
    val status: SftpTransferStatus = SftpTransferStatus.InProgress,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val message: String = "",
    val startedAtMs: Long = System.currentTimeMillis(),
    val speedKbps: Float = 0f,
    val etaSeconds: Int = -1,
    val retryable: Boolean = false,
    val sourceUri: String? = null,
)

data class NetworkShareScanHit(
    val address: String,
    val protocol: String,
    val port: Int,
    val label: String = "$protocol on $address:$port",
    val sharePath: String = "",
)

/**
 * The first three octets of [input] (`192.168.1.0/24`, `192.168.1.20` or `192.168.1`), or null when
 * it is not an IPv4 address or subnet, such as a host name.
 */
internal fun scanPrefixOf(input: String): String? {
    val octets = input.trim().substringBefore('/').split('.').filter { it.isNotBlank() }
    if (octets.size < 3) return null
    val prefix = octets.take(3)
    return if (prefix.all { it.toIntOrNull() in 0..255 }) prefix.joinToString(".") else null
}

/**
 * Windows-style rollup of the transfers currently in flight: how many files, how many bytes done
 * of the known total, and the combined throughput. [totalBytes] counts only rows whose size is
 * known, so a WebDAV upload with no Content-Length doesn't zero out the aggregate bar.
 */
data class TransferAggregate(
    val activeFiles: Int,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val speedKbps: Float,
) {
    val hasKnownTotal: Boolean get() = totalBytes > 0
    val fraction: Float get() = if (totalBytes > 0) (bytesTransferred.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    val etaSeconds: Int
        get() {
            val remaining = totalBytes - bytesTransferred
            return if (speedKbps > 0f && remaining > 0) (remaining / (speedKbps * 1024f)).toInt() else -1
        }
}

/**
 * One file staged on the cross-endpoint clipboard. Exactly one of [serverId] (an SSH host from
 * the SFTP tab) or [shareId] (a saved network share) identifies where the file lives, so a paste
 * can re-open the right connection even after the user navigates elsewhere.
 */
data class RemoteFileRef(
    val serverId: Int? = null,
    val shareId: Int? = null,
    val sourceLabel: String,
    val dir: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long = 0L,
)

/**
 * A broadcast host's state, with the word its card shows. Reconnecting and Detached are tmux runs
 * whose connection dropped (still trying, and stopped trying); NeedsTmux is a host without tmux,
 * waiting for the user. Waiting is a rolling run's host whose batch has not started; NotRun is one
 * that never started because an earlier host failed, or the run was stopped or timed out.
 */
enum class BroadcastStatus(@StringRes val label: Int) {
    Running(R.string.broadcast_status_running),
    Success(R.string.broadcast_status_success),
    Failure(R.string.broadcast_status_failure),
    Reconnecting(R.string.broadcast_status_reconnecting),
    Detached(R.string.broadcast_status_detached),
    NeedsTmux(R.string.broadcast_status_needs_tmux),
    Waiting(R.string.broadcast_status_waiting),
    NotRun(R.string.broadcast_status_not_run),
}

/** How Broadcast picks its hosts: one by one, by group, or by tag ([FleetTargets]). */
enum class FleetTargetMode { Servers, Groups, Tags }

data class BroadcastResultItem(
    val serverId: Int,
    val serverName: String,
    val output: String = "",
    val status: BroadcastStatus = BroadcastStatus.Running,
    val truncated: Boolean = false,
    /** Why the host ended as it did, or what it is waiting for, shown under its output. */
    val note: String? = null,
    /** The tmux run this host's command is in, when Broadcast ran it in tmux. */
    val tmuxRunId: String? = null,
    /** Which of the run's attempts on this host this is: a retry is the next one ([FleetRetry]). */
    val attempt: Int = 1,
)

data class BackupSelection(
    val servers: Boolean = true,
    val sshKeys: Boolean = true,
    val credentialProfiles: Boolean = true,
    val scripts: Boolean = true,
    val alertRules: Boolean = true,
    val activeAlerts: Boolean = true,
    val alertHistory: Boolean = true,
    val wolTargets: Boolean = true,
    val networkShares: Boolean = true,
    val portForwards: Boolean = true,
    val settings: Boolean = true,
    // Opt-in (off by default): crash logs are device/build-specific diagnostics that can contain
    // sensitive details (hostnames, paths, command fragments), so they're never included unless the
    // user explicitly selects them — and when selected, [hasSensitiveData] forces encryption.
    val crashLogs: Boolean = false,
    // Fleet's run history, each host's output included.
    val fleetHistory: Boolean = true,
    // The hosts' monitoring history, averaged to fit (BackupHistory.monitoringStep).
    val monitoringHistory: Boolean = true,
    // The AI assistant's call log.
    val assistantLog: Boolean = true,
    // Automation grants and the AI assistant's settings, restored switched off (BackupAccess).
    val automation: Boolean = true,
) {
    companion object {
        /**
         * Nothing ticked. A partial selection is built from this with `copy`, so a section added
         * later starts unticked there instead of ticking itself and the hosts it needs.
         */
        val NONE = BackupSelection(
            servers = false, sshKeys = false, credentialProfiles = false, scripts = false,
            alertRules = false, activeAlerts = false, alertHistory = false, wolTargets = false,
            networkShares = false, portForwards = false, settings = false, crashLogs = false,
            fleetHistory = false, monitoringHistory = false, assistantLog = false, automation = false,
        )
    }
}

/**
 * Add the section-level dependencies required to restore referentially valid rows.
 *
 * Tunnels point at a saved server. Active alerts point at both a server and an alert rule. Keep
 * this normalization outside the UI as well: persisted selections and programmatic export callers
 * must not be able to create a backup whose selected child rows can never be restored.
 */
internal fun BackupSelection.withReferentialClosure(): BackupSelection = copy(
    servers = servers || portForwards || alertRules || activeAlerts || alertHistory || monitoringHistory || automation,
    alertRules = alertRules || activeAlerts,
    // A grant names its script and hosts.
    scripts = scripts || automation,
)

internal fun BackupSelection.withServersSelected(enabled: Boolean): BackupSelection =
    if (enabled) copy(servers = true)
    else copy(
        servers = false,
        alertRules = false,
        activeAlerts = false,
        alertHistory = false,
        portForwards = false,
        monitoringHistory = false,
        automation = false,
    )

/** Monitoring history belongs to hosts: ticking it ticks Servers, as unticking Servers unticks it. */
internal fun BackupSelection.withMonitoringHistorySelected(enabled: Boolean): BackupSelection =
    copy(monitoringHistory = enabled).withReferentialClosure()

/** Automation names scripts and hosts: ticking it ticks both, as unticking either unticks it. */
internal fun BackupSelection.withAutomationSelected(enabled: Boolean): BackupSelection =
    copy(automation = enabled).withReferentialClosure()

internal fun BackupSelection.withScriptsSelected(enabled: Boolean): BackupSelection =
    if (enabled) copy(scripts = true) else copy(scripts = false, automation = false)

internal fun BackupSelection.withAlertRulesSelected(enabled: Boolean): BackupSelection =
    if (enabled) copy(alertRules = true).withReferentialClosure()
    else copy(alertRules = false, activeAlerts = false)

internal fun BackupSelection.withActiveAlertsSelected(enabled: Boolean): BackupSelection =
    copy(activeAlerts = enabled).withReferentialClosure()

internal fun BackupSelection.withPortForwardsSelected(enabled: Boolean): BackupSelection =
    copy(portForwards = enabled).withReferentialClosure()

internal fun BackupSelection.withAlertHistorySelected(enabled: Boolean): BackupSelection =
    copy(alertHistory = enabled).withReferentialClosure()

/**
 * Preserve the global server id while requiring a concrete mapping for server-scoped records: a
 * host's through [serverIdMap], a device's ([AlertSubjects], below 0) through [deviceSubjects].
 */
internal fun remapBackupServerId(oldServerId: Int, serverIdMap: Map<Int, Int>, deviceSubjects: Map<Int, Int> = emptyMap()): Int? = when {
    oldServerId == 0 -> 0
    oldServerId < 0 -> deviceSubjects[oldServerId]
    else -> serverIdMap[oldServerId]
}

/**
 * Whether a restored alert rule comes back on. A backup check runs a command with a password on the
 * host by itself, an image check has the host ask registries on the internet, and a device check has
 * this phone read the device every minute, so each comes back switched off until turned on here.
 */
internal fun restoredRuleEnabled(enabled: Boolean, metric: String, serverId: Int): Boolean =
    enabled && metric != HostChecks.BACKUP_AGE && metric != HostChecks.IMAGE_UPDATES && !AlertSubjects.isDevice(serverId)

/** Rule ids that must be serialized for the selected alert rows to remain resolvable on restore. */
internal fun backupRuleIdsForSelection(
    customRuleIds: Set<Int>,
    activeAlertRuleIds: Set<Int>,
    selection: BackupSelection,
): Set<Int> {
    val closed = selection.withReferentialClosure()
    if (!closed.alertRules) return emptySet()
    return if (closed.activeAlerts) customRuleIds + activeAlertRuleIds else customRuleIds
}

data class BackupContents(
    val servers: Int = 0,
    val sshKeys: Int = 0,
    val credentialProfiles: Int = 0,
    val scripts: Int = 0,
    val alertRules: Int = 0,
    val activeAlerts: Int = 0,
    val alertHistory: Int = 0,
    val wolTargets: Int = 0,
    val networkShares: Int = 0,
    val portForwards: Int = 0,
    val settings: Int = 0,
    val crashLogs: Int = 0,
    // These travel with the servers.
    val vpnTunnels: Int = 0,
    val telnetHosts: Int = 0,
    val kubeClusters: Int = 0,
    val snmpDevices: Int = 0,
    val proxmoxServers: Int = 0,
    val tmuxSessions: Int = 0,
    val composeStacks: Int = 0,
    val fleetRuns: Int = 0,
    val monitoringPoints: Int = 0,
    val assistantCalls: Int = 0,
    val automationGrants: Int = 0,
    // 1 when the backup has the AI assistant's settings.
    val assistantSettings: Int = 0,
    val fleetSchedules: Int = 0,
)

data class BackupHostOption(
    val oldId: Int,
    val name: String,
    val host: String,
    val port: Int,
)

fun BackupSelection.hasSensitiveData(): Boolean =
    servers || sshKeys || credentialProfiles || scripts || alertRules || activeAlerts ||
        // Crash traces can carry hostnames, file paths, and command fragments — treat as sensitive
        // so a backup containing them is gated behind passphrase encryption like any other secret.
        alertHistory || wolTargets || networkShares || portForwards || settings || crashLogs ||
        // Fleet output and assistant requests carry commands and host details.
        fleetHistory || monitoringHistory || assistantLog || automation

private const val BACKUP_SELECTION_V2_PREFIX = "v2:"
private const val BACKUP_SELECTION_V3_PREFIX = "v3:"

fun BackupSelection.encode(): String {
    val closed = withReferentialClosure()
    return BACKUP_SELECTION_V3_PREFIX + listOf(
        "servers" to closed.servers,
        "sshKeys" to closed.sshKeys,
        "credentialProfiles" to closed.credentialProfiles,
        "scripts" to closed.scripts,
        "alertRules" to closed.alertRules,
        "activeAlerts" to closed.activeAlerts,
        "alertHistory" to closed.alertHistory,
        "wolTargets" to closed.wolTargets,
        "networkShares" to closed.networkShares,
        "portForwards" to closed.portForwards,
        "settings" to closed.settings,
        "crashLogs" to closed.crashLogs,
        "fleetHistory" to closed.fleetHistory,
        "monitoringHistory" to closed.monitoringHistory,
        "assistantLog" to closed.assistantLog,
        "automation" to closed.automation,
    ).filter { it.second }.joinToString(",") { it.first }
}

fun decodeBackupSelection(value: String?): BackupSelection {
    if (value.isNullOrBlank()) return BackupSelection()
    val isV3 = value.startsWith(BACKUP_SELECTION_V3_PREFIX)
    val isV2 = isV3 || value.startsWith(BACKUP_SELECTION_V2_PREFIX)
    val encodedKeys = value.removePrefix(BACKUP_SELECTION_V3_PREFIX).removePrefix(BACKUP_SELECTION_V2_PREFIX)
    val keys = encodedKeys.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
    // v1 and v2 predate the history sections, which a backup should carry like everything else:
    // they come with the Servers or Settings section the selection had.
    fun since3(key: String, legacy: Boolean) = if (isV3) key in keys else legacy
    return BackupSelection(
        servers = "servers" in keys,
        sshKeys = "sshKeys" in keys,
        credentialProfiles = "credentialProfiles" in keys,
        scripts = "scripts" in keys,
        alertRules = "alertRules" in keys,
        activeAlerts = "activeAlerts" in keys,
        alertHistory = "alertHistory" in keys,
        wolTargets = "wolTargets" in keys,
        networkShares = "networkShares" in keys,
        // v1 predates tunnel backup. Inherit the new child section only when its Servers parent was
        // selected; a legacy settings-only selection must not suddenly start exporting host data.
        portForwards = if (isV2) "portForwards" in keys else "servers" in keys,
        settings = "settings" in keys,
        crashLogs = "crashLogs" in keys,
        fleetHistory = since3("fleetHistory", "servers" in keys),
        monitoringHistory = since3("monitoringHistory", "servers" in keys),
        assistantLog = since3("assistantLog", "settings" in keys),
        // Only where it adds nothing else: its scripts and hosts were in the selection already.
        automation = since3("automation", "settings" in keys && "scripts" in keys && "servers" in keys),
    ).withReferentialClosure()
}

private const val PIN_HASH_V1_PREFIX = "pin:v1:"
private const val PIN_HASH_V2_PREFIX = "pin:v2:"
private const val PIN_PBKDF2_ITERATIONS = 210_000

// Throttle policy for failed PIN attempts (internal so the policy itself is unit-testable).
internal const val PIN_MAX_ATTEMPTS = 5
internal const val PIN_LOCKOUT_MS = 30_000L

/**
 * Build the wire payload for a paste. When the remote enabled bracketed paste (DECSET 2004),
 * readline treats EVERYTHING between the markers as literal text — including a trailing Enter —
 * so a pasted command ending in a newline was echoed at the prompt but never executed (and the
 * IME's multi-line commit path funnels through the same paste). Matching mainstream terminals,
 * the pasted body is wrapped but any trailing CRs are sent AFTER the closing marker so they act
 * as real Enter presses. Interior newlines stay inside the bracket (literal, as the mode
 * intends). Pure for unit-testing; [normalized] must already use CR line endings.
 */
internal fun bracketedPastePayload(normalized: String, bracketed: Boolean): String {
    if (!bracketed) return normalized
    val body = normalized.trimEnd('\r')
    val trailingEnters = normalized.substring(body.length)
    return "\u001B[200~$body\u001B[201~$trailingEnters"
}

/** True while PIN entry is throttled after too many failures. */
internal fun isPinThrottled(lockedUntilMs: Long, nowMs: Long): Boolean = nowMs < lockedUntilMs

/** Lockout deadline after a failed attempt: locks for [PIN_LOCKOUT_MS] at [PIN_MAX_ATTEMPTS]. */
internal fun pinLockoutAfterFailure(failedAttempts: Int, nowMs: Long): Long =
    if (failedAttempts >= PIN_MAX_ATTEMPTS) nowMs + PIN_LOCKOUT_MS else 0L

internal fun hashPinForStorage(pin: String): String {
    val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
    val spec = javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt, PIN_PBKDF2_ITERATIONS, 256)
    val hash = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(spec).encoded
    spec.clearPassword()
    val b64 = android.util.Base64.NO_WRAP
    return listOf(
        PIN_HASH_V2_PREFIX.removeSuffix(":"),
        PIN_PBKDF2_ITERATIONS.toString(),
        android.util.Base64.encodeToString(salt, b64),
        android.util.Base64.encodeToString(hash, b64),
        pin.length.toString(),
    ).joinToString(":")
}

internal fun storedPinLength(stored: String?): Int? =
    stored?.takeIf { it.startsWith(PIN_HASH_V1_PREFIX) || it.startsWith(PIN_HASH_V2_PREFIX) }
        ?.substringAfterLast(':')?.toIntOrNull()

internal fun verifyStoredPin(stored: String?, pin: String): Boolean {
    if (stored.isNullOrBlank() || pin.isBlank()) return false
    if (!stored.startsWith("pin:")) return stored == pin
    val parts = stored.split(":")
    return runCatching {
        val b64 = android.util.Base64.NO_WRAP
        val (salt, expected, actual) = when {
            stored.startsWith(PIN_HASH_V2_PREFIX) && parts.size == 6 -> {
                val iterations = parts[2].toIntOrNull() ?: return false
                if (iterations !in 100_000..1_000_000) return false
                val salt = android.util.Base64.decode(parts[3], b64)
                val expected = android.util.Base64.decode(parts[4], b64)
                if (salt.size != 16 || expected.size != 32) return false
                val spec = javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
                val actual = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).encoded
                spec.clearPassword()
                Triple(salt, expected, actual)
            }
            stored.startsWith(PIN_HASH_V1_PREFIX) && parts.size == 5 -> {
                val salt = android.util.Base64.decode(parts[2], b64)
                val expected = android.util.Base64.decode(parts[3], b64)
                val actual = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(salt + pin.toByteArray(Charsets.UTF_8))
                Triple(salt, expected, actual)
            }
            else -> return false
        }
        java.security.MessageDigest.isEqual(expected, actual)
    }.getOrDefault(false)
}

private val builtInFleetPresets: List<QuickScriptEntity> = listOf(
    QuickScriptEntity(0, "CPU", "CPU/RAM", "uptime 2>/dev/null || powershell -NoProfile -Command \"(Get-CimInstance Win32_OperatingSystem).LastBootUpTime\"; free -h 2>/dev/null || vm_stat 2>/dev/null || powershell -NoProfile -Command \"Get-CimInstance Win32_OperatingSystem | ForEach-Object { 'TotalMB=' + [int](\$_.TotalVisibleMemorySize/1024) + ' FreeMB=' + [int](\$_.FreePhysicalMemory/1024) }\"", "cyan", false, "Fleet", 0, availableForQuick = false, availableForFleet = true, presetKey = "fleet.cpu"),
    QuickScriptEntity(0, "DSK", "Disk", "df -h 2>/dev/null | head -6 || powershell -NoProfile -Command \"Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=3' | Select-Object DeviceID,Size,FreeSpace\"", "cyan", false, "Fleet", 1, availableForQuick = false, availableForFleet = true, presetKey = "fleet.disk"),
    QuickScriptEntity(0, "PRC", "Processes", "ps aux 2>/dev/null | sort -k3 -nr | head -8 || ps -axo pid,user,pcpu,pmem,comm 2>/dev/null | sort -k3 -nr | head -8 || powershell -NoProfile -Command \"Get-Process | Sort-Object CPU -Descending | Select-Object -First 8 Id,ProcessName,CPU,WorkingSet\"", "cyan", false, "Fleet", 2, availableForQuick = false, availableForFleet = true, presetKey = "fleet.processes"),
    QuickScriptEntity(0, "SVC", "Failed services", "systemctl --failed 2>/dev/null || rc-status -c 2>/dev/null || powershell -NoProfile -Command \"Get-Service | Where-Object Status -eq Stopped | Select-Object -First 12 Name,Status\"", "cyan", false, "Fleet", 3, availableForQuick = false, availableForFleet = true, presetKey = "fleet.services"),
    QuickScriptEntity(0, "LOG", "Syslog errors", FLEET_SYSLOG_COMMAND, "cyan", false, "Fleet", 4, availableForQuick = false, availableForFleet = true, presetKey = "fleet.syslog"),
    QuickScriptEntity(0, "CTR", "Containers", "docker ps --format \"table {{.Names}}\t{{.Status}}\" 2>/dev/null || podman ps --format \"table {{.Names}}\t{{.Status}}\"", "cyan", false, "Fleet", 5, availableForQuick = false, availableForFleet = true, presetKey = "fleet.containers"),
    QuickScriptEntity(0, "NET", "Listening ports", "ss -tlnp 2>/dev/null | grep LISTEN || netstat -tlnp 2>/dev/null | grep LISTEN || netstat -an 2>/dev/null | grep LISTEN || powershell -NoProfile -Command \"Get-NetTCPConnection -State Listen | Select-Object -First 25 LocalAddress,LocalPort,OwningProcess\"", "cyan", false, "Fleet", 6, availableForQuick = false, availableForFleet = true, presetKey = "fleet.ports"),
    QuickScriptEntity(0, "KRN", "Kernel", "uname -sr 2>/dev/null || powershell -NoProfile -Command \"[Environment]::OSVersion.VersionString\"", "cyan", false, "Fleet", 7, availableForQuick = false, availableForFleet = true, presetKey = "fleet.kernel"),
)

/**
 * Recent errors from whichever log the host keeps: the journal, OpenWrt's logread, or the classic
 * files (FreeBSD and Alpine write /var/log/messages, macOS /var/log/system.log). Each source is
 * picked by testing for it, because a pipeline's status is its last command's, so a `||` after
 * `logread | … | tail` never reached the files.
 */
internal const val FLEET_SYSLOG_COMMAND =
    "if command -v journalctl >/dev/null 2>&1; then journalctl -p err -n 8 --no-pager; " +
        "elif command -v logread >/dev/null 2>&1; then logread | grep -iE 'error|fail|critical' | tail -8; " +
        "else grep -hiE 'error|fail|critical' /var/log/syslog /var/log/messages /var/log/system.log 2>/dev/null | tail -8; fi"

/**
 * Pending package updates from whichever package manager the host has. `dnf`/`yum check-update`
 * exit 100 when updates exist, which is success here, not a failed script.
 */
internal const val HOMELAB_UPDATES_COMMAND =
    "if command -v apt >/dev/null 2>&1; then apt list --upgradable 2>/dev/null | tail -n +2; " +
        "elif command -v dnf >/dev/null 2>&1; then dnf -q check-update; r=\$?; [ \"\$r\" -eq 0 ] || [ \"\$r\" -eq 100 ]; " +
        "elif command -v yum >/dev/null 2>&1; then yum -q check-update; r=\$?; [ \"\$r\" -eq 0 ] || [ \"\$r\" -eq 100 ]; " +
        "elif command -v zypper >/dev/null 2>&1; then zypper -q list-updates; " +
        "elif command -v pacman >/dev/null 2>&1; then checkupdates 2>/dev/null || pacman -Qu 2>/dev/null || true; " +
        "elif command -v apk >/dev/null 2>&1; then apk version -l '<'; " +
        "elif command -v pkg >/dev/null 2>&1; then pkg version -vRL=; " +
        "else echo 'No supported package manager found.'; fi"

/**
 * Curated read-mostly command snippets popular in the homelab community (Proxmox VE, CasaOS,
 * Home Assistant, Linux, plus general ops). Toggled on/off from Scripts.
 */
internal val homelabPresetScripts: List<QuickScriptEntity> = listOf(
    QuickScriptEntity(0, "PVE", "PVE: list VMs", "qm list", "orange", false, "Proxmox", presetKey = "homelab.pve_vms"),
    QuickScriptEntity(0, "PCT", "PVE: list containers", "pct list", "orange", false, "Proxmox", presetKey = "homelab.pve_containers"),
    QuickScriptEntity(0, "CLS", "PVE: cluster status", "pvecm status 2>/dev/null || echo 'standalone node'", "orange", false, "Proxmox", presetKey = "homelab.pve_cluster"),
    QuickScriptEntity(0, "STO", "PVE: storage status", "pvesm status", "orange", false, "Proxmox", presetKey = "homelab.pve_storage"),
    QuickScriptEntity(0, "RUN", "PVE: start VM", "qm start {{vmid}}", "orange", false, "Proxmox", notes = "Asks for the VM ID, as qm list shows it.", presetKey = "homelab.pve_start_vm"),
    QuickScriptEntity(0, "STP", "PVE: shut down VM", "qm shutdown {{vmid}}", "orange", false, "Proxmox", notes = "Asks for the VM ID. A clean ACPI shutdown; qm stop would cut power.", presetKey = "homelab.pve_stop_vm"),
    QuickScriptEntity(0, "CAS", "CasaOS: status", "systemctl status 'casaos*' --no-pager 2>&1 | head -40", "green", false, "CasaOS", presetKey = "homelab.casaos_status"),
    QuickScriptEntity(0, "RST", "CasaOS: restart", "sudo systemctl restart 'casaos*'", "green", false, "CasaOS", presetKey = "homelab.casaos_restart"),
    QuickScriptEntity(0, "VER", "CasaOS: version", "casaos -v 2>/dev/null || cat /etc/casaos/* 2>/dev/null | head", "green", false, "CasaOS", presetKey = "homelab.casaos_version"),
    QuickScriptEntity(0, "HA", "HA: info", "ha info 2>/dev/null || docker ps --filter name=homeassistant", "cyan", false, "Home Assistant", presetKey = "homelab.ha_info"),
    QuickScriptEntity(0, "LOG", "HA: core logs", "ha core logs 2>/dev/null || docker logs --tail 100 homeassistant 2>&1", "cyan", false, "Home Assistant", presetKey = "homelab.ha_core_logs"),
    QuickScriptEntity(0, "RST", "HA: restart core", "ha core restart 2>/dev/null || docker restart homeassistant", "cyan", false, "Home Assistant", presetKey = "homelab.ha_restart_core"),
    QuickScriptEntity(0, "SUP", "HA: supervisor logs", "ha supervisor logs 2>/dev/null | tail -100", "cyan", false, "Home Assistant", presetKey = "homelab.ha_supervisor_logs"),
    QuickScriptEntity(0, "TMP", "Temperature", "if [ \"\$(uname -s 2>/dev/null)\" = Linux ]; then max=\"\"; for f in /sys/class/thermal/thermal_zone*/temp; do [ -r \"\$f\" ] || continue; v=\$(cat \"\$f\" 2>/dev/null); case \"\$v\" in ''|*[!0-9]*) continue;; esac; [ -z \"\$max\" ] || [ \"\$v\" -gt \"\$max\" ] && max=\"\$v\"; done; if [ -n \"\$max\" ]; then awk -v t=\"\$max\" 'BEGIN { printf \"CPU %.1f°C\\n\", t / 1000 }'; elif command -v vcgencmd >/dev/null 2>&1; then vcgencmd measure_temp; else echo \"No thermal sensor exposed\"; fi; else echo \"Temperature preset supports Linux hosts\"; fi", "red", false, "Linux", presetKey = "homelab.temperature"),
    QuickScriptEntity(0, "UPD", "Updates available", HOMELAB_UPDATES_COMMAND, "amber", false, "Homelab", presetKey = "homelab.updates"),
    QuickScriptEntity(0, "RBT", "Reboot required?", "test -f /var/run/reboot-required && echo 'reboot required' || echo 'no reboot needed'", "amber", false, "Homelab", presetKey = "homelab.reboot_required"),
    QuickScriptEntity(0, "CPU", "Top 10 by CPU", "ps aux --sort=-%cpu | head -11", "purple", false, "Homelab", presetKey = "homelab.top_cpu"),
    QuickScriptEntity(0, "CTR", "Docker stats", "docker stats --no-stream 2>/dev/null || podman stats --no-stream", "purple", false, "Homelab", presetKey = "homelab.docker_stats"),
    QuickScriptEntity(0, "DSK", "Disk usage", "df -h | grep -vE 'tmpfs|udev'", "purple", false, "Homelab", presetKey = "homelab.disk_usage"),
)

/**
 * Earlier canonical rows of built-in presets that a release replaced. A stored row still equal to
 * one of these was never edited, so startup moves it to the current preset; an edited row is the
 * user's and stays as it is.
 */
internal val retiredPresetScripts: List<QuickScriptEntity> = listOf(
    QuickScriptEntity(0, "LOG", "Syslog errors", "journalctl -p err -n 8 2>/dev/null || logread 2>/dev/null | grep -iE 'error|fail|critical' | tail -8 || grep -iE 'error|fail|critical' /var/log/syslog /var/log/messages 2>/dev/null | tail -8 || powershell -NoProfile -Command \"Get-WinEvent -FilterHashtable @{LogName='System'; Level=2} -MaxEvents 8 | Select-Object TimeCreated,ProviderName,Message\"", "cyan", false, "Fleet", 4, availableForQuick = false, availableForFleet = true, presetKey = "fleet.syslog"),
    QuickScriptEntity(0, "RUN", "PVE: start VM <id>", "qm start 100", "orange", false, "Proxmox", presetKey = "homelab.pve_start_vm"),
    QuickScriptEntity(0, "STP", "PVE: stop VM <id>", "qm stop 100", "orange", false, "Proxmox", presetKey = "homelab.pve_stop_vm"),
    QuickScriptEntity(0, "UPD", "Updates available", "apt list --upgradable 2>/dev/null | tail -n +2 || (command -v dnf >/dev/null && dnf check-update)", "amber", false, "Homelab", presetKey = "homelab.updates"),
)

/**
 * What each built-in Fleet preset runs on a Windows host, by preset key: the PowerShell its text
 * hands to `powershell -Command "…"`. That text suits cmd only; a PowerShell login shell rejects its
 * `||` and expands `$_` first. See [AppViewModel.builtInPresetCommand].
 */
/**
 * [cmd] as a host with [os] runs it when it is a built-in Fleet preset the user has not edited:
 * as written on a Unix host, as encoded PowerShell on Windows. Null for any other command.
 */
internal fun builtInPresetCommandFor(cmd: String, os: String): String? {
    val preset = builtInFleetPresets.firstOrNull { it.command == cmd } ?: return null
    return if (RemoteCommands.hasUnixShell(os)) cmd
    else fleetPresetWindowsScripts[preset.presetKey]?.let(RemoteCommands::powershell)
}

internal val fleetPresetWindowsScripts: Map<String, String> = mapOf(
    "fleet.cpu" to "(Get-CimInstance Win32_OperatingSystem).LastBootUpTime; Get-CimInstance Win32_OperatingSystem | " +
        "ForEach-Object { 'TotalMB=' + [int](\$_.TotalVisibleMemorySize/1024) + ' FreeMB=' + [int](\$_.FreePhysicalMemory/1024) }",
    "fleet.disk" to "Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=3' | Select-Object DeviceID,Size,FreeSpace",
    "fleet.processes" to "Get-Process | Sort-Object CPU -Descending | Select-Object -First 8 Id,ProcessName,CPU,WorkingSet",
    "fleet.services" to "Get-Service | Where-Object Status -eq Stopped | Select-Object -First 12 Name,Status",
    "fleet.syslog" to "Get-WinEvent -FilterHashtable @{LogName='System'; Level=2} -MaxEvents 8 | Select-Object TimeCreated,ProviderName,Message",
    "fleet.containers" to "\$f='table {{.Names}}\t{{.Status}}'; if (Get-Command docker -ErrorAction SilentlyContinue) { docker ps --format \$f } " +
        "elseif (Get-Command podman -ErrorAction SilentlyContinue) { podman ps --format \$f } else { '${RemoteCommands.NO_CONTAINER_RUNTIME}' }",
    "fleet.ports" to "Get-NetTCPConnection -State Listen | Select-Object -First 25 LocalAddress,LocalPort,OwningProcess",
    "fleet.kernel" to "[Environment]::OSVersion.VersionString",
)

/**
 * Settings never copied through a backup's settings, either way. Biometrics and the PIN's failed
 * attempts and lockout belong to each phone. The Automation switch and the AI assistant's settings
 * travel in the Automation section instead ([BackupAccess]), and a restore leaves both switched
 * off, so it never lets other apps or AI assistants run scripts the user did not allow on this
 * phone. App Lock travels with the settings but comes back only to turn a lock on.
 */
/** The answer to "Keep sessions active in background?": "grant" or "not_now"; absent until asked. */
internal const val KEEP_ALIVE_PROMPT_SETTING = "background_keep_alive_prompt"

internal val DEVICE_LOCAL_SETTINGS = setOf(
    "biometrics_enabled", "pin_failed_attempts", "pin_locked_until",
    Automation.SETTING_ENABLED,
) + McpSettings.ALL

/**
 * Whether setting [key] goes into a backup and comes back from one: every setting but this
 * phone's own ([DEVICE_LOCAL_SETTINGS]) and the Files tab's last folder on each host, which names
 * this phone's ids. App Lock's go in but come back only to turn a lock on ([BackupAccess]).
 */
internal fun settingGoesInBackups(key: String): Boolean = key !in DEVICE_LOCAL_SETTINGS && !key.startsWith("sftp_last_path_")

/** The built-in Fleet presets, for tests that keep [fleetPresetWindowsScripts] in step with them. */
internal val builtInFleetPresetCommands: Map<String, String> get() =
    builtInFleetPresets.associate { it.presetKey.orEmpty() to it.command }

class AppViewModel @JvmOverloads constructor(
    application: Application,
    private val sshTransport: SshTransport = JschSshTransport(),
    // Fleet's file client for a host: SFTP, unless a test brings its own.
    private val fleetFiles: (suspend (ServerEntity) -> RemoteFsClient)? = null,
) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val repository = AppRepository(db)
    private val freePlayStoreLimit = 1

    // NAVIGATION SYSTEM with full backstack history
    val screenHistory = mutableStateListOf<Screen>(Screen.Servers)
    var currentScreen by mutableStateOf(Screen.Servers)
        private set

    // NAVIGATION CONFIRMATION DIALOG (Tapping away from Terminal while active)
    var showDisconnectTerminalDialog by mutableStateOf(false)
    /**
     * Global incident overlay opened from the app-bar alert badge. This deliberately is not a
     * [Screen]: inspecting or acting on an alert must not mutate navigation state (and, in
     * particular, must never enter the live-terminal leave/disconnect transaction).
     */
    var showAlertsPopup by mutableStateOf(false)
        private set
    var showKeepScreenOnBatteryWarning by mutableStateOf(false)
    var pendingDisconnectSessionId by mutableStateOf<String?>(null)
    var pendingDisconnectAllSessions by mutableStateOf(false)
    var pendingNavigationScreen by mutableStateOf<Screen?>(null)
    private var pendingTerminalNavigationSessionIds by mutableStateOf<List<String>>(emptyList())
    var pendingTerminalNavigationIncludesConnectAttempt by mutableStateOf(false)
        private set
    var isLeavingTerminalSessions by mutableStateOf(false)
        private set
    var terminalLeaveError by mutableStateOf<String?>(null)
        private set
    var terminalLeaveNotice by mutableStateOf<String?>(null)
        private set
    private var terminalLeaveJob: Job? = null
    private var terminalLeaveGeneration = 0L

    // SECURITY PIN & APP LOCK STATE
    var savedPin by mutableStateOf<String?>(null)
    private var failedPinAttempts by mutableStateOf(0)
    private var pinLockedUntilMs by mutableStateOf(0L)
    var isAppLockEnabled by mutableStateOf(false)
    var useBiometrics by mutableStateOf(false); private set
    private var appLockEngaged by mutableStateOf(false)
    var isAppLocked: Boolean
        get() = appLockEngaged
        set(value) {
            if (value) {
                TerminalSessionManager.terminalTyping.stop()
                pendingTerminalPaste = null
            }
            appLockEngaged = value
        }
    var currentPinInput by mutableStateOf("")
    var lockScreenError by mutableStateOf<String?>(null)
    var securitySettingsLoaded by mutableStateOf(false)
        private set
    private val pendingExternalLaunches = ArrayDeque<ExternalLaunchRequest>()
    var dotsFlashRed by mutableStateOf(false)
    /** Blocks screenshots and the task-switcher preview (FLAG_SECURE). Defaults on for sensitive ops. */
    var isFlagSecureEnabled by mutableStateOf(true)
        private set

    /** When true, IPs/hostnames are replaced by host names across the app (display only). */
    var hideSensitiveInfo by mutableStateOf(false)
        private set

    // App Lock's window is process-wide (AppLockGrace): it opens when OmniTerm stops being visible
    // while unlocked and, within the chosen time, a return or a rebuilt screen stays unlocked. It
    // survives Android closing the process in the background, and never a reboot, an update, a
    // force stop or a crash.
    var appLockBackgroundTimeoutMs by mutableStateOf(DEFAULT_APP_LOCK_BACKGROUND_TIMEOUT_MS)
        private set
    private val appLockGrace = AppLockGrace.get(application)
    /** Whether the settings collector has seen rows rather than allSettings' empty placeholder. */
    private var settingsRowsSeen = false
    /** Settings saved here and not yet back from the database ([saveSetting]); the collector reads through it. */
    private val settingWrites = SettingWrites()

    /**
     * Clock for the background lock timer: [android.os.SystemClock.elapsedRealtime] (CLOCK_BOOTTIME),
     * through [AppLockClock].
     *
     * NOT System.nanoTime()/currentTimeMillis(). nanoTime is CLOCK_MONOTONIC, which STOPS while the
     * device is suspended in deep sleep — so backgrounding the app and letting the screen turn off
     * froze the countdown and the app never re-locked, which is the exact case users hit most.
     * elapsedRealtime keeps counting through suspend while still being immune to wall-clock changes,
     * so a user-set timeout cannot be bypassed by moving the system clock backwards either.
     */
    private fun appLockClockMs(): Long = appLockGrace.nowMs()

    fun saveAppLockBackgroundTimeout(timeoutMs: Long) {
        appLockBackgroundTimeoutMs = normalizeAppLockBackgroundTimeout(timeoutMs)
        viewModelScope.launch {
            // Keep the historical key so users who configured this before its temporary removal
            // retain their choice after upgrading.
            repository.insertSetting(
                "app_lock_grace_ms",
                appLockBackgroundTimeoutMs.toString(),
            )
        }
    }

    /** Called only when the Activity genuinely becomes non-visible, not for configuration changes. */
    fun noteAppBackgrounded(nowMs: Long = appLockClockMs()) {
        // Before the settings are read, this screen has not decided whether it is locked; its
        // cold-start decision below still sees whatever window an earlier screen left open.
        if (!securitySettingsLoaded) return
        appLockGrace.noteLeftForeground(
            unlocked = !isAppLocked,
            lockEnabled = shouldLockOnColdStart(),
            timeoutMs = appLockBackgroundTimeoutMs,
            nowMs = nowMs,
        )
    }

    /** Consume one background interval and re-engage authentication when its timeout has elapsed. */
    fun relockIfNeeded(nowMs: Long = appLockClockMs()) {
        if (!securitySettingsLoaded) return
        if (
            appLockGrace.shouldRelockOnReturn(
                timeoutMs = appLockBackgroundTimeoutMs,
                lockEnabled = isAppLockEnabled,
                hasPin = !savedPin.isNullOrBlank(),
                nowMs = nowMs,
            )
        ) {
            lockApp()
        }
    }

    /** Locks at once, whatever the window: the lock screen's own "Lock now" and every relock. */
    fun lockApp() {
        appLockGrace.close()
        if (!shouldLockOnColdStart()) return
        currentPinInput = ""
        lockScreenError = null
        isAppLocked = true
    }

    private fun shouldLockOnColdStart(): Boolean =
        !savedPin.isNullOrBlank() && isAppLockEnabled

    /**
     * Whether this screen, new to this process or rebuilt in it, starts locked: always with App
     * Lock on, unless an earlier screen left the app unlocked within its window. Runs once.
     */
    private fun evaluateColdStartLock() {
        if (coldStartLockEvaluated) return
        coldStartLockEvaluated = true
        val lockOn = shouldLockOnColdStart()
        isAppLocked = lockOn &&
            !appLockGrace.startsUnlocked(
                timeoutMs = appLockBackgroundTimeoutMs,
                lockEnabled = lockOn,
                hasPin = lockOn,
            )
    }

    var defaultKeepScreenOn by mutableStateOf(false)
    private var initialKeepScreenOnLoaded = false
    var isKeepScreenOnEnabled by mutableStateOf(false)
    var isBackgroundKeepAlive by mutableStateOf(false)

    /**
     * Whether "Keep sessions active in background?" was answered (Grant Permissions or Not now). It
     * is asked once (owner, 2026-11-22), so the answer is kept with the keep-alive setting and comes
     * back with a backup; Settings offers the permissions again.
     */
    var keepAlivePromptAnswered by mutableStateOf(false)
        private set

    fun answerKeepAlivePrompt(grant: Boolean) {
        keepAlivePromptAnswered = true
        viewModelScope.launch {
            repository.insertSetting(KEEP_ALIVE_PROMPT_SETTING, if (grant) "grant" else "not_now")
        }
    }
    var isDarkModeEnabled by mutableStateOf<Boolean?>(null)
    // AMOLED dark variant: pure-black surfaces. Only takes effect while dark mode is active.
    var isAmoledEnabled by mutableStateOf(false)
    // Max chars to syntax-highlight in the code editor before falling back to plain text. User can
    // lower it (slow devices / huge files) but never above the safe cap (clamped on load + save).
    var editorHighlightLimit by mutableStateOf(HIGHLIGHT_MAX_CHARS_DEFAULT)
        private set

    // BACK END DATA PLUMBING
    val servers = repository.serversFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val keys = repository.keysFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val profiles = repository.profilesFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var knownHosts by mutableStateOf<List<KnownHost>>(emptyList())
    fun refreshKnownHosts() { knownHosts = SshHostKeyTrust.listKnownHosts() }
    fun removeKnownHost(host: String) {
        val port = if (host.contains(":")) host.substringAfterLast(":").toIntOrNull() ?: 22 else 22
        val h = if (host.contains(":")) host.substringBeforeLast(":") else host
        SshHostKeyTrust.removeHost(h, port)
        refreshKnownHosts()
    }
    val alertRules = repository.rulesFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeAlerts = repository.activeAlertsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val alertHistory = repository.alertHistoryFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val quickScripts = repository.scriptsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    /** Fleet's run history, newest first (see [FleetRunHistory]). */
    val fleetRunHistory = repository.fleetRunsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val automationGrants = repository.automationGrantsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val wolTargets = repository.wolTargetsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val portForwards = repository.portForwardsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val networkShares = repository.networkSharesFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val allSettings = repository.settingsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private var playStoreLicenseEnabled by mutableStateOf(false)
    private var playStoreUnlocked by mutableStateOf(true)
    var hostLimitReconciliationRequired by mutableStateOf(false)
        private set
    var hostLimitReconciliationReason by mutableStateOf("")
        private set

    val hostLimit: Int
        get() = if (playStoreLicenseEnabled && !playStoreUnlocked) freePlayStoreLimit else Int.MAX_VALUE
    val credentialProfileLimit: Int
        get() = if (playStoreLicenseEnabled && !playStoreUnlocked) freePlayStoreLimit else Int.MAX_VALUE
    val hasHostLimit: Boolean
        get() = hostLimit != Int.MAX_VALUE
    val hasCredentialProfileLimit: Boolean
        get() = credentialProfileLimit != Int.MAX_VALUE

    fun updateLicenseEntitlement(enabled: Boolean, unlocked: Boolean) {
        val wasUnlimited = !playStoreLicenseEnabled || playStoreUnlocked
        playStoreLicenseEnabled = enabled
        playStoreUnlocked = unlocked
        if (enabled && !unlocked && wasUnlimited) {
            reconcileHostLimit("Your full unlock is no longer active. Choose the one saved host to keep in the free Play Store build.")
        } else if (enabled && !unlocked) {
            reconcileHostLimit("The free Play Store build supports one saved host.")
        } else {
            hostLimitReconciliationRequired = false
            hostLimitReconciliationReason = ""
        }
    }

    private fun hostLimitMessage(): String =
        "The free Play Store build supports $freePlayStoreLimit saved ${if (freePlayStoreLimit == 1) "host" else "hosts"}. Unlock OmniTerm to add unlimited hosts."

    /**
     * Ad-hoc connections are a full-unlock feature. The saved-host limit counts database rows, so a
     * connection that deliberately writes none would otherwise be an unmetered way around it — the
     * free build must route every host through the saved list where the limit applies.
     *
     * Deliberately keyed to the same entitlement as [hasHostLimit], which tracks the "Unlock
     * OmniTerm" product alone. Buying "Remove Ads" must NOT unlock this: that product only ever
     * sets LicenseState.adsRemoved, which is not plumbed into this ViewModel at all — only
     * LicenseState.unlocked reaches [updateLicenseEntitlement]. Gating on anything other than the
     * host-limit entitlement would let the cheaper ad-removal purchase lift the host limit.
     */
    val isQuickConnectAvailable: Boolean
        get() = !hasHostLimit

    fun quickConnectLockedMessage(): String =
        "Quick connect needs Unlock OmniTerm (Remove Ads does not include it). The free Play Store " +
            "build connects through saved hosts, which are limited to $freePlayStoreLimit."

    fun credentialProfileLimitMessage(): String =
        "The free Play Store build supports $freePlayStoreLimit authentication ${if (freePlayStoreLimit == 1) "method" else "methods"}. Unlock OmniTerm to save unlimited credentials."

    fun reconcileHostLimit(reason: String = hostLimitMessage()) {
        if (!hasHostLimit) return
        viewModelScope.launch {
            val all = repository.getAllServers()
            if (all.size > hostLimit) {
                hostLimitReconciliationReason = reason
                hostLimitReconciliationRequired = true
            } else {
                hostLimitReconciliationRequired = false
                hostLimitReconciliationReason = ""
            }
        }
    }

    /**
     * Keeps [serverId] and deletes every other host. As with [deleteServer], the removed hosts'
     * tmux sessions keep running on their servers unless the user ticked [endTmuxSessions].
     */
    fun keepOnlyHostAfterLimitChange(serverId: Int, endTmuxSessions: Boolean = false) {
        viewModelScope.launch {
            val all = repository.getAllServers()
            val keep = all.find { it.id == serverId } ?: all.firstOrNull() ?: return@launch
            val remove = all.filter { it.id != keep.id }
            var unconfirmedTmuxEnds = 0
            remove.forEach { removed ->
                val removedSessions = activeSessions.filter { it.serverId == removed.id }.toList()
                val tmuxToEnd = if (endTmuxSessions) tmuxSessionsOnHosts(setOf(removed.id)) else emptyList()
                removedSessions.forEach { session ->
                    session.userClosed = true
                    session.reconnectJob?.cancel()
                }
                val creds = runCatching { buildCredentials(removed) }.getOrNull()
                unconfirmedTmuxEnds += endRemoteTmuxSessions(creds, tmuxToEnd)
                if (creds != null) {
                    sshTransport.forgetCredentials(creds)
                    JschSftp.forgetCredentials(creds)
                }
                repository.getAllPortForwards().filter { it.serverId == removed.id }.forEach { stopTunnel(it.id) }
                if (!keepTrustedHostKeys(removed.host, listOf(keep))) {
                    SshHostKeyTrust.removeHost(removed.host, removed.port)
                }
                removedSessions.forEach { cleanupSession(it) }
            }
            if (unconfirmedTmuxEnds > 0) {
                setConnectError(null,
                    "Hosts removed locally, but at least one remote tmux session could not be confirmed stopped.",
                )
            }
            repository.keepOnlyServers(setOf(keep.id))
            restorablePersistentSessions = restorablePersistentSessions.filter { it.serverId == keep.id }

            // Clean out SSH keys of the unused hosts when they are not tied to the kept host
            val usedKeys = mutableSetOf<String>()
            keep.authKeyAlias?.let { usedKeys.add(it) }
            keep.proxyKeyAlias?.let { usedKeys.add(it) }
            if (keep.authProfileId != null) {
                val profile = repository.getAllProfiles().find { it.id == keep.authProfileId }
                profile?.keyAlias?.let { usedKeys.add(it) }
            }
            repository.getAllKeys().forEach { key ->
                if (key.alias !in usedKeys) {
                    repository.deleteKey(key)
                }
            }

            selectedServerId = keep.id
            currentScreen = Screen.Servers
            hostLimitReconciliationRequired = false
            hostLimitReconciliationReason = ""
            refreshKnownHosts()
        }
    }

    // CURRENT SELECTS / CONTEXTS
    private var _selectedServerId by mutableStateOf<Int?>(null)
    var selectedServerId: Int?
        get() = _selectedServerId
        set(value) {
            if (value != _selectedServerId) {
                // Each host keeps its own Compose draft (see [activeComposeDraft]).
                clearMonitorHostData()
                clearContainerHostData()
            }
            _selectedServerId = value
        }
    val selectedServer: ServerEntity?
        get() {
            val id = selectedServerId
            return if (id == null) servers.value.firstOrNull() else servers.value.find { it.id == id }
        }

    // RETENTION & CRON STUFF
    var metricsRetentionDays by mutableStateOf(7)
    var measurementSystem by mutableStateOf(MeasurementSystem.Metric)
        private set
    /** Settings toggle state for built-in command/rule presets. */
    var homelabPresetsEnabled by mutableStateOf(false); private set
    var alertsEnabled by mutableStateOf(true); private set
    /** Whether other apps may run scripts with a token (Tools → Automation); off until the user turns it on. */
    var automationEnabled by mutableStateOf(false); private set
    /** Where alerts also go besides this phone's notifications; off unless the user sets it up. */
    var alertForwarding by mutableStateOf(AlertForwarding.Config()); private set
    /** When the last forwarded alert was sent and how it went, for the Alerts screen. */
    var alertForwardStatus by mutableStateOf<Pair<Long, AlertForwarding.Outcome>?>(null); private set
    var alertPresetsEnabled by mutableStateOf(false); private set
    var fleetPresetsEnabled by mutableStateOf(false); private set
    var backupExportSelection by mutableStateOf(BackupSelection()); private set
    var backupSelectionSaving by mutableStateOf(false); private set
    var backupSelectionError by mutableStateOf<String?>(null); private set
    var backupFeedback by mutableStateOf(""); private set
    var backupFeedbackSuccess by mutableStateOf<Boolean?>(null); private set
    private val backupSelectionWrites = Mutex()
    private var backupSelectionRevision = 0L
    private var backupSelectionAwaitingEcho: BackupSelection? = null
    var lastBackupExportTime by mutableStateOf(0L); private set
    private var latestBackupWrittenAt = 0L
    var isLanScanning by mutableStateOf(false)
    var sftpLargeBatchFileThreshold by mutableStateOf(50); private set
    var sftpLargeBatchBytesThreshold by mutableStateOf(1_000_000_000L); private set
    // Battery saver state (feature logic lives in the "Battery saver" section further down).
    // These MUST be declared above the init block: loadSecuritySettings() collects the allSettings
    // StateFlow, whose first (initial-value) emission runs synchronously inside the constructor on
    // Main.immediate — writing a mutableStateOf property declared below init NPEs on the null
    // delegate and crashes the app at startup.
    var batterySaverEnabled by mutableStateOf(false); private set
    var batterySaverThresholdPct by mutableStateOf(20); private set
    var batterySaverActive by mutableStateOf(false); private set
    var showBatterySaverDialog by mutableStateOf(false)
    var batterySaverEngagedAtPct by mutableStateOf(0); private set
    private var batterySettingsLoaded = false
    private var lastBatteryPercent: Int? = null
    private var lastBatteryCharging = false
    private var batterySaverSuppressedUntilRecovery = false

    // MULTI-SELECT SERVER MODE
    var isMultiSelectMode by mutableStateOf(false)
    val selectedServerIdsForBulk = mutableStateListOf<Int>()
    var serverSearchText by mutableStateOf("")
    var selectedGroupChip by mutableStateOf<String?>("All")

    // MONITOR SCREEN METRIC HISTORY & EXPANSION STATE
    /** Index into [MonitorTab.entries]. */
    var activeMonitorTab by mutableStateOf(0)
    var processSort by mutableStateOf(ProcessSort.Cpu)
    var expandedProcessPid by mutableStateOf<Int?>(null)
    var logFilterType by mutableStateOf("ALL")
    var isLogsLive by mutableStateOf(true)

    // FLEET SCREEN MODE
    var fleetTabIndex by mutableStateOf(0) // 0: Dashboard, 1: Broadcast, 2: Schedules
    val broadcastTargetServerIds = mutableStateListOf<Int>()
    val broadcastTargetGroups = mutableStateListOf<String>()
    val broadcastTargetTags = mutableStateListOf<String>()
    /** In tag mode: hosts with every picked tag, rather than any of them. */
    var broadcastTagsMatchAll by mutableStateOf(false)
    var broadcastTargetMode by mutableStateOf(FleetTargetMode.Servers)

    /** Broadcast's picks as one value, for matching hosts and for saving as a set. */
    internal val broadcastTargets: FleetTargets
        get() = FleetTargets(
            broadcastTargetMode,
            broadcastTargetServerIds.toSet(),
            broadcastTargetGroups.toSet(),
            broadcastTargetTags.toList(),
            broadcastTagsMatchAll,
        )

    /** Fleet's saved target sets, by name. */
    val fleetTargetSets = repository.fleetTargetSetsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Saves Broadcast's current picks as [name], replacing a set of that name. */
    fun saveFleetTargetSet(name: String) {
        val targets = broadcastTargets
        if (name.isBlank() || targets.isEmpty) return
        viewModelScope.launch { repository.saveFleetTargetSet(targets.toSet(name)) }
    }

    /** Picks [set]'s targets in Broadcast, in place of the current ones. */
    fun loadFleetTargetSet(set: FleetTargetSetEntity) {
        val targets = FleetTargets.of(set)
        broadcastTargetMode = targets.mode
        broadcastTargetServerIds.clear()
        broadcastTargetServerIds.addAll(targets.serverIds)
        broadcastTargetGroups.clear()
        broadcastTargetGroups.addAll(targets.groups)
        broadcastTargetTags.clear()
        broadcastTargetTags.addAll(targets.tags)
        broadcastTagsMatchAll = targets.allTags
    }

    fun deleteFleetTargetSet(id: Int) {
        viewModelScope.launch { repository.deleteFleetTargetSet(id) }
    }

    /** Fleet's schedules, by name. */
    val fleetSchedules = repository.fleetSchedulesFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Saves [schedule], new or edited, on [targets], and sets its next run. An edit keeps how the
     * last run went; nothing is saved without a name or a target.
     */
    internal fun saveFleetSchedule(schedule: FleetScheduleEntity, targets: FleetTargets) {
        val name = schedule.name.trim().take(FleetTargets.MAX_NAME)
        if (name.isEmpty() || targets.isEmpty) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val previous = schedule.id.takeIf { it > 0 }?.let { repository.fleetSchedule(it) }
            val picks = targets.toSet(name)
            val id = repository.saveFleetSchedule(
                schedule.copy(
                    name = name,
                    mode = picks.mode, serverIds = picks.serverIds, groups = picks.groups, tags = picks.tags, allTags = picks.allTags,
                    notify = RunNotify.of(schedule.notify),
                    createdAt = previous?.createdAt ?: now,
                    nextRunAt = previous?.nextRunAt,
                    lastRunAt = previous?.lastRunAt,
                    lastOutcome = previous?.lastOutcome,
                    lastDetail = previous?.lastDetail.orEmpty(),
                    lastRunKey = previous?.lastRunKey,
                ),
            )
            FleetSchedules.apply(getApplication(), repository, id, now)
        }
    }

    fun setFleetScheduleEnabled(id: Int, enabled: Boolean) {
        viewModelScope.launch {
            repository.setFleetScheduleEnabled(id, enabled)
            FleetSchedules.apply(getApplication(), repository, id)
        }
    }

    /** Deletes schedule [id]; a run of it in progress stops. */
    fun deleteFleetSchedule(id: Int) {
        viewModelScope.launch {
            repository.deleteFleetSchedule(id)
            // With the schedule gone, its jobs go, in turn with the app start's reconcile.
            FleetSchedules.apply(getApplication(), repository, id)
        }
    }

    /** Runs schedule [id] once now, in the background; its run shows in Fleet's history. False when Android refused. */
    fun runFleetScheduleNow(id: Int): Boolean = FleetSchedules.runNow(getApplication(), id)

    var broadcastCommandText by mutableStateOf("")
    /**
     * The saved script Broadcast's command came from, so a run skips hosts its target OS or system
     * rules out. It stops applying once the command text no longer matches the script.
     */
    var broadcastPreset by mutableStateOf<QuickScriptEntity?>(null)
    var isBroadcastExecuting by mutableStateOf(false)
    val broadcastResults = mutableStateListOf<BroadcastResultItem>()
    private var broadcastJob: Job? = null

    // SFTP SCREEN FILE BROWSER
    var activeSftpTab by mutableStateOf(0) // 0: Bookmarks, 1: SFTP files, 2: Shares, 3: Transfers
    val sftpTransfers = mutableStateListOf<SftpTransferItem>()

    // ── Transfer cancellation ──
    // Cancel requests are flag-based, checked from inside every transfer's progress callback (the
    // callbacks run on the transfer's own IO thread at least every 64 KiB / 150 ms). That gives
    // per-file semantics — cancelling one row of a batch upload lets the remaining files continue —
    // and works identically across SFTP/SMB/FTP/WebDAV without needing to interrupt blocking IO.
    private val cancelledTransferIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val activeTransferAborters = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()

    /** Thrown from a progress callback to abort the surrounding stream copy. */
    private class TransferCancelledException : RuntimeException("Transfer cancelled")

    fun cancelSftpTransfer(id: String) {
        if (sftpTransfers.any { it.id == id && it.status == SftpTransferStatus.InProgress }) {
            cancelledTransferIds.add(id)
            activeTransferAborters[id]?.invoke()
        }
    }

    fun cancelAllRunningTransfers() {
        sftpTransfers.filter { it.status == SftpTransferStatus.InProgress }
            .forEach {
                cancelledTransferIds.add(it.id)
                activeTransferAborters[it.id]?.invoke()
            }
    }

    /** Progress callback for [transferId] that also aborts the copy once a cancel is requested. */
    private fun transferProgress(transferId: String): (Long, Long) -> Unit = { done, total ->
        if (transferId in cancelledTransferIds) throw TransferCancelledException()
        updateSftpTransferProgress(transferId, done, total)
    }
    var edittingSftpFile by mutableStateOf<SftpFile?>(null)
    var edittingSftpFilePath by mutableStateOf("")
    /** The open SFTP editor's unsaved text, kept here so locking or a rotation cannot lose it. */
    val sftpEditorDraft = EditorDraftSlot()
    var networkShareScanRunning by mutableStateOf(false); private set
    var networkShareScanStatus by mutableStateOf<String?>(null); private set
    var networkShareScanCidr by mutableStateOf("")
    val networkShareScanHits = mutableStateListOf<NetworkShareScanHit>()
    // Fraction of the scan's probes answered, or null before the targets are known. A sweep of 254
    // addresses takes long enough that a spinner alone reads as a hang.
    var networkShareScanProgress by mutableStateOf<Float?>(null); private set
    private var networkShareScanCidrPrefilled = false

    // The Network Shares tab's last save, delete or check result, shown above the list. The scan
    // dialog has its own status line; this one is seen without opening it.
    var networkShareMessage by mutableStateOf<String?>(null); private set
    var networkShareMessageIsError by mutableStateOf(false); private set

    fun dismissNetworkShareMessage() { networkShareMessage = null }

    private fun showNetworkShareMessage(message: String, isError: Boolean = false) {
        networkShareMessage = message
        networkShareMessageIsError = isError
    }

    /**
     * Prefills the scan's subnet once, from an address the user already saved: the subnet they want
     * is almost always the one their existing shares are on. Left blank when there is nothing to
     * infer from, which scans this device's own network.
     */
    fun prepareNetworkShareScan(shares: List<NetworkShareEntity>) {
        if (networkShareScanCidrPrefilled || networkShareScanCidr.isNotBlank()) return
        networkShareScanCidrPrefilled = true
        shares.firstNotNullOfOrNull { scanPrefixOf(it.address) }?.let { networkShareScanCidr = "$it.0/24" }
    }

    /**
     * Protocols the LAN share scanner probes — a noise filter for networks where, say, every
     * printer answers on 80/443 as "WebDAV". Persisted; defaults to everything. At least one
     * protocol always stays enabled (a scan for nothing is a no-op that just looks broken).
     */
    val networkShareScanProtocols = mutableStateListOf("SMB", "FTP", "SFTP", "NFS", "WEBDAV")

    fun toggleShareScanProtocol(protocol: String) {
        if (protocol in networkShareScanProtocols) {
            if (networkShareScanProtocols.size <= 1) return
            networkShareScanProtocols.remove(protocol)
        } else {
            networkShareScanProtocols.add(protocol)
        }
        viewModelScope.launch {
            repository.insertSetting("share_scan_protocols", networkShareScanProtocols.joinToString(","))
        }
    }

    // ── Network share browsing (file browser over SMB/FTP/SFTP/WebDAV) ──
    var browsingShare by mutableStateOf<NetworkShareEntity?>(null); private set
    var sharePath by mutableStateOf(""); private set
    var shareEntries by mutableStateOf<List<SftpFile>>(emptyList()); private set
    var shareLoading by mutableStateOf(false); private set
    var shareError by mutableStateOf<String?>(null); private set
    /** Transient success/info banner for share browser actions. */
    var shareStatus by mutableStateOf<String?>(null)
    /** True while a share mutation (mkdir/rename/delete) runs, to gate those buttons. */
    var shareOpRunning by mutableStateOf(false); private set
    /** True while share SAF uploads/downloads run, so the browser can show an inline indicator. */
    var shareTransferRunning by mutableStateOf(false); private set
    /** Connection for the active browsing session; owned here, closed on exit/switch/clear. */
    private var shareClient: RemoteFsClient? = null
    private var shareClientShareId: Int? = null
    /** The route [shareClient] was opened over. */
    private var shareClientRoute: ShareRoute = ShareRoute.DIRECT
    private val shareClientDialLock = Mutex()
    /** Invalidates a client that finishes dialing after its browser was closed or switched. */
    private var shareBrowserGeneration = 0L
    /** Snapshot/transaction/compensation must be single-flight across restore requests. */
    private val backupRestoreMutex = Mutex()
    private var shareJob: Job? = null
    private var networkShareAvailabilityJob: Job? = null
    private var networkShareAvailabilityRunning = false

    // ── Cross-endpoint clipboard: copy/paste between shares and SFTP hosts, both directions ──
    var crossClipboard by mutableStateOf<List<RemoteFileRef>>(emptyList()); private set
    var crossClipboardIsMove by mutableStateOf(false); private set
    var crossPasteRunning by mutableStateOf(false); private set
    /**
     * Opt-in: recurse into folders when pasting across endpoints. Off by default because a deep tree
     * is many round-trips over two connections and can move a lot of data; the user turns it on per
     * paste from the clipboard bar. Persisted so the choice sticks across sessions.
     */
    var crossPasteRecurseFolders by mutableStateOf(false)
        private set
    fun toggleCrossPasteRecurseFolders(enabled: Boolean) {
        crossPasteRecurseFolders = enabled
        viewModelScope.launch { repository.insertSetting("cross_paste_recurse", enabled.toString()) }
    }
    /** Live progress for a running recursive paste: files done + current path (null when idle). */
    var crossPasteProgress by mutableStateOf<String?>(null); private set

    // ── Batch transfer position: "file X of N" for any sequential multi-file operation ──
    // Batches (multi-upload, multi-download, cross-endpoint paste) run one file at a time, so the
    // aggregate banner would otherwise always read "1 file" with no sense of overall position.
    // Keyed per batch so overlapping batches (e.g. an SFTP upload while a share download runs)
    // aggregate cleanly instead of clobbering each other's counters.
    private val transferBatches = androidx.compose.runtime.mutableStateMapOf<Long, Pair<Int, Int>>()
    private val transferBatchIdGen = java.util.concurrent.atomic.AtomicLong(0)
    val transferBatchTotal: Int get() = transferBatches.values.sumOf { it.first }
    val transferBatchDone: Int get() = transferBatches.values.sumOf { it.second }
    private fun beginTransferBatch(total: Int): Long {
        val id = transferBatchIdGen.incrementAndGet()
        transferBatches[id] = total to 0
        return id
    }
    private fun advanceTransferBatch(id: Long) {
        val (total, done) = transferBatches[id] ?: return
        transferBatches[id] = total to (done + 1).coerceAtMost(total)
    }
    private fun endTransferBatch(id: Long) { transferBatches.remove(id) }

    // ── LIVE REMOTE DATA (real SSH; replaces the old in-memory simulator) ──
    var dockerContainers by mutableStateOf<List<SimContainer>>(emptyList()); private set
    var dockerImages by mutableStateOf<List<SimDockerImage>>(emptyList()); private set
    var dockerVolumes by mutableStateOf<List<SimDockerVolume>>(emptyList()); private set
    var dockerNetworks by mutableStateOf<List<SimDockerNetwork>>(emptyList()); private set
    var dockerLoading by mutableStateOf(false); private set
    var dockerError by mutableStateOf<String?>(null); private set
    // Usable container runtimes on the selected host ("docker"/"podman"); refreshed by loadDocker.
    // When both are present the compose builder offers a runtime picker for new stacks.
    var availableContainerRuntimes by mutableStateOf<Set<String>>(emptySet()); private set
    // Registry-known compose stacks on the selected host with NO containers in `ps -a` — i.e.
    // taken down via `compose down`, which erases the daemon's every trace of the project.
    // Sourced from the app-side stack registry (see StackRegistryEntity); refreshed by loadDocker.
    var downedStacks by mutableStateOf<List<StackRegistryEntity>>(emptyList()); private set
    // The Images and Volumes tabs' multi-select, and which stacks show their services. Each is kept
    // per host, unlike the lists above, which are refetched: switching hosts and back finds them as
    // they were, and nothing picked on one host is acted on while another is shown.
    val imageSelection = HostSelection()
    val volumeSelection = HostSelection()
    val expandedStacks = HostSelection()

    var activeInfraTab by mutableStateOf(0)
    // Network Tools subtab (see NetworkTab). Held in the VM (not local screen state) so the global
    // horizontal swipe gesture can page between them.
    var activeNetworkTab by mutableStateOf(0)
    // Alerts (0: Active, 1: Rules, 2: History) and Scripts (0: Quick scripts, 1: Fleet commands)
    // subtabs, VM-held for the same swipe-paging reason as activeNetworkTab.
    var activeAlertsTab by mutableStateOf(0)
    var activeScriptsTab by mutableStateOf(0)
    // Bumped to force every WoL target's status dot to re-ping immediately (pull-to-refresh on the WoL
    // tab), so the user can check whether a woken host has come back online without waiting for the dot's
    // own 10s poll. The dots key their LaunchedEffect on this value.
    var wolStatusRefreshTick by mutableStateOf(0)
        private set
    /**
     * One host's Compose Builder work: the draft as edited, the [baseline] it was opened from (what
     * the edits are diffed against when deployed), and the raw-YAML editor's state, which is kept
     * here so rotation or multi-window recreation cannot discard edits.
     */
    private data class ComposeDraftSlot(
        val draft: com.jetsetslow.omniterm.ui.ComposeStackDraft,
        val baseline: com.jetsetslow.omniterm.ui.ComposeStackDraft,
        val generation: Int,
        val rawText: String? = null,
        val rawMode: Boolean = false,
        val rawSeedKey: String? = null,
    )

    /**
     * Compose drafts by host. Switching hosts keeps each host's unsaved draft for when the user comes
     * back, even while that host is offline; only the Builder's own Clear or Back discards one.
     */
    private val composeDrafts = mutableStateMapOf<Int, ComposeDraftSlot>()
    private var composeDraftGenerations = 0
    private val composeHostId: Int? get() = selectedServerId ?: selectedServer?.id
    private val activeComposeSlot: ComposeDraftSlot? get() = composeHostId?.let { composeDrafts[it] }

    /** The selected host's draft. */
    val activeComposeDraft: com.jetsetslow.omniterm.ui.ComposeStackDraft? get() = activeComposeSlot?.draft
    /** What [activeComposeDraft] was opened from. */
    val activeComposeBaseline: com.jetsetslow.omniterm.ui.ComposeStackDraft? get() = activeComposeSlot?.baseline
    /** Host owning the current draft; prevents delayed Compose effects crossing hosts. */
    val activeComposeServerId: Int? get() = composeHostId?.takeIf { it in composeDrafts }
    /** Unique to one draft on one host, so the Builder re-seeds when either changes. */
    val activeComposeGeneration: Int get() = activeComposeSlot?.generation ?: -1
    val activeComposeRawText: String? get() = activeComposeSlot?.rawText
    val activeComposeRawMode: Boolean get() = activeComposeSlot?.rawMode ?: false
    val activeComposeRawSeedKey: String? get() = activeComposeSlot?.rawSeedKey

    fun beginComposeDraft(draft: com.jetsetslow.omniterm.ui.ComposeStackDraft) {
        val host = composeHostId ?: return
        composeDrafts[host] = ComposeDraftSlot(draft = draft, baseline = draft, generation = ++composeDraftGenerations)
    }

    fun updateComposeDraft(
        generation: Int,
        draft: com.jetsetslow.omniterm.ui.ComposeStackDraft,
    ) {
        val host = composeHostId ?: return
        val slot = composeDrafts[host]?.takeIf { it.generation == generation } ?: return
        composeDrafts[host] = slot.copy(draft = draft)
    }

    fun rememberComposeRawState(seedKey: String, text: String, rawMode: Boolean) {
        val host = composeHostId ?: return
        val slot = composeDrafts[host] ?: return
        if (slot.rawSeedKey == seedKey && slot.rawText == text && slot.rawMode == rawMode) return
        composeDrafts[host] = slot.copy(rawSeedKey = seedKey, rawText = text, rawMode = rawMode)
    }

    fun clearActiveComposeDraft() {
        composeHostId?.let { composeDrafts.remove(it) }
    }

    /**
     * Whether [serverId] holds Compose edits not yet deployed. Containers keeps such a host in its
     * picker while it is offline, so the user can go back to the draft.
     */
    fun hasUnsavedComposeDraft(serverId: Int): Boolean {
        val slot = composeDrafts[serverId] ?: return false
        if (slot.draft != slot.baseline) return true
        val baselineText = slot.baseline.originalText ?: com.jetsetslow.omniterm.ui.generateDockerComposeYaml(slot.baseline)
        return slot.rawMode && slot.rawText != null && slot.rawText != baselineText
    }

    // ── Shared live-action output panel ──
    // Every button-triggered remote action (service start/stop/restart, Docker container and stack
    // actions, container logs, process kill, quick scripts) streams its combined output here, shown
    // in one global panel (see ActionStreamDialog).
    var actionStreamOutput by mutableStateOf("")
    var actionStreamTitle by mutableStateOf("")
    /** True while an action command is actively streaming output. */
    var actionStreamRunning by mutableStateOf(false)
    // Tracks the in-flight action coroutine plus a monotonically-increasing token. Closing the
    // panel (or starting a new action) bumps the epoch so late chunks from a cancelled stream
    // can't reopen the panel or bleed into the next action's output.
    private var actionStreamJob: Job? = null
    // Read from the execStream onChunk callback (IO dispatcher) and written from Main, so it must
    // be volatile for the late-chunk guard to observe the latest epoch across threads.
    @Volatile private var actionStreamEpoch = 0

    var processes by mutableStateOf<List<SimProcess>>(emptyList()); private set
    /** Whether the host reported per-process disk use, so the Disk column and sort apply. */
    var processDiskReported by mutableStateOf(false); private set
    /** Whether the host reported a GPU use source, so the GPU column and sort apply. */
    var processGpuReported by mutableStateOf(false); private set
    /** A tool the host lacks that would add to the list, offered for install above it. */
    var processMissingTool by mutableStateOf<HostTool?>(null); private set
    var processesLoading by mutableStateOf(false); private set

    var services by mutableStateOf<List<SimService>>(emptyList()); private set
    var servicesLoading by mutableStateOf(false); private set
    /** True when the host runs neither systemd nor OpenRC, so the tab can say why it is empty. */
    var servicesUnsupported by mutableStateOf(false); private set
    var serviceActionFeedback by mutableStateOf<String?>(null)

    /** A privileged action waiting on the sudo check, and the name of the host it would run on. */
    class PendingSudoAction(val hostName: String, val run: () -> Unit)

    // Every privileged action (reboot, service control, Read with sudo, installs, SFTP sudo mode)
    // waits here for the user's say-so. Non-null while the SudoAuthDialog is shown; cleared on
    // confirm or cancel. The UI renders the check and calls confirm/cancel back.
    var pendingSudoAction by mutableStateOf<PendingSudoAction?>(null); private set

    var logs by mutableStateOf<List<SimLog>>(emptyList()); private set
    var logsLoading by mutableStateOf(false); private set
    /** Host exposes no readable log source (no journalctl/logread/syslog), so the tab explains instead of showing empty. */
    var logsUnsupported by mutableStateOf(false); private set

    var hostMetrics by mutableStateOf(HostMetrics.EMPTY); private set
    var metricsLoading by mutableStateOf(false); private set

    /** User-tunable health-scoring thresholds/weights (Settings). Drives the score and breakdown. */
    var healthConfig by mutableStateOf(HealthScoringConfig.DEFAULT); private set
    /** In-memory per-host live metrics map; populated for every reachable host by telemetry polling. */
    val hostMetricsById = mutableStateMapOf<Int, HostMetrics>()

    /**
     * Instantly seed [hostMetrics] from [hostMetricsById] for [serverId] if data is already
     * available (e.g. from a recent telemetry poll). This avoids showing stale zeros for the
     * previous host while a new SSH fetch is in flight. No-op if no cached data exists yet.
     */
    fun seedHostMetricsFromCache(serverId: Int) {
        hostMetricsById[serverId]?.let { hostMetrics = it }
    }

    /** Bumped for a host each time a sample of its history is stored, so open history charts reload. */
    private val metricHistoryRevisions = mutableStateMapOf<Int, Int>()

    fun metricHistoryRevision(serverId: Int): Int = metricHistoryRevisions[serverId] ?: 0

    internal fun noteMetricHistoryChanged(serverId: Int) {
        metricHistoryRevisions[serverId] = metricHistoryRevision(serverId) + 1
    }

    /** [serverId]'s stored history for the last [days] days, up to now. */
    suspend fun loadMetricHistory(serverId: Int, days: Int): MetricHistoryWindow = withContext(Dispatchers.IO) {
        val end = System.currentTimeMillis()
        val start = end - days * DAY_MS
        MetricHistoryWindow(start, end, repository.getMetricsSince(serverId, start))
    }

    var sftpPath by mutableStateOf(""); private set
    var sftpEntries by mutableStateOf<List<SftpFile>>(emptyList()); private set
    var sftpSortOption by mutableStateOf(SftpSortOption.NameAsc); private set
    private var sftpLoadedServerId: Int? = null

    val sftpBookmarks = mutableStateListOf<String>()
    /** The host [sftpBookmarks] belongs to. */
    private var sftpBookmarksServerId: Int? = null
    var sftpLoading by mutableStateOf(false); private set
    var sftpFileCreation by mutableStateOf<String?>(null); private set
    var sftpError by mutableStateOf<String?>(null); private set
    /** Transient success/info banner for SFTP actions (save confirmed, copied, moved…). Auto-clears. */
    var sftpStatus by mutableStateOf<String?>(null)
    /** True while an edited file is being written + verified, so the editor can show a spinner. */
    var sftpSaving by mutableStateOf(false); private set

    /**
     * Whether dotfiles are listed. On by default, as before this toggle existed; for this session
     * only, like the other listing toggles.
     */
    var showSftpHidden by mutableStateOf(true)
        private set

    fun toggleSftpHidden() {
        showSftpHidden = !showSftpHidden
        // Hiding a selected dotfile would leave it selected but out of sight, so a later bulk
        // delete or move would act on something the user cannot see.
        if (!showSftpHidden) sftpSelected.removeAll { it.startsWith(".") }
    }

    /** The rows the listing shows: [sftpEntries] without dotfiles when they are hidden. */
    val sftpVisibleEntries: List<SftpFile>
        get() = if (showSftpHidden) sftpEntries else sftpEntries.filterNot { it.name.startsWith(".") }

    /** When true, directory listings also compute the total size of each subfolder (via `du`). */
    var showSftpFolderSizes by mutableStateOf(false)
    fun toggleSftpFolderSizes() {
        showSftpFolderSizes = !showSftpFolderSizes
        loadSftp(sftpPath, clearError = false)
    }

    fun chooseSftpSortOption(option: SftpSortOption) {
        sftpSortOption = option
        sftpEntries = sortSftpEntries(sftpEntries)
        saveSetting("sftp_sort", option.name)
    }

    // ── Multi-select + clipboard (copy / cut / move) ──
    /** Names (within [sftpPath]) currently selected for a bulk action; non-empty ⇒ selection mode. */
    val sftpSelected = mutableStateListOf<String>()
    val sftpSelectionMode: Boolean get() = sftpSelected.isNotEmpty()
    /** Absolute source paths staged for paste, with a flag for whether they're a move (cut) or copy. */
    var sftpClipboard by mutableStateOf<List<String>>(emptyList()); private set
    var sftpClipboardIsMove by mutableStateOf(false); private set
    /** Host the [sftpClipboard] paths live on — a paste on any other host must stream, not `cp`. */
    private var sftpClipboardServerId: Int? = null
    /** Changes whenever the local clipboard is replaced or cleared, invalidating in-flight scans. */
    private var sftpClipboardGeneration = 0L
    /** True while a paste (server-side cp/mv) is running, to gate the paste button. */
    var sftpPasteRunning by mutableStateOf(false); private set

    /** Name clashes awaiting a per-item decision; non-empty drives the conflict dialog. */
    var pasteConflicts by mutableStateOf<List<TransferConflict>>(emptyList()); private set
    /** True while the byte-level comparison for those clashes is still running. */
    var pasteConflictScanRunning by mutableStateOf(false); private set
    /**
     * Set when the host had no usable digest tool, so verdicts could not be verified by content.
     * The dialog must say so rather than implying the comparison was authoritative.
     */
    var pasteConflictUnverified by mutableStateOf(false); private set
    private data class PendingSftpPaste(
        val server: ServerEntity,
        val sources: List<String>,
        val isMove: Boolean,
        val destDir: String,
        val sudo: Boolean,
        val clipboardGeneration: Long,
    )
    private var pendingSftpPaste: PendingSftpPaste? = null

    /**
     * When true, SFTP mutations (save/copy/move/delete/mkdir/rename) and reading a file for editing
     * run as root via `sudo` over an exec channel, so protected paths (e.g. /etc) work. Uses the
     * server's stored sudo password (falling back to `sudo -n` for NOPASSWD hosts). Plain SFTP has
     * no concept of sudo, hence the exec route.
     */
    var sftpSudo by mutableStateOf(false)
    var sftpSudoConfirmDismissed by mutableStateOf(false)
    fun toggleSftpSudo() {
        if (sftpSudo) {
            sftpSudo = false
            return
        }
        val srv = selectedServer ?: return
        if (!RemoteCommands.hasUnixShell(knownOs(srv))) {
            sftpError = "Sudo mode needs a Linux, macOS or BSD host; Windows has no sudo."
            return
        }
        // Turning it on runs every file operation as root from then on, so it asks first.
        withSudoAuth(srv) { if (selectedServerId == srv.id) sftpSudo = true }
    }

    // ── In-directory search ──
    /** True while the search bar is shown in the Files tab. */
    var sftpSearchActive by mutableStateOf(false)
    var sftpSearchQuery by mutableStateOf("")
    /** Recursive = run `find` under the current directory host-side (results are full paths). */
    var sftpSearchRecursive by mutableStateOf(false); private set
    /** Wildcards = treat the query as a glob (`*`/`?`) instead of a plain substring. */
    var sftpSearchWildcard by mutableStateOf(false)
    /** Recursive search hits, or null when no recursive search has run. */
    var sftpSearchResults by mutableStateOf<List<SftpSearchHit>?>(null); private set
    var sftpSearchRunning by mutableStateOf(false); private set
    /** True when the recursive search stopped at [SFTP_SEARCH_MAX_HITS]. */
    var sftpSearchTruncated by mutableStateOf(false); private set

    // PORT SCANNER MODULE
    var portScannerTarget by mutableStateOf("")
    var portScannerRange by mutableStateOf("22,80,443,3000,5432,6379,8080,9000")
    var isPortScannerScanning by mutableStateOf(false)
    val portScannerResults = mutableStateListOf<Pair<Int, String>>()

    // DNS LOOKUP MODULE
    var dnsLookupTarget by mutableStateOf("")
    var dnsLookupType by mutableStateOf("A")
    var isDnsLookupRunning by mutableStateOf(false)
    val dnsLookupResults = mutableStateListOf<DnsRecord>()
    var dnsLookupError by mutableStateOf<String?>(null)

    // WHOIS MODULE
    var whoisTarget by mutableStateOf("")
    var isWhoisRunning by mutableStateOf(false)
    var whoisResult by mutableStateOf("")
    var whoisError by mutableStateOf<String?>(null)

    // SPEED TEST MODULE — HTTP download throughput against a chosen URL. Self-contained (no SSH
    // host needed); complements the SSH-driven iperf option below.
    // Named endpoints for the speed-test server dropdown, all HTTPS. The URL field stays editable,
    // so any custom endpoint still works.
    val speedTestServers: List<Pair<String, String>> = listOf(
        "Cloudflare — global anycast (50 MB)" to "https://speed.cloudflare.com/__down?bytes=52428800",
        "Cloudflare — global anycast (200 MB)" to "https://speed.cloudflare.com/__down?bytes=209715200",
        "Hetzner — Falkenstein, Germany (100 MB)" to "https://fsn1-speed.hetzner.com/100MB.bin",
        "Hetzner — Helsinki, Finland (100 MB)" to "https://hel1-speed.hetzner.com/100MB.bin",
        "Hetzner — Ashburn, US East (100 MB)" to "https://ash-speed.hetzner.com/100MB.bin",
        "OVH — Gravelines, France (100 MB)" to "https://proof.ovh.net/files/100Mb.dat",
        "Linode — Newark, US East (100 MB)" to "https://speedtest.newark.linode.com/100MB-newark.bin",
        "Linode — Fremont, US West (100 MB)" to "https://speedtest.fremont.linode.com/100MB-fremont.bin",
        "Linode — London, UK (100 MB)" to "https://speedtest.london.linode.com/100MB-london.bin",
        "Linode — Singapore (100 MB)" to "https://speedtest.singapore.linode.com/100MB-singapore.bin",
        "Linode — Mumbai, India (100 MB)" to "https://speedtest.mumbai1.linode.com/100MB-mumbai1.bin",
    )
    var speedTestUrl by mutableStateOf("https://speed.cloudflare.com/__down?bytes=52428800")
    var isSpeedTestRunning by mutableStateOf(false)
    private var activeSpeedTestOperationId: String? = null
    private val cancelledSpeedTestOperationIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var speedTestRunGeneration = 0L
    var speedTestError by mutableStateOf<String?>(null)
    /** Live/last measured download rate, in megabits per second. */
    var speedTestMbps by mutableStateOf<Double?>(null)
    var speedTestBytes by mutableStateOf(0L)
    var speedTestLatencyMs by mutableStateOf<Long?>(null)
    private var speedTestJob: Job? = null

    // Single session-cached LAN sweep, shared by EVERYTHING that scans the local network: the Host
    // Scan tab and every host picker (Ping / Traceroute / Port Scan / Wake-on-LAN). All surfaces read
    // the rich ScannedHost directly. Whichever screen scans first fills the cache for all the others,
    // so we never run the same sweep twice. In-memory only (per app session); an explicit rescan
    // or a stale cache refreshes it. It covers the phone's own Wi-Fi or Ethernet network at its
    // real prefix ([LanNetwork]), and runs only when someone starts it.
    var hostScanResults by mutableStateOf<List<ScannedHost>>(emptyList())
        private set
    var isLanScanInProgress by mutableStateOf(false)
        private set

    // When the shared cache was last filled. Pickers reuse cached results only while they're fresh;
    // past this window a "Scan LAN" tap re-sweeps so a tool never acts on a stale view of the network.
    var lastLanScanTime by mutableStateOf(0L)
        private set
    private val lanScanFreshnessMs = 5 * 60 * 1000L // 5 minutes

    /** The running scan: its subnet and how many of its addresses are done. Null while none runs. */
    data class LanScanProgress(val cidr: String, val done: Int, val total: Int)

    var lanScanProgress by mutableStateOf<LanScanProgress?>(null)
        private set

    /** How the last scan ended, for its result line: what it found, where it stopped, or why it did not run. */
    sealed interface LanScanOutcome {
        data class Found(val count: Int, val cidr: String) : LanScanOutcome
        data class Cancelled(val done: Int, val total: Int, val count: Int, val cidr: String) : LanScanOutcome
        data class Refused(val reason: String) : LanScanOutcome
    }

    var lanScanOutcome by mutableStateOf<LanScanOutcome?>(null)
        private set

    /** Pings per address, as typed: [LanScan.MIN_PINGS] to [LanScan.MAX_PINGS], kept from the last scan. */
    var hostScanPings by mutableStateOf(LanScan.DEFAULT_PINGS.toString())

    /** Whether a scan looks for SNMP devices ([SnmpDiscovery]); kept from the last scan. */
    var hostScanSnmp by mutableStateOf(true)

    /** The ports a scan's SNMP, SSH and Proxmox VE checks use, as typed (Host Scan's advanced options). */
    var hostScanSnmpPort by mutableStateOf(SnmpDevices.DEFAULT_PORT.toString())
    var hostScanSshPort by mutableStateOf(LanScan.SSH_PORT.toString())
    var hostScanProxmoxPort by mutableStateOf(LanScan.PROXMOX_PORT.toString())

    /** Why the scan's options as typed cannot be used, or null: the first problem, in the fields' order. */
    fun hostScanProblem(): String? =
        LanScan.pingsProblem(hostScanPings.trim().toIntOrNull())
            ?: (if (hostScanSnmp) LanScan.portProblem("SNMP", hostScanSnmpPort) else null)
            ?: LanScan.portProblem("SSH", hostScanSshPort)
            ?: LanScan.portProblem("Proxmox VE", hostScanProxmoxPort)

    /** The TCP checks of the sweeps, and SNMP discovery ([Snmp4jEngine]); replaced by tests. */
    internal var portProbe: PortProbe = EndpointPortProbe
    internal var snmpDiscovery: SnmpDiscoveryEngine = Snmp4jEngine

    // Each address's probes block while they wait (SNMP, TCP), several at once per address, so the
    // sweep has threads of its own rather than queueing behind the shared IO pool's 64.
    private val lanScanDispatcher = Dispatchers.IO.limitedParallelism(LanScan.CONCURRENCY * 4)

    private var lanScanJob: Job? = null

    /** The phone's networks, read as a scan starts ([AndroidLanLinks]); replaced by tests. */
    internal var lanLinks: suspend () -> List<LanNetwork.Link> = { AndroidLanLinks.read(getApplication()) }

    /** True when the shared LAN cache holds results recent enough to reuse without re-scanning. */
    fun isLanScanFresh(): Boolean =
        hostScanResults.isNotEmpty() && System.currentTimeMillis() - lastLanScanTime < lanScanFreshnessMs

    /**
     * Run the shared LAN sweep and cache it for every screen, unless a usable cached sweep already
     * exists and [force] is false — in which case the cache is reused without re-scanning. Pass
     * [force] = true when the user explicitly taps Scan/Rescan. A scan already in flight is joined,
     * so concurrent callers from different tabs coalesce onto the one sweep.
     */
    suspend fun refreshLanScan(force: Boolean = false) {
        if (!force && isLanScanFresh()) return
        startLanScan()?.join()
    }

    /**
     * Starts the sweep, or returns the one running. Null, with the reason in [lanScanOutcome], when
     * the pings per address cannot be used. It runs on the view model, so moving between the
     * network tools does not stop it; [cancelLanScan] does.
     */
    fun startLanScan(): Job? {
        lanScanJob?.takeIf { it.isActive }?.let { return it }
        hostScanProblem()?.let {
            lanScanOutcome = LanScanOutcome.Refused(it)
            return null
        }
        val options = LanScan.Options(
            pings = hostScanPings.trim().toInt(),
            // SNMP4J needs Android 8.0, as the SNMP screen does.
            snmp = hostScanSnmp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O,
            snmpPort = hostScanSnmpPort.trim().toInt(),
            sshPort = hostScanSshPort.trim().toInt(),
            proxmoxPort = hostScanProxmoxPort.trim().toInt(),
        )
        rememberHostScanOptions(options)
        isLanScanInProgress = true
        lanScanOutcome = null
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) { runLanScan(options) }
        lanScanJob = job
        job.start()
        return job
    }

    /**
     * Stops the running sweep at once: the screen says where it stopped, and keeps what it had
     * found. A probe already waiting for its answer is left to time out, unseen.
     */
    fun cancelLanScan() {
        val job = lanScanJob?.takeIf { it.isActive } ?: return
        lanScanJob = null
        job.cancel()
        val progress = lanScanProgress
        val found = lanScanFound.values.sortedWith(scannedOrder)
        hostScanResults = found
        lastLanScanTime = 0L
        lanScanOutcome = progress?.let { LanScanOutcome.Cancelled(it.done, it.total, found.size, it.cidr) }
        lanScanProgress = null
        isLanScanInProgress = false
    }

    // What the running sweep has found so far, by address, for its live list and a cancel.
    private val lanScanFound = java.util.concurrent.ConcurrentHashMap<String, ScannedHost>()
    private val scannedOrder = compareBy<ScannedHost> { host ->
        host.ip.split('.').fold(0L) { acc, part -> acc * 256 + (part.toLongOrNull() ?: 0L) }
    }

    private fun rememberHostScanOptions(options: LanScan.Options) = viewModelScope.launch {
        repository.insertSetting(HOST_SCAN_PINGS_KEY, options.pings.toString())
        repository.insertSetting(HOST_SCAN_SNMP_KEY, hostScanSnmp.toString())
        repository.insertSetting(HOST_SCAN_PORTS_KEY, listOf(options.snmpPort, options.sshPort, options.proxmoxPort).joinToString(","))
    }

    private suspend fun runLanScan(options: LanScan.Options) {
        val me = currentCoroutineContext()[Job]
        fun current() = lanScanJob === me
        val operationId = "lan-scan-${UUID.randomUUID()}"
        var notified = false
        var succeeded = false
        try {
            val scope = LanNetwork.scope(lanLinks())
            if (scope !is LanNetwork.Scope.Subnet) {
                if (current()) lanScanOutcome = LanScanOutcome.Refused((scope as LanNetwork.Scope.Refused).reason)
                return
            }
            LongOperationNotifications.start(getApplication(), operationId, "Scanning local network", destination = "network")
            notified = true
            lanScanFound.clear()
            val done = java.util.concurrent.atomic.AtomicInteger()
            lanScanProgress = LanScanProgress(scope.cidr, 0, scope.hosts.size)
            // The live count and list, a few times a second, on the main thread.
            val ticker = viewModelScope.launch {
                while (isActive) {
                    delay(200)
                    if (!current()) break
                    lanScanProgress = LanScanProgress(scope.cidr, done.get(), scope.hosts.size)
                    hostScanResults = lanScanFound.values.sortedWith(scannedOrder)
                }
            }
            val found = try {
                scanHosts(scope, options) { finished, _ -> done.set(finished) }
            } finally {
                ticker.cancel()
            }
            if (!current()) return
            hostScanResults = found
            lastLanScanTime = System.currentTimeMillis()
            lanScanOutcome = LanScanOutcome.Found(found.size, scope.cidr)
            succeeded = true
        } finally {
            withContext(NonCancellable) {
                if (current()) {
                    lanScanJob = null
                    lanScanProgress = null
                    isLanScanInProgress = false
                }
                if (notified) LongOperationNotifications.finish(getApplication(), operationId, succeeded)
            }
        }
    }

    // TERMINAL EMULATOR SHELL STATE (interactive PTY shell)
    private var termCols = 80
    private var termRows = 24

    // Parallel multi-session management
    val activeSessions get() = TerminalSessionManager.activeSessions
    var restorablePersistentSessions by mutableStateOf<List<com.jetsetslow.omniterm.data.PersistentSessionEntity>>(emptyList()); private set

    /** Saved tmux sessions not open in a tab right now: the ones to offer for resuming. */
    val resumableSavedSessions: List<com.jetsetslow.omniterm.data.PersistentSessionEntity>
        get() = restorablePersistentSessions.filter { saved ->
            activeSessions.none { it.persistent && it.serverId == saved.serverId && it.tmuxName == saved.tmuxName }
        }
    var currentSessionId: String?
        get() = TerminalSessionManager.currentSessionId
        set(value) { TerminalSessionManager.currentSessionId = value }
    val currentSession: ShellSession? get() = activeSessions.find { it.id == currentSessionId }

    // ── MultiSSH (split-screen) ──
    // activeSshTab: 0 = single-session terminal, 1 = split view with up to two panes.
    // Pane 1/2 track their own session ids; the focused pane receives keyboard + key-bar input.
    var activeSshTab: Int
        get() = TerminalSessionManager.activeSshTab
        set(value) { TerminalSessionManager.activeSshTab = value }
    var multiSshSessionId1: String?
        get() = TerminalSessionManager.multiSshSessionId1
        set(value) { TerminalSessionManager.multiSshSessionId1 = value }
    var multiSshSessionId2: String?
        get() = TerminalSessionManager.multiSshSessionId2
        set(value) { TerminalSessionManager.multiSshSessionId2 = value }
    val multiSshSession1: ShellSession? get() = activeSessions.find { it.id == multiSshSessionId1 }
    val multiSshSession2: ShellSession? get() = activeSessions.find { it.id == multiSshSessionId2 }
    var multiSshLayout: com.jetsetslow.omniterm.ui.MultiSshLayout
        get() = TerminalSessionManager.multiSshLayout
        set(value) { TerminalSessionManager.multiSshLayout = value }
    var multiSshFocusedPane: Int
        get() = TerminalSessionManager.multiSshFocusedPane
        set(value) { TerminalSessionManager.multiSshFocusedPane = value }
    private val pendingMultiSshConnections = ArrayDeque<Pair<Int, Int>>()

    val isMultiSsh: Boolean get() = activeSshTab == 1
    val focusedTerminalSession: ShellSession?
        get() = if (isMultiSsh) multiSshPaneSession(multiSshFocusedPane) else currentSession
    val terminalActionSession: ShellSession?
        get() = focusedTerminalSession ?: if (isMultiSsh) (multiSshSession1 ?: multiSshSession2) else null

    /**
     * The foreground session that still needs a decision before leaving the terminal screen.
     * Unlike [terminalActionSession], this ignores a pane whose remote shell has already exited but
     * whose main-thread cleanup has not run yet, and falls through to the other live split pane.
     */
    val terminalNavigationSession: ShellSession?
        get() {
            fun ShellSession.isLive() = isLiveTerminalForNavigation(
                isConnected = isConnected,
                remoteExited = session.remoteExited.value,
                exitStatus = session.exitStatus.value,
            )

            if (!isMultiSsh) return currentSession?.takeIf { it.isLive() }
            val focused = multiSshPaneSession(multiSshFocusedPane)
            if (focused?.isLive() == true) return focused
            return sequenceOf(multiSshSession1, multiSshSession2)
                .filterNotNull()
                .firstOrNull { it.isLive() }
        }

    private fun foregroundTerminalIdsNeedingDecision(): List<String> {
        val attachedIds = if (isMultiSsh) {
            listOf(multiSshSessionId1, multiSshSessionId2)
        } else {
            listOf(currentSessionId)
        }
        return terminalNavigationSessionIds(
            attachedIds = attachedIds,
            candidates = activeSessions.map { shell ->
                TerminalNavigationCandidate(
                    id = shell.id,
                    isConnected = shell.isConnected,
                    reconnecting = shell.reconnecting,
                    userClosed = shell.userClosed,
                    remoteExited = shell.session.remoteExited.value,
                    exitStatus = shell.session.exitStatus.value,
                )
            },
        )
    }

    /** Sessions captured by the current one-shot leave-terminal transaction, in pane order. */
    val pendingTerminalNavigationSessions: List<ShellSession>
        get() = pendingTerminalNavigationSessionIds.mapNotNull { id -> activeSessions.find { it.id == id } }

    /** The session for [pane] (1 or 2), or null if that pane is empty. */
    fun multiSshPaneSession(pane: Int): ShellSession? = if (pane == 1) multiSshSession1 else multiSshSession2

    /**
     * Enter split view. Seeds pane 1 with the current single-session terminal (if any) and pane 2
     * with the next distinct active session, so a user who was already in a session lands in a
     * populated split rather than two empty panes. Focus starts on pane 1.
     */
    fun enterMultiSsh() {
        if (activeSshTab == 1) return
        val primary = currentSessionId
        multiSshSessionId1 = primary
        // Pane 2 defaults to another live session if one exists; otherwise it stays empty and shows
        // its own connect prompt.
        multiSshSessionId2 = activeSessions.firstOrNull { it.id != primary && it.isConnected }?.id
        multiSshFocusedPane = 1
        activeSshTab = 1
    }

    /** Leave split view. The focused pane's session becomes the single-session current session. */
    fun exitMultiSsh() {
        if (activeSshTab == 0) return
        pendingMultiSshConnections.clear()
        val keep = multiSshPaneSession(multiSshFocusedPane)?.id
            ?: multiSshSessionId1 ?: multiSshSessionId2
        activeSshTab = 0
        if (keep != null) currentSessionId = keep
        multiSshFocusedPane = 1
    }

    fun setMultiSshFocus(pane: Int) {
        if (pane != 1 && pane != 2) return
        multiSshFocusedPane = pane
        // Keep selectedServer in step with the focused pane so the header/connect prompt and any
        // "NEW SESSION → <server>" affordance target the pane the user is actually looking at.
        multiSshPaneSession(pane)?.let { selectedServerId = it.serverId }
    }

    fun swapMultiSshPanes() {
        val a = multiSshSessionId1
        multiSshSessionId1 = multiSshSessionId2
        multiSshSessionId2 = a
    }

    /** Assign an existing active session into a pane (used by the split-view session picker). */
    fun assignMultiSshPane(pane: Int, sessionId: String?) {
        if (pane != 1 && pane != 2) return
        val otherSessionId = if (pane == 1) multiSshSessionId2 else multiSshSessionId1
        // One PTY cannot own two independently sized/rendered panes. Keep the invariant in the
        // model as well as the picker so stale UI events cannot duplicate a session.
        if (sessionId != null && sessionId == otherSessionId) return
        if (pane == 1) multiSshSessionId1 = sessionId else multiSshSessionId2 = sessionId
        if (sessionId != null) {
            // Assigned to a visible pane: it is no longer backgrounded.
            activeSessions.find { it.id == sessionId }?.backgroundedAtMs = null
            setMultiSshFocus(pane)
        }
    }

    /**
     * Open two selected hosts directly in split view. Existing live sessions are reused; any
     * missing sessions are connected one at a time because the SSH setup flow (including host-key
     * and tmux prompts) intentionally has a single foreground owner.
     */
    fun openMultiSshForServers(serverIds: List<Int>) {
        val selected = serverIds.distinct().take(2)
        if (selected.size != 2 || isTerminalConnecting) return

        val srv1 = servers.value.find { it.id == selected[0] }
        val srv2 = servers.value.find { it.id == selected[1] }
        if (srv1 != null && srv2 != null) {
            runCatching { ShortcutHelper.pushSplitTerminalShortcut(getApplication(), srv1, srv2) }
        }

        pendingMultiSshConnections.clear()
        activeSshTab = 1
        multiSshSessionId1 = null
        multiSshSessionId2 = null
        multiSshFocusedPane = 1

        val assignedSessionIds = mutableSetOf<String>()
        selected.forEachIndexed { index, serverId ->
            val pane = index + 1
            val existing = activeSessions.firstOrNull {
                it.serverId == serverId && it.isConnected && it.id !in assignedSessionIds
            }
            if (existing != null) {
                assignedSessionIds.add(existing.id)
                if (pane == 1) multiSshSessionId1 = existing.id else multiSshSessionId2 = existing.id
            } else if (servers.value.any { it.id == serverId }) {
                pendingMultiSshConnections.addLast(pane to serverId)
            }
        }
        startNextMultiSshConnection()
    }

    private fun startNextMultiSshConnection() {
        if (isTerminalConnecting || !isMultiSsh) return
        while (pendingMultiSshConnections.isNotEmpty()) {
            val (pane, serverId) = pendingMultiSshConnections.removeFirst()
            if (multiSshPaneSession(pane) != null) continue
            val server = servers.value.find { it.id == serverId } ?: continue
            multiSshFocusedPane = pane
            selectedServerId = serverId
            connectTerminal(server, forceDisablePersistence = false) { connected ->
                if (connected) startNextMultiSshConnection() else pendingMultiSshConnections.clear()
            }
            return
        }
        multiSshFocusedPane = if (multiSshSession1 != null) 1 else 2
    }

    /** Clear a pane's session id when its session is torn down, so a stale id doesn't linger. */
    private fun clearMultiSshRefsFor(sessionId: String) {
        if (multiSshSessionId1 == sessionId) multiSshSessionId1 = null
        if (multiSshSessionId2 == sessionId) multiSshSessionId2 = null
    }

    val isTerminalConnected: Boolean get() = terminalNavigationSession != null
    var isTerminalConnecting by mutableStateOf(false)
    // Errors from connects that never produced a session (bad creds, host down, …), each kept for
    // the host it was for. Unlike [terminalDisconnectError] they are not tied to a session, so they
    // can surface on the connect prompt.
    private val connectErrors = mutableStateMapOf<Int, String>()

    /**
     * The failed connect the Term screen shows: the selected host's own, else one that belongs to
     * no saved host (Quick connect, Telnet, serial, a deleted host). Another host's never shows
     * here (owner, 2026-11-23), and a host's own shows again on return until it is dismissed,
     * retried or the host is deleted. Setting it sets the selected host's.
     */
    var terminalConnectError: String?
        get() = connectErrors[selectedServerId ?: APP_WIDE_ERROR] ?: connectErrors[APP_WIDE_ERROR]
        set(value) = setConnectError(selectedServerId, value)

    /** Keeps [message] as host [serverId]'s failed connect; null clears it. A null or unsaved id is no saved host's. */
    internal fun setConnectError(serverId: Int?, message: String?) {
        val key = serverId?.takeIf { it > 0 } ?: APP_WIDE_ERROR
        if (message == null) connectErrors.remove(key) else connectErrors[key] = message
    }

    /** Whether host [serverId] has its own failed connect kept. */
    fun hasOwnConnectError(serverId: Int): Boolean = serverId in connectErrors

    /** Which kept error [terminalConnectError] shows now. */
    private fun shownConnectErrorKey(): Int =
        selectedServerId?.takeIf { it in connectErrors } ?: APP_WIDE_ERROR
    private var terminalTmuxRetry: HostTmuxSession? = null
    var terminalConnectionFailure by mutableStateOf<SshConnectionFailure?>(null)
        private set
    private val _terminalConnectionState = MutableStateFlow<TerminalConnectionState>(TerminalConnectionState.Idle)
    val terminalConnectionState: StateFlow<TerminalConnectionState> = _terminalConnectionState.asStateFlow()
    val terminalDisconnectError: String? get() = terminalActionSession?.disconnectError ?: terminalConnectError
    var hostKeyChangedServer by mutableStateOf<com.jetsetslow.omniterm.data.ServerEntity?>(null)
    // Set when the user asks to connect to a host whose last probe found the SSH port unreachable.
    // The status can be stale, so we warn-and-confirm rather than hard-block; null = no prompt.
    var offlineConnectPromptServer by mutableStateOf<com.jetsetslow.omniterm.data.ServerEntity?>(null)
    var pendingHostKeyApproval by mutableStateOf<com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest?>(null)

    /** A host's sign-in questions (a one-time code) waiting for the user; [InteractiveAuthDialog] shows them. */
    var pendingInteractiveAuth by mutableStateOf<PendingInteractiveAuth?>(null)
        private set
    // One host's questions at a time: a second connection's wait for the first dialog to close.
    private val interactiveAuthTurn = Mutex()

    /** A security key job waiting for the user's key; [SecurityKeyDialog] shows it. */
    var pendingSecurityKey by mutableStateOf<PendingSecurityKey?>(null)
        private set

    /**
     * Asks the user [hostName]'s sign-in questions beyond the saved password, and for a touch of
     * their security key, for a connection the user started: a terminal, Test connection, Files.
     * Background work passes none.
     */
    private fun interactiveAuthFor(hostName: String) = object : InteractiveAuth {
        override suspend fun answer(request: InteractiveAuthRequest): List<String>? = interactiveAuthTurn.withLock {
            val pending = PendingInteractiveAuth(hostName, request)
            withContext(Dispatchers.Main) { pendingInteractiveAuth = pending }
            try {
                pending.reply.await()
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (pendingInteractiveAuth === pending) pendingInteractiveAuth = null
                }
            }
        }

        override suspend fun signWithSecurityKey(request: SecurityKeySignRequest): SecurityKeyAssertion? =
            useSecurityKey(
                if (request.forwarded) {
                    SecurityKeyJob.Forwarded(hostName, request.forwardedUser)
                } else {
                    SecurityKeyJob.SignIn(hostName, request.destination)
                },
                request.key.requiresPin,
            ) { session, pin, state ->
                SecurityKeyCtap.sign(session, request, pin, state)
            }
    }

    /** Has the user's security key do [work] for [job]; null when they cancelled. One job at a time. */
    private suspend fun <T : Any> useSecurityKey(
        job: SecurityKeyJob,
        pinUpFront: Boolean,
        work: (Ctap2Session, CharArray?, CommandState) -> T,
    ): T? = interactiveAuthTurn.withLock {
        val pending = PendingSecurityKey(job, pinUpFront, work)
        withContext(Dispatchers.Main) { pendingSecurityKey = pending }
        try {
            @Suppress("UNCHECKED_CAST")
            pending.reply.await() as T?
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                if (pendingSecurityKey === pending) pendingSecurityKey = null
            }
        }
    }

    /** What the security key did for [pending], or null when the user cancelled. */
    fun finishSecurityKey(pending: PendingSecurityKey, result: Any?) {
        pending.reply.complete(result)
        if (pendingSecurityKey === pending) pendingSecurityKey = null
    }

    /** The dialog's answers, in its questions' order, or null when the user cancelled. */
    fun answerInteractiveAuth(answers: List<String>?) {
        pendingInteractiveAuth?.reply?.complete(answers)
        pendingInteractiveAuth = null
    }
    // Approvals beyond the one on screen wait here (first fleet probe can surface several at
    // once); approveHostKey() pops the next so every blocked JSch thread eventually gets an answer.
    private val hostKeyApprovalQueue = ArrayDeque<com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest>()
    private val hostKeyApprovalOwner = Any()
    @Volatile private var acceptsHostKeyApprovals = true
    var terminalConnectionPhase by mutableStateOf("Connecting…")
    private var terminalConnectJob: kotlinx.coroutines.Job? = null
    // Monotonic ownership token: a cancelled blocking JSch attempt may unwind after a newer attempt
    // has started, but it must never clear or overwrite the newer attempt's UI/session state.
    private var terminalConnectGeneration = 0L

    // In-app review nudge: set once when the user's 3rd SSH session connects, consumed by
    // MainActivity which hands it to the flavor-specific review flow (no-op on openSource).
    var reviewPromptDue by mutableStateOf(false)
        private set
    private var sshSuccessCount = 0
    private var reviewPromptShown = false

    private fun noteSuccessfulSshSession() {
        val count = ++sshSuccessCount
        viewModelScope.launch { repository.insertSetting("ssh_success_count", count.toString()) }
        if (count >= 3 && !reviewPromptShown) {
            reviewPromptShown = true
            viewModelScope.launch { repository.insertSetting("review_prompt_shown", "true") }
            reviewPromptDue = true
        }
    }

    private suspend fun markServerReachableAfterSsh(srv: ServerEntity) {
        if (srv.id <= 0) return
        noteFreshSshEvidence(srv.id)
        withContext(Dispatchers.Main) { noteSeen(srv.id, System.currentTimeMillis()) }
        // Serialize with that host's background probe. If the probe started first, this online write
        // lands last. Only fresh SSH evidence received during a probe can override its failure.
        telemetryProbeMutexes.computeIfAbsent(srv.id) { Mutex() }.withLock {
            repository.updateAuthState(srv.id, "ok", null)
            repository.updateReachability(srv.id, "online", srv.lastLatency.coerceAtLeast(0))
            withContext(Dispatchers.Main) {
                probedServerIds[srv.id] = true
                lastCheckedAt[srv.id] = System.currentTimeMillis()
            }
        }
    }

    // A stored open flag is not proof that a rebooted host is still reachable.
    private val sshEvidenceRevision = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicLong>()
    private fun sshRevision(serverId: Int): Long = sshEvidenceRevision[serverId]?.get() ?: 0L
    private fun noteFreshSshEvidence(serverId: Int) {
        sshEvidenceRevision.computeIfAbsent(serverId) { java.util.concurrent.atomic.AtomicLong() }.incrementAndGet()
    }

    /**
     * [markServerOfflineUnlessConnected] for a verdict reached outside a probe, such as a terminal
     * or tmux check that failed. It lands after a probe already running for [srv]: that probe's
     * evidence is older, and its "online" written afterwards kept a host that had just been found
     * unreachable showing online until the next poll (main's CodeQL run, Nov 9). It waits at most
     * [PROBE_ORDER_WAIT_MS] for the probe, then writes anyway.
     */
    private suspend fun markServerOfflineAfterProbe(srv: ServerEntity, revisionAtStart: Long) {
        val probeLock = telemetryProbeMutexes.computeIfAbsent(srv.id) { Mutex() }
        val locked = withTimeoutOrNull(PROBE_ORDER_WAIT_MS) { probeLock.lock() } != null
        try {
            markServerOfflineUnlessConnected(srv, revisionAtStart)
        } finally {
            if (locked) probeLock.unlock()
        }
    }

    private suspend fun markServerOfflineUnlessConnected(srv: ServerEntity, revisionAtStart: Long) {
        if (sshRevision(srv.id) != revisionAtStart) {
            repository.updateReachability(srv.id, "online", srv.lastLatency.coerceAtLeast(0))
        } else {
            invalidateCurrentHealth(srv.id, "The host could not be reached. Retry when it is available.")
            repository.updateReachability(srv.id, "offline", 0)
            // Its shared session proves nothing now: no badge says it goes through a tunnel.
            LiveRoutes.drop(LiveRoutes.host(srv.id), LiveRoutes.COMMANDS)
        }
    }

    fun onReviewPromptLaunched() {
        reviewPromptDue = false
    }

    // Terminal font size (sp). Adjustable from the on-screen UI and the hardware volume keys.
    var terminalFontSize by mutableStateOf(10)
        private set
    var terminalTheme by mutableStateOf("system")
        private set
    var terminalScrollbackLimit by mutableStateOf(10_000)
        private set
    var alertHistoryLimit by mutableStateOf(100)
        private set
    // Smart-swipe input: keep the current swiped word in the IME's buffer so gesture keyboards can
    // self-correct it, flushing to the terminal on space/enter/punctuation. Off (default) ⇒ the strict
    // empty-buffer path that streams every commit straight to the remote (max terminal fidelity, no
    // autocorrect) — so Tab-completion and backspace act on the live shell line immediately. It's an
    // opt-in feature for users who want gesture-keyboard self-correction at the cost of word buffering.
    var smartSwipeInput by mutableStateOf(false)
        private set

    fun saveSmartSwipeInput(enabled: Boolean) {
        smartSwipeInput = enabled
        viewModelScope.launch { repository.insertSetting("terminal_smart_swipe", enabled.toString()) }
    }

    // Tap-to-open hyperlink detection in the terminal. Best-effort regex matching on rendered
    // rows (soft-wrapped lines are re-joined first), so it can misfire on unusual output — hence
    // user-toggleable. On by default; when off, taps never open URLs and only focus the pane.
    var terminalLinkDetection by mutableStateOf(true)
        private set

    fun saveTerminalLinkDetection(enabled: Boolean) {
        terminalLinkDetection = enabled
        viewModelScope.launch { repository.insertSetting("terminal_link_detection", enabled.toString()) }
    }

    // tmux CONTROL MODE for persistent sessions (experimental). Attaches with `tmux -C` so tmux
    // streams every pane byte as structured %output events instead of rendering a client UI —
    // scrollback is complete by construction (a regular attach collapses fast output into a
    // repaint, losing rows nobody viewed). Applies to sessions opened after toggling.
    var tmuxControlMode by mutableStateOf(false)
        private set

    fun saveTmuxControlMode(enabled: Boolean) {
        tmuxControlMode = enabled
        viewModelScope.launch { repository.insertSetting("tmux_control_mode", enabled.toString()) }
    }

    /**
     * Each host's "Attach in control mode" choice as just made, ahead of the hosts list catching up
     * with the database. Keyed by host id; a host not here has its saved choice or none.
     */
    private val hostTmuxControlModes = mutableStateMapOf<Int, Boolean>()

    /**
     * Whether a new tmux session on [server] starts in control mode: the choice last made for that
     * host (owner, 2026-11-22: remembered per host), else Settings' default.
     */
    fun tmuxControlModeFor(server: ServerEntity): Boolean =
        hostTmuxControlModes[server.id] ?: server.tmuxControlMode ?: tmuxControlMode

    /** The control-mode choice on [server]'s connect card or session list: kept for that host. */
    fun rememberTmuxControlMode(server: ServerEntity, enabled: Boolean) {
        hostTmuxControlModes[server.id] = enabled
        // A Quick connect host has no row to keep it in; it lasts as long as this screen.
        if (server.id > 0) viewModelScope.launch { repository.updateTmuxControlMode(server.id, enabled) }
    }

    // How tapped links open: true = in-app Chrome Custom Tab (page slides over the terminal, back
    // returns straight to it); false = hand off to the external browser app. Custom Tabs fall back
    // to an external open automatically when no capable browser is installed.
    var linkOpenInApp by mutableStateOf(true)
        private set

    fun saveLinkOpenInApp(enabled: Boolean) {
        linkOpenInApp = enabled
        viewModelScope.launch { repository.insertSetting("link_open_in_app", enabled.toString()) }
    }

    /** Flip swipe/stream input for the current session only — runtime, NOT persisted to settings. */
    fun toggleSmartSwipeRuntime() { smartSwipeInput = !smartSwipeInput }

    // The active terminal holds the current swipe word locally in its IME field (smart-swipe mode); it
    // hasn't reached the remote yet. Any out-of-band key — the on-screen key bar's TAB/arrows/ESC, a
    // symbol cap, a Ctrl/Alt combo — must commit that held word to the remote *first*, otherwise the
    // key acts on a shell line that's still missing the word (e.g. TAB completes nothing). The terminal
    // composable registers a flush here; sendKey()/typeText() invoke it before emitting their bytes.
    var pendingSwipeFlush: (() -> Unit)? = null

    fun adjustTerminalFontSize(deltaSp: Int) {
        val next = (terminalFontSize + deltaSp).coerceIn(8, 28)
        if (next == terminalFontSize) return
        saveTerminalFontSize(next)
    }

    fun saveTerminalFontSize(sizeSp: Int) {
        val next = sizeSp.coerceIn(8, 28)
        terminalFontSize = next
        viewModelScope.launch { repository.insertSetting("terminal_font_size", next.toString()) }
    }

    fun saveTerminalTheme(theme: String) {
        val next = if (theme in setOf("system", "omni_dark", "solarized_dark", "matrix", "light")) theme else "system"
        terminalTheme = next
        viewModelScope.launch { repository.insertSetting("terminal_theme", next) }
    }

    fun saveTerminalScrollbackLimit(limit: Int) {
        val next = limit.coerceIn(1_000, 50_000)
        terminalScrollbackLimit = next
        // Snapshot the list first: a background reconnect can add/remove sessions concurrently, and
        // iterating the live SnapshotStateList while it mutates would throw ConcurrentModification.
        activeSessions.toList().forEach { session ->
            synchronized(session.emulator) {
                session.emulator.setScrollbackLimit(next)
            }
            TerminalSessionManager.publishTerminalSnapshot(session)
        }
        viewModelScope.launch { repository.insertSetting("terminal_scrollback_limit", next.toString()) }
    }

    // App-wide text scale ("small" | "normal" | "large"), applied via the typography.
    var textScale by mutableStateOf("normal")
        private set

    fun saveTextScale(scale: String) {
        textScale = scale
        viewModelScope.launch { repository.insertSetting("text_scale", scale) }
    }

    var isAccessibilityEnabled by mutableStateOf(false)
        private set

    fun saveAccessibilityToggle(enabled: Boolean) {
        isAccessibilityEnabled = enabled
        viewModelScope.launch { repository.insertSetting("accessibility", enabled.toString()) }
    }

    /** Render snapshot the ShellScreen observes; replaced wholesale on each output batch. */
    val terminalScreen: TerminalSnapshot get() = currentSession?.terminalScreen ?: TerminalSnapshot.EMPTY

    // Sticky modifier keys driven by the on-screen key bar. Each terminal keeps its own
    // (ShellSession.ctrlArmed); with none focused there is nothing to arm them for.
    var isCtrlPressed: Boolean
        get() = focusedTerminalSession?.ctrlArmed == true
        set(value) { focusedTerminalSession?.ctrlArmed = value }
    var isAltPressed: Boolean
        get() = focusedTerminalSession?.altArmed == true
        set(value) { focusedTerminalSession?.altArmed = value }
    var isShiftPressed: Boolean
        get() = focusedTerminalSession?.shiftArmed == true
        set(value) { focusedTerminalSession?.shiftArmed = value }
    var isFunctionSetVisible by mutableStateOf(false)
    /** Display-only terminal mode: blocks text/paste keys while retaining scroll navigation. */
    val terminalReadOnly: Boolean get() = focusedTerminalSession?.inputLocked == true
    internal val terminalTyping get() = TerminalSessionManager.terminalTyping
    internal var showTerminalTypingPicker by mutableStateOf(false)
    internal var pendingTerminalPaste by mutableStateOf<PendingTerminalPaste?>(null)

    internal fun selectTerminalTyping(ids: Set<String>) {
        if (isAppLocked) return
        pendingSwipeFlush?.invoke()
        terminalTyping.select(ids, activeSessions.toList())
    }

    internal fun stopTerminalTyping() {
        terminalTyping.stop()
        pendingTerminalPaste = null
    }

    fun updateTerminalReadOnly(enabled: Boolean) {
        focusedTerminalSession?.inputLocked = enabled
        if (enabled) {
            listOfNotNull(focusedTerminalSession).forEach {
                it.ctrlArmed = false
                it.altArmed = false
                it.shiftArmed = false
            }
            pendingSwipeFlush?.invoke()
        }
    }

    // BACKGROUND KEEPALIVE BACKGROUND STATE SIMULATION
    val activeKeepaliveSessionsCount get() = TerminalSessionManager.activeKeepaliveSessionsCount

    // POLLE & RETRYS TASK LIFECYCLE
    private var pollingJob: Job? = null
    private val telemetryProbeLimiter = kotlinx.coroutines.sync.Semaphore(16)
    /** Manual refresh and periodic polling must never evaluate the same host concurrently. */
    private val telemetryProbeMutexes = java.util.concurrent.ConcurrentHashMap<Int, Mutex>()

    /** Telemetry refresh cadence (user-customisable), and the wall-clock start of the most recent
     *  cycle, so the UI can show a "next refresh in N" countdown that stays in sync with the poller.
     *  The running loop reads this each iteration, so changes take effect from the next cycle. */
    var telemetryIntervalMs by mutableStateOf(15_000L); private set
    var lastTelemetryStartMs by mutableStateOf(System.currentTimeMillis()); private set

    var settingsDirty by mutableStateOf(false)
    var showSettingsDiscardDialog by mutableStateOf(false)
    var isRefreshing by mutableStateOf(false)
    var isTestingConnection by mutableStateOf(false)
    var cronText by mutableStateOf(""); private set
    var cronStatus by mutableStateOf(""); private set
    var cronLoading by mutableStateOf(false); private set

    /** True once a crontab has actually been read from this host. Editing is gated on it: a save
     *  rewrites the entire file, so an unreadable crontab must not be writable. */
    var cronReadable by mutableStateOf(false); private set

    // In-flight flags for long operations that report only through a completion callback, so the
    // UI can disable its trigger and show a spinner instead of looking frozen. RSA keygen and
    // backup export/restore all run for seconds; without these the user gets no feedback at all.
    var sshKeygenRunning by mutableStateOf(false); private set
    var backupExportRunning by mutableStateOf(false); private set
    var backupRestoreRunning by mutableStateOf(false); private set
    var wolSendRunning by mutableStateOf(false); private set

    // Per-loader jobs so switching hosts cancels the previous (now-stale) fetch before starting a
    // new one — otherwise a slow old-host response can land last and overwrite the new host's data.
    private var dockerJob: Job? = null
    private var servicesJob: Job? = null
    private var logsJob: Job? = null
    private var hostMetricsJob: Job? = null
    private var processesJob: Job? = null
    private var cronJob: Job? = null
    private var sftpJob: Job? = null
    private var sftpSearchJob: Job? = null

    private val activeProbes = java.util.concurrent.ConcurrentHashMap<Int, kotlinx.coroutines.Job>()

    /**
     * How long a pull-to-refresh waits for its probes before telling the user a host is still not
     * answering. Long enough for a genuinely slow host (a blocked network mount bounds a metrics
     * probe at a few seconds), short enough that the spinner is not a hang.
     */
    private val REFRESH_REPORT_TIMEOUT_MS = 30_000L
    private val REFRESH_POLL_MS = 250L

    /**
     * When OmniTerm last had metrics or a working SSH connection from each host, for the "last
     * seen" line on an offline host. Seeded from stored metrics, so it survives a restart for as
     * long as metrics are kept.
     */
    val lastSeenAt = mutableStateMapOf<Int, Long>()

    // Above init: the settings collector there assigns it while the constructor is still running.
    var hostSort by mutableStateOf(HostSort.Name)
        private set
    /** Which way [hostSort] runs. Above init for the same reason. */
    var hostSortDirection by mutableStateOf(SortDirection.Natural)
        private set
    /**
     * Whose sessions Term's list shows: every host's, the default (owner, 2026-12-01), or the shown
     * host's alone. Above init for the same reason.
     */
    var termSessionScope by mutableStateOf(TermSessionScope.All)
        private set
    // Above init for the same reason: whether Fleet Broadcast runs each command in its own tmux session.
    var broadcastInTmux by mutableStateOf(false)
        private set
    // Above init for the same reason: rolling runs (see [updateBroadcastBatchSize]).
    var broadcastBatchSize by mutableStateOf(0)
        private set
    var broadcastStopOnFailure by mutableStateOf(true)
        private set
    var broadcastFailurePercent by mutableStateOf(0)
        private set
    // Whether the next Fleet run, or push, goes through sudo. Never saved: it is off again when
    // the app starts, and every run with it on asks first (withSudoAuth's rule).
    var broadcastSudo by mutableStateOf(false)
        private set

    // Above init, which loads the counts: the pings from the phone (see "PING" below).
    /** How the phone pings: Android's own `ping`. Tests put in their own. */
    internal var pingEngine: PingEngine = phonePingEngine()

    /** Tools' Ping tab. */
    val toolPing = PingRun(viewModelScope) { pingEngine }

    /** The Hosts tab's Ping pop-up, apart from the Ping tab's: one never stops the other. */
    val hostPing = PingRun(viewModelScope) { pingEngine }

    /** The Ping tab's count as typed, and the host pop-up's: each remembers the last one used. */
    var toolPingCount by mutableStateOf(DEFAULT_PING_COUNT.toString())
    var hostPingCount by mutableStateOf(DEFAULT_PING_COUNT.toString())

    init {
        resumeMcpServer()
        loadPingCounts()
        TunnelManager.attach(repository)
        TunnelManager.follow(application)
        // A tunnel may not be needed on some Wi-Fi (TunnelNetworks): as the phone joins or leaves
        // one, that tunnel's hosts leave the route they were on.
        viewModelScope.launch {
            var before = CurrentWifi.state.value.name
            CurrentWifi.state.map { it.name }.distinctUntilChanged().collect { now ->
                val was = before
                before = now
                if (was != now) followNetwork(was, now)
            }
        }
        // The shares of a tunnel whose hosts just moved route move with them (RouteChanges).
        viewModelScope.launch { RouteChanges.moves.collect { sharesMoved(it) } }
        // A new Activity/ViewModel must never revive an interactive broadcast from kept-alive shells.
        TerminalSessionManager.terminalTyping.stop()
        TerminalSessionManager.init(application)
        SshHostKeyTrust.init(application)
        SshHostKeyTrust.registerApprovalHandler(hostKeyApprovalOwner) { req ->
            if (!acceptsHostKeyApprovals) {
                req.deferred.complete(false)
                return@registerApprovalHandler
            }
            // A timed-out request must disappear from the dialog/queue even if nobody taps it.
            req.deferred.invokeOnCompletion {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                    removeCompletedHostKeyApproval(req)
                }
            }
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                if (!acceptsHostKeyApprovals || req.deferred.isCompleted) {
                    req.deferred.complete(false)
                } else if (pendingHostKeyApproval == null) {
                    pendingHostKeyApproval = req
                } else {
                    hostKeyApprovalQueue.addLast(req)
                }
            }
        }
        // Reset all servers to offline on startup to avoid stale 'online' status.
        // Doing this once in init (at process/viewmodel start) avoids periodic performance hits.
        viewModelScope.launch(Dispatchers.IO) {
            repository.resetAllConnectionStates()
        }
        // Force-stopping the app drops its jobs: each schedule that is on gets its job back.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                FleetSchedules.reconcile(application, repository)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                android.util.Log.w("OmniTermSchedule", "Restoring the schedules' jobs failed", e)
            }
        }
        // Load settings, security configs, generate examples
        loadSecuritySettings()
        startTelemetryPolling()
        startNetworkShareAvailabilityProbe()

        viewModelScope.launch {
            restorablePersistentSessions = withContext(Dispatchers.IO) {
                repository.getPersistentSessions()
            }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.getLastSampleTimes() }.forEach { noteSeen(it.serverId, it.lastAt) }
        }

        // Auto-start is deliberately app-lifetime scoped: definitions start only after an explicit
        // opt-in, never during backup restore, and onCleared() tears every tunnel down.
        viewModelScope.launch {
            repository.getAllPortForwards().filter { it.autoStart }.forEach(::startTunnel)
        }

        // Bind a concrete selected host as soon as servers load. Without this, selectedServerId
        // stays null on cold start while selectedServer falls back to the first host — so per-tab
        // loaders whose "host changed mid-fetch" guard compares srv.id != selectedServerId bail out
        // and leave their spinner stuck (e.g. the Docker tab) until a host is picked manually.
        viewModelScope.launch {
            servers.collect { list ->
                if (selectedServerId == null && list.isNotEmpty()) {
                    selectedServerId = list.first().id
                }
            }
        }
    }

    override fun onCleared() {
        // Stop accepting first, then clear only this instance's registration. A handler already
        // copied by a racing JSch thread observes the flag and rejects instead of retaining this VM.
        acceptsHostKeyApprovals = false
        SshHostKeyTrust.clearApprovalHandler(hostKeyApprovalOwner)
        pendingHostKeyApproval?.deferred?.complete(false)
        pendingHostKeyApproval = null
        pendingInteractiveAuth?.reply?.complete(null)
        pendingSecurityKey?.reply?.complete(null)
        while (hostKeyApprovalQueue.isNotEmpty()) {
            hostKeyApprovalQueue.removeFirst().deferred.complete(false)
        }
        super.onCleared()
        runCatching { getApplication<Application>().unregisterReceiver(batteryReceiver) }
        stopPing()
        stopTraceroute()
        // Release pooled SSH sessions held by the transport when the ViewModel goes away.
        sshTransport.shutdown()
        // Release the warm SFTP sessions too (separate pool from the exec/stream transport).
        JschSftp.shutdownPool()
        // And the network-share browsing connection, if a browser was open.
        closeShareBrowserClient()
        // Tear down any live port-forward tunnels so their sockets don't leak.
        com.jetsetslow.omniterm.data.ssh.SshTunnelManager.stopAll()
        // A foreground progress row with no surviving ViewModel/work behind it would be a lie.
        LongOperationNotifications.stopAll(getApplication())
        // The phone's copies of files picked to push are only for this screen's runs.
        runCatching { fleetPushDir().deleteRecursively() }
    }

    // Ensures the cold-start lock is evaluated once, not on every settings write.
    private var coldStartLockEvaluated = false
    private fun loadSecuritySettings() {
        viewModelScope.launch {
            // Read the authoritative snapshot before allowing an external launch action to run.
            // allSettings starts with an artificial empty StateFlow value, so waiting only for its
            // collector lets a cold-start shortcut connect with saved credentials before app lock
            // has been evaluated.
            val initial = repository.getAllSettings()
            // Existing users may already have the default-rule toggle enabled. Reconcile newly
            // introduced presets (such as temperature) once at startup instead of requiring an
            // off/on toggle that would also reset their edits to the older defaults.
            if (initial.find { it.key == "alert_presets" }?.value == "true") {
                seedMissingDefaultAlertRules()
            }
            upgradeRetiredPresetScripts()
            val pinVal = initial.find { it.key == "app_pin" }?.value
            val hasPinLock =
                !pinVal.isNullOrBlank() &&
                    initial.find { it.key == "app_lock_enabled" }?.value == "true"
            savedPin = pinVal
            isAppLockEnabled = hasPinLock
            appLockBackgroundTimeoutMs = normalizeAppLockBackgroundTimeout(
                initial.find { it.key == "app_lock_grace_ms" }?.value?.toLongOrNull(),
            )
            useBiometrics =
                hasPinLock && initial.find { it.key == "biometrics_enabled" }?.value == "true"
            // The sticky battery broadcast can arrive before this database read. Apply the saved
            // preference to that cached sample now, rather than waiting for another OS broadcast
            // that may not arrive until the battery percentage changes.
            batterySaverEnabled = initial.find { it.key == "battery_saver_enabled" }?.value == "true"
            batterySaverThresholdPct = initial.find { it.key == "battery_saver_threshold" }?.value
                ?.toIntOrNull()?.coerceIn(5, 50) ?: 20
            batterySettingsLoaded = true
            evaluateCachedBatterySample()
            evaluateColdStartLock()
            securitySettingsLoaded = true
            // Covers the rare case where the app was backgrounded and foregrounded while this
            // authoritative database read was still in flight.
            relockIfNeeded()
            drainPendingExternalLaunches()
        }
        viewModelScope.launch {
            // NOTE: allSettings is a StateFlow, so this collect body runs its first iteration
            // synchronously inside the ViewModel constructor (Main.immediate launches undispatched).
            // Every property assigned in here must be declared ABOVE the init block, or its
            // mutableStateOf delegate is still null and the app crashes on startup.
            allSettings.collect { stored ->
                // allSettings starts with an empty placeholder. When the start-up read above has
                // already answered, the placeholder must not undo what it set: App Lock would read
                // as off (no lock screen, and no window when the app is left) and battery saver as
                // off until the next emission. A table that really is empty never arrives apart
                // from the placeholder: the StateFlow drops the equal value, and the start-up read
                // saw it empty too.
                val placeholder = stored.isEmpty() && !settingsRowsSeen
                if (stored.isNotEmpty()) settingsRowsSeen = true
                // A value saved here stays as it was set until its write is back, rather than the
                // value a list read before the write landed still holds (SettingWrites).
                val list = settingWrites.over(stored)
                val pinVal = list.find { it.key == "app_pin" }?.value
                failedPinAttempts = list.find { it.key == "pin_failed_attempts" }
                    ?.value?.toIntOrNull()?.coerceIn(0, PIN_MAX_ATTEMPTS) ?: failedPinAttempts
                pinLockedUntilMs = list.find { it.key == "pin_locked_until" }
                    ?.value?.toLongOrNull()?.coerceAtLeast(0L) ?: pinLockedUntilMs
                val lockEnabled = list.find { it.key == "app_lock_enabled" }?.value == "true"
                val bioEnabled = list.find { it.key == "biometrics_enabled" }?.value == "true"
                val retentionVal = list.find { it.key == "metrics_retention" }?.value?.toIntOrNull() ?: 7
                val keepScreenOn = list.find { it.key == "keep_screen_on" }?.value == "true"
                val backgroundKeepAlive = list.find { it.key == "background_keep_alive" }?.value == "true"
                val darkModePref = list.find { it.key == "dark_mode" }?.value
                sftpLargeBatchFileThreshold = list.find { it.key == "sftp_large_batch_file_threshold" }
                    ?.value?.toIntOrNull()?.coerceIn(1, 10_000) ?: 50
                sftpLargeBatchBytesThreshold = list.find { it.key == "sftp_large_batch_bytes_threshold" }
                    ?.value?.toLongOrNull()?.coerceAtLeast(1_000_000_000L) ?: 1_000_000_000L
                list.find { it.key == "terminal_font_size" }?.value?.toIntOrNull()?.let { terminalFontSize = it.coerceIn(8, 28) }
                terminalTheme = list.find { it.key == "terminal_theme" }?.value
                    ?.takeIf { it in setOf("system", "omni_dark", "solarized_dark", "matrix", "light") }
                    ?: "system"
                list.find { it.key == "terminal_scrollback_limit" }?.value?.toIntOrNull()?.let {
                    terminalScrollbackLimit = it.coerceIn(1_000, 50_000)
                }
                list.find { it.key == "terminal_smart_swipe" }?.value?.let {
                    smartSwipeInput = it == "true"
                }
                list.find { it.key == "terminal_link_detection" }?.value?.let {
                    terminalLinkDetection = it == "true"
                }
                list.find { it.key == "link_open_in_app" }?.value?.let {
                    linkOpenInApp = it == "true"
                }
                list.find { it.key == "tmux_control_mode" }?.value?.let {
                    tmuxControlMode = it == "true"
                }
                alertHistoryLimit = list.find { it.key == "alert_history_limit" }?.value
                    ?.toIntOrNull()?.coerceIn(10, 100) ?: 100
                if (!placeholder) {
                    batterySaverEnabled = list.find { it.key == "battery_saver_enabled" }?.value == "true"
                    batterySaverThresholdPct = list.find { it.key == "battery_saver_threshold" }?.value
                        ?.toIntOrNull()?.coerceIn(5, 50) ?: 20
                    if (batterySettingsLoaded) evaluateCachedBatterySample()
                }
                list.find { it.key == "text_scale" }?.value?.let { textScale = it }
                list.find { it.key == "accessibility" }?.value?.let { isAccessibilityEnabled = it == "true" }
                list.find { it.key == "amoled" }?.value?.let { isAmoledEnabled = it == "true" }
                list.find { it.key == "sftp_sort" }?.value?.let { v ->
                    SftpSortOption.entries.firstOrNull { it.name == v }?.let { sftpSortOption = it }
                }
                list.find { it.key == "share_sort" }?.value?.let { v ->
                    SftpSortOption.entries.firstOrNull { it.name == v }?.let { shareSortOption = it }
                }
                list.find { it.key == "cross_paste_recurse" }?.value?.let { crossPasteRecurseFolders = it == "true" }
                list.find { it.key == "share_scan_protocols" }?.value?.let { v ->
                    val chosen = v.split(',').filter { it.isNotBlank() }
                    if (chosen.isNotEmpty()) {
                        networkShareScanProtocols.clear()
                        networkShareScanProtocols.addAll(chosen)
                    }
                }
                list.find { it.key == "editor_highlight_limit" }?.value?.toIntOrNull()
                    ?.let { editorHighlightLimit = clampHighlightLimit(it) }
                healthConfig = HealthScoringConfig.decode(list.find { it.key == "health_scoring" }?.value)
                list.find { it.key == "telemetry_interval" }?.value?.toIntOrNull()?.let {
                    telemetryIntervalMs = it.coerceIn(5, 300) * 1000L
                }
                sshSuccessCount = list.find { it.key == "ssh_success_count" }?.value?.toIntOrNull() ?: sshSuccessCount
                reviewPromptShown = reviewPromptShown || list.find { it.key == "review_prompt_shown" }?.value == "true"
                homelabPresetsEnabled = list.find { it.key == "homelab_presets" }?.value == "true"
                alertsEnabled = list.find { it.key == "alerts_enabled" }?.value != "false"
                automationEnabled = list.find { it.key == Automation.SETTING_ENABLED }?.value == "true"
                alertForwarding = AlertForwarding.Config(
                    kind = list.find { it.key == AlertForwarding.SETTING_KIND }?.value
                        ?.takeIf { it in AlertForwarding.KINDS } ?: AlertForwarding.KIND_OFF,
                    url = list.find { it.key == AlertForwarding.SETTING_URL }?.value.orEmpty(),
                    topic = list.find { it.key == AlertForwarding.SETTING_TOPIC }?.value.orEmpty(),
                    token = list.find { it.key == AlertForwarding.SETTING_TOKEN }?.value.orEmpty(),
                    includeResolved = list.find { it.key == AlertForwarding.SETTING_RESOLVED }?.value != "false",
                )
                alertPresetsEnabled = list.find { it.key == "alert_presets" }?.value == "true"
                fleetPresetsEnabled = list.find { it.key == "fleet_presets" }?.value == "true"
                val storedBackupSelection = decodeBackupSelection(list.find { it.key == "backup_export_selection" }?.value)
                if (!backupSelectionSaving && backupSelectionError == null &&
                    (backupSelectionAwaitingEcho == null || backupSelectionAwaitingEcho == storedBackupSelection)) {
                    backupExportSelection = storedBackupSelection
                    backupSelectionAwaitingEcho = null
                }
                lastBackupExportTime = maxOf(
                    latestBackupWrittenAt,
                    list.find { it.key == "backup_last_export_time" }?.value?.toLongOrNull() ?: 0L,
                )

                val hasPinLock = !pinVal.isNullOrBlank() && lockEnabled
                if (!placeholder) {
                    savedPin = pinVal
                    isAppLockEnabled = hasPinLock
                    appLockBackgroundTimeoutMs = normalizeAppLockBackgroundTimeout(
                        list.find { it.key == "app_lock_grace_ms" }?.value?.toLongOrNull(),
                    )
                    useBiometrics = hasPinLock && bioEnabled
                }
                // Screenshot blocking defaults on until explicitly set; terminal and credential
                // screens are sensitive even when the user has not configured an app lock.
                isFlagSecureEnabled = list.find { it.key == "flag_secure" }?.value
                    ?.toBooleanStrictOrNull() ?: true
                hideSensitiveInfo = list.find { it.key == "hide_sensitive_info" }?.value
                    ?.toBooleanStrictOrNull() ?: false
                HostDisplay.hideSensitiveInfo = hideSensitiveInfo
                metricsRetentionDays = retentionVal
                measurementSystem = MeasurementSystem.fromSetting(
                    list.find { it.key == "measurement_system" }?.value
                )
                hostSort = HostSort.fromSetting(list.find { it.key == "host_sort" }?.value)
                hostSortDirection = SortDirection.fromSetting(list.find { it.key == HOST_SORT_DIRECTION_KEY }?.value)
                termSessionScope = TermSessionScope.fromSetting(list.find { it.key == TERM_SESSION_SCOPE_KEY }?.value)
                broadcastInTmux = list.find { it.key == "broadcast_in_tmux" }?.value?.toBooleanStrictOrNull() ?: false
                broadcastBatchSize = list.find { it.key == "broadcast_batch_size" }?.value?.toIntOrNull()
                    ?.takeIf { it in BROADCAST_BATCH_SIZES } ?: 0
                broadcastStopOnFailure = list.find { it.key == "broadcast_stop_on_failure" }?.value?.toBooleanStrictOrNull() ?: true
                broadcastFailurePercent = list.find { it.key == "broadcast_failure_percent" }?.value?.toIntOrNull()
                    ?.takeIf { it in BROADCAST_FAILURE_PERCENTS } ?: 0
                if (!initialKeepScreenOnLoaded || defaultKeepScreenOn != keepScreenOn) {
                    defaultKeepScreenOn = keepScreenOn
                    isKeepScreenOnEnabled = keepScreenOn
                    initialKeepScreenOnLoaded = true
                }
                isBackgroundKeepAlive = backgroundKeepAlive
                TerminalSessionManager.isBackgroundKeepAlive = backgroundKeepAlive
                keepAlivePromptAnswered = list.any { it.key == KEEP_ALIVE_PROMPT_SETTING }
                isDarkModeEnabled = darkModePref?.toBooleanStrictOrNull()

                // Lock the screen on the first REAL settings emission (cold start). The settings
                // flow starts with an empty initial value, so we must wait for actual rows to load
                // before deciding — otherwise we'd evaluate against an empty list and never lock.
                // Locking only once also prevents re-locking (and re-prompting biometrics) on every
                // later settings write.
                if (!coldStartLockEvaluated && stored.isNotEmpty()) {
                    // Cold start: if app lock is enabled, demand the PIN/biometric on this relaunch
                    // unless the app was left unlocked within its window.
                    evaluateColdStartLock()
                }

                if (backgroundKeepAlive && activeKeepaliveSessionsCount > 0) {
                    startKeepAliveService()
                }
            }
        }
    }


    // TELEMETRY POLLING: runs continuously every 10 seconds
    /** Recent telemetry samples per server id, for the Monitor/Fleet live charts. */
    private val cpuSparklineCache = mutableStateMapOf<Int, List<Float>>()
    private val ramSparklineCache = mutableStateMapOf<Int, List<Float>>()
    private val sparklineTimestampCache = mutableStateMapOf<Int, List<Long>>()

    // Per-host caches touched by the concurrent telemetry probes (distinct keys per host, but
    // concurrent resizes still demand thread-safe maps).
    private val osByServer = java.util.concurrent.ConcurrentHashMap<Int, String>()
    /** Each probed Unix host's login shell, e.g. /usr/local/bin/fish; see [typedLine]. */
    private val loginShellByServer = java.util.concurrent.ConcurrentHashMap<Int, String>()

    /**
     * The host's OS family ([RemoteCommands.normaliseOs]), asked once and then cached. Every
     * command that differs per OS picks its variant from this, so none runs a Linux command on a
     * BSD, macOS or Windows host just because the first metrics probe has not finished yet.
     */
    private suspend fun hostOs(srv: ServerEntity, preloadedProbe: String? = null): String =
        osByServer[srv.id] ?: run {
            val probe = preloadedProbe ?: executeSshCommand(srv, RemoteCommands.OS_PROBE)
            val detected = RemoteCommands.normaliseOs(probe)
            if (ranOnHost(probe)) {
                loginShellByServer[srv.id] = RemoteParsers.parseLoginShell(probe)
                osByServer[srv.id] = detected
            }
            detected
        }

    /**
     * True when the host ran the command, whatever it answered; false when SSH itself failed.
     * Windows PowerShell rejects the OS probe's `||` and exits 1, which is an answer, not a
     * connection that failed: read as one, such a host was probed again on every poll, and over a
     * proxy it was reported as failing to authenticate.
     */
    private fun ranOnHost(result: String): Boolean =
        !result.startsWith("SSH Error") || result.startsWith("SSH Error: command failed")

    /**
     * [line], to be typed into [srv]'s interactive shell, as that shell can run it
     * ([RemoteCommands.forInteractiveShell]): csh, tcsh and fish cannot parse the app's sh.
     */
    private suspend fun typedLine(srv: ServerEntity, line: String): String {
        hostOs(srv)
        return RemoteCommands.forInteractiveShell(line, loginShellByServer[srv.id])
    }
    // Previous-poll raw counters per host, used to derive per-core CPU%, network, and disk-I/O rates.
    private val prevStatByServer = java.util.concurrent.ConcurrentHashMap<Int, Map<String, Pair<Long, Long>>>()
    private val prevNetByServer = java.util.concurrent.ConcurrentHashMap<Int, Pair<Long, Map<String, Pair<Long, Long>>>>()
    private val prevDiskByServer = java.util.concurrent.ConcurrentHashMap<Int, Pair<Long, Map<String, DiskIo>>>()

    /** TCP reachability probe; returns round-trip ms, or -1 if the host:port is unreachable. */
    private fun tcpReachable(host: String, port: Int, timeoutMs: Int = 4000): Int =
        EndpointChecks.connect(host, port, timeoutMs).first.let { if (it < 0f) -1 else it.toInt() }

    /** Trim JSch/exec noise into a short, user-facing auth error. */
    /**
     * Turn a raw SSH/socket exception message into something a user can act on. Low-level transport
     * failures (a still-booting host, an unreachable network, a bad DNS name) otherwise surface as
     * cryptic Java exception text — or, when the message is blank, as nothing at all — which reads as
     * "it just failed silently." We classify the common cases explicitly and only fall back to the
     * trimmed raw text for genuinely unrecognized failures.
     */
    private fun cleanSshError(raw: String): String = classifySshConnectionFailure(raw).userMessage

    private fun healthFromMetrics(cpu: Float, ram: Float, disk: Float, rtt: Int): Int =
        healthConfig.score(cpu, ram, disk, rtt)

    /**
     * Per-host breakdown of the current health score (which metrics deducted points and why),
     * computed from the latest cached metrics + latency. Used by the score-ring click dialog.
     */
    fun healthBreakdown(server: ServerEntity): HealthBreakdown {
        val online = server.status == "online"
        val m = currentMetricsForServer(server.id)
            ?: return HealthBreakdown(HEALTH_SCORE_UNKNOWN, offline = !online, factors = emptyList())
        return healthConfig.breakdown(
            cpu = m.cpuPercent, ram = m.memPercent, disk = m.diskPercent,
            rtt = server.lastLatency, online = online,
        )
    }

    fun currentMetricsForServer(serverId: Int): HostMetrics? {
        val timestamp = sparklineTimestampCache[serverId]?.lastOrNull() ?: return null
        if (servers.value.firstOrNull { it.id == serverId }?.status != "online" ||
            System.currentTimeMillis() - timestamp >= (telemetryIntervalMs * 3).coerceAtLeast(30_000)) return null
        return hostMetricsById[serverId]
    }

    fun currentHealthScore(server: ServerEntity): Int =
        if (currentMetricsForServer(server.id) == null) HEALTH_SCORE_UNKNOWN else server.healthScore

    private val metricsExpiryJobs = mutableMapOf<Int, Job>()

    /** Persist and apply edited health-scoring thresholds/weights. */
    fun saveHealthConfig(config: HealthScoringConfig) {
        healthConfig = config
        viewModelScope.launch { repository.insertSetting("health_scoring", config.encode()) }
    }

    fun resetHealthConfig() = saveHealthConfig(HealthScoringConfig.DEFAULT)

    fun saveMeasurementSystem(system: MeasurementSystem) {
        measurementSystem = system
        viewModelScope.launch {
            repository.insertSetting("measurement_system", system.settingValue)
        }
    }

    fun updateBackupExportSelection(selection: BackupSelection) {
        val closed = selection.withReferentialClosure()
        val revision = ++backupSelectionRevision
        backupExportSelection = closed
        backupSelectionAwaitingEcho = closed
        backupSelectionSaving = true
        backupSelectionError = null
        viewModelScope.launch {
            try {
                backupSelectionWrites.withLock {
                    repository.insertSetting("backup_export_selection", closed.encode())
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (revision == backupSelectionRevision) {
                    backupSelectionError = "Your selection is active for this export, but could not be remembered. " +
                        "Choose the sections again to retry saving it for next time."
                }
            } finally {
                if (revision == backupSelectionRevision) backupSelectionSaving = false
            }
        }
    }

    fun reportBackupFeedback(message: String, success: Boolean? = null) {
        backupFeedback = message
        backupFeedbackSuccess = success
    }

    // Real telemetry: TCP reachability + SSH metrics for every reachable host, concurrently.
    private fun startTelemetryPolling() {
        pollingJob?.cancel()
        // Prune finished probes, but never cancel a live one. A polling restart -- pull-to-refresh,
        // interval change, battery-saver resume -- used to abort every in-flight probe. That reset a
        // slow host's probe to zero on each pull, so a host that takes seconds to answer (one whose
        // `df` is blocked on a stale NFS mount, say) was starved by repeated pulls and never reached
        // a terminal state: it sat on "Checking host…" with no error. Duplicate work is already
        // prevented by telemetryProbeMutexes and the isActive guard below.
        activeProbes.entries.removeIf { !it.value.isActive }
        networkShareAvailabilityJob?.cancel()
        networkShareAvailabilityJob = null

        pollingJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                // No hosts configured → don't run the refresh cycle at all (no probes, no countdown,
                // no pruning). Suspend until the first host is added (the in-memory servers flow
                // emits a non-empty list), so the timer comes alive on its own without burning a
                // DB read on a tick. addServer() also explicitly restarts polling as a belt-and-braces.
                if (servers.value.isEmpty()) {
                    // Device alert rules need no host: with one, the devices are still read.
                    combine(servers, repository.rulesFlow) { hosts, rules -> hosts.isNotEmpty() || rules.any { AlertSubjects.isDevice(it.serverId) } }
                        .first { it }
                }

                val currentServers = repository.getAllServers()
                if (currentServers.isEmpty()) { startDeviceChecks(); delay(deviceCheckIntervalMs()); continue }

                // Mark the cycle start so the UI countdown timers can sync to the real cadence.
                withContext(Dispatchers.Main) { lastTelemetryStartMs = System.currentTimeMillis() }

                // Probe all hosts concurrently so a slow/unreachable host doesn't block others.
                // We use independent jobs so a slow probe doesn't block the global interval tick.
                for (srv in currentServers) {
                    // Auto refresh off: never checked by itself, so it keeps its last known state
                    // instead of an error the user chose not to see. Its checks say they were skipped.
                    if (!srv.autoRefresh) {
                        markHostChecksSkipped(srv)
                        continue
                    }
                    if (activeProbes[srv.id]?.isActive != true) {
                        // Deliberately owned by viewModelScope rather than launched as a child of
                        // pollingJob: `pollingJob.cancel()` above would otherwise cancel every probe
                        // on each restart no matter what the pruning does, which is exactly the
                        // starvation described there.
                        activeProbes[srv.id] = viewModelScope.launch(Dispatchers.IO) {
                            probeServer(srv)
                        }
                    }
                }

                startEndpointChecks()
                startDeviceChecks()

                val cutoff = System.currentTimeMillis() - (metricsRetentionDays * 24L * 60 * 60 * 1000)
                repository.pruneMetrics(cutoff)

                // One widget refresh per cycle, delayed so the concurrent probes above have
                // written fresh status/metrics before the widget re-reads the DB.
                refreshHomeWidgets(delayMs = 10_000)

                delay(telemetryIntervalMs)
            }
        }
    }

    /**
     * Probe a single host: TCP reachability, then real metrics over SSH (which also proves auth),
     * updating its connection/auth state and the shared metrics caches. Shared by the telemetry
     * loop and the per-host RETRY button so retrying one host doesn't re-probe the whole fleet.
     */
    /** Hosts that have completed at least one probe since process start. Until a host appears
     *  here its DB status is just the startup "offline" reset, so the UI shows "Checking…"
     *  instead of a misleading Offline. */
    val probedServerIds = androidx.compose.runtime.mutableStateMapOf<Int, Boolean>()

    private suspend fun probeServer(srv: ServerEntity) {
        telemetryProbeMutexes.computeIfAbsent(srv.id) { Mutex() }.withLock {
            var completed = false
            val revisionAtStart = sshRevision(srv.id)
            try {
                // Make the periodic retry visible: an offline host shows "connecting" while its
                // direct and configured-SSH routes are checked instead of silently sitting Offline.
                if (srv.status == "offline") {
                    repository.updateReachability(srv.id, "connecting", 0)
                }
                val directRtt = if (shouldProbeSshPortDirectly(srv.proxyType, HostRoute.tunnelNow(repository, srv.tunnelId))) {
                    tcpReachable(srv.host, srv.port)
                } else {
                    -1
                }
                telemetryProbeLimiter.withPermit {
                    if (directRtt >= 0) {
                        noteTunnelDown(srv.id, null)
                        probeServerInner(srv, directRtt)
                    } else {
                        // A direct probe can be invalid (proxy/jump host) or simply produce a false
                        // negative on a multi-address/filtered network. Try the real configured SSH
                        // route once before calling the host unreachable.
                        val startedAt = System.currentTimeMillis()
                        val osProbe = runCatching {
                            executeSshCommand(srv, RemoteCommands.OS_PROBE)
                        }.getOrElse { "SSH Error: ${it.message.orEmpty()}" }
                        val sshRtt = (System.currentTimeMillis() - startedAt).toInt().coerceAtLeast(0)
                        if (!ranOnHost(osProbe)) {
                            val failure = classifySshConnectionFailure(osProbe)
                            // Offline because of its tunnel, said so, with the tunnel's reason.
                            noteTunnelDown(srv.id, (failure as? SshConnectionFailure.TunnelDown)?.userMessage)
                            val hasLiveSession = sshRevision(srv.id) != revisionAtStart
                            if (hasLiveSession) {
                                // Do not replace a live terminal's successful authentication with
                                // a second background connection's failure.
                                markServerOfflineUnlessConnected(srv, revisionAtStart)
                            } else if (sshFailureShouldMarkHostOffline(failure, hasLiveSession)) {
                                markServerOfflineUnlessConnected(srv, revisionAtStart)
                            } else {
                                repository.updateAuthState(srv.id, "failed", failure.userMessage)
                                invalidateCurrentHealth(srv.id, failure.userMessage)
                                repository.updateReachability(srv.id, "online", sshRtt)
                            }
                        } else {
                            noteTunnelDown(srv.id, null)
                            probeServerInner(srv, sshRtt, osProbe)
                        }
                    }
                }
                completed = true
            } catch (e: CancellationException) {
                // A cancelled probe proves nothing, and it must not strand the row in "connecting":
                // the UI reads that state as "Checking host…", so a probe killed mid-flight left the
                // host spinning forever with no error until the remote machine was rebooted.
                //
                // NonCancellable is load-bearing. The coroutine is already cancelled by the time we
                // get here, so every suspension point rethrows immediately -- the restore below (and
                // the old `finally`) simply never ran. Restore what was known before this probe
                // rather than inventing an Offline we never observed, and deliberately leave the
                // host unprobed so the next polling pass checks it again.
                withContext(NonCancellable) {
                    repository.updateReachability(srv.id, srv.status, srv.lastLatency.coerceAtLeast(0))
                }
                throw e
            } catch (e: Exception) {
                markServerOfflineUnlessConnected(srv, revisionAtStart)
                completed = true
            } finally {
                // Only a probe that actually reached a verdict counts as probed; see the
                // cancellation branch above for why this is NonCancellable.
                if (completed) {
                    withContext(NonCancellable) {
                        withContext(Dispatchers.Main) {
                            probedServerIds[srv.id] = true
                            lastCheckedAt[srv.id] = System.currentTimeMillis()
                        }
                    }
                }
            }
            // Only a verdict counts: a cancelled probe rethrew above and never gets here.
            if (completed) evaluateHostOffline(srv)
        }
    }

    /**
     * Why each host whose tunnel carries nothing is offline, in the tunnel's words ("Tunnel "Lab"
     * could not start: …"), until a probe reaches it or fails for another reason. Such a host shows
     * "Offline (tunnel down)", never "Online": it was not tried at all.
     */
    val tunnelDownReasons = mutableStateMapOf<Int, String>()

    private suspend fun noteTunnelDown(serverId: Int, reason: String?) = withContext(Dispatchers.Main) {
        if (reason == null) tunnelDownReasons.remove(serverId) else tunnelDownReasons[serverId] = reason
    }

    /**
     * [tunnelDownReasons] for network shares, by share id: a share whose last check found its
     * tunnel carrying nothing shows "Offline (tunnel down)" and the reason, as a host does.
     */
    val shareTunnelDownReasons = mutableStateMapOf<Int, String>()

    /** The word for [serverId] while it is offline: "Offline", or "Offline (tunnel down)" while [tunnelDownReasons] has it. */
    fun offlineLabel(serverId: Int): String =
        if (serverId in tunnelDownReasons) getApplication<Application>().getString(R.string.offline_tunnel_down) else "Offline"

    private suspend fun probeServerInner(srv: ServerEntity, rtt: Int, preloadedOsProbe: String? = null) {
        // Capture the selected host once: the live `selectedServerId` can change on the main thread
        // while this IO poll is in flight, and we must not attribute this host's metrics to whatever
        // host happens to be selected when the (slow) probe finally completes.
        val activeServerId = selectedServerId
        // Detect the remote OS once per host (cached), then run the matching metrics probe.
            val os = hostOs(srv, preloadedOsProbe)
            val raw = executeSshCommand(srv, RemoteCommands.metricsFor(os))
            if (raw.startsWith("SSH Error")) {
                // A metrics command that timed out says nothing about authentication: this line is
                // only reached *after* an authenticated exec succeeded. Reporting it as an auth
                // failure made a host whose only problem was one wedged NFS mount display
                // "Automatic SSH check failed" while ssh to it worked perfectly -- the telemetry was
                // incomplete, the login was not. Keep the auth state truthful and let the metrics
                // simply stay unavailable.
                if (raw.trimEnd().endsWith("command timed out")) {
                    repository.updateAuthState(srv.id, "ok", null)
                } else {
                    repository.updateAuthState(srv.id, "failed", cleanSshError(raw))
                }
                invalidateCurrentHealth(srv.id, cleanSshError(raw))
                repository.updateReachability(srv.id, "online", rtt)
            } else {
                repository.updateAuthState(srv.id, "ok", null)
                val parsed = RemoteParsers.parseMetrics(raw, srv.name)
                if (!RemoteParsers.hasReliableHealthMetrics(raw, parsed)) {
                    invalidateCurrentHealth(srv.id, "The host did not return complete CPU, memory and disk readings. Retry metrics.")
                    repository.updateReachability(srv.id, "online", rtt)
                    return
                }
                // Per-core CPU% and per-interface network rates are derived from the delta between
                // this poll and the previous one for this host.
                val now = System.currentTimeMillis()
                val curStat = RemoteParsers.parseProcStat(raw)
                val prevStat = prevStatByServer[srv.id]
                val perCore = RemoteParsers.computePerCoreCpuDeltas(prevStat, curStat)
                val aggregateCpu = RemoteParsers.computeCpuUsageDelta(prevStat, curStat, "cpu")
                prevStatByServer[srv.id] = curStat
                val curNet = RemoteParsers.parseNetDev(raw)
                val prevNet = prevNetByServer[srv.id]
                // Linux gives per-interface counters (compute rates); BSD/macOS already supplied
                // netstat totals in `parsed.netInterfaces`, so keep those when /proc/net/dev is empty.
                val ifaces = if (curNet.isNotEmpty()) {
                    curNet.map { (name, cur) ->
                        val p = prevNet?.second?.get(name)
                        val dt = if (prevNet != null) (now - prevNet.first) / 1000.0 else 0.0
                        val rx = if (p != null && dt > 0) ((cur.first - p.first) / dt).toLong().coerceAtLeast(0) else 0L
                        val tx = if (p != null && dt > 0) ((cur.second - p.second) / dt).toLong().coerceAtLeast(0) else 0L
                        NetInterface(name, cur.first, cur.second, rx, tx)
                    }
                } else parsed.netInterfaces
                prevNetByServer[srv.id] = now to curNet
                // Disk I/O throughput (Linux /proc/diskstats) from the delta between polls.
                val curDisk = RemoteParsers.parseDiskIo(raw)
                val prevDisk = prevDiskByServer[srv.id]
                var dRead = 0L; var dWrite = 0L
                if (prevDisk != null) {
                    val dt = (now - prevDisk.first) / 1000.0
                    if (dt > 0) for ((dev, cur) in curDisk) {
                        val p = prevDisk.second[dev] ?: continue
                        dRead += ((cur.readBytes - p.readBytes) / dt).toLong().coerceAtLeast(0)
                        dWrite += ((cur.writeBytes - p.writeBytes) / dt).toLong().coerceAtLeast(0)
                    }
                }
                prevDiskByServer[srv.id] = now to curDisk
                val m = parsed.copy(
                    cpuPercent = aggregateCpu ?: parsed.cpuPercent,
                    perCoreCpu = perCore,
                    netInterfaces = ifaces,
                    diskReadPerSec = dRead, diskWritePerSec = dWrite,
                )
                val cpu = m.cpuPercent; val ram = m.memPercent; val disk = m.diskPercent
                recordTelemetrySample(
                    srv = srv,
                    metrics = m,
                    latency = rtt,
                    timestamp = now,
                    updateMonitor = srv.id == activeServerId,
                )
                val health = healthFromMetrics(cpu, ram, disk, rtt)
                repository.updateConnectionState(srv.id, "online", health, rtt)
            }
    }

    /**
     * Records every successful host sample, not just the currently open Monitor host. This keeps
     * retained history complete and gives CPU/RAM charts the same real sampling timestamps.
     */
    val metricsErrorsById = mutableStateMapOf<Int, String>()

    private suspend fun invalidateCurrentHealth(serverId: Int, reason: String) {
        withContext(Dispatchers.Main) {
            hostMetricsById.remove(serverId)
            metricsErrorsById[serverId] = reason
            if (serverId == selectedServerId) hostMetrics = HostMetrics.EMPTY
        }
        repository.updateHealthScore(serverId, HEALTH_SCORE_UNKNOWN)
    }

    private suspend fun recordTelemetrySample(
        srv: ServerEntity,
        metrics: HostMetrics,
        latency: Int,
        timestamp: Long = System.currentTimeMillis(),
        updateMonitor: Boolean,
    ) {
        withContext(Dispatchers.Main) {
            noteSeen(srv.id, timestamp)
            metricsErrorsById.remove(srv.id)
            metricsExpiryJobs.remove(srv.id)?.cancel()
            metricsExpiryJobs[srv.id] = viewModelScope.launch {
                delay((telemetryIntervalMs * 3).coerceAtLeast(30_000))
                telemetryProbeMutexes.computeIfAbsent(srv.id) { Mutex() }.withLock {
                    if (sparklineTimestampCache[srv.id]?.lastOrNull() == timestamp) {
                        invalidateCurrentHealth(srv.id, "Metrics are stale. Refresh to obtain current health.")
                    }
                }
            }
            hostMetricsById[srv.id] = metrics
            cpuSparklineCache[srv.id] =
                (cpuSparklineCache[srv.id].orEmpty() + metrics.cpuPercent).takeLast(30)
            ramSparklineCache[srv.id] =
                (ramSparklineCache[srv.id].orEmpty() + metrics.memPercent).takeLast(30)
            sparklineTimestampCache[srv.id] =
                (sparklineTimestampCache[srv.id].orEmpty() + timestamp).takeLast(30)
            if (updateMonitor) hostMetrics = metrics
        }
        repository.insertMetric(
            MetricHistoryEntity(
                serverId = srv.id,
                timestamp = timestamp,
                cpuUsage = metrics.cpuPercent,
                ramUsage = metrics.memPercent,
                diskUsage = metrics.diskPercent,
                latency = latency,
                // The columns are KB/s and the interface rates are bytes/s. These were written as
                // 0f on every sample, so the retained history could only ever draw a flat network
                // chart -- for data the poller had already computed one line earlier.
                networkIn = metrics.netInterfaces.sumOf { it.rxPerSec } / 1024f,
                networkOut = metrics.netInterfaces.sumOf { it.txPerSec } / 1024f,
                cpuTemperatureC = metrics.cpuTempC,
            )
        )
        withContext(Dispatchers.Main) { noteMetricHistoryChanged(srv.id) }
        evaluateAlertRules(
            srv,
            metrics.cpuPercent,
            metrics.memPercent,
            metrics.diskPercent,
            latency,
            metrics.disks,
            metrics.cpuTempC,
        )
        startHostChecks(srv, metrics.disks)
    }

    /**
     * Run a privileged action once the user confirms it: every one asks, saved sudo password or
     * not. [block] waits in [pendingSudoAction] for the SudoAuthDialog, which checks App Lock when
     * it is on ([sudoAuthUsesAppLock]), else the phone's own screen lock, else asks plainly.
     */
    private fun withSudoAuth(srv: ServerEntity, block: () -> Unit) {
        pendingSudoAction = PendingSudoAction(srv.name, block)
    }

    /** App Lock's biometrics or PIN confirm sudo actions while it is on. */
    val sudoAuthUsesAppLock: Boolean get() = isAppLockEnabled && savedPin != null

    /**
     * Run [block] with a command that elevates with sudo only when [usesSudo] says so for the host's
     * OS: the saved password is then gated and sent, otherwise neither happens.
     */
    private fun withSudoIfUsed(srv: ServerEntity, usesSudo: Boolean, block: (stdin: String?) -> Unit) {
        if (usesSudo) withSudoAuth(srv) { block(RemoteCommands.sudoStdin(srv.sudoPassword)) } else block(null)
    }

    /** Confirm the staged privileged action (called by the UI after successful biometric/PIN auth). */
    fun confirmPendingSudoAction() {
        val action = pendingSudoAction
        pendingSudoAction = null
        action?.run?.invoke()
    }

    /** Abandon the staged privileged action (user cancelled the auth prompt). */
    fun cancelPendingSudoAction() {
        pendingSudoAction = null
    }

    /** Reboot the selected host (sudo). Streams output; the connection drops as it goes down. */
    fun rebootSelectedServer() {
        val srv = selectedServer ?: return
        viewModelScope.launch {
            val os = hostOs(srv)
            withSudoIfUsed(srv, RemoteCommands.rebootUsesSudo(os)) { stdin ->
                runStreamingAction("reboot · ${srv.name}", RemoteCommands.reboot(srv.sudoPassword, os), stdin = stdin, server = srv)
            }
        }
    }

    /**
     * The host's OS family as far as it is already known, for wording that differs per OS. Commands
     * use [hostOs] instead, which asks the host when nothing is known yet.
     */
    fun knownOs(srv: ServerEntity): String =
        hostMetricsById[srv.id]?.os?.takeIf { it.isNotBlank() } ?: osByServer[srv.id].orEmpty()

    /**
     * False, after passing the reason to [report], when [srv] is a Windows host: [feature] is a Unix
     * shell script there would be nothing to run.
     */
    private suspend fun requireUnixShell(srv: ServerEntity, feature: String, report: (String) -> Unit): Boolean {
        if (RemoteCommands.hasUnixShell(hostOs(srv))) return true
        report("$feature needs a Linux, macOS or BSD host; Windows hosts have no Unix shell to run it on.")
        return false
    }

    /** Retry a single host (used by the per-host RETRY button) without touching other hosts. */
    var manualRefreshError by mutableStateOf<String?>(null)
        private set

    fun dismissManualRefreshError() {
        manualRefreshError = null
    }

    /**
     * Hosts a manual refresh is re-checking that were online when it began. The Hosts list shows
     * them as being checked, but the tabs that pick from online hosts keep them: dropping them moved
     * Monitor and Terminal to another host and cleared Fleet's targets on every pull.
     */
    private val recheckingOnlineIds = mutableStateListOf<Int>()

    /**
     * Whether a tab that only offers online hosts (Monitor, Terminal, SFTP, Containers, Fleet
     * targets) offers [server]: online, or online until a manual refresh began re-checking it.
     */
    fun isPickableHost(server: ServerEntity): Boolean =
        server.status == "online" || (server.status == "connecting" && server.id in recheckingOnlineIds)

    /**
     * Whether Fleet lets the user pick [server] by name: online, or with auto refresh off, whose
     * state OmniTerm does not check, so only the user decides to run on it.
     */
    fun isFleetPickable(server: ServerEntity): Boolean = isPickableHost(server) || !server.autoRefresh

    /**
     * The hosts a Fleet run on [targets] reaches out of [hosts]: online ones, and hosts with auto
     * refresh off only when picked by name. A group, a tag or All online leaves those out.
     */
    internal fun fleetRunHosts(targets: FleetTargets, hosts: List<ServerEntity>): List<ServerEntity> =
        hosts.filter { host ->
            targets.matches(host) && if (host.autoRefresh) isPickableHost(host) else targets.mode == FleetTargetMode.Servers
        }

    /** Fleet's All online: the online hosts that are checked by themselves. */
    fun allOnlineHosts(hosts: List<ServerEntity>): List<ServerEntity> = hosts.filter { it.autoRefresh && isPickableHost(it) }

    /** Whether host [serverId] is checked, and its terminals reconnected, by OmniTerm itself. */
    private fun autoRefreshOn(serverId: Int): Boolean = servers.value.firstOrNull { it.id == serverId }?.autoRefresh != false

    /** When each host was last checked, by the poll or by hand, for the state a host with auto refresh off shows. */
    val lastCheckedAt = mutableStateMapOf<Int, Long>()

    /**
     * Turns host [serverId]'s auto refresh on or off. Off, nothing automatic reaches it: no polling,
     * no alert checks, schedules and pulls skip it, a dropped terminal waits for Reconnect, and its
     * open alerts pause ([pauseAlertsOf]). On again, it is checked at once and then with the
     * others, and that first check opens each paused alert again or resolves it ([applyAlertSample]).
     */
    fun setAutoRefresh(serverId: Int, on: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateAutoRefresh(serverId, on)
            if (!on) {
                pauseAlertsOf(serverId)
                // A check under way stops, and what the automatic checks found stops showing:
                // the row shows the last known state instead, until the user checks it.
                activeProbes.remove(serverId)?.cancel()
                val wasOnline = withContext(Dispatchers.Main) { serverId in recheckingOnlineIds }
                if (repository.getServerById(serverId)?.status == "connecting") {
                    repository.updateReachability(serverId, if (wasOnline) "online" else "offline", 0)
                }
                withContext(Dispatchers.Main) {
                    probedServerIds.remove(serverId)
                    recheckingOnlineIds.remove(serverId)
                    tunnelDownReasons.remove(serverId)
                }
                repository.getServerById(serverId)?.let { markHostChecksSkipped(it) }
                startEndpointChecks()
                return@launch
            }
            val srv = repository.getServerById(serverId) ?: return@launch
            if (activeProbes[srv.id]?.isActive != true) {
                activeProbes[srv.id] = viewModelScope.launch(Dispatchers.IO) { probeServer(srv) }
            }
            startEndpointChecks()
        }
    }

    /**
     * Host [serverId]'s open alerts pause (owner, 2026-11-30): they stay listed, marked paused, but
     * notify nothing and count nowhere ([OpenAlerts]), and the history notes when.
     */
    private suspend fun pauseAlertsOf(serverId: Int) = alertStateMutex.withLock {
        val now = System.currentTimeMillis()
        repository.pauseAlertsOf(serverId, now)
        repository.getActiveAlerts().filter { it.serverId == serverId && it.pausedAt == now }.forEach { alert ->
            recordAlertHistory(alert, "paused")
            clearAlertNotification(alert.ruleId, alert.serverId)
        }
    }

    /** What one of a host's checks shows while its auto refresh is off: skipped, not failed. */
    private fun skippedCheck(target: String = "") =
        EndpointChecks.Result(null, getApplication<Application>().getString(R.string.check_skipped_auto_refresh_off), target)

    /** Host [srv]'s host checks (Host offline and the ones run on it) say they were skipped: its auto refresh is off. */
    private suspend fun markHostChecksSkipped(srv: ServerEntity) {
        if (!alertsEnabled) return
        val rules = (repository.getRulesForServer(srv.id) + repository.getRulesForServer(0))
            .filter { it.enabled && HostChecks.isHostCheck(it.metricName) }
        if (rules.isEmpty()) return
        val skipped = skippedCheck()
        withContext(Dispatchers.Main) { rules.forEach { hostCheckResults[it.id to srv.id] = skipped } }
    }

    /** Shows [list] as being checked, remembering which of them were online. */
    private suspend fun markChecking(list: List<ServerEntity>) {
        withContext(Dispatchers.Main) {
            list.filter { it.status == "online" && it.id !in recheckingOnlineIds }.forEach { recheckingOnlineIds.add(it.id) }
        }
        list.forEach { repository.updateReachability(it.id, "connecting", 0) }
    }

    private suspend fun doneRechecking(ids: List<Int>) {
        if (ids.isEmpty()) return
        withContext(Dispatchers.Main) { recheckingOnlineIds.removeAll(ids) }
    }

    /**
     * [markChecking] shows the host as being checked until its probe answers. Monitor passes false:
     * it lists only online hosts, so a host marked as being checked left its selector and Monitor
     * switched to another host on every pull.
     */
    fun refreshServer(serverId: Int, markChecking: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { manualRefreshError = null }
            if (markChecking) repository.getServerById(serverId)?.let { markChecking(listOf(it)) }
            val srv = repository.getAllServers().find { it.id == serverId }
            if (srv == null) {
                doneRechecking(listOf(serverId))
                withContext(Dispatchers.Main) { manualRefreshError = "Refresh failed: host was removed." }
                return@launch
            }
            allowHostKeyPromptAgain(srv)
            probeServer(srv)
            doneRechecking(listOf(serverId))
            val refreshed = repository.getServerById(serverId)
            val failure = when {
                refreshed == null -> "Refresh failed: host was removed."
                refreshed.status == "offline" ->
                    "Refresh failed for ${srv.name}: the host did not respond on its configured SSH route."
                refreshed.authStatus == "failed" ->
                    "Refresh failed for ${srv.name}: ${refreshed.authError ?: "SSH authentication failed."}"
                refreshed.healthScore < 0 -> withContext(Dispatchers.Main) {
                    "Refresh failed for ${srv.name}: ${metricsErrorsById[serverId] ?: "Current metrics could not be verified."}"
                }
                else -> null
            }
            withContext(Dispatchers.Main) { manualRefreshError = failure }
        }
    }

    // Sustained-breach windows per (rule, host), with jitter hysteresis and sampling-gap
    // restart so triggering stays consistent across noisy metrics and polling pauses.
    private val alertBreachTracker = AlertBreachTracker()
    /** Keeps evaluation, rule mutation, acknowledgement, and mute/recovery transitions atomic. */
    private val alertStateMutex = Mutex()

    private fun triggerWindowMs(window: String): Long =
        (window.trim().removeSuffix("m").toLongOrNull() ?: 0L) * 60_000L

    private suspend fun evaluateAlertRules(
        srv: ServerEntity, cpu: Float, ram: Float, disk: Float, latency: Int,
        mounts: List<DiskUsage> = emptyList(),
        cpuTempC: Float? = null,
    ) = alertStateMutex.withLock {
        // A host with auto refresh off raises no alert, even from a refresh the user asked for.
        if (!alertsEnabled || !srv.autoRefresh) return@withLock
        // TLS and URL checks and host checks are not metrics: they run on their own pace
        // (runEndpointChecks, runHostChecks, evaluateHostOffline), and here they would read as
        // "not breaching" and close their incidents every poll.
        val rules = (repository.getRulesForServer(srv.id) + repository.getRulesForServer(0))
            .filter { it.enabled && !EndpointChecks.isEndpointMetric(it.metricName) && !HostChecks.isHostCheck(it.metricName) }
        val activeAlerts = repository.getActiveAlerts()
        val now = System.currentTimeMillis()
        // A sampling gap longer than a few poll intervals means we observed nothing —
        // the window must restart rather than count the unobserved time as breached.
        val staleGapMs = (telemetryIntervalMs * 3).coerceAtLeast(90_000L)
        for (r in rules) {
            // Disk rules check the rule's own mount point when we have per-mount data; the
            // aggregate figure is only a fallback for the root mount.
            val currentValue: Float? = when (r.metricName) {
                "CPU Usage" -> cpu
                "Memory Usage" -> ram
                "Disk Usage" -> mounts.find { it.mount == r.mountPoint }?.percent
                    ?: disk.takeIf { r.mountPoint.isBlank() || r.mountPoint == "/" }
                "Latency" -> latency.toFloat()
                // Null on hosts with no thermal sensor (many VMs/containers). A null current value
                // is treated as "not breaching", so the rule simply never fires there.
                "Temperature" -> cpuTempC
                else -> null
            }
            val overThreshold = currentValue != null && currentValue > r.thresholdValue
            applyAlertSample(r, srv.alertSubject(), currentValue, overThreshold, activeAlerts, now, staleGapMs)
        }
    }

    /**
     * Feeds one reading of [r] on [srv] to its breach window, then opens or resolves the incident.
     * Callers hold [alertStateMutex].
     */
    private suspend fun applyAlertSample(
        r: AlertRuleEntity,
        subject: AlertSubject,
        currentValue: Float?,
        overThreshold: Boolean,
        activeAlerts: List<ActiveAlertEntity>,
        now: Long,
        staleGapMs: Long,
        notificationTarget: String = subject.host,
        notificationText: String? = null,
    ) {
        // A check under way when its host's auto refresh was turned off (a probe, a URL or TLS
        // check, a host check) ends after that host's alerts paused: it opens, reopens and resolves
        // nothing. Read here, under the alert lock, as setAutoRefresh saves the choice before it
        // pauses the host's alerts under the same lock; the caller's copy of the host can be older.
        if (AlertSubjects.kind(subject.id) == AlertSubjects.Kind.HOST && repository.getServerById(subject.id)?.autoRefresh == false) return
        val breachKey = r.id to subject.id
        val triggered = alertBreachTracker.onSample(
            breachKey, overThreshold, now,
            windowMs = triggerWindowMs(r.triggerWindow),
            staleGapMs = staleGapMs,
        )

        val existing = activeAlerts.find { it.ruleId == r.id && it.serverId == subject.id }
        val currentAlert = existing?.let { alert ->
            if (currentValue != null && alert.currentValue != currentValue) {
                // Refresh the reading without replacing the incident row. Re-inserting it
                // would silently clear acknowledgement and mute state.
                repository.updateAlertCurrentValue(alert.id, currentValue)
                alert.copy(currentValue = currentValue)
            } else {
                alert
            }
        }

        if (currentAlert != null && OpenAlerts.isPaused(currentAlert)) {
            // Paused while the host's auto refresh was off; it is back on, and this is the first
            // check since. Still failing, the incident opens again, notifying once as a new one
            // does; passing, it is resolved. Either way the history notes when it resumed.
            val resumed = currentAlert.copy(resumedAt = now)
            if (overThreshold) {
                repository.resumeAlert(currentAlert.id, now)
                recordAlertHistory(resumed, "reopened", subject.name)
                if (OpenAlerts.isFiring(resumed, now)) {
                    postAlertNotification(subject, r, currentValue ?: 0f, notificationTarget, notificationText)
                    forwardAlertOpened(r, subject, currentValue ?: 0f, now, notificationTarget, notificationText)
                }
            } else {
                resolveIncident(r, subject, resumed, currentValue, now)
            }
            return
        }

        if (triggered) {
            // Check the incident for this rule on this concrete host. Global rules share the
            // same rule id across hosts, so serverId must be part of the match.
            val currentlyActive = currentAlert != null
            val isMuted = currentAlert?.mutedUntil?.let { it > now } ?: false

            if (!currentlyActive && !isMuted) {
                val alert = ActiveAlertEntity(
                    ruleId = r.id,
                    serverId = subject.id,
                    metricName = r.metricName,
                    currentValue = currentValue ?: 0f,
                    thresholdValue = r.thresholdValue,
                    severity = r.severity,
                    triggeredTime = now
                )
                repository.insertAlert(alert)
                postAlertNotification(subject, r, currentValue ?: 0f, notificationTarget, notificationText)
                // Opt-in per rule: its runbook runs on this host, in the background, once.
                if (r.runbookAuto && r.runbookScriptId != null && subject.id > 0) AlertRunbooks.start(getApplication(), r.id, subject.id, now)
                forwardAlertOpened(r, subject, currentValue ?: 0f, now, notificationTarget, notificationText)
            }
        } else if (!overThreshold && alertBreachTracker.clearedFor(breachKey)) {
            // Recovered — but only after enough consecutive clean samples (hysteresis),
            // so one jittery dip doesn't flap an incident closed and re-open.
            if (currentAlert != null) resolveIncident(r, subject, currentAlert, currentValue, now)
        }
    }

    /** Sends an incident of [r] on [subject] that just opened to the alert forwarding target, if one is set. */
    private suspend fun forwardAlertOpened(r: AlertRuleEntity, subject: AlertSubject, value: Float, now: Long, target: String, detail: String?) {
        forwardAlert(
            AlertForwarding.Event(
                resolved = false, severity = r.severity, host = subject.name, rule = r.metricName,
                title = alertNotificationTitle(r, subject),
                text = alertNotificationText(subject, r, value, target, detail),
                value = value, threshold = r.thresholdValue, timeMs = now,
            ),
        )
    }

    /** Closes [alert]: the history says resolved, its notification goes, and forwarding is told unless it was muted. */
    private suspend fun resolveIncident(r: AlertRuleEntity, subject: AlertSubject, alert: ActiveAlertEntity, value: Float?, now: Long) {
        recordAlertHistory(alert, "resolved", subject.name)
        repository.deleteAlert(alert.id)
        clearAlertNotification(r.id, subject.id)
        // A muted incident stays quiet everywhere, its recovery included.
        if (alert.mutedUntil <= now) {
            forwardAlert(
                AlertForwarding.Event(
                    resolved = true, severity = r.severity, host = subject.name, rule = r.metricName,
                    title = "Resolved: ${subject.name}", text = "${r.metricName} on ${subject.name} is back to normal",
                    value = value ?: alert.currentValue, threshold = r.thresholdValue, timeMs = now,
                ),
            )
        }
    }

    /** When each (rule, host) TLS or URL check is next due. */
    private val endpointChecksDueAt = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Long>()

    /** What each (rule, host) TLS or URL check last saw, for the rule list. */
    val endpointCheckResults = mutableStateMapOf<Pair<Int, Int>, EndpointChecks.Result>()

    private val endpointCheckRounds = LatestRun(viewModelScope, Dispatchers.IO)

    /**
     * Runs every TLS and URL check that is due, from this phone. Called each telemetry cycle, so
     * the checks pause with polling (battery saver) and never overlap a previous round. Asked
     * during a round (a rule just added), it runs another round right after that one.
     */
    private fun startEndpointChecks() = endpointCheckRounds.request { runEndpointChecks() }

    private suspend fun runEndpointChecks() {
        if (!alertsEnabled) return
        // From a phone with no network every check fails, which says nothing about the endpoints.
        if (!phoneHasNetwork()) return
        val rules = repository.getAllRules().filter { it.enabled && EndpointChecks.isEndpointMetric(it.metricName) }
        if (rules.isEmpty()) return
        val servers = repository.getAllServers()
        if (servers.any { it.tunnelId != null }) TunnelManager.attach(repository)
        val limit = Semaphore(ENDPOINT_CHECK_PARALLELISM)
        coroutineScope {
            for (rule in rules) {
                for (srv in servers.filter { rule.serverId == 0 || it.id == rule.serverId }) {
                    val key = rule.id to srv.id
                    if (!srv.autoRefresh) {
                        // Not checked, so no alert either: the rule says why rather than failing.
                        endpointChecksDueAt.remove(key)
                        withContext(Dispatchers.Main) { endpointCheckResults[key] = skippedCheck(rule.target) }
                        continue
                    }
                    if (System.currentTimeMillis() < (endpointChecksDueAt[key] ?: 0L)) continue
                    launch {
                        limit.withPermit {
                            val tunnelNow = HostRoute.tunnelNow(repository, srv.tunnelId)
                            val result = EndpointChecks.run(
                                rule, srv.host,
                                tunnel = tunnelNow?.let { id -> { com.jetsetslow.omniterm.data.tunnel.TunnelSocketFactory.javaSocket(id, com.jetsetslow.omniterm.data.tunnel.TunnelUse.OTHER) } },
                                tunnelHost = srv.tunnelHost.takeIf { tunnelNow != null }.orEmpty(),
                                tunnelName = tunnelNow?.let { repository.getTunnel(it)?.name }.orEmpty(),
                                pings = pingEngine,
                            )
                            val now = System.currentTimeMillis()
                            val breached = result.value?.let { EndpointChecks.breached(rule, it) } == true
                            endpointChecksDueAt[key] = now + endpointCheckIntervalMs(rule, result, breached)
                            withContext(Dispatchers.Main) { endpointCheckResults[key] = result }
                            evaluateEndpointRule(rule, srv, result)
                        }
                    }
                }
            }
        }
    }

    /**
     * URL, ping, TCP and DNS checks run every poll, but at most once a minute. A certificate changes
     * rarely, so TLS checks run every six hours: hourly while one is close to expiry (so a renewal
     * is seen soon), and every quarter hour after one could not connect.
     */
    private fun endpointCheckIntervalMs(rule: AlertRuleEntity, result: EndpointChecks.Result, breached: Boolean): Long = when {
        EndpointChecks.isTimed(rule.metricName) -> telemetryIntervalMs.coerceAtLeast(60_000L)
        result.value == null -> 15 * 60_000L
        breached -> 60 * 60_000L
        else -> 6 * 60 * 60_000L
    }

    private suspend fun evaluateEndpointRule(rule: AlertRuleEntity, srv: ServerEntity, result: EndpointChecks.Result) =
        alertStateMutex.withLock {
            // Nothing observed (no TLS there, an unusable target): leave any incident as it is.
            val value = result.value ?: return@withLock
            if (!alertsEnabled) return@withLock
            // The rule may have been edited or deleted while the check ran.
            val current = repository.getAllRules().find { it.id == rule.id }
            if (current != rule) return@withLock
            applyAlertSample(
                rule, srv.alertSubject(), value, EndpointChecks.breached(rule, value), repository.getActiveAlerts(),
                now = System.currentTimeMillis(),
                staleGapMs = endpointCheckIntervalMs(rule, result, breached = true) * 3,
                notificationTarget = result.target,
            )
        }

    /** Forget a rule's check pace and results, so an edited or new rule is checked at once. */
    private fun resetEndpointChecks(ruleId: Int) {
        endpointChecksDueAt.keys.removeIf { it.first == ruleId }
        backupChecksDueAt.keys.removeIf { it.first == ruleId }
        // Host checks share one probe per host, so any rule change makes every host due again.
        hostChecksDueAt.clear()
        viewModelScope.launch(Dispatchers.Main) {
            endpointCheckResults.keys.filter { it.first == ruleId }.forEach(endpointCheckResults::remove)
            hostCheckResults.keys.filter { it.first == ruleId }.forEach(hostCheckResults::remove)
        }
    }

    /**
     * Whether the phone has a network at all. Without one every host and endpoint looks down, so
     * Host Offline and the phone-side checks record nothing rather than alert about all of them.
     * Unknown counts as yes, so a platform quirk cannot silence alerts.
     */
    private fun phoneHasNetwork(): Boolean = runCatching {
        val cm = getApplication<Application>().getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
        cm.activeNetwork != null
    }.getOrDefault(true)

    /** When each host's [HostChecks.PROBE] is next due, by host id. */
    private val hostChecksDueAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val hostCheckRuns = java.util.concurrent.ConcurrentHashMap<Int, LatestRun>()

    /** What each (rule, host) host check last read, for the rule list; value null when unknown. */
    val hostCheckResults = mutableStateMapOf<Pair<Int, Int>, EndpointChecks.Result>()

    /** At most once a minute, and never more often than the host is polled. */
    private fun hostCheckIntervalMs() = telemetryIntervalMs.coerceAtLeast(60_000L)

    /**
     * Runs the host-check probe on [srv] when one of its rules needs it and it is due. Its own job,
     * so the extra command never holds the host's metrics probe or the fleet-wide probe limit.
     * Asked during a run (a rule just added), it runs again right after, if that is due.
     */
    private fun startHostChecks(srv: ServerEntity, disks: List<DiskUsage>) {
        if (!alertsEnabled || !srv.autoRefresh) return
        hostCheckRuns.computeIfAbsent(srv.id) { LatestRun(viewModelScope, Dispatchers.IO) }.request {
            if (System.currentTimeMillis() >= (hostChecksDueAt[srv.id] ?: 0L)) runHostChecks(srv, disks)
        }
    }

    private suspend fun runHostChecks(srv: ServerEntity, disks: List<DiskUsage>) {
        // Due again before the rules are read: a rule added meanwhile clears this, so the run
        // queued behind this one checks it now rather than a minute later.
        val dueAt = System.currentTimeMillis() + hostCheckIntervalMs()
        hostChecksDueAt[srv.id] = dueAt
        val rules = (repository.getRulesForServer(srv.id) + repository.getRulesForServer(0))
            .filter { it.enabled && HostChecks.runsOnHost(it.metricName) }
        if (rules.isEmpty()) {
            // Nothing to check: look again next poll, as before.
            hostChecksDueAt.remove(srv.id, dueAt)
            return
        }
        val (probed, own) = rules.partition { HostChecks.needsProbe(it.metricName) }
        if (probed.isNotEmpty()) runHostProbe(srv, probed, disks)
        for (rule in own) {
            when (rule.metricName) {
                HostChecks.BACKUP_AGE -> runBackupCheck(srv, rule)
                HostChecks.IMAGE_UPDATES -> runImageUpdateCheck(srv, rule)
                else -> runScriptCheck(srv, rule)
            }
        }
    }

    /** Each host's last image-update check, for Containers → Images and the Image Updates rule. */
    val imageUpdateReports = mutableStateMapOf<Int, ImageUpdates.Report>()
    /** Hosts whose images are being checked now. */
    val imageUpdatesChecking = mutableStateListOf<Int>()
    private val imageUpdateLocks = java.util.concurrent.ConcurrentHashMap<Int, Mutex>()

    /**
     * [srv]'s image-update report, no older than [maxAgeMs]: the last one when it is that fresh,
     * else a new check, one at a time per host. Null when the host could not be asked.
     */
    private suspend fun imageUpdateReport(srv: ServerEntity, maxAgeMs: Long): ImageUpdates.Report? =
        imageUpdateLocks.computeIfAbsent(srv.id) { Mutex() }.withLock {
            val last = withContext(Dispatchers.Main) { imageUpdateReports[srv.id] }
            if (last != null && System.currentTimeMillis() - last.checkedAt < maxAgeMs) return@withLock last
            withContext(Dispatchers.Main) { imageUpdatesChecking.add(srv.id) }
            try {
                val app = getApplication<Application>()
                val raw = executeSshCommand(srv, ImageUpdates.LIST)
                if (!ranOnHost(raw)) return@withLock null
                val listing = ImageUpdates.parseListing(raw)
                val now = System.currentTimeMillis()
                val report = when {
                    listing.runtimes.isEmpty() -> ImageUpdates.Report(now, emptyList(), app.getString(R.string.image_updates_no_runtime))
                    !listing.curl && listing.images.isNotEmpty() ->
                        ImageUpdates.Report(now, emptyList(), app.getString(R.string.image_updates_no_curl))
                    else -> {
                        val refs = ImageUpdates.refsToCheck(listing)
                        val remote = if (refs.isEmpty()) {
                            emptyMap()
                        } else {
                            val answer = executeSshCommand(srv, ImageUpdates.checkCommand(refs))
                            if (!ranOnHost(answer)) return@withLock null
                            ImageUpdates.parseCheck(answer)
                        }
                        ImageUpdates.report(listing, remote, now)
                    }
                }
                withContext(Dispatchers.Main) { imageUpdateReports[srv.id] = report }
                report
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { imageUpdatesChecking.remove(srv.id) }
            }
        }

    /**
     * Containers → Images: checks the selected host's images now, unless they were checked in
     * the last 10 minutes; registries are asked no more often than that.
     */
    fun checkImageUpdates() {
        val srv = selectedServer ?: return
        if (srv.id in imageUpdatesChecking) return
        viewModelScope.launch(Dispatchers.IO) { imageUpdateReport(srv, ImageUpdates.MANUAL_INTERVAL_MS) }
    }

    /**
     * An [HostChecks.IMAGE_UPDATES] rule on [srv]: the number of images with an update, from a
     * check at most 6 hours old. A host that cannot be asked, or whose images could not be
     * compared at all, reads as unknown with the reason.
     */
    private suspend fun runImageUpdateCheck(srv: ServerEntity, rule: AlertRuleEntity) {
        val key = rule.id to srv.id
        val app = getApplication<Application>()
        if (hostOs(srv) == "Windows") {
            withContext(Dispatchers.Main) { hostCheckResults[key] = EndpointChecks.Result(null, app.getString(R.string.host_check_unknown), "") }
            return
        }
        val report = imageUpdateReport(srv, ImageUpdates.RULE_INTERVAL_MS) ?: return
        alertStateMutex.withLock {
            if (!alertsEnabled) return@withLock
            if (repository.getAllRules().find { it.id == rule.id } != rule) return@withLock
            val problem = report.problem
                ?: report.images.firstOrNull()?.reason?.takeIf { report.images.isNotEmpty() && !report.anyCompared }
            if (problem != null) {
                withContext(Dispatchers.Main) { hostCheckResults[key] = EndpointChecks.Result(null, app.getString(R.string.script_check_unknown, problem), "") }
                return@withLock
            }
            val value = ImageUpdates.count(report)
            val names = ImageUpdates.names(report)
            withContext(Dispatchers.Main) {
                hostCheckResults[key] = EndpointChecks.Result(value, HostChecks.summary(HostChecks.IMAGE_UPDATES, value, names), "")
            }
            applyAlertSample(
                rule, srv.alertSubject(), value, value > rule.thresholdValue, repository.getActiveAlerts(), System.currentTimeMillis(),
                staleGapMs = hostCheckIntervalMs() * 3,
                notificationText = HostChecks.alertText(HostChecks.IMAGE_UPDATES, value, rule.thresholdValue, names),
            )
        }
    }

    /** When each (rule, host) Backup Age check is next due: repositories are read every 15 minutes. */
    private val backupChecksDueAt = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Long>()

    /**
     * Reads a [HostChecks.BACKUP_AGE] rule's repository on [srv] when it is due. The password goes
     * on the command's standard input, never in the command. A check that never ran (no
     * connection) leaves any incident as it is; a busy repository reads as unknown.
     */
    private suspend fun runBackupCheck(srv: ServerEntity, rule: AlertRuleEntity) {
        val key = rule.id to srv.id
        val now = System.currentTimeMillis()
        if (now < (backupChecksDueAt[key] ?: 0L)) return
        backupChecksDueAt[key] = now + BackupChecks.INTERVAL_MS
        val app = getApplication<Application>()
        suspend fun show(result: EndpointChecks.Result) = withContext(Dispatchers.Main) { hostCheckResults[key] = result }
        val target = BackupChecks.decode(rule.target)
        BackupChecks.problem(target)?.let { return show(EndpointChecks.Result(null, app.getString(R.string.script_check_unknown, it), "")) }
        target!!
        val outcome = if (BackupChecks.readsProxmoxTasks(target)) {
            proxmoxBackupOutcome(srv, target)
        } else {
            if (hostOs(srv) == "Windows") return show(EndpointChecks.Result(null, app.getString(R.string.host_check_unknown), ""))
            val raw = executeSshCommand(srv, BackupChecks.command(target), stdin = rule.secret.substringBefore('\n') + "\n")
            BackupChecks.parse(target, raw, System.currentTimeMillis() / 1000)
        }
        if (outcome == null) {
            // Never ran: try again at the next poll rather than in 15 minutes.
            backupChecksDueAt.remove(key)
            return
        }
        alertStateMutex.withLock {
            if (!alertsEnabled) return@withLock
            // The rule may have been edited or deleted while the repository was read.
            if (repository.getAllRules().find { it.id == rule.id } != rule) return@withLock
            val value = outcome.value
            if (value == null) {
                show(EndpointChecks.Result(null, app.getString(R.string.script_check_unknown, outcome.detail.ifBlank { "the repository is busy" }), ""))
                return@withLock
            }
            show(EndpointChecks.Result(value, BackupChecks.summary(value, outcome.detail), ""))
            applyAlertSample(
                rule, srv.alertSubject(), value, BackupChecks.breached(value, rule.thresholdValue), repository.getActiveAlerts(), System.currentTimeMillis(),
                staleGapMs = BackupChecks.INTERVAL_MS * 3,
                notificationText = BackupChecks.alertText(target, value, rule.thresholdValue, outcome.detail),
            )
        }
    }

    /**
     * A vzdump rule with no folder, read from the backup tasks of the Proxmox VE server saved for
     * [srv]'s address (or its tunnel address): only read, through the server's own tunnel when it
     * has one. Unknown (a null value, saying why) when no server is saved for it or it cannot be read.
     */
    private suspend fun proxmoxBackupOutcome(srv: ServerEntity, target: BackupChecks.Target): BackupChecks.Outcome {
        val addresses = listOf(srv.host, srv.tunnelHost).filter { it.isNotBlank() }
        val server = repository.getAllProxmoxServers().firstOrNull { s -> listOf(s.host, s.tunnelHost).any { a -> addresses.any { Proxmox.sameHost(a, it) } } }
            ?: return BackupChecks.Outcome(null, getApplication<Application>().getString(R.string.backup_no_proxmox_server, srv.host))
        return try {
            BackupChecks.fromProxmox(target, proxmoxOverview(server, maxAgeMs = BackupChecks.INTERVAL_MS / 2), System.currentTimeMillis() / 1000)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            BackupChecks.Outcome(null, "${server.name}: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Reads every [HostChecks.PROBE] check in [rules] on [srv] with one command. */
    private suspend fun runHostProbe(srv: ServerEntity, rules: List<AlertRuleEntity>, disks: List<DiskUsage>) {
        // The probe is POSIX sh; Windows has none of these tools, so its checks stay unknown.
        val reading = if (hostOs(srv) == "Windows") {
            null
        } else {
            val raw = executeSshCommand(srv, HostChecks.PROBE)
            // A probe that never ran says nothing; leave every incident as it is.
            if (!ranOnHost(raw)) return
            HostChecks.parse(raw)
        }
        val now = System.currentTimeMillis()
        alertStateMutex.withLock {
            if (!alertsEnabled) return@withLock
            val activeAlerts = repository.getActiveAlerts()
            for (rule in rules) {
                val key = rule.id to srv.id
                val sample = reading?.let { HostChecks.valueOf(rule.metricName, it, disks, now / 1000) }
                val result = if (sample == null) {
                    EndpointChecks.Result(null, getApplication<Application>().getString(R.string.host_check_unknown), "")
                } else {
                    EndpointChecks.Result(sample.first, HostChecks.summary(rule.metricName, sample.first, sample.second), "")
                }
                withContext(Dispatchers.Main) { hostCheckResults[key] = result }
                if (sample == null) continue
                applyAlertSample(
                    rule, srv.alertSubject(), sample.first, sample.first > rule.thresholdValue, activeAlerts, now,
                    staleGapMs = hostCheckIntervalMs() * 3,
                    notificationText = HostChecks.alertText(rule.metricName, sample.first, rule.thresholdValue, sample.second),
                )
            }
        }
    }

    /**
     * Runs a [HostChecks.SCRIPT_CHECK] rule's script on [srv] and feeds its exit status to the
     * rule. A script that cannot be a check, or does not target this host, reads as unknown with
     * the reason; one that never ran (no connection) leaves the incident as it is.
     */
    private suspend fun runScriptCheck(srv: ServerEntity, rule: AlertRuleEntity) {
        val app = getApplication<Application>()
        val key = rule.id to srv.id
        suspend fun unknown(reason: String) = withContext(Dispatchers.Main) {
            hostCheckResults[key] = EndpointChecks.Result(null, app.getString(R.string.script_check_unknown, reason), "")
        }
        val script = ScriptChecks.scriptId(rule)?.let { id -> repository.getAllScripts().find { it.id == id } }
        ScriptChecks.problem(script, script?.let { commandDangerHits(it.command) }.orEmpty())?.let { return unknown(it) }
        script!!
        if (fleetHostsScriptSkips(script, listOf(srv), hostMetricsById).isNotEmpty()) {
            return unknown(app.getString(R.string.script_check_wrong_target, scriptTargetLabel(script)))
        }
        val raw = try {
            withTimeoutOrNull(ScriptChecks.TIMEOUT_MS) {
                val os = hostOs(srv)
                val filled = ScriptParams.fill(script.command, emptyMap(), ScriptParams.shellFor(os), ScriptParams.HostVars.of(srv, os))
                val (creds, command) = savedScriptRun(srv, filled)
                sshTransport.exec(creds, command)
            } ?: "SSH Error: command failed (${ScriptChecks.TIMED_OUT.toInt()}): " +
                app.getString(R.string.script_check_timed_out, ScriptChecks.TIMEOUT_MS / 1000)
        } catch (e: ScriptParams.UnsafeValueException) {
            return unknown(e.message ?: "unsafe value")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            "SSH Error: ${e.message ?: "unknown error"}"
        }
        // Never ran: says nothing about the check, so any incident stays as it is.
        val (status, line) = ScriptChecks.outcome(raw) ?: return
        val names = listOf(script.name, line)
        alertStateMutex.withLock {
            if (!alertsEnabled) return@withLock
            // The rule may have been edited or deleted while the script ran.
            if (repository.getAllRules().find { it.id == rule.id } != rule) return@withLock
            withContext(Dispatchers.Main) {
                hostCheckResults[key] = EndpointChecks.Result(status, HostChecks.summary(HostChecks.SCRIPT_CHECK, status, names), "")
            }
            applyAlertSample(
                rule, srv.alertSubject(), status, status > rule.thresholdValue, repository.getActiveAlerts(), System.currentTimeMillis(),
                staleGapMs = hostCheckIntervalMs() * 3,
                notificationText = HostChecks.alertText(HostChecks.SCRIPT_CHECK, status, rule.thresholdValue, names),
            )
        }
    }

    /**
     * How [srv] runs a saved script's [command], placeholders already filled: a built-in preset
     * in the app's own form for that host, anything else in the user's login shell, as Fleet runs it.
     */
    private suspend fun savedScriptRun(srv: ServerEntity, command: String): Pair<SshCredentials, String> {
        val preset = builtInPresetCommand(srv, command)
        return (if (preset != null) buildCredentials(srv) else loginShellCredentials(srv)) to (preset ?: command)
    }

    /**
     * Feeds [srv]'s Host Offline rules the verdict of the probe that just finished: 1 when it could
     * not be reached, 0 when it answered. Skipped while the phone has no network, and for a probe
     * that left the host still being checked.
     */
    private suspend fun evaluateHostOffline(srv: ServerEntity) {
        if (!alertsEnabled || !srv.autoRefresh) return
        val rules = (repository.getRulesForServer(srv.id) + repository.getRulesForServer(0))
            .filter { it.enabled && it.metricName == HostChecks.HOST_OFFLINE }
        if (rules.isEmpty()) return
        val value = when (repository.getServerById(srv.id)?.status) {
            "offline" -> 1f
            "online" -> 0f
            else -> return
        }
        if (value > 0f && !phoneHasNetwork()) return
        alertStateMutex.withLock {
            if (!alertsEnabled) return@withLock
            val activeAlerts = repository.getActiveAlerts()
            val now = System.currentTimeMillis()
            for (rule in rules) {
                withContext(Dispatchers.Main) {
                    hostCheckResults[rule.id to srv.id] = EndpointChecks.Result(value, HostChecks.describe(HostChecks.HOST_OFFLINE, value), "")
                }
                applyAlertSample(
                    rule, srv.alertSubject(), value, value > rule.thresholdValue, activeAlerts, now,
                    staleGapMs = (telemetryIntervalMs * 3).coerceAtLeast(90_000L),
                    notificationText = HostChecks.alertText(HostChecks.HOST_OFFLINE, value, rule.thresholdValue, emptyList()),
                )
            }
        }
    }

    /** When each device's rules are next read, by subject ([AlertSubjects]). */
    private val deviceChecksDueAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val deviceCheckRounds = LatestRun(viewModelScope, Dispatchers.IO)

    /** At most once a minute, and never more often than hosts are polled. */
    private fun deviceCheckIntervalMs() = telemetryIntervalMs.coerceAtLeast(DeviceChecks.MIN_INTERVAL_MS)

    /**
     * Reads every SNMP device and Proxmox VE server an alert rule watches, when it is due: one poll
     * per device for all its rules, from this phone. Called each telemetry cycle, so it pauses with
     * polling (battery saver). Only reads: nothing here changes a device or a guest.
     */
    private fun startDeviceChecks() = deviceCheckRounds.request { runDeviceChecks() }

    private suspend fun runDeviceChecks() {
        if (!alertsEnabled) return
        // From a phone with no network every device fails to answer, which says nothing about it.
        if (!phoneHasNetwork()) return
        val rules = repository.getAllRules().filter { it.enabled && DeviceChecks.isDeviceCheck(it.metricName) && AlertSubjects.isDevice(it.serverId) }
        if (rules.isEmpty()) return
        val interval = deviceCheckIntervalMs()
        coroutineScope {
            for ((subject, subjectRules) in rules.groupBy { it.serverId }) {
                val now = System.currentTimeMillis()
                if (now < (deviceChecksDueAt[subject] ?: 0L)) continue
                deviceChecksDueAt[subject] = now + interval
                launch { checkDevice(subject, subjectRules, interval) }
            }
        }
    }

    /**
     * One read of device [subject] for its [rules]: a poll younger than half the pace (the screen's,
     * say) is used as it is. A device that cannot be read leaves every incident as it is.
     */
    private suspend fun checkDevice(subject: Int, rules: List<AlertRuleEntity>, interval: Long) {
        val id = AlertSubjects.deviceId(subject)
        when (AlertSubjects.kind(subject)) {
            AlertSubjects.Kind.SNMP -> {
                val device = repository.getAllSnmpDevices().find { it.id == id } ?: return
                val outcome = readSnmpDevice(device, maxAgeMs = interval / 2).outcome
                val snapshot = (outcome as? SnmpDevices.Outcome.Answered)?.snapshot
                val failure = (outcome as? SnmpDevices.Outcome.Failed)?.reason
                evaluateDeviceRules(AlertSubject(subject, device.name, device.host), rules, failure, interval) { rule ->
                    snapshot?.let { DeviceChecks.snmpReading(rule.metricName, rule.target, it) }
                }
            }
            AlertSubjects.Kind.PROXMOX -> {
                val server = repository.getAllProxmoxServers().find { it.id == id } ?: return
                val (overview, failure) = try {
                    proxmoxOverview(server, maxAgeMs = interval / 2) to null
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null to (e.message ?: e.javaClass.simpleName)
                }
                evaluateDeviceRules(AlertSubject(subject, server.name, server.host), rules, failure, interval) { rule ->
                    overview?.let { DeviceChecks.proxmoxReading(rule.metricName, rule.target, it) }
                }
            }
            else -> Unit
        }
    }

    /**
     * Feeds each of [rules] what [read] gives it, or shows why it was not checked ([failure], or the
     * device does not report it), for the rule list.
     */
    private suspend fun evaluateDeviceRules(
        subject: AlertSubject,
        rules: List<AlertRuleEntity>,
        failure: String?,
        interval: Long,
        read: (AlertRuleEntity) -> DeviceChecks.Reading?,
    ) {
        val app = getApplication<Application>()
        alertStateMutex.withLock {
            if (!alertsEnabled) return@withLock
            // A rule may have been edited or deleted while the device was read.
            val current = repository.getAllRules().associateBy { it.id }
            val activeAlerts = repository.getActiveAlerts()
            val now = System.currentTimeMillis()
            for (rule in rules) {
                if (current[rule.id] != rule) continue
                val key = rule.id to subject.id
                val reading = if (failure == null) read(rule) else null
                if (reading == null) {
                    val why = failure?.let { app.getString(R.string.script_check_unknown, it) } ?: app.getString(R.string.device_check_not_reported)
                    withContext(Dispatchers.Main) { hostCheckResults[key] = EndpointChecks.Result(null, why, "") }
                    continue
                }
                withContext(Dispatchers.Main) {
                    hostCheckResults[key] = EndpointChecks.Result(reading.value, DeviceChecks.summary(rule.metricName, reading.value, reading.names), "")
                }
                applyAlertSample(
                    rule, subject, reading.value, DeviceChecks.breached(rule.metricName, reading.value, rule.thresholdValue), activeAlerts, now,
                    staleGapMs = interval * 3,
                    notificationText = DeviceChecks.alertText(rule.metricName, reading.value, rule.thresholdValue, reading.names),
                )
            }
        }
    }

    /** Reads device [subject]'s rules now (the incident popup's Refresh). */
    private fun checkDeviceNow(subject: Int) {
        deviceChecksDueAt.remove(subject)
        startDeviceChecks()
    }

    /** Refresh from an incident: probes its host again, or reads its device again. */
    fun refreshAlertSubject(serverId: Int) {
        when {
            serverId > 0 -> refreshServer(serverId)
            AlertSubjects.isDevice(serverId) -> checkDeviceNow(serverId)
        }
    }

    /**
     * Deletes device [subject] with [delete], and with it its alert rules, incidents (and their
     * notifications) and history.
     */
    private suspend fun forgetAlertSubject(subject: Int, delete: suspend () -> Unit) = alertStateMutex.withLock {
        val rules = repository.getAllRules().filter { it.serverId == subject }
        repository.getActiveAlerts().filter { it.serverId == subject }.forEach { clearAlertNotification(it.ruleId, it.serverId) }
        withContext(Dispatchers.IO) { delete() }
        rules.forEach { alertBreachTracker.forgetRule(it.id); resetEndpointChecks(it.id) }
        deviceChecksDueAt.remove(subject)
    }

    /**
     * The notification manager with [channelId] created, or null when the app may not post
     * notifications (Android 13+ without the permission).
     */
    private fun notificationChannel(channelId: String, name: String, importance: Int): NotificationManager? {
        val app = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return null
        val nm = app.getSystemService(NotificationManager::class.java) ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(channelId, name, importance))
        }
        return nm
    }


    /** Who an alert is about, by name and address: a host, or a device read from this phone ([AlertSubjects]). */
    data class AlertSubject(val id: Int, val name: String, val host: String)

    private fun ServerEntity.alertSubject() = AlertSubject(id, name, host)

    /** Who incident or rule [serverId] is about now, or null when it is gone (or is "All hosts"). */
    private suspend fun alertSubject(serverId: Int): AlertSubject? = when (AlertSubjects.kind(serverId)) {
        AlertSubjects.Kind.HOST -> repository.getServerById(serverId)?.alertSubject()
        AlertSubjects.Kind.SNMP -> repository.getAllSnmpDevices().find { it.id == AlertSubjects.deviceId(serverId) }
            ?.let { AlertSubject(serverId, it.name, it.host) }
        AlertSubjects.Kind.PROXMOX -> repository.getAllProxmoxServers().find { it.id == AlertSubjects.deviceId(serverId) }
            ?.let { AlertSubject(serverId, it.name, it.host) }
        AlertSubjects.Kind.ALL_HOSTS -> null
    }

    private fun alertNotificationTitle(rule: AlertRuleEntity, subject: AlertSubject) = "${rule.severity}: ${subject.name}"

    /** An alert's notification line; forwarded alerts carry the same words. */
    private fun alertNotificationText(
        subject: AlertSubject,
        rule: AlertRuleEntity,
        value: Float,
        target: String = subject.host,
        detail: String? = null,
    ): String {
        val mountSuffix = if (rule.metricName == "Disk Usage" && rule.mountPoint.isNotBlank()) " on ${rule.mountPoint}" else ""
        val unit = when (rule.metricName) {
            "Latency" -> "ms"
            "Temperature" -> temperatureUnit(measurementSystem)
            else -> "%"
        }
        val shownValue =
            if (rule.metricName == "Temperature") celsiusToDisplay(value, measurementSystem) else value
        val shownThreshold =
            if (rule.metricName == "Temperature") {
                celsiusToDisplay(rule.thresholdValue, measurementSystem)
            } else {
                rule.thresholdValue
            }
        return when {
            detail != null -> detail
            EndpointChecks.isEndpointMetric(rule.metricName) -> EndpointChecks.alertText(rule, target, value)
            // Re-posted later (after a mute ends) without the names the probe found.
            HostChecks.isHostCheck(rule.metricName) -> HostChecks.alertText(rule.metricName, value, rule.thresholdValue, emptyList())
            DeviceChecks.isDeviceCheck(rule.metricName) -> DeviceChecks.alertText(rule.metricName, value, rule.thresholdValue, emptyList())
            else -> "${rule.metricName}$mountSuffix at ${"%.0f".format(shownValue)}$unit (threshold ${"%.0f".format(shownThreshold)}$unit)"
        }
    }

    /**
     * Sends [event] to the user's forwarding service, if one is set up, off the main thread. A
     * failure with no answer or a server error is tried twice more; a refusal is not.
     */
    private fun forwardAlert(event: AlertForwarding.Event) {
        val request = AlertForwarding.request(alertForwarding, event) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var outcome = AlertForwarding.send(request)
            for (wait in ALERT_FORWARD_RETRY_DELAYS_MS) {
                if (!AlertForwarding.isRetryable(outcome)) break
                delay(wait)
                outcome = AlertForwarding.send(request)
            }
            withContext(Dispatchers.Main) { alertForwardStatus = System.currentTimeMillis() to outcome }
        }
    }

    fun saveAlertForwarding(config: AlertForwarding.Config) {
        val saved = config.copy(url = config.url.trim(), topic = config.topic.trim(), token = config.token.trim())
        alertForwarding = saved
        alertForwardStatus = null
        viewModelScope.launch {
            repository.insertSetting(AlertForwarding.SETTING_KIND, saved.kind)
            repository.insertSetting(AlertForwarding.SETTING_URL, saved.url)
            repository.insertSetting(AlertForwarding.SETTING_TOPIC, saved.topic)
            if (saved.token.isEmpty()) {
                repository.deleteSetting(AlertForwarding.SETTING_TOKEN)
            } else {
                repository.insertSetting(AlertForwarding.SETTING_TOKEN, saved.token)
            }
            repository.insertSetting(AlertForwarding.SETTING_RESOLVED, saved.includeResolved.toString())
        }
    }

    /** Sends one test alert through [config], which need not be saved yet, and reports how it went. */
    fun testAlertForwarding(config: AlertForwarding.Config, onResult: (AlertForwarding.Outcome) -> Unit) {
        viewModelScope.launch {
            val event = AlertForwarding.Event(
                resolved = false, severity = "WARNING", host = "OmniTerm", rule = "Test",
                title = "OmniTerm test alert", text = "Alert forwarding from OmniTerm works.",
                value = 0f, threshold = 0f, timeMs = System.currentTimeMillis(),
            )
            val request = AlertForwarding.request(config, event)
            val outcome = if (request == null) {
                AlertForwarding.Outcome(false, AlertForwarding.configError(config) ?: "Forwarding is off")
            } else {
                withContext(Dispatchers.IO) { AlertForwarding.send(request) }
            }
            onResult(outcome)
        }
    }

    /** Surfaces a fired alert as a system notification so it's seen without the app open. */
    private suspend fun postAlertNotification(
        subject: AlertSubject,
        rule: AlertRuleEntity,
        value: Float,
        target: String = subject.host,
        detail: String? = null,
    ) {
        val app = getApplication<Application>()
        val runbook = rule.runbookScriptId?.let { id -> repository.getAllScripts().find { it.id == id } }
        val nm = notificationChannel(ALERT_CHANNEL_ID, "Monitoring alerts", NotificationManager.IMPORTANCE_HIGH) ?: return
        val openAppIntent = Intent(app, MainActivity::class.java)
        openAppIntent.setClass(app, MainActivity::class.java)
        openAppIntent.data = Uri.parse("omniterm://notification/alert/${rule.id}/${subject.id}")
        openAppIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        val contentIntent = PendingIntent.getActivity(
            app, alertNotificationId(rule.id, subject.id), openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(app, ALERT_CHANNEL_ID)
            .setContentTitle(alertNotificationTitle(rule, subject))
            .setContentText(alertNotificationText(subject, rule, value, target, detail))
            .setSmallIcon(R.drawable.ic_stat_omniterm)
            .setLargeIcon(launcherNotificationBitmap())
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
        // The runbook opens Fleet with it ready to run on this host; the user still confirms there.
        if (runbook != null) {
            val runIntent = Intent(app, MainActivity::class.java)
                .setData(Uri.parse(NotificationLinks.runbook(rule.id, subject.id)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            builder.addAction(
                0,
                app.getString(R.string.alert_runbook_run, runbook.name),
                // Same request code as the tap: a different URI makes it a different PendingIntent.
                PendingIntent.getActivity(
                    app, alertNotificationId(rule.id, subject.id), runIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
        nm.notify(alertNotificationId(rule.id, subject.id), builder.build())
    }

    /**
     * The full-colour app mark for a notification's large-icon slot.
     *
     * `setSmallIcon` is rendered alpha-only — the system paints every opaque pixel flat white — so on
     * its own an alert shows a white silhouette and none of the brand. The large icon is the only
     * notification slot that keeps colour, so the launcher icon is rasterised here.
     *
     * Returns null (large icon simply omitted) if the drawable can't be loaded, so a branding problem
     * can never take down an alert.
     */
    private fun launcherNotificationBitmap(): android.graphics.Bitmap? = runCatching {
        val app = getApplication<Application>()
        val drawable = ContextCompat.getDrawable(app, R.mipmap.ic_launcher) ?: return null
        // Notification large icons are shown at ~64dp; rasterise at that density, not the
        // drawable's intrinsic size, which for an adaptive icon is a much larger canvas.
        val px = (64 * app.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val bitmap = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, px, px)
        drawable.draw(android.graphics.Canvas(bitmap))
        bitmap
    }.getOrNull()

    private fun clearAlertNotification(ruleId: Int, serverId: Int) {
        val app = getApplication<Application>()
        app.getSystemService(NotificationManager::class.java)?.cancel(alertNotificationId(ruleId, serverId))
    }

    // MULTI-SCREEN NAVIGATION ENGINE (custom, failsafe backstack)
    fun openAlertsPopup() {
        showAlertsPopup = true
    }

    fun closeAlertsPopup() {
        showAlertsPopup = false
    }

    /** Set by the "New host" static launcher shortcut; ServersMainView consumes it to open the add sheet. */
    var addServerSheetRequested by mutableStateOf(false)

    private var widgetRefreshJob: Job? = null

    /**
     * Re-render all home-screen widgets from current DB state. [delayMs] lets the telemetry
     * loop wait for in-flight probes to land before the widget reads their results.
     */
    fun refreshHomeWidgets(delayMs: Long = 0) {
        // A fast telemetry interval must not accumulate overlapping delayed widget updates. Keep
        // the first pending refresh; an explicit immediate refresh supersedes it.
        if (delayMs > 0 && widgetRefreshJob?.isActive == true) return
        widgetRefreshJob?.cancel()
        widgetRefreshJob = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            runCatching { OmniTermWidgetUpdater.updateAll(getApplication()) }
                .onFailure { failure ->
                    if (failure !is CancellationException) {
                        android.util.Log.w("OmniTermWidget", "Widget refresh failed", failure)
                    }
                }
        }
    }

    fun requestAddServerFromShortcut() {
        navigateTo(Screen.Servers)
        addServerSheetRequested = true
    }

    fun navigateTo(screen: Screen) {
        // Unsaved Settings changes must be saved or explicitly discarded before leaving.
        if (currentScreen == Screen.Settings && settingsDirty && screen != Screen.Settings) {
            pendingSettingsNavTarget = screen
            pendingSettingsBack = false
            showSettingsDiscardDialog = true
            return
        }
        // Leaving Shell is a single transaction across every foreground pane. The old dialog
        // handled one pane then called navigateTo() again, recursively reopening itself for stale,
        // reconnecting, persistent, or second-pane state. Capture all relevant ids once instead.
        if (currentScreen == Screen.Shell && screen != Screen.Shell && beginTerminalNavigation(screen)) {
            return
        }

        commitNavigation(screen)
    }

    private fun commitNavigation(screen: Screen) {
        if (screen == Screen.Servers) {
            screenHistory.clear()
            screenHistory.add(Screen.Servers)
        } else {
            if (screenHistory.contains(screen)) {
                val index = screenHistory.indexOf(screen)
                while (screenHistory.size > index + 1) {
                    screenHistory.removeAt(screenHistory.size - 1)
                }
            } else {
                screenHistory.add(screen)
            }
        }
        currentScreen = screen
    }

    /** Returns true when navigation was intercepted for one terminal decision dialog. */
    private fun beginTerminalNavigation(target: Screen): Boolean {
        if (isLeavingTerminalSessions) return true
        val sessionIds = foregroundTerminalIdsNeedingDecision()
        val includesConnectAttempt = isTerminalConnecting
        if (sessionIds.isEmpty() && !includesConnectAttempt) return false

        pendingTerminalNavigationSessionIds = sessionIds
        pendingTerminalNavigationIncludesConnectAttempt = includesConnectAttempt
        pendingNavigationScreen = target
        showDisconnectTerminalDialog = true
        return true
    }

    /** Cancel/dismiss the leave-terminal transaction without mutating any session. */
    fun cancelTerminalNavigation() {
        terminalLeaveGeneration++
        terminalLeaveJob?.cancel()
        terminalLeaveJob = null
        isLeavingTerminalSessions = false
        terminalLeaveError = null
        showDisconnectTerminalDialog = false
        pendingNavigationScreen = null
        pendingTerminalNavigationSessionIds = emptyList()
        pendingTerminalNavigationIncludesConnectAttempt = false
    }

    /**
     * Apply one decision to every pane captured when navigation started, then commit the target
     * directly without re-entering the terminal guard. Sessions that exited while the dialog was
     * visible simply disappear from [activeSessions] and are skipped.
     */
    fun completeTerminalNavigation(disconnect: Boolean) {
        if (isLeavingTerminalSessions) return
        val target = pendingNavigationScreen ?: run {
            cancelTerminalNavigation()
            return
        }
        val sessionIds = pendingTerminalNavigationSessionIds
        if (!disconnect && pendingTerminalNavigationSessions.any { it.persistent }) {
            persistAndLeaveSessions(sessionIds) {
                cancelTerminalNavigation()
                commitNavigation(target)
            }
            return
        }
        val cancelConnectionAttempt = pendingTerminalNavigationIncludesConnectAttempt && disconnect
        cancelTerminalNavigation()

        if (cancelConnectionAttempt) cancelConnect()
        sessionIds.forEach { sessionId ->
            val session = activeSessions.find { it.id == sessionId } ?: return@forEach
            when (terminalLeaveAction(session.persistent, disconnect)) {
                TerminalLeaveAction.DISCONNECT -> disconnectSession(sessionId)
                TerminalLeaveAction.LEAVE_RESUMABLE -> leaveSessionResumable(sessionId)
                TerminalLeaveAction.SEND_TO_BACKGROUND -> sendSessionToBackground(sessionId)
            }
        }
        commitNavigation(target)
    }

    // ── Swipe-to-switch tabs ──────────────────────────────────────────────────────
    // The bottom-nav order; swipe paging walks this list. Kept here so the gesture logic and the
    // bottom bar agree on adjacency (the bar's navItems list mirrors this order).
    val swipeNavOrder = listOf(
        Screen.Servers, Screen.Fleet, Screen.Monitor, Screen.Shell, Screen.SFTP, Screen.Infra, Screen.Tools,
    )

    /** Number of inner subtabs for a screen that supports horizontal subtab paging (0 = none). */
    private fun subtabCount(screen: Screen): Int = when (screen) {
        Screen.Monitor -> if (servers.value.any { it.status == "online" }) MonitorTab.entries.size else 0
        Screen.Infra -> if (servers.value.any { it.id == selectedServerId || it.status == "online" }) INFRA_TAB_COUNT else 0
        Screen.Fleet -> FleetTab.entries.size
        Screen.SFTP -> 4
        Screen.Network -> 9
        Screen.Alerts -> 3
        Screen.QuickScripts -> 2
        else -> 0
    }

    private fun currentSubtab(screen: Screen): Int = when (screen) {
        Screen.Monitor -> activeMonitorTab
        Screen.Infra -> activeInfraTab
        Screen.Fleet -> fleetTabIndex
        Screen.SFTP -> activeSftpTab
        Screen.Network -> activeNetworkTab
        Screen.Alerts -> activeAlertsTab
        Screen.QuickScripts -> activeScriptsTab
        else -> 0
    }

    private fun setSubtab(screen: Screen, index: Int) {
        when (screen) {
            Screen.Monitor -> activeMonitorTab = index
            Screen.Infra -> activeInfraTab = index
            Screen.Fleet -> fleetTabIndex = index
            Screen.SFTP -> activeSftpTab = index
            Screen.Network -> activeNetworkTab = index
            Screen.Alerts -> activeAlertsTab = index
            Screen.QuickScripts -> activeScriptsTab = index
            else -> {}
        }
    }

    /**
     * Handle a horizontal swipe between tabs. A swipe first advances the inner subtab; when already
     * at the edge subtab it carries over to the adjacent top-level tab and lands on that tab's
     * entering-edge subtab (first subtab when swiping forward, last when swiping back). Screens
     * without subtabs just page top-level. [forward] = swipe from right to left (next).
     */
    fun swipeNavigate(forward: Boolean) {
        val screen = currentScreen
        val subCount = subtabCount(screen)
        if (subCount > 1) {
            val sub = currentSubtab(screen)
            val nextSub = if (forward) sub + 1 else sub - 1
            if (nextSub in 0 until subCount) {
                setSubtab(screen, nextSub)
                return
            }
        }
        // At a subtab edge (or no subtabs): move to the adjacent top-level tab.
        swipeToScreen(forward)
    }

    /** The top-level tab a swipe past the current screen's last ([forward]) or first subtab goes to; null at the ends. */
    fun swipeScreenTarget(forward: Boolean): Screen? {
        val idx = swipeNavOrder.indexOf(currentScreen)
        if (idx == -1) return null
        return swipeNavOrder.getOrNull(if (forward) idx + 1 else idx - 1)
    }

    /** Moves to [swipeScreenTarget]. */
    fun swipeToScreen(forward: Boolean) {
        val target = swipeScreenTarget(forward) ?: return
        // Land on the subtab next to where the swipe came from: the first going forward, the last
        // going back, so a swipe back then forward returns to the same place.
        val targetCount = subtabCount(target)
        if (targetCount > 1) setSubtab(target, if (forward) 0 else targetCount - 1)
        navigateTo(target)
    }

    // ── Settings staged-save / unsaved-changes guard ──
    private var pendingSettingsNavTarget: Screen? = null
    private var pendingSettingsBack = false

    /** Discard unsaved Settings changes and continue the navigation that was intercepted. */
    fun discardSettingsAndLeave() {
        settingsDirty = false
        showSettingsDiscardDialog = false
        val target = pendingSettingsNavTarget
        val back = pendingSettingsBack
        pendingSettingsNavTarget = null
        pendingSettingsBack = false
        if (back) navigateBack() else if (target != null) navigateTo(target)
    }

    fun cancelSettingsDiscard() {
        showSettingsDiscardDialog = false
        pendingSettingsNavTarget = null
        pendingSettingsBack = false
    }

    fun navigateBack(): Boolean {
        if (currentScreen == Screen.Settings && settingsDirty) {
            pendingSettingsBack = true
            pendingSettingsNavTarget = null
            showSettingsDiscardDialog = true
            return true
        }
        if (screenHistory.size > 1) {
            // Check terminal safety if on Shell currently
            if (currentScreen == Screen.Shell &&
                beginTerminalNavigation(screenHistory[screenHistory.size - 2])
            ) {
                return true
            }

            screenHistory.removeAt(screenHistory.size - 1)
            currentScreen = screenHistory.last()
            return true
        }
        return false // Exits app or no custom route remaining
    }

    // PULL TO REFRESH INITIATION
    fun refreshAllServers() {
        // An explicit refresh while battery saver has polling paused is the user overriding the
        // saver — resume it fully rather than restarting polling behind the saver's back.
        if (batterySaverActive) resumeFromBatterySaver()
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                isRefreshing = true
                manualRefreshError = null
            }
            try {
                // Hosts with auto refresh off are left as they are: a pull refreshes the others.
                val list = repository.getAllServers().filter { it.autoRefresh }
                markChecking(list)
                startTelemetryPolling() // Restart polling immediately
                // Wait for this pull's probes to actually reach a verdict. The old code span a
                // fixed 1.2s spinner and walked away while the probes were still in flight, so a
                // pull that ended in failure reported nothing at all -- and a host marked
                // "connecting" just above whose probe never completed simply stayed on
                // "Checking host…" forever, with no error and nothing to retry.
                val failure = awaitRefreshOutcome(list)
                withContext(Dispatchers.Main) { manualRefreshError = failure }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    recheckingOnlineIds.clear()
                    isRefreshing = false
                }
            }
        }
    }

    /**
     * Wait for the probes started by a pull-to-refresh to settle, then say what the user should be
     * told. Returns null when every host ended in a good state.
     *
     * This polls the same DB status (and [probedServerIds]) that the row UI reads rather than
     * joining probe jobs, because [startTelemetryPolling] launches those asynchronously and they
     * may not exist yet when this is called. Reporting on exactly what the UI shows is also what
     * makes a stuck host reportable at all: a host still "connecting" at the deadline is precisely
     * the "Checking host…" spinner that used to be silent.
     */
    private suspend fun awaitRefreshOutcome(list: List<ServerEntity>): String? {
        if (list.isEmpty()) return null
        val deadline = System.currentTimeMillis() + REFRESH_REPORT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            // A host that has answered is judged by its answer again, not by its old status.
            doneRechecking(list.filter { repository.getServerById(it.id)?.status != "connecting" }.map { it.id })
            if (currentRefreshStates(list).none { RefreshOutcome.isStillChecking(it) }) break
            delay(REFRESH_POLL_MS)
        }
        return RefreshOutcome.describe(
            currentRefreshStates(list),
            REFRESH_REPORT_TIMEOUT_MS / 1000,
        )
    }

    private suspend fun currentRefreshStates(list: List<ServerEntity>): List<RefreshHostState> =
        list.mapNotNull { s ->
            val row = repository.getServerById(s.id) ?: return@mapNotNull null
            RefreshHostState(
                name = s.name,
                status = row.status,
                probed = probedServerIds.containsKey(s.id),
                authStatus = row.authStatus,
                authError = row.authError,
            )
        }

    fun refreshCurrentScreen() {
        when (currentScreen) {
            Screen.Servers, Screen.Fleet -> refreshAllServers()
            // Monitor refreshes what the active subtab is actually showing, not just host metrics.
            Screen.Monitor -> pullSpin {
                when (MonitorTab.entries.getOrNull(activeMonitorTab)) {
                    MonitorTab.Specs -> selectedServer?.let { loadSystemSpecs(it) }
                    MonitorTab.Processes -> loadProcesses()
                    MonitorTab.Services -> loadServices()
                    MonitorTab.Logs -> loadLogs(logFilterType)
                    MonitorTab.Cron -> loadCron()
                    MonitorTab.Overview, MonitorTab.Scripts, null -> selectedServer?.let { refreshServer(it.id, markChecking = false) }
                }
            }
            Screen.Infra -> pullSpin { loadDocker() }
            Screen.SFTP -> refreshSftpSubtab()
            // Alerts are evaluated on each metrics pass, so refreshing metrics refreshes alerts.
            Screen.Alerts -> refreshAllServers()
            // Pull-to-refresh is specific to the active Network subtab.
            Screen.Network -> refreshNetworkSubtab()
            // Remaining screens (Shell, Tools, Scripts, Keys, Backup, Settings…) show local/reactive
            // data with nothing remote to fetch; a spinner there would be theater.
            else -> {}
        }
    }

    /**
     * Wrap a fire-and-forget loader in the shared pull-to-refresh spinner. The loaders keep their
     * own fine-grained loading flags; this just acknowledges the pull gesture visibly with a fixed
     * lag so every tab responds consistently. `refreshAllServers` deliberately does not use this —
     * it waits for its probes to reach a verdict so it can report one.
     */
    private fun pullSpin(work: () -> Unit) {
        viewModelScope.launch {
            isRefreshing = true
            try {
                work()
                delay(1200)
            } finally {
                isRefreshing = false
            }
        }
    }

    /**
     * Pull-to-refresh inside SFTP is scoped to the active subtab. The Shares tab either reloads the
     * open share folder or refreshes saved-share availability from the shares list.
     */
    private fun refreshSftpSubtab() {
        when (activeSftpTab) {
            1 -> pullSpin { loadSftp(clearError = true) }
            2 -> pullSpin {
                if (browsingShare != null) loadShareDir(sharePath, clearError = true)
                else refreshNetworkSharesAvailability()
            }
            else -> {}
        }
    }

    /**
     * Pull-to-refresh inside Network Tools, scoped to the active subtab:
     *  - Host Scan: re-sweep the LAN.
     *  - Wake-on-LAN: re-ping every target's status dot so the user can see if a woken host is back up.
     *  - Ping / Traceroute / Port Scan: re-run that action against the current target (no-op if it's
     *    blank or already running), so the pull repeats exactly the work that subtab does.
     */
    private fun refreshNetworkSubtab() {
        when (activeNetworkTab) {
            0 -> viewModelScope.launch {
                isRefreshing = true
                try { refreshLanScan(force = true) } finally { isRefreshing = false }
            }
            1 -> {
                // The dots do their own async ping; just nudge them and flash the spinner briefly so
                // the gesture feels acknowledged.
                wolStatusRefreshTick++
                viewModelScope.launch {
                    isRefreshing = true
                    delay(600)
                    isRefreshing = false
                }
            }
            2 -> if (!pingRunning && portScannerTarget.isNotBlank()) toolPingCountOrNull()?.let { startPing(portScannerTarget, it) }
            3 -> if (!tracerouteRunning && portScannerTarget.isNotBlank()) startTraceroute(portScannerTarget)
            4 -> if (!isPortScannerScanning && portScannerTarget.isNotBlank()) runPortScanner()
            5 -> if (!isDnsLookupRunning && dnsLookupTarget.isNotBlank()) runDnsLookup()
            6 -> if (!isWhoisRunning && whoisTarget.isNotBlank()) runWhois()
            7 -> if (!isSpeedTestRunning) runSpeedTest()
        }
    }

    // PIN LOCK & SECURITY LOGIC
    private fun persistPinThrottle() {
        viewModelScope.launch {
            repository.insertSetting("pin_failed_attempts", failedPinAttempts.toString())
            repository.insertSetting("pin_locked_until", pinLockedUntilMs.toString())
        }
    }

    private fun resetPinThrottle() {
        failedPinAttempts = 0
        pinLockedUntilMs = 0L
        persistPinThrottle()
    }

    private fun migratePinHashAfterSuccess(pin: String) {
        if (savedPin?.startsWith(PIN_HASH_V2_PREFIX) == true) return
        val upgraded = hashPinForStorage(pin)
        savedPin = upgraded
        viewModelScope.launch { repository.insertSetting("app_pin", upgraded) }
    }

    fun handlePinTyping(digit: String) {
        if (isPinThrottled(pinLockedUntilMs, System.currentTimeMillis())) {
            lockScreenError = "Too many attempts — wait a moment"
            return
        }
        if (currentPinInput.length < 8) {
            currentPinInput += digit
        }

        // Automatic submission when digits entered match settings limits
        val targetLength = storedPinLength(savedPin) ?: savedPin?.length ?: 4
        if (currentPinInput.length >= targetLength) {
            submitPinCode()
        }
    }

    fun submitPinCode() {
        if (isPinThrottled(pinLockedUntilMs, System.currentTimeMillis())) {
            lockScreenError = "Too many attempts — wait a moment"
            return
        }
        if (verifyStoredPin(savedPin, currentPinInput)) {
            val verifiedPin = currentPinInput
            // Unlock app successfully
            isAppLocked = false
            appLockGrace.close()
            currentPinInput = ""
            lockScreenError = null
            migratePinHashAfterSuccess(verifiedPin)
            resetPinThrottle()
            drainPendingExternalLaunches()
        } else {
            failedPinAttempts += 1
            pinLockoutAfterFailure(failedPinAttempts, System.currentTimeMillis())
                .takeIf { it > 0L }?.let { pinLockedUntilMs = it }
            persistPinThrottle()
            // Trigger 600ms red flashing state
            lockScreenError = if (failedPinAttempts >= PIN_MAX_ATTEMPTS) "Too many attempts — wait 30 seconds" else "Incorrect PIN — try again"
            dotsFlashRed = true
            viewModelScope.launch {
                delay(600)
                dotsFlashRed = false
                currentPinInput = ""
            }
        }
    }

    fun verifyPin(pin: String): Boolean = verifyStoredPin(savedPin, pin)

    /**
     * PIN check for privileged in-app gates outside the lock screen (sudo mode, protected settings).
     * Shares the same throttling counter as app unlock so alternate PIN prompts cannot be brute-forced
     * independently.
     */
    fun verifyPinForSensitiveAction(pin: String): String? {
        val now = System.currentTimeMillis()
        if (isPinThrottled(pinLockedUntilMs, now)) return "Too many attempts — wait a moment"
        return if (verifyStoredPin(savedPin, pin)) {
            migratePinHashAfterSuccess(pin)
            resetPinThrottle()
            null
        } else {
            failedPinAttempts += 1
            pinLockoutAfterFailure(failedPinAttempts, now).takeIf { it > 0L }?.let { pinLockedUntilMs = it }
            persistPinThrottle()
            if (failedPinAttempts >= PIN_MAX_ATTEMPTS) "Too many attempts — wait 30 seconds" else "Incorrect PIN"
        }
    }

    fun removeDigit() {
        if (currentPinInput.isNotEmpty()) {
            currentPinInput = currentPinInput.substring(0, currentPinInput.length - 1)
        }
    }

    fun biometricSuccessUnlock() {
        isAppLocked = false
        appLockGrace.close()
        currentPinInput = ""
        lockScreenError = null
        drainPendingExternalLaunches()
    }

    /**
     * Queue system/launcher entry points until the authoritative cold-start lock state is known.
     * Requests live in the ViewModel, so configuration changes neither replay the consumed Intent
     * nor lose an action that is waiting for PIN/biometric unlock.
     */
    fun handleExternalLaunch(request: ExternalLaunchRequest) {
        if (pendingExternalLaunches.lastOrNull() != request) {
            pendingExternalLaunches.addLast(request)
        }
        drainPendingExternalLaunches()
    }

    private fun drainPendingExternalLaunches() {
        if (!securitySettingsLoaded || (isAppLockEnabled && isAppLocked)) return
        while (pendingExternalLaunches.isNotEmpty()) {
            when (val request = pendingExternalLaunches.removeFirst()) {
                is ExternalLaunchRequest.ResumeSession -> attachSession(request.sessionId)
                is ExternalLaunchRequest.ConnectServer -> connectTerminalByServerId(request.serverId)
                is ExternalLaunchRequest.OpenSplit ->
                    openMultiSshByServerIds(request.firstServerId, request.secondServerId)
                is ExternalLaunchRequest.OpenShare -> openShareBrowserById(request.shareId)
                ExternalLaunchRequest.AddServer -> requestAddServerFromShortcut()
                ExternalLaunchRequest.OpenSftp -> navigateTo(Screen.SFTP)
                ExternalLaunchRequest.OpenTransfers -> {
                    activeSftpTab = 3
                    navigateTo(Screen.SFTP)
                }
                ExternalLaunchRequest.OpenNetworkTools -> navigateTo(Screen.Network)
                ExternalLaunchRequest.OpenFleet -> navigateTo(Screen.Fleet)
                ExternalLaunchRequest.OpenFleetSchedules -> {
                    fleetTabIndex = FleetTab.Schedules.ordinal
                    navigateTo(Screen.Fleet)
                }
                ExternalLaunchRequest.OpenAlerts -> openAlertsPopup()
                is ExternalLaunchRequest.OpenFleetRun -> openFleetRun(request.runKey)
                ExternalLaunchRequest.OpenInfra -> navigateTo(Screen.Infra)
                ExternalLaunchRequest.OpenBackup -> navigateTo(Screen.Backup)
                is ExternalLaunchRequest.OpenRunbook -> openRunbook(request.ruleId, request.serverId)
                is ExternalLaunchRequest.FromApp -> openIncoming(request.incoming)
            }
        }
    }

    // LINKS AND SHARES FROM OTHER APPS (incoming/Incoming.kt). Each opens a screen; nothing
    // connects, saves or uploads until the user taps.

    /** An `ssh://` link another app opened, waiting in [SshLinkDialog] for the user's choice. */
    var pendingSshLink by mutableStateOf<SshLink?>(null)
        private set

    /** The saved hosts [pendingSshLink] names: its address and port, and its user when it has one. */
    var sshLinkMatches by mutableStateOf<List<ServerEntity>>(emptyList())
        private set

    /** Files another app shared, waiting for Upload here in Files → SFTP. */
    var sharedUploads by mutableStateOf<List<android.net.Uri>>(emptyList())
        private set

    /** Text another app shared, for a new script; the Scripts screen takes it when it opens. */
    var pendingScriptText by mutableStateOf<String?>(null)
        private set

    private fun openIncoming(incoming: com.jetsetslow.omniterm.incoming.Incoming) {
        when (incoming) {
            is com.jetsetslow.omniterm.incoming.Incoming.Link -> viewModelScope.launch {
                val profiles = repository.getAllProfiles()
                sshLinkMatches = repository.getAllServers().filter { srv ->
                    incoming.link.matches(srv, HostCredentials.loginName(srv, profiles.find { it.id == srv.authProfileId }))
                }
                pendingSshLink = incoming.link
            }
            is com.jetsetslow.omniterm.incoming.Incoming.Text -> {
                pendingScriptText = incoming.text
                navigateTo(Screen.QuickScripts)
            }
            is com.jetsetslow.omniterm.incoming.Incoming.Files -> {
                sharedUploads = incoming.uris
                activeSftpTab = 1
                navigateTo(Screen.SFTP)
            }
            is com.jetsetslow.omniterm.incoming.Incoming.Unusable -> Unit
        }
    }

    fun connectSshLinkHost(serverId: Int) {
        dismissSshLink()
        connectTerminalByServerId(serverId)
    }

    /** Opens Add host with the link's address, port and user filled in; nothing is saved yet. */
    fun addSshLinkHost() {
        val link = pendingSshLink ?: return
        dismissSshLink()
        pendingNewServerPrefill = NewServerPrefill(host = link.host, suggestedName = link.host, port = link.port, username = link.user)
        requestAddServerFromShortcut()
    }

    fun dismissSshLink() {
        pendingSshLink = null
        sshLinkMatches = emptyList()
    }

    /** The shared files, which stop waiting. */
    fun takeSharedUploads(): List<android.net.Uri> = sharedUploads.also { sharedUploads = emptyList() }

    fun takePendingScriptText(): String? = pendingScriptText.also { pendingScriptText = null }

    // ── Install a key on hosts (ssh-copy-id) ──

    /** The open Install key dialog: the key it starts with and the hosts picked, either may be unset. */
    data class KeyInstallRequest(val keyAlias: String?, val serverIds: Set<Int>)

    /** One host's install: whether it ended well, and what to tell the user. */
    data class KeyInstallResult(val ok: Boolean, val text: String)

    var keyInstallRequest by mutableStateOf<KeyInstallRequest?>(null); private set
    val keyInstallResults = mutableStateMapOf<Int, KeyInstallResult>()
    var keyInstallRunning by mutableStateOf(false); private set

    /** Opens Install key, from a key ([keyAlias]) or a host ([serverId]). */
    fun openKeyInstall(keyAlias: String? = null, serverId: Int? = null) {
        if (keyInstallRunning) return
        keyInstallResults.clear()
        keyInstallRequest = KeyInstallRequest(keyAlias, setOfNotNull(serverId))
    }

    fun closeKeyInstall() {
        if (keyInstallRunning) return
        keyInstallRequest = null
        keyInstallResults.clear()
    }

    /**
     * Adds [keyAlias]'s public key to each of [serverIds] over its usual sign-in, then signs in with
     * only the key to show it works. With [useForSignIn], a host where it works signs in with it from
     * then on; one that uses a credential profile is left as it is.
     */
    fun installKey(keyAlias: String, serverIds: List<Int>, useForSignIn: Boolean) {
        if (keyInstallRunning || serverIds.isEmpty()) return
        keyInstallRunning = true
        keyInstallResults.clear()
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val key = repository.getAllKeys().find { it.alias == keyAlias }
                val line = key?.let(KeyInstall::line)
                if (key == null || line == null) {
                    val refused = KeyInstallResult(false, app.getString(R.string.key_install_no_public_key))
                    serverIds.forEach { keyInstallResults[it] = refused }
                    return@launch
                }
                val gate = Semaphore(KeyInstall.PARALLEL_HOSTS)
                coroutineScope {
                    serverIds.map { id ->
                        async {
                            gate.withPermit {
                                val result = try {
                                    installKeyOn(id, key, line, useForSignIn)
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    KeyInstallResult(false, app.getString(R.string.key_install_not_reached, e.message ?: "unknown error"))
                                }
                                withContext(Dispatchers.Main) { keyInstallResults[id] = result }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                keyInstallRunning = false
            }
        }
    }

    private suspend fun installKeyOn(serverId: Int, key: SshKeyEntity, line: String, useForSignIn: Boolean): KeyInstallResult {
        val app = getApplication<Application>()
        val srv = repository.getServerById(serverId) ?: return KeyInstallResult(false, app.getString(R.string.key_install_host_gone))
        val probe = executeSshCommand(srv, RemoteCommands.OS_PROBE)
        if (!ranOnHost(probe)) return KeyInstallResult(false, app.getString(R.string.key_install_not_reached, probe.removePrefix("SSH Error:").trim()))
        if (!RemoteCommands.hasUnixShell(hostOs(srv, probe))) return KeyInstallResult(false, app.getString(R.string.key_install_windows))
        val installed = when (val outcome = KeyInstall.outcome(executeSshCommand(srv, KeyInstall.COMMAND, stdin = line))) {
            KeyInstall.Outcome.Added -> true
            KeyInstall.Outcome.AlreadyThere -> false
            is KeyInstall.Outcome.Failed -> return KeyInstallResult(false, app.getString(R.string.key_install_failed, outcome.reason))
            is KeyInstall.Outcome.NotReached -> return KeyInstallResult(false, app.getString(R.string.key_install_not_reached, outcome.reason))
        }
        if (KeyInstall.onSecurityKey(key)) {
            return KeyInstallResult(true, app.getString(if (installed) R.string.key_install_added_security_key else R.string.key_install_present_security_key))
        }
        val keyOnly = buildCredentials(srv).copy(password = null, privateKeyPem = key.privateKey, passphrase = null, certificate = null, keyOnly = true)
        sshTransport.testConnection(keyOnly)?.let {
            return KeyInstallResult(false, app.getString(if (installed) R.string.key_install_added_refused else R.string.key_install_present_refused))
        }
        val done = app.getString(if (installed) R.string.key_install_added_works else R.string.key_install_present_works)
        if (!useForSignIn || (srv.authType == "key" && srv.authKeyAlias == key.alias)) return KeyInstallResult(true, done)
        if (srv.authType == "profile") {
            val profile = repository.getAllProfiles().find { it.id == srv.authProfileId }?.profileName.orEmpty()
            return KeyInstallResult(true, done + " " + app.getString(R.string.key_install_profile_kept, profile))
        }
        val saved = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) { updateServer(srv.copy(authType = "key", authKeyAlias = key.alias)) { saved.complete(it) } }
        saved.await()?.let { error -> return KeyInstallResult(false, done + " " + app.getString(R.string.key_install_not_switched, error)) }
        return KeyInstallResult(true, done + " " + app.getString(R.string.key_install_switched, key.alias))
    }

    /**
     * Set when [openRunbook] has filled in Broadcast; Fleet then asks to run it, with the same
     * confirmation as the Run button, and clears it. Nothing runs without that confirmation.
     */
    var pendingRunbookConfirm by mutableStateOf(false)

    /**
     * Opens Fleet → Broadcast with [ruleId]'s runbook as the command and [serverId] as the only
     * target, then asks to run it. While another broadcast runs, it only shows that one, which it
     * leaves alone. Does nothing when the rule has no runbook (any more).
     */
    fun openRunbook(ruleId: Int, serverId: Int) {
        viewModelScope.launch {
            val rule = repository.getAllRules().find { it.id == ruleId } ?: return@launch
            val script = rule.runbookScriptId?.let { id -> repository.getAllScripts().find { it.id == id } } ?: return@launch
            if (repository.getServerById(serverId) == null) return@launch
            fleetTabIndex = FleetTab.Broadcast.ordinal
            if (isBroadcastExecuting) {
                navigateTo(Screen.Fleet)
                return@launch
            }
            broadcastTargetMode = FleetTargetMode.Servers
            broadcastTargetServerIds.clear()
            broadcastTargetServerIds.add(serverId)
            broadcastCommandText = script.command
            broadcastPreset = script
            navigateTo(Screen.Fleet)
            pendingRunbookConfirm = true
        }
    }

    // CRUDS FOR SERVERS
    fun addServer(name: String, host: String, port: Int, username: String, group: String?, authType: String, notes: String, keepAlive: Int, compression: Boolean, proxy: String, password: String? = null, keyAlias: String? = null, profileId: Int? = null, createProfile: Boolean = false, serverColor: String = "Default", sudoPassword: String = "", proxyType: String = "none", proxyHost: String = "", proxyPort: Int = 0, proxyUser: String = "", proxyPassword: String = "", proxyKeyAlias: String? = null, persistentSession: Boolean = false, agentForwarding: Boolean = false, tunnelId: Int? = null, tunnelHost: String = "", tags: String = "", onResult: (String?) -> Unit) {
        viewModelScope.launch {
            // Username/password live on the credential profile when authType == "profile", so the
            // form leaves the username field greyed out and empty; only require it for the other
            // auth types where the user types credentials directly into this server.
            if (name.isBlank() || host.isBlank() || (authType != "profile" && username.isBlank())) {
                onResult("Please fill in all layout fields.")
                return@launch
            }
            if (authType == "profile" && profileId == null) {
                onResult("Select a credential profile.")
                return@launch
            }
            if (repository.getAllServers().size >= hostLimit) {
                onResult(hostLimitMessage())
                return@launch
            }
            val existing = repository.getServerByName(name)
            if (existing != null) {
                onResult("Server name must be unique.")
                return@launch
            }

            val matchingServer = repository.findMatchingServer(ServerEntity(
                name = name, host = host, port = port, username = username,
                authType = authType, authProfileId = profileId,
                tunnelId = tunnelId, tunnelHost = tunnelHost.trim(),
            ))
            if (matchingServer != null) {
                onResult(duplicateServerMessage(matchingServer.name))
                return@launch
            }
            if (createProfile && authType == "password" && password != null && password.isNotBlank()) {
                // Mirror every other credential path: the free-tier limit counts profiles + keys combined.
                if (repository.getAllProfiles().size + repository.getAllKeys().size >= credentialProfileLimit) {
                    onResult(credentialProfileLimitMessage())
                    return@launch
                }
                val profileName = "$name profile"
                repository.insertProfile(CredentialProfileEntity(profileName = profileName, username = username, authType = "password", password = password))
            }

            val server = ServerEntity(
                name = name,
                host = host,
                port = port,
                username = username,
                groupName = group?.takeIf { it.isNotBlank() } ?: "Default",
                serverColor = serverColor,
                authType = authType,
                authPassword = password,
                sudoPassword = sudoPassword,
                authKeyAlias = keyAlias,
                authProfileId = profileId,
                notes = notes,
                keepAlive = keepAlive,
                sshCompression = compression,
                persistentSession = persistentSession,
                agentForwarding = agentForwarding,
                proxyCommand = proxy,
                proxyType = proxyType,
                proxyHost = proxyHost,
                proxyPort = proxyPort,
                proxyUser = proxyUser,
                proxyPassword = proxyPassword,
                proxyKeyAlias = proxyKeyAlias?.takeIf { it.isNotBlank() },
                status = "offline",
                authStatus = "unknown",
                authError = null,
                tunnelId = tunnelId,
                tunnelHost = tunnelHost.trim(),
                tags = HostTags.format(HostTags.parse(tags)),
            )
            val newId = try {
                repository.saveUniqueServer(server)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                onResult(error.message ?: "Could not save server.")
                return@launch
            }
            refreshHomeWidgets()
            onResult(null)
            // Use the same proxy-aware, SSH-fallback probe as periodic telemetry. A direct socket
            // check cannot judge a target that is reachable only through its configured route.
            withContext(Dispatchers.IO) {
                repository.getServerById(newId.toInt())?.let { probeServer(it) }
            }
            refreshHomeWidgets()
        }
    }

    /**
     * Saves the chosen hosts of an ssh_config file. A host signs in with the saved key named like
     * its IdentityFile (`~/.ssh/id_ed25519` → `id_ed25519`) when there is one, and otherwise with a
     * password added by editing it; its notes say which. [defaultUser] stands in where the file
     * sets no User. A host already saved (same address, port and user) is left alone, a name in use
     * gets a number, and the free build stops at its host limit. [onResult] gets a summary.
     */
    fun importSshConfigHosts(hosts: List<SshConfigHost>, defaultUser: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val keyAliases = repository.getAllKeys().map { it.alias }
            fun keyFor(identityFile: String?): String? {
                val file = identityFile?.substringAfterLast('/')?.removeSuffix(".pub") ?: return null
                return keyAliases.firstOrNull { it.equals(file, ignoreCase = true) }
            }
            val added = mutableListOf<Int>()
            val notAdded = mutableListOf<String>()
            for (host in hosts) {
                if (repository.getAllServers().size >= hostLimit) {
                    notAdded += "${host.alias}: ${hostLimitMessage()}"
                    continue
                }
                val user = host.user.ifBlank { defaultUser.trim() }
                if (user.isEmpty()) {
                    notAdded += "${host.alias}: the file sets no user."
                    continue
                }
                val keyAlias = keyFor(host.identityFile)
                val notes = buildList {
                    add("Imported from ssh_config.")
                    addAll(host.notes)
                    when {
                        keyAlias != null -> Unit
                        host.identityFile != null -> add("Its key ${host.identityFile} is not saved in OmniTerm: import it under Tools → Auth & keys, then pick it here.")
                        else -> add("Add its password or pick its key here before connecting.")
                    }
                }.joinToString(" ")
                val jump = host.jump
                val draft = ServerEntity(
                    name = host.alias,
                    host = host.hostName,
                    port = host.port,
                    username = user,
                    authType = if (keyAlias != null) "key" else "password",
                    authKeyAlias = keyAlias,
                    notes = notes,
                    keepAlive = host.keepAliveSeconds ?: 30,
                    sshCompression = host.compression,
                    agentForwarding = host.forwardAgent,
                    proxyType = if (jump != null) "ssh" else "none",
                    proxyHost = jump?.host.orEmpty(),
                    proxyPort = jump?.port ?: 0,
                    proxyUser = jump?.user?.ifBlank { user }.orEmpty(),
                    proxyKeyAlias = jump?.let { keyFor(it.identityFile) ?: keyAlias },
                )
                val existing = repository.findMatchingServer(draft)
                if (existing != null) {
                    notAdded += "${host.alias}: already saved as \"${existing.name}\"."
                    continue
                }
                var name = host.alias
                var n = 2
                while (repository.getServerByName(name) != null) name = "${host.alias} (${n++})"
                try {
                    added += repository.saveUniqueServer(draft.copy(name = name)).toInt()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    notAdded += "${host.alias}: ${error.message ?: "could not be saved."}"
                }
            }
            refreshHomeWidgets()
            onResult(
                buildString {
                    append(if (added.size == 1) "Imported 1 host." else "Imported ${added.size} hosts.")
                    if (notAdded.isNotEmpty()) append(" Not imported: ").append(notAdded.joinToString(" "))
                },
            )
            withContext(Dispatchers.IO) {
                added.forEach { id -> repository.getServerById(id)?.let { probeServer(it) } }
            }
            refreshHomeWidgets()
        }
    }

    /** Shown once after a host edit that running tunnels did not pick up; see [updateServer]. */
    var hostEditNotice by mutableStateOf<String?>(null)
        private set

    fun consumeHostEditNotice(): String? = hostEditNotice.also { hostEditNotice = null }

    fun updateServer(server: ServerEntity, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch {
            val previous = repository.getServerById(server.id)
            val previousCreds = previous?.let { runCatching { buildCredentials(it) }.getOrNull() }
            try {
                repository.saveUniqueServer(server, update = true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                onResult(error.message ?: "Could not save server.")
                return@launch
            }
            // Keep any existing launcher shortcut label in sync with a rename.
            runCatching { ShortcutHelper.refreshServerShortcutIfPresent(getApplication(), server) }
            refreshHomeWidgets()
            previousCreds?.let {
                sshTransport.forgetCredentials(it)
                JschSftp.forgetCredentials(it)
            }
            val creds = runCatching { buildCredentials(server) }.getOrNull()
            val moved = previous != null && (previous.host != server.host || previous.port != server.port)
            renameHostEverywhere(server.id, server.name)
            activeSessions.filter { it.serverId == server.id }.forEach { session ->
                // Side channels (tmux history, copy mode) must reach the machine this shell is on,
                // so they take the new credentials only when the address is unchanged. Reconnects
                // always read the host's current settings; see reconnectCredentials.
                if (!moved && creds != null && session.creds != null) session.creds = creds
            }
            if (moved) {
                // Health, metrics and sparklines describe the old address. Measure the new one.
                forgetTelemetryFor(server.id)
                invalidateCurrentHealth(server.id, "Host address changed. Waiting for current metrics.")
                // With auto refresh off it is not checked: it shows as not checked until the user asks.
                if (server.autoRefresh) {
                    repository.updateReachability(server.id, "connecting", 0)
                    repository.getServerById(server.id)?.let { updated ->
                        activeProbes[server.id] = viewModelScope.launch(Dispatchers.IO) { probeServer(updated) }
                    }
                }
            }
            val rerouted = previous != null && (previous.tunnelId != server.tunnelId || previous.tunnelHost != server.tunnelHost)
            if (rerouted) {
                // Its shared session was dropped above; the next one says which way it went.
                LiveRoutes.drop(LiveRoutes.host(server.id), LiveRoutes.COMMANDS)
                // Nothing may keep using the previous route: a host whose tunnel was just selected
                // must never stay connected directly, and one whose tunnel was taken away must not
                // keep using it. Its forwards stop; its terminals reconnect over the new route.
                val (shells, forwards) = leaveOldRoute(server.id)
                if (forwards > 0 || shells > 0) {
                    hostEditNotice = "The host's VPN tunnel changed: $shells terminal(s) reconnect through the new " +
                        "route, and $forwards SSH tunnel(s) stopped. Start them again to use it."
                }
            } else if (creds != previousCreds) {
                val running = repository.getAllPortForwards().count { it.serverId == server.id && isTunnelActive(it.id) }
                if (running > 0) {
                    hostEditNotice = if (running == 1) {
                        "1 running tunnel still uses the previous connection settings. Restart it to apply the changes."
                    } else {
                        "$running running tunnels still use the previous connection settings. Restart them to apply the changes."
                    }
                }
            }
            onResult(null)
        }
    }

    /**
     * Shows [name] for [serverId] in the session lists: open sessions, their notification, and
     * saved tmux sessions. The tmux sessions on the server keep their names, which never contain
     * the host's name and are what other devices reattach by.
     */
    private suspend fun renameHostEverywhere(serverId: Int, name: String) {
        val renamed = activeSessions.filter { it.serverId == serverId && it.serverName != name }
        renamed.forEach { it.serverName = name }
        if (renamed.isNotEmpty()) TerminalSessionManager.startKeepAliveService()
        repository.renamePersistentSessionsForServer(serverId, name)
        restorablePersistentSessions = restorablePersistentSessions.map {
            if (it.serverId == serverId) it.copy(serverName = name) else it
        }
    }

    /** tmux sessions on [serverIds]' servers: open persistent ones plus saved ones not open here. */
    internal fun tmuxSessionsOnHosts(serverIds: Set<Int>): List<HostTmuxSession> = hostTmuxSessions(
        serverIds,
        activeSessions.filter { it.persistent }.map { HostTmuxSession(it.serverId, it.tmuxName) },
        restorablePersistentSessions,
    )

    /**
     * Ends each of [sessions] on its server, using [creds] for all of them. Returns how many could
     * not be confirmed ended. Missing credentials count every session as unconfirmed.
     */
    private suspend fun endRemoteTmuxSessions(creds: SshCredentials?, sessions: List<HostTmuxSession>): Int {
        if (creds == null) return sessions.size
        return sessions.count { session ->
            withContext(Dispatchers.IO) {
                endRemoteTmux(
                    kill = { sshTransport.exec(creds, RemoteCommands.tmuxKillCommand(session.tmuxName)) },
                    stillExists = { remoteTmuxSessionExists(creds, session.tmuxName) },
                )
            } != TmuxEndResult.Ended
        }
    }

    /**
     * Everything stored for [serverIds] that deleting them takes too, for the delete dialog to
     * list. A trusted key is counted only when no remaining host shares its address.
     */
    suspend fun hostDeletionCounts(serverIds: Set<Int>): HostDependentCounts {
        val all = repository.getAllServers()
        val remaining = all.filter { it.id !in serverIds }
        val keys = all.filter { it.id in serverIds && !keepTrustedHostKeys(it.host, remaining) }
            .filter { SshHostKeyTrust.hasPinnedKey(it.host, it.port) }
            .map { it.host }
            .distinct()
        return repository.dependentCounts(serverIds).copy(trustedHostKeys = keys.size)
    }

    /**
     * Deletes [server] and everything stored for it. Its tmux sessions are left running on the
     * server unless the user ticked [endTmuxSessions] in the delete dialog, which promises the
     * remote machine is otherwise untouched.
     */
    fun deleteServer(server: ServerEntity, endTmuxSessions: Boolean = false) {
        viewModelScope.launch {
            val remaining = repository.getAllServers().filter { it.id != server.id }
            if (removeServer(server, endTmuxSessions, remaining)) {
                setConnectError(null,
                    "Host deleted locally, but at least one remote tmux session could not be confirmed stopped.",
                )
            }
        }
    }

    /** Deletes every bulk-selected host the way [deleteServer] deletes one, and leaves multi-select. */
    fun deleteSelectedServers(endTmuxSessions: Boolean = false) {
        val ids = selectedServerIdsForBulk.toSet()
        clearBulkSelect()
        viewModelScope.launch {
            val all = repository.getAllServers()
            val remaining = all.filter { it.id !in ids }
            var unconfirmed = false
            all.filter { it.id in ids }.forEach { server ->
                if (removeServer(server, endTmuxSessions, remaining)) unconfirmed = true
            }
            if (unconfirmed) {
                setConnectError(null,
                    "Hosts deleted locally, but at least one remote tmux session could not be confirmed stopped.",
                )
            }
        }
    }

    /**
     * The work behind [deleteServer]. [remaining] are the hosts kept afterwards, which decide
     * whether [server]'s trusted keys go. Returns true when a tmux session it was asked to end
     * could not be confirmed stopped.
     */
    private suspend fun removeServer(server: ServerEntity, endTmuxSessions: Boolean, remaining: List<ServerEntity>): Boolean {
        val creds = runCatching { buildCredentials(server) }.getOrNull()
        val sessions = activeSessions.filter { it.serverId == server.id }
        val tmuxToEnd = if (endTmuxSessions) tmuxSessionsOnHosts(setOf(server.id)) else emptyList()
        sessions.forEach {
            it.userClosed = true
            it.reconnectJob?.cancel()
        }
        val remoteTmuxKillFailed = endRemoteTmuxSessions(creds, tmuxToEnd) > 0
        repository.getAllPortForwards().filter { it.serverId == server.id }.forEach { tunnel ->
            stopTunnel(tunnel.id)
        }
        sessions.forEach(::cleanupSession)
        creds?.let {
            sshTransport.forgetCredentials(it)
            JschSftp.forgetCredentials(it)
        }
        repository.deleteServerAndDependents(server.id)
        LiveRoutes.forget(LiveRoutes.host(server.id))
        // Its failed connect goes with it: a host added later may be given the same id.
        withContext(Dispatchers.Main) { setConnectError(server.id, null) }
        // Dead launcher entries must not survive the host they point at.
        runCatching { ShortcutHelper.removeShortcutsForServer(getApplication(), server.id) }
        refreshHomeWidgets()
        restorablePersistentSessions = restorablePersistentSessions.filter { it.serverId != server.id }
        // Everything keyed by this host's row id goes with it. Room reuses a freed rowid, so a
        // host added later can be handed the deleted one's id -- and would then inherit its
        // cumulative counters, measuring its first CPU and network rates against a machine it
        // has never met, and showing a sparkline drawn from someone else's readings.
        forgetTelemetryFor(server.id)
        composeDrafts.remove(server.id)
        forgetFilesStateFor(server.id)
        if (!keepTrustedHostKeys(server.host, remaining)) {
            SshHostKeyTrust.removeHost(server.host, server.port)
        }
        if (selectedServerId == server.id) {
            selectedServerId = null
        }
        return remoteTmuxKillFailed
    }

    /** Drops the Files tab's bookmarks and paths for a deleted host. */
    private fun forgetFilesStateFor(serverId: Int) {
        allBookmarks.removeAll { it.serverId == serverId }
        if (sftpBookmarksServerId == serverId) {
            sftpBookmarksServerId = null
            sftpBookmarks.clear()
        }
        sftpSessionPaths.remove(serverId)
        if (sftpLoadedServerId == serverId) sftpLoadedServerId = null
    }

    /** Drops every per-host cache keyed by [serverId]. See the call in [deleteServer]. */
    private fun forgetTelemetryFor(serverId: Int) {
        hostMetricsById.remove(serverId)
        lastSeenAt.remove(serverId)
        cpuSparklineCache.remove(serverId)
        ramSparklineCache.remove(serverId)
        sparklineTimestampCache.remove(serverId)
        prevStatByServer.remove(serverId)
        prevNetByServer.remove(serverId)
        prevDiskByServer.remove(serverId)
        osByServer.remove(serverId)
        loginShellByServer.remove(serverId)
        systemSpecsJobs.remove(serverId)?.cancel()
        systemSpecs.remove(serverId)
        probedServerIds.remove(serverId)
        telemetryProbeMutexes.remove(serverId)
        activeProbes.remove(serverId)?.cancel()
        // A deleted host, or one now pointing at another machine, keeps nothing picked.
        imageSelection.clear(serverId)
        volumeSelection.clear(serverId)
        expandedStacks.clear(serverId)
    }

    fun dismissHostKeyChangedDialog() { hostKeyChangedServer = null }

    /** A connection the user started asks again about a host key they rejected earlier. */
    private fun allowHostKeyPromptAgain(srv: ServerEntity) {
        SshHostKeyTrust.allowPromptAgain(srv.host, srv.port)
        if (srv.proxyHost.isNotBlank()) SshHostKeyTrust.allowPromptAgain(srv.proxyHost, srv.proxyPort)
    }

    fun approveHostKey(approved: Boolean) {
        val req = pendingHostKeyApproval ?: return
        pendingHostKeyApproval = nextPendingHostKeyApproval()
        req.deferred.complete(approved)
        // A terminal connect waiting on this key reports the rejection through its own failure
        // path; a background check's rejection is no reason to mark the terminal failed.
        if (!approved) SshHostKeyTrust.rememberRejection(req)
    }

    private fun removeCompletedHostKeyApproval(req: com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest) {
        if (pendingHostKeyApproval === req) {
            pendingHostKeyApproval = nextPendingHostKeyApproval()
        } else {
            hostKeyApprovalQueue.remove(req)
        }
    }

    private fun nextPendingHostKeyApproval(): com.jetsetslow.omniterm.data.ssh.HostKeyApprovalRequest? {
        while (true) {
            val next = hostKeyApprovalQueue.removeFirstOrNull() ?: return null
            if (!next.deferred.isCompleted) return next
        }
    }

    /**
     * "Remove & reconnect" on the changed-key warning: forgets [server]'s pinned key and tries again
     * what failed on it, a saved session's resume or a new session, which then asks to trust the
     * new key with its fingerprint. Always [server], not whichever host is selected by then.
     */
    fun removeTrustedKeyAndRetry(server: com.jetsetslow.omniterm.data.ServerEntity) {
        SshHostKeyTrust.removeHost(server.host, server.port)
        hostKeyChangedServer = null
        val resume = terminalTmuxRetry?.takeIf { it.serverId == server.id }
        if (resume != null) {
            resumePersistentSession(resume.serverId, resume.tmuxName)
        } else {
            selectedServerId = server.id
            connectTerminal()
        }
    }

    // CRUDS FOR TOOLS SETUP
    fun generateSshKey(alias: String, type: String, onResult: (Boolean, String, String?, String?) -> Unit = { _, _, _, _ -> }) {
        if (sshKeygenRunning) return
        sshKeygenRunning = true
        viewModelScope.launch {
            try {
                var privKey: String? = null
                var pubKey: String? = null
                val result = withContext(Dispatchers.IO) {
                    try {
                        if (alias.isBlank()) return@withContext Pair(false, "Key alias is required.")
                        if (repository.getAllKeys().any { it.alias == alias }) {
                            return@withContext Pair(false, "Key alias already exists.")
                        }
                        if (repository.getAllProfiles().size + repository.getAllKeys().size >= credentialProfileLimit) {
                            return@withContext Pair(false, credentialProfileLimitMessage())
                        }
                        val keyType = when (type.uppercase(Locale.US)) {
                            "RSA" -> KeyPair.RSA
                            else -> return@withContext Pair(false, "$type key generation is not supported by the bundled SSH library. Import an existing key instead.")
                        }
                        val keyPair = KeyPair.genKeyPair(JSch(), keyType, 4096)
                        val privateOut = ByteArrayOutputStream()
                        val publicOut = ByteArrayOutputStream()
                        try {
                            keyPair.writePrivateKey(privateOut)
                            keyPair.writePublicKey(publicOut, alias)
                        } finally {
                            keyPair.dispose()
                        }
                        val publicKey = publicOut.toString(Charsets.UTF_8.name()).trim()
                        val privateKey = privateOut.toString(Charsets.UTF_8.name())
                        val fingerprint = sshPublicKeyFingerprint(publicKey)
                        repository.insertKey(
                            SshKeyEntity(
                                alias = alias,
                                keyType = type,
                                privateKey = privateKey,
                                publicKey = publicKey,
                                fingerprint = fingerprint,
                            )
                        )
                        privKey = privateKey
                        pubKey = publicKey
                        Pair(true, "Generated $type key '$alias'.")
                    } catch (e: Exception) {
                        Pair(false, "Key generation failed: ${e.message ?: "unknown error"}")
                    }
                }
                onResult(result.first, result.second, privKey, pubKey)
            } finally {
                // Must clear on cancellation too, or the button stays disabled for the session.
                sshKeygenRunning = false
            }
        }
    }

    /**
     * Import a key. Only [privateStr] is required: the public key is derived when [publicStr] is
     * blank, [type] is detected when blank, and a key protected by a passphrase needs [passphrase].
     * [certificate] is its optional OpenSSH certificate. Every key type OpenSSH writes is accepted,
     * keys on security keys included.
     */
    fun addSshKey(
        alias: String,
        type: String,
        privateStr: String,
        publicStr: String,
        passphrase: String = "",
        certificate: String = "",
        onResult: (Boolean, String) -> Unit = { _, _ -> },
    ) {
        viewModelScope.launch {
            if (repository.getAllProfiles().size + repository.getAllKeys().size >= credentialProfileLimit) {
                onResult(false, credentialProfileLimitMessage())
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                try {
                    if (alias.isBlank()) return@withContext Pair(false, "Key alias is required.")
                    if (privateStr.isBlank()) return@withContext Pair(false, "Private key content is required.")
                    if (repository.getAllKeys().any { it.alias == alias }) {
                        return@withContext Pair(false, "Key alias already exists.")
                    }
                    // Reject unusable keys up front with a clear reason (instead of a cryptic
                    // failure later at connect time).
                    val key = SshKeyMaterial.prepare(privateStr, publicStr, passphrase, certificate)
                    val resolvedType = type.ifBlank { key.keyType }
                    repository.insertKey(
                        SshKeyEntity(
                            alias = alias,
                            keyType = resolvedType,
                            privateKey = key.privateKey,
                            publicKey = key.publicKey,
                            fingerprint = key.fingerprint,
                            certificate = key.certificate,
                        )
                    )
                    Pair(true, "Imported $resolvedType key '$alias'.")
                } catch (e: IllegalArgumentException) {
                    Pair(false, e.message ?: "Key import failed.")
                } catch (e: Exception) {
                    val m = e.message?.takeUnless { it.contains("[B@") } ?: "unknown error"
                    Pair(false, "Key import failed: $m")
                }
            }
            onResult(result.first, result.second)
        }
    }

    /**
     * Make an SSH key on the user's security key, as `ssh-keygen -t ed25519-sk` does. Reports the
     * key file (no secret in it, but useless without the security key) and the public key line.
     */
    fun generateSecurityKey(
        alias: String,
        type: SkKeyType,
        requirePin: Boolean,
        onResult: (Boolean, String, String?, String?) -> Unit = { _, _, _, _ -> },
    ) {
        if (sshKeygenRunning) return
        sshKeygenRunning = true
        viewModelScope.launch {
            try {
                val problem = withContext(Dispatchers.IO) {
                    when {
                        alias.isBlank() -> "Key alias is required."
                        repository.getAllKeys().any { it.alias == alias } -> "Key alias already exists."
                        repository.getAllProfiles().size + repository.getAllKeys().size >= credentialProfileLimit ->
                            credentialProfileLimitMessage()
                        else -> null
                    }
                }
                if (problem != null) {
                    onResult(false, problem, null, null)
                    return@launch
                }
                val key = useSecurityKey(SecurityKeyJob.Create(alias, type), pinUpFront = false) { session, pin, state ->
                    SecurityKeyCtap.create(session, type, requirePin, pin, state)
                }
                if (key == null) {
                    onResult(false, "No key was made.", null, null)
                    return@launch
                }
                val keyFile = key.keyFile(alias)
                val publicKey = SshWire.publicLine(key.publicBlob, alias)
                withContext(Dispatchers.IO) {
                    repository.insertKey(
                        SshKeyEntity(
                            alias = alias,
                            keyType = type.label,
                            privateKey = keyFile,
                            publicKey = publicKey,
                            fingerprint = SshWire.fingerprint(key.publicBlob),
                        )
                    )
                }
                onResult(true, "Made ${type.label} key '$alias' on your security key.", keyFile, publicKey)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                onResult(false, "Key generation failed: ${e.message ?: "unknown error"}", null, null)
            } finally {
                sshKeygenRunning = false
            }
        }
    }

    private fun sshPublicKeyFingerprint(publicKey: String): String {
        val blob = publicKey.trim().split(Regex("\\s+")).getOrNull(1)
            ?: return keyMaterialFingerprint(publicKey)
        val digest = MessageDigest.getInstance("SHA-256").digest(android.util.Base64.decode(blob, android.util.Base64.DEFAULT))
        return "SHA256:" + android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP).trimEnd('=')
    }

    private fun keyMaterialFingerprint(keyMaterial: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyMaterial.toByteArray(Charsets.UTF_8))
        return "SHA256:" + android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP).trimEnd('=')
    }

    fun addCredentialProfile(name: String, user: String, type: String, pass: String?, key: String?, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            try {
                if (repository.getAllProfiles().size + repository.getAllKeys().size >= credentialProfileLimit) {
                    onResult(false, credentialProfileLimitMessage())
                    return@launch
                }
                val profile = CredentialProfileEntity(
                    profileName = name,
                    username = user,
                    authType = type,
                    password = pass,
                    keyAlias = key
                )
                repository.insertProfile(profile)
                onResult(true, "Saved profile '$name'.")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onResult(false, "Could not save the credential profile. No changes were saved. Please try again.")
            }
        }
    }

    /**
     * Update an existing SSH key. The alias may be renamed and the key material optionally
     * replaced ([newPrivate] blank = keep current material). Because servers and key-profiles
     * reference a key by its alias *string*, a rename cascades to those rows so existing hosts
     * don't silently lose their key.
     */
    fun updateSshKey(
        original: SshKeyEntity,
        newAlias: String,
        newPrivate: String,
        newPublic: String,
        passphrase: String = "",
        /** The key's certificate as edited; blank removes it, null keeps it. */
        certificate: String? = null,
        onResult: (Boolean, String) -> Unit = { _, _ -> },
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val alias = newAlias.trim()
                    if (alias.isBlank()) return@withContext Pair(false, "Key alias is required.")
                    if (repository.getAllKeys().any { it.alias == alias && it.id != original.id }) {
                        return@withContext Pair(false, "Key alias already exists.")
                    }
                    val priv = newPrivate.trim()
                    val updated = if (priv.isNotBlank()) {
                        // Re-validate and re-derive everything from the new material.
                        val key = SshKeyMaterial.prepare(priv, newPublic, passphrase, certificate ?: "")
                        original.copy(
                            alias = alias,
                            keyType = key.keyType,
                            privateKey = key.privateKey,
                            publicKey = key.publicKey,
                            fingerprint = key.fingerprint,
                            certificate = key.certificate,
                        )
                    } else if (certificate != null) {
                        val keyBlob = SshKeyMaterial.publicBlob(original.privateKey, original.publicKey)
                        original.copy(alias = alias, certificate = SshKeyMaterial.checkedCertificate(certificate, keyBlob))
                    } else {
                        original.copy(alias = alias)
                    }
                    // insertKey uses REPLACE on the (preserved) primary key, so this is an update.
                    repository.insertKey(updated)
                    if (alias != original.alias) cascadeKeyAliasRename(original.alias, alias)
                    Pair(true, "Updated key '$alias'.")
                } catch (e: Exception) {
                    Pair(false, "Update failed: ${e.message?.takeUnless { it.contains("[B@") } ?: "unknown error"}")
                }
            }
            onResult(result.first, result.second)
        }
    }

    /** Repoint every server and key-profile that referenced [oldAlias] at [newAlias]. */
    private suspend fun cascadeKeyAliasRename(oldAlias: String, newAlias: String) {
        repository.getAllServers()
            .filter { it.authKeyAlias == oldAlias }
            .forEach { repository.updateServer(it.copy(authKeyAlias = newAlias)) }
        repository.getAllProfiles()
            .filter { it.keyAlias == oldAlias }
            .forEach { repository.insertProfile(it.copy(keyAlias = newAlias)) }
    }

    /**
     * Update a credential profile's name / username / password. Servers reference a profile by its
     * id (unchanged here), so no cascade is needed. A blank [newPass] keeps the existing password.
     */
    fun updateCredentialProfile(
        original: CredentialProfileEntity,
        newName: String,
        newUser: String,
        newPass: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> },
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val name = newName.trim()
                    val user = newUser.trim()
                    if (name.isBlank()) return@withContext Pair(false, "Profile name is required.")
                    if (user.isBlank()) return@withContext Pair(false, "Username is required.")
                    if (repository.getAllProfiles().any { it.profileName == name && it.id != original.id }) {
                        return@withContext Pair(false, "Profile name already exists.")
                    }
                    val password = if (original.authType == "password") {
                        newPass.ifBlank { original.password }
                    } else original.password
                    repository.insertProfile(
                        original.copy(profileName = name, username = user, password = password)
                    )
                    Pair(true, "Updated profile '$name'.")
                } catch (error: CancellationException) {
                    throw error
                } catch (error: com.jetsetslow.omniterm.data.ProfileServerConflictException) {
                    Pair(false, error.message ?: "Profile conflicts with an existing server login.")
                } catch (_: Exception) {
                    Pair(false, "Could not save the credential profile. No changes were saved. Please try again.")
                }
            }
            onResult(result.first, result.second)
        }
    }

    fun addAlertRule(
        serverId: Int,
        metricName: String,
        mountPoint: String,
        threshold: Float,
        severity: String,
        triggerWindow: String,
        notes: String = "",
        target: String = "",
        runbookScriptId: Int? = null,
        runbookAuto: Boolean = false,
        runbookNotify: String = RunNotify.FAILURES,
        secret: String = "",
        pingCount: Int = 1,
    ) {
        viewModelScope.launch {
            val rule = AlertRuleEntity(
                secret = secret,
                pingCount = pingCount.takeIf { metricName == EndpointChecks.PING && EndpointChecks.pingCountProblem(it) == null } ?: 1,
                serverId = serverId,
                metricName = metricName,
                mountPoint = mountPoint,
                thresholdValue = threshold,
                severity = severity,
                triggerWindow = triggerWindow,
                notes = notes,
                target = target,
                runbookScriptId = runbookScriptId,
                runbookAuto = runbookAuto && runbookScriptId != null,
                runbookNotify = RunNotify.of(runbookNotify),
            )
            repository.insertRule(rule)
            if (EndpointChecks.isEndpointMetric(metricName)) {
                // Check it now rather than at the next poll, so the rule list shows a result.
                startEndpointChecks()
            } else if (DeviceChecks.isDeviceCheck(metricName)) {
                checkDeviceNow(serverId)
            } else if (HostChecks.isHostCheck(metricName)) {
                hostChecksDueAt.clear()
                evaluateCachedAlertTargets(serverId)
            } else {
                // Start the sustained window from the current observed value when available. Without
                // this, a newly created five-minute rule waits for the next poll before its clock starts.
                evaluateCachedAlertTargets(serverId)
            }
        }
    }

    private suspend fun evaluateCachedAlertTargets(serverId: Int) {
        val targets = repository.getAllServers().filter { serverId == 0 || it.id == serverId }
        for (server in targets) {
            // A host with auto refresh off is not judged: its new rules say they were skipped.
            if (!server.autoRefresh) {
                markHostChecksSkipped(server)
                continue
            }
            if (probedServerIds[server.id] == true) evaluateHostOffline(server)
            val metrics = hostMetricsById[server.id] ?: continue
            startHostChecks(server, metrics.disks)
            evaluateAlertRules(
                server,
                metrics.cpuPercent,
                metrics.memPercent,
                metrics.diskPercent,
                server.lastLatency,
                metrics.disks,
                metrics.cpuTempC,
            )
        }
    }

    fun addQuickScript(
        emoji: String,
        name: String,
        command: String,
        color: String,
        longRunning: Boolean,
        category: String = "General",
        sortOrder: Int = 0,
        availableForQuick: Boolean = true,
        availableForFleet: Boolean = false,
        targetOs: String = "Any",
        targetSystem: String = "Any",
        notes: String = "",
    ) {
        viewModelScope.launch {
            val script = QuickScriptEntity(
                emoji = emoji,
                name = name,
                command = command,
                color = color,
                longRunning = longRunning,
                category = category,
                sortOrder = sortOrder,
                availableForQuick = availableForQuick,
                availableForFleet = availableForFleet,
                targetOs = targetOs,
                targetSystem = targetSystem,
                notes = notes,
            )
            repository.insertScript(script)
        }
    }

    // Editing reuses insert: OnConflictStrategy.REPLACE on the primary key updates the row in place.
    fun updateQuickScript(script: QuickScriptEntity) {
        viewModelScope.launch {
            repository.insertScript(script)
        }
    }

    fun deleteQuickScript(script: QuickScriptEntity) {
        viewModelScope.launch {
            repository.deleteScript(script)
        }
    }

    /**
     * Replace the seeded preset scripts for one preset family with a pristine copy of [presets].
     *
     * Identity is the row's [QuickScriptEntity.presetKey], so a preset the user renamed or edited is
     * still recognised as ours: enabling deletes every previously seeded row and re-inserts the
     * defaults (an OFF→ON cycle is the documented "reset to defaults" gesture), while user-created
     * scripts — which carry a null presetKey — are never touched.
     */
    private suspend fun reseedPresetScripts(presets: List<QuickScriptEntity>) {
        val keys = presets.mapNotNull { it.presetKey }.toSet()
        repository.getAllScripts()
            .filter { it.presetKey in keys }
            .forEach { repository.deleteScript(it) }
        for (preset in presets) repository.insertScript(preset)
    }

    /**
     * Moves every stored preset row that still equals a [retiredPresetScripts] entry to the current
     * preset with the same key, keeping its id and place. Edited rows are left alone.
     */
    private suspend fun upgradeRetiredPresetScripts() {
        val current = (builtInFleetPresets + homelabPresetScripts).associateBy { it.presetKey }
        repository.getAllScripts().forEach { stored ->
            val retired = retiredPresetScripts.any { it.presetKey == stored.presetKey && it == stored.copy(id = 0) }
            val replacement = current[stored.presetKey]
            if (retired && replacement != null) repository.insertScript(replacement.copy(id = stored.id))
        }
    }

    /** Remove the seeded rows for one preset family, keeping the user's own scripts. */
    private suspend fun removePresetScripts(presets: List<QuickScriptEntity>) {
        val keys = presets.mapNotNull { it.presetKey }.toSet()
        repository.getAllScripts()
            .filter { it.presetKey in keys }
            .forEach { repository.deleteScript(it) }
    }

    fun toggleFleetPresets(enabled: Boolean) {
        fleetPresetsEnabled = enabled
        viewModelScope.launch {
            repository.inTransaction {
                repository.insertSetting("fleet_presets", enabled.toString())
                if (enabled) reseedPresetScripts(builtInFleetPresets)
                else removePresetScripts(builtInFleetPresets)
            }
        }
    }

    fun addFleetPreset(name: String, command: String) {
        addQuickScript("RUN", name.trim(), command.trim(), "cyan", false, "Fleet", sortOrder = 100, availableForQuick = false, availableForFleet = true)
    }

    fun updateFleetPreset(preset: QuickScriptEntity, name: String, command: String) {
        updateQuickScript(preset.copy(name = name.trim(), command = command.trim(), category = "Fleet", availableForFleet = true))
    }

    fun deleteFleetPreset(preset: QuickScriptEntity) {
        deleteQuickScript(preset)
    }

    /** Enable/disable the homelab preset scripts. Disabling removes the (default) presets. */
    fun toggleHomelabPresets(enabled: Boolean) {
        homelabPresetsEnabled = enabled
        viewModelScope.launch {
            repository.inTransaction {
                repository.insertSetting("homelab_presets", enabled.toString())
                if (enabled) reseedPresetScripts(homelabPresetScripts)
                else removePresetScripts(homelabPresetScripts)
            }
        }
    }

    // ── Backup default-filtering ──────────────────────────────────────────────────────────────────
    // A backup should preserve what the user CREATED or CHANGED — not the app's own seeded presets,
    // which the preset toggles re-seed on demand. A row is ours when its presetKey matches a known
    // preset; if its command/threshold still equals the seeded value it's pristine (skip it). If the
    // user edited it, it's effectively custom and we keep it so the edit survives the backup.

    /** Keep only user-created or user-edited scripts; drop pristine seeded presets. */
    private fun customScriptsOnly(scripts: List<QuickScriptEntity>): List<QuickScriptEntity> =
        scripts.filterNot { isPristinePresetScript(it, builtInFleetPresets + homelabPresetScripts) }

    /** Keep only user-created or user-edited alert rules; drop pristine default presets. */
    private fun customRulesOnly(rules: List<AlertRuleEntity>): List<AlertRuleEntity> =
        rules.filterNot { isPristinePresetRule(it, DEFAULT_ALERT_RULE_PRESETS) }

    /**
     * Insert any default alert-rule preset that isn't already present (fleet-wide, serverId=0).
     * Needed after a backup restore too: backups strip pristine presets, so a restored
     * `alert_presets=true` setting would otherwise show an ON toggle with no rules behind it.
     */
    private suspend fun seedMissingDefaultAlertRules() {
        val existing = repository.getRulesForServer(0)
        for (preset in DEFAULT_ALERT_RULE_PRESETS) {
            if (existing.none { it.presetKey == preset.presetKey }) repository.insertRule(preset)
        }
    }

    /** Enable/disable the default alert rules across all current hosts. */
    fun toggleAlertPresets(enabled: Boolean) {
        alertPresetsEnabled = enabled
        viewModelScope.launch {
            alertStateMutex.withLock {
                repository.insertSetting("alert_presets", enabled.toString())
                // Both branches clear the previously seeded rows by presetKey, so an OFF→ON cycle
                // resets edited thresholds to the defaults instead of leaving a stale rule behind
                // (or adding a duplicate next to it). User-created rules have a null presetKey.
                val presetKeys = DEFAULT_ALERT_RULE_PRESETS.mapNotNull { it.presetKey }.toSet()
                repository.getAllRules()
                    .filter { it.serverId == 0 && it.presetKey in presetKeys }
                    .forEach { rule ->
                        closeAlertsForRule(rule.id)
                        repository.deleteRule(rule)
                    }
                if (enabled) seedMissingDefaultAlertRules()
            }
        }
    }

    fun addWolTarget(name: String, mac: String, broadcast: String, ip: String, port: Int, notes: String) {
        viewModelScope.launch {
            if (name.isBlank() || !isValidMac(mac) || broadcast.isBlank() || port !in 1..65535) return@launch
            val tar = WolTargetEntity(
                name = name.trim(),
                macAddress = mac.trim(),
                broadcastIp = broadcast,
                ipAddress = ip.trim(),
                port = port,
                notes = notes
            )
            repository.insertWolTarget(tar)
        }
    }

    fun updateWolTarget(target: WolTargetEntity, name: String, mac: String, broadcast: String, ip: String, port: Int, notes: String) {
        viewModelScope.launch {
            if (name.isBlank() || !isValidMac(mac) || broadcast.isBlank() || port !in 1..65535) return@launch
            repository.insertWolTarget(
                target.copy(
                    name = name.trim(),
                    macAddress = mac.trim(),
                    broadcastIp = broadcast.trim(),
                    ipAddress = ip.trim(),
                    port = port,
                    notes = notes,
                )
            )
        }
    }

    /**
     * Best-effort liveness probe for a WoL target's host IP, mirroring the LAN scanner: try ICMP
     * reachability first, and if that's filtered (common on Android/Wi-Fi), fall back to the kernel
     * ARP cache (an entry there means the host answered an ARP and is up). Returns false for a blank
     * IP or any error. Runs on IO; safe to call from a polling loop.
     */
    suspend fun pingWolHost(ip: String): Boolean = withContext(Dispatchers.IO) {
        val target = ip.trim()
        if (target.isBlank()) return@withContext false
        if (pingEngine.reachable(target, 800)) return@withContext true
        // Not answering: fall through to the ARP-cache check.
        try {
            java.io.File("/proc/net/arp").useLines { lines ->
                lines.drop(1).any { line ->
                    val cols = line.trim().split(Regex("\\s+"))
                    cols.isNotEmpty() && cols[0] == target &&
                        cols.size >= 4 && cols[3] != "00:00:00:00:00:00"
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteWolTarget(target: WolTargetEntity) {
        viewModelScope.launch {
            repository.deleteWolTarget(target)
        }
    }

    // ── SNMP devices (Tools → SNMP devices) ──

    val snmpDevices = repository.snmpDevicesFlow.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * What a device last answered, with each interface's bytes per second, and its new errors and
     * discards, since the poll before.
     */
    data class SnmpReading(
        val outcome: SnmpDevices.Outcome,
        val rates: Map<Int, Pair<Long, Long>> = emptyMap(),
        val problems: Map<Int, SnmpDevices.NewProblems> = emptyMap(),
        val at: Long = System.currentTimeMillis(),
    )

    /** Each device's last poll, by id, kept in memory only. */
    val snmpReadings = mutableStateMapOf<Int, SnmpReading>()
    /** Devices being polled now. */
    val snmpPolling = mutableStateListOf<Int>()

    /** Saves [device] (new when its id is 0); [onResult] gets null, or why it was not saved. */
    fun saveSnmpDevice(device: SnmpDeviceEntity, onResult: (String?) -> Unit) {
        val problem = if (device.name.isBlank()) "Enter a name" else SnmpDevices.problem(device.access())
        if (problem != null) { onResult(problem); return }
        viewModelScope.launch {
            val failed = runCatching {
                withContext(Dispatchers.IO) { repository.insertSnmpDevice(device.copy(name = device.name.trim(), host = device.host.trim())) }
            }.exceptionOrNull()
            if (failed == null) snmpReadings.remove(device.id)
            onResult(failed?.let { it.message ?: "The device could not be saved." })
        }
    }

    /** Deletes [device], with its alert rules, incidents and their history. */
    fun deleteSnmpDevice(device: SnmpDeviceEntity) {
        viewModelScope.launch {
            forgetAlertSubject(AlertSubjects.snmp(device.id)) { repository.deleteSnmpDevice(device.id) }
            snmpReadings.remove(device.id)
        }
    }

    /** Polls [device] now, unless it is being polled already. */
    fun pollSnmpDevice(device: SnmpDeviceEntity) {
        if (device.id in snmpPolling) return
        snmpPolling.add(device.id)
        viewModelScope.launch {
            try {
                readSnmpDevice(device)
            } finally {
                snmpPolling.remove(device.id)
            }
        }
    }

    private val snmpPollLocks = java.util.concurrent.ConcurrentHashMap<Int, Mutex>()

    /**
     * Polls [device], or gives its kept reading when that is younger than [maxAgeMs]; one poll of a
     * device at a time, so the screen and the alert checks share it. The reading is kept for the
     * screen, with rates and new errors against the one before.
     */
    internal suspend fun readSnmpDevice(device: SnmpDeviceEntity, maxAgeMs: Long = 0L): SnmpReading =
        snmpPollLocks.computeIfAbsent(device.id) { Mutex() }.withLock {
            val kept = withContext(Dispatchers.Main) { snmpReadings[device.id] }
            if (kept != null && System.currentTimeMillis() - kept.at < maxAgeMs) return@withLock kept
            val outcome = snmpOutcome(device)
            val previous = (kept?.outcome as? SnmpDevices.Outcome.Answered)?.snapshot
            val answered = outcome as? SnmpDevices.Outcome.Answered
            val rates = answered?.let { SnmpDevices.rates(previous, it.snapshot) }.orEmpty()
            val problems = answered?.let { SnmpDevices.newProblems(previous, it.snapshot) }.orEmpty()
            SnmpReading(outcome, rates, problems).also { withContext(Dispatchers.Main) { snmpReadings[device.id] = it } }
        }

    /**
     * One poll of [device] from this phone. A device with a tunnel in use is not polled at all:
     * SNMP is UDP, tunnels carry only TCP, and it is never polled directly instead.
     */
    internal suspend fun snmpOutcome(device: SnmpDeviceEntity): SnmpDevices.Outcome = withContext(Dispatchers.IO) {
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O -> SnmpDevices.Outcome.Failed(SnmpDevices.NEEDS_ANDROID_8)
            HostRoute.tunnelNow(repository, device.tunnelId) != null -> SnmpDevices.Outcome.Failed(SnmpDevices.NOT_THROUGH_TUNNEL)
            // A poll still running after the limit (a device that stops answering partway) is
            // interrupted, and its socket closed.
            else -> withTimeoutOrNull(SnmpDevices.POLL_LIMIT_MS) { runInterruptible { SnmpDevices.poll(device.access(), Snmp4jEngine) } }
                ?: SnmpDevices.Outcome.Failed(SnmpDevices.TOO_SLOW)
        }
    }

    // ── Proxmox VE (Tools → Proxmox VE) ──

    val proxmoxServers = repository.proxmoxServersFlow.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * A server's last read: its overview, or why it failed, or the certificate that needs the user's
     * trust first. Kept in memory only.
     */
    data class ProxmoxView(
        val overview: Proxmox.Overview? = null,
        val error: String? = null,
        val untrusted: ProxmoxUntrusted? = null,
        val loading: Boolean = false,
    )

    val proxmoxViews = mutableStateMapOf<Int, ProxmoxView>()

    /** The action running now on a guest ("Stopping VM 100 (web)…"), one at a time; null when none. */
    var proxmoxBusy by mutableStateOf<String?>(null)
        private set

    /** Saves [server] (new when its id is 0); [onResult] gets its id, or why it was not saved. */
    fun saveProxmoxServer(server: ProxmoxServerEntity, onResult: (Result<Int>) -> Unit) {
        val clean = server.copy(name = server.name.trim(), host = server.host.trim(), tokenId = server.tokenId.trim(), tokenSecret = server.tokenSecret.trim(), tunnelHost = server.tunnelHost.trim())
        Proxmox.problem(clean)?.let { onResult(Result.failure(IllegalArgumentException(it))); return }
        viewModelScope.launch {
            val saved = runCatching { withContext(Dispatchers.IO) { repository.insertProxmoxServer(clean).toInt() } }
            saved.onSuccess { proxmoxViews.remove(it) }
            onResult(saved)
        }
    }

    /** Deletes [server], with its alert rules, incidents and their history. */
    fun deleteProxmoxServer(server: ProxmoxServerEntity) {
        viewModelScope.launch {
            forgetAlertSubject(AlertSubjects.proxmox(server.id)) { repository.deleteProxmoxServer(server.id) }
            proxmoxViews.remove(server.id)
        }
    }

    /** When each Proxmox server's overview was last read, by id. */
    private val proxmoxReadAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /**
     * [server]'s overview for the checks: the one read for the screen when it is younger than
     * [maxAgeMs], else read again (and shown). Throws why it could not be read.
     */
    private suspend fun proxmoxOverview(server: ProxmoxServerEntity, maxAgeMs: Long): Proxmox.Overview {
        val kept = withContext(Dispatchers.Main) { proxmoxViews[server.id]?.takeIf { it.error == null && it.untrusted == null }?.overview }
        if (kept != null && System.currentTimeMillis() - (proxmoxReadAt[server.id] ?: 0L) < maxAgeMs) return kept
        val overview = readProxmoxOverview(server)
        proxmoxReadAt[server.id] = System.currentTimeMillis()
        withContext(Dispatchers.Main) {
            if (proxmoxViews[server.id]?.loading != true) proxmoxViews[server.id] = ProxmoxView(overview = overview)
        }
        return overview
    }

    /** The user compared and trusted [fingerprint] for [server]: kept with it, then read again. */
    fun trustProxmoxCertificate(server: ProxmoxServerEntity, fingerprint: String) {
        viewModelScope.launch {
            val trusted = server.copy(fingerprint = fingerprint)
            withContext(Dispatchers.IO) { repository.insertProxmoxServer(trusted) }
            refreshProxmox(trusted)
        }
    }

    /** The client for [server] now: through its tunnel when one applies, never directly instead. */
    internal suspend fun proxmoxApi(server: ProxmoxServerEntity): ProxmoxApi =
        proxmoxApi(server, HostRoute.tunnelNow(repository, server.tunnelId))

    /**
     * The client for [server] along [tunnelNow], the route already decided for it (null: direct).
     * Each one is used where it is made, so `ProxmoxActionsStayOnScreenTest` sees what it does.
     */
    private suspend fun proxmoxApi(server: ProxmoxServerEntity, tunnelNow: Int?): ProxmoxApi {
        if (tunnelNow != null) TunnelManager.attach(repository)
        return ProxmoxApi(OkHttpProxmoxTransport(server, tunnelNow))
    }

    /**
     * [server]'s overview, read now. Its answer proves the way the client went (through its tunnel,
     * or direct on a home Wi-Fi), and a failure that nothing answered drops it, for the tunnel badge.
     */
    private suspend fun readProxmoxOverview(server: ProxmoxServerEntity): Proxmox.Overview {
        val tunnelNow = HostRoute.tunnelNow(repository, server.tunnelId)
        val subject = LiveRoutes.proxmox(server.id)
        return try {
            proxmoxApi(server, tunnelNow).overview().also { LiveRoutes.record(subject, LiveRoutes.COMMANDS, tunnelNow) }
        } catch (e: Exception) {
            if (e !is kotlinx.coroutines.CancellationException) LiveRoutes.drop(subject, LiveRoutes.COMMANDS)
            throw e
        }
    }

    /** Reads [server]'s nodes, guests and backup tasks again. */
    fun refreshProxmox(server: ProxmoxServerEntity) {
        if (proxmoxViews[server.id]?.loading == true) return
        proxmoxViews[server.id] = (proxmoxViews[server.id] ?: ProxmoxView()).copy(loading = true)
        viewModelScope.launch {
            proxmoxViews[server.id] = try {
                ProxmoxView(overview = readProxmoxOverview(server)).also { proxmoxReadAt[server.id] = System.currentTimeMillis() }
            } catch (e: ProxmoxUntrusted) {
                ProxmoxView(untrusted = e)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ProxmoxView(overview = proxmoxViews[server.id]?.overview, error = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** [guest]'s snapshots, or why they could not be read. */
    fun proxmoxSnapshots(server: ProxmoxServerEntity, guest: Proxmox.Guest, onResult: (Result<List<Proxmox.Snapshot>>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { proxmoxApi(server).snapshots(guest) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it })
        }
    }

    /**
     * Runs one action on a guest that the user started and, for the destructive ones, confirmed on
     * the screen naming it: a power action or a snapshot change. Nothing else in the app calls this:
     * not schedules, alert runbooks, automation or the AI assistants. [onDone] gets null, or why it
     * failed; the server is read again after.
     */
    fun proxmoxAction(server: ProxmoxServerEntity, busy: String, action: suspend ProxmoxApi.() -> String, onDone: (String?) -> Unit) {
        if (proxmoxBusy != null) { onDone("Another action is still running"); return }
        proxmoxBusy = busy
        viewModelScope.launch {
            val failed = try {
                proxmoxApi(server).action()
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            } finally {
                proxmoxBusy = null
            }
            onDone(failed)
            refreshProxmox(server)
        }
    }

    data class ScannedWolDevice(val name: String, val mac: String, val ip: String, val isOnline: Boolean)

    /**
     * A discovered host with as much best-effort detail as the OS exposes: reverse-DNS hostname,
     * MAC (from the kernel ARP cache) + a guessed vendor from the OUI prefix, and which of a short
     * list of common TCP ports answered. Everything beyond [ip]/[isOnline] may be blank/empty.
     */
    data class ScannedHost(
        val ip: String,
        val isOnline: Boolean,
        val hostname: String = "",
        val mac: String = "",
        val vendor: String = "",
        val openPorts: List<Int> = emptyList(),
        /** What its SNMP agent answered to the scan's discovery, or null. */
        val snmp: SnmpFinding? = null,
        /** The SSH and Proxmox VE ports the scan found open, or null. */
        val sshPort: Int? = null,
        val proxmoxPort: Int? = null,
    ) {
        /** Prefers the reverse-DNS name for anything that resolves names; falls back to the IP. */
        val displayName: String get() = hostname.ifBlank { ip }
    }

    // ── Acting on a discovered host ──
    //
    // The LAN sweep is where a user first meets an address, so every device-side tool and the
    // "save this as a host" flow are reachable from a scan result rather than requiring the address
    // to be re-typed into each tab. These all switch to the owning tab and START the action, because
    // the user already expressed intent by choosing it from the host's action sheet.
    //
    // Each one stops an in-flight run of the same tool first: startPing/startTraceroute are no-ops
    // while running, so without this the second host a user picked would silently show the first
    // host's output.

    private fun openNetworkTab(tab: Int) {
        activeNetworkTab = tab
        if (currentScreen != Screen.Network) navigateTo(Screen.Network)
    }

    /** Ping [ip] from the phone on the Ping tab, with its count. */
    fun pingTargetFromScan(ip: String) {
        portScannerTarget = ip
        openNetworkTab(NetworkTab.PING)
        viewModelScope.launch {
            toolPing.stop()
            toolPing.join()
            toolPingCountOrNull()?.let { startPing(ip, it) }
        }
    }

    /** The Ping tab's count, or null while what is typed is not one. */
    fun toolPingCountOrNull(): Int? = toolPingCount.trim().toIntOrNull()?.takeIf { it in 0..MAX_INTERACTIVE_PING_COUNT }

    /** Traceroute to [ip] from the phone, on the Traceroute tab. */
    fun tracerouteTargetFromScan(ip: String) {
        portScannerTarget = ip
        openNetworkTab(NetworkTab.TRACEROUTE)
        stopTraceroute()
        startTraceroute(ip)
    }

    /**
     * Scan [ip] on the Port Scan tab. When the sweep already found open ports they are merged into
     * the port list so the deep scan confirms what the sweep saw instead of missing it — the sweep
     * probes only [hostScanPorts], and the default range does not contain all of them (445, 3389,
     * 5900) nor whatever non-default port this particular host answered on.
     */
    fun portScanTargetFromScan(ip: String, knownOpenPorts: List<Int> = emptyList()) {
        portScannerTarget = ip
        if (knownOpenPorts.isNotEmpty()) {
            val existing = portScannerRange.split(",").mapNotNull { it.trim().toIntOrNull() }
            portScannerRange = (existing + knownOpenPorts).distinct().sorted().joinToString(",")
        }
        openNetworkTab(NetworkTab.PORT_SCAN)
        runPortScanner()
    }

    /** Resolve [target] on the DNS Lookup tab. */
    fun dnsLookupTargetFromScan(target: String) {
        dnsLookupTarget = target
        openNetworkTab(NetworkTab.DNS_LOOKUP)
        runDnsLookup()
    }

    /** Look [target] up on the WHOIS tab. */
    fun whoisTargetFromScan(target: String) {
        whoisTarget = target
        openNetworkTab(NetworkTab.WHOIS)
        runWhois()
    }

    /**
     * One-shot request for the Wake-on-LAN tab to open its Add dialog pre-filled from a scan result.
     * Consumed by WolTab; held here (not passed as a nav argument) so it survives the tab switch and
     * any recomposition in between.
     */
    var pendingWolPrefill by mutableStateOf<ScannedWolDevice?>(null)

    /** Send a scanned host to the WoL tab's Add dialog. Only meaningful when its MAC is known. */
    fun addWolTargetFromScan(host: ScannedHost) {
        pendingWolPrefill = ScannedWolDevice(
            name = host.displayName,
            mac = host.mac,
            ip = host.ip,
            isOnline = host.isOnline,
        )
        openNetworkTab(NetworkTab.WAKE_ON_LAN)
    }

    /**
     * One-shot prefill for the Add-server sheet, set when saving a discovered host as a real
     * OmniTerm host, or adding an `ssh://` link's host. Only the address, a suggested name and, from
     * a link, its port and user — the sheet stays a normal empty add form for everything else
     * (credentials, group), so nothing is written until the user saves and the first-connect
     * host-key trust gate applies exactly as for any new host.
     */
    data class NewServerPrefill(val host: String, val suggestedName: String, val port: Int = 22, val username: String? = null)

    var pendingNewServerPrefill by mutableStateOf<NewServerPrefill?>(null)
        private set

    /** Open the Add-server sheet for a discovered host, addressed by IP on the SSH port the scan found open (22 otherwise). */
    fun addServerFromScan(host: ScannedHost) {
        pendingNewServerPrefill = NewServerPrefill(
            host = host.ip,
            suggestedName = host.displayName,
            port = host.sshPort ?: LanScan.SSH_PORT,
        )
        requestAddServerFromShortcut()
    }

    /**
     * One-shot prefills for the SNMP and Proxmox VE screens' Add dialogs, from a scan result: the
     * dialog opens filled in, and nothing is saved until the user saves it there.
     */
    var pendingSnmpPrefill by mutableStateOf<SnmpDeviceEntity?>(null)
    var pendingProxmoxPrefill by mutableStateOf<ProxmoxServerEntity?>(null)

    /** Opens Tools › SNMP devices with a device found by the scan in its Add dialog: "public" over v2c when that answered, else v3 for its user. */
    fun addSnmpDeviceFromScan(host: ScannedHost) {
        val snmp = host.snmp ?: return
        val port = hostScanSnmpPort.trim().toIntOrNull() ?: SnmpDevices.DEFAULT_PORT
        pendingSnmpPrefill = SnmpDeviceEntity(
            name = snmp.system?.name?.takeIf { it.isNotBlank() } ?: host.displayName,
            host = host.ip,
            port = port,
            version = if (snmp.v2c) 2 else 3,
            community = if (snmp.v2c) SnmpDiscovery.COMMUNITY else "",
        )
        navigateTo(Screen.Snmp)
    }

    /** Opens Tools › Proxmox VE with a server found by the scan in its Add dialog, for its API token. */
    fun addProxmoxFromScan(host: ScannedHost) {
        val port = host.proxmoxPort ?: return
        pendingProxmoxPrefill = ProxmoxServerEntity(name = host.displayName, host = host.ip, port = port)
        navigateTo(Screen.Proxmox)
    }

    /** Tools › SNMP devices' "Find devices": Host Scan, where a scan the user starts looks for them. */
    fun openHostScan() {
        hostScanSnmp = true
        openNetworkTab(NetworkTab.HOST_SCAN)
    }

    fun consumeNewServerPrefill() {
        pendingNewServerPrefill = null
    }

    /** Common ports probed during a host scan (kept short so a full /24 sweep stays fast). */
    private val hostScanPorts = listOf(22, 80, 443, 445, 3389, 5900, 8080)

    // Name-resolution budgets per host. Every live host pays the reverse-DNS bound, and unnamed ones
    // additionally pay the mDNS/NetBIOS bound once (both run in parallel), so a /24 of silent devices
    // costs about one of each rather than the unbounded stall the old code could hit.
    private val REVERSE_DNS_TIMEOUT_MS = 1_200L
    private val LAN_NAME_PROBE_TIMEOUT_MS = 900

    /**
     * Best-effort OUI (MAC prefix) → vendor map for the most common devices on a home/office LAN.
     * Not exhaustive — this is a hint, not authoritative. Keys are the first 3 MAC octets, uppercase.
     */
    private val ouiVendors: Map<String, String> = mapOf(
        "B8:27:EB" to "Raspberry Pi", "DC:A6:32" to "Raspberry Pi", "E4:5F:01" to "Raspberry Pi",
        "28:CD:C1" to "Raspberry Pi",
        "00:1A:11" to "Google", "F4:F5:E8" to "Google", "DA:A1:19" to "Google",
        "EC:FA:BC" to "Espressif", "24:0A:C4" to "Espressif", "A0:20:A6" to "Espressif",
        "FC:FB:FB" to "Apple", "AC:DE:48" to "Apple", "F0:18:98" to "Apple", "A4:83:E7" to "Apple",
        "00:1B:63" to "Apple", "3C:15:C2" to "Apple",
        "44:D9:E7" to "Ubiquiti", "FC:EC:DA" to "Ubiquiti", "78:8A:20" to "Ubiquiti",
        "00:50:56" to "VMware", "08:00:27" to "VirtualBox", "52:54:00" to "QEMU/KVM",
        "00:15:5D" to "Microsoft Hyper-V",
    )

    private fun vendorForMac(mac: String): String {
        if (mac.length < 8) return ""
        return ouiVendors[mac.substring(0, 8).uppercase(Locale.ROOT)] ?: ""
    }

    /**
     * Reverse-resolve one scanned IP, trying every naming scheme a LAN actually uses instead of
     * reverse DNS alone: PTR, then mDNS, then NetBIOS. mDNS and NetBIOS run concurrently because
     * they are pure timeouts for devices that do not speak them — serialising them would add their
     * timeouts together on every unnamed host.
     *
     * Reverse DNS is the reason names were unreliable before. It is the only scheme the old code
     * used, yet most consumer routers publish no PTR records for DHCP clients, so it returned the IP
     * literal for nearly everything. It is also unbounded — the JDK resolver exposes no per-call
     * timeout — so against a slow or blackholing resolver each lookup blocked for seconds, and since
     * the sweep awaits all of them the whole scan looked hung. [LanHostnameResolver.boundedReverseDns]
     * bounds it.
     */
    private suspend fun resolveLanHostname(ip: String): String = coroutineScope {
        val reverseDns = LanHostnameResolver.boundedReverseDns(ip, REVERSE_DNS_TIMEOUT_MS)
        LanHostnameWire.normalizeHostname(reverseDns, ip).takeIf { it.isNotBlank() }?.let {
            return@coroutineScope it
        }

        val mdns = async(Dispatchers.IO) {
            LanHostnameWire.normalizeHostname(
                LanHostnameResolver.queryMdns(ip, LAN_NAME_PROBE_TIMEOUT_MS),
                ip,
            )
        }
        val netbios = async(Dispatchers.IO) {
            LanHostnameResolver.queryNetbios(ip, LAN_NAME_PROBE_TIMEOUT_MS)
                ?.let { LanHostnameResolver.prettifyNetbios(it) }
                .let { LanHostnameWire.normalizeHostname(it, ip) }
        }
        // mDNS wins ties: a `.local` name is the device's own published identity, whereas a NetBIOS
        // name is capped at 15 shouted characters.
        mdns.await().ifBlank { netbios.await() }
    }

    /**
     * Active subnet sweep returning richly-detailed [ScannedHost]s: ping every address of [scope]
     * ([pings] tries each, [LanScan.CONCURRENCY] at a time), then best-effort enrich each reachable
     * IP with a reverse-DNS hostname, a MAC from the kernel ARP table (+ guessed vendor), and a quick
     * probe of [hostScanPorts]. Modern Android blocks `ip neigh` / `/proc/net/arp` reads in many
     * cases, so MAC may be blank; the active probe still surfaces live hosts regardless.
     */
    // Private so all callers go through refreshLanScan()'s shared cache — there's no second path that
    // could kick off a duplicate sweep.
    private suspend fun scanHosts(
        scope: LanNetwork.Scope.Subnet,
        options: LanScan.Options,
        onProgress: (Int, Int) -> Unit,
    ): List<ScannedHost> = withContext(lanScanDispatcher) {
        val snmp = if (options.snmp) runCatching { snmpDiscovery.openDiscovery(SnmpDiscovery.TIMEOUT_MS) }.getOrNull() else null
        try {
            LanScan.sweep(scope.hosts, onProgress = onProgress) { ip ->
                val answer = LanScan.probe(ip, options, pingEngine, portProbe, snmp)
                if (!answer.answered) return@sweep null
                val host = enrichScanned(ip).copy(snmp = answer.snmp, sshPort = answer.sshPort, proxmoxPort = answer.proxmoxPort)
                // Cancelled while its blocking port checks ran: a scan started since must not see it.
                currentCoroutineContext().ensureActive()
                host.also { lanScanFound[ip] = it }
            }
        } finally {
            snmp?.close()
        }
        // Best-effort MAC enrichment from the ARP table (silently empty if unreadable). A host in the
        // ARP cache answered something even when it filtered the ping.
        val inScope = scope.hosts.toHashSet()
        readArpTable().filterKeys { it in inScope }.forEach { (ip, mac) ->
            val known = lanScanFound[ip]
            lanScanFound[ip] = known?.copy(mac = mac, vendor = vendorForMac(mac)) ?: enrichScanned(ip, mac)
        }
        lanScanFound.values.sortedWith(scannedOrder)
    }

    /** A host that answered: its name, MAC and vendor when known, and which common ports are open. */
    private suspend fun enrichScanned(ip: String, mac: String = ""): ScannedHost {
        val hostname = resolveLanHostname(ip)
        val open = hostScanPorts.filter { port -> canConnect(ip, port, 250) }
        return ScannedHost(ip = ip, isOnline = true, hostname = hostname, mac = mac, vendor = vendorForMac(mac), openPorts = open)
    }

    private fun readArpTable(): Map<String, String> = runCatching {
        java.io.File("/proc/net/arp").takeIf { it.exists() }?.bufferedReader()?.useLines { lines ->
            lines.drop(1).mapNotNull { line ->
                val parts = line.split("\\s+".toRegex())
                val mac = parts.getOrNull(3) ?: return@mapNotNull null
                if (mac.length == 17 && mac != "00:00:00:00:00:00") parts[0] to mac else null
            }.toMap()
        }.orEmpty()
    }.getOrDefault(emptyMap())

    // [onResult] is invoked on the main thread with whether the magic packet actually went out, so the
    // caller can show honest user feedback (a Toast) — never claim "sent" when validation or the socket
    // send failed.
    fun triggerWol(target: WolTargetEntity, onResult: ((Boolean) -> Unit)? = null) {
        if (wolSendRunning) return
        wolSendRunning = true
        viewModelScope.launch {
            try {
                if (!isValidMac(target.macAddress) || target.port !in 1..65535 || target.broadcastIp.isBlank()) {
                    onResult?.invoke(false)
                    return@launch
                }
                val ok = try {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        val macBytes = getMacBytes(target.macAddress)
                        val bytes = ByteArray(6 + 16 * macBytes.size)
                        for (i in 0..5) bytes[i] = 0xff.toByte()
                        for (i in 6 until bytes.size step macBytes.size) {
                            System.arraycopy(macBytes, 0, bytes, i, macBytes.size)
                        }
                        val address = java.net.InetAddress.getByName(target.broadcastIp)
                        val packet = java.net.DatagramPacket(bytes, bytes.size, address, target.port)
                        // `use` so a throwing send() cannot leak the socket.
                        java.net.DatagramSocket().use { socket ->
                            socket.broadcast = true
                            socket.send(packet)
                        }
                    }
                    repository.updateLastWoken(target.id, System.currentTimeMillis())
                    true
                } catch (e: Exception) {
                    // Invalid network/broadcast state should not crash or fake a successful wake.
                    false
                }
                onResult?.invoke(ok)
            } finally {
                wolSendRunning = false
            }
        }
    }

    private fun isValidMac(macStr: String): Boolean =
        Regex("""^[0-9A-Fa-f]{2}([:-])[0-9A-Fa-f]{2}(\1[0-9A-Fa-f]{2}){4}$""").matches(macStr.trim())

    private fun getMacBytes(macStr: String): ByteArray {
        val bytes = ByteArray(6)
        val hex = macStr.split(":", "-")
        if (hex.size != 6) return bytes
        for (i in 0..5) {
            bytes[i] = Integer.parseInt(hex[i], 16).toByte()
        }
        return bytes
    }

    /** Run a saved quick-script command on the selected host; returns combined stdout/stderr. */
    suspend fun runQuickScript(command: String): String {
        val srv = selectedServer ?: return "No server selected."
        return executeSshCommand(srv, command)
    }

    // BULK SELECTIONS & OPERATIONS
    fun toggleBulkSelectServer(id: Int) {
        if (selectedServerIdsForBulk.contains(id)) {
            selectedServerIdsForBulk.remove(id)
        } else {
            selectedServerIdsForBulk.add(id)
        }
    }

    fun selectAllServers() {
        selectedServerIdsForBulk.clear()
        selectedServerIdsForBulk.addAll(servers.value.map { it.id })
    }

    fun clearBulkSelect() {
        selectedServerIdsForBulk.clear()
        isMultiSelectMode = false
    }

    fun assignGroupToBulk(groupName: String) {
        viewModelScope.launch {
            servers.value.forEach { srv ->
                if (selectedServerIdsForBulk.contains(srv.id)) {
                    repository.updateServer(srv.copy(groupName = groupName.ifBlank { "Default" }))
                }
            }
            clearBulkSelect()
        }
    }

    fun startKeepAliveService() = TerminalSessionManager.startKeepAliveService()
    fun stopKeepAliveService() = TerminalSessionManager.stopKeepAliveService()

    // ── SSH TERMINAL (interactive PTY shell) ──

    /** Resolve a [ServerEntity] (+ referenced key/profile rows) into flat credentials. */
    private suspend fun buildCredentials(srv: ServerEntity): SshCredentials =
        // Known Unix hosts only: the OS probe itself, and anything sent before it answers, go to
        // the login shell as written.
        HostCredentials.build(repository, srv, posixShell = osByServer[srv.id]?.let(RemoteCommands::hasUnixShell) == true)

    /** [srv]'s credentials for a command the user wrote, which runs in the user's own login shell. */
    private suspend fun loginShellCredentials(srv: ServerEntity): SshCredentials =
        buildCredentials(srv).copy(posixShell = false)

    // ── Port-forward tunnels ──
    /** Ids of tunnels currently up. A Compose snapshot list so the UI recomposes on start/stop. */
    val activeTunnelIds = mutableStateListOf<Int>()
    /** Transient per-tunnel error (keyed by tunnel id), surfaced next to the row. */
    val tunnelErrors = mutableStateMapOf<Int, String>()
    private val tunnelBusyIds = mutableStateListOf<Int>()
    private val tunnelWatchJobs = mutableMapOf<Int, Job>()
    fun isTunnelBusy(id: Int): Boolean = id in tunnelBusyIds

    fun isTunnelActive(id: Int): Boolean =
        id in activeTunnelIds && com.jetsetslow.omniterm.data.ssh.SshTunnelManager.isActive(id)

    private fun watchTunnel(id: Int) {
        tunnelWatchJobs.remove(id)?.cancel()
        val watcher = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                while (isActive) {
                    delay(2_000)
                    if (!com.jetsetslow.omniterm.data.ssh.SshTunnelManager.isActive(id)) {
                        activeTunnelIds.remove(id)
                        LiveRoutes.end(LiveRoutes.forward(id))
                        tunnelErrors.putIfAbsent(id, "Tunnel disconnected; check the network and start it again.")
                        break
                    }
                }
            } finally {
                val owner = currentCoroutineContext()[Job]
                if (tunnelWatchJobs[id] === owner) tunnelWatchJobs.remove(id)
            }
        }
        tunnelWatchJobs[id] = watcher
        watcher.start()
    }

    fun savePortForward(pf: PortForwardEntity, onDone: (String?) -> Unit = {}) {
        // Basic validation: a listening port, and a destination for local/remote kinds.
        if (pf.name.isBlank()) { onDone("Name is required."); return }
        if (pf.bindPort !in 1..65535) { onDone("Bind port must be 1–65535."); return }
        if (pf.kind != "dynamic" && (pf.destHost.isBlank() || pf.destPort !in 1..65535)) {
            onDone("Destination host and port are required for ${pf.kind} forwards."); return
        }
        viewModelScope.launch {
            try {
                if (pf.id == 0) repository.insertPortForward(pf) else repository.updatePortForward(pf)
                onDone(null)
            } catch (e: Exception) { onDone(e.message ?: "Could not save tunnel") }
        }
    }

    fun deletePortForward(pf: PortForwardEntity) {
        stopTunnel(pf.id)
        viewModelScope.launch { repository.deletePortForward(pf) }
    }

    /** Start a saved tunnel over its owning server's SSH connection. */
    fun startTunnel(pf: PortForwardEntity) {
        if (isTunnelActive(pf.id) || isTunnelBusy(pf.id)) return
        tunnelBusyIds.add(pf.id)
        tunnelErrors.remove(pf.id)
        viewModelScope.launch {
            try {
                val srv = servers.value.firstOrNull { it.id == pf.serverId }
                    ?: repository.getServerById(pf.serverId)
                    ?: throw IllegalStateException("This tunnel's SSH host no longer exists.")
                val creds = buildCredentials(srv)
                com.jetsetslow.omniterm.data.ssh.SshTunnelManager.start(
                    id = pf.id,
                    creds = creds,
                    kind = pf.kind,
                    bindHost = pf.bindHost.ifBlank { "127.0.0.1" },
                    bindPort = pf.bindPort,
                    destHost = pf.destHost,
                    destPort = pf.destPort,
                )
                if (com.jetsetslow.omniterm.data.ssh.SshTunnelManager.isActive(pf.id) && pf.id !in activeTunnelIds) {
                    activeTunnelIds.add(pf.id)
                }
                if (com.jetsetslow.omniterm.data.ssh.SshTunnelManager.isActive(pf.id)) {
                    LiveRoutes.record(LiveRoutes.host(srv.id), LiveRoutes.forward(pf.id), creds.tunnelId)
                }
                if (com.jetsetslow.omniterm.data.ssh.SshTunnelManager.isActive(pf.id)) watchTunnel(pf.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tunnelErrors[pf.id] = e.message ?: "Failed to start tunnel"
            } finally {
                tunnelBusyIds.remove(pf.id)
            }
        }
    }

    fun stopTunnel(id: Int) {
        tunnelWatchJobs.remove(id)?.cancel()
        com.jetsetslow.omniterm.data.ssh.SshTunnelManager.stop(id)
        LiveRoutes.end(LiveRoutes.forward(id))
        activeTunnelIds.remove(id)
        tunnelBusyIds.remove(id)
    }

    fun toggleTunnel(pf: PortForwardEntity) {
        if (isTunnelActive(pf.id)) stopTunnel(pf.id) else startTunnel(pf)
    }

    /**
     * Real connection test for the Add/Edit Host sheet: resolves the (possibly unsaved)
     * credentials and actually authenticates over SSH. [onResult] gets null on success or a
     * short error string. This replaces the old ping-only "test" that was misleading.
     */
    fun testConnectionDraft(
        host: String, port: Int, username: String, authType: String,
        password: String?, keyAlias: String?, profileId: Int?,
        proxyType: String = "none", proxyHost: String = "", proxyPort: Int = 0,
        proxyUser: String = "", proxyPassword: String = "", proxyKeyAlias: String? = null,
        // What a sign-in question is titled with; the address until the host is named.
        displayName: String = "",
        // The VPN tunnel the host goes through: the test goes through it too, never directly.
        tunnelId: Int? = null, tunnelHost: String = "",
        onResult: (String?) -> Unit,
    ) {
        if (host.isBlank()) { onResult("Host is required."); return }
        SshHostKeyTrust.allowPromptAgain(host, port)
        if (proxyHost.isNotBlank()) SshHostKeyTrust.allowPromptAgain(proxyHost, proxyPort)
        isTestingConnection = true
        viewModelScope.launch {
            // The real configured SSH route is authoritative. A preliminary direct socket failure
            // can be false on filtered/multi-address networks and is invalid for proxy/jump hosts.
            var user = username
            var pass: String? = password
            val allKeys = repository.getAllKeys()
            var key: SshKeyEntity? = null
            when (authType) {
                "key" -> key = allKeys.find { it.alias == keyAlias }
                "profile" -> repository.getAllProfiles().find { it.id == profileId }?.let { p ->
                    user = p.username
                    if (p.authType == "password") pass = p.password
                    else key = allKeys.find { it.alias == p.keyAlias }
                }
            }
            val proxyKey = proxyKeyAlias?.let { a -> allKeys.find { it.alias == a } }
            // As a connection would go right now: directly on a Wi-Fi the tunnel is not needed on.
            val tunnelNow = HostRoute.tunnelNow(repository, tunnelId)
            val err = sshTransport.testConnection(
                SshCredentials(
                    host, port, user, pass, key?.privateKey,
                    proxyType = proxyType, proxyHost = proxyHost, proxyPort = proxyPort,
                    proxyUser = proxyUser, proxyPassword = proxyPassword,
                    proxyKeyPem = proxyKey?.privateKey,
                    certificate = key?.certificate,
                    proxyCertificate = proxyKey?.certificate,
                    tunnelId = tunnelNow,
                    tunnelHost = tunnelHost.trim().takeIf { tunnelNow != null }.orEmpty(),
                ).also { if (tunnelNow != null) TunnelManager.attach(repository) },
                interactiveAuthFor(displayName.ifBlank { host }),
            )
            isTestingConnection = false
            onResult(err?.let { cleanSshError(it) })
        }
    }

    fun dismissTerminalConnectError() {
        val key = shownConnectErrorKey()
        connectErrors.remove(key)
        // Only the dismissed error's retry goes: another host's stays for its own Retry.
        if (key == APP_WIDE_ERROR) terminalStreamRetry = null
        if (terminalTmuxRetry?.serverId == key) terminalTmuxRetry = null
        terminalConnectionFailure = null
        _terminalConnectionState.value = TerminalConnectionState.Idle
    }

    fun retryTerminalConnectError() {
        val key = shownConnectErrorKey()
        // Retry repeats what failed for the error on screen: a Telnet or serial open for one that
        // is no saved host's, else the selected host's tmux resume, else a new session to it.
        val streamRetry = terminalStreamRetry?.takeIf { key == APP_WIDE_ERROR }
        val retry = terminalTmuxRetry?.takeIf { key == APP_WIDE_ERROR || it.serverId == key }
        if (streamRetry != null) {
            terminalStreamRetry = null
            setConnectError(null, null)
            streamRetry()
        } else if (retry != null) resumePersistentSession(retry.serverId, retry.tmuxName)
        else if (currentSessionId != null) attachSession(currentSessionId!!)
        else connectTerminal()
    }

    fun cancelConnect() {
        pendingMultiSshConnections.clear()
        terminalConnectGeneration++
        terminalConnectJob?.cancel()
        terminalConnectJob = null
        isTerminalConnecting = false
        terminalConnectionPhase = "Connecting…"
        terminalConnectionFailure = null
        _terminalConnectionState.value = TerminalConnectionState.Idle
    }

    fun connectTerminal() {
        val srv = selectedServer ?: return
        // Gate on the last reachability probe: if the SSH port was found unreachable, the host is
        // (very likely) offline. The probe can be stale, so warn-and-confirm instead of hard-blocking
        // — connectTerminalConfirmedOffline() re-enters with the gate bypassed. Only gate once the
        // host has actually been probed this run; an un-probed host falls through and connects.
        if (probedServerIds[srv.id] == true && srv.status == "offline" && !isTerminalConnecting) {
            offlineConnectPromptServer = srv
            return
        }
        connectTerminal(srv, forceDisablePersistence = false)
    }

    /**
     * Open a fresh (non-persistent) terminal session and, once connected, run [initialCommand] in it
     * — used by "exec into container" so the shell lands directly inside the container. Forces
     * persistence off: an exec shell is ephemeral and shouldn't be wrapped in tmux.
     */
    fun openTerminalWithCommand(srv: ServerEntity, initialCommand: String) {
        selectedServerId = srv.id
        // Exec should always land in single-session view so the shell is front-and-centre.
        if (activeSshTab == 1) exitMultiSsh()
        navigateTo(Screen.Shell)
        connectTerminal(srv, forceDisablePersistence = true, initialCommand = initialCommand)
    }

    /** Proceed with a connect the user confirmed despite an offline status (dismisses the warning). */
    fun connectTerminalConfirmedOffline() {
        val srv = offlineConnectPromptServer ?: return
        offlineConnectPromptServer = null
        connectTerminal(srv, forceDisablePersistence = false)
        // The gate now fires from the Hosts tab (the terminal hides offline hosts entirely), so a
        // confirmed force-connect has to bring the user to the terminal it just opened.
        navigateTo(Screen.Shell)
    }

    fun dismissOfflineConnectPrompt() { offlineConnectPromptServer = null }

    /**
     * Launcher-shortcut / widget entry point. Resolves the host from the DB rather than the
     * [servers] flow: on a cold start the flow may not have emitted yet, and a stale shortcut
     * must produce feedback instead of a silent no-op.
     */
    fun connectTerminalByServerId(id: Int) {
        viewModelScope.launch {
            val server = repository.getServerById(id)
            if (server == null) {
                shortcutTargetMissingToast(R.string.shortcut_host_missing)
                return@launch
            }
            // Let the servers flow catch up so downstream UI (selector bars etc.) sees the host.
            withTimeoutOrNull(5_000) { servers.first { list -> list.any { it.id == id } } }
            connectTerminal(server, forceDisablePersistence = false)
            navigateTo(Screen.Shell)
        }
    }

    // ── Ad-hoc (unsaved) connections ──

    /** True while the Terminal's quick-connect sheet is open. */
    var quickConnectSheetOpen by mutableStateOf(false)

    /**
     * Server id handed to sessions that have no database row. Negative and decreasing, so it can
     * never collide with a Room autoGenerate id (those start at 1) and every
     * `servers.find { it.id == session.serverId }` in the UI cleanly misses and falls back to the
     * session's own label. Negative-means-unsaved is already the convention here (see the SFTP
     * network-share refs, which encode share ids the same way).
     */
    private var nextAdHocServerId = -1

    /**
     * Open a terminal on a host that is NOT saved, for a one-off connection.
     *
     * The [ServerEntity] built here is never written to the database — it exists only to carry the
     * connection parameters into the shared connect path, so this reuses [buildCredentials] and
     * [connectTerminal] unchanged and therefore inherits every one of their behaviours: the
     * first-connect host-key trust prompt (SshHostKeyTrust is keyed by host:port, not by server id,
     * so an unsaved host is gated exactly like a saved one), the changed-host-key refusal, proxy and
     * jump-host handling, and the connection-failure classification.
     *
     * The validations mirror [addServer] and the Add-host form, minus the two that only make sense
     * for a stored row: the unique-name check and the saved-host limit. Nothing is persisted, so
     * there is no name and nothing to count.
     *
     * Persistence (tmux) is forced off: re-attaching a persistent session requires the host to still
     * be around to reconnect to, and an unsaved host cannot be reconnected to after the session ends.
     */
    fun quickConnect(
        host: String,
        port: Int,
        username: String,
        authType: String,
        password: String?,
        keyAlias: String?,
        profileId: Int?,
        proxyType: String = "none",
        proxyHost: String = "",
        proxyPort: Int = 0,
        proxyUser: String = "",
        proxyPassword: String = "",
        proxyKeyAlias: String? = null,
        agentForwarding: Boolean = false,
        compression: Boolean = false,
        keepAlive: Int = 30,
        // Called ONLY when the input is rejected, so the form can stay open and point at the
        // problem. The outcome of an accepted connection is not reported here — it belongs to the
        // terminal's own connection UI, which names the failure and offers the matching recovery.
        onValidationError: (String) -> Unit,
    ) {
        // Enforced here and not only by hiding the UI entry points: this is the single funnel for
        // every ad-hoc connection, so the entitlement check cannot be bypassed by any caller.
        if (!isQuickConnectAvailable) {
            quickConnectSheetOpen = false
            onValidationError(quickConnectLockedMessage())
            return
        }
        val trimmedHost = host.trim()
        if (trimmedHost.isBlank()) {
            onValidationError("Host is required.")
            return
        }
        if (port !in 1..65535) {
            onValidationError("SSH port must be 1-65535.")
            return
        }
        if (authType != "profile" && username.isBlank()) {
            onValidationError("SSH username is required.")
            return
        }
        if (authType == "profile" && profileId == null) {
            onValidationError("Select a credential profile.")
            return
        }
        if (authType == "key" && keyAlias.isNullOrBlank()) {
            onValidationError("Select a key.")
            return
        }
        if (proxyType != "none") {
            if (proxyHost.isBlank()) {
                onValidationError("Proxy host is required for a $proxyType proxy.")
                return
            }
            if (proxyPort !in 1..65535) {
                onValidationError("Proxy port must be 1-65535.")
                return
            }
        }
        if (isTerminalConnecting) {
            onValidationError("A connection is already in progress.")
            return
        }

        val adHoc = ServerEntity(
            id = nextAdHocServerId--,
            name = "$username@$trimmedHost".removePrefix("@"),
            host = trimmedHost,
            port = port,
            username = username,
            groupName = null,
            authType = authType,
            authPassword = password,
            authKeyAlias = keyAlias,
            authProfileId = profileId,
            keepAlive = keepAlive,
            sshCompression = compression,
            persistentSession = false,
            proxyType = proxyType,
            proxyHost = proxyHost.trim(),
            proxyPort = proxyPort,
            proxyUser = proxyUser,
            proxyPassword = proxyPassword,
            proxyKeyAlias = proxyKeyAlias?.takeIf { it.isNotBlank() && proxyType == "ssh" },
            agentForwarding = agentForwarding,
        )

        quickConnectSheetOpen = false
        if (activeSshTab == 1) exitMultiSsh()
        navigateTo(Screen.Shell)
        connectTerminal(adHoc, forceDisablePersistence = true)
    }

    // ── Telnet and USB serial ──

    val telnetHosts = repository.telnetHostsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** True while the Terminal's Telnet sheet is open. */
    var telnetSheetOpen by mutableStateOf(false)

    /** True while the Terminal's USB serial sheet is open. */
    var serialSheetOpen by mutableStateOf(false)

    /** The serial settings last used, offered again next time. */
    var lastSerialSettings by mutableStateOf(SerialSettings())
        private set

    /** Retries the last Telnet or serial connection that failed, in place of an SSH retry. */
    private var terminalStreamRetry: (() -> Unit)? = null

    fun deleteTelnetHost(host: TelnetHostEntity) {
        viewModelScope.launch { repository.deleteTelnetHost(host) }
    }

    /**
     * Opens a Telnet terminal on [host]:[port], first saving it as [name] when [save] and it is
     * not saved already. Like Quick connect, it needs Unlock on the free Play build, whose
     * connections all go through the limited host list.
     */
    fun connectTelnet(name: String, host: String, port: Int, save: Boolean, onValidationError: (String) -> Unit) {
        if (!isQuickConnectAvailable) {
            telnetSheetOpen = false
            onValidationError(quickConnectLockedMessage())
            return
        }
        val address = host.trim()
        if (address.isEmpty() || address.any { it.isWhitespace() }) {
            onValidationError("Enter a host name or IP address.")
            return
        }
        if (port !in 1..65535) {
            onValidationError("Port must be 1-65535.")
            return
        }
        if (isTerminalConnecting) {
            onValidationError("A connection is already in progress.")
            return
        }
        val label = name.trim().ifEmpty { if (port == TelnetSession.DEFAULT_PORT) address else "$address:$port" }
        if (save && telnetHosts.value.none { it.host.equals(address, ignoreCase = true) && it.port == port }) {
            viewModelScope.launch { repository.insertTelnetHost(TelnetHostEntity(name = label, host = address, port = port)) }
        }
        telnetSheetOpen = false
        val shown = ServerEntity(id = nextAdHocServerId--, name = label, host = address, port = port, username = "", status = "online")
        connectStreamTerminal(
            shown, TerminalTransport.Telnet,
            failurePrefix = "Could not connect to $address:$port",
            retry = { connectTelnet(label, address, port, save = false, onValidationError) },
        ) { cols, rows -> TelnetSession.open(address, port, cols, rows) }
    }

    private val usbManager: UsbManager?
        get() = getApplication<Application>().getSystemService(UsbManager::class.java)

    /** The USB serial adapters plugged in now; none when the phone cannot host USB devices. */
    fun usbSerialAdapters(): List<UsbSerialAdapter> = usbManager?.let(UsbSerialAdapter::attached).orEmpty()

    /** Opens the USB serial sheet with the settings used last time. */
    fun openSerialSheet() {
        viewModelScope.launch {
            repository.getSetting(SERIAL_SETTINGS_KEY)?.let(::parseSerialSettings)?.let { lastSerialSettings = it }
            serialSheetOpen = true
        }
    }

    /**
     * Opens a terminal on [adapter] with [settings], asking Android for permission to use it
     * first when needed. Needs Unlock on the free Play build, like Telnet and Quick connect.
     */
    fun connectSerial(adapter: UsbSerialAdapter, settings: SerialSettings, onValidationError: (String) -> Unit) {
        if (!isQuickConnectAvailable) {
            serialSheetOpen = false
            onValidationError(quickConnectLockedMessage())
            return
        }
        if (isTerminalConnecting) {
            onValidationError("A connection is already in progress.")
            return
        }
        val manager = usbManager ?: return onValidationError("This phone cannot use USB devices.")
        lastSerialSettings = settings
        viewModelScope.launch { repository.insertSetting(SERIAL_SETTINGS_KEY, formatSerialSettings(settings)) }
        if (!manager.hasPermission(adapter.device)) {
            UsbPermissionReceiver.request(getApplication(), manager, adapter.device) { granted ->
                if (granted) {
                    connectSerial(adapter, settings, onValidationError)
                } else {
                    onValidationError("OmniTerm needs permission to use ${adapter.label}.")
                }
            }
            return
        }
        serialSheetOpen = false
        val shown = ServerEntity(id = nextAdHocServerId--, name = adapter.label, host = settings.summary, port = 0, username = "", status = "online")
        connectStreamTerminal(
            shown, TerminalTransport.Serial,
            failurePrefix = "Could not open ${adapter.label}",
            retry = { connectSerial(adapter, settings, onValidationError) },
        ) { _, _ -> UsbSerialSession.open(manager, adapter, settings) }
    }

    /**
     * Opens a Telnet or serial terminal: the parts of [connectTerminal] that are not SSH. There is
     * no sign-in, tmux or reconnection; [shown] labels the session in the header, and [retry] is
     * what Retry does when it fails.
     */
    private fun connectStreamTerminal(
        shown: ServerEntity,
        transport: TerminalTransport,
        failurePrefix: String,
        retry: () -> Unit,
        open: suspend (cols: Int, rows: Int) -> TerminalSession,
    ) {
        if (isTerminalConnecting) return
        terminalTmuxRetry = null
        terminalStreamRetry = null
        if (activeSshTab == 1) exitMultiSsh()
        navigateTo(Screen.Shell)
        isTerminalConnecting = true
        setConnectError(null, null)
        terminalConnectionFailure = null
        terminalConnectionPhase = "Connecting…"
        _terminalConnectionState.value = TerminalConnectionState.Connecting(SshConnectionPhase.Connecting)
        val attemptGeneration = ++terminalConnectGeneration

        terminalConnectJob = viewModelScope.launch {
            var openedSession: TerminalSession? = null
            var setupComplete = false
            try {
                val emulator = TerminalEmulator(termCols, termRows, scrollbackLimit = terminalScrollbackLimit)
                val session = open(emulator.cols, emulator.rows)
                openedSession = session
                currentCoroutineContext().ensureActive()
                check(attemptGeneration == terminalConnectGeneration) { "Connection attempt was superseded" }
                val shellSession = ShellSession(shown.id, shown.name, session, emulator)
                shellSession.transport = transport
                shellSession.unsavedHost = shown
                shellSession.matchGridTo(emulator)
                activeSessions.add(shellSession)
                openedSession = null // owned by the registered session now
                showConnectedShell(shellSession, attemptGeneration, targetMultiSshPane = null)
                wireSessionIo(shellSession)
                setupComplete = true
                TerminalSessionManager.updateKeepaliveCount()
                startKeepAliveService()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attemptGeneration == terminalConnectGeneration) {
                    val failure = SshConnectionFailure.Unknown("$failurePrefix: ${e.message ?: e.javaClass.simpleName}")
                    terminalStreamRetry = retry
                    terminalConnectionFailure = failure
                    setConnectError(null, failure.userMessage)
                    _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                }
            } finally {
                if (!setupComplete) openedSession?.close()
                if (attemptGeneration == terminalConnectGeneration) {
                    isTerminalConnecting = false
                    terminalConnectJob = null
                    terminalConnectionPhase = "Connecting…"
                }
            }
        }
    }

    /** Split-terminal shortcut entry point; same DB-first resolution as single connects. */
    fun openMultiSshByServerIds(id1: Int, id2: Int) {
        viewModelScope.launch {
            val s1 = repository.getServerById(id1)
            val s2 = repository.getServerById(id2)
            if (s1 == null || s2 == null) {
                shortcutTargetMissingToast(R.string.shortcut_host_missing)
                return@launch
            }
            // openMultiSshForServers gates its queue on the servers flow; wait for both hosts.
            withTimeoutOrNull(5_000) {
                servers.first { list -> list.any { it.id == id1 } && list.any { it.id == id2 } }
            }
            openMultiSshForServers(listOf(id1, id2))
        }
    }

    private fun shortcutTargetMissingToast(resId: Int) {
        viewModelScope.launch(Dispatchers.Main) {
            android.widget.Toast.makeText(
                getApplication(), getApplication<Application>().getString(resId),
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun connectTerminal(
        srv: ServerEntity,
        forceDisablePersistence: Boolean,
        initialCommand: String? = null,
        onFinished: ((Boolean) -> Unit)? = null,
    ) {
        if (isTerminalConnecting) return
        allowHostKeyPromptAgain(srv)
        terminalTmuxRetry = null
        terminalStreamRetry = null
        // Publish/refresh the launcher shortcut for this host; connecting is the usage signal
        // that keeps frequently used hosts ranked in the launcher's dynamic shortcut list.
        // Skipped for ad-hoc hosts (negative id, see quickConnect): they have no database row, so
        // the shortcut would resolve to nothing and report "host missing" when tapped.
        if (srv.id > 0) {
            runCatching {
                ShortcutHelper.pushServerShortcut(getApplication(), srv)
                ShortcutHelper.reportServerShortcutUsed(getApplication(), srv.id)
            }
        }
        // Capture the destination now. Split-pane focus is still interactive while a connection is
        // in flight; reading it only after SSH completes lets a harmless focus tap redirect the new
        // session into the wrong pane.
        val targetMultiSshPane = multiSshFocusedPane.takeIf { activeSshTab == 1 }
        isTerminalConnecting = true
        setConnectError(srv.id, null)
        terminalConnectionFailure = null
        terminalConnectionPhase = "Connecting…"
        _terminalConnectionState.value = TerminalConnectionState.Connecting(SshConnectionPhase.Connecting)
        val attemptGeneration = ++terminalConnectGeneration

        terminalConnectJob = viewModelScope.launch {
            var openedSession: TerminalSession? = null
            var registeredSession: ShellSession? = null
            var setupComplete = false
            try {
                val creds = buildCredentials(srv)
                // A host that asks a one-time code is asked once, here: the checks below and the shell
                // then reuse this sign-in. For any other host this is the connection they would open.
                sshTransport.signIn(creds, interactiveAuthFor(srv.name))?.let { throw IllegalStateException(it) }
                var usePersistence = srv.persistentSession && !forceDisablePersistence

                // Persistent sessions need tmux on the host. On the first connect where it's missing,
                // stop and ask the user to install it (rather than silently falling back to a normal,
                // non-surviving shell). Checked once per host per app run to avoid a round-trip on
                // every connect; the "Install tmux" action re-runs connect afterwards.
                if (usePersistence && srv.id !in tmuxVerifiedServerIds) {
                    terminalConnectionPhase = "Checking tmux…"
                    // On probe failure, don't block the connect. exec reports one as "SSH Error: …"
                    // rather than throwing, which once read as "tmux missing" and offered to install it.
                    val present = runCatching {
                        val reply = sshTransport.exec(creds, RemoteCommands.TMUX_CHECK).trim()
                        reply.startsWith("SSH Error") || reply.endsWith("yes")
                    }.getOrDefault(true)
                    if (present) {
                        tmuxVerifiedServerIds.add(srv.id)
                    } else if (!RemoteCommands.hasUnixShell(hostOs(srv))) {
                        // Windows has no tmux: an ordinary shell, not an offer to install the impossible.
                        usePersistence = false
                    } else {
                        isTerminalConnecting = false
                        _terminalConnectionState.value = TerminalConnectionState.Idle
                        tmuxInstallPromptServer = srv
                        return@launch
                    }
                }

                val emulator = TerminalEmulator(termCols, termRows, scrollbackLimit = terminalScrollbackLimit)
                val session = openTerminalChannel(creds, srv.name, attemptGeneration, emulator.cols, emulator.rows)
                openedSession = session
                val shellSession = newShellSession(srv, creds, session, emulator, attemptGeneration)
                shellSession.persistent = usePersistence
                if (usePersistence) {
                    shellSession.tmuxName = nextTmuxSessionName()
                }

                // Persistent session: enter a tmux session unique to this shell so a reconnect
                // re-attaches the SAME session (and any running command keeps going server-side),
                // and multiple persistent shells to one host don't collide on a shared name.
                if (usePersistence) {
                    shellSession.controlMode = tmuxControlModeFor(srv)
                    // A regular tmux attach is itself an alternate-screen TUI, so capture its
                    // repaint history. Control mode feeds the pane application's raw bytes and
                    // must retain normal terminal semantics (vim/htop alt frames are not history).
                    emulator.setCaptureAlternateScreenScrollback(!shellSession.controlMode)
                    if (shellSession.controlMode) {
                        // Control mode: no attach repaint exists, so seeding (history + screen)
                        // happens in initControlModeSession AFTER I/O is wired.
                        session.write(typedLine(srv, RemoteCommands.tmuxControlCreateAttachCommand(shellSession.tmuxName, terminalScrollbackLimit)).toByteArray())
                    } else {
                        // This name is newly allocated, so there is no history to capture before
                        // creation. An optional side channel must not delay an already-open shell.
                        session.write(typedLine(srv, RemoteCommands.tmuxCreateAttachCommand(shellSession.tmuxName, terminalScrollbackLimit)).toByteArray())
                    }
                    check(!session.closed.value) { "SSH channel closed while attaching tmux" }
                }

                activeSessions.add(shellSession)
                registeredSession = shellSession
                openedSession = null // ownership transferred to the registered ShellSession
                showConnectedShell(shellSession, attemptGeneration, targetMultiSshPane)
                wireSessionIo(shellSession)
                if (shellSession.controlMode) initControlModeSession(shellSession, creds)
                if (usePersistence) rememberRestorablePersistentSession(shellSession)
                setupComplete = true
                // The way this connection went, for the tunnel badge while it stays connected.
                shellSession.routeTunnelId = creds.tunnelId
                markServerReachableAfterSsh(srv)
                noteSuccessfulSshSession()
                TerminalSessionManager.updateKeepaliveCount()
                startKeepAliveService()

                // Run a requested initial command (e.g. `docker exec -it … sh`) once the remote
                // shell prompt is likely up. Routed through sendBytesTo (not the raw channel) so
                // ordering matches typed keystrokes AND a control-mode session encodes it as
                // send-keys instead of leaking shell text into the tmux command stream.
                if (!initialCommand.isNullOrBlank()) {
                    viewModelScope.launch {
                        delay(400)
                        sendBytesTo(shellSession, (initialCommand + "\r").toByteArray())
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attemptGeneration == terminalConnectGeneration) {
                    val msg = e.message ?: "Connection failed."
                    if (msg.contains("reject HostKey", ignoreCase = true) ||
                        msg.contains("HostKey has been changed", ignoreCase = true)) {
                        val failure = SshConnectionFailure.HostKeyVerification
                        terminalConnectionFailure = failure
                        setConnectError(srv.id, failure.userMessage)
                        _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                        // Only a pinned key that no longer matches has changed; "reject HostKey" is
                        // a first key the user turned down, which "Remove & reconnect" would misname.
                        if (msg.contains("HostKey has been changed", ignoreCase = true)) hostKeyChangedServer = srv
                    } else {
                        val failure = classifySshConnectionFailure(msg)
                        terminalConnectionFailure = failure
                        setConnectError(srv.id, failure.userMessage)
                        _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                    }
                }
            } finally {
                if (!setupComplete) {
                    registeredSession?.let { cleanupSession(it) }
                    openedSession?.close()
                }
                if (attemptGeneration == terminalConnectGeneration) {
                    isTerminalConnecting = false
                    terminalConnectJob = null
                    terminalConnectionPhase = "Connecting…"
                    onFinished?.invoke(setupComplete)
                }
            }
        }
    }

    /**
     * Fetch a pane's full history WITHOUT the transport's flat 240K exec cap. `exec()` returns a
     * CappedTextBuffer tail that silently drops the oldest output mid-line AND injects a
     * "[Output truncated…]" banner — for a large colourful history that manufactured exactly the
     * gaps/half-lines this capture exists to fix. Streaming chunks lets the budget scale with
     * the configured scrollback limit; if a freak capture still exceeds it, whole leading chars
     * are dropped (oldest first, like the emulator's own scrollback trim) with no banner.
     */
    private suspend fun captureTmuxHistoryFull(creds: SshCredentials, tmuxName: String): String? = try {
        val budget = terminalScrollbackLimit * 300 + 65_536
        val sb = StringBuilder()
        val result = sshTransport.execStream(creds, RemoteCommands.tmuxCaptureHistoryCommand(tmuxName, terminalScrollbackLimit)) { chunk ->
            sb.append(chunk)
            if (sb.length > budget) sb.delete(0, sb.length - budget)
        }
        check(!result.startsWith("SSH Error:")) { result }
        sb.toString()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * Re-sync a persistent session's local scrollback from the pane's authoritative tmux history.
     *
     * tmux does NOT stream every output line to an attached client — output faster than the
     * client keeps up with is collapsed into a screen repaint, so rows the user never had on
     * screen are simply absent from the locally captured scrollback (they show as gaps/blanks).
     * The pane's real history (bounded by history-limit) lives server-side; this fetches it via
     * side-channel `capture-pane`, re-parses it through a scratch emulator at the live grid's
     * width, and swaps it in wholesale — which also replaces the attach-seed's padding and any
     * partial repaint junk (including frames a full-screen TUI like Claude Code scrolled into
     * the locally captured scrollback while it ran). Called when the user scrolls off the tail
     * with new output pending ([ShellSession.scrollbackDirty]); skipped while a full-screen TUI
     * owns the alt screen, because tmux history covers only the normal screen and swapping would
     * trade captured TUI frames for unrelated shell history.
     *
     * The local emulator's alt state signals an inner TUI only in control mode (pane bytes are
     * fed directly). On a regular attach the tmux client itself holds the outer alt screen for
     * the whole session, so checking it locally would disable re-sync permanently; there the
     * inner-TUI skip comes from the capture command's remote `#{alternate_on}` guard instead
     * (it returns nothing while a TUI owns the pane, which keeps the dirty flag armed).
     *
     * Returns the resulting change in total row count so the caller can shift its viewport
     * anchor and keep the content under the user's finger stationary; 0 when nothing changed.
     */
    suspend fun resyncTmuxScrollbackFor(
        session: ShellSession?,
        allowAlternateScreen: Boolean = false,
    ): Int {
        session ?: return 0
        val creds = session.creds ?: return 0
        if (!session.persistent || !session.scrollbackDirty || !session.scrollbackSyncMutex.tryLock()) return 0
        try {
            val expectedTransport = session.session
            val paneRevision = session.controlPaneChangeRevision.get()
            val emulator = session.emulator
            val altGuardApplies = !allowAlternateScreen && session.controlMode
            val cols: Int
            val rows: Int
            val geometryGeneration: Long
            synchronized(emulator) {
                if (altGuardApplies && emulator.isAlternateScreenActive()) return 0
                cols = emulator.cols
                rows = emulator.rows
                geometryGeneration = session.terminalGeometryGeneration.get()
            }
            // Clear the dirty flag BEFORE capturing: output arriving mid-capture re-arms it, so
            // the next scroll-up re-syncs again rather than trusting a capture that missed it.
            session.scrollbackDirty = false
            val history = withContext(kotlinx.coroutines.Dispatchers.IO) {
                captureTmuxHistoryFull(creds, session.tmuxName)
            }?.trimEnd('\n')
            if (history.isNullOrBlank()) {
                // Transient failure (or empty pane): re-arm so the next scroll-up retries
                // instead of silently never re-syncing again.
                session.scrollbackDirty = true
                return 0
            }
            val result = withContext(kotlinx.coroutines.Dispatchers.Default) {
                // Feed the history, then a screen-height of LFs
                // pushes the tail rows off the scratch screen so its scrollback holds everything.
                val scratch = TerminalEmulator(cols, rows, scrollbackLimit = terminalScrollbackLimit)
                scratch.feed(history.replace("\n", "\r\n").toByteArray())
                scratch.feed("\r\n".repeat(rows).toByteArray())
                synchronized(emulator) {
                    if (session.userClosed || session.session !== expectedTransport ||
                        session.controlPaneChangeRevision.get() != paneRevision ||
                        (altGuardApplies && emulator.isAlternateScreenActive()) ||
                        !terminalGeometryMatches(
                            cols,
                            rows,
                            geometryGeneration,
                            emulator.cols,
                            emulator.rows,
                            session.terminalGeometryGeneration.get(),
                        )
                    ) {
                        // The capture is valid only for the grid/mode observed at the start. Keep it
                        // dirty so a later scroll gesture can retry instead of trusting no-op data.
                        session.scrollbackDirty = true
                        return@withContext false to 0
                    }
                    val before = emulator.scrollbackRowCount()
                    emulator.adoptScrollbackFrom(scratch)
                    val d = emulator.scrollbackRowCount() - before
                    session.viewport.updateAndGet { it.copy(firstRow = (it.firstRow + d).coerceAtLeast(0)) }
                    true to d
                }
            }
            val (adopted, delta) = result
            // A replacement may correct gaps/colours while keeping exactly the same row count.
            // Publish on every adoption, not only when the count changed.
            if (adopted) TerminalSessionManager.publishTerminalSnapshot(session)
            return delta
        } finally {
            session.scrollbackSyncMutex.unlock()
        }
    }

    /** Optional history never gates attachment, the visible pane, or queued input. */
    private fun hydrateTmuxHistory(shellSession: ShellSession, allowAlternateScreen: Boolean = false) {
        shellSession.historyHydrationJob?.cancel()
        shellSession.scrollbackDirty = true
        shellSession.historyHydrationJob = TerminalSessionManager.scope.launch {
            try {
                // The first Compose measure can resize the initial grid during capture. Retry
                // against the settled geometry; adoption changes scrollback, never the live screen.
                repeat(3) { attempt ->
                    resyncTmuxScrollbackFor(shellSession, allowAlternateScreen)
                    if (!shellSession.scrollbackDirty) return@launch
                    if (attempt < 2) delay(250L * (attempt + 1))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                shellSession.scrollbackDirty = true
                android.util.Log.w("OmniTermSession", "Initial tmux history hydration failed", e)
            }
        }
    }

    /** Write one tmux command line to a control-mode session's channel (wire-ready bytes). */
    private fun sendControlLine(session: ShellSession, command: String, awaitReply: Boolean = false): Long? {
        return enqueueControlCommandBatch(session, listOf((command + "\n").toByteArray()), awaitReply)
    }

    /** Enqueue control commands and return the reply ordinal of the last command. */
    private fun enqueueControlCommandBatch(
        session: ShellSession,
        commands: List<ByteArray>,
        awaitLastReply: Boolean = false,
        receipt: CompletableDeferred<TerminalWriteOutcome>? = null,
    ): Long? {
        synchronized(session.controlReplyLock) {
            if (!enqueueTerminalWireBatch(session, commands, receipt)) return null
            session.controlCommandsEnqueued += commands.size
            val target = session.controlReplyBaseline + session.controlCommandsEnqueued
            if (awaitLastReply) session.controlAwaitedOrdinals.add(target)
            return target
        }
    }

    /** Send one in-band tmux command and wait for its exact ordered reply ordinal. */
    private suspend fun awaitControlReply(session: ShellSession, command: String) {
        val target = sendControlLine(session, command, awaitReply = true)
            ?: error("tmux control command queue is unavailable")
        try {
            withTimeout(5_000) {
                while (true) {
                    val result = synchronized(session.controlReplyLock) {
                        if (session.controlRepliesSeen >= target) {
                            true to session.controlReplyErrors.remove(target)
                        } else false to null
                    }
                    if (result.first) {
                        check(result.second == null) { result.second ?: "tmux rejected: $command" }
                        return@withTimeout
                    }
                    session.controlReplySignal.receive()
                }
            }
        } finally {
            synchronized(session.controlReplyLock) {
                session.controlAwaitedOrdinals.remove(target)
                session.controlReplyErrors.remove(target)
            }
        }
    }

    /** Paint a stable pane snapshot: tmux buffers pane output between pause and continue. */
    private suspend fun repaintControlPane(
        shellSession: ShellSession,
        creds: SshCredentials,
        pane: String,
        expectedTransport: TerminalSession,
    ) {
        awaitControlReply(shellSession, TmuxControlCommands.refreshClientSize(shellSession.termCols, shellSession.termRows))
        awaitControlReply(shellSession, TmuxControlCommands.paneOutputState(pane, "pause"))
        try {
            val screenResult = sshTransport.exec(creds, RemoteCommands.tmuxCapturePaneScreenCommand(pane))
            check(!screenResult.startsWith("SSH Error:")) { screenResult }
            val cursorResult = sshTransport.exec(creds, RemoteCommands.tmuxPaneCursorQuery(pane))
            check(!cursorResult.startsWith("SSH Error:")) { cursorResult }
            currentCoroutineContext().ensureActive()
            check(!shellSession.userClosed && shellSession.session === expectedTransport) {
                "terminal transport changed during control repaint"
            }
            val cursor = cursorResult.trim().split(' ')
            val cx = cursor.getOrNull(0)?.toIntOrNull() ?: 0
            val cy = cursor.getOrNull(1)?.toIntOrNull() ?: 0
            val repaint = "\u001B[r\u001B[0m\u001B[2J\u001B[H" +
                screenResult.trimEnd('\n').replace("\n", "\r\n") +
                "\u001B[${cy + 1};${cx + 1}H\u001B[0m"
            synchronized(shellSession.emulator) { shellSession.emulator.feed(repaint.toByteArray()) }
            TerminalSessionManager.publishTerminalSnapshot(shellSession)
        } finally {
            // Resume buffered output even if capture/paint failed; never strand the remote pane.
            val resumed = withContext(NonCancellable) {
                runCatching {
                    awaitControlReply(shellSession, TmuxControlCommands.paneOutputState(pane, "continue"))
                }
            }
            check(resumed.isSuccess) { "tmux pane output could not be resumed: ${resumed.exceptionOrNull()?.message}" }
        }
    }

    private fun flushPendingControlInput(shellSession: ShellSession, pane: String) {
        synchronized(shellSession.pendingControlInput) {
            val wireBatch = ArrayList<ByteArray>()
            for (pending in shellSession.pendingControlInput) {
                for (command in TmuxControlCommands.sendKeysHex(pane, pending)) {
                    wireBatch.add((command + "\n").toByteArray())
                }
            }
            check(enqueueControlCommandBatch(shellSession, wireBatch) != null) {
                "terminal input queue filled while control mode was initialising"
            }
            shellSession.pendingControlInput.clear()
            shellSession.pendingControlInputBytes = 0
            shellSession.controlReady = true
        }
    }

    /** Re-resolve and repaint after tmux reports a window/active-pane transition. */
    private fun refreshControlActivePane(shellSession: ShellSession) {
        if (!shellSession.controlMode || shellSession.userClosed) return
        if (shellSession.controlPaneRefreshJob?.isActive == true || !shellSession.controlReady) return
        val creds = shellSession.creds ?: return
        val expectedTransport = shellSession.session
        shellSession.controlReady = false
        shellSession.controlPaneRefreshJob = TerminalSessionManager.scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val revision = shellSession.controlPaneChangeRevision.get()
                    val out = sshTransport.exec(creds, RemoteCommands.tmuxActivePaneQuery(shellSession.tmuxName)).trim()
                    check(Regex("%\\d+").matches(out)) { "tmux active pane is unavailable" }
                    ensureActive()
                    check(shellSession.session === expectedTransport && !shellSession.userClosed)
                    shellSession.activePaneId = out
                    repaintControlPane(shellSession, creds, out, expectedTransport)
                    ensureActive()
                    check(shellSession.session === expectedTransport && shellSession.activePaneId == out)
                    if (shellSession.controlPaneChangeRevision.get() != revision) continue
                    flushPendingControlInput(shellSession, out)
                    if (shellSession.controlPaneChangeRevision.get() == revision) {
                        shellSession.scrollbackDirty = true
                        break
                    }
                    shellSession.controlReady = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (shellSession.session === expectedTransport && !shellSession.userClosed) {
                    shellSession.controlInitFailed = true
                    synchronized(shellSession.pendingControlInput) {
                        shellSession.pendingControlInput.clear()
                        shellSession.pendingControlInputBytes = 0
                    }
                    synchronized(shellSession.emulator) {
                        shellSession.emulator.feed(
                            "\r\n\u001B[31m-- tmux changed panes but the new pane could not be loaded; input is disabled. Reconnect to retry. --\u001B[0m\r\n".toByteArray()
                        )
                    }
                    TerminalSessionManager.publishTerminalSnapshot(shellSession)
                    android.util.Log.w("OmniTermTmuxCtl", "active-pane refresh failed: ${e.message}")
                }
            }
        }
    }

    /** Queue wire-ready input without ever blocking Main; memory is bounded per session. */
    private fun enqueueTerminalWireBytes(session: ShellSession, bytes: ByteArray): Boolean {
        return enqueueTerminalWireBatch(session, listOf(bytes))
    }

    /** Reserve and enqueue one logical input atomically: never deliver a truncated paste prefix. */
    private fun enqueueTerminalWireBatch(
        session: ShellSession,
        chunks: List<ByteArray>,
        receipt: CompletableDeferred<TerminalWriteOutcome>? = null,
    ): Boolean {
        val queue = session.terminalInputQueue ?: return false
        return queue.enqueueBatch(chunks, TERMINAL_INPUT_QUEUE_MAX_BYTES, receipt)
    }

    private fun warnTerminalInputOverflow(session: ShellSession, controlInit: Boolean = false) {
        val alreadyWarned = if (controlInit) session.controlInputOverflowWarned else session.terminalInputOverflowWarned
        if (alreadyWarned) return
        if (controlInit) session.controlInputOverflowWarned = true else session.terminalInputOverflowWarned = true
        synchronized(session.emulator) {
            session.emulator.feed(
                "\r\n\u001B[31m-- Input queue is full; excess pasted data was rejected. Wait for the connection to catch up and retry. --\u001B[0m\r\n".toByteArray()
            )
        }
        TerminalSessionManager.publishTerminalSnapshot(session)
    }

    /**
     * Bring a freshly attached CONTROL-MODE session to a usable state. Unlike a regular attach,
     * control mode renders nothing on its own — tmux only streams %output for NEW bytes — so the
     * client must: match the tmux client size to our grid, learn the active pane id (early
     * %output for an unknown pane is dropped; the screen seed below repaints whatever that
     * missed), paint the current screen + cursor, and flush any input the user typed before the
     * pane id was known. Full history is hydrated independently after input is ready, so a slow
     * history capture cannot freeze the terminal. Pane/cursor/screen come over the side
     * exec channel — correlating in-band %begin replies by order is avoidable complexity.
     */
    private fun initControlModeSession(shellSession: ShellSession, creds: SshCredentials) {
        shellSession.controlInitJob?.cancel()
        shellSession.controlReady = false
        shellSession.controlInitFailed = false
        shellSession.controlInputOverflowWarned = false
        shellSession.activePaneId = null
        val expectedTransport = shellSession.session
        val job = TerminalSessionManager.scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                withTimeout(12_000) { shellSession.controlAttached.await() }
                val paneRevisionAtStart = shellSession.controlPaneChangeRevision.get()
                // A BRAND-NEW session is still being created by the bootstrap command in the
                // interactive shell when this runs, so the first pane queries can return empty —
                // poll until tmux is up (~10s budget). Without the retry, activePaneId stayed
                // null forever and every keystroke sat in pendingControlInput: "new sessions
                // don't type, existing ones do".
                var pane: String? = null
                for (attempt in 1..25) {
                    ensureActive()
                    if (shellSession.userClosed || shellSession.session !== expectedTransport) return@launch
                    val out = runCatching {
                        sshTransport.exec(creds, RemoteCommands.tmuxActivePaneQuery(shellSession.tmuxName)).trim()
                    }.getOrDefault("")
                    if (Regex("%\\d+").matches(out)) { pane = out; break }
                    delay(400)
                }
                if (pane == null) {
                    error("tmux pane was not found after 10 seconds")
                }
                shellSession.activePaneId = pane
                repaintControlPane(shellSession, creds, pane, expectedTransport)
                ensureActive()
                check(shellSession.session === expectedTransport && shellSession.activePaneId == pane)
                flushPendingControlInput(shellSession, pane)
                if (shellSession.controlPaneChangeRevision.get() != paneRevisionAtStart) {
                    refreshControlActivePane(shellSession)
                }
                // Rebuild authoritative history even if resize output already added local rows;
                // unlike the old fresh-emulator seed, this cannot skip a nonempty scrollback.
                hydrateTmuxHistory(shellSession)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!shellSession.userClosed && shellSession.session === expectedTransport) {
                    shellSession.controlInitFailed = true
                    synchronized(shellSession.pendingControlInput) {
                        shellSession.pendingControlInput.clear()
                        shellSession.pendingControlInputBytes = 0
                    }
                    val detail = e.message?.removePrefix("SSH Error: ")?.take(160)
                        ?: "unknown initialisation error"
                    synchronized(shellSession.emulator) {
                        shellSession.emulator.feed(
                            "\r\n\u001B[31m-- tmux control mode could not initialise: $detail. Input is disabled; reconnect or turn control mode off. --\u001B[0m\r\n".toByteArray()
                        )
                    }
                    TerminalSessionManager.publishTerminalSnapshot(shellSession)
                    android.util.Log.w("OmniTermTmuxCtl", "control-mode init failed: $detail")
                }
            }
        }
        shellSession.controlInitJob = job
        job.start()
    }

    /**
     * Opens the SSH channel for a terminal connect or resume, showing its phases while
     * [attemptGeneration] is still the current attempt. The caller owns the channel until a
     * registered shell takes it over.
     */
    private suspend fun openTerminalChannel(
        creds: SshCredentials,
        hostName: String,
        attemptGeneration: Long,
        cols: Int,
        rows: Int,
    ): TerminalSession =
        sshTransport.openShell(creds, cols, rows, interactiveAuthFor(hostName)) { phase ->
            viewModelScope.launch(Dispatchers.Main) {
                if (attemptGeneration == terminalConnectGeneration) {
                    val typedPhase = classifySshConnectionPhase(phase, creds.proxyType == "ssh")
                    terminalConnectionPhase = typedPhase.label
                    _terminalConnectionState.value = TerminalConnectionState.Connecting(typedPhase)
                }
            }
        }

    /** The shell for a just-opened [channel], keeping what auto-reconnect needs to reopen it without the UI. */
    private suspend fun newShellSession(
        srv: ServerEntity,
        creds: SshCredentials,
        channel: TerminalSession,
        emulator: TerminalEmulator,
        attemptGeneration: Long,
    ): ShellSession {
        currentCoroutineContext().ensureActive()
        check(attemptGeneration == terminalConnectGeneration) { "Connection attempt was superseded" }
        val shellSession = ShellSession(srv.id, srv.name, channel, emulator)
        shellSession.creds = creds
        shellSession.matchGridTo(emulator)
        return shellSession
    }

    /** Shows a registered shell in the split pane or tab its attempt was started from. */
    private suspend fun showConnectedShell(shellSession: ShellSession, attemptGeneration: Long, targetMultiSshPane: Int?) =
        withContext(Dispatchers.Main) {
            check(attemptGeneration == terminalConnectGeneration) { "Connection attempt was superseded" }
            if (activeSshTab == 1 && targetMultiSshPane != null) {
                if (targetMultiSshPane == 1) multiSshSessionId1 = shellSession.id
                else multiSshSessionId2 = shellSession.id
            } else {
                currentSessionId = shellSession.id
            }
            _terminalConnectionState.value = TerminalConnectionState.Connected(shellSession.id)
        }

    fun resumePersistentSession(serverId: Int, tmuxName: String) {
        terminalTmuxRetry = HostTmuxSession(serverId, tmuxName)
        val existingSession = activeSessions.find { it.persistent && it.serverId == serverId && it.tmuxName == tmuxName }
        if (existingSession != null) {
            if (isMultiSsh) {
                assignMultiSshPane(multiSshFocusedPane, existingSession.id)
                validateExistingTmuxSession(existingSession)
            } else attachSession(existingSession.id)
            return
        }
        val sessionEntity = restorablePersistentSessions.find { it.serverId == serverId && it.tmuxName == tmuxName }
        if (sessionEntity == null) {
            setConnectError(serverId, "This tmux recovery entry is no longer available. Select another session or connect to the host.")
            return
        }
        val srv = servers.value.find { it.id == sessionEntity.serverId }
        if (srv == null) {
            setConnectError(null,
                "The saved host for this tmux session is unavailable. The recovery entry was kept.",
            )
            terminalConnectionFailure = SshConnectionFailure.HostNotFound
            _terminalConnectionState.value = TerminalConnectionState.Failed(SshConnectionFailure.HostNotFound)
            return
        }

        if (isTerminalConnecting) return
        // The user is resuming it: a host key they turned down earlier is asked about again, with
        // its fingerprint, as a new connection asks (security fix, 2026-11-22).
        allowHostKeyPromptAgain(srv)
        val targetMultiSshPane = multiSshFocusedPane.takeIf { activeSshTab == 1 }
        isTerminalConnecting = true
        setConnectError(srv.id, null)
        terminalConnectionFailure = null
        terminalConnectionPhase = "Connecting…"
        _terminalConnectionState.value = TerminalConnectionState.Connecting(SshConnectionPhase.Connecting)
        val attemptGeneration = ++terminalConnectGeneration

        val revisionAtStart = sshRevision(srv.id)
        terminalConnectJob = viewModelScope.launch {
            var openedSession: TerminalSession? = null
            var registeredSession: ShellSession? = null
            var setupComplete = false
            try {
                val creds = buildCredentials(srv)
                sshTransport.signIn(creds, interactiveAuthFor(srv.name))?.let { throw IllegalStateException(it) }
                val presenceReply = sshTransport.exec(creds, RemoteCommands.tmuxHasSessionCommand(tmuxName)).trim()
                if (presenceReply.startsWith("SSH Error")) throw IllegalStateException(presenceReply)
                when (parseRemoteTmuxSessionPresence(presenceReply)) {
                    false -> {
                        invalidateCurrentHealth(srv.id, "The tmux session no longer exists. Waiting for current host metrics.")
                        markServerReachableAfterSsh(srv)
                        forgetPersistentSession(srv.id, tmuxName)
                        isTerminalConnecting = false
                        val failure = SshConnectionFailure.Dropped
                        terminalConnectionFailure = failure
                        setConnectError(srv.id,
                            "Connected to ${srv.name}, but tmux confirmed that \"$tmuxName\" no longer exists. " +
                                "Its recovery entry was removed; no empty replacement was created.",
                        )
                        _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                        return@launch
                    }
                    null -> {
                        invalidateCurrentHealth(srv.id, "Could not verify the saved tmux session. Retry when the host is available.")
                        isTerminalConnecting = false
                        val failure = SshConnectionFailure.NetworkUnreachable
                        terminalConnectionFailure = failure
                        setConnectError(srv.id,
                            "The saved tmux session could not be verified because the server is unavailable. " +
                                "Its recovery entry was kept; retry when the connection is available.",
                        )
                        _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                        return@launch
                    }
                    true -> Unit
                }
                val emulator = TerminalEmulator(termCols, termRows, scrollbackLimit = terminalScrollbackLimit)
                val session = openTerminalChannel(creds, srv.name, attemptGeneration, emulator.cols, emulator.rows)
                openedSession = session
                val shellSession = newShellSession(srv, creds, session, emulator, attemptGeneration)
                shellSession.persistent = true
                shellSession.tmuxName = tmuxName
                shellSession.adopted = sessionEntity.adopted
                // The mode it was started in; one saved before that was recorded takes its host's.
                shellSession.controlMode = sessionEntity.controlMode ?: tmuxControlModeFor(srv)
                // Age the resumed shell from when the tmux session was first created, not from
                // this re-attach — the remote session (and whatever runs in it) is that old.
                shellSession.startedAtMs = sessionEntity.createdAt
                emulator.setCaptureAlternateScreenScrollback(!shellSession.controlMode)
                if (shellSession.controlMode) {
                    session.write(
                        typedLine(srv, RemoteCommands.tmuxControlAttachCommand(tmuxName, terminalScrollbackLimit, shellSession.adopted)).toByteArray(),
                    )
                } else {
                    // A regular tmux client paints its own screen on attach. Do not block an
                    // already-open SSH channel on optional side-channel screen/cursor captures:
                    // each could wait for the command timeout while the UI said Opening channel.
                    // History hydration below preserves the live screen and runs independently.
                    session.write(typedLine(srv, RemoteCommands.tmuxAttachCommand(tmuxName, terminalScrollbackLimit, shellSession.adopted)).toByteArray())
                }
                check(!session.closed.value) { "SSH channel closed while attaching tmux" }

                activeSessions.add(shellSession)
                registeredSession = shellSession
                openedSession = null
                showConnectedShell(shellSession, attemptGeneration, targetMultiSshPane)
                wireSessionIo(shellSession)
                if (shellSession.controlMode) {
                    initControlModeSession(shellSession, creds)
                } else {
                    // A regular tmux client owns the outer alternate screen, but hydration only
                    // adopts scrollback. Control mode keeps the stricter inner-TUI guard.
                    hydrateTmuxHistory(shellSession, allowAlternateScreen = true)
                }
                setupComplete = true
                // The way this connection went, for the tunnel badge while it stays connected.
                shellSession.routeTunnelId = creds.tunnelId
                markServerReachableAfterSsh(srv)
                noteSuccessfulSshSession()
                TerminalSessionManager.updateKeepaliveCount()
                startKeepAliveService()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attemptGeneration == terminalConnectGeneration) {
                    invalidateCurrentHealth(srv.id, "Connection failed. Retry when the host is available.")
                    if (sshFailureProvesEndpointUnreachable(classifySshConnectionFailure(e.message.orEmpty()))) {
                        markServerOfflineAfterProbe(srv, revisionAtStart)
                    }
                    val msg = e.message ?: "Connection failed."
                    if (msg.contains("reject HostKey", ignoreCase = true) ||
                        msg.contains("HostKey has been changed", ignoreCase = true)) {
                        val failure = SshConnectionFailure.HostKeyVerification
                        terminalConnectionFailure = failure
                        setConnectError(srv.id,
                            failure.userMessage + " The saved tmux recovery entry was kept.",
                        )
                        _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                        // Only a pinned key that no longer matches has changed; "reject HostKey" is
                        // a first key the user turned down, which "Remove & reconnect" would misname.
                        if (msg.contains("HostKey has been changed", ignoreCase = true)) hostKeyChangedServer = srv
                    } else {
                        val failure = classifySshConnectionFailure(msg)
                        terminalConnectionFailure = failure
                        setConnectError(srv.id,
                            failure.userMessage + " The saved tmux recovery entry was kept.",
                        )
                        _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                    }
                }
            } finally {
                if (!setupComplete) {
                    registeredSession?.let { cleanupSession(it) }
                    openedSession?.close()
                }
                if (attemptGeneration == terminalConnectGeneration) {
                    isTerminalConnecting = false
                    terminalConnectJob = null
                    terminalConnectionPhase = "Connecting…"
                }
            }
        }
    }

    /**
     * Wire a [ShellSession]'s live [session] to the keystroke channel and output stream. On an
     * unexpected output-stream end (network drop, not a clean shell exit or user disconnect), kick
     * off [reconnectSession] instead of tearing the session down — the emulator/scrollback is kept
     * so the reconnected shell continues in place. Called on first connect and after each reconnect.
     */
    private fun wireSessionIo(shellSession: ShellSession) {
        val session = shellSession.session
        val emulator = shellSession.emulator

        shellSession.terminalInputJob?.cancel()
        shellSession.terminalInputQueue?.close()

        // Serialize keystrokes through a single bounded channel so writes never reorder and a large
        // paste cannot grow memory without backpressure. Recreated per (re)connect so it always
        // targets the current live channel.
        val inputQueue = TerminalInputQueue()
        shellSession.terminalInputQueue = inputQueue
        shellSession.terminalInputOverflowWarned = false
        if (shellSession.controlMode) {
            shellSession.controlReplySignal.close()
            shellSession.controlReplySignal = Channel(Channel.CONFLATED)
            shellSession.controlAttached = CompletableDeferred()
            synchronized(shellSession.controlReplyLock) {
                shellSession.controlRepliesSeen = 0
                shellSession.controlReplyBaseline = 0
                shellSession.controlCommandsEnqueued = 0
                shellSession.controlReplyErrors.clear()
                shellSession.controlAwaitedOrdinals.clear()
            }
            shellSession.controlExitSeen = false
            shellSession.controlExitReason = null
        }
        shellSession.terminalInputJob = TerminalSessionManager.scope.launch(Dispatchers.IO) {
            try {
                for (bytes in inputQueue.channel) {
                    if (!inputQueue.beginWrite(bytes)) break
                    try {
                        session.write(bytes)
                        inputQueue.finishWrite(bytes, TerminalWriteOutcome.ACCEPTED)
                    } catch (error: Exception) {
                        inputQueue.finishWrite(bytes, TerminalWriteOutcome.UNCERTAIN)
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        // Output EOF can lag a failed socket write. Stop accepting input immediately
                        // and close the channel so the output owner takes the normal visible reconnect
                        // path instead of silently dropping every subsequent key.
                        withContext(Dispatchers.Main) {
                            if (shellSession.session !== session || shellSession.userClosed) return@withContext
                            shellSession.disconnectError =
                                "Could not send terminal input: ${error.message ?: "connection lost"}"
                            shellSession.isConnected = false
                            TerminalSessionManager.updateKeepaliveCount()
                        }
                        // This worker belongs to one transport generation. A cancelled/late write
                        // from the previous channel must never close its successful replacement.
                        runCatching { session.close() }
                        break
                    }
                }
            } finally {
                inputQueue.workerFinished()
            }
        }

        shellSession.terminalOutputJob = TerminalSessionManager.scope.launch(Dispatchers.Default) {
            var cleanExit = false
            // A child of this job: it ends with the output it shows.
            val publisher = TerminalSnapshotPublisher(this) {
                TerminalSessionManager.publishTerminalSnapshot(shellSession)
            }
            try {
                // Control mode: the channel carries the tmux control protocol, not rendered ANSI.
                // Only the active pane's %output bytes reach the emulator; command replies and
                // notifications are protocol metadata. Recreated per (re)connect like the input
                // channel, so a reconnect never resumes half a protocol line.
                val controlParser = if (shellSession.controlMode) TmuxControlParser() else null
                session.output.collect { bytes ->
                    if (bytes.isNotEmpty()) noteFreshSshEvidence(shellSession.serverId)
                    if (controlParser != null) {
                        var fed = false
                        for (event in controlParser.feed(bytes)) when (event) {
                            is TmuxControlEvent.Output ->
                                if (event.paneId == shellSession.activePaneId) {
                                    // tmux answers its panes' queries itself; a reply here would
                                    // reach tmux as a control command.
                                    synchronized(emulator) { emulator.feed(event.data); emulator.takeReplies() }
                                    fed = true
                                }
                            is TmuxControlEvent.Reply -> {
                                synchronized(shellSession.controlReplyLock) {
                                    shellSession.controlRepliesSeen++
                                    if (event.isError && shellSession.controlRepliesSeen in shellSession.controlAwaitedOrdinals) {
                                        shellSession.controlReplyErrors[shellSession.controlRepliesSeen] =
                                            event.body.ifBlank { "tmux command failed" }
                                    }
                                }
                                shellSession.controlReplySignal.trySend(Unit)
                                if (event.isError) android.util.Log.w("OmniTermTmuxCtl", "tmux error: ${event.body}")
                            }
                            is TmuxControlEvent.SessionChanged -> {
                                val firstAttach = !shellSession.controlAttached.isCompleted
                                if (firstAttach) {
                                    synchronized(shellSession.controlReplyLock) {
                                        shellSession.controlReplyBaseline = shellSession.controlRepliesSeen
                                    }
                                    shellSession.controlAttached.complete(Unit)
                                } else {
                                    shellSession.controlPaneChangeRevision.incrementAndGet()
                                    refreshControlActivePane(shellSession)
                                }
                            }
                            is TmuxControlEvent.Notification -> {
                                if (event.line.startsWith("%window-pane-changed ") ||
                                    event.line.startsWith("%session-window-changed ") ||
                                    event.line.startsWith("%client-session-changed ") ||
                                    event.line.startsWith("%window-close ") ||
                                    event.line.startsWith("%window-add ")
                                ) {
                                    shellSession.controlPaneChangeRevision.incrementAndGet()
                                    refreshControlActivePane(shellSession)
                                }
                            }
                            is TmuxControlEvent.Exit -> {
                                shellSession.controlExitSeen = true
                                shellSession.controlExitReason = event.reason
                            }
                        }
                        // No scrollbackDirty here: control mode streams every byte, so the
                        // capture-pane re-sync is only needed after a reconnect (set there).
                        if (!fed) return@collect
                    } else {
                        synchronized(emulator) { emulator.feed(bytes); emulator.takeReplies() }
                            ?.let { inputQueue.enqueueBatch(listOf(it), TERMINAL_INPUT_QUEUE_MAX_BYTES) }
                        if (shellSession.persistent) shellSession.scrollbackDirty = true
                    }
                    publisher.markDirty()
                }
                synchronized(emulator) { emulator.finishInput() }
                publisher.stop()
                TerminalSessionManager.publishTerminalSnapshot(shellSession)
                // remoteExited is the authoritative "the user ended the shell/tmux" signal (genuine
                // remote channel-EOF). It's only ever true for a deliberate exit, never a socket drop.
                cleanExit = session.remoteExited.value || isCleanShellExit(session.exitStatus.value)
                if (shellSession.controlMode && shellSession.persistent && shellSession.controlExitSeen) {
                    // A control client may exit/detach while its tmux session remains healthy. Only
                    // forget recovery metadata when the server confirms the session itself is gone.
                    cleanExit = when (shellSession.creds?.let { remoteTmuxSessionExists(it, shellSession.tmuxName) }) {
                        false -> true
                        true, null -> false
                    }
                }
                android.util.Log.i(
                    "OmniTermSession",
                    "output flow completed normally: remoteExited=${session.remoteExited.value} " +
                        "exitStatus=${session.exitStatus.value} cleanExit=$cleanExit " +
                        "persistent=${shellSession.persistent} userClosed=${shellSession.userClosed}"
                )
            } catch (e: Exception) {
                publisher.stop()
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Show what arrived before the connection broke.
                TerminalSessionManager.publishTerminalSnapshot(shellSession)
                // Non-cancellation: connection lost unexpectedly → fall through to reconnect.
                cleanExit = session.remoteExited.value
                android.util.Log.i(
                    "OmniTermSession",
                    "output flow ended with exception: ${e.javaClass.simpleName}: ${e.message} " +
                        "remoteExited=${runCatching { session.remoteExited.value }.getOrNull()} " +
                        "exitStatus=${runCatching { session.exitStatus.value }.getOrNull()}"
                )
            }

            // Teardown vs. reconnect decision, driven by cleanExit (= remoteExited: a genuine remote
            // channel-EOF). remoteExited is true ONLY for a deliberate exit and NEVER for a socket
            // death, so it cleanly separates the two cases:
            //
            //   • cleanExit (remote `exit`): end the session, keeping its terminal and scrollback on
            //     screen until the user dismisses it. For a persistent session this means the user
            //     fully exited tmux (inner shell → `exec tmux attach` → login shell all ended), so the
            //     tmux server is gone — do NOT reconnect, or it loops into a fresh session.
            //   • not cleanExit + creds + not user-closed (a drop): auto-reconnect (re-attaching tmux
            //     for a persistent session).
            //   • user-initiated close: tear down.
            val isUserClose = shellSession.userClosed
            val hasCreds = shellSession.creds != null
            val shouldReconnect = !isUserClose && hasCreds && !cleanExit
            val shouldTearDown = !shouldReconnect && (cleanExit || isUserClose)
            android.util.Log.i(
                "OmniTermSession",
                "teardown decision: cleanExit=$cleanExit shouldReconnect=$shouldReconnect " +
                    "shouldTearDown=$shouldTearDown creds=$hasCreds persistent=${shellSession.persistent} " +
                    "userClosed=$isUserClose"
            )
            withContext(Dispatchers.Main) {
                shellSession.isConnected = false
                TerminalSessionManager.updateKeepaliveCount()
                if (shellSession.tmuxSessionMissing) return@withContext
                if (shouldReconnect && !autoRefreshOn(shellSession.serverId)) {
                    // Auto refresh off: the terminal stays as it is, with Reconnect, until the user taps it.
                    rememberRestorablePersistentSession(shellSession)
                    shellSession.disconnectError = getApplication<Application>().getString(R.string.connection_lost_auto_refresh_off)
                } else if (shouldReconnect) {
                    invalidateCurrentHealth(shellSession.serverId, "Connection lost. Waiting for current metrics.")
                    rememberRestorablePersistentSession(shellSession)
                    reconnectSession(shellSession)
                } else if (shouldTearDown) {
                    if (shellSession.persistent) {
                        forgetPersistentSession(shellSession.serverId, shellSession.tmuxName)
                    }
                    if (isUserClose) {
                        cleanupSession(shellSession)
                    } else {
                        // A Telnet or serial session says why it ended instead of an exit status.
                        (session as? ByteStreamTerminalSession)?.endedBecause?.let { shellSession.endedBecause = it }
                        TerminalSessionManager.endSessionKeepingScrollback(shellSession, session.exitStatus.value ?: 0)
                    }
                } else {
                    // Reached only when the session has no credentials, so it can neither
                    // auto-reconnect nor be retried by hand — retrySession() goes through
                    // reconnectSession(), which bails immediately on null creds. Keeping it would
                    // park a permanently dead entry in the session list that the user cannot act on
                    // or dismiss, so tear it down instead of stranding it.
                    shellSession.disconnectError = "Connection lost."
                    rememberRestorablePersistentSession(shellSession)
                    cleanupSession(shellSession)
                }
            }
        }
    }

    private val persistentSessionMutationMutex = Mutex()

    private suspend fun rememberRestorablePersistentSession(shellSession: ShellSession) {
        rememberRestorablePersistentSessions(listOf(shellSession))
    }

    private suspend fun rememberRestorablePersistentSessions(sessions: List<ShellSession>) {
        val persistent = sessions.filter { it.persistent && !it.tmuxSessionMissing }
        if (persistent.isEmpty()) return
        persistentSessionMutationMutex.withLock {
            val eligible = persistent.filter { !it.tmuxSessionMissing }
            if (eligible.isEmpty()) return@withLock
            // Commit every pane together. A failed later write must not partially update recovery
            // state, and no session is closed until this transaction has actually committed.
            val saved = repository.inTransaction {
                val known = repository.getPersistentSessions().associateBy { HostTmuxSession(it.serverId, it.tmuxName) }
                eligible.forEach { shellSession ->
                    repository.upsertPersistentSession(PersistentSessionEntity(
                        shellSession.tmuxName,
                        shellSession.serverId,
                        shellSession.serverName,
                        createdAt = known[HostTmuxSession(shellSession.serverId, shellSession.tmuxName)]?.createdAt
                            ?: shellSession.startedAtMs,
                        backgroundedAt = System.currentTimeMillis(),
                        adopted = shellSession.adopted,
                        controlMode = shellSession.controlMode,
                    ))
                }
                repository.getPersistentSessions()
            }
            restorablePersistentSessions = saved
        }
    }

    private fun nextTmuxSessionName(): String {
        val existingNames = buildSet {
            activeSessions.forEach { add(it.tmuxName) }
            restorablePersistentSessions.forEach { add(it.tmuxName) }
        }
        return generateUniqueTmuxSessionName(existingNames)
    }

    private suspend fun forgetPersistentSession(serverId: Int, tmuxName: String) {
        persistentSessionMutationMutex.withLock {
            repository.deletePersistentSession(serverId, tmuxName)
            restorablePersistentSessions =
                restorablePersistentSessions.filterNot { it.serverId == serverId && it.tmuxName == tmuxName }
        }
    }

    /** The saved tmux session whose Remove dialog is open. */
    var savedSessionPendingRemoval by mutableStateOf<PersistentSessionEntity?>(null)
        private set

    /** Why ending it on the server failed; the dialog shows this and still offers Forget. */
    var savedSessionRemovalError by mutableStateOf<String?>(null)
        private set

    var isEndingSavedSession by mutableStateOf(false)
        private set

    fun requestRemoveSavedSession(serverId: Int, tmuxName: String) {
        savedSessionPendingRemoval =
            restorablePersistentSessions.find { it.serverId == serverId && it.tmuxName == tmuxName } ?: return
        savedSessionRemovalError = null
    }

    fun cancelSavedSessionRemoval() {
        if (isEndingSavedSession) return
        savedSessionPendingRemoval = null
        savedSessionRemovalError = null
    }

    /**
     * Removes a saved session from this device only. The tmux session, if its server still has
     * it, keeps running. This is the way out for a host that no longer answers: without it, the
     * entry waited for a server that would never confirm the session gone.
     */
    fun forgetSavedSession(serverId: Int, tmuxName: String) {
        if (isEndingSavedSession) return
        savedSessionPendingRemoval = null
        savedSessionRemovalError = null
        viewModelScope.launch { forgetPersistentSession(serverId, tmuxName) }
    }

    /**
     * Ends a saved session on its server, then forgets it. The entry is dropped only once tmux
     * confirms the session is gone; otherwise the dialog stays open with the reason and Forget.
     */
    fun endSavedSession(serverId: Int, tmuxName: String) {
        if (isEndingSavedSession) return
        val saved = restorablePersistentSessions.find { it.serverId == serverId && it.tmuxName == tmuxName } ?: return
        val name = displayTmuxSessionName(tmuxName)
        val srv = servers.value.find { it.id == saved.serverId }
        if (srv == null) {
            savedSessionRemovalError =
                "The host for \"$name\" is no longer saved, so it can't be ended from here. " +
                    "Forget removes it from this device."
            return
        }
        isEndingSavedSession = true
        savedSessionRemovalError = null
        viewModelScope.launch {
            val result = try {
                val creds = buildCredentials(srv)
                withContext(Dispatchers.IO) {
                    endRemoteTmux(
                        kill = { sshTransport.exec(creds, RemoteCommands.tmuxKillCommand(tmuxName)) },
                        stillExists = { remoteTmuxSessionExists(creds, tmuxName) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TmuxEndResult.Unreachable(e.message ?: e.javaClass.simpleName)
            } finally {
                isEndingSavedSession = false
            }
            when (result) {
                TmuxEndResult.Ended -> {
                    forgetPersistentSession(serverId, tmuxName)
                    savedSessionPendingRemoval = null
                }
                is TmuxEndResult.Unreachable -> savedSessionRemovalError =
                    "Couldn't reach ${srv.name} to end \"$name\". It is still saved; Forget removes it " +
                        "from this device only.\n\n${result.reason}"
                TmuxEndResult.NotConfirmed -> savedSessionRemovalError =
                    "${srv.name} answered, but tmux did not confirm that \"$name\" ended. It is still " +
                        "saved; Forget removes it from this device only."
            }
        }
    }

    /** The host whose own tmux sessions the Attach dialog lists, while it is open. */
    var tmuxAttachServer by mutableStateOf<ServerEntity?>(null)
        private set
    var tmuxAttachListing by mutableStateOf(HostTmuxListing())
        private set
    private var tmuxAttachJob: Job? = null

    /** Hosts ⋮ › Attach existing tmux…: lists the tmux sessions running on [srv]. */
    fun openAttachTmux(srv: ServerEntity) {
        tmuxAttachServer = srv
        tmuxAttachListing = HostTmuxListing()
        refreshAttachTmux()
    }

    fun refreshAttachTmux() {
        val srv = tmuxAttachServer ?: return
        tmuxAttachJob?.cancel()
        tmuxAttachListing = tmuxAttachListing.copy(loading = true, error = null)
        tmuxAttachJob = viewModelScope.launch {
            var unsupported: String? = null
            if (!requireUnixShell(srv, "tmux") { unsupported = it }) {
                if (tmuxAttachServer?.id == srv.id) tmuxAttachListing = HostTmuxListing(loading = false, error = unsupported)
                return@launch
            }
            val listing = try {
                val output = withContext(Dispatchers.IO) {
                    sshTransport.exec(buildCredentials(srv), RemoteCommands.TMUX_LIST_SESSIONS)
                }
                if (output.startsWith("SSH Error")) {
                    HostTmuxListing(loading = false, error = output.trim())
                } else {
                    HostTmuxListing(loading = false, sessions = RemoteParsers.parseTmuxSessions(output))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                HostTmuxListing(loading = false, error = e.message ?: e.javaClass.simpleName)
            }
            if (tmuxAttachServer?.id == srv.id) tmuxAttachListing = listing
        }
    }

    fun dismissAttachTmux() {
        tmuxAttachJob?.cancel()
        tmuxAttachServer = null
        tmuxAttachListing = HostTmuxListing()
    }

    /** Whether tmux session [name] on [serverId] is open in a tab here. */
    fun isTmuxSessionOpen(serverId: Int, name: String): Boolean =
        activeSessions.any { it.persistent && it.serverId == serverId && it.tmuxName == name }

    /**
     * Attaches to [session], running on the Attach dialog's host, by its own name: the same as
     * `tmux attach -t name`, so every client shows the same window. One open here already is
     * switched to and one saved here resumes; any other is saved as attached first, keeping the
     * user's options, so it is offered again like OmniTerm's own. Terminate here ends it on the
     * server, as it does any persistent session.
     */
    fun attachHostTmuxSession(session: RemoteTmuxSession) {
        val srv = tmuxAttachServer ?: return
        if (!RemoteCommands.isAttachableTmuxName(session.name)) return
        dismissAttachTmux()
        selectedServerId = srv.id
        viewModelScope.launch { attachTmuxSessionOn(srv, session.name, session.createdAtMs) }
    }

    /** Attaches the tmux session [name] on [srv] by its own name (see [attachHostTmuxSession]). */
    private suspend fun attachTmuxSessionOn(srv: ServerEntity, name: String, createdAtMs: Long) {
        val known = isTmuxSessionOpen(srv.id, name) ||
            restorablePersistentSessions.any { it.serverId == srv.id && it.tmuxName == name }
        if (!known) {
            persistentSessionMutationMutex.withLock {
                repository.upsertPersistentSession(
                    PersistentSessionEntity(
                        tmuxName = name,
                        serverId = srv.id,
                        serverName = srv.name,
                        createdAt = createdAtMs.takeIf { it > 0 } ?: System.currentTimeMillis(),
                        backgroundedAt = System.currentTimeMillis(),
                        adopted = true,
                    ),
                )
                restorablePersistentSessions = repository.getPersistentSessions()
            }
        }
        resumePersistentSession(srv.id, name)
    }

    private suspend fun remoteTmuxSessionExists(creds: SshCredentials, tmuxName: String): Boolean? {
        val out = sshTransport.exec(creds, RemoteCommands.tmuxHasSessionCommand(tmuxName)).trim()
        return parseRemoteTmuxSessionPresence(out)
    }

    /**
     * Auto-reconnect a dropped session with capped exponential backoff. Reopens a shell with the
     * same credentials, re-attaches the per-session tmux (if persistent) so a long-running command
     * resumes, writes a "— reconnected —" marker into the kept scrollback, and re-wires I/O. Gives
     * up after [RECONNECT_MAX_ATTEMPTS], leaving a "Connection lost." session the user can retry.
     */
    /**
     * Credentials a reconnect uses: the host's current settings, so an edit made while the session
     * was connected applies on its next reconnect. Falls back to what it connected with when the
     * host has no saved entry to read.
     */
    private suspend fun reconnectCredentials(shellSession: ShellSession): SshCredentials? =
        repository.getServerById(shellSession.serverId)?.let { runCatching { buildCredentials(it) }.getOrNull() }
            ?: shellSession.creds

    /** [askUser]: the user asked for this reconnect, so the host's sign-in questions may be put to them. */
    private fun reconnectSession(shellSession: ShellSession, askUser: Boolean = false) {
        if (shellSession.tmuxSessionMissing) return
        if (shellSession.reconnectJob?.isActive == true) return
        if (shellSession.creds == null) return
        shellSession.reconnecting = true
        shellSession.disconnectError = null
        TerminalSessionManager.updateKeepaliveCount()
        TerminalSessionManager.startKeepAliveService()
        shellSession.reconnectJob = TerminalSessionManager.scope.launch(Dispatchers.IO) {
            var delayMs = RECONNECT_BASE_DELAY_MS
            // Why the attempts stopped early, when trying again cannot work without the user.
            var stoppedBecause: String? = null
            for (attempt in 1..RECONNECT_MAX_ATTEMPTS) {
                if (shellSession.userClosed) return@launch
                delay(delayMs)
                delayMs = (delayMs * 2).coerceAtMost(RECONNECT_MAX_DELAY_MS)
                val creds = reconnectCredentials(shellSession) ?: return@launch
                val openedCols = shellSession.lastCols
                val openedRows = shellSession.lastRows
                val newSession = try {
                    sshTransport.openShell(
                        creds,
                        openedCols,
                        openedRows,
                        if (askUser) interactiveAuthFor(shellSession.serverName) else null,
                    )
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // Only the user can answer this host's sign-in question (or they declined to).
                    // Each further attempt would be one more failed sign-in in the host's log, and a
                    // dozen of them trip fail2ban, so stop and let Retry ask.
                    when (e.message) {
                        NEEDS_INTERACTIVE_AUTH -> {
                            stoppedBecause = TERMINAL_NEEDS_INTERACTIVE_AUTH
                            break
                        }
                        NEEDS_SECURITY_KEY -> {
                            stoppedBecause = TERMINAL_NEEDS_SECURITY_KEY
                            break
                        }
                        INTERACTIVE_AUTH_CANCELLED -> {
                            stoppedBecause = INTERACTIVE_AUTH_CANCELLED
                            break
                        }
                    }
                    null
                } ?: continue
                var adopted = false
                try {
                    currentCoroutineContext().ensureActive()
                    if (shellSession.userClosed) return@launch
                    if (shellSession.persistent) {
                        val tmuxAvailable = when (remoteTmuxSessionExists(creds, shellSession.tmuxName)) {
                            false -> {
                                withContext(Dispatchers.Main) {
                                    shellSession.reconnecting = false
                                    shellSession.disconnectError =
                                        "Connected to the server, but tmux confirmed that this session no longer exists."
                                    forgetPersistentSession(shellSession.serverId, shellSession.tmuxName)
                                    cleanupSession(shellSession)
                                    setConnectError(shellSession.serverId,
                                        "Connected to the server, but tmux confirmed that this session no longer exists. " +
                                            "Its recovery entry was removed; no empty replacement was created.",
                                    )
                                }
                                return@launch
                            }
                            null -> false
                            true -> true
                        }
                        if (!tmuxAvailable) continue
                    }
                    currentCoroutineContext().ensureActive()
                    if (shellSession.userClosed) return@launch
                    if (shellSession.persistent) {
                        synchronized(shellSession.emulator) {
                            shellSession.emulator.setCaptureAlternateScreenScrollback(!shellSession.controlMode)
                        }
                        val attach = if (shellSession.controlMode) {
                            RemoteCommands.tmuxControlAttachCommand(shellSession.tmuxName, terminalScrollbackLimit, shellSession.adopted)
                        } else {
                            RemoteCommands.tmuxAttachCommand(shellSession.tmuxName, terminalScrollbackLimit, shellSession.adopted)
                        }
                        val typed = repository.getServerById(shellSession.serverId)?.let { typedLine(it, attach) } ?: attach
                        newSession.write(typed.toByteArray())
                        check(!newSession.closed.value) { "SSH channel closed while reattaching tmux" }
                    }
                    currentCoroutineContext().ensureActive()
                    synchronized(shellSession.sessionOwnershipLock) {
                        check(!shellSession.userClosed) { "Session closed while reconnecting" }
                        shellSession.session = newSession
                        shellSession.creds = creds
                        // A reconnect may go another way than the first connection (another network).
                        shellSession.routeTunnelId = creds.tunnelId
                        adopted = true
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    continue
                } finally {
                    if (!adopted) runCatching { newSession.close() }
                }
                try {
                    shellSession.controlInitJob?.cancel()
                    shellSession.controlReady = false
                    shellSession.controlInitFailed = false
                    shellSession.activePaneId = null
                    // Visible marker in the kept scrollback so the user knows the stream resumed.
                    synchronized(shellSession.emulator) {
                        shellSession.emulator.feed("\r\n\u001B[32m-- reconnected --\u001B[0m\r\n".toByteArray())
                    }
                    withContext(Dispatchers.Main) {
                        synchronized(shellSession.sessionOwnershipLock) {
                            check(!shellSession.userClosed && shellSession.session === newSession) {
                                "Session closed while finalising reconnect"
                            }
                            shellSession.isConnected = true
                            shellSession.reconnecting = false
                            shellSession.disconnectError = null
                            TerminalSessionManager.updateKeepaliveCount()
                            TerminalSessionManager.startKeepAliveService()
                        }
                    }
                    // The dropped channel may have made telemetry mark this host offline while the
                    // reconnect loop was running. This newly authenticated channel is stronger and
                    // must restore the visible state immediately.
                    repository.getServerById(shellSession.serverId)?.let {
                        markServerReachableAfterSsh(it)
                    }
                    currentCoroutineContext().ensureActive()
                    // Cleanup and this handoff share the ownership lock. Either cleanup wins and
                    // this check refuses to install jobs, or wiring wins and cleanup subsequently
                    // sees/cancels every newly installed job before closing the adopted session.
                    synchronized(shellSession.sessionOwnershipLock) {
                        check(!shellSession.userClosed && shellSession.session === newSession) {
                            "Session closed before reconnect I/O handoff"
                        }
                        // Clear the reconnect guard before starting output: a replacement that dies
                        // immediately must be able to schedule another reconnect.
                        shellSession.reconnectJob = null
                        wireSessionIo(shellSession)
                        // A resize while this channel was opening went to the dropped one.
                        if (shellSession.lastCols != openedCols || shellSession.lastRows != openedRows) {
                            requestRemoteResize(shellSession, shellSession.lastCols, shellSession.lastRows)
                        }
                        if (shellSession.controlMode) {
                            // Output during the drop never streamed — the one gap control mode has.
                            shellSession.scrollbackDirty = true
                            initControlModeSession(shellSession, creds)
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    runCatching { newSession.close() }
                    throw e
                } catch (_: Exception) {
                    runCatching { newSession.close() }
                    if (shellSession.userClosed) return@launch
                    continue
                }
                return@launch
            }
            // Exhausted attempts, or stopped early.
            withContext(Dispatchers.Main) {
                shellSession.reconnecting = false
                shellSession.disconnectError = stoppedBecause ?: "Connection lost — reconnect failed."
                rememberRestorablePersistentSession(shellSession)
                if (shellSession.persistent) {
                    cleanupSession(shellSession)
                    if (currentSessionId == shellSession.id) currentSessionId = null
                } else {
                    // A non-persistent session that gave up is kept so the user can hit Reconnect,
                    // but it is dead weight until they do — and nothing else ever removes it. Every
                    // Wi-Fi drop or mobile handover left one behind permanently, so the session
                    // list filled up with unusable entries. Bound how many are retained.
                    reapAbandonedSessions(keepMostRecent = MAX_RETAINED_DEAD_SESSIONS)
                    TerminalSessionManager.updateKeepaliveCount()
                    if (TerminalSessionManager.activeKeepaliveSessionsCount == 0) {
                        TerminalSessionManager.stopKeepAliveService()
                    } else {
                        TerminalSessionManager.startKeepAliveService()
                    }
                }
            }
        }
    }

    /**
     * Drop all but the [keepMostRecent] newest sessions that are dead and idle — disconnected, not
     * reconnecting, not user-closed, and not currently shown in the single or split view.
     *
     * Retaining a dropped session so its Reconnect button still works is deliberate, but there was
     * no upper bound on it: nothing removed a session that gave up reconnecting, so they piled up
     * across days of Wi-Fi/mobile handovers until the session picker was mostly corpses. Anything
     * still on screen is never reaped, however old, so this can't pull a terminal out from under
     * the user.
     */
    private fun reapAbandonedSessions(keepMostRecent: Int) {
        val onScreen = setOfNotNull(currentSessionId, multiSshSessionId1, multiSshSessionId2)
        val dead = activeSessions.filter { session ->
            !session.isConnected &&
                !session.reconnecting &&
                session.id !in onScreen
        }
        if (dead.size <= keepMostRecent) return
        dead.sortedByDescending { it.backgroundedAtMs ?: it.startedAtMs }
            .drop(keepMostRecent)
            .forEach { cleanupSession(it) }
    }

    /**
     * Manually retry a dropped session (the UI "Reconnect" button after auto-retry gives up). A shell
     * that exited on the server is not a drop and is never reopened.
     */
    fun retrySession(sessionId: String) {
        val s = activeSessions.find { it.id == sessionId } ?: return
        if (s.isConnected || s.reconnecting || s.endedExitStatus != null) return
        reconnectSession(s, askUser = true)
    }

    // ── tmux (persistent session) install gating ──
    // Hosts whose tmux presence we've confirmed this run, so we only probe once per host.
    private val tmuxVerifiedServerIds = mutableSetOf<Int>()
    /** Non-null ⇒ show the "Install tmux?" dialog for this server (persistent mode, tmux missing). */
    var tmuxInstallPromptServer by mutableStateOf<ServerEntity?>(null)
    /** Streamed output of the tmux install, shown live in the dialog; null when not installing. */
    var tmuxInstallOutput by mutableStateOf<String?>(null)
    var tmuxInstalling by mutableStateOf(false)

    fun dismissTmuxInstallPrompt() {
        tmuxInstallPromptServer = null
        tmuxInstallOutput = null
        tmuxInstalling = false
    }

    /** Connect once without persistence — user declined installing tmux but still wants a shell. */
    fun connectWithoutPersistence() {
        val srv = tmuxInstallPromptServer ?: return
        dismissTmuxInstallPrompt()
        connectTerminal(srv, forceDisablePersistence = true)
    }

    /**
     * Install tmux on the prompted host (with the user's confirmation), streaming progress into the
     * dialog, then mark it verified and connect. Uses the host's sudo password via stdin when set.
     */
    fun installTmuxAndConnect() {
        val srv = tmuxInstallPromptServer ?: return
        if (tmuxInstalling) return
        withSudoAuth(srv) { if (tmuxInstallPromptServer?.id == srv.id) runTmuxInstall(srv) }
    }

    private fun runTmuxInstall(srv: ServerEntity) {
        if (tmuxInstalling) return
        tmuxInstalling = true
        tmuxInstallOutput = ""
        viewModelScope.launch {
            val creds = buildCredentials(srv)
            val stdin = RemoteCommands.sudoStdin(srv.sudoPassword)
            val result = runCatching {
                sshTransport.execStream(creds, RemoteCommands.tmuxInstallCommand(stdin != null), stdin) { chunk ->
                    withContext(Dispatchers.Main) { tmuxInstallOutput = (tmuxInstallOutput ?: "") + chunk }
                }
            }
            tmuxInstalling = false
            val ok = result.getOrNull()?.let { sshTransport.exec(creds, RemoteCommands.TMUX_CHECK).trim().endsWith("yes") } == true
            if (ok) {
                tmuxVerifiedServerIds.add(srv.id)
                dismissTmuxInstallPrompt()
                connectTerminal(srv, forceDisablePersistence = false)
            } else {
                tmuxInstallOutput = (tmuxInstallOutput ?: "") +
                    "\n\nInstall did not complete. You can retry, connect non-resumable, or install tmux manually."
            }
        }
    }

    /** Tell the shell + emulator about the visible grid size (from the UI measurement). */
    fun resizeTerminal(cols: Int, rows: Int) = resizeTerminalFor(currentSession, cols, rows)

    /**
     * Resize a specific session's PTY. Session-parameterized so each split pane can size its own
     * remote terminal independently (a side-by-side pane is narrower than a full-screen one). The
     * grid is tracked per-session on [ShellSession.termCols]/[ShellSession.termRows]; the global
     * termCols/termRows only mirror the single-session (currentSession) path so a freshly opened
     * session still seeds at the last full-screen size.
     */
    fun resizeTerminalFor(session: ShellSession?, cols: Int, rows: Int) {
        if (cols < 1 || rows < 1) return
        val s = session ?: return
        // Compared with the grid the emulator really has, not only the session's note of it: a
        // session that opened while the pane changed size must still take the first measure.
        val sameGrid = synchronized(s.emulator) { cols == s.emulator.cols && rows == s.emulator.rows }
        if (sameGrid && cols == s.termCols && rows == s.termRows) return
        s.termCols = cols; s.termRows = rows
        s.lastCols = cols; s.lastRows = rows
        if (s.id == currentSessionId) { termCols = cols; termRows = rows }
        synchronized(s.emulator) {
            s.emulator.resize(cols, rows)
            s.terminalGeometryGeneration.incrementAndGet()
        }
        TerminalSessionManager.publishTerminalSnapshot(s)
        requestRemoteResize(s, cols, rows)
        // Control clients aren't sized by their PTY — tmux takes the size from refresh-client.
        if (s.controlMode && s.controlReady) sendControlLine(s, TmuxControlCommands.refreshClientSize(cols, rows))
        // Any grid change makes the locally reflowed scrollback diverge from the pane's real
        // history (tmux moves lines between screen and history on its own terms, and streams
        // nothing for it). Re-arm the capture-pane re-sync so the next scroll-up rebuilds from
        // the authoritative history — without this, history looked intact only until the first
        // resize after the post-connect sync (e.g. backgrounding the app bounces the IME and
        // resizes every pane, then scroll-up showed gaps/"disappeared" history).
        if (s.persistent) s.scrollbackDirty = true
    }

    /**
     * Remote resize goes through the session's conflated channel + single consumer so a burst of
     * resizes (layout flip, IME churn) can never land out of order and strand the remote at a stale
     * size (see ShellSession.resizeChannel). `s.session` is read at send time so the consumer follows
     * a reconnect's channel swap, same as the input job.
     */
    private fun requestRemoteResize(s: ShellSession, cols: Int, rows: Int) {
        s.resizeChannel.trySend(cols to rows)
        if (s.resizeJob?.isActive != true) {
            s.resizeJob = TerminalSessionManager.scope.launchTerminalResizeConsumer(s.resizeChannel) { c, r ->
                s.session.resize(c, r)
            }
        }
    }

    fun updateTerminalViewport(firstRow: Int, rowCount: Int, followTail: Boolean) =
        updateTerminalViewportFor(currentSession, firstRow, rowCount, followTail)

    fun updateTerminalViewportFor(session: ShellSession?, firstRow: Int, rowCount: Int, followTail: Boolean) {
        val s = session ?: return
        val next = TerminalViewport(firstRow.coerceAtLeast(0), rowCount.coerceIn(1, 300), followTail)
        if (s.viewport.getAndSet(next) != next) TerminalSessionManager.publishTerminalSnapshot(s)
    }

    fun terminalBufferText(full: Boolean, firstRow: Int = 0, rowCount: Int = Int.MAX_VALUE): String =
        terminalBufferTextFor(currentSession, full, firstRow, rowCount)

    fun terminalBufferTextFor(session: ShellSession?, full: Boolean, firstRow: Int = 0, rowCount: Int = Int.MAX_VALUE): String {
        val s = session ?: return ""
        val scrollbackRows: Int
        val rows = synchronized(s.emulator) {
            scrollbackRows = s.emulator.scrollbackRowCount()
            if (full) s.emulator.snapshot().rows
            else s.emulator.snapshotRange(firstRow, rowCount).rows
        }
        var termRows = rows
        if (full) {
            // tmux (and other full-screen apps we capture scrollback from) often replays the visible
            // pane right after a scroll, so the tail of captured scrollback repeats the head of the
            // live screen verbatim. That overlap is why "Full buffer" showed duplicated content. Drop
            // the longest exact run where scrollback's tail equals the screen's head — a conservative
            // collapse at just the scrollback↔screen boundary, so genuinely repeated output elsewhere
            // in the buffer is left intact.
            termRows = dropBoundaryDuplication(termRows, scrollbackRows) { row ->
                row.spans.joinToString("") { it.text }.trimEnd()
            }
        }
        // Re-join soft-wrapped rows so a long line that only broke at the right edge copies as one
        // logical line instead of picking up a newline per visual row.
        return joinRowsRespectingWraps(termRows)
    }

    /** Every occurrence of [query] in [session]'s scrollback and screen, as they are drawn. */
    fun terminalMatchesFor(session: ShellSession, query: String): List<TerminalMatch> {
        val rows = synchronized(session.emulator) { session.emulator.snapshot().rows }
        return findInTerminal(rows, query)
    }

    fun clearTerminalScrollback() = clearTerminalScrollbackFor(currentSession)

    fun clearTerminalScrollbackFor(session: ShellSession?) {
        val s = session ?: return
        fun clearLocalBuffer() {
            synchronized(s.emulator) {
                s.emulator.clearScrollback()
            }
            s.viewport.updateAndGet { it.copy(firstRow = 0, followTail = true) }
            TerminalSessionManager.publishTerminalSnapshot(s)
        }

        // Clear immediately for a responsive UI and disarm capture-pane re-sync; otherwise a
        // persistent tmux session can restore the just-cleared server history on the next scroll.
        s.scrollbackDirty = false
        clearLocalBuffer()
        if (!s.persistent) return

        viewModelScope.launch {
            s.scrollbackSyncMutex.withLock {
                if (s.controlMode) {
                    val paneId = s.activePaneId ?: return@withLock
                    runCatching { awaitControlReply(s, TmuxControlCommands.clearHistory(paneId)) }
                } else {
                    val creds = s.creds ?: return@withLock
                    withContext(Dispatchers.IO) {
                        sshTransport.exec(creds, RemoteCommands.tmuxClearHistoryCommand(s.tmuxName))
                    }
                }
                // A re-sync already in flight may have adopted history before this clear obtained
                // the mutex. Clear locally once more after the authoritative tmux operation.
                clearLocalBuffer()
            }
        }
    }

    /** The only fan-out point: interactive keys/paste only, never protocol or unattended input. */
    private fun sendBytes(
        bytes: ByteArray,
        paste: Boolean = false,
        target: TerminalPasteTarget? = null,
        characters: Int = 0,
        navigationOnly: Boolean = false,
    ) {
        if (isAppLocked) return
        val focused = focusedTerminalSession ?: return
        val receivers = if (navigationOnly) listOf(focused)
            else terminalTyping.receivers(focused, activeSessions.toList())
        if (target != null) {
            val captured = target.receivers.orEmpty()
            val rejection = target.rejection(focused, terminalReadOnly)
                ?: if (target.typingRevision != terminalTyping.revision || captured.map { it.shell } != receivers)
                    "Typing receivers changed. Paste skipped; check the terminals and paste again." else null
                ?: captured.firstNotNullOfOrNull { it.rejection(it.shell, it.shell.inputLocked) }
            if (rejection != null) {
                focused.pasteFeedback = TerminalPasteFeedback(rejection)
                return
            }
        }
        receivers.forEach { receiver ->
            val payload = if (paste) {
                val bracketed = synchronized(receiver.emulator) { receiver.emulator.bracketedPasteMode }
                bracketedPastePayload(bytes.decodeToString(), bracketed).toByteArray()
            } else bytes
            sendBytesTo(receiver, payload, target?.receivers?.first { it.shell === receiver }, characters)
        }
    }

    /**
     * Write to a specific session's bounded input channel. Large payloads are chunked and sent with
     * blocking backpressure so ordering is preserved without an unbounded in-memory queue. Avoid
     * coroutine fallbacks here; they can reorder paste/key bytes. Used by per-pane scroll/jump in
     * split mode so a gesture on one pane reaches THAT pane's remote, not whichever pane currently
     * has keyboard focus.
     */
    private fun sendBytesTo(
        session: ShellSession?, bytes: ByteArray,
        pasteTarget: TerminalPasteTarget? = null, characters: Int = 0,
    ) {
        val s = session ?: return
        if (pasteTarget != null) {
            sendConfirmedPasteTo(bytes, pasteTarget, characters)
            return
        }
        if (s.controlMode) {
            // Control mode: keystrokes become `send-keys -H` command lines (already chunked by
            // the encoder). Input typed before the active pane is known is queued and flushed by
            // the control-mode init — sending it raw would execute as tmux commands.
            var pane: String? = null
            var queuedDuringInit = false
            var overflowed = false
            synchronized(s.pendingControlInput) {
                if (!s.controlReady) {
                    queuedDuringInit = true
                    if (!s.controlInitFailed && s.pendingControlInputBytes + bytes.size <= CONTROL_PENDING_INPUT_MAX_BYTES) {
                        s.pendingControlInput.add(bytes)
                        s.pendingControlInputBytes += bytes.size
                    } else if (!s.controlInitFailed) {
                        overflowed = true
                    }
                } else {
                    pane = s.activePaneId
                }
            }
            if (overflowed) warnTerminalInputOverflow(s, controlInit = true)
            if (queuedDuringInit) return
            val targetPane = pane ?: return
            val batch = TmuxControlCommands.sendKeysHex(targetPane, bytes)
                .map { (it + "\n").toByteArray() }
            if (enqueueControlCommandBatch(s, batch) == null) {
                warnTerminalInputOverflow(s)
            }
            return
        }
        if (bytes.size <= TERMINAL_INPUT_CHUNK_BYTES) {
            if (!enqueueTerminalWireBytes(s, bytes)) warnTerminalInputOverflow(s)
            return
        }
        if (bytes.size > TERMINAL_INPUT_QUEUE_MAX_BYTES) {
            warnTerminalInputOverflow(s)
            return
        }
        val chunks = ArrayList<ByteArray>((bytes.size + TERMINAL_INPUT_CHUNK_BYTES - 1) / TERMINAL_INPUT_CHUNK_BYTES)
        var offset = 0
        while (offset < bytes.size) {
            val end = (offset + TERMINAL_INPUT_CHUNK_BYTES).coerceAtMost(bytes.size)
            chunks.add(bytes.copyOfRange(offset, end))
            offset = end
        }
        if (!enqueueTerminalWireBatch(s, chunks)) warnTerminalInputOverflow(s)
    }

    /** Printable text typed by the user (soft or hardware keyboard). Applies sticky Ctrl/Alt. */
    fun typeText(text: String) {
        if (terminalReadOnly) return
        val session = focusedTerminalSession ?: return
        if (text.isEmpty() || !session.isConnected) return
        // Printable input exits tmux copy-mode, so the pane is back at the live tail — drop the
        // jump-to-bottom flag to match. (Wheel scrolling re-arms it in terminalMouseWheel.)
        if (session.tmuxScrolledBack) session.tmuxScrolledBack = false
        pendingSwipeFlush?.invoke()
        var t = text
        if (isShiftPressed && t.codePointCount(0, t.length) == 1) {
            t = t.uppercase()
        }
        if (isCtrlPressed || isAltPressed) {
            val out = ArrayList<Byte>()
            if (isAltPressed) out.add(0x1B)
            val firstCodePoint = t.codePointAt(0)
            val firstEnd = Character.charCount(firstCodePoint)
            val control = if (isCtrlPressed) TerminalKeyEncoder.controlByte(firstCodePoint) else null
            if (control != null) {
                out.add(control)
                if (firstEnd < t.length) out.addAll(t.substring(firstEnd).toByteArray().toList())
            } else {
                // Ctrl has no portable byte representation for non-ASCII text. Preserve the full
                // scalar instead of splitting a surrogate pair or emitting an arbitrary mask.
                out.addAll(t.toByteArray().toList())
            }
            isCtrlPressed = false
            isAltPressed = false
            isShiftPressed = false
            sendBytes(out.toByteArray())
        } else {
            sendBytes(t.toByteArray())
            isShiftPressed = false
        }
    }

    /**
     * Send a multi-character block as a single ordered write. Sending the whole block at once —
     * rather than one typeText() call per character — keeps the bytes contiguous and avoids any
     * chance of interleaving with other input. Newlines are normalized to CR (0x0D), matching what
     * the Enter key sends, so each line is submitted as the shell expects. Sticky Ctrl/Alt/Shift
     * modifiers are intentionally ignored for bulk paste.
     *
     * The keyboard field calls this only with text that [terminalPasteNeedsConfirmation] already
     * let through; a paste that asks first goes to [pendingTerminalPaste] before it gets here.
     */
    fun pasteText(text: String) {
        if (terminalReadOnly) return
        val session = focusedTerminalSession ?: return
        if (text.isEmpty() || !session.isConnected) return
        if (terminalTyping.enabled && text.any { it == '\n' || it == '\r' }) {
            pendingTerminalPaste = PendingTerminalPaste(text, captureTerminalPasteTarget(session))
            return
        }
        val normalized = text.replace("\r\n", "\n").replace('\n', '\r')
        sendBytes(normalized.toByteArray(), paste = true)
    }

    internal fun captureTerminalPasteTarget(session: ShellSession): TerminalPasteTarget =
        TerminalPasteTarget(
            shell = session,
            typingRevision = terminalTyping.revision,
            receivers = terminalTyping.receivers(session, activeSessions.toList()).map { TerminalPasteTarget(it) },
        )

    internal fun cancelTerminalPaste(target: TerminalPasteTarget) {
        if (target.shell.pasteFeedback?.busy != true) {
            target.shell.pasteFeedback = TerminalPasteFeedback("Paste cancelled. Nothing was sent.")
        }
    }

    /** The confirmation owns both the receiver selection and each connection generation. */
    internal fun pasteText(text: String, target: TerminalPasteTarget, confirmed: Boolean = false) {
        if (!confirmed && terminalPasteNeedsConfirmation(text)) {
            pendingTerminalPaste = PendingTerminalPaste(text, target)
            return
        }
        if (text.isEmpty()) return
        val normalized = text.replace("\r\n", "\n").replace('\n', '\r')
        sendBytes(normalized.toByteArray(), paste = true, target = target,
            characters = text.codePointCount(0, text.length))
    }

    private fun sendConfirmedPasteTo(bytes: ByteArray, target: TerminalPasteTarget, characters: Int) {
        val owner = target.shell
        fun reject(message: String) { owner.pasteFeedback = TerminalPasteFeedback(message) }
        target.rejection(owner, owner.inputLocked)?.let { reject(it); return }
        if (bytes.size > TERMINAL_INPUT_QUEUE_MAX_BYTES) {
            reject("Paste is too large for the input queue. Paste a smaller section and try again.")
            return
        }
        val chunks = if (target.controlMode) {
            TmuxControlCommands.sendKeysHex(requireNotNull(target.paneId), bytes).map { (it + "\n").toByteArray() }
        } else {
            buildList {
                var offset = 0
                while (offset < bytes.size) {
                    val end = (offset + TERMINAL_INPUT_CHUNK_BYTES).coerceAtMost(bytes.size)
                    add(bytes.copyOfRange(offset, end))
                    offset = end
                }
            }
        }
        // tmux hexadecimal commands consume more queue space than their decoded text.
        // An intrinsically oversized batch cannot recover by waiting for the writer.
        if (chunks.sumOf { it.size.toLong() } > TERMINAL_INPUT_QUEUE_MAX_BYTES) {
            reject("Paste is too large for the input queue. Paste a smaller section and try again.")
            return
        }
        // Rendering/encoding must not turn a saved decision into input for a replacement pane.
        target.rejection(owner, owner.inputLocked)?.let { reject(it); return }
        val receipt = CompletableDeferred<TerminalWriteOutcome>()
        val accepted = if (target.controlMode) {
            enqueueControlCommandBatch(owner, chunks, receipt = receipt) != null
        } else enqueueTerminalWireBatch(owner, chunks, receipt)
        if (!accepted) {
            reject("Paste could not be queued. Wait for the connection to catch up, then try again.")
            return
        }
        val progress = TerminalPasteFeedback("Sending text to ${owner.serverName}…", busy = true)
        owner.pasteFeedback = progress
        // The session manager outlives Activity/ViewModel destruction. Cleanup resolves the
        // receipt; completion never re-resolves focus or writes to a new connection.
        TerminalSessionManager.scope.launch(Dispatchers.Main.immediate) {
            val outcome = receipt.await()
            // A later paste owns its own progress; an older receipt must not replace it.
            if (owner.pasteFeedback !== progress) return@launch
            owner.pasteFeedback = when (outcome) {
                TerminalWriteOutcome.ACCEPTED -> {
                    // A short notice, not a dialog: a dialog that opened once the text was already
                    // in the terminal looked like a paste confirmation arriving too late.
                    val app = getApplication<Application>()
                    val sent = app.resources.getQuantityString(R.plurals.terminal_paste_sent, characters, characters)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(app, sent, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    null
                }
                TerminalWriteOutcome.UNCERTAIN -> TerminalPasteFeedback(
                    "Paste was interrupted. Some text may have been sent; check the terminal before retrying.",
                )
            }
        }
    }

    /**
     * Apply an editor-style line edit from the swipe input field: [backspaces] DEL bytes (0x7F) to
     * erase the changed tail, then the [insert] text. Sent as one ordered write and deliberately does
     * NOT trigger pendingSwipeFlush — it IS the field mirroring its own edit, not a shell-owned key.
     */
    fun applyLineEdit(backspaces: Int, insert: String) {
        if (terminalReadOnly) return
        val session = focusedTerminalSession ?: return
        if (!session.isConnected) return
        if (backspaces <= 0 && insert.isEmpty()) return
        val out = ArrayList<Byte>(backspaces + insert.length)
        repeat(backspaces) { out.add(0x7F) }
        out.addAll(insert.toByteArray().toList())
        sendBytes(out.toByteArray())
    }

    fun sendKey(key: TermKey) {
        if (terminalReadOnly && !terminalKeyAllowedInReadOnly(key)) return
        val session = focusedTerminalSession ?: return
        if (!session.isConnected) return
        pendingSwipeFlush?.invoke()
        val app = synchronized(session.emulator) { session.emulator.applicationCursorKeys }
        val seq = TerminalKeyEncoder.encode(
            key = key,
            applicationCursorKeys = app,
            shift = isShiftPressed,
            alt = isAltPressed,
            ctrl = isCtrlPressed,
        )
        sendBytes(seq, navigationOnly = terminalReadOnly)
        isCtrlPressed = false
        isAltPressed = false
        isShiftPressed = false
    }

    /**
     * Touch scrolling should behave like a normal Android scroll view: the content tracks the finger
     * against the local terminal buffer. Forwarding drags into tmux mouse-wheel copy-mode made the
     * direction and bottom state feel inconsistent, so remote mouse-wheel scrolling is reserved for
     * explicit key actions rather than ordinary touch scroll gestures.
     */
    fun terminalScrollForwardsToRemote(): Boolean = false

    fun terminalScrollForwardsToRemoteFor(session: ShellSession?): Boolean = false

    /**
     * Forward a vertical scroll gesture to the remote as SGR (1006) mouse-wheel events. [wheelUp]
     * picks wheel-up (button 64, scroll back into history) vs wheel-down (button 65). [ticks] is how
     * many discrete wheel notches the gesture covered. Coordinates are 1-based; we report the gesture
     * at the top-left cell, which is sufficient for tmux copy-mode scrolling (it scrolls the pane the
     * pointer is over, and a single pane fills the view). No-ops for a non-tmux/disconnected session.
     */
    fun terminalMouseWheel(wheelUp: Boolean, ticks: Int = 1) =
        terminalMouseWheelFor(focusedTerminalSession, wheelUp, ticks)

    fun terminalMouseWheelFor(session: ShellSession?, wheelUp: Boolean, ticks: Int = 1) {
        val s = session ?: return
        if (!s.isConnected || !s.persistent) return
        // A wheel-up scroll puts tmux into copy-mode; remember it so the terminal can show the
        // jump-to-bottom control. Only ARM here, never clear: a wheel-down tick doesn't mean
        // copy-mode exited (tmux only leaves it at the very bottom of history), and drag gestures
        // routinely end with a tiny reversed delta — clearing on wheel-down made the control
        // vanish while the pane was still scrolled back. Cleared by jump-to-tail and typeText.
        if (wheelUp) s.tmuxScrolledBack = true
        val button = if (wheelUp) 64 else 65
        val out = ArrayList<Byte>(ticks.coerceIn(1, 10) * 8)
        // SGR mouse: ESC [ < button ; col ; row M   (M = press; wheel has no release).
        val seq = "[<$button;1;1M".toByteArray()
        repeat(ticks.coerceIn(1, 10)) { seq.forEach { out.add(it) } }
        sendBytesTo(s, out.toByteArray())
    }

    /**
     * True when a full-screen TUI owns [session]'s pane — the touch-scroll routing signal (see
     * [TuiScrollRouter]). Control mode and raw PTY sessions read the emulator's own alternate
     * screen, which is authoritative there. Regular tmux attach can't know locally (the tmux
     * client itself holds the outer alternate screen for the whole session), so it asks the
     * server for the pane's `#{alternate_on}`, cached briefly per session so a gesture costs at
     * most one side-channel query.
     */
    suspend fun isPaneTuiActiveFor(session: ShellSession?): Boolean {
        val s = session ?: return false
        if (!s.isConnected) return false
        if (!s.persistent || s.controlMode) {
            return synchronized(s.emulator) { s.emulator.isAlternateScreenActive() }
        }
        val now = System.currentTimeMillis()
        if (now - s.paneAltCheckedAtMs < PANE_ALT_CACHE_MS) return s.paneAltActive
        val creds = s.creds ?: return false
        val out = withContext(Dispatchers.IO) {
            runCatching { sshTransport.exec(creds, RemoteCommands.tmuxAlternateOnQuery(s.tmuxName)) }.getOrNull()
        }
        val active = out?.trim() == "1"
        s.paneAltActive = active
        s.paneAltCheckedAtMs = System.currentTimeMillis()
        return active
    }

    /** Type [count] PageUp/PageDown presses into [session]'s PTY (tmux forwards them to the app). */
    fun terminalSendPageKeysFor(session: ShellSession?, up: Boolean, count: Int) {
        val s = session ?: return
        if (!s.isConnected || count <= 0) return
        val key = if (up) "\u001B[5~" else "\u001B[6~"
        sendBytesTo(s, key.repeat(count).toByteArray())
    }

    /**
     * True when a tmux (persistent) session has been scrolled up into copy-mode, so the terminal
     * should offer a jump-to-bottom control. Reset on jump-to-bottom or session switch.
     */
    val terminalTmuxScrolledBack: Boolean get() = currentSession?.tmuxScrolledBack == true

    fun clearTerminalTmuxScrolledBack() { currentSession?.tmuxScrolledBack = false }

    /**
     * Return a scrolled-up tmux pane to the live tail by leaving copy-mode. Uses a side exec
     * channel to run `tmux send-keys -X cancel` against the session — NOT a `q` typed into the
     * PTY, which turned into a literal letter q at the prompt whenever the pane had already left
     * copy-mode on its own (tmux exits it when wheel-scrolled back to the bottom). No-op for
     * non-tmux sessions and outside copy-mode.
     */
    fun terminalJumpToLiveTail() = terminalJumpToLiveTailFor(focusedTerminalSession)

    fun terminalJumpToLiveTailFor(session: ShellSession?) {
        val s = session ?: return
        if (!s.isConnected || !s.persistent) return
        s.tmuxScrolledBack = false
        val creds = s.creds
        if (creds != null) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { sshTransport.exec(creds, RemoteCommands.tmuxExitCopyModeCommand(s.tmuxName)) }
            }
        } else {
            // No stored credentials for a side channel (shouldn't happen for persistent sessions):
            // fall back to the in-band copy-mode cancel key.
            sendBytesTo(s, "q".toByteArray())
        }
    }

    /** Keep a live SSH channel running, but remove it from the visible terminal pane. */
    fun sendSessionToBackground(sessionId: String) {
        val s = activeSessions.find { it.id == sessionId } ?: return
        if (isMultiSsh) clearMultiSshRefsFor(s.id)
        if (currentSessionId == s.id) currentSessionId = null
        s.backgroundedAtMs = System.currentTimeMillis()
        // Stay on Shell — ShellScreen shows SessionPicker when currentSession==null && activeSessions.isNotEmpty()
        // Always start the service so per-session notifications with Disconnect buttons appear
        val connected = activeSessions.filter { it.isConnected }
        if (connected.isNotEmpty()) {
            val context = getApplication<android.app.Application>()
            val svcIntent = android.content.Intent(context, com.jetsetslow.omniterm.SessionService::class.java).apply {
                action = com.jetsetslow.omniterm.SessionService.ACTION_UPDATE_SESSIONS
                putStringArrayListExtra(com.jetsetslow.omniterm.SessionService.EXTRA_SESSIONS, encodeSessionNotificationPayload(connected))
            }
            try {
                androidx.core.content.ContextCompat.startForegroundService(context, svcIntent)
            } catch (error: Exception) {
                android.widget.Toast.makeText(
                    context,
                    context.getString(R.string.session_is_still_open_but_background) +
                        (error.message ?: "Android refused the service"),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    /** Apply the non-destructive lifecycle action that matches this session type. */
    fun leaveOrBackgroundSession(sessionId: String) {
        val session = activeSessions.find { it.id == sessionId } ?: return
        if (session.persistent) leaveSessionResumable(sessionId) else sendSessionToBackground(sessionId)
    }

    fun attachSession(sessionId: String) {
        val target = activeSessions.find { it.id == sessionId }
        if (target?.persistent == true) {
            showSession(sessionId)
            validateExistingTmuxSession(target)
        } else showSession(sessionId)
    }

    private fun validateExistingTmuxSession(session: ShellSession) {
        if (isTerminalConnecting) return
        terminalTmuxRetry = HostTmuxSession(session.serverId, session.tmuxName)
        val srv = servers.value.firstOrNull { it.id == session.serverId }
        if (srv == null) {
            setConnectError(null, "The saved host is unavailable. The tmux recovery entry was kept.")
            return
        }
        val revisionAtStart = sshRevision(srv.id)
        isTerminalConnecting = true
        terminalConnectionPhase = "Checking tmux session…"
        setConnectError(srv.id, null)
        val generation = ++terminalConnectGeneration
        _terminalConnectionState.value = TerminalConnectionState.Connecting(SshConnectionPhase.Connecting)
        terminalConnectJob = viewModelScope.launch {
            try {
                val raw = sshTransport.exec(buildCredentials(srv), RemoteCommands.tmuxHasSessionCommand(session.tmuxName))
                ensureActive()
                if (generation != terminalConnectGeneration) return@launch
                when (parseRemoteTmuxSessionPresence(raw)) {
                    null -> throw IllegalStateException(raw.takeIf { it.isNotBlank() } ?: "Could not verify tmux on the host.")
                    false -> {
                        session.tmuxSessionMissing = true
                        forgetPersistentSession(session.serverId, session.tmuxName)
                        invalidateCurrentHealth(srv.id, "The tmux session no longer exists. Waiting for current host metrics.")
                        markServerReachableAfterSsh(srv)
                        session.isConnected = false
                        session.disconnectError = "tmux confirmed that this session no longer exists. No replacement was created."
                        session.reconnectJob?.cancel()
                        session.session.close()
                        setConnectError(srv.id, session.disconnectError)
                    }
                    true -> {
                        session.tmuxSessionMissing = false
                        markServerReachableAfterSsh(srv)
                        if (!session.isConnected || session.session.closed.value) {
                            session.isConnected = false
                            reconnectSession(session)
                        }
                        _terminalConnectionState.value = TerminalConnectionState.Connected(session.id)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == terminalConnectGeneration) {
                    val failure = classifySshConnectionFailure(error.message.orEmpty())
                    terminalConnectionFailure = failure
                    val message = failure.userMessage + " The tmux recovery entry was kept; retry when the host is available."
                    setConnectError(srv.id, message)
                    _terminalConnectionState.value = TerminalConnectionState.Failed(failure)
                    invalidateCurrentHealth(srv.id, message)
                    if (sshFailureProvesEndpointUnreachable(failure)) {
                        markServerOfflineAfterProbe(srv, revisionAtStart)
                        if (sshRevision(srv.id) == revisionAtStart) {
                            session.isConnected = false
                            session.disconnectError = failure.userMessage
                            session.session.close()
                            reconnectSession(session)
                        }
                    }
                }
            } finally {
                if (generation == terminalConnectGeneration) {
                    isTerminalConnecting = false
                    terminalConnectJob = null
                    terminalConnectionPhase = "Connecting…"
                }
            }
        }
    }

    private fun showSession(sessionId: String) {
        // A notification can resume a terminal while a leave-terminal dialog is visible. That
        // external navigation supersedes the pending target; never leave a stale dialog over Shell.
        cancelTerminalNavigation()
        val session = activeSessions.find { it.id == sessionId }
        if (session == null) {
            // Session was lost (app process was restarted while service notification persisted).
            // Cancel the stale notification and navigate to Shell so user can reconnect.
            val context = getApplication<android.app.Application>()
            (context.getSystemService(android.app.NotificationManager::class.java))
                ?.cancel(sessionId.hashCode())
            screenHistory.clear()
            screenHistory.add(Screen.Servers)
            screenHistory.add(Screen.Shell)
            currentScreen = Screen.Shell
            return
        }
        selectedServerId = session.serverId
        currentSessionId = sessionId
        // Back in the foreground: the backgrounded clock restarts from the next background.
        session.backgroundedAtMs = null
        TerminalSessionManager.publishTerminalSnapshot(session)
        screenHistory.clear()
        screenHistory.add(Screen.Servers)
        screenHistory.add(Screen.Shell)
        currentScreen = Screen.Shell
    }

    fun disconnectSession(sessionId: String) {
        val s = activeSessions.find { it.id == sessionId } ?: return
        // User-initiated: stop any auto-reconnect in flight and don't start a new one on teardown.
        s.userClosed = true
        s.reconnectJob?.cancel()
        // A user-closed persistent session should also kill its tmux session server-side and forget
        // it, so it isn't re-offered next launch. (A drop/background does NOT do this — that's the point.)
        if (s.persistent) {
            val creds = s.creds
            viewModelScope.launch {
                val confirmedGone = if (creds != null) {
                    withContext(Dispatchers.IO) {
                        val kill = sshTransport.exec(creds, RemoteCommands.tmuxKillCommand(s.tmuxName))
                        !kill.startsWith("SSH Error:") && remoteTmuxSessionExists(creds, s.tmuxName) == false
                    }
                } else false
                if (confirmedGone) {
                    forgetPersistentSession(s.serverId, s.tmuxName)
                } else {
                    setConnectError(s.serverId,
                        "Disconnected locally, but the remote tmux session could not be confirmed stopped. It remains available for recovery.",
                    )
                }
            }
        }
        // cleanupSession closes the socket off the main thread (JSch disconnect can block on network
        // I/O — on a dead/changed network a synchronous close would freeze the UI, which is exactly
        // the "can't disconnect" limbo this avoids) and removes the session from the active list.
        cleanupSession(s)
    }

    fun requestDisconnectSession(sessionId: String) {
        // An ended terminal has nothing left to disconnect or terminate: closing it dismisses it.
        activeSessions.find { it.id == sessionId && it.endedExitStatus != null }?.let { ended ->
            cleanupSession(ended)
            return
        }
        pendingDisconnectSessionId = sessionId
    }

    fun leaveSessionResumable(sessionId: String): Job? {
        val s = activeSessions.find { it.id == sessionId } ?: return null
        if (!s.persistent) {
            disconnectSession(sessionId)
            return null
        }
        return persistAndLeaveSessions(listOf(sessionId))
    }

    fun dismissTerminalLeaveError() { terminalLeaveError = null }
    fun consumeTerminalLeaveNotice(): String? = terminalLeaveNotice.also { terminalLeaveNotice = null }

    /** Persist all recovery records before changing any live channel, split pane or navigation. */
    private fun persistAndLeaveSessions(sessionIds: List<String>, onSaved: () -> Unit = {}): Job? {
        if (isLeavingTerminalSessions) return null
        val sessions = sessionIds.mapNotNull { id -> activeSessions.find { it.id == id && !it.userClosed } }
        if (sessions.isEmpty()) { onSaved(); return null }
        val generation = ++terminalLeaveGeneration
        isLeavingTerminalSessions = true
        terminalLeaveError = null
        terminalLeaveJob = viewModelScope.launch {
            try {
                rememberRestorablePersistentSessions(sessions)
                currentCoroutineContext().ensureActive()
                if (generation != terminalLeaveGeneration) return@launch
                sessions.filter { it in activeSessions && !it.userClosed }.forEach { session ->
                    if (session.persistent) {
                        session.userClosed = true
                        session.reconnectJob?.cancel()
                        cleanupSession(session)
                    } else sendSessionToBackground(session.id)
                }
                // Clear ownership before the completion callback resets the navigation guard.
                terminalLeaveJob = null
                isLeavingTerminalSessions = false
                onSaved()
                terminalLeaveNotice = "Session recovery saved. Persistent sessions are ready to resume."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == terminalLeaveGeneration) {
                    terminalLeaveError = "Could not save session recovery. No sessions were intentionally closed. " +
                        "Check device storage and retry. " + (e.message ?: "Storage unavailable.")
                }
            } finally {
                if (generation == terminalLeaveGeneration) {
                    isLeavingTerminalSessions = false
                    terminalLeaveJob = null
                }
            }
        }
        return terminalLeaveJob
    }

    fun requestDisconnectAllSessions() {
        pendingDisconnectAllSessions = true
    }

    fun cancelPendingDisconnect() {
        pendingDisconnectSessionId = null
        pendingDisconnectAllSessions = false
    }

    fun closeAllSessions() {
        activeSessions.toList().forEach { disconnectSession(it.id) }
        currentSessionId = null
        stopKeepAliveService()
    }

    fun cleanupSession(s: ShellSession) {
        TerminalSessionManager.cleanupSession(s)
        if (currentSessionId == s.id) currentSessionId = null
        // A torn-down session must not linger as a split-view pane reference, or the pane would keep
        // rendering a dead emulator and route input into a closed channel.
        clearMultiSshRefsFor(s.id)
    }

    /** One-shot remote command (used by Fleet broadcast). [stdin] feeds e.g. `sudo -S`. */
    suspend fun executeSshCommand(srv: ServerEntity, command: String, stdin: String? = null): String {
        val creds = buildCredentials(srv)
        return sshTransport.exec(creds, command, stdin).also { noteCommandsRoute(srv, creds, it) }
    }

    /**
     * A command's [output] that came from [srv] proves the way its shared session went: through the
     * tunnel in [creds], or direct (a home Wi-Fi). The badge on every host screen reads it.
     */
    private fun noteCommandsRoute(srv: ServerEntity, creds: SshCredentials, output: String) {
        if (ranOnHost(output)) LiveRoutes.record(LiveRoutes.host(srv.id), LiveRoutes.COMMANDS, creds.tunnelId)
    }

    // ── CONTAINERS (Docker or Podman over SSH) ──
    fun loadDocker() {
        val srv = selectedServer ?: return
        dockerJob?.cancel()
        dockerJob = viewModelScope.launch {
            dockerLoading = true
            dockerError = null
            try {
                if (!requireUnixShell(srv, "Container management") { if (srv.id == selectedServerId) showDockerError(it) }) return@launch
                coroutineScope {
                    val outAsync = async { executeSshCommand(srv, RemoteCommands.DOCKER_PS) }
                    val restartsAsync = async { executeSshCommand(srv, RemoteCommands.DOCKER_RESTARTS) }
                    val imagesAsync = async { executeSshCommand(srv, RemoteCommands.DOCKER_IMAGES) }
                    val volumesAsync = async { executeSshCommand(srv, RemoteCommands.DOCKER_VOLUMES) }
                    val networksAsync = async { executeSshCommand(srv, RemoteCommands.DOCKER_NETWORKS) }
                    val runtimesAsync = async { executeSshCommand(srv, RemoteCommands.DOCKER_RUNTIMES) }

                    val out = outAsync.await()
                    if (srv.id != selectedServerId) return@coroutineScope
                    if (out.startsWith("SSH Error")) {
                        // Said plainly, without the transport's "command failed (127)" around it.
                        showDockerError(if (RemoteCommands.NO_CONTAINER_RUNTIME in out) RemoteCommands.NO_CONTAINER_RUNTIME else out)
                    } else {
                        val restarts = runCatching { RemoteParsers.parseDockerRestartCounts(restartsAsync.await()) }.getOrDefault(emptyMap())
                        if (srv.id != selectedServerId) return@coroutineScope

                        val parsedContainers = RemoteParsers.parseDockerPs(out).map {
                            it.copy(serverId = srv.id, restartCount = restarts["${it.runtime}:${it.id}"] ?: restarts[it.id] ?: it.restartCount)
                        }
                        dockerContainers = parsedContainers
                        syncStackRegistry(srv, parsedContainers)

                        val imgOut = imagesAsync.await()
                        dockerImages = RemoteParsers.parseDockerImages(imgOut).map { img ->
                            val inUse = parsedContainers.any { c ->
                                c.runtime == img.runtime &&
                                    (c.image == img.repository || c.image == "${img.repository}:${img.tag}" || c.image.contains(img.id.take(12)))
                            }
                            img.copy(inUse = inUse)
                        }

                        val volOut = volumesAsync.await()
                        dockerVolumes = RemoteParsers.parseDockerVolumes(volOut)

                        val netOut = networksAsync.await()
                        dockerNetworks = RemoteParsers.parseDockerNetworks(netOut)

                        availableContainerRuntimes = RemoteParsers.parseRuntimeList(runtimesAsync.await())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (srv.id == selectedServerId) showDockerError(e.message ?: "Could not query containers.")
            } finally {
                if (dockerJob == coroutineContext[Job]) dockerLoading = false
            }
        }
    }

    /** Show [message] in place of every container list, so none is left over from another host. */
    private fun showDockerError(message: String) {
        dockerError = message
        dockerContainers = emptyList()
        dockerImages = emptyList()
        dockerVolumes = emptyList()
        dockerNetworks = emptyList()
        availableContainerRuntimes = emptySet()
        // A failure says nothing about stack state — don't present registry rows as "down" (or
        // keep another host's list) on no evidence.
        downedStacks = emptyList()
    }

    fun dockerAction(containerId: String, action: String, runtime: String = "", expectedServerId: Int? = null) {
        if ((expectedServerId != null && selectedServer?.id != expectedServerId) ||
            dockerContainers.none { it.id == containerId && it.runtime == runtime }) {
            showActionMessage("container $action", "Action skipped: the host or container changed. Refresh and retry.")
            return
        }
        runStreamingAction("container $action", RemoteCommands.dockerAction(containerId, action, runtime)) { loadDocker() }
    }

    fun dockerImageAction(imageId: String, action: String, runtime: String = "") {
        runStreamingAction("image $action", RemoteCommands.dockerImageAction(imageId, action, runtime)) { loadDocker() }
    }

    fun dockerVolumeAction(volumeName: String, action: String, runtime: String = "") {
        runStreamingAction("volume $action", RemoteCommands.dockerVolumeAction(volumeName, action, runtime)) { loadDocker() }
    }

    /**
     * Removes [images] from [server], the host they were picked on, in one command.
     *
     * One action per image did not work: each streaming action cancels the one before it, so all
     * but the last could be dropped before they ran. One command also keeps the whole batch on the
     * host it was confirmed for, whichever host is selected meanwhile.
     */
    fun removeDockerImages(images: List<SimDockerImage>, server: ServerEntity? = selectedServer) {
        if (images.isEmpty() || server == null) return
        imageSelection.clear(server.id)
        val command = images.joinToString("; ") { RemoteCommands.dockerImageAction(it.id, "remove", it.runtime) }
        runStreamingAction("image remove", command, server = server) { loadDocker() }
    }

    /** [removeDockerImages] for volumes, where a shared name (`data`, `db`) is the common case. */
    fun removeDockerVolumes(volumes: List<SimDockerVolume>, server: ServerEntity? = selectedServer) {
        if (volumes.isEmpty() || server == null) return
        volumeSelection.clear(server.id)
        val command = volumes.joinToString("; ") { RemoteCommands.dockerVolumeAction(it.name, "remove", it.runtime) }
        runStreamingAction("volume remove", command, server = server) { loadDocker() }
    }

    fun dockerNetworkAction(networkId: String, action: String, runtime: String = "") {
        runStreamingAction("network $action", RemoteCommands.dockerNetworkAction(networkId, action, runtime)) { loadDocker() }
    }

    fun dockerPruneImages() {
        runStreamingAction("prune unused images", RemoteCommands.dockerPruneImages()) { loadDocker() }
    }

    fun dockerPruneVolumes() {
        runStreamingAction("prune unused volumes", RemoteCommands.dockerPruneVolumes()) { loadDocker() }
    }

    fun dockerPruneNetworks() {
        runStreamingAction("prune unused networks", RemoteCommands.dockerPruneNetworks()) { loadDocker() }
    }

    /** Stream a container's recent logs into the shared action panel. */
    fun dockerContainerLogs(containerId: String, name: String, runtime: String = "") {
        runStreamingAction("logs · $name", RemoteCommands.dockerLogs(containerId, runtime))
    }

    fun dockerContainerFollowLogs(containerId: String, name: String, runtime: String = "") {
        runStreamingAction("follow logs · $name", RemoteCommands.dockerFollowLogs(containerId, runtime))
    }

    /** Show a one-shot resource-usage sample (CPU/mem/net/IO) for a container in the action panel. */
    fun dockerContainerStats(containerId: String, name: String, runtime: String = "") {
        runStreamingAction("stats · $name", RemoteCommands.dockerStats(containerId, runtime))
    }

    /**
     * Open an interactive shell inside a container: connects a fresh terminal to the container's host
     * and runs `docker/podman exec -it … bash||sh`. Needs the host it runs on, found by
     * [SimContainer.serverId]: matching by name opened the wrong host when two shared a name.
     */
    fun dockerExecIntoContainer(container: SimContainer) {
        val srv = servers.value.firstOrNull { it.id == container.serverId }
            ?: selectedServer
            ?: return
        openTerminalWithCommand(srv, RemoteCommands.dockerExecShell(container.id, container.runtime))
    }

    // ── KUBERNETES (a host's kubectl over SSH, or a saved cluster reached from the phone) ──

    /**
     * Where a Kubernetes tab is: the context picked (null: kubectl's current one), the namespace
     * (blank: every namespace) and the list shown.
     */
    data class KubeScope(val context: String? = null, val namespace: String = "", val view: KubeView = KubeView.Pods)

    // Eager, so a cluster saved a moment ago is there when its tab first loads.
    val kubeClusters = repository.kubeClustersFlow.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The saved cluster each host's Kubernetes tab shows instead of the host's own kubectl. */
    val kubeSources = mutableStateMapOf<Int, Int>()

    // Kept per host, or per saved cluster, like the Images and Volumes selections: switching hosts
    // and back finds the cluster where it was left, and nothing loaded for one is shown or acted on
    // for another. Keyed by [kubeKey].
    val kubeScopes = mutableStateMapOf<String, KubeScope>()
    val kubeSnapshots = mutableStateMapOf<String, KubeSnapshot>()
    val kubeLoading = mutableStateMapOf<String, Boolean>()
    /** Why a cluster could not be reached at all: no kubectl, or a config it cannot read. */
    val kubeErrors = mutableStateMapOf<String, String>()
    private val kubeJobs = mutableMapOf<String, Job>()
    private val kubeApis = mutableMapOf<Int, Pair<KubeClusterEntity, KubeApi>>()

    /** Where [serverId]'s Kubernetes tab keeps its state: under the saved cluster it shows, or the host. */
    fun kubeKey(serverId: Int): String = kubeSources[serverId]?.let { "cluster:$it" } ?: "host:$serverId"

    fun kubeScope(serverId: Int): KubeScope = kubeScopes[kubeKey(serverId)] ?: KubeScope()

    /** The saved cluster [serverId]'s tab shows, or null when it shows the host's kubectl. */
    fun kubeCluster(serverId: Int): KubeClusterEntity? =
        kubeSources[serverId]?.let { id -> kubeClusters.value.firstOrNull { it.id == id } }

    private fun kubeApi(cluster: KubeClusterEntity): KubeApi {
        kubeApis[cluster.id]?.takeIf { it.first == cluster }?.let { return it.second }
        return KubeApi(cluster).also { kubeApis[cluster.id] = cluster to it }
    }

    /** Loads the cluster [srv]'s tab shows: its contexts, namespaces and every list at once. */
    fun loadKubernetes(srv: ServerEntity? = selectedServer) {
        srv ?: return
        val cluster = kubeCluster(srv.id)
        // A saved cluster since removed leaves the tab on the host's own kubectl.
        if (cluster == null && kubeSources.remove(srv.id) != null) return loadKubernetes(srv)
        val key = kubeKey(srv.id)
        kubeJobs[key]?.cancel()
        kubeJobs[key] = viewModelScope.launch {
            kubeLoading[key] = true
            try {
                val snapshot = if (cluster != null) loadKubeDirect(key, cluster) else loadKubeViaHost(key, srv)
                if (snapshot != null) {
                    kubeErrors.remove(key)
                    kubeSnapshots[key] = snapshot
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                kubeErrors[key] = kubeFailure(e)
                kubeSnapshots.remove(key)
            } finally {
                if (kubeJobs[key] == coroutineContext[Job]) {
                    kubeJobs.remove(key)
                    kubeLoading.remove(key)
                }
            }
        }
    }

    /** Null when the cluster cannot be reached at all; [kubeErrors] then says why. */
    private suspend fun loadKubeViaHost(key: String, srv: ServerEntity): KubeSnapshot? {
        if (!requireUnixShell(srv, "Kubernetes") { kubeErrors[key] = it; kubeSnapshots.remove(key) }) return null
        val setupOut = executeSshCommand(srv, Kube.SETUP)
        val setup = Kube.parseSetup(setupOut)
        if (setupOut.startsWith("SSH Error") || setup == null) {
            kubeErrors[key] = Kube.errorText(setupOut).ifBlank { "kubectl printed nothing about its configuration." }
            kubeSnapshots.remove(key)
            return null
        }
        var scope = kubeScopes[key] ?: KubeScope()
        // A context since removed from the config falls back to the current one.
        if (scope.context != null && scope.context !in setup.contexts) {
            scope = scope.copy(context = null, namespace = "")
            kubeScopes[key] = scope
        }
        val context = scope.context
        return coroutineScope {
            val namespacesAsync = async { executeSshCommand(srv, Kube.namespaces(context)) }
            val listsAsync = KubeView.entries.associateWith { view ->
                async { executeSshCommand(srv, Kube.list(view, context, scope.namespace)) }
            }
            val outputs = listsAsync.mapValues { it.value.await() }
            val namespacesOut = namespacesAsync.await()
            val errors = outputs.filterValues { it.startsWith("SSH Error") }.mapValues { Kube.errorText(it.value) }
            fun output(view: KubeView) = outputs.getValue(view).takeUnless { view in errors }.orEmpty()
            KubeSnapshot(
                setup = setup,
                context = context,
                namespaces = if (namespacesOut.startsWith("SSH Error")) {
                    fallbackNamespaces(setup.defaultNamespace, scope.namespace)
                } else {
                    Kube.parseNamespaces(namespacesOut)
                },
                pods = Kube.parsePods(output(KubeView.Pods)),
                deployments = Kube.parseDeployments(output(KubeView.Deployments)),
                services = Kube.parseServices(output(KubeView.Services)),
                nodes = Kube.parseNodes(output(KubeView.Nodes)),
                errors = errors,
            )
        }
    }

    private suspend fun loadKubeDirect(key: String, cluster: KubeClusterEntity): KubeSnapshot = coroutineScope {
        val api = kubeApi(cluster)
        val namespace = (kubeScopes[key] ?: KubeScope()).namespace
        suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val namespacesAsync = async { attempt { api.namespaces() } }
        val podsAsync = async { attempt { api.pods(namespace) } }
        val deploymentsAsync = async { attempt { api.deployments(namespace) } }
        val servicesAsync = async { attempt { api.services(namespace) } }
        val nodesAsync = async { attempt { api.nodes() } }
        val results = mapOf(
            KubeView.Pods to podsAsync.await(),
            KubeView.Deployments to deploymentsAsync.await(),
            KubeView.Services to servicesAsync.await(),
            KubeView.Nodes to nodesAsync.await(),
        )
        val defaultNamespace = cluster.namespace.ifBlank { null }
        KubeSnapshot(
            setup = KubeSetup(kubectl = "", kubeconfig = null, contexts = emptyList(), currentContext = null, defaultNamespace = defaultNamespace),
            context = null,
            namespaces = namespacesAsync.await().getOrElse { fallbackNamespaces(defaultNamespace, namespace) },
            pods = podsAsync.await().getOrDefault(emptyList()),
            deployments = deploymentsAsync.await().getOrDefault(emptyList()),
            services = servicesAsync.await().getOrDefault(emptyList()),
            nodes = nodesAsync.await().getOrDefault(emptyList()),
            errors = results.mapNotNull { (view, result) -> result.exceptionOrNull()?.let { view to kubeFailure(it) } }.toMap(),
        )
    }

    /** Someone allowed into one namespace only may not list them; offer theirs. */
    private fun fallbackNamespaces(defaultNamespace: String?, picked: String) =
        listOfNotNull(defaultNamespace ?: "default", picked.takeIf { it.isNotBlank() }).distinct()

    private fun kubeFailure(e: Throwable): String {
        val message = e.message ?: e.javaClass.simpleName
        return if (e is javax.net.ssl.SSLHandshakeException && "path" in message) {
            "The cluster's certificate is not signed by the CA in its kubeconfig. ($message)"
        } else {
            message
        }
    }

    /** Shows the host's own kubectl ([clusterId] null) or a saved cluster on [serverId]'s tab. */
    fun setKubeSource(serverId: Int, clusterId: Int?) {
        if (clusterId == null) kubeSources.remove(serverId) else kubeSources[serverId] = clusterId
        loadKubernetes(servers.value.firstOrNull { it.id == serverId })
    }

    fun setKubeContext(serverId: Int, context: String?) {
        kubeScopes[kubeKey(serverId)] = kubeScope(serverId).copy(context = context, namespace = "")
        loadKubernetes(servers.value.firstOrNull { it.id == serverId })
    }

    fun setKubeNamespace(serverId: Int, namespace: String) {
        kubeScopes[kubeKey(serverId)] = kubeScope(serverId).copy(namespace = namespace)
        loadKubernetes(servers.value.firstOrNull { it.id == serverId })
    }

    fun setKubeView(serverId: Int, view: KubeView) {
        kubeScopes[kubeKey(serverId)] = kubeScope(serverId).copy(view = view)
    }

    /**
     * Saves the picked contexts of an imported kubeconfig, replacing any saved one with the same
     * name and address, and shows the first on [serverId]'s tab.
     */
    fun saveKubeClusters(serverId: Int, contexts: List<KubeContextConfig>) {
        if (contexts.isEmpty()) return
        viewModelScope.launch {
            val existing = repository.getAllKubeClusters()
            val ids = contexts.map { c ->
                val replaces = existing.firstOrNull { it.name == c.name && it.server == c.server }
                repository.insertKubeCluster(
                    KubeClusterEntity(
                        id = replaces?.id ?: 0,
                        name = c.name,
                        server = c.server,
                        caPem = c.caPem.orEmpty(),
                        clientCertPem = c.clientCertPem.orEmpty(),
                        clientKeyPem = c.clientKeyPem.orEmpty(),
                        token = c.token.orEmpty(),
                        namespace = c.namespace.orEmpty(),
                    ),
                ).toInt()
            }
            val first = ids.first()
            withTimeoutOrNull(5_000) { kubeClusters.first { list -> list.any { it.id == first } } }
            ids.forEach { id ->
                kubeApis.remove(id)
                kubeSnapshots.remove("cluster:$id")
                kubeErrors.remove("cluster:$id")
            }
            setKubeSource(serverId, first)
        }
    }

    /** Forgets a saved cluster; tabs showing it go back to their host's kubectl. */
    fun deleteKubeCluster(clusterId: Int) {
        val shownOn = kubeSources.filterValues { it == clusterId }.keys
        shownOn.forEach { kubeSources.remove(it) }
        val key = "cluster:$clusterId"
        kubeJobs.remove(key)?.cancel()
        kubeSnapshots.remove(key)
        kubeErrors.remove(key)
        kubeLoading.remove(key)
        kubeScopes.remove(key)
        kubeApis.remove(clusterId)
        viewModelScope.launch { repository.deleteKubeCluster(clusterId) }
        shownOn.forEach { id -> loadKubernetes(servers.value.firstOrNull { it.id == id }) }
    }

    /**
     * Runs an action on the cluster [serverId]'s tab shows, with its output in the action panel:
     * [viaHost]'s command on the host, or [direct] against a saved cluster. [reload] refreshes the
     * lists once it is done.
     */
    private fun kubeAction(
        serverId: Int,
        title: String,
        reload: Boolean,
        viaHost: (KubeSnapshot) -> String,
        direct: suspend KubeApi.(append: suspend (String) -> Unit) -> Unit,
    ) {
        val srv = servers.value.firstOrNull { it.id == serverId } ?: return
        val snapshot = kubeSnapshots[kubeKey(serverId)] ?: return
        val onComplete: (() -> Unit)? = if (reload) ({ loadKubernetes(srv) }) else null
        val cluster = kubeCluster(serverId)
        if (cluster == null) {
            runStreamingAction(title, viaHost(snapshot), server = srv, onComplete = onComplete)
        } else {
            streamToActionPanel(title, onComplete) { append ->
                kubeApi(cluster).direct(append)
                ""
            }
        }
    }

    fun kubePodLogs(serverId: Int, pod: KubePod, follow: Boolean = false, previous: Boolean = false) {
        val what = when {
            follow -> "follow logs"
            previous -> "previous logs"
            else -> "logs"
        }
        kubeAction(serverId, "$what · ${pod.name}", reload = false, { Kube.podLogs(it.context, pod, follow, previous) }) { append ->
            logs(pod, follow, previous, append)
        }
    }

    fun kubeDeploymentLogs(serverId: Int, deployment: KubeDeployment) =
        kubeAction(serverId, "logs · ${deployment.name}", reload = false, { Kube.deploymentLogs(it.context, deployment) }) { append ->
            deploymentLogs(deployment, append)
        }

    fun kubeDescribe(serverId: Int, kind: String, namespace: String?, name: String) =
        kubeAction(serverId, "describe · $name", reload = false, { Kube.describe(it.context, kind, namespace, name) }) { append ->
            append(describe(kind, namespace, name))
        }

    fun kubeDeletePod(serverId: Int, pod: KubePod) =
        kubeAction(serverId, "delete · ${pod.name}", reload = true, { Kube.deletePod(it.context, pod) }) { append ->
            append(deletePod(pod))
        }

    fun kubeScale(serverId: Int, deployment: KubeDeployment, replicas: Int) =
        kubeAction(serverId, "scale · ${deployment.name}", reload = true, { Kube.scale(it.context, deployment, replicas) }) { append ->
            append(scale(deployment, replicas))
        }

    fun kubeRestart(serverId: Int, deployment: KubeDeployment) =
        kubeAction(serverId, "restart · ${deployment.name}", reload = true, { Kube.restart(it.context, deployment) }) { append ->
            append(restart(deployment))
        }

    fun kubeCordon(serverId: Int, node: KubeNode, cordon: Boolean) =
        kubeAction(serverId, "${if (cordon) "cordon" else "uncordon"} · ${node.name}", reload = true, { Kube.cordon(it.context, node, cordon) }) { append ->
            append(cordon(node, cordon))
        }

    fun kubeEvents(serverId: Int) {
        val namespace = kubeScope(serverId).namespace
        kubeAction(serverId, "events · ${namespace.ifBlank { "all namespaces" }}", reload = false, { Kube.events(it.context, namespace) }) { append ->
            append(events(namespace))
        }
    }

    /**
     * Opens a terminal with a shell inside [pod] ([container], or its default one): through
     * kubectl on the host, or straight to a saved cluster.
     */
    fun kubeExec(serverId: Int, pod: KubePod, container: String? = null) {
        val srv = servers.value.firstOrNull { it.id == serverId } ?: return
        val snapshot = kubeSnapshots[kubeKey(serverId)] ?: return
        val cluster = kubeCluster(serverId)
        if (cluster == null) {
            openTerminalWithCommand(srv, Kube.execShell(snapshot.setup, snapshot.context, pod, container))
            return
        }
        val shown = ServerEntity(
            id = nextAdHocServerId--,
            name = "${pod.name} · ${cluster.name}",
            host = runCatching { java.net.URI(cluster.server).host }.getOrNull() ?: cluster.server,
            port = runCatching { java.net.URI(cluster.server).port }.getOrNull()?.takeIf { it > 0 } ?: 443,
            username = "",
            status = "online",
        )
        connectStreamTerminal(
            shown, TerminalTransport.Kubernetes,
            failurePrefix = "Could not open a shell in ${pod.name}",
            retry = { kubeExec(serverId, pod, container) },
        // Inside the attempt, so a saved key that no longer reads fails it with a message.
        ) { cols, rows -> kubeApi(cluster).exec(pod, container, cols, rows) }
    }

    /** Opens a terminal on [serverId]'s host that copies k3s's config for this user; sudo asks there. */
    fun kubeCopyK3sConfig(serverId: Int) {
        val srv = servers.value.firstOrNull { it.id == serverId } ?: return
        openTerminalWithCommand(srv, Kube.K3S_COPY_CONFIG)
    }

    // ── Shared streaming-action panel ──

    /**
     * Run [command] on the selected host and stream its combined output into the shared live panel
     * (the same panel Docker stack actions use). [onComplete] runs once the stream ends, e.g. to
     * refresh the relevant list.
     */
    fun runStreamingAction(
        title: String,
        command: String,
        stdin: String? = null,
        server: ServerEntity? = selectedServer,
        inLoginShell: Boolean = false,
        onComplete: (() -> Unit)? = null,
    ) {
        val srv = server ?: return showActionMessage(title, "No host is selected. Select a host and retry.")
        streamToActionPanel(title, onComplete) { append ->
            val creds = if (inLoginShell) loginShellCredentials(srv) else buildCredentials(srv)
            sshTransport.execStream(creds, command, stdin) { chunk -> append(chunk) }
        }
    }

    /**
     * Shows what [produce] passes to its argument in the shared action panel as it arrives, and
     * runs [onComplete] once it returns. [produce] returns the whole result: shown when nothing
     * streamed, and appended when it is an "SSH Error:" the stream did not already show. A throw
     * is shown as the command having failed.
     */
    private fun streamToActionPanel(
        title: String,
        onComplete: (() -> Unit)?,
        produce: suspend (append: suspend (String) -> Unit) -> String,
    ) {
        // Supersede any previous action so its late chunks can't bleed into this one.
        actionStreamJob?.cancel()
        val epoch = ++actionStreamEpoch
        actionStreamTitle = title
        actionStreamOutput = ""
        actionStreamRunning = true
        actionStreamJob = viewModelScope.launch {
            try {
                val result = produce { chunk ->
                    // Chunks arrive on the IO dispatcher; apply the snapshot-state write on Main.
                    if (epoch == actionStreamEpoch) withContext(Dispatchers.Main) {
                        if (epoch == actionStreamEpoch) {
                            val appended = actionStreamOutput + chunk
                            actionStreamOutput =
                                if (appended.length > ACTION_STREAM_MAX_CHARS) appended.takeLast(ACTION_STREAM_MAX_CHARS)
                                else appended
                        }
                    }
                }
                if (epoch == actionStreamEpoch) {
                    if (actionStreamOutput.isBlank()) actionStreamOutput = result
                    else if (result.startsWith("SSH Error:") && !actionStreamOutput.contains(result)) {
                        actionStreamOutput = (actionStreamOutput + "\n" + result).takeLast(ACTION_STREAM_MAX_CHARS)
                    }
                }
            } catch (e: CancellationException) {
                if (epoch == actionStreamEpoch) actionStreamOutput += "\nStopped waiting for command output."
                throw e
            } catch (e: Exception) {
                if (epoch == actionStreamEpoch) actionStreamOutput =
                    (actionStreamOutput + "\nCommand failed: ${e.message ?: "SSH operation failed"}").takeLast(ACTION_STREAM_MAX_CHARS)
            } finally {
                if (epoch == actionStreamEpoch) {
                    actionStreamRunning = false
                    // Make zero-output actions (kill, service start, …) read as clearly finished.
                    if (actionStreamOutput.isBlank()) actionStreamOutput = "Done (no output)"
                }
            }
            if (epoch == actionStreamEpoch) onComplete?.invoke()
        }
    }

    /** Show a static message in the action panel (used when an action isn't possible). */
    private fun showActionMessage(title: String, message: String) {
        actionStreamJob?.cancel()
        actionStreamEpoch++
        actionStreamTitle = title
        actionStreamOutput = message
        actionStreamRunning = false
    }

    /** Dismiss the action panel and stop any stream still feeding it. */
    fun closeActionStream() {
        actionStreamEpoch++          // invalidate appends from any in-flight stream
        actionStreamJob?.cancel()
        actionStreamJob = null
        actionStreamOutput = ""
        actionStreamTitle = ""
        actionStreamRunning = false
    }

    fun dockerStackAction(project: String, workingDir: String, configFiles: String, action: String, removeOrphans: Boolean = false, runtime: String = "") {
        if (project == "standalone" || workingDir.isBlank()) {
            showActionMessage(project, "This stack does not expose compose working directory labels, so OmniTerm cannot run compose actions for it.")
            return
        }
        runStreamingAction("$project · $action", RemoteCommands.dockerComposeAction(project, workingDir, configFiles, action, removeOrphans = removeOrphans, runtime = runtime)) { loadDocker() }
    }

    fun dockerStackUpdate(project: String, workingDir: String, configFiles: String, runtime: String = "") {
        dockerStackAction(project, workingDir, configFiles, "update", runtime = runtime)
    }

    /**
     * Record every compose stack visible in `ps -a` into the app-side stack registry, then diff
     * the registry against what's live to surface downed stacks. `compose down` deletes a stack's
     * containers and networks and the daemon keeps NO record of the project (`docker compose ls`
     * is container-derived too), so this registry is the only way to keep listing the stack and
     * offer to bring it back — the same approach Portainer/Dockge take. A stack the app never saw
     * while it was up has nothing recorded and cannot be surfaced.
     */
    private suspend fun syncStackRegistry(srv: ServerEntity, containers: List<SimContainer>) {
        val now = System.currentTimeMillis()
        val live = containers.filter { it.group != "standalone" }.groupBy { it.runtime to it.group }
        val seen = live.mapNotNull { (key, list) ->
            val (runtime, project) = key
            val configFiles = list.firstOrNull { it.composeConfigFiles.isNotBlank() }?.composeConfigFiles.orEmpty()
            val workingDir = RemoteParsers.composeStackWorkingDir(
                list.firstOrNull { it.composeWorkingDir.isNotBlank() }?.composeWorkingDir.orEmpty(),
                configFiles,
            )
            // No working dir ⇒ no compose actions can ever run for it (including a later UP), so
            // there is nothing actionable to record.
            if (workingDir.isBlank()) null
            else StackRegistryEntity(
                serverId = srv.id, runtime = runtime, project = project,
                workingDir = workingDir, configFiles = configFiles, lastSeenAt = now,
            )
        }
        // Registry bookkeeping must never break the container refresh itself.
        runCatching {
            if (seen.isNotEmpty()) repository.upsertStacks(seen)
            val downed = repository.getStacksForServer(srv.id).filter { (it.runtime to it.project) !in live.keys }
            if (srv.id == selectedServerId) downedStacks = downed
        }
    }

    /**
     * Bring a downed (registry-only) stack back up. The recorded compose config is verified to
     * still exist on the host first — it can be deleted or moved behind the app's back, and
     * compose's own missing-file error is confusing; a clear message + Forget is more honest.
     */
    fun bringUpDownedStack(stack: StackRegistryEntity) {
        val srv = selectedServer ?: return
        viewModelScope.launch {
            val probe = runCatching {
                executeSshCommand(srv, RemoteCommands.composeConfigPresent(stack.workingDir, stack.configFiles))
            }.getOrDefault("")
            if (!probe.contains("OMNITERM_COMPOSE_OK")) {
                showActionMessage(
                    stack.project,
                    "Compose file no longer exists on the host (recorded: " +
                        "${stack.configFiles.ifBlank { stack.workingDir }}). " +
                        "If the stack moved, bring it up once over SSH so it can be re-recorded; " +
                        "otherwise use Forget to drop it from this list.",
                )
                return@launch
            }
            dockerStackAction(stack.project, stack.workingDir, stack.configFiles, "up", runtime = stack.runtime)
        }
    }

    /** Drop a downed stack from the registry (the containers are already gone — this is list-only). */
    fun forgetDownedStack(stack: StackRegistryEntity) {
        viewModelScope.launch {
            runCatching { repository.deleteStack(stack.serverId, stack.runtime, stack.project) }
            downedStacks = downedStacks.filter { it.id != stack.id }
        }
    }

    /**
     * Read an existing compose file's raw text so the builder can edit it surgically. Returns null
     * (and shows nothing) on transport failure; returns "" when the file does not exist yet.
     */
    var composeFileReadError by mutableStateOf<String?>(null)
        private set

    suspend fun readComposeFile(composeFilePath: String): String? {
        val srv = selectedServer ?: return null
        composeFileReadError = null
        val text = StringBuilder()
        var tooLarge = false
        val result = sshTransport.execStream(
            buildCredentials(srv),
            RemoteCommands.composeRead(composeFilePath),
        ) { chunk ->
            if (!tooLarge) {
                if (text.length.toLong() + chunk.length <= COMPOSE_EDITOR_MAX_CHARS) {
                    text.append(chunk)
                } else {
                    tooLarge = true
                    text.setLength(0)
                }
            }
        }
        if (tooLarge) {
            composeFileReadError =
                "Compose file is larger than ${COMPOSE_EDITOR_MAX_CHARS / 1_000_000} MB; edit it on the host or split it into multiple files."
            return null
        }
        if (result.startsWith("SSH Error") || text.startsWith("SSH Error")) {
            composeFileReadError = cleanSshError(result)
            return null
        }
        val out = text.toString()
        return if (out.trim() == "OMNITERM_NO_FILE") "" else out
    }

    /**
     * Deploy a compose file atomically: validate → swap → up, restoring the previous file if the
     * deploy fails. [onResult] receives (success, combinedOutput) so the UI can show a loud,
     * unambiguous outcome instead of mislabelling a failed deploy as success.
     */
    fun deployComposeStack(
        composeFilePath: String,
        project: String,
        yaml: String,
        workingDir: String = "",
        configFiles: String = "",
        runtime: String = "",
        expectedServerId: Int? = activeComposeServerId,
        removeOrphans: Boolean = false,
        onResult: (Boolean, String) -> Unit,
    ) {
        if (expectedServerId == null || expectedServerId != selectedServerId ||
            expectedServerId != activeComposeServerId
        ) {
            return onResult(false, "Selected host changed. Reopen the Compose file before deploying.")
        }
        val srv = servers.value.find { it.id == expectedServerId }
            ?: return onResult(false, "The Compose file's host is no longer available.")
        viewModelScope.launch {
            if (!requireUnixShell(srv, "Deploying a Compose stack") { onResult(false, it) }) return@launch
            val operationId = "compose-deploy-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Deploying $project",
                destination = "infra",
            )
            var operationSucceeded = false
            try {
                val cmd = RemoteCommands.composeDeploy(composeFilePath, project, workingDir, configFiles, runtime, removeOrphans)
                val out = executeSshCommand(srv, cmd, stdin = yaml)
            // Success only when the runtime printed our end-of-pipeline sentinel AND the transport
            // didn't report an SSH/command failure. Any compose validation or `up` error trips this.
                val ok = !out.startsWith("SSH Error") && out.contains("OMNITERM_DEPLOY_OK")
            // Strip the transport-wrapper prefix ("SSH Error: command failed (N): ") so the user
            // sees the actual docker/compose error text, not the JSch bookkeeping noise.
                val cleaned = out
                .replace("OMNITERM_DEPLOY_OK", "")
                .replace(Regex("^SSH Error: command failed \\(\\d+\\): "), "")
                .trim()
            // If compose up -d ran but nothing actually changed, every line ends with "Running"
            // or "Healthy" and no action verb appears. Flag it so the user knows what happened.
                val anyContainerChanged = ok && cleaned.contains(
                Regex("""(?m)^\s*Container\s+\S+\s+(Created|Recreated|Started|Stopped|Removed)\s*$""")
            )
                val msg = when {
                ok && anyContainerChanged -> cleaned.ifBlank { "Stack deployed." }
                ok -> cleaned.ifBlank { "Stack deployed — no containers changed (config already up to date)." }
                else -> cleaned.ifBlank { "Deploy failed." }
            }
                operationSucceeded = ok
                onResult(ok, msg)
                if (ok) loadDocker()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(false, e.message ?: "Deploy failed.")
            } finally {
                LongOperationNotifications.finish(getApplication(), operationId, operationSucceeded)
            }
        }
    }

    fun dockerStackServiceAction(project: String, workingDir: String, configFiles: String, service: String, action: String, replicas: Int? = null, runtime: String = "", expectedServerId: Int?) {
        if (expectedServerId != null && selectedServer?.id != expectedServerId) {
            showActionMessage("$project/$service", "Action skipped: the selected host changed. Refresh and retry.")
            return
        }
        dockerStackServiceAction(project, workingDir, configFiles, service, action, replicas, runtime)
    }

    fun dockerStackServiceAction(project: String, workingDir: String, configFiles: String, service: String, action: String, replicas: Int? = null, runtime: String = "") {
        val containerVerb = when (action) {
            "serviceRestart" -> "restart"
            "serviceStop" -> "stop"
            "serviceRemove" -> "remove"
            else -> null
        }
        if (containerVerb != null) {
            val ids = dockerContainers.filter {
                it.runtime == runtime && it.group == project &&
                    it.composeService.ifBlank { it.name.substringBefore('_') } == service
            }.map { it.id }.filter(String::isNotBlank)
            if (ids.isEmpty()) {
                showActionMessage("$project/$service", "Action skipped: no current containers for this service. Refresh and retry.")
                return
            }
            runStreamingAction(
                "$project/$service · $containerVerb containers",
                RemoteCommands.dockerContainersAction(ids, containerVerb, runtime),
            ) { loadDocker() }
            return
        }
        if (project == "standalone" || workingDir.isBlank() || service.isBlank()) {
            showActionMessage("$project · $service", "This service does not expose enough compose metadata for service-level actions.")
            return
        }
        runStreamingAction(
            "$project/$service · $action",
            RemoteCommands.dockerComposeAction(project, workingDir, configFiles, action, service, replicas, runtime = runtime),
        ) { loadDocker() }
    }

    /**
     * [runtime] is passed in rather than looked up by [containerId]. Docker and Podman issue IDs
     * from independent spaces, so on a host running both, matching on the ID alone can resolve to
     * the other runtime's container and exec with the wrong CLI. Every caller already knows which
     * runtime owns the container it is acting on.
     */
    fun openDockerExecShell(containerId: String, runtime: String) {
        if (containerId.isBlank()) return
        navigateTo(Screen.Shell)
        if (!isTerminalConnected && !isTerminalConnecting) connectTerminal()
        viewModelScope.launch {
            // Wait (up to ~6s) for the shell to connect, then send the exec command as soon as
            // it's ready. `return@repeat` only ends one iteration, so exit via return@launch.
            repeat(30) {
                if (isTerminalConnected) {
                    typeText(RemoteCommands.dockerComposeExecShellCommand(containerId, runtime) + "\r")
                    return@launch
                }
                delay(200)
            }
        }
    }

    // ── SERVICES (systemd, OpenRC, rc.d, launchd or Windows services over SSH) ──
    fun loadServices() {
        val srv = selectedServer ?: return
        servicesJob?.cancel()
        servicesJob = viewModelScope.launch {
            servicesLoading = true
            try {
                val output = executeSshCommand(srv, RemoteCommands.servicesFor(hostOs(srv)))
                val parsed = RemoteParsers.parseServices(output)
                if (srv.id != selectedServerId) return@launch
                services = parsed
                servicesUnsupported = output.contains("---NOSYSTEMD---")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (srv.id == selectedServerId) {
                    services = emptyList()
                    servicesUnsupported = false
                }
            } finally {
                if (servicesJob == coroutineContext[Job]) servicesLoading = false
            }
        }
    }

    fun runServiceCommand(serviceName: String, action: String) {
        val srv = selectedServer ?: return
        viewModelScope.launch {
            val os = hostOs(srv)
            withSudoIfUsed(srv, RemoteCommands.serviceActionUsesSudo(os)) { stdin ->
                runStreamingAction(
                    "service $action $serviceName",
                    RemoteCommands.serviceAction(serviceName, action, srv.sudoPassword, os),
                    stdin = stdin,
                    server = srv,
                ) { loadServices() }
            }
        }
    }

    // ── LOGS (real `journalctl` over SSH) ──
    fun loadLogs(level: String) {
        val srv = selectedServer ?: return
        logsJob?.cancel()
        logsJob = viewModelScope.launch {
            logsLoading = true
            try {
                // journalctl only exists on systemd hosts; pass the probed OS so BSD/macOS/Windows
                // and non-systemd Linux get their own log source instead of silent empty output.
                val raw = executeSshCommand(srv, RemoteCommands.journal(os = hostOs(srv)))
                val all = RemoteParsers.parseJournal(raw)
                if (srv.id != selectedServerId) return@launch
                logsUnsupported = RemoteParsers.journalUnsupported(raw)
                logs = if (level == "ALL") all else all.filter { it.level == level }
            } finally {
                if (logsJob == coroutineContext[Job]) logsLoading = false
            }
        }
    }

    // ── HOST METRICS (real, for Monitor → Overview) ──
    fun loadHostMetrics() {
        val srv = selectedServer ?: return
        hostMetricsJob?.cancel()
        hostMetricsJob = viewModelScope.launch {
            metricsLoading = true
            try {
                telemetryProbeMutexes.computeIfAbsent(srv.id) { Mutex() }.withLock {
                val raw = executeSshCommand(srv, RemoteCommands.metricsFor(hostOs(srv)))
                val parsed = RemoteParsers.parseMetrics(raw, srv.name)
                if (srv.id != selectedServerId) return@launch
                if (!RemoteParsers.hasReliableHealthMetrics(raw, parsed)) {
                    invalidateCurrentHealth(srv.id, if (raw.startsWith("SSH Error")) cleanSshError(raw) else "Metrics are incomplete. Retry metrics.")
                    return@launch
                }
                // This one-shot fetch can't compute per-core/network rates (those need two samples
                // from the poller), so preserve whatever the poller already derived for this host.
                val prev = hostMetricsById[srv.id]
                val m = parsed.copy(
                    perCoreCpu = parsed.perCoreCpu.ifEmpty { prev?.perCoreCpu ?: emptyList() },
                    netInterfaces = parsed.netInterfaces.ifEmpty { prev?.netInterfaces ?: emptyList() },
                )
                recordTelemetrySample(
                    srv = srv,
                    metrics = m,
                    latency = srv.lastLatency,
                    updateMonitor = true,
                )
                repository.updateHealthScore(srv.id, healthFromMetrics(m.cpuPercent, m.memPercent, m.diskPercent, srv.lastLatency))
                }
            } finally {
                if (hostMetricsJob == coroutineContext[Job]) metricsLoading = false
            }
        }
    }

    // ── PROCESSES (real `ps` over SSH) ──
    fun loadProcesses() {
        val srv = selectedServer ?: return
        processesJob?.cancel()
        processesJob = viewModelScope.launch {
            processesLoading = true
            try {
                val output = executeSshCommand(srv, RemoteCommands.processesFor(hostOs(srv)))
                val usage = RemoteParsers.parseProcessUsage(output)
                val list = RemoteParsers.parseProcesses(output).map {
                    it.copy(disk = usage.disk[it.pid], gpu = usage.gpu[it.pid] ?: if (usage.gpuReported) 0f else null)
                }
                if (srv.id != selectedServerId) return@launch
                processDiskReported = usage.disk.isNotEmpty()
                processGpuReported = usage.gpuReported
                processMissingTool = usage.missingTool
                // A Disk or GPU sort chosen on another host may not apply to this one.
                if ((processSort == ProcessSort.Disk && !processDiskReported) || (processSort == ProcessSort.Gpu && !processGpuReported)) {
                    processSort = ProcessSort.Cpu
                }
                processes = sortProcesses(list, processSort)
            } finally {
                if (processesJob == coroutineContext[Job]) processesLoading = false
            }
        }
    }

    /** Re-sorts the loaded list; sampling disk and GPU again would cost another second for nothing. */
    fun sortProcessesBy(sort: ProcessSort) {
        processSort = sort
        processes = sortProcesses(processes, sort)
    }

    // ── SYSTEM SPECS (Monitor › Specs and the Hosts ⋮ menu) ──

    /** Per host, kept for the session: specs change only when hardware or the OS does. */
    val systemSpecs = mutableStateMapOf<Int, SystemSpecsState>()

    /** The host whose specs the Hosts tab's pop-up shows, or null when it is closed. */
    var systemSpecsHost by mutableStateOf<ServerEntity?>(null)
        private set

    private val systemSpecsJobs = mutableMapOf<Int, Job>()

    /**
     * Reads [srv]'s specs. [withSudo] also reads what needs root (memory modules, drive health)
     * through sudo; a refresh after that keeps doing so, so the detail does not vanish again.
     */
    fun loadSystemSpecs(srv: ServerEntity, withSudo: Boolean = systemSpecs[srv.id]?.elevated == true) {
        systemSpecsJobs[srv.id]?.cancel()
        systemSpecs[srv.id] = (systemSpecs[srv.id] ?: SystemSpecsState()).copy(loading = true, error = null)
        systemSpecsJobs[srv.id] = viewModelScope.launch {
            try {
                val os = hostOs(srv)
                val password = if (withSudo) srv.sudoPassword else null
                val output = executeSshCommand(srv, SystemSpecsCommands.forOs(os, password), stdin = password?.let { RemoteCommands.sudoStdin(it) })
                systemSpecs[srv.id] = if (output.startsWith("SSH Error")) {
                    (systemSpecs[srv.id] ?: SystemSpecsState()).copy(loading = false, error = output.removePrefix("SSH Error:").trim())
                } else {
                    SystemSpecsState(SystemSpecsParser.parse(os, output), elevated = withSudo)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                systemSpecs[srv.id] = (systemSpecs[srv.id] ?: SystemSpecsState()).copy(loading = false, error = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Reads again with sudo, behind the same check as every other use of sudo. */
    fun readSystemSpecsWithSudo(srv: ServerEntity) = withSudoAuth(srv) { loadSystemSpecs(srv, withSudo = true) }

    /**
     * Installs [tool] on [srv] with its package manager, behind the sudo check, streaming into the
     * shared action panel. Once the tool answers, [onInstalled] reads again whatever was missing,
     * behind the panel. Either way the panel stays up with the output and what came of it, and the
     * user closes it, as with the tmux install.
     */
    fun installHostTool(srv: ServerEntity, tool: HostTool, onInstalled: () -> Unit) = withSudoAuth(srv) {
        val stdin = RemoteCommands.sudoStdin(srv.sudoPassword)
        val app = getApplication<Application>()
        runStreamingAction(
            app.getString(R.string.install_tool_on, tool.displayName, srv.name),
            tool.installCommand(withSudoPassword = stdin != null),
            stdin = stdin,
            server = srv,
        ) {
            val epoch = actionStreamEpoch
            viewModelScope.launch {
                val installed = executeSshCommand(srv, tool.checkCommand()).trim().endsWith("yes")
                if (epoch != actionStreamEpoch) return@launch
                val outcome = if (installed) R.string.tool_now_installed_on else R.string.tool_still_not_installed
                actionStreamOutput = actionStreamOutput.trimEnd() + "\n\n" + app.getString(outcome, tool.displayName, srv.name)
                if (installed) onInstalled()
            }
        }
    }

    fun openSystemSpecs(srv: ServerEntity) {
        systemSpecsHost = srv
        if (systemSpecs[srv.id]?.specs == null && systemSpecs[srv.id]?.loading != true) loadSystemSpecs(srv)
    }

    fun closeSystemSpecs() {
        systemSpecsHost = null
    }

    /** One of the Fleet screen's quick checks on [srv], in its OS's own command. */
    fun runQuickCheck(srv: ServerEntity, check: RemoteCommands.QuickCheck) {
        viewModelScope.launch {
            runStreamingAction("${check.label} · ${srv.name}", RemoteCommands.quickCheck(check, hostOs(srv)), server = srv)
        }
    }

    /**
     * Another host's processes, services, logs and crontab are not this host's. Kept across a host
     * switch, they sat under the new host's name with live Kill, service and Save actions until its
     * own reply arrived, so a tap there acted on the wrong machine. Each tab reloads for the new host.
     */
    /**
     * Another host's containers are not this host's, and acting on one would act on the new host
     * (a volume named `data` exists on most). Cleared at once rather than when the new host's load
     * lands, and the old host's load is stopped so it cannot fill the lists in afterwards.
     */
    private fun clearContainerHostData() {
        dockerJob?.cancel()
        dockerError = null
        dockerContainers = emptyList()
        dockerImages = emptyList()
        dockerVolumes = emptyList()
        dockerNetworks = emptyList()
        availableContainerRuntimes = emptySet()
        downedStacks = emptyList()
    }

    private fun clearMonitorHostData() {
        processes = emptyList()
        processDiskReported = false
        processGpuReported = false
        processMissingTool = null
        expandedProcessPid = null
        services = emptyList()
        servicesUnsupported = false
        serviceActionFeedback = null
        logs = emptyList()
        logsUnsupported = false
        cronText = ""
        cronReadable = false
        cronStatus = ""
    }

    fun killProcess(pid: Int, signal: Int = 15) {
        val srv = selectedServer ?: return
        viewModelScope.launch {
            val command = RemoteCommands.killProcess(pid, signal, hostOs(srv))
            runStreamingAction(command, "$command 2>&1", server = srv) { loadProcesses() }
        }
    }

    // ── CRON (real `crontab -l`) ──

    fun loadCron() {
        val srv = selectedServer ?: return
        cronJob?.cancel()
        cronJob = viewModelScope.launch {
            cronLoading = true
            try {
                cronStatus = ""
                if (!RemoteCommands.hasUnixShell(hostOs(srv))) {
                    if (srv.id != selectedServerId) return@launch
                    cronReadable = false
                    cronText = ""
                    cronStatus = "Windows has no cron. Schedule tasks on this host with Task Scheduler."
                    return@launch
                }
                // Keep stderr and the exit status. `crontab -l 2>/dev/null || true` collapses three
                // different answers into one empty string -- this user has no crontab, this user is
                // not allowed one, and this host has no cron at all -- and the CRON tab then offers
                // Add, whose save rewrites the *whole file*. A crontab the user was never allowed to
                // read would be replaced by a single line.
                val out = executeSshCommand(srv, RemoteCommands.CRON_READ_COMMAND)
                if (srv.id != selectedServerId) return@launch
                val read = RemoteParsers.parseCrontabRead(out)
                cronReadable = read.readable
                cronText = read.text
                if (!read.readable) {
                    cronStatus = read.error.ifBlank { "This host would not show its crontab." }
                }
            } finally {
                if (cronJob == coroutineContext[Job]) cronLoading = false
            }
        }
    }

    fun saveCron(text: String, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        val srv = selectedServer ?: return onResult(false, "No host selected.")
        // Writing a file we were never allowed to read would replace contents nobody has seen.
        if (!cronReadable) return onResult(false, "This host's crontab could not be read, so it will not be written.")
        cronJob?.cancel()
        cronJob = viewModelScope.launch {
            cronLoading = true
            try {
                val normalized = text.trimEnd() + "\n"
                // On stdin, so a long crontab never outgrows the command line.
                val out = executeSshCommand(srv, "crontab - 2>&1", stdin = normalized).trim()
                val ok = out.isBlank()
                if (srv.id == selectedServerId) {
                    if (ok) cronText = normalized.trimEnd()
                    cronStatus = if (ok) "Crontab saved." else out
                }
                onResult(ok, if (ok) "Crontab saved." else out)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "Could not save crontab."
                if (srv.id == selectedServerId) cronStatus = message
                onResult(false, message)
            } finally {
                if (cronJob == coroutineContext[Job]) cronLoading = false
            }
        }
    }

    fun appendCronEntry(expression: String, command: String, label: String, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        val line = listOf(expression.trim(), command.trim(), "# OmniTerm:", label.trim().ifBlank { "scheduled command" }).joinToString(" ")
        val next = (cronText.lines().filter { it.isNotBlank() } + line).joinToString("\n")
        saveCron(next, onResult)
    }

    // ── PING (from the phone, through [pingEngine]) ──

    val pingRunning: Boolean get() = toolPing.running
    val pingLines: List<String> get() = toolPing.lines

    private fun loadPingCounts() = viewModelScope.launch {
        repository.getSetting(TOOL_PING_COUNT_KEY)?.let { toolPingCount = it }
        repository.getSetting(HOST_PING_COUNT_KEY)?.let { hostPingCount = it }
        repository.getSetting(HOST_SCAN_PINGS_KEY)?.let { hostScanPings = it }
        repository.getSetting(HOST_SCAN_SNMP_KEY)?.let { hostScanSnmp = it != "false" }
        repository.getSetting(HOST_SCAN_PORTS_KEY)?.split(',')?.takeIf { it.size == 3 }?.let { (snmp, ssh, proxmox) ->
            hostScanSnmpPort = snmp
            hostScanSshPort = ssh
            hostScanProxmoxPort = proxmox
        }
    }

    /**
     * Pings [host] from the phone on the Ping tab ([count] tries, 0 = until stopped), and keeps
     * [count] for next time. Refused for a host that goes only through its VPN tunnel now.
     */
    fun startPing(host: String, count: Int) {
        toolPing.start(host, count) { pingRefusal(it, HostCheck.Ping) }
        if (toolPing.running) rememberPingCount(TOOL_PING_COUNT_KEY, count)
    }

    fun stopPing(why: PingStop = PingStop.User) = toolPing.stop(why)

    private fun rememberPingCount(key: String, count: Int) {
        viewModelScope.launch { repository.insertSetting(key, count.toString()) }
    }

    /**
     * Why [target] must not get [check] from the phone now: pings and traces do not go through
     * tunnels yet, and one from the phone goes to the address directly. A host's own Ping asks
     * about that [host]: refused while it is reached only through its tunnel here. An address
     * typed on the Ping tab is refused when every saved host at it is: one saved without a tunnel
     * (a machine saved both ways) is a host the user reaches directly. On a Wi-Fi the tunnel is
     * not needed on, the host is direct, and null lets it run.
     */
    private suspend fun pingRefusal(target: String, check: HostCheck, host: ServerEntity? = null): String? {
        val address = target.trim().removeSurrounding("[", "]")
        val saved = host?.let(::listOf) ?: repository.getAllServers()
            .filter { it.host.trim().removeSurrounding("[", "]").equals(address, ignoreCase = true) }
        if (saved.isEmpty()) return null
        var through: Int? = null
        for (srv in saved) {
            val tunnel = srv.tunnelId?.let { HostRoute.tunnelNow(repository, it) } ?: return null
            if (through == null) through = tunnel
        }
        val name = through?.let { repository.getTunnel(it)?.name } ?: "its VPN tunnel"
        val app = getApplication<Application>()
        return when (check) {
            HostCheck.Ping -> app.getString(R.string.ping_through_tunnel_unavailable, name)
            HostCheck.Traceroute -> app.getString(R.string.traceroute_through_tunnel_unavailable, name)
        }
    }

    private fun noteSeen(serverId: Int, at: Long) {
        if ((lastSeenAt[serverId] ?: 0L) < at) lastSeenAt[serverId] = at
    }

    /** The Hosts list's order and its direction (each order's own way unless said), remembered. */
    fun updateHostSort(sort: HostSort, direction: SortDirection = SortDirection.Natural) {
        hostSort = sort
        hostSortDirection = direction
        saveSetting("host_sort", sort.settingValue)
        saveSetting(HOST_SORT_DIRECTION_KEY, direction.settingValue)
    }

    /** Term's session list: every host's sessions, or the shown host's alone; remembered. */
    fun updateTermSessionScope(scope: TermSessionScope) {
        termSessionScope = scope
        saveSetting(TERM_SESSION_SCOPE_KEY, scope.settingValue)
    }

    /**
     * Saves setting [key] as [value], which the caller has already put on screen; it stays as set
     * while the write lands, whatever a list of settings read before then holds ([SettingWrites]).
     */
    private fun saveSetting(key: String, value: String) {
        settingWrites.saving(key, value)
        viewModelScope.launch {
            var failed = true
            try {
                repository.insertSetting(key, value)
                failed = false
            } finally {
                settingWrites.ended(key, value, allSettings.value, failed)
            }
        }
    }

    /** [sshCommandFor] with the user a credential profile signs in as, for the ⋮ menu's copy. */
    fun copySshCommand(srv: ServerEntity, onReady: (String) -> Unit) {
        viewModelScope.launch {
            val username = if (srv.authType == "profile") {
                repository.getAllProfiles().find { it.id == srv.authProfileId }?.username ?: srv.username
            } else {
                srv.username
            }
            onReady(sshCommandFor(srv, username))
        }
    }

    /** The host check open in a pop-up on the Hosts tab, or null. */
    var hostCheck by mutableStateOf<HostCheckRequest?>(null)
        private set

    val hostCheckRunning: Boolean
        get() = when (hostCheck?.kind) {
            HostCheck.Ping -> hostPing.running
            HostCheck.Traceroute -> tracerouteRunning
            null -> false
        }

    val hostCheckLines: List<String>
        get() = when (hostCheck?.kind) {
            HostCheck.Ping -> hostPing.lines
            HostCheck.Traceroute -> tracerouteLines
            null -> emptyList()
        }

    /**
     * Opens the pop-up that pings or traces [server]'s address from this device, whatever its
     * status: an offline host is exactly when this helps. A ping starts at once with the pop-up's
     * remembered count ([count] when given); a trace uses the Tools tab's, replacing a run of it
     * still going there. Neither goes direct to a host reached only through its tunnel.
     */
    fun runHostCheck(server: ServerEntity, kind: HostCheck, count: Int? = null) {
        val request = HostCheckRequest(server, kind)
        hostCheck = request
        viewModelScope.launch {
            when (kind) {
                HostCheck.Ping -> {
                    hostPing.stop()
                    hostPing.join()
                    val tries = count ?: hostPingCount.trim().toIntOrNull()?.takeIf { it in 0..MAX_INTERACTIVE_PING_COUNT } ?: DEFAULT_PING_COUNT
                    if (hostCheck == request) {
                        hostPing.start(server.host, tries) { pingRefusal(it, HostCheck.Ping, server) }
                        if (hostPing.running) rememberPingCount(HOST_PING_COUNT_KEY, tries)
                    }
                }
                HostCheck.Traceroute -> {
                    if (tracerouteRunning) {
                        stopTraceroute()
                        tracerouteJob?.join()
                    }
                    if (hostCheck == request) startTraceroute(server.host, server)
                }
            }
        }
    }

    fun stopHostCheck(why: PingStop = PingStop.User) {
        when (hostCheck?.kind) {
            HostCheck.Ping -> hostPing.stop(why)
            HostCheck.Traceroute -> stopTraceroute()
            null -> Unit
        }
    }

    fun closeHostCheck(why: PingStop = PingStop.User) {
        stopHostCheck(why)
        hostCheck = null
    }

    // ── Traceroute (modeled on ping above) ──
    var tracerouteRunning by mutableStateOf(false); private set
    var tracerouteLines by mutableStateOf<List<String>>(emptyList()); private set
    private var tracerouteJob: Job? = null
    // @Volatile because the IO coroutine publishes the handle and stopTraceroute() reads it from
    // Main. Without it Main can read a stale null, skip destroy(), and leave the reader coroutine
    // parked in a blocking readLine() that cancellation alone cannot interrupt.
    @Volatile private var tracerouteProcess: Process? = null

    /**
     * Trace the route to [host] from the phone, streaming each hop. Runs the platform `traceroute`
     * binary if present; many Android builds ship it (toybox), but not all. If it can't be launched
     * we surface a clear message rather than failing silently. The process handle lets
     * [stopTraceroute] interrupt a blocked readLine(). [saved] is the host it was asked from, whose
     * route alone decides whether it may run ([pingRefusal]).
     */
    fun startTraceroute(host: String, saved: ServerEntity? = null) {
        if (tracerouteRunning) return
        // The same rule as ping: one name or address, never an option.
        val target = EndpointChecks.pingHost(host)
        if (target == null) {
            tracerouteLines = listOf("Enter a valid hostname or IP address.")
            return
        }
        tracerouteRunning = true
        tracerouteLines = emptyList()
        tracerouteJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                // A trace from the phone goes direct, so a host reached only through its tunnel gets none.
                pingRefusal(target, HostCheck.Traceroute, saved)?.let { refused ->
                    withContext(Dispatchers.Main) { tracerouteLines = listOf(refused) }
                    return@launch
                }
                // Prefer numeric, capped hops, then a bare invocation when flags are unsupported.
                // Every candidate is an absolute trusted system path; never search an inherited PATH.
                var process: Process? = null
                val commandsToTry = ANDROID_TRACEROUTE_BINARIES.flatMap { binary ->
                    listOf(
                        listOf(binary, "-n", "-m", "30", target),
                        listOf(binary, target),
                    )
                }
                for (cmd in commandsToTry) {
                    try {
                        process = ProcessBuilder(cmd).redirectErrorStream(true).start()
                        break
                    } catch (_: java.io.IOException) {
                        // ignore and try next
                    }
                }
                if (process == null) {
                    // No traceroute binary (the common case on Android — toybox doesn't ship one):
                    // step the TTL manually with single-shot pings instead of giving up.
                    pingSteppedTraceroute(target)
                    return@launch
                }
                tracerouteProcess = process
                // A stop that landed before this assignment destroyed nothing, so re-check before
                // entering the uninterruptible read loop.
                if (!isActive) {
                    process.destroy()
                    return@launch
                }
                val reader = process.inputStream.bufferedReader()
                while (isActive) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    withContext(Dispatchers.Main) { tracerouteLines = (tracerouteLines + line).takeLast(200) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                withContext(NonCancellable + Dispatchers.Main) {
                    tracerouteLines = tracerouteLines + "traceroute is not available on this device."
                }
            } catch (e: Throwable) {
                withContext(NonCancellable + Dispatchers.Main) {
                    tracerouteLines = tracerouteLines + "traceroute failed: ${e.message}"
                }
            } finally {
                tracerouteProcess?.destroy()
                tracerouteProcess = null
                withContext(NonCancellable + Dispatchers.Main) { tracerouteRunning = false }
            }
        }
    }

    fun stopTraceroute() {
        tracerouteProcess?.destroy()
        tracerouteJob?.cancel()
    }

    /**
     * Rootless traceroute: one ping per hop with its time to live set to the hop's number. A router
     * that drops it says so ([PingEvent.Expired]): that address is the hop. The destination answers
     * with a normal reply. A dropped ping has no time of its own, so an intermediate hop's time is
     * the ping's wall time; the last hop uses the reply's own.
     */
    private suspend fun pingSteppedTraceroute(target: String) {
        withContext(Dispatchers.Main) {
            tracerouteLines = listOf("ICMP trace via TTL-stepped ping (no traceroute binary on this device)")
        }
        var reached = false
        for (ttl in 1..30) {
            if (!currentCoroutineContext().isActive) return
            val startedNs = System.nanoTime()
            val events = pingEngine.echo(target, count = 1, timeoutMs = 2_000, ttl = ttl).toList()
            val failed = events.filterIsInstance<PingEvent.Failed>().firstOrNull()
            if (failed != null && ttl == 1) {
                val why = failed.reason
                withContext(NonCancellable + Dispatchers.Main) {
                    tracerouteLines = tracerouteLines + when {
                        why.contains("unknown host", ignoreCase = true) || why.contains("Name or service not known", ignoreCase = true) ->
                            "Cannot resolve $target."
                        else -> "Cannot trace: $why"
                    }
                }
                return
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1e6
            val hop = tracerouteHop(ttl, events, elapsedMs)
            reached = hop.reachedDestination
            withContext(Dispatchers.Main) { tracerouteLines = (tracerouteLines + hop.line).takeLast(200) }
            if (reached) break
        }
        withContext(Dispatchers.Main) {
            tracerouteLines = tracerouteLines +
                if (reached) "Trace complete." else "Stopped after 30 hops without reaching $target."
        }
    }

    // ── Network shares (SMB/FTP/SFTP/NFS/WebDAV profiles + LAN discovery) ──
    fun defaultNetworkSharePort(protocol: String): Int = when (protocol.uppercase(Locale.ROOT)) {
        "SMB" -> 445
        "FTP" -> 21
        "SFTP" -> 22
        "NFS" -> 2049
        "WEBDAV" -> 443
        else -> 0
    }

    private suspend fun persistNetworkShare(share: NetworkShareEntity, onInvalid: (String) -> Unit): NetworkShareEntity? {
        val normalizedProtocol = share.protocol.uppercase(Locale.ROOT).ifBlank { "SMB" }
        var normalized = share.copy(
            name = share.name.trim().ifBlank { "${normalizedProtocol.lowercase(Locale.ROOT)}://${share.address.trim()}" },
            protocol = normalizedProtocol,
            address = share.address.trim(),
            port = share.port.takeIf { it > 0 } ?: defaultNetworkSharePort(normalizedProtocol),
            sharePath = share.sharePath.trim().trimStart('/'),
            workgroup = share.workgroup.trim(),
            username = if (share.anonymous || share.authProfileId != null) "" else share.username.trim(),
            password = if (share.anonymous || share.authProfileId != null) "" else share.password,
            authProfileId = if (share.anonymous) null else share.authProfileId,
            notes = share.notes.trim(),
            tunnelHost = if (share.tunnelId != null) share.tunnelHost.trim() else "",
        )
        if (normalized.address.isBlank()) {
            onInvalid("Address is required.")
            return null
        }
        normalized.tunnelId?.let { id ->
            val tunnel = repository.getTunnel(id)
            ShareRoute.cannotCarry(normalized.protocol, tunnel?.kind, tunnel?.name.orEmpty())?.let {
                onInvalid(it)
                return null
            }
        }
        if (normalized.protocol != "CUSTOM" && normalized.port !in 1..65535) {
            onInvalid("Port must be between 1 and 65535.")
            return null
        }
        if (normalized.protocol == "SFTP" && normalized.anonymous) {
            onInvalid("SFTP shares need a username or credential profile.")
            return null
        }
        if (normalized.protocol == "SMB" && normalized.sharePath.isBlank()) {
            onInvalid("SMB shares need a Share/path value such as Public or Media.")
            return null
        }
        if (!normalized.anonymous && normalized.authProfileId == null && normalized.username.isBlank()) {
            onInvalid("Username is required for ${normalized.protocol} shares that are not anonymous.")
            return null
        }
        if (!normalized.anonymous && normalized.authProfileId == null && normalized.username.isNotBlank()) {
            val profileName = normalized.name.ifBlank { "${normalized.protocol} ${normalized.address}" }
            val profileId = repository.insertProfile(
                CredentialProfileEntity(
                    profileName = "Network Share - $profileName",
                    username = normalized.username,
                    authType = "password",
                    password = normalized.password,
                    groupName = "Network Shares",
                )
            ).toInt()
            normalized = normalized.copy(authProfileId = profileId, username = "", password = "")
        }
        repository.insertNetworkShare(normalized)
        return normalized
    }

    fun saveNetworkShare(share: NetworkShareEntity) {
        viewModelScope.launch {
            try {
                val previous = share.id.takeIf { it != 0 }?.let { id -> repository.getAllNetworkShares().firstOrNull { it.id == id } }
                val saved = persistNetworkShare(share) { showNetworkShareMessage(it, isError = true) } ?: return@launch
                showNetworkShareMessage("Saved ${saved.name}.")
                if (previous != null && sharesRouteChanged(previous, saved)) {
                    // Nothing may keep using the previous route: a share whose tunnel was just picked
                    // must never stay connected directly, nor one whose tunnel was taken away keep it.
                    val stopped = leaveShareRoute(previous, ShareRoute.now(repository, previous))
                    if (stopped > 0) {
                        showNetworkShareMessage("Saved ${saved.name}. Its route changed: $stopped transfer(s) stopped. Start them again to use the new route.")
                    }
                    viewModelScope.launch(Dispatchers.IO) { recheckShares(listOf(saved)) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showNetworkShareMessage("Save failed: ${e.message ?: "unknown error"}", isError = true)
            }
        }
    }

    fun deleteNetworkShare(share: NetworkShareEntity) {
        viewModelScope.launch {
            try {
                repository.deleteNetworkShare(share)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showNetworkShareMessage("Could not remove that share: ${e.message ?: "unknown error"}", isError = true)
                return@launch
            }
            runCatching { ShortcutHelper.removeShortcutForShare(getApplication(), share.id) }
            repository.deleteSetting("share_bookmarks_${share.id}")
            allBookmarks.removeAll { it.shareId == share.id }
            if (browsingShare?.id == share.id) closeShareBrowser()
            LiveRoutes.forget(LiveRoutes.share(share.id))
            shareTunnelDownReasons.remove(share.id)
            showNetworkShareMessage("Deleted ${share.name}.")
        }
    }

    fun testNetworkShare(share: NetworkShareEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.getAllNetworkShares().firstOrNull { it.id == share.id }?.let {
                repository.updateNetworkShare(it.copy(lastStatus = "checking"))
            }
            val check = updateNetworkShareAvailability(share)
            withContext(Dispatchers.Main) {
                showNetworkShareMessage(
                    if (check.tunnelName == null) "${share.name}: ${check.status} on ${share.address}:${share.port}."
                    else "${share.name}: ${check.status} through tunnel \"${check.tunnelName}\" on ${check.dialled}:${share.port}." +
                        check.why?.let { " $it" }.orEmpty(),
                    isError = check.why != null && check.tunnelName != null,
                )
            }
        }
    }

    fun refreshNetworkSharesAvailability() {
        viewModelScope.launch(Dispatchers.IO) {
            val shares = repository.getAllNetworkShares()
            if (shares.isEmpty()) {
                withContext(Dispatchers.Main) { scanNetworkShares() }
                return@launch
            }
            coroutineScope {
                shares.forEach { share ->
                    launch {
                        repository.getAllNetworkShares().firstOrNull { it.id == share.id }?.let {
                            repository.updateNetworkShare(it.copy(lastStatus = "checking"))
                        }
                        updateNetworkShareAvailability(share)
                    }
                }
            }
            withContext(Dispatchers.Main) { showNetworkShareMessage("Checked ${shares.size} share(s).") }
        }
    }

    private fun startNetworkShareAvailabilityProbe() {
        if (networkShareAvailabilityJob != null) return
        networkShareAvailabilityJob = viewModelScope.launch(Dispatchers.IO) {
            delay(3_000)
            while (isActive) {
                probeSavedNetworkShares(markChecking = false)
                delay(NETWORK_SHARE_PROBE_INTERVAL_MS)
            }
        }
    }

    private suspend fun probeSavedNetworkShares(markChecking: Boolean) {
        if (networkShareAvailabilityRunning || batterySaverActive) return
        networkShareAvailabilityRunning = true
        try {
            val shares = repository.getAllNetworkShares()
            if (shares.isEmpty()) return
            val semaphore = Semaphore(8)
            coroutineScope {
                shares.forEach { share ->
                    launch {
                        semaphore.withPermit {
                            if (markChecking) {
                                repository.getAllNetworkShares().firstOrNull { it.id == share.id }?.let {
                                    repository.updateNetworkShare(it.copy(lastStatus = "checking"))
                                }
                            }
                            updateNetworkShareAvailability(share)
                        }
                    }
                }
            }
        } finally {
            networkShareAvailabilityRunning = false
        }
    }

    /** What one availability check of a share found: [why] it failed, and the tunnel it went through, if any. */
    private data class ShareCheck(val status: String, val why: String?, val tunnelName: String?, val dialled: String)

    /**
     * Checks [share] the way its connections go ([ShareRoute.now]): directly, or through its tunnel
     * only, never directly, at its tunnel address. A tunnel that carries nothing is said to be down,
     * as a host's is ([shareTunnelDownReasons]), and a check through a tunnel that reached the
     * share is the share list's tunnel badge ([LiveRoutes.CHECK]).
     */
    private suspend fun updateNetworkShareAvailability(share: NetworkShareEntity): ShareCheck {
        val route = ShareRoute.now(repository, share)
        val tunnelId = route.tunnelId
        val dialled = route.dialHost(share.address)
        val why: String? = if (tunnelId == null) {
            if (canConnect(share.address, share.port, timeoutMs = 1200)) null else "no answer"
        } else {
            try {
                withContext(Dispatchers.IO) { ShareTunnelSockets.reach(route, share.protocol, dialled, share.port, ShareRoute.TUNNEL_CHECK_MS) }
            } catch (e: TunnelCannotCarry) {
                e.message ?: "This tunnel cannot carry this share."
            }
        }
        val now = System.currentTimeMillis()
        val status = if (why == null) "online" else "unreachable"
        if (why == null) LiveRoutes.record(LiveRoutes.share(share.id), LiveRoutes.CHECK, tunnelId)
        else LiveRoutes.drop(LiveRoutes.share(share.id), LiveRoutes.CHECK)
        val down = why?.takeIf { tunnelId != null && TunnelManager.isTunnelDown(it) }
        withContext(Dispatchers.Main) {
            if (down == null) shareTunnelDownReasons.remove(share.id) else shareTunnelDownReasons[share.id] = down
        }
        // Re-read before writing: the user may have edited (or deleted) this share while the probe
        // was in flight, and a blind copy(share) would resurrect stale row fields.
        val current = repository.getAllNetworkShares().firstOrNull { it.id == share.id }
        if (current != null) {
            repository.updateNetworkShare(current.copy(lastChecked = now, lastStatus = status))
        }
        val tunnelName = tunnelId?.let { repository.getTunnel(it)?.name ?: "#$it" }
        return ShareCheck(status, why, tunnelName, dialled)
    }

    /** Checks [shares] again now, each shown as being checked until it answers. */
    private suspend fun recheckShares(shares: List<NetworkShareEntity>) {
        coroutineScope {
            for (share in shares) {
                launch {
                    val current = repository.getAllNetworkShares().firstOrNull { it.id == share.id } ?: return@launch
                    repository.updateNetworkShare(current.copy(lastStatus = "checking"))
                    updateNetworkShareAvailability(current)
                }
            }
        }
    }

    /** Whether [after] reaches the share another way than [before] did: its address, port, protocol or route. */
    private fun sharesRouteChanged(before: NetworkShareEntity, after: NetworkShareEntity): Boolean =
        before.tunnelId != after.tunnelId || before.tunnelHost != after.tunnelHost ||
            before.address != after.address || before.port != after.port || before.protocol != after.protocol

    /**
     * The shares of the tunnels in [moved] changed route with their hosts ([routesMoved]): what
     * they had open over the old route goes ([leaveShareRoute]) and each is checked again over the
     * new one, so none keeps what its old route said.
     */
    private suspend fun sharesMoved(moved: RouteChanges.Moved) {
        val shares = repository.getAllNetworkShares().filter { it.tunnelId in moved.tunnels }
        if (shares.isEmpty()) return
        for (share in shares) {
            // Into the tunnel: it was direct. Out of it: it went through the tunnel.
            val old = if (share.tunnelId in moved.tunnelled) ShareRoute.DIRECT else ShareRoute(share.tunnelId, share.tunnelHost)
            leaveShareRoute(share, old)
        }
        viewModelScope.launch(Dispatchers.IO) { recheckShares(shares) }
    }

    /**
     * Ends what [share] has open over [old], a route it no longer takes, as [leaveOldRoute] does for
     * a host: the tunnel badge's record of it, its running transfers, an SFTP share's kept SSH
     * session over that route, and the Files browser's connection, which reopens over the new
     * route where it was. Returns how many transfers stopped.
     */
    private suspend fun leaveShareRoute(share: NetworkShareEntity, old: ShareRoute): Int {
        LiveRoutes.forget(LiveRoutes.share(share.id))
        if (share.protocol.uppercase(Locale.ROOT) == "SFTP") {
            runCatching { shareSshCredentials(share) }.getOrNull()?.let { JschSftp.forgetCredentials(old.ssh(it)) }
        }
        return withContext(Dispatchers.Main) {
            val running = sftpTransfers.filter { it.serverId == -share.id && it.status == SftpTransferStatus.InProgress }
            running.forEach { cancelSftpTransfer(it.id) }
            if (browsingShare?.id == share.id) {
                val path = sharePath
                val updated = repository.getAllNetworkShares().firstOrNull { it.id == share.id }
                shareJob?.cancel()
                closeShareBrowserClient()
                if (updated == null) {
                    closeShareBrowser()
                } else {
                    browsingShare = updated
                    loadShareDir(path.ifBlank { null })
                }
            }
            running.size
        }
    }

    fun addNetworkShareFromScan(hit: NetworkShareScanHit) {
        viewModelScope.launch {
            if (hit.protocol in setOf("SMB", "SFTP")) {
                networkShareScanStatus = "${hit.protocol} needs configuration before saving."
                return@launch
            }
            try {
                val saved = persistNetworkShare(
                    NetworkShareEntity(
                        name = hit.label,
                        protocol = hit.protocol,
                        address = hit.address,
                        port = hit.port,
                        anonymous = true,
                        useHttps = hit.protocol == "WEBDAV" && (hit.port == 443 || hit.port == 8443),
                        lastChecked = System.currentTimeMillis(),
                        lastStatus = "online",
                    ),
                ) { networkShareScanStatus = it }
                if (saved != null) {
                    networkShareScanStatus = "Saved ${saved.name}."
                    networkShareScanHits.remove(hit)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                networkShareScanStatus = "Save failed: ${e.message ?: "unknown error"}"
            }
        }
    }

    fun scanNetworkShares(cidrInput: String = networkShareScanCidr) {
        if (networkShareScanRunning) return
        val input = cidrInput.ifBlank { networkShareScanCidr }.trim()
        val enabledProtocols = networkShareScanProtocols.toSet()
        val protocolLabel = enabledProtocols.joinToString(", ")
        networkShareScanRunning = true
        networkShareScanHits.clear()
        networkShareScanProgress = null
        networkShareScanStatus = if (input.isBlank()) {
            "Scanning LAN hosts, then probing $protocolLabel."
        } else {
            "Scanning share services for $protocolLabel."
        }
        viewModelScope.launch(Dispatchers.IO) {
            val operationId = "share-scan-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Scanning for network shares",
                destination = "network",
            )
            var succeeded = false
            val ports = listOf("SMB" to 445, "FTP" to 21, "SFTP" to 22, "NFS" to 2049, "WEBDAV" to 80, "WEBDAV" to 443)
                .filter { it.first in enabledProtocols }
            val semaphore = Semaphore(64)
            val found = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            try {
                if (input.isBlank()) withContext(Dispatchers.Main) { refreshLanScan(force = false) }
                val typed = LanNetwork.targets(input, if (input.isBlank()) lanLinks() else emptyList())
                val targets = if (input.isBlank() && hostScanResults.isNotEmpty()) {
                    withContext(Dispatchers.Main) { hostScanResults.filter { it.isOnline }.map { it.ip } }
                } else {
                    (typed as? LanNetwork.Scope.Subnet)?.hosts.orEmpty()
                }
                if (targets.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        networkShareScanStatus = (typed as? LanNetwork.Scope.Refused)?.reason ?: "No host on this network answered."
                    }
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    networkShareScanStatus = "Scanning ${targets.size} host(s) for $protocolLabel."
                    networkShareScanProgress = 0f
                }
                val probes = targets.size * ports.size
                val probed = java.util.concurrent.atomic.AtomicInteger()
                coroutineScope {
                    targets.forEach { host ->
                        ports.forEach { (protocol, port) ->
                            launch {
                                semaphore.withPermit {
                                    val open = canConnect(host, port, timeoutMs = 700)
                                    val done = probed.incrementAndGet()
                                    withContext(Dispatchers.Main) { networkShareScanProgress = done.toFloat() / probes }
                                    if (open) {
                                        val key = "$host:$port"
                                        if (found.add(key)) {
                                            if (protocol == "SMB") {
                                                try {
                                                    val shares = enumerateSmbShares(host, port)
                                                    if (shares.isNotEmpty()) {
                                                        shares.forEach { shareName ->
                                                            withContext(Dispatchers.Main) {
                                                                networkShareScanHits.add(
                                                                    NetworkShareScanHit(
                                                                        address = host,
                                                                        protocol = protocol,
                                                                        port = port,
                                                                        label = "SMB Share: $shareName on $host",
                                                                        sharePath = shareName
                                                                    )
                                                                )
                                                            }
                                                        }
                                                    } else {
                                                        withContext(Dispatchers.Main) {
                                                            networkShareScanHits.add(NetworkShareScanHit(host, protocol, port))
                                                        }
                                                    }
                                                } catch(e: Exception) {
                                                    withContext(Dispatchers.Main) {
                                                        networkShareScanHits.add(NetworkShareScanHit(host, protocol, port))
                                                    }
                                                }
                                            } else {
                                                withContext(Dispatchers.Main) {
                                                    networkShareScanHits.add(NetworkShareScanHit(host, protocol, port))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    networkShareScanStatus = "Scan complete: ${networkShareScanHits.size} candidate share service(s)."
                }
                succeeded = true
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { networkShareScanRunning = false }
                LongOperationNotifications.finish(getApplication(), operationId, succeeded)
            }
        }
    }

    /**
     * Best-effort anonymous SRVSVC share enumeration for scan hits. Short timeouts (smbj's
     * defaults include an infinite socket read) so one stalled host can't wedge a scan worker;
     * any failure — guest login disabled, RPC blocked — just means the caller falls back to a
     * plain host hit. Hidden/admin shares (trailing "$") are skipped.
     */
    private suspend fun enumerateSmbShares(host: String, port: Int): List<String> = withContext(Dispatchers.IO) {
        val shares = mutableListOf<String>()
        try {
            val config = com.hierynomus.smbj.SmbConfig.builder()
                .withTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .withSoTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val client = com.hierynomus.smbj.SMBClient(config)
            client.connect(host, port.takeIf { it > 0 } ?: 445).use { connection ->
                connection.authenticate(com.hierynomus.smbj.auth.AuthenticationContext.anonymous()).use { session ->
                    val transport = com.rapid7.client.dcerpc.transport.SMBTransportFactories.SRVSVC.getTransport(session, config)
                    val srvsvc = com.rapid7.client.dcerpc.mssrvs.ServerService(transport)
                    val shareInfos = srvsvc.shares0
                    for (info in shareInfos) {
                        val shareName = info.netName
                        if (shareName != null && !shareName.endsWith("$")) {
                            shares.add(shareName)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Ignore error
        } catch (e: LinkageError) {
            // smbj-rpc is built against smbj 0.11.x while the app ships 0.13.x; if the ABI ever
            // drifts this surfaces as NoSuchMethodError — degrade to a plain host hit, not a crash.
        }
        shares
    }

    private fun canConnect(host: String, port: Int, timeoutMs: Int): Boolean = portProbe.open(host, port, timeoutMs)

    // ── Network share browser (real SMB/FTP/SFTP/WebDAV file operations) ──

    /** Resolve the share's login: linked credential profile first, then inline creds. */
    private suspend fun shareCredentials(share: NetworkShareEntity): Pair<String, String> {
        if (share.anonymous) return "" to ""
        share.authProfileId?.let { id ->
            repository.getAllProfiles().firstOrNull { it.id == id }?.let { p ->
                return p.username to (p.password ?: "")
            }
        }
        return share.username to share.password
    }

    /** An SFTP share's SSH login without its route: a key profile's key, else the user and password. */
    private suspend fun shareSshCredentials(share: NetworkShareEntity): SshCredentials {
        if (!share.anonymous && share.authProfileId != null) {
            val profile = repository.getAllProfiles().firstOrNull { it.id == share.authProfileId }
            if (profile != null && profile.authType == "key") {
                val key = repository.getAllKeys().find { it.alias == profile.keyAlias }
                    ?: throw java.io.IOException("Key \"${profile.keyAlias}\" for profile \"${profile.profileName}\" no longer exists.")
                return SshCredentials(share.address, share.port, profile.username, privateKeyPem = key.privateKey, certificate = key.certificate)
            }
        }
        val (user, pass) = shareCredentials(share)
        return ShareClients.sftpCredentials(share, user, pass)
    }

    /**
     * Build a protocol client for [share], over the route it takes now ([ShareRoute.now]), and say
     * which. SFTP shares honor key-based credential profiles.
     */
    private suspend fun routedShareClient(share: NetworkShareEntity): Pair<RemoteFsClient, ShareRoute> {
        val route = ShareRoute.now(repository, share)
        if (share.protocol.uppercase(Locale.ROOT) == "SFTP") return JschSftp(route.ssh(shareSshCredentials(share))) to route
        val (user, pass) = shareCredentials(share)
        return ShareClients.forShare(share, user, pass, route) to route
    }

    /** [routedShareClient]'s client alone, for a transfer's own connection. */
    private suspend fun shareFsClient(share: NetworkShareEntity): RemoteFsClient = routedShareClient(share).first

    /**
     * The cached browsing connection, dialing it on first use. [shareClientDialLock] serializes
     * the check-evict-dial-cache sequence: two cold callers (e.g. a directory load racing an
     * upload right after the browser opens) would otherwise both miss the cache, both dial, and
     * the loser's connection would be overwritten into a leak.
     */
    private suspend fun browserClient(share: NetworkShareEntity): RemoteFsClient {
        val requestedGeneration = shareBrowserGeneration
        return shareClientDialLock.withLock {
            if (requestedGeneration != shareBrowserGeneration || browsingShare?.id != share.id) {
                throw CancellationException("Share browser switched")
            }
            shareClient?.takeIf { shareClientShareId == share.id }?.let { return@withLock it }

            val stale = shareClient
            shareClient = null
            shareClientShareId = null
            // NonCancellable: these run when the browser was switched or the job is being torn down —
            // exactly when the calling job may already be cancelled, and a cancelled withContext would
            // skip the close and leak the connection.
            withContext(NonCancellable + Dispatchers.IO) { runCatching { stale?.close() } }

            val (client, route) = routedShareClient(share)
            if (requestedGeneration != shareBrowserGeneration || browsingShare?.id != share.id) {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { client.close() } }
                throw CancellationException("Share browser switched")
            }
            shareClient = client
            shareClientShareId = share.id
            shareClientRoute = route
            client
        }
    }

    private fun closeShareBrowserClient() {
        // Increment even when no client is cached: a dial may be blocked in shareFsClient and has
        // not assigned itself yet. Its post-dial generation check will close that stale connection.
        shareBrowserGeneration++
        val client = shareClient
        shareClient = null
        shareClientShareId = null
        shareClientRoute = ShareRoute.DIRECT
        // Its connection has ended, so the Files header's tunnel badge goes with it.
        LiveRoutes.end(LiveRoutes.BROWSER)
        if (client == null) return
        // Teardown can block on socket close, so it must leave the main thread — and it can't use
        // viewModelScope because that is already cancelled when onCleared calls this. Reuse the
        // process-owned session cleanup scope instead of an unstructured GlobalScope coroutine.
        TerminalSessionManager.scope.launch(Dispatchers.IO) { runCatching { client.close() } }
    }

    /** Shortcut entry point; DB-first so cold starts and stale shortcuts behave (see connectTerminalByServerId). */
    fun openShareBrowserById(id: Int) {
        viewModelScope.launch {
            val share = repository.getAllNetworkShares().firstOrNull { it.id == id }
            if (share == null) {
                shortcutTargetMissingToast(R.string.shortcut_share_missing)
                return@launch
            }
            navigateTo(Screen.SFTP)
            openShareBrowser(share)
        }
    }

    fun openShareBrowser(share: NetworkShareEntity, startPath: String? = null) {
        if (browsingShare?.id == share.id) {
            if (startPath != null) loadShareDir(startPath)
            return
        }
        runCatching { ShortcutHelper.pushNetworkShareShortcut(getApplication(), share) }
        shareJob?.cancel()
        closeShareBrowserClient()
        browsingShare = share
        sharePath = ""
        shareEntries = emptyList()
        shareError = null
        shareStatus = null
        loadShareBookmarks(share.id)
        loadShareDir(startPath)
    }

    fun closeShareBrowser() {
        shareJob?.cancel()
        closeShareBrowserClient()
        browsingShare = null
        sharePath = ""
        shareEntries = emptyList()
        shareError = null
        shareStatus = null
        shareBookmarks.clear()
        shareSelected.clear()
        shareSearchClear()
        edittingShareFile = null
    }

    fun loadShareDir(path: String? = null, clearError: Boolean = true) {
        val share = browsingShare ?: return
        shareJob?.cancel()
        shareJob = viewModelScope.launch {
            shareLoading = true
            if (clearError) shareError = null
            try {
                val client = browserClient(share)
                val target = (path ?: sharePath.ifBlank { ShareClients.startPath(share, client) }).ifBlank { "/" }
                val listing = client.list(target)
                if (browsingShare?.id != share.id) return@launch  // browser switched; discard.
                // The listing came over this route: the Files header's badge says so while it lasts.
                LiveRoutes.record(LiveRoutes.share(share.id), LiveRoutes.BROWSER, shareClientRoute.tunnelId)
                shareEntries = sortEntriesBy(listing, shareSortOption)
                sharePath = target
                // A directory change ends any active selection — the names no longer apply here.
                shareSelected.clear()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (browsingShare?.id == share.id) {
                    shareError = e.message ?: "Share error"
                    LiveRoutes.drop(LiveRoutes.share(share.id), LiveRoutes.BROWSER)
                }
            } finally {
                if (shareJob == coroutineContext[Job]) shareLoading = false
            }
        }
    }

    fun shareNavigateInto(name: String) = loadShareDir(joinPath(sharePath, name))

    fun shareNavigateUp() {
        val parent = sharePath.trimEnd('/').substringBeforeLast('/', "")
        loadShareDir(parent.ifBlank { "/" })
    }

    /** Run one mutation on the browsed share, then refresh without clobbering the banner. */
    private fun shareMutate(successStatus: String, op: suspend (RemoteFsClient) -> Unit) {
        val share = browsingShare ?: return
        if (shareOpRunning) return
        viewModelScope.launch {
            shareOpRunning = true
            try {
                op(browserClient(share))
                if (browsingShare?.id != share.id) return@launch
                shareError = null
                shareStatus = successStatus
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (browsingShare?.id == share.id) shareError = e.message ?: "Share operation failed"
            } finally {
                shareOpRunning = false
            }
            if (browsingShare?.id == share.id) loadShareDir(sharePath, clearError = false)
        }
    }

    /** True for protocols the in-app browser can actually open (NFS/CUSTOM are save-only). */
    fun isShareBrowsable(share: NetworkShareEntity): Boolean =
        share.protocol.uppercase(Locale.ROOT) in setOf("SMB", "FTP", "SFTP", "WEBDAV")

    fun shareMkdir(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        shareMutate("Created folder \"$trimmed\"") { it.mkdir(joinPath(sharePath, trimmed)) }
    }

    fun shareRename(file: SftpFile, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank() || trimmed == file.name) return
        shareMutate("Renamed to \"$trimmed\"") {
            it.rename(joinPath(sharePath, file.name), joinPath(sharePath, trimmed), file.isDirectory)
        }
    }

    fun shareDelete(file: SftpFile) {
        shareMutate("Deleted \"${file.name}\"") { it.delete(joinPath(sharePath, file.name), file.isDirectory) }
    }

    /** Download a file from the browsed share into a SAF-picked destination. */
    fun shareDownload(remoteName: String, uri: android.net.Uri, context: android.content.Context) {
        val share = browsingShare ?: return
        val remotePath = joinPath(sharePath, remoteName)
        viewModelScope.launch {
            shareTransferRunning = true
            try {
                shareDownloadInner(share, remoteName, remotePath, uri, context)
            } finally {
                shareTransferRunning = false
            }
        }
    }

    /** Returns true when the download completed; failures are logged to the transfer row. */
    private suspend fun shareDownloadInner(
        share: NetworkShareEntity,
        remoteName: String,
        remotePath: String,
        uri: android.net.Uri,
        context: android.content.Context,
    ): Boolean {
        val transferId = addTransfer(-share.id, shareEndpointLabel(share), "Download", remoteName, remotePath)
        // A dedicated connection, not the shared browsing one: the download must keep running
        // (and the browser must stay responsive) when the user navigates to another share or
        // closes the browser mid-transfer — closing the browsing client used to kill it.
        var client: RemoteFsClient? = null
        try {
            val transferClient = shareFsClient(share)
            client = transferClient
            activeTransferAborters[transferId] = { transferClient.cancelActiveTransfers() }
            val bytes = downloadToDevice(transferClient, context, uri, remotePath, transferId)
            finishSftpTransfer(transferId, SftpTransferStatus.Success, bytes, bytes, "Downloaded $bytes bytes")
            if (browsingShare?.id == share.id) shareStatus = "Downloaded \"$remoteName\""
            return true
        } catch (e: CancellationException) {
            discardDeviceDocument(context, uri)
            throw e
        } catch (e: Exception) {
            // A failed/cancelled SAF write is not a usable download. Remove the partial document
            // instead of leaving a corrupt file beside a transfer row that says it failed.
            discardDeviceDocument(context, uri)
            if (browsingShare?.id == share.id) shareError = e.message ?: "Download failed"
            finishSftpTransfer(transferId, SftpTransferStatus.Failure, message = e.message ?: "Download failed")
            return false
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { client?.close() } }
        }
    }

    /** Upload device files (SAF picker) into the browsed share's current directory. */
    fun shareUploadMany(uris: List<android.net.Uri>, context: android.content.Context) {
        val share = browsingShare ?: return
        val picked = uris.distinct()
        if (picked.isEmpty()) return
        val destDir = sharePath.ifBlank { "/" }
        viewModelScope.launch {
            shareTransferRunning = true
            var ok = 0
            var firstErr: String? = null
            // One dedicated connection for the whole batch (not the shared browsing client), so
            // uploads keep running when the user browses elsewhere or closes the share browser.
            var client: RemoteFsClient? = null
            val batchId = beginTransferBatch(picked.size)
            try {
                val transferClient = shareFsClient(share)
                client = transferClient
                for ((index, uri) in picked.withIndex()) {
                    val name = pickedUploadName(context, uri, index)
                    val remotePath = joinPath(destDir, name)
                    val stagedPath = transferStagingPath(remotePath)
                    val transferId = addTransfer(-share.id, shareEndpointLabel(share), "Upload", name, remotePath, sourceUri = uri.toString())
                    activeTransferAborters[transferId] = { transferClient.cancelActiveTransfers() }
                    try {
                        val totalBytes = uploadDeviceFile(transferClient, context, uri, stagedPath, transferId)
                        commitStagedRemoteFile(client, stagedPath, remotePath)
                        ok++
                        finishSftpTransfer(transferId, SftpTransferStatus.Success, totalBytes, totalBytes, "Uploaded")
                    } catch (e: CancellationException) {
                        discardStagedFile(client, stagedPath)
                        throw e
                    } catch (e: Exception) {
                        discardStagedFile(client, stagedPath)
                        val msg = e.message ?: "upload failed"
                        if (firstErr == null) firstErr = "$name: $msg"
                        finishSftpTransfer(transferId, SftpTransferStatus.Failure, message = msg)
                    }
                    advanceTransferBatch(batchId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Reached only when the share connection itself couldn't be built.
                if (firstErr == null) firstErr = e.message ?: "share connection failed"
            } finally {
                shareTransferRunning = false
                endTransferBatch(batchId)
                withContext(NonCancellable + Dispatchers.IO) { runCatching { client?.close() } }
            }
            if (browsingShare?.id == share.id) {
                shareError = firstErr?.let { "Upload failed: $it" }
                shareStatus = if (firstErr == null) "Uploaded $ok file(s)" else "Uploaded $ok of ${picked.size} file(s) — see error"
                loadShareDir(destDir, clearError = false)
            }
        }
    }

    private fun shareEndpointLabel(share: NetworkShareEntity): String = "${share.name} (${share.protocol})"

    // ── Share browser: sort (parity with the SFTP Files tab) ──
    var shareSortOption by mutableStateOf(SftpSortOption.NameAsc); private set
    fun chooseShareSortOption(option: SftpSortOption) {
        shareSortOption = option
        shareEntries = sortEntriesBy(shareEntries, option)
        saveSetting("share_sort", option.name)
    }

    // ── Share browser: multi-select + batch actions ──
    /** Names within [sharePath] selected for a bulk action; non-empty ⇒ selection mode. */
    val shareSelected = mutableStateListOf<String>()
    val shareSelectionMode: Boolean get() = shareSelected.isNotEmpty()
    fun shareToggleSelect(name: String) {
        if (name in shareSelected) shareSelected.remove(name) else shareSelected.add(name)
    }
    fun shareSelectAll() {
        shareSelected.clear()
        shareSelected.addAll(shareEntries.map { it.name })
    }
    fun shareClearSelection() = shareSelected.clear()

    /** Stage every selected entry on the cross-endpoint clipboard (copy or cut). */
    fun shareClipSelection(move: Boolean) {
        val share = browsingShare ?: return
        if (shareSelected.isEmpty()) return
        val byName = shareEntries.associateBy { it.name }
        val refs = shareSelected.mapNotNull { name ->
            byName[name]?.let { f ->
                RemoteFileRef(
                    shareId = share.id,
                    sourceLabel = shareEndpointLabel(share),
                    dir = sharePath.ifBlank { "/" },
                    name = f.name,
                    isDirectory = f.isDirectory,
                    size = f.size,
                )
            }
        }
        stageCrossRefs(refs, move)
        clearLocalSftpClipboard()
        val verb = if (move) "Cut" else "Copied"
        shareStatus = "$verb ${refs.size} item(s) — paste in a folder here, another share, or the SFTP tab"
        shareSelected.clear()
    }

    /** Delete every selected entry, sequentially, refreshing once at the end. */
    fun shareDeleteSelected() {
        val share = browsingShare ?: return
        if (shareSelected.isEmpty() || shareOpRunning) return
        val byName = shareEntries.associateBy { it.name }
        val targets = shareSelected.mapNotNull { byName[it] }
        viewModelScope.launch {
            shareOpRunning = true
            var ok = 0
            var firstErr: String? = null
            try {
                val client = browserClient(share)
                for (f in targets) {
                    try {
                        client.delete(joinPath(sharePath, f.name), f.isDirectory)
                        ok++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (firstErr == null) firstErr = "${f.name}: ${e.message}"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (firstErr == null) firstErr = e.message
            } finally {
                shareOpRunning = false
            }
            if (browsingShare?.id == share.id) {
                shareSelected.clear()
                shareError = firstErr?.let { "Delete failed: $it" }
                shareStatus = if (firstErr == null) "Deleted $ok item(s)" else "Deleted $ok of ${targets.size} — see error"
                loadShareDir(sharePath, clearError = false)
            }
        }
    }

    /** Download every selected file into a SAF-picked destination folder (folders are skipped). */
    fun shareDownloadSelectedToFolder(names: List<String>, treeUri: android.net.Uri, context: android.content.Context) {
        val share = browsingShare ?: return
        val byName = shareEntries.associateBy { it.name }
        val files = names.mapNotNull { byName[it] }.filter { !it.isDirectory }
        if (files.isEmpty()) return
        viewModelScope.launch {
            shareTransferRunning = true
            var ok = 0
            var firstErr: String? = null
            val batchId = beginTransferBatch(files.size)
            try {
                for (f in files) {
                    try {
                        val destUri = createDocumentInTree(context, treeUri, f.name)
                        // Inner logs its own failures to the transfer row; only count real successes.
                        if (shareDownloadInner(share, f.name, joinPath(sharePath, f.name), destUri, context)) {
                            ok++
                        } else if (firstErr == null) {
                            firstErr = "${f.name}: see transfer log"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (firstErr == null) firstErr = "${f.name}: ${e.message}"
                    }
                    advanceTransferBatch(batchId)
                }
            } finally {
                shareTransferRunning = false
                endTransferBatch(batchId)
            }
            if (browsingShare?.id == share.id) {
                shareSelected.clear()
                shareError = firstErr?.let { "Download failed: $it" }
                shareStatus = if (firstErr == null) "Downloaded $ok file(s)" else "Downloaded $ok of ${files.size} — see error"
            }
        }
    }

    // ── Share browser: live filter (non-recursive) + recursive search ──
    var shareSearchActive by mutableStateOf(false)
    var shareSearchQuery by mutableStateOf("")
    var shareSearchWildcard by mutableStateOf(false)
    var shareSearchRecursive by mutableStateOf(false); private set
    var shareSearchRunning by mutableStateOf(false); private set
    var shareSearchResults by mutableStateOf<List<SftpSearchHit>?>(null); private set
    var shareSearchTruncated by mutableStateOf(false); private set
    private var shareSearchJob: Job? = null

    fun shareSearchToggleRecursive() {
        shareSearchRecursive = !shareSearchRecursive
        shareSearchResults = null
        shareSearchTruncated = false
    }

    fun shareSearchClear() {
        shareSearchActive = false
        shareSearchQuery = ""
        shareSearchResults = null
        shareSearchTruncated = false
        shareSearchJob?.cancel()
    }

    /**
     * Recursive share search: walk the tree from the current folder via list() (RemoteFsClient has
     * no server-side find), matching names by substring or glob. Bounded to keep a huge tree from
     * running away — capped result count and directory-visit budget.
     */
    fun runShareSearch() {
        val share = browsingShare ?: return
        val query = shareSearchQuery.trim()
        if (query.isBlank()) return
        shareSearchJob?.cancel()
        shareSearchTruncated = false
        val matcher: (String) -> Boolean =
            if (shareSearchWildcard) { val rx = globToRegexVm(query); { n -> rx.matches(n) } }
            else { { n -> n.contains(query, ignoreCase = true) } }
        shareSearchJob = viewModelScope.launch {
            shareSearchRunning = true
            shareSearchResults = null
            val hits = mutableListOf<SftpSearchHit>()
            val maxHits = 500
            var dirBudget = 4000
            try {
                val client = browserClient(share)
                val queue = ArrayDeque<String>()
                queue.add(sharePath.ifBlank { "/" })
                while (queue.isNotEmpty() && hits.size < maxHits && dirBudget > 0) {
                    val dir = queue.removeFirst()
                    dirBudget--
                    val listing = try { client.list(dir) } catch (_: Exception) { continue }
                    if (browsingShare?.id != share.id) return@launch
                    for (f in listing) {
                        val full = joinPath(dir, f.name)
                        if (matcher(f.name)) {
                            hits.add(SftpSearchHit(full, f.isDirectory))
                            if (hits.size >= maxHits) { shareSearchTruncated = true; break }
                        }
                        if (f.isDirectory) queue.add(full)
                    }
                }
                if (queue.isNotEmpty() && hits.size >= maxHits) shareSearchTruncated = true
                shareSearchResults = hits.sortedBy { it.path.lowercase(Locale.ROOT) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (browsingShare?.id == share.id) shareError = e.message ?: "Search failed"
                shareSearchResults = emptyList()
            } finally {
                shareSearchRunning = false
            }
        }
    }

    /** Glob → Regex for share wildcard search (mirrors the SFTP tab's globToRegex). */
    private fun globToRegexVm(glob: String): Regex {
        val sb = StringBuilder("(?i)")
        for (c in glob) when (c) {
            '*' -> sb.append(".*")
            '?' -> sb.append('.')
            '.', '(', ')', '+', '|', '^', '$', '@', '%', '{', '}', '[', ']', '\\' -> sb.append('\\').append(c)
            else -> sb.append(c)
        }
        return Regex(sb.toString())
    }

    // ── Share browser: in-app text file editing (parity with openSftpFileForEdit) ──
    var edittingShareFile by mutableStateOf<SftpFile?>(null)
    /** The open share editor's unsaved text, kept here so locking or a rotation cannot lose it. */
    val shareEditorDraft = EditorDraftSlot()
    var shareSaving by mutableStateOf(false); private set
    private val shareEditMaxBytes = 5L * 1024 * 1024   // guard against opening a huge binary as text

    fun openShareFileForEdit(file: SftpFile) {
        val share = browsingShare ?: return
        if (file.isDirectory) return
        if (file.size > shareEditMaxBytes) {
            shareError = "File is too large to edit in-app (${formatBytes(file.size)})."
            return
        }
        val remotePath = joinPath(sharePath, file.name)
        viewModelScope.launch {
            shareError = null
            try {
                val bytes = withContext(Dispatchers.IO) {
                    val out = java.io.ByteArrayOutputStream()
                    browserClient(share).downloadTo(remotePath, out)
                    out.toByteArray()
                }
                if (browsingShare?.id != share.id) return@launch
                edittingShareFile = file.copy(content = String(bytes, Charsets.UTF_8))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                shareError = e.message ?: "Could not open file for editing"
            }
        }
    }

    // ── In-app image preview (SFTP + Shares) ──────────────────────────────────────────────────
    // Streams the remote file into a transient in-memory buffer, decodes a display-sized bitmap
    // (subsampled to ≤IMAGE_PREVIEW_MAX_DIMENSION px), and lets the raw bytes go immediately —
    // only the small rendered bitmap stays referenced until the viewer closes. That keeps big
    // photos viewable without a persistent cache or a trip through another app.

    data class RemoteImagePreview(
        val name: String,
        val sizeBytes: Long,
        val bitmap: android.graphics.Bitmap? = null,
        val error: String? = null,
        /** 0..1 while downloading when the total size is known. */
        val progress: Float? = null,
    )

    var imagePreview by mutableStateOf<RemoteImagePreview?>(null)
        private set
    private var imagePreviewJob: Job? = null

    /** Raw-download ceiling. The buffer is transient, but a runaway file could still eat the heap. */
    private val imagePreviewMaxBytes = 64L * 1024 * 1024

    private val imagePreviewExtensions =
        setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")

    /** True for filenames the in-app image viewer will attempt to decode. */
    fun isImageFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in imagePreviewExtensions
    }

    fun closeImagePreview() {
        imagePreviewJob?.cancel()
        imagePreviewJob = null
        imagePreview = null // drops the only reference to the decoded bitmap
    }

    fun openSftpImagePreview(file: SftpFile) {
        val path = joinPath(sftpPath, file.name)
        loadImagePreview(file.name, file.size) { out, onProgress ->
            (sftpClientOrNull() ?: throw IllegalStateException("No SFTP connection"))
                .downloadTo(path, out, onProgress)
        }
    }

    fun openShareImagePreview(file: SftpFile) {
        val share = browsingShare ?: return
        val path = joinPath(sharePath, file.name)
        loadImagePreview(file.name, file.size) { out, onProgress ->
            browserClient(share).downloadTo(path, out, onProgress)
        }
    }

    private fun loadImagePreview(
        name: String,
        sizeBytes: Long,
        download: suspend (java.io.OutputStream, (Long, Long) -> Unit) -> Unit,
    ) {
        if (sizeBytes > imagePreviewMaxBytes) {
            imagePreview = RemoteImagePreview(
                name, sizeBytes,
                error = "Too large to preview (${formatBytes(sizeBytes)}; limit " +
                    "${formatBytes(imagePreviewMaxBytes)}) — use Download to Device.",
            )
            return
        }
        imagePreviewJob?.cancel()
        imagePreview = RemoteImagePreview(name, sizeBytes)
        imagePreviewJob = viewModelScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    val out = java.io.ByteArrayOutputStream(sizeBytes.coerceIn(0, imagePreviewMaxBytes).toInt())
                    download(out) { done, total ->
                        val denominator = if (total > 0) total else sizeBytes
                        val current = imagePreview
                        if (denominator > 0 && current?.name == name && current.bitmap == null) {
                            imagePreview = current.copy(progress = (done.toFloat() / denominator).coerceIn(0f, 1f))
                        }
                    }
                    decodeSampledBitmap(out.toByteArray()) // raw bytes go out of scope right here
                }
                imagePreview = imagePreview?.takeIf { it.name == name }?.copy(
                    bitmap = bitmap,
                    progress = null,
                    error = if (bitmap == null) "Couldn't decode $name as an image." else null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                imagePreview = imagePreview?.takeIf { it.name == name }
                    ?.copy(error = e.message ?: "Preview failed", progress = null)
            }
        }
    }

    // ── Open a remote file with the device's own viewer apps ─────────────────────────────────
    // Streams the file into a FileProvider-exposed cache subdirectory and fires ACTION_VIEW, so
    // videos (and any format the device has an app for) open in the system player without OmniTerm
    // bundling one. The cache dir is cleared on each new open; nothing accumulates.

    var openWithBusy by mutableStateOf(false)
        private set
    private val openWithMaxBytes = 256L * 1024 * 1024

    fun openSftpFileWithDevice(file: SftpFile, context: android.content.Context) {
        val path = joinPath(sftpPath, file.name)
        openRemoteFileWithDevice(file.name, file.size, context, onStatus = { sftpStatus = it }) { out, onProgress ->
            (sftpClientOrNull() ?: throw IllegalStateException("No SFTP connection"))
                .downloadTo(path, out, onProgress)
        }
    }

    fun openShareFileWithDevice(file: SftpFile, context: android.content.Context) {
        val share = browsingShare ?: return
        val path = joinPath(sharePath, file.name)
        openRemoteFileWithDevice(file.name, file.size, context, onStatus = { shareStatus = it }) { out, onProgress ->
            browserClient(share).downloadTo(path, out, onProgress)
        }
    }

    private fun openRemoteFileWithDevice(
        name: String,
        sizeBytes: Long,
        context: android.content.Context,
        onStatus: (String) -> Unit,
        download: suspend (java.io.OutputStream, (Long, Long) -> Unit) -> Unit,
    ) {
        if (openWithBusy) return
        if (sizeBytes > openWithMaxBytes) {
            onStatus("Too large to open here (${formatBytes(sizeBytes)}) — use Download to Device.")
            return
        }
        val appContext = context.applicationContext
        openWithBusy = true
        viewModelScope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    val dir = java.io.File(appContext.cacheDir, "remote-previews")
                    dir.mkdirs()
                    dir.listFiles()?.forEach { it.delete() }
                    val safeName = name.substringAfterLast('/').substringAfterLast('\\').ifBlank { "file" }
                    val file = java.io.File(dir, safeName)
                    file.outputStream().use { out ->
                        download(out) { done, total ->
                            val denominator = if (total > 0) total else sizeBytes
                            if (denominator > 0) {
                                onStatus("Preparing $safeName… ${(done * 100 / denominator).toInt()}%")
                            }
                        }
                    }
                    file
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    appContext, "${appContext.packageName}.fileprovider", target,
                )
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                val view = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = android.content.Intent.createChooser(view, "Open ${target.name} with…")
                    .apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
                appContext.startActivity(chooser)
                onStatus("Opened ${target.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: android.content.ActivityNotFoundException) {
                onStatus("No app on this device can open ${name.substringAfterLast('.')} files.")
            } catch (e: Exception) {
                onStatus("Open failed: ${e.message}")
            } finally {
                openWithBusy = false
            }
        }
    }

    /**
     * Decode [bytes] subsampled so neither dimension exceeds [maxDimension] — bounded memory for
     * arbitrarily large photos, and safely under the GPU texture-size limit. Null when the bytes
     * aren't a decodable image (wrong extension, unsupported codec on this API level).
     */
    private fun decodeSampledBitmap(bytes: ByteArray, maxDimension: Int = IMAGE_PREVIEW_MAX_DIMENSION): android.graphics.Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /** Write edited text back to the share, then refresh. [onSaved] runs on verified success. */
    fun shareSaveText(file: SftpFile, text: String, onSaved: () -> Unit) {
        val share = browsingShare ?: return
        val remotePath = joinPath(sharePath, file.name)
        viewModelScope.launch {
            shareSaving = true
            shareError = null
            try {
                val bytes = text.toByteArray(Charsets.UTF_8)
                withContext(Dispatchers.IO) {
                    browserClient(share).uploadStream(
                        remotePath,
                        java.io.ByteArrayInputStream(bytes),
                        bytes.size.toLong(),
                    )
                }
                if (browsingShare?.id != share.id) return@launch
                shareStatus = "Saved ${file.name}"
                onSaved()
                loadShareDir(sharePath, clearError = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                shareError = "Save failed: ${e.message}"
            } finally {
                shareSaving = false
            }
        }
    }

    // ── Cross-endpoint copy/paste ──

    /** Stage one browsed-share entry on the cross-endpoint clipboard (appends while staging). */
    fun shareClipFile(file: SftpFile, move: Boolean) {
        val share = browsingShare ?: return
        val ref = RemoteFileRef(
            shareId = share.id,
            sourceLabel = shareEndpointLabel(share),
            dir = sharePath.ifBlank { "/" },
            name = file.name,
            isDirectory = file.isDirectory,
            size = file.size,
        )
        stageCrossRefs(listOf(ref), move)
        // A share staging replaces any same-server SFTP staging (the two would be ambiguous).
        clearLocalSftpClipboard()
        shareStatus = "${if (move) "Cut" else "Copied"} \"${file.name}\" — paste in a folder here, another share, or the SFTP tab"
    }

    private fun stageCrossRefs(refs: List<RemoteFileRef>, move: Boolean) {
        crossClipboard = if (crossClipboardIsMove != move) refs else {
            (crossClipboard + refs).distinctBy { "${it.serverId}|${it.shareId}|${it.dir}|${it.name}" }
        }
        crossClipboardIsMove = move
    }

    fun clearCrossClipboard() {
        crossClipboard = emptyList()
        crossClipboardIsMove = false
    }

    /** True when the staged SFTP clipboard can be pasted server-side on the selected host. */
    val sftpClipboardIsLocal: Boolean
        get() = sftpClipboard.isNotEmpty() && sftpClipboardServerId == selectedServerId

    /** Paste bar entry point for the SFTP Files tab: server-side when local, streamed otherwise. */
    fun pasteIntoSftp() {
        val srv = selectedServer ?: return
        if (sftpClipboardIsLocal) {
            sftpBeginPaste()
            return
        }
        pasteCrossTo(destServer = srv, destShare = null, destDir = sftpPath.ifBlank { "/" })
    }

    /** Paste bar entry point for the share browser. */
    fun pasteIntoShare() {
        val share = browsingShare ?: return
        pasteCrossTo(destServer = null, destShare = share, destDir = sharePath.ifBlank { "/" })
    }

    /**
     * Copy (or move) every staged clipboard file into [destDir] on the destination endpoint,
     * streaming each file through the device. Folders are copied recursively only when the user
     * has opted in ([crossPasteRecurseFolders]); otherwise they're skipped and reported. A move
     * within the same share collapses to a rename (files and folders alike).
     */
    private fun pasteCrossTo(destServer: ServerEntity?, destShare: NetworkShareEntity?, destDir: String) {
        if (crossPasteRunning) return
        val refs = crossClipboard
        if (refs.isEmpty()) return
        val isMove = crossClipboardIsMove
        val destLabel = destServer?.name ?: destShare?.let(::shareEndpointLabel).orEmpty()
        viewModelScope.launch {
            crossPasteRunning = true
            crossPasteProgress = null
            var copiedFiles = 0
            val sourceClients = mutableMapOf<String, RemoteFsClient>()
            var destClient: RemoteFsClient? = null
            var ok = 0
            var skippedDirs = 0
            var firstErr: String? = null
            val batchId = beginTransferBatch(refs.size)
            try {
                // Every client here is owned by this paste — deliberately NOT the shared browsing
                // connection, so the transfer survives the user switching shares or closing the
                // browser mid-paste (closing the browsing client used to abort it).
                destClient = when {
                    destServer != null -> sftpClientFor(destServer)
                    destShare != null -> shareFsClient(destShare)
                    else -> return@launch
                }
                val recurse = crossPasteRecurseFolders
                for (ref in refs) {
                    // finally-based advance so `continue` paths (self-paste, skipped folder) and
                    // failures all still count the item as processed for the "X of N" banner.
                    try {
                    val srcPath = joinPath(ref.dir, ref.name)
                    val destPath = joinPath(destDir, ref.name)
                    if (srcPath == destPath && ((destShare != null && ref.shareId == destShare.id) || (destServer != null && ref.serverId == destServer.id))) {
                        continue  // pasted onto itself; nothing to do.
                    }
                    // A move within the same share (file or folder) is just a rename — no data travels.
                    if (isMove && destShare != null && ref.shareId == destShare.id) {
                        try {
                            destClient.rename(srcPath, destPath, ref.isDirectory)
                            ok++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (firstErr == null) firstErr = "${ref.name}: ${e.message ?: "move failed"}"
                        }
                        continue
                    }
                    val sourceKey = "${ref.serverId}|${ref.shareId}"
                    val src = sourceClients.getOrPut(sourceKey) { clientForRef(ref) }

                    if (ref.isDirectory) {
                        if (!recurse) { skippedDirs++; continue }
                        try {
                            val filesCopied = copyTreeBetween(src, srcPath, destClient, destPath, ref.name, destLabel, isMove)
                            if (isMove) deleteTree(src, srcPath)
                            ok++
                            copiedFiles += filesCopied
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (firstErr == null) firstErr = "${ref.name}: ${e.message ?: "folder copy failed"}"
                        }
                        continue
                    }

                    crossPasteProgress = ref.name
                    val stagedDestPath = transferStagingPath(destPath)
                    val transferId = addTransfer(
                        endpointId = ref.shareId?.let { -it } ?: ref.serverId ?: 0,
                        endpointName = ref.sourceLabel,
                        direction = if (isMove) "Move" else "Copy",
                        name = ref.name,
                        remotePath = "$destLabel:$destPath",
                    )
                    activeTransferAborters[transferId] = {
                        src.cancelActiveTransfers()
                        destClient.cancelActiveTransfers()
                    }
                    try {
                        val copied = streamCopyBetween(src, srcPath, destClient, stagedDestPath, ref.size, transferId)
                        commitStagedRemoteFile(destClient, stagedDestPath, destPath)
                        if (isMove) src.delete(srcPath, false)
                        ok++
                        copiedFiles++
                        finishSftpTransfer(transferId, SftpTransferStatus.Success, copied, copied, "${if (isMove) "Moved" else "Copied"} $copied bytes to $destLabel")
                    } catch (e: CancellationException) {
                        discardStagedFile(destClient, stagedDestPath)
                        throw e
                    } catch (e: Exception) {
                        discardStagedFile(destClient, stagedDestPath)
                        val msg = e.message ?: "copy failed"
                        if (firstErr == null) firstErr = "${ref.name}: $msg"
                        finishSftpTransfer(transferId, SftpTransferStatus.Failure, message = msg)
                    }
                    } finally {
                        advanceTransferBatch(batchId)
                    }
                }
                val summary = buildString {
                    append(if (isMove) "Moved" else "Copied")
                    append(" $ok of ${refs.size} item(s) to $destLabel")
                    if (recurse && copiedFiles > 0) append(" ($copiedFiles file(s) total)")
                    if (skippedDirs > 0) append(" — $skippedDirs folder(s) skipped (enable \"Include folders\" to copy them)")
                }
                if (destShare != null) {
                    shareError = firstErr
                    shareStatus = summary
                } else {
                    sftpError = firstErr
                    sftpStatus = summary
                }
                // A fully successful paste consumes the clipboard — for moves (the sources are
                // gone) and for copies (pasting the same thing twice is almost never intended;
                // re-copying is one tap). Partial failures keep it staged for a retry.
                if (firstErr == null) {
                    clearCrossClipboard()
                    sftpClearClipboard()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = "Paste failed: ${e.message}"
                if (destShare != null) shareError = msg else sftpError = msg
            } finally {
                crossPasteRunning = false
                crossPasteProgress = null
                endTransferBatch(batchId)
                withContext(NonCancellable + Dispatchers.IO) {
                    sourceClients.values.forEach { runCatching { it.close() } }
                    runCatching { destClient?.close() }
                }
            }
            // Refresh whichever destination view the user is (still) looking at.
            if (destShare != null && browsingShare?.id == destShare.id) loadShareDir(destDir, clearError = false)
            if (destServer != null) refreshSftpIfStillViewing(destServer.id, destDir)
            // After a move, the source listing changed too — refresh it if it's on screen.
            if (isMove) {
                val srcShareId = refs.firstNotNullOfOrNull { it.shareId }
                if (srcShareId != null && srcShareId != destShare?.id && browsingShare?.id == srcShareId) {
                    loadShareDir(sharePath, clearError = false)
                }
                val srcServerId = refs.firstNotNullOfOrNull { it.serverId }
                if (srcServerId != null && srcServerId != destServer?.id) {
                    refreshSftpIfStillViewing(srcServerId, refs.first { it.serverId == srcServerId }.dir)
                }
            }
        }
    }

    /** Open a one-off client for the clipboard entry's source endpoint. */
    private suspend fun clientForRef(ref: RemoteFileRef): RemoteFsClient = when {
        ref.serverId != null -> {
            val srv = repository.getAllServers().firstOrNull { it.id == ref.serverId }
                ?: throw java.io.IOException("The source server no longer exists.")
            sftpClientFor(srv)
        }
        ref.shareId != null -> {
            val share = repository.getAllNetworkShares().firstOrNull { it.id == ref.shareId }
                ?: throw java.io.IOException("The source share no longer exists.")
            shareFsClient(share)
        }
        else -> throw java.io.IOException("Invalid clipboard entry.")
    }

    /**
     * Copy one file between two endpoints by piping the download straight into the upload — no
     * temp file, no full-file buffering — so a copy is bounded only by bandwidth, never by device
     * storage or memory (multi-GB files work). The two legs run as concurrent coroutines joined by
     * a 1 MiB pipe; [expectedSize] (from the source listing) sizes the progress bar and, for
     * protocols that want a Content-Length, the upload.
     *
     * A mid-stream source failure closes the pipe, which the uploader sees as EOF — so the byte
     * count is verified afterwards and a short copy fails loudly instead of leaving a silently
     * truncated file at the destination marked as success.
     */
    private suspend fun streamCopyBetween(
        src: RemoteFsClient,
        srcPath: String,
        dest: RemoteFsClient,
        destPath: String,
        expectedSize: Long,
        transferId: String,
    ): Long = withContext(Dispatchers.IO) {
        val pipeIn = java.io.PipedInputStream(1 shl 20)
        val pipeOut = java.io.PipedOutputStream(pipeIn)
        var downloaded = 0L
        try {
            coroutineScope {
                val downloader = launch {
                    try {
                        downloaded = src.downloadTo(srcPath, pipeOut) { done, total ->
                            if (transferId in cancelledTransferIds) throw TransferCancelledException()
                            updateSftpTransferProgress(transferId, done, if (total > 0) total else expectedSize)
                        }
                    } finally {
                        // Unblocks the uploader's read; on failure it sees EOF and the size check
                        // below turns that into an error.
                        runCatching { pipeOut.close() }
                    }
                }
                try {
                    dest.uploadStream(destPath, pipeIn, expectedSize)
                } finally {
                    // If the upload died first, unblock a writer stuck on a full pipe.
                    runCatching { pipeIn.close() }
                }
                downloader.join()
            }
        } finally {
            runCatching { pipeIn.close() }
        }
        if (expectedSize > 0 && downloaded != expectedSize) {
            throw java.io.IOException("Source stream ended early: got $downloaded of $expectedSize bytes.")
        }
        downloaded
    }

    /**
     * Return a hidden sibling used for an in-flight upload/copy. The user-visible destination is
     * left untouched until every expected byte has arrived.
     */
    private fun transferStagingPath(destPath: String): String {
        val parent = destPath.substringBeforeLast('/', "").ifBlank { "/" }
        val name = destPath.substringAfterLast('/').take(80)
        return joinPath(parent, ".$name.omniterm-part-${UUID.randomUUID()}")
    }

    /**
     * Commit a completely written staging file without destroying an existing destination first.
     * Protocols do not agree on rename-overwrite semantics, so an existing file is moved aside,
     * the stage is installed, and the old file is deleted only after that succeeds. A failed commit
     * restores the old name best-effort and always removes the staging artifact.
     */
    private suspend fun commitStagedRemoteFile(client: RemoteFsClient, stagedPath: String, destPath: String) {
        val parent = destPath.substringBeforeLast('/', "").ifBlank { "/" }
        val destName = destPath.substringAfterLast('/')
        val exists = client.list(parent).any { it.name == destName && !it.isDirectory }
        val backupPath = if (exists) transferStagingPath("$destPath.previous") else null
        try {
            if (backupPath != null) client.rename(destPath, backupPath, false)
            try {
                client.rename(stagedPath, destPath, false)
            } catch (e: Exception) {
                if (backupPath != null) runCatching { client.rename(backupPath, destPath, false) }
                throw e
            }
            if (backupPath != null) runCatching { client.delete(backupPath, false) }
        } catch (e: CancellationException) {
            discardStagedFile(client, stagedPath)
            throw e
        } catch (e: Exception) {
            discardStagedFile(client, stagedPath)
            throw e
        }
    }

    /**
     * Recursively copy a directory tree between two endpoints. Creates [destPath], then walks
     * [srcPath] breadth-first, streaming each file with [streamCopyBetween] and recursing into
     * subfolders. Each file is one row in the transfer log; [crossPasteProgress] shows the
     * running per-folder position. Returns the number of files copied. A symlink loop is bounded
     * by [maxDepth] rather than followed forever.
     */
    private suspend fun copyTreeBetween(
        src: RemoteFsClient,
        srcPath: String,
        dest: RemoteFsClient,
        destPath: String,
        rootName: String,
        destLabel: String,
        isMove: Boolean,
        depth: Int = 0,
        maxDepth: Int = 40,
    ): Int {
        if (depth > maxDepth) throw java.io.IOException("Folder nesting too deep (>$maxDepth) — aborting to avoid a symlink loop.")
        // mkdir is idempotent enough here: a pre-existing dir on the destination is fine (merge).
        runCatching { dest.mkdir(destPath) }
        var files = 0
        val entries = src.list(srcPath)
        for (entry in entries) {
            val childSrc = joinPath(srcPath, entry.name)
            val childDest = joinPath(destPath, entry.name)
            if (entry.isDirectory) {
                files += copyTreeBetween(src, childSrc, dest, childDest, "$rootName/${entry.name}", destLabel, isMove, depth + 1, maxDepth)
            } else {
                crossPasteProgress = "$rootName/${entry.name}"
                val transferId = addTransfer(0, destLabel, if (isMove) "Move" else "Copy", "$rootName/${entry.name}", "$destLabel:$childDest")
                activeTransferAborters[transferId] = {
                    src.cancelActiveTransfers()
                    dest.cancelActiveTransfers()
                }
                val stagedChildDest = transferStagingPath(childDest)
                try {
                    val copied = streamCopyBetween(src, childSrc, dest, stagedChildDest, entry.size, transferId)
                    commitStagedRemoteFile(dest, stagedChildDest, childDest)
                    finishSftpTransfer(transferId, SftpTransferStatus.Success, copied, copied, "Copied $copied bytes")
                    files++
                } catch (e: CancellationException) {
                    discardStagedFile(dest, stagedChildDest)
                    throw e
                } catch (e: Exception) {
                    discardStagedFile(dest, stagedChildDest)
                    finishSftpTransfer(transferId, SftpTransferStatus.Failure, message = e.message ?: "copy failed")
                    throw e  // fail the whole folder so a move never deletes a partially-copied tree.
                }
            }
        }
        return files
    }

    /** Depth-first delete of a tree (used to finish a folder move). Files first, then the dirs. */
    private suspend fun deleteTree(client: RemoteFsClient, path: String, depth: Int = 0, maxDepth: Int = 40) {
        if (depth > maxDepth) return
        val entries = runCatching { client.list(path) }.getOrDefault(emptyList())
        for (entry in entries) {
            val child = joinPath(path, entry.name)
            if (entry.isDirectory) deleteTree(client, child, depth + 1, maxDepth)
            else runCatching { client.delete(child, false) }
        }
        runCatching { client.delete(path, true) }
    }

    // ── SFTP (real ChannelSftp) ──
    private suspend fun sftpClientOrNull(): JschSftp? =
        selectedServer?.let { JschSftp(buildCredentials(it), interactiveAuthFor(it.name)) }

    private suspend fun sftpClientFor(server: ServerEntity): JschSftp =
        JschSftp(buildCredentials(server), interactiveAuthFor(server.name))

    // ── Dual-pane: a second, independent SFTP browser (pane B) ──
    // Kept separate from the primary SFTP state so the two panes never clobber each other. Pane B is
    // read/copy oriented: it lists a second host and stages files onto the cross-endpoint clipboard,
    // which pastes into the primary pane (or vice-versa) via the existing streamed copy.
    var dualPaneEnabled by mutableStateOf(false); private set
    var paneBServerId by mutableStateOf<Int?>(null); private set
    var paneBPath by mutableStateOf(""); private set
    var paneBEntries by mutableStateOf<List<SftpFile>>(emptyList()); private set
    var paneBLoading by mutableStateOf(false); private set
    var paneBError by mutableStateOf<String?>(null); private set
    private var paneBJob: Job? = null

    fun toggleDualPane() {
        dualPaneEnabled = !dualPaneEnabled
        if (dualPaneEnabled && paneBServerId == null) {
            // Default pane B to a different host than the primary SFTP one, if there is one.
            paneBServerId = servers.value.firstOrNull { it.id != selectedServerId }?.id
                ?: servers.value.firstOrNull()?.id
            paneBServerId?.let { loadPaneB(null) }
        }
    }

    fun paneBSelectServer(serverId: Int) {
        if (paneBServerId == serverId) return
        paneBServerId = serverId
        paneBPath = ""
        paneBEntries = emptyList()
        paneBError = null
        loadPaneB(null)
    }

    fun loadPaneB(path: String?) {
        val srv = servers.value.firstOrNull { it.id == paneBServerId } ?: return
        paneBJob?.cancel()
        paneBJob = viewModelScope.launch {
            paneBLoading = true
            paneBError = null
            try {
                val client = sftpClientFor(srv)
                val target = (path ?: paneBPath.ifBlank { client.home() }).ifBlank { "/" }
                val listing = client.list(target)
                if (paneBServerId != srv.id) return@launch
                paneBEntries = sortEntriesBy(listing, sftpSortOption)
                paneBPath = target
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (paneBServerId == srv.id) paneBError = e.message?.let(::cleanSshError) ?: "Could not list folder"
            } finally {
                paneBLoading = false
            }
        }
    }

    fun paneBNavigateInto(name: String) = loadPaneB(joinPath(paneBPath, name))
    fun paneBNavigateUp() {
        val parent = paneBPath.trimEnd('/').substringBeforeLast('/', "")
        loadPaneB(parent.ifBlank { "/" })
    }

    /** Stage a pane-B entry on the cross-endpoint clipboard so it can be pasted into the other pane. */
    fun paneBClipFile(file: SftpFile, move: Boolean) {
        val srv = servers.value.firstOrNull { it.id == paneBServerId } ?: return
        val ref = RemoteFileRef(
            serverId = srv.id,
            sourceLabel = srv.name,
            dir = paneBPath.ifBlank { "/" },
            name = file.name,
            isDirectory = file.isDirectory,
            size = file.size,
        )
        stageCrossRefs(listOf(ref), move)
        clearLocalSftpClipboard()
        sftpStatus = "${if (move) "Cut" else "Copied"} \"${file.name}\" from ${srv.name} — paste in the other pane"
    }

    private fun joinPath(base: String, name: String): String =
        if (base == "/" || base.isEmpty()) "/$name" else "$base/$name"

    private val sftpSessionPaths = mutableMapOf<Int, String>()

    private fun sortSftpEntries(entries: List<SftpFile>): List<SftpFile> = sortEntriesBy(entries, sftpSortOption)

    /** Order a directory listing by [option]. Shared by the SFTP Files tab and the Shares browser. */
    private fun sortEntriesBy(entries: List<SftpFile>, option: SftpSortOption): List<SftpFile> {
        val nameComparator = compareBy<SftpFile> { it.name.lowercase(Locale.ROOT) }
            .thenBy { it.name }
        val base = when (option) {
            SftpSortOption.NameAsc ->
                compareByDescending<SftpFile> { it.isDirectory }.then(nameComparator)
            SftpSortOption.NameDesc ->
                compareByDescending<SftpFile> { it.isDirectory }
                    .thenByDescending { it.name.lowercase(Locale.ROOT) }
                    .thenByDescending { it.name }
            SftpSortOption.ModifiedAsc ->
                compareByDescending<SftpFile> { it.isDirectory }
                    .thenBy { it.modTimeSeconds }
                    .then(nameComparator)
            SftpSortOption.ModifiedDesc ->
                compareByDescending<SftpFile> { it.isDirectory }
                    .thenByDescending { it.modTimeSeconds }
                    .then(nameComparator)
            SftpSortOption.SizeAsc ->
                compareByDescending<SftpFile> { it.isDirectory }
                    .thenBy { it.size }
                    .then(nameComparator)
            SftpSortOption.SizeDesc ->
                compareByDescending<SftpFile> { it.isDirectory }
                    .thenByDescending { it.size }
                    .then(nameComparator)
            SftpSortOption.TypeFoldersFirst ->
                compareByDescending<SftpFile> { it.isDirectory }.then(nameComparator)
            SftpSortOption.TypeFilesFirst ->
                compareBy<SftpFile> { it.isDirectory }.then(nameComparator)
        }
        return entries.sortedWith(base)
    }

    fun ensureSftpLoadedForSelectedServer() {
        val srv = selectedServer ?: return
        if (sftpLoadedServerId == srv.id && (sftpPath.isNotBlank() || sftpEntries.isNotEmpty() || sftpLoading)) return
        sftpLoadedServerId = srv.id
        sftpPath = ""
        sftpEntries = emptyList()
        sftpSelected.clear()
        sftpError = null
        sftpSearchClear()
        loadSftpBookmarks()
        loadSftp(sftpSessionPaths[srv.id]?.takeIf { it.isNotBlank() })
    }

    fun loadSftp(path: String? = null, clearError: Boolean = true): Job {
        sftpJob?.cancel()
        sftpJob = viewModelScope.launch {
            val targetServerId = selectedServerId
            val srv = selectedServer ?: return@launch
            val client = sftpClientFor(srv)
            sftpLoading = true
            // Mutating ops (paste/delete/save) manage their own error+status banner and then ask for
            // a refresh — they pass clearError=false so this reload doesn't wipe the message.
            if (clearError) sftpError = null
            try {
                val target = path ?: sftpPath.ifBlank { client.home() }
                val listing = client.list(target)
                if (selectedServerId != targetServerId) return@launch  // host changed; discard.
                // Navigating somewhere else invalidates the query/results; a same-path refresh
                // (mkdir/delete/paste reloads) keeps the search bar as-is.
                if (target != sftpPath) sftpSearchClear()
                val entries = if (showSftpFolderSizes) {
                    enrichSftpFolderSizes(srv, target, listing)
                } else {
                    listing
                }
                sftpEntries = sortSftpEntries(entries)
                sftpPath = target
                sftpLoadedServerId = srv.id
                sftpSessionPaths[srv.id] = target
                // Drop any selection that no longer refers to entries in the new listing.
                val names = listing.mapTo(HashSet()) { it.name }
                sftpSelected.retainAll { it in names }
            } catch (e: CancellationException) {
                // A newer navigation cancelled this one (common on high-latency hosts). This is not
                // an error — swallow it so "StandaloneCoroutine was cancelled" never reaches the UI.
                throw e
            } catch (e: Exception) {
                if (selectedServerId == targetServerId) sftpError = e.message?.let(::cleanSshError) ?: "SFTP error"
            } finally {
                // Only the job that's still current should clear the spinner; a cancelled one bows out.
                if (sftpJob == coroutineContext[Job]) sftpLoading = false
            }
        }
        return requireNotNull(sftpJob)
    }

    private suspend fun enrichSftpFolderSizes(
        srv: ServerEntity,
        currentPath: String,
        listing: List<SftpFile>,
    ): List<SftpFile> {
        val directories = listing.filter { it.isDirectory }
        if (directories.isEmpty() || !RemoteCommands.hasUnixShell(hostOs(srv))) return listing

        val paths = directories.map { joinPath(currentPath, it.name) }
        val script = buildString {
            // `du` recurses, so one unreachable network mount under a listed directory blocks it
            // forever and the whole folder-size pass never returns. Per-directory bound: a wedged
            // subtree costs that one size, and every other directory still gets a number. See
            // RemoteCommands.OT_HELPER for why `timeout` is guarded rather than assumed.
            append(RemoteCommands.OT_HELPER)
            append("for p in ")
            append(paths.joinToString(" ") { shellQuote(it) })
            append("; do ")
            append("b=${'$'}(ot 10 du -sb -- \"${'$'}p\" 2>/dev/null | awk '{print ${'$'}1}'); ")
            append("if [ -z \"${'$'}b\" ]; then k=${'$'}(ot 10 du -sk -- \"${'$'}p\" 2>/dev/null | awk '{print ${'$'}1}'); ")
            append("[ -n \"${'$'}k\" ] && b=${'$'}((k * 1024)); fi; ")
            append("[ -n \"${'$'}b\" ] && printf '%s\\t%s\\n' \"${'$'}b\" \"${'$'}p\"; ")
            append("done")
        }
        val out = executeSshCommand(srv, script)
        if (out.startsWith("SSH Error")) return listing

        val sizesByPath = out
            .lineSequence()
            .mapNotNull { line ->
                val parts = line.split('\t', limit = 2)
                val bytes = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                val remotePath = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                remotePath to bytes
            }
            .toMap()

        if (sizesByPath.isEmpty()) return listing
        return listing.map { file ->
            if (file.isDirectory) {
                file.copy(size = sizesByPath[joinPath(currentPath, file.name)] ?: file.size)
            } else {
                file
            }
        }
    }

    /** Reset to the home directory (used when the selected server changes). */
    fun sftpReset() {
        sftpLoadedServerId = null
        sftpPath = ""
        sftpEntries = emptyList()
        sftpSelected.clear()
        sftpError = null
        sftpSearchClear()
        loadSftpBookmarks()
        loadSftp()
    }

    /** Close the search bar and drop the query and any recursive results. */
    fun sftpSearchClear() {
        sftpSearchJob?.cancel()
        sftpSearchActive = false
        sftpSearchQuery = ""
        sftpSearchResults = null
        sftpSearchRunning = false
        sftpSearchTruncated = false
    }

    /** Recursive off→on keeps the current query; on→off drops the host-side results. */
    fun sftpSearchToggleRecursive() {
        sftpSearchRecursive = !sftpSearchRecursive
        if (!sftpSearchRecursive) {
            sftpSearchJob?.cancel()
            sftpSearchResults = null
            sftpSearchRunning = false
            sftpSearchTruncated = false
        }
    }

    /**
     * Recursive search: runs `find` under the current directory over an exec channel, so matching
     * happens host-side and only matching paths cross the wire. Without the wildcard toggle the
     * query becomes a case-insensitive substring (`*q*`); with it, the query is the glob verbatim.
     * Respects [sftpSudo] so protected trees (e.g. /etc) are searchable too.
     */
    fun runSftpSearch() {
        val srv = selectedServer ?: return
        val q = sftpSearchQuery.trim()
        if (q.isEmpty()) return
        sftpSearchJob?.cancel()
        sftpSearchJob = viewModelScope.launch {
            if (!requireUnixShell(srv, "Searching files") { sftpError = it }) return@launch
            val operationId = "file-search-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Searching files for “$q”",
                destination = "transfers",
            )
            var succeeded = false
            sftpSearchRunning = true
            sftpSearchResults = null
            sftpSearchTruncated = false
            sftpError = null
            try {
                val base = sftpPath.ifBlank { "/" }
                val pattern = if (sftpSearchWildcard) q else "*$q*"
                // Type-tag each hit ('d'/'f' + tab + path) so the UI can render folders distinctly;
                // the while-read loop is POSIX sh, no GNU find -printf needed.
                val script = "find ${shellQuote(base)} -iname ${shellQuote(pattern)} 2>/dev/null | " +
                    "head -n ${SFTP_SEARCH_MAX_HITS + 1} | " +
                    "while IFS= read -r p; do " +
                    "if [ -d \"\$p\" ]; then printf 'd\\t%s\\n' \"\$p\"; else printf 'f\\t%s\\n' \"\$p\"; fi; " +
                    "done"
                val out = if (sftpSudo)
                    executeSshCommand(srv, RemoteCommands.sudoShWrap(script, srv.sudoPassword), stdin = RemoteCommands.sudoStdin(srv.sudoPassword))
                else
                    executeSshCommand(srv, script)
                if (out.startsWith("SSH Error")) { sftpError = out; return@launch }
                RemoteCommands.searchSudoFailure(out)?.let { sftpError = it; return@launch }
                val hits = out.lineSequence()
                    .mapNotNull { line ->
                        val tab = line.indexOf('\t')
                        if (tab <= 0) return@mapNotNull null
                        val hitPath = line.substring(tab + 1).trim()
                        // `find` emits the base dir itself when it matches the pattern; skip it.
                        if (hitPath.isEmpty() || hitPath == base) return@mapNotNull null
                        SftpSearchHit(hitPath, line.startsWith("d"))
                    }
                    .toList()
                sftpSearchTruncated = hits.size > SFTP_SEARCH_MAX_HITS
                sftpSearchResults = hits.take(SFTP_SEARCH_MAX_HITS)
                succeeded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sftpError = e.message ?: "Search failed"
            } finally {
                if (sftpSearchJob == coroutineContext[Job]) sftpSearchRunning = false
                LongOperationNotifications.finish(getApplication(), operationId, succeeded)
            }
        }
    }

    /**
     * Loads the star list for the selected host: only what the user saved. Five suggested folders
     * used to fill an empty list, and the first star then saved all five as that host's bookmarks,
     * so the same list turned up on whichever host was starred next.
     */
    private fun loadSftpBookmarks() {
        val srv = selectedServer ?: return
        sftpBookmarksServerId = srv.id
        sftpBookmarks.clear()
        viewModelScope.launch {
            val saved = repository.getSetting("sftp_bookmarks_${srv.id}").orEmpty()
                .split("|||").filter { it.isNotBlank() }
            if (sftpBookmarksServerId != srv.id) return@launch
            sftpBookmarks.clear()
            sftpBookmarks.addAll(saved)
        }
    }

    // The star edits the stored row, as the Bookmarks tab does, so it can never write one host's
    // list under another.
    fun addSftpBookmark(path: String) {
        val srv = selectedServer ?: return
        saveEndpointBookmark(srv.id, null, path)
    }

    fun removeSftpBookmark(path: String) {
        val srv = selectedServer ?: return
        removeEndpointBookmark(EndpointBookmark(srv.id, null, srv.name, path))
    }

    // ── Endpoint-scoped bookmarks (Bookmarks tab) ──
    // Bookmarks belong to a specific SSH host or network share, stored per endpoint:
    // "sftp_bookmarks_{serverId}" (the historical format) and "share_bookmarks_{shareId}".
    // The Bookmarks tab shows them all; unavailable endpoints render greyed and unclickable.

    data class EndpointBookmark(
        val serverId: Int?,
        val shareId: Int?,
        val endpointName: String,
        val path: String,
    )

    val allBookmarks = mutableStateListOf<EndpointBookmark>()

    /** Bookmarked paths for the share being browsed (drives the star in the share browser). */
    val shareBookmarks = mutableStateListOf<String>()

    fun loadAllBookmarks() {
        viewModelScope.launch {
            val result = mutableListOf<EndpointBookmark>()
            for (srv in repository.getAllServers()) {
                val raw = repository.getSetting("sftp_bookmarks_${srv.id}") ?: continue
                raw.split("|||").filter { it.isNotBlank() }
                    .forEach { result.add(EndpointBookmark(srv.id, null, srv.name, it)) }
            }
            for (share in repository.getAllNetworkShares()) {
                val raw = repository.getSetting("share_bookmarks_${share.id}") ?: continue
                raw.split("|||").filter { it.isNotBlank() }
                    .forEach { result.add(EndpointBookmark(null, share.id, shareEndpointLabel(share), it)) }
            }
            allBookmarks.clear()
            allBookmarks.addAll(result)
        }
    }

    private fun loadShareBookmarks(shareId: Int) {
        viewModelScope.launch {
            val raw = repository.getSetting("share_bookmarks_$shareId")
            shareBookmarks.clear()
            shareBookmarks.addAll(raw.orEmpty().split("|||").filter { it.isNotBlank() })
        }
    }

    fun addShareBookmark(path: String) {
        val share = browsingShare ?: return
        val normalized = path.ifBlank { "/" }
        if (normalized in shareBookmarks) return
        shareBookmarks.add(normalized)
        viewModelScope.launch {
            repository.insertSetting("share_bookmarks_${share.id}", shareBookmarks.joinToString("|||"))
        }
        shareStatus = "Bookmarked $normalized"
    }

    fun removeShareBookmark(path: String) {
        val share = browsingShare ?: return
        if (!shareBookmarks.remove(path)) return
        viewModelScope.launch {
            repository.insertSetting("share_bookmarks_${share.id}", shareBookmarks.joinToString("|||"))
        }
    }

    /** Remove a bookmark from whichever endpoint owns it, then refresh the unified list. */
    fun removeEndpointBookmark(bookmark: EndpointBookmark) {
        viewModelScope.launch {
            val key = when {
                bookmark.serverId != null -> "sftp_bookmarks_${bookmark.serverId}"
                bookmark.shareId != null -> "share_bookmarks_${bookmark.shareId}"
                else -> return@launch
            }
            val remaining = repository.getSetting(key).orEmpty()
                .split("|||").filter { it.isNotBlank() && it != bookmark.path }
            repository.insertSetting(key, remaining.joinToString("|||"))
            allBookmarks.remove(bookmark)
            // Keep the per-endpoint lists that drive the star toggles in sync.
            if (bookmark.serverId != null && bookmark.serverId == sftpBookmarksServerId) sftpBookmarks.remove(bookmark.path)
            if (bookmark.shareId == browsingShare?.id) shareBookmarks.remove(bookmark.path)
        }
    }

    /**
     * Create a bookmark on an explicitly chosen server or share (Bookmarks tab add, clone and
     * edit flows). When [replacing] is set the old bookmark is removed first, so an edit that
     * moves a bookmark between endpoints behaves as one operation.
     */
    fun saveEndpointBookmark(serverId: Int?, shareId: Int?, path: String, replacing: EndpointBookmark? = null) {
        if (serverId == null && shareId == null) return
        val normalized = path.trim().ifBlank { "/" }
        viewModelScope.launch {
            replacing?.let { old ->
                val oldKey = when {
                    old.serverId != null -> "sftp_bookmarks_${old.serverId}"
                    old.shareId != null -> "share_bookmarks_${old.shareId}"
                    else -> null
                }
                if (oldKey != null) {
                    val remaining = repository.getSetting(oldKey).orEmpty()
                        .split("|||").filter { it.isNotBlank() && it != old.path }
                    repository.insertSetting(oldKey, remaining.joinToString("|||"))
                    if (old.serverId != null && old.serverId == sftpBookmarksServerId) sftpBookmarks.remove(old.path)
                    if (old.shareId != null && old.shareId == browsingShare?.id) shareBookmarks.remove(old.path)
                }
            }
            val key = if (serverId != null) "sftp_bookmarks_$serverId" else "share_bookmarks_$shareId"
            val existing = repository.getSetting(key).orEmpty().split("|||").filter { it.isNotBlank() }
            if (normalized !in existing) {
                repository.insertSetting(key, (existing + normalized).joinToString("|||"))
            }
            // Keep the per-endpoint lists that drive the star toggles in sync.
            if (serverId != null && serverId == sftpBookmarksServerId && normalized !in sftpBookmarks) sftpBookmarks.add(normalized)
            if (shareId != null && shareId == browsingShare?.id && normalized !in shareBookmarks) shareBookmarks.add(normalized)
            loadAllBookmarks()
        }
    }

    /**
     * Follow a bookmark to its endpoint. Availability is enforced by the UI (greyed rows), but
     * re-checked here so a stale tap can't dial an offline endpoint.
     */
    fun openEndpointBookmark(bookmark: EndpointBookmark) {
        viewModelScope.launch {
            when {
                bookmark.serverId != null -> {
                    val online = servers.value.any { it.id == bookmark.serverId && it.status == "online" }
                    if (!online) return@launch
                    selectedServerId = bookmark.serverId
                    activeSftpTab = 1
                    // If this host's SFTP state isn't loaded yet, the tab's ensure-effect will
                    // reset and issue its own loadSftp of the session path, cancelling ours —
                    // seed the session path so either load lands on the bookmark.
                    sftpSessionPaths[bookmark.serverId] = bookmark.path
                    loadSftp(bookmark.path)
                }
                bookmark.shareId != null -> {
                    val share = repository.getAllNetworkShares().firstOrNull { it.id == bookmark.shareId } ?: return@launch
                    if (shareUnavailable(share)) return@launch
                    activeSftpTab = 2
                    openShareBrowser(share, startPath = bookmark.path)
                }
            }
        }
    }

    fun sftpCd(name: String) = loadSftp(joinPath(sftpPath, name))

    fun sftpHome() {
        sftpPath = ""
        loadSftp(null)
    }

    fun sftpUp() {
        if (sftpPath.isNotEmpty() && sftpPath != "/") {
            loadSftp(sftpPath.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" })
        }
    }

    fun sftpMkdir(name: String) {
        val srv = selectedServer
        viewModelScope.launch {
            try {
                val err = if (sftpSudo && srv != null)
                    runSftpSudo(srv, "mkdir -- ${shellQuote(joinPath(sftpPath, name))}")
                else { sftpClientOrNull()?.mkdir(joinPath(sftpPath, name)); null }
                if (err != null) { sftpError = err; return@launch }
                sftpStatus = "Created \"$name\"${sudoTag()}"
                loadSftp(sftpPath)  // reload only on success — loadSftp clears sftpError.
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = e.message ?: "Create failed" }
        }
    }

    /** Create the empty file [name] in this folder and open it in the editor; an existing file is never touched. */
    fun sftpNewFile(name: String) {
        if (sftpFileCreation != null) return
        val srv = selectedServer ?: run {
            sftpError = "Select a host before creating a file."
            return
        }
        if (sftpEntries.any { it.name == name }) {
            sftpError = "\"$name\" already exists here."
            return
        }
        val directory = sftpPath
        val sudo = sftpSudo
        val path = joinPath(directory, name)
        sftpError = null
        sftpStatus = null
        sftpFileCreation = "Creating \"$name\" on ${srv.name}…"
        viewModelScope.launch {
            try {
                // A subshell: a failed redirect on `:` would end the shell before the message.
                val err = if (sudo)
                    runSftpSudo(srv, "(set -C; : > ${shellQuote(path)}) 2>/dev/null || echo ${shellQuote("Cannot create \"$name\" here.")}")
                else { sftpClientFor(srv).createFile(path); null }
                if (err != null) { sftpError = err; return@launch }
                sftpStatus = "Created \"$name\" on ${srv.name}${if (sudo) " (sudo)" else ""}"
                if (!isSftpLocation(srv.id, directory, sudo)) return@launch
                loadSftp(directory, clearError = false).join()
                if (!isSftpLocation(srv.id, directory, sudo) || sftpError != null) return@launch
                openSftpFileForEdit(sftpEntries.firstOrNull { it.name == name } ?: SftpFile(name, isDirectory = false, size = 0, modDate = ""))?.join()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = "Could not create \"$name\" on ${srv.name}: ${e.message ?: "Create failed"}" }
            finally { sftpFileCreation = null }
        }
    }

    private fun isSftpLocation(serverId: Int, directory: String, sudo: Boolean): Boolean =
        selectedServer?.id == serverId && sftpPath == directory && sftpSudo == sudo

    /**
     * The file name [sftpArchiveSelection] would write for this selection, so the UI can warn before
     * silently replacing an existing archive. Null when the name is timestamped (multi-item
     * selections), which can never collide.
     */
    fun plannedArchiveName(format: String, only: SftpFile? = null): String? {
        val names = if (only != null) listOf(only.name) else sftpSelected.toList()
        if (names.size != 1) return null
        val ext = when (format) { "zip" -> "zip"; "tar" -> "tar"; "7z" -> "7z"; else -> "tar.gz" }
        return "${names.first().substringBeforeLast('.', names.first())}.$ext"
    }

    /**
     * Create an archive from the current selection (or a single [only] entry) in the current folder,
     * server-side via the host's zip/tar/7z. [format] is "zip" | "tar.gz" | "tar" | "7z". Refreshes on success.
     */
    fun sftpArchiveSelection(format: String, only: SftpFile? = null) {
        val srv = selectedServer ?: return
        val names = if (only != null) listOf(only.name) else sftpSelected.toList()
        if (names.isEmpty()) return
        val ext = when (format) { "zip" -> "zip"; "tar" -> "tar"; "7z" -> "7z"; else -> "tar.gz" }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date())
        val base = if (names.size == 1) names.first().substringBeforeLast('.', names.first()) else "archive-$stamp"
        val archiveName = "$base.$ext"
        viewModelScope.launch {
            if (!requireUnixShell(srv, "Creating archives") { sftpError = it }) return@launch
            val operationId = "archive-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Creating $archiveName",
                destination = "transfers",
            )
            var succeeded = false
            sftpError = null
            try {
                val cmd = RemoteCommands.archiveCreate(sftpPath.ifBlank { "." }, archiveName, names, format)
                val out = executeSshCommand(srv, if (sftpSudo) RemoteCommands.sudoShWrap(cmd, srv.sudoPassword) else cmd,
                    stdin = if (sftpSudo) RemoteCommands.sudoStdin(srv.sudoPassword) else null)
                val err = sftpReadError(out)
                if (err != null) { sftpError = "Archive failed: $err"; return@launch }
                sftpClearSelection()
                sftpStatus = "Created $archiveName${sudoTag()}"
                succeeded = true
                loadSftp(sftpPath)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = "Archive failed: ${e.message}" }
            finally { LongOperationNotifications.finish(getApplication(), operationId, succeeded) }
        }
    }

    /** Extract an archive file into a same-named subfolder, server-side. */
    fun sftpExtractArchive(file: SftpFile) {
        val srv = selectedServer ?: return
        viewModelScope.launch {
            if (!requireUnixShell(srv, "Extracting archives") { sftpError = it }) return@launch
            val operationId = "extract-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Extracting ${file.name}",
                destination = "transfers",
            )
            var succeeded = false
            sftpError = null
            try {
                val cmd = RemoteCommands.archiveExtract(sftpPath.ifBlank { "." }, file.name)
                val out = executeSshCommand(srv, if (sftpSudo) RemoteCommands.sudoShWrap(cmd, srv.sudoPassword) else cmd,
                    stdin = if (sftpSudo) RemoteCommands.sudoStdin(srv.sudoPassword) else null)
                val err = sftpReadError(out)
                if (err != null) { sftpError = "Extract failed: $err"; return@launch }
                sftpStatus = "Extracted ${file.name}${sudoTag()}"
                succeeded = true
                loadSftp(sftpPath)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = "Extract failed: ${e.message}" }
            finally { LongOperationNotifications.finish(getApplication(), operationId, succeeded) }
        }
    }

    /** The folder "Measure size" last measured and its result; the dialog shows it until dismissed. */
    var sftpMeasuredFolder by mutableStateOf<Pair<String, RemoteParsers.FolderSize>?>(null)

    /**
     * Measures one folder with `du`. A listing shows a folder's index size ("4.0 KB" for a folder
     * holding 80 GB), so this answers the question people open a file browser to ask. Host only: a
     * network share has no shell to run it on.
     */
    fun measureSftpFolderSize(file: SftpFile) {
        val srv = selectedServer ?: return
        viewModelScope.launch {
            if (!requireUnixShell(srv, "Measuring folder sizes") { sftpError = it }) return@launch
            val operationId = "measure-${UUID.randomUUID()}"
            LongOperationNotifications.start(getApplication(), operationId, "Measuring ${file.name}")
            var succeeded = false
            sftpError = null
            try {
                val out = executeSshCommand(srv, RemoteCommands.folderSize(joinPath(sftpPath, file.name)))
                val size = RemoteParsers.parseFolderSize(out)
                if (size == null) {
                    // No number at all: the path is gone, or the host has no `du`. Saying so beats
                    // reporting zero, which would read as "this folder is empty".
                    sftpError = "Could not measure \"${file.name}\" — the host refused or has no `du`."
                    return@launch
                }
                sftpMeasuredFolder = file.name to size
                succeeded = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = "Could not measure \"${file.name}\": ${e.message}" }
            finally { LongOperationNotifications.finish(getApplication(), operationId, succeeded) }
        }
    }

    /** True for filenames the in-app extractor understands (zip / tar variants / 7z / rar). */
    fun isArchiveFile(name: String): Boolean {
        val l = name.lowercase()
        return l.endsWith(".zip") || l.endsWith(".tar.gz") || l.endsWith(".tgz") || l.endsWith(".tar") ||
            l.endsWith(".tar.bz2") || l.endsWith(".tbz2") || l.endsWith(".tar.xz") || l.endsWith(".txz") ||
            l.endsWith(".7z") || l.endsWith(".rar")
    }

    fun sftpDelete(file: SftpFile) {
        val srv = selectedServer
        viewModelScope.launch {
            try {
                val err = if (sftpSudo && srv != null)
                    runSftpSudo(srv, "rm -rf -- ${shellQuote(joinPath(sftpPath, file.name))}")
                else { sftpClientOrNull()?.delete(joinPath(sftpPath, file.name), file.isDirectory); null }
                if (err != null) { sftpError = err; return@launch }
                sftpStatus = "Deleted \"${file.name}\"${sudoTag()}"
                loadSftp(sftpPath)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = e.message ?: "Delete failed" }
        }
    }

    fun sftpRename(file: SftpFile, newName: String) {
        val srv = selectedServer
        viewModelScope.launch {
            try {
                val from = joinPath(sftpPath, file.name)
                val to = joinPath(sftpPath, newName)
                val err = if (sftpSudo && srv != null)
                    runSftpSudo(srv, "mv -- ${shellQuote(from)} ${shellQuote(to)}")
                else { sftpClientOrNull()?.rename(from, to); null }
                if (err != null) { sftpError = err; return@launch }
                sftpStatus = "Renamed to \"$newName\"${sudoTag()}"
                loadSftp(sftpPath)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = e.message ?: "Rename failed" }
        }
    }

    /** Open a file for editing: read its text and stash it on [edittingSftpFile]. */
    fun openSftpFileForEdit(file: SftpFile): Job? {
        val srv = selectedServer ?: return null
        val directory = sftpPath
        val sudo = sftpSudo
        return viewModelScope.launch {
            if (!isSftpLocation(srv.id, directory, sudo)) return@launch
            sftpError = null
            try {
                val path = joinPath(directory, file.name)
                val text = if (sudo) {
                    // SFTP can't elevate; read protected files with `sudo cat` over an exec channel.
                    val out = executeSshCommand(srv, RemoteCommands.sudoReadCommand(path, srv.sudoPassword), stdin = RemoteCommands.sudoStdin(srv.sudoPassword))
                    sftpReadError(out)?.let { sftpError = it; return@launch }
                    // Everything before the marker is sudo's, not the file's. Without this the
                    // lecture sudo prints on first use is prepended to the file, shown in the
                    // editor, and written back on save.
                    RemoteParsers.parseSudoRead(out) ?: run {
                        sftpError = out.trim().ifBlank { "Could not read ${file.name} as root." }
                        return@launch
                    }
                } else {
                    sftpClientFor(srv).readText(path)
                }
                if (!isSftpLocation(srv.id, directory, sudo)) return@launch
                edittingSftpFilePath = file.name
                edittingSftpFile = file.copy(content = text)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = e.message }
        }
    }

    // ── Multi-select + copy / cut / move ──
    fun sftpToggleSelect(name: String) {
        if (name in sftpSelected) sftpSelected.remove(name) else sftpSelected.add(name)
    }

    fun sftpSelectAll() {
        sftpSelected.clear()
        // Visible rows only: with dotfiles hidden, selecting rows the user cannot see would let a
        // bulk delete or move act on them unseen.
        sftpSelected.addAll(sftpVisibleEntries.map { it.name })
    }

    fun sftpClearSelection() = sftpSelected.clear()

    /** Stage the current selection on the clipboard. [move] = cut (the originals are removed on paste). */
    fun sftpClipSelection(move: Boolean) {
        if (sftpSelected.isEmpty()) return
        val srv = selectedServer
        sftpClipboardGeneration++
        sftpClipboard = sftpSelected.map { joinPath(sftpPath, it) }
        sftpClipboardIsMove = move
        sftpClipboardServerId = srv?.id
        clearPendingSftpPaste()
        // Mirror the staging onto the cross-endpoint clipboard so the same copy/cut can be pasted
        // into a network share's browser or onto a different host, not just back on this server.
        if (srv != null) {
            val byName = sftpEntries.associateBy { it.name }
            crossClipboard = sftpSelected.mapNotNull { name ->
                byName[name]?.let { f ->
                    RemoteFileRef(
                        serverId = srv.id,
                        sourceLabel = srv.name,
                        dir = sftpPath.ifBlank { "/" },
                        name = f.name,
                        isDirectory = f.isDirectory,
                        size = f.size,
                    )
                }
            }
            crossClipboardIsMove = move
        }
        val verb = if (move) "Cut" else "Copied"
        sftpStatus = "$verb ${sftpClipboard.size} item(s) — paste in a folder here, on another host, or in a share"
        sftpSelected.clear()
    }

    fun sftpClearClipboard() {
        clearLocalSftpClipboard()
        clearCrossClipboard()
    }

    /** Clear only the same-host staging; cross-endpoint callers manage their own clipboard. */
    private fun clearLocalSftpClipboard() {
        sftpClipboardGeneration++
        sftpClipboard = emptyList()
        sftpClipboardIsMove = false
        sftpClipboardServerId = null
        clearPendingSftpPaste()
    }

    private fun clearPendingSftpPaste() {
        pendingSftpPaste = null
        pasteConflicts = emptyList()
        pasteConflictUnverified = false
    }

    private fun isCurrentPasteContext(context: PendingSftpPaste): Boolean =
        context.clipboardGeneration == sftpClipboardGeneration &&
            context.sources == sftpClipboard &&
            context.isMove == sftpClipboardIsMove &&
            context.server.id == selectedServerId &&
            context.destDir == sftpPath.ifBlank { "/" } &&
            context.sudo == sftpSudo

    private fun reportStalePasteContext() {
        clearPendingSftpPaste()
        sftpStatus = null
        sftpError = "Paste cancelled because the clipboard, destination, host, or sudo mode changed."
    }

    /**
     * Compare clipboard items against the destination by CONTENT before pasting.
     *
     * Name, size and mtime are not proof — a copy tool reproduces mtime exactly and different files
     * routinely share a size — so this hashes both sides when the sizes match. Populates
     * [pasteConflicts] for the dialog; pastes straight away when nothing clashes. If the host has no
     * digest tool, [pasteConflictUnverified] is set so the UI can say the comparison is unverified
     * instead of implying certainty.
     */
    fun sftpBeginPaste() {
        if (sftpClipboard.isEmpty() || sftpPasteRunning || pasteConflictScanRunning) return
        val srv = selectedServer ?: return
        val context = PendingSftpPaste(
            server = srv,
            sources = sftpClipboard.toList(),
            isMove = sftpClipboardIsMove,
            destDir = sftpPath.ifBlank { "/" },
            sudo = sftpSudo,
            clipboardGeneration = sftpClipboardGeneration,
        )
        clearPendingSftpPaste()
        pasteConflictScanRunning = true
        sftpError = null
        viewModelScope.launch {
            try {
                if (!requireUnixShell(context.server, "Pasting within a host") { sftpError = it }) return@launch
                val script = RemoteCommands.compareForConflicts(context.destDir, context.sources)
                val out = if (context.sudo) {
                    executeSshCommand(
                        context.server,
                        RemoteCommands.sudoShWrap(script, context.server.sudoPassword),
                        stdin = RemoteCommands.sudoStdin(context.server.sudoPassword),
                    )
                } else {
                    executeSshCommand(context.server, script)
                }
                if (!isCurrentPasteContext(context)) {
                    reportStalePasteContext()
                    return@launch
                }
                val lines = out.lineSequence().toList()
                if (lines.none { it.trim() == RemoteCommands.CONFLICT_SCAN_OK }) {
                    sftpError = "Paste cancelled: the destination conflict scan did not complete."
                    return@launch
                }
                val scanOutput = lines
                    .filterNot { it.trim() == RemoteCommands.CONFLICT_SCAN_OK }
                    .joinToString("\n")
                val diagnostics = scanOutput.lineSequence()
                    .filter { it.isNotBlank() && '\t' !in it }
                    .joinToString("\n")
                sftpExecError(diagnostics)?.let {
                    sftpError = "Paste cancelled: $it"
                    return@launch
                }
                val encodedRecords = scanOutput.lineSequence()
                    .filter { it.isNotBlank() && '\t' in it }
                    .toList()
                val parsedRecords = RemoteParsers.parseTransferConflicts(scanOutput)
                if (parsedRecords.size != encodedRecords.size) {
                    sftpError = "Paste cancelled: the destination conflict scan returned malformed data."
                    return@launch
                }
                val seenIndexes = mutableSetOf<Int>()
                val decodedRecords = parsedRecords.map { conflict ->
                    val sourceIndex = conflict.name.toIntOrNull()
                        ?.takeIf { it in context.sources.indices && seenIndexes.add(it) }
                        ?: throw IllegalStateException("Invalid conflict scan source index")
                    conflict.copy(name = context.sources[sourceIndex].substringAfterLast('/'))
                }
                val found = decodedRecords.map { conflict ->
                    val source = context.sources.firstOrNull {
                        it.substringAfterLast('/') == conflict.name
                    }
                    val sourceDir = source
                        ?.substringBeforeLast('/', "")
                        ?.trimEnd('/')
                        ?.ifBlank { "/" }
                    if (sourceDir == context.destDir.trimEnd('/').ifBlank { "/" }) {
                        // Copying into the source folder should create "name (1)", while moving
                        // there is a no-op. An IDENTICAL default of overwrite would instead issue
                        // cp/mv with the same source and destination and fail.
                        conflict.copy(
                            action = if (context.isMove) {
                                ConflictAction.SKIP
                            } else {
                                ConflictAction.KEEP_BOTH
                            },
                        )
                    } else {
                        conflict
                    }
                }
                pasteConflictUnverified = found.any { it.verdict == ConflictVerdict.UNKNOWN }
                if (found.isEmpty()) {
                    runSftpPaste(context, emptySet(), emptySet())
                } else {
                    pendingSftpPaste = context
                    pasteConflicts = found
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sftpError = "Paste cancelled: conflict scan failed: ${e.message}"
            } finally {
                pasteConflictScanRunning = false
            }
        }
    }

    fun setPasteConflictAction(name: String, action: ConflictAction) {
        pasteConflicts = pasteConflicts.map { if (it.name == name) it.copy(action = action) else it }
    }

    fun setAllPasteConflictActions(action: ConflictAction) {
        pasteConflicts = pasteConflicts.map { it.copy(action = action) }
    }

    fun cancelPasteConflicts() {
        clearPendingSftpPaste()
    }

    /** Apply the user's per-item choices, then run the paste with those resolutions. */
    fun confirmPasteConflicts() {
        val decided = pasteConflicts
        val context = pendingSftpPaste
        clearPendingSftpPaste()
        if (context == null || !isCurrentPasteContext(context)) {
            reportStalePasteContext()
            return
        }
        runSftpPaste(
            context = context,
            skip = decided.filter { it.action == ConflictAction.SKIP }.mapTo(mutableSetOf()) { it.name },
            keepBoth = decided.filter { it.action == ConflictAction.KEEP_BOTH }.mapTo(mutableSetOf()) { it.name },
        )
    }

    /**
     * Paste the clipboard into the current directory. Done server-side via `cp -a` / `mv` over an
     * exec channel: directories are handled recursively and no bytes ever leave the host (far faster
     * than streaming a download+upload through the device, especially on high-latency links).
     *
     * [skip] names are never issued; [keepBoth] names land on a free "name (n).ext" so nothing is
     * destroyed; everything else overwrites.
     */
    private fun runSftpPaste(
        context: PendingSftpPaste,
        skip: Set<String>,
        keepBoth: Set<String>,
    ) {
        if (context.sources.isEmpty() || sftpPasteRunning) return
        if (!isCurrentPasteContext(context)) {
            reportStalePasteContext()
            return
        }
        val processedCount = context.sources.count { it.substringAfterLast('/') !in skip }
        viewModelScope.launch {
            sftpPasteRunning = true
            sftpError = null
            try {
                // Honour the per-item decisions: skipped names are never issued, keep-both names
                // land on a free "name (n).ext" so nothing is destroyed, the rest overwrite.
                val script = RemoteCommands.pasteResolved(
                    context.destDir,
                    context.sources,
                    context.isMove,
                    skip,
                    keepBoth,
                )
                // Same server-side cp/mv, optionally elevated so protected destinations work.
                val out = if (context.sudo)
                    executeSshCommand(
                        context.server,
                        RemoteCommands.sudoShWrap(script, context.server.sudoPassword),
                        stdin = RemoteCommands.sudoStdin(context.server.sudoPassword),
                    ).trim()
                else
                    executeSshCommand(context.server, script).trim()
                val err = sftpExecError(out)
                if (err != null) {
                    sftpError = err
                } else {
                    sftpStatus = if (processedCount == 0) {
                        "Skipped all ${context.sources.size} item(s)"
                    } else {
                        "${if (context.isMove) "Moved" else "Copied"} $processedCount item(s) here" +
                            if (context.sudo) " (sudo)" else ""
                    }
                    // A successful paste consumes the clipboard (copy included — re-copying is one tap).
                    sftpClearClipboard()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = "Paste failed: ${e.message}" }
            finally { sftpPasteRunning = false }
            // Refresh the destination listing without clobbering the status/error set above.
            if (selectedServerId == context.server.id &&
                sftpPath.ifBlank { "/" } == context.destDir
            ) {
                loadSftp(context.destDir, clearError = false)
            }
        }
    }

    /** Delete every selected entry, then refresh. Reports how many succeeded. */
    fun sftpDeleteSelected() {
        if (sftpSelected.isEmpty()) return
        val srv = selectedServer
        val targets = sftpEntries.filter { it.name in sftpSelected }
        viewModelScope.launch {
            if (sftpSudo && srv != null) {
                // One elevated rm for the whole selection.
                val script = "rm -rf -- " + targets.joinToString(" ") { shellQuote(joinPath(sftpPath, it.name)) }
                val err = runSftpSudo(srv, script)
                sftpSelected.clear()
                sftpError = err
                sftpStatus = if (err == null) "Deleted ${targets.size} item(s) (sudo)" else "Delete failed (sudo) — see error"
                loadSftp(sftpPath, clearError = false)
                return@launch
            }
            val sftp = sftpClientOrNull() ?: return@launch
            var ok = 0
            var firstErr: String? = null
            for (f in targets) {
                try {
                    sftp.delete(joinPath(sftpPath, f.name), f.isDirectory)
                    ok++
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (firstErr == null) firstErr = e.message }
            }
            sftpSelected.clear()
            sftpError = firstErr
            sftpStatus = if (firstErr == null) "Deleted $ok item(s)" else "Deleted $ok of ${targets.size} — see error"
            // Refresh to reflect the removals while keeping the error/status banner intact.
            loadSftp(sftpPath, clearError = false)
        }
    }

    /** Quote a path for safe use inside the single-line shell command we build for paste. */
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun sudoTag(): String = if (sftpSudo) " (sudo)" else ""

    /** Run [script] as root over an exec channel; returns null on success or a one-line error. */
    private suspend fun runSftpSudo(srv: ServerEntity, script: String): String? =
        sftpExecError(executeSshCommand(srv, RemoteCommands.sudoShWrap(script, srv.sudoPassword), stdin = RemoteCommands.sudoStdin(srv.sudoPassword)))

    /** Substrings that mean a server-side cp/mv/rm/etc. (or the exec transport / sudo) failed. */
    private val SFTP_EXEC_ERROR_MARKERS = listOf(
        "cannot", "permission denied", "no such", "ssh error", "not a directory", "same file",
        "error:", "sudo:", "a password is required", "incorrect password", "try again",
        "not in the sudoers", "operation not permitted", "read-only file system",
        "omniterm_paste_failed",
    )

    /** Inspect exec output for a failure; returns the first offending line, or null if it looks OK. */
    private fun sftpExecError(out: String): String? {
        val t = out.trim()
        if (t.isEmpty()) return null
        return t.lineSequence().firstOrNull { line ->
            SFTP_EXEC_ERROR_MARKERS.any { line.contains(it, ignoreCase = true) }
        }?.trim()
    }

    /**
     * Stricter check for reading a file via `sudo cat`: only the file's first line is inspected, and
     * only against privilege/missing-file markers — so a config file that legitimately contains a
     * word like "cannot" isn't mistaken for an error.
     */
    private fun sftpReadError(out: String): String? {
        val first = out.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        return if (RemoteCommands.sudoFailureMarkers.any { first.contains(it, ignoreCase = true) }) first else null
    }

    /** Download [remoteName] from the current remote dir into the SAF-provided [uri]. */
    fun sftpDownload(remoteName: String, uri: android.net.Uri, context: android.content.Context) {
        viewModelScope.launch {
            val srv = selectedServer ?: return@launch
            val client = sftpClientFor(srv)
            val remoteDir = sftpPath
            val remotePath = joinPath(remoteDir, remoteName)
            val transferId = addSftpTransfer(srv, "Download", remoteName, remotePath)
            activeTransferAborters[transferId] = { client.cancelActiveTransfers() }
            try {
                val bytes = downloadToDevice(client, context, uri, remotePath, transferId)
                finishSftpTransfer(transferId, SftpTransferStatus.Success, bytes, bytes, "Downloaded $bytes bytes")
            } catch (e: CancellationException) {
                discardDeviceDocument(context, uri)
                throw e
            } catch (e: Exception) {
                discardDeviceDocument(context, uri)
                if (selectedServerId == srv.id) sftpError = e.message
                finishSftpTransfer(transferId, SftpTransferStatus.Failure, message = e.message ?: "Download failed")
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { client.close() } }
            }
        }
    }

    /** Download multiple remote files into a user-picked SAF folder, one file per transfer row. */
    fun sftpDownloadFilesToFolder(
        remoteNames: List<String>,
        folderUri: android.net.Uri,
        context: android.content.Context,
    ) {
        val names = remoteNames.distinct().filter { it.isNotBlank() }
        if (names.isEmpty()) return
        viewModelScope.launch {
            val srv = selectedServer ?: return@launch
            val client = sftpClientFor(srv)
            val remoteDir = sftpPath
            var ok = 0
            var firstErr: String? = null
            sftpError = null
            val batchId = beginTransferBatch(names.size)
            try {
                for (name in names) {
                    val remotePath = joinPath(remoteDir, name)
                    val transferId = addSftpTransfer(srv, "Download", name, remotePath)
                    activeTransferAborters[transferId] = { client.cancelActiveTransfers() }
                    var destUri: android.net.Uri? = null
                    try {
                        destUri = createDocumentInTree(context, folderUri, name)
                        val copied = withContext(Dispatchers.IO) {
                            context.contentResolver.openOutputStream(destUri).use { output ->
                                output ?: throw java.io.IOException("Could not open destination for $name.")
                                client.downloadTo(remotePath, output, transferProgress(transferId))
                            }
                        }
                        ok++
                        finishSftpTransfer(transferId, SftpTransferStatus.Success, copied, copied, "Downloaded $copied bytes")
                    } catch (e: CancellationException) {
                        withContext(NonCancellable + Dispatchers.IO) { destUri?.let { runCatching { context.contentResolver.delete(it, null, null) } } }
                        throw e
                    } catch (e: Exception) {
                        withContext(NonCancellable + Dispatchers.IO) { destUri?.let { runCatching { context.contentResolver.delete(it, null, null) } } }
                        val msg = e.message ?: "Download failed"
                        if (firstErr == null) firstErr = "$name: $msg"
                        finishSftpTransfer(transferId, SftpTransferStatus.Failure, message = msg)
                    }
                    advanceTransferBatch(batchId)
                }
            } finally {
                endTransferBatch(batchId)
                withContext(NonCancellable + Dispatchers.IO) { runCatching { client.close() } }
            }
            sftpSelected.removeAll(names.toSet())
            sftpError = firstErr
            sftpStatus = if (firstErr == null) "Downloaded $ok file(s)" else "Downloaded $ok of ${names.size} file(s) — see error"
        }
    }

    /** Upload a local file (picked via the system file picker) into the current remote directory. */
    fun sftpUpload(uri: android.net.Uri, context: android.content.Context) {
        sftpUploadMany(listOf(uri), context)
    }

    /** Upload multiple local files into the current remote directory, streaming each file. */
    fun sftpUploadMany(uris: List<android.net.Uri>, context: android.content.Context) {
        val picked = uris.distinct()
        if (picked.isEmpty()) return
        viewModelScope.launch {
            val srv = selectedServer ?: run {
                sftpError = "Select a server before uploading."
                return@launch
            }
            val client = sftpClientFor(srv)
            sftpError = null
            val remoteDir = sftpPath.ifBlank { runCatching { client.home() }.getOrDefault("/") }
            var ok = 0
            var firstErr: String? = null
            val batchId = beginTransferBatch(picked.size)
            try {
                for ((index, uri) in picked.withIndex()) {
                    val name = pickedUploadName(context, uri, index)
                    val remotePath = joinPath(remoteDir, name)
                    val stagedPath = transferStagingPath(remotePath)
                    val transferId = addSftpTransfer(srv, "Upload", name, remotePath, sourceUri = uri.toString())
                    activeTransferAborters[transferId] = { client.cancelActiveTransfers() }
                    try {
                        val uploaded = uploadDeviceFile(client, context, uri, stagedPath, transferId)
                        commitStagedRemoteFile(client, stagedPath, remotePath)
                        ok++
                        finishSftpTransfer(transferId, SftpTransferStatus.Success, uploaded, uploaded, if (uploaded > 0L) "Uploaded $uploaded bytes" else "Uploaded")
                    } catch (e: CancellationException) {
                        discardStagedFile(client, stagedPath)
                        throw e
                    } catch (e: Exception) {
                        discardStagedFile(client, stagedPath)
                        val msg = e.message ?: "unknown error"
                        if (firstErr == null) firstErr = "$name: $msg"
                        finishSftpTransfer(transferId, SftpTransferStatus.Failure, message = msg)
                    }
                    advanceTransferBatch(batchId)
                }
            } finally {
                endTransferBatch(batchId)
                withContext(NonCancellable + Dispatchers.IO) { runCatching { client.close() } }
            }
            if (selectedServerId == srv.id) sftpError = firstErr?.let { "Upload failed: $it" }
            sftpStatus = if (firstErr == null) "Uploaded $ok file(s)" else "Uploaded $ok of ${picked.size} file(s) — see error"
            refreshSftpIfStillViewing(srv.id, remoteDir)
        }
    }

    private fun createDocumentInTree(
        context: android.content.Context,
        treeUri: android.net.Uri,
        displayName: String,
    ): android.net.Uri = with(context.contentResolver) {
        val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            android.provider.DocumentsContract.getTreeDocumentId(treeUri),
        )
        android.provider.DocumentsContract.createDocument(
            this,
            parent,
            "application/octet-stream",
            displayName.substringAfterLast('/').takeIf { it.isNotBlank() } ?: "download_${System.currentTimeMillis()}",
        ) ?: throw java.io.IOException("Could not create destination file.")
    }

    private fun addSftpTransfer(server: ServerEntity, direction: String, name: String, remotePath: String, sourceUri: String? = null): String =
        addTransfer(server.id, server.name, direction, name, remotePath, sourceUri)

    /**
     * Add a row to the shared transfer log. [endpointId] is a server id for SFTP transfers or the
     * negated share id for network-share transfers (the two id spaces never collide that way).
     */
    private fun addTransfer(endpointId: Int, endpointName: String, direction: String, name: String, remotePath: String, sourceUri: String? = null): String {
        val item = SftpTransferItem(serverId = endpointId, serverName = endpointName, direction = direction, name = name, remotePath = remotePath, sourceUri = sourceUri)
        sftpTransfers.add(0, item)
        LongOperationNotifications.start(
            getApplication(),
            item.id,
            "$direction: $name",
            item.totalBytes,
        )
        // Trim the oldest finished entries so the log can't grow without bound across a session.
        for (i in sftpTransfers.indices.reversed()) {
            if (sftpTransfers.size <= SFTP_TRANSFER_LOG_MAX) break
            if (sftpTransfers[i].status != SftpTransferStatus.InProgress) sftpTransfers.removeAt(i)
        }
        return item.id
    }

    /**
     * Roll up the in-flight transfers into a single files-and-bytes summary. [endpointId] filters
     * to one endpoint (a server id, or the negated share id) for an inline browser banner; null
     * aggregates every running transfer for the Transfers tab. Returns null when nothing is running.
     */
    fun transferAggregate(endpointId: Int? = null): TransferAggregate? {
        val running = sftpTransfers.filter {
            it.status == SftpTransferStatus.InProgress && (endpointId == null || it.serverId == endpointId)
        }
        if (running.isEmpty()) return null
        val done = running.sumOf { it.bytesTransferred.coerceAtLeast(0L) }
        // Only rows with a known size contribute to the total, so an unknown-size row doesn't
        // drag the aggregate bar to 0%.
        val total = running.filter { it.totalBytes > 0 }.sumOf { it.totalBytes }
        val speed = running.sumOf { it.speedKbps.toDouble() }.toFloat()
        return TransferAggregate(running.size, done, total, speed)
    }

    private fun refreshSftpIfStillViewing(serverId: Int, remoteDir: String) {
        if (selectedServerId == serverId && sftpPath == remoteDir) {
            loadSftp(remoteDir)
        }
    }

    private fun updateSftpTransferProgress(id: String, bytesTransferred: Long, totalBytes: Long) {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            val index = sftpTransfers.indexOfFirst { it.id == id }
            if (index >= 0) {
                val current = sftpTransfers[index]
                val elapsedSec = (System.currentTimeMillis() - current.startedAtMs) / 1000f
                val speed = if (elapsedSec > 0f) bytesTransferred / elapsedSec / 1024f else 0f
                val remaining = totalBytes - bytesTransferred
                val eta = if (speed > 0f) (remaining / (speed * 1024f)).toInt() else -1
                sftpTransfers[index] = current.copy(
                    bytesTransferred = bytesTransferred.coerceAtLeast(0L),
                    totalBytes = totalBytes.coerceAtLeast(0L),
                    speedKbps = speed,
                    etaSeconds = eta,
                )
                LongOperationNotifications.update(
                    getApplication(),
                    id,
                    "${current.direction}: ${current.name}",
                    bytesTransferred,
                    totalBytes,
                )
            }
        }
    }

    private fun finishSftpTransfer(
        id: String,
        status: SftpTransferStatus,
        bytesTransferred: Long? = null,
        totalBytes: Long? = null,
        message: String = "",
    ) {
        activeTransferAborters.remove(id)
        // A cancelled row reports as Failure with a fixed message the UI renders as "Cancelled";
        // it is never retryable (the user just asked for it to stop).
        val wasCancelled = cancelledTransferIds.remove(id)
        val index = sftpTransfers.indexOfFirst { it.id == id }
        if (index >= 0) {
            val current = sftpTransfers[index]
            sftpTransfers[index] = current.copy(
                status = status,
                bytesTransferred = bytesTransferred ?: current.bytesTransferred,
                totalBytes = totalBytes ?: current.totalBytes,
                message = if (wasCancelled && status == SftpTransferStatus.Failure) TRANSFER_CANCELLED_MESSAGE else message,
                retryable = !wasCancelled && status == SftpTransferStatus.Failure && current.direction == "Upload" && current.sourceUri != null,
            )
        }
        LongOperationNotifications.finish(
            getApplication(),
            id,
            status == SftpTransferStatus.Success,
            cancelled = wasCancelled,
        )
    }

    fun retrySftpTransfer(item: SftpTransferItem) {
        if (!item.retryable || item.sourceUri == null) return
        val uri = runCatching { android.net.Uri.parse(item.sourceUri) }.getOrNull() ?: return
        val context = getApplication<android.app.Application>()
        // Retry is bound to the row's original endpoint and destination. Using selectedServer or
        // the currently browsed folder here can upload a failed file to an unrelated host after
        // the user navigates elsewhere while the first attempt is failing.
        viewModelScope.launch {
            val share = if (item.serverId < 0) {
                repository.getAllNetworkShares().firstOrNull { it.id == -item.serverId }
            } else null
            val server = if (item.serverId >= 0) repository.getServerById(item.serverId) else null
            val client = when {
                share != null -> shareFsClient(share)
                server != null -> sftpClientFor(server)
                else -> {
                    finishSftpTransfer(item.id, SftpTransferStatus.Failure, message = "Original endpoint no longer exists")
                    return@launch
                }
            }
            val endpointName = share?.let(::shareEndpointLabel) ?: requireNotNull(server).name
            val retryId = addTransfer(item.serverId, endpointName, "Upload", item.name, item.remotePath, item.sourceUri)
            activeTransferAborters[retryId] = { client.cancelActiveTransfers() }
            val stagedPath = transferStagingPath(item.remotePath)
            try {
                val totalBytes = uploadDeviceFile(client, context, uri, stagedPath, retryId, unreadable = "Could not read the original selected file.")
                commitStagedRemoteFile(client, stagedPath, item.remotePath)
                finishSftpTransfer(retryId, SftpTransferStatus.Success, totalBytes, totalBytes, "Uploaded on retry")
                share?.takeIf { browsingShare?.id == it.id }?.let { loadShareDir(sharePath, clearError = false) }
                server?.let { refreshSftpIfStillViewing(it.id, item.remotePath.substringBeforeLast('/', "").ifBlank { "/" }) }
            } catch (e: CancellationException) {
                discardStagedFile(client, stagedPath)
                throw e
            } catch (e: Exception) {
                discardStagedFile(client, stagedPath)
                finishSftpTransfer(retryId, SftpTransferStatus.Failure, message = e.message ?: "Retry failed")
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { client.close() } }
            }
        }
    }

    /** Removes a partly written device document: a failed or cancelled download is not a usable file. */
    private suspend fun discardDeviceDocument(context: android.content.Context, uri: android.net.Uri) {
        withContext(NonCancellable + Dispatchers.IO) { runCatching { context.contentResolver.delete(uri, null, null) } }
    }

    /** Removes an unfinished staged copy, so a failed transfer never leaves a partial file behind. */
    private suspend fun discardStagedFile(client: RemoteFsClient, stagedPath: String) {
        withContext(NonCancellable + Dispatchers.IO) { client.removeStagedFile(stagedPath) }
    }

    /** A picked device file's name for its remote copy; [index] keeps unnamed picks in one batch apart. */
    private fun pickedUploadName(context: android.content.Context, uri: android.net.Uri, index: Int): String =
        deviceUploadName(context, uri) ?: "upload_${System.currentTimeMillis()}_${index + 1}"

    /**
     * Uploads the device file [uri] to [stagedPath] and returns its size, 0 when the device does
     * not report one. A file that ends before its reported size fails instead of leaving a short copy.
     */
    private suspend fun uploadDeviceFile(
        client: RemoteFsClient,
        context: android.content.Context,
        uri: android.net.Uri,
        stagedPath: String,
        transferId: String,
        unreadable: String = "Could not read the selected file from this device.",
    ): Long {
        val totalBytes = queryOpenableSize(context, uri)
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri).use { input ->
                input ?: throw java.io.IOException(unreadable)
                val counting = CountingUploadInput(input)
                client.uploadStream(stagedPath, counting, totalBytes, transferProgress(transferId))
                if (totalBytes > 0 && counting.bytesRead != totalBytes) {
                    throw java.io.IOException("Local source ended early: got ${counting.bytesRead} of $totalBytes bytes.")
                }
            }
        }
        return totalBytes
    }

    /** Downloads [remotePath] into the device document [uri] and returns the bytes written. */
    private suspend fun downloadToDevice(
        client: RemoteFsClient,
        context: android.content.Context,
        uri: android.net.Uri,
        remotePath: String,
        transferId: String,
    ): Long = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri).use { output ->
            output ?: throw java.io.IOException("Could not open destination.")
            client.downloadTo(remotePath, output, transferProgress(transferId))
        }.also {
            // Cancelling closes the client's stream, which some clients (JSch) then read as the end
            // of the file: without this, a cancelled download ended as a success with a short file.
            if (transferId in cancelledTransferIds) throw TransferCancelledException()
        }
    }

    private fun queryOpenableSize(context: android.content.Context, uri: android.net.Uri): Long =
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) c.getLong(idx).coerceAtLeast(0L) else 0L
            } ?: 0L
        }.getOrDefault(0L)

    /** Counts the bytes actually consumed so a provider that ends early cannot commit a short upload. */
    private class CountingUploadInput(input: java.io.InputStream) : java.io.FilterInputStream(input) {
        var bytesRead: Long = 0L
            private set
        override fun read(): Int = super.read().also { if (it >= 0) bytesRead++ }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { if (it > 0) bytesRead += it }
    }

    /**
     * Save an edited file and confirm it persisted. We write the new content, then read the remote
     * file size back and compare it to the bytes we sent — only on a match do we report success and
     * close the editor. A mismatch (or transport error) keeps the editor open with an error so the
     * user never loses their edits to a silently-failed save.
     */
    fun sftpSaveText(file: SftpFile, content: String, onSaved: () -> Unit = {}) {
        val srv = selectedServer
        val sudo = sftpSudo
        viewModelScope.launch {
            val client = sftpClientOrNull() ?: return@launch
            sftpSaving = true
            sftpError = null
            try {
                val dest = joinPath(sftpPath, file.name)
                val expected = content.toByteArray(Charsets.UTF_8).size.toLong()
                val reported = if (sudo && srv != null) {
                    // SFTP put can't write a protected path. Put a temp copy in a writable dir, then
                    // sudo-copy it into place and read the size back as root to confirm persistence.
                    val tmp = "/tmp/.omniterm_save_${System.currentTimeMillis()}"
                    client.writeText(tmp, content)
                    val script = "cp -f -- ${shellQuote(tmp)} ${shellQuote(dest)} && wc -c < ${shellQuote(dest)}; rm -f -- ${shellQuote(tmp)}"
                    val out = executeSshCommand(srv, RemoteCommands.sudoShWrap(script, srv.sudoPassword), stdin = RemoteCommands.sudoStdin(srv.sudoPassword)).trim()
                    sftpExecError(out)?.let { throw java.io.IOException(it) }
                    out.lineSequence().lastOrNull { it.trim().toLongOrNull() != null }?.trim()?.toLongOrNull() ?: -1L
                } else {
                    client.writeText(dest, content)
                }
                val tag = sudoTag()
                if (reported < 0L) {
                    // Couldn't stat afterwards; the write itself didn't throw, so treat as saved but
                    // tell the user we couldn't independently confirm the byte count.
                    sftpStatus = "Saved \"${file.name}\"$tag (size unconfirmed)"
                    onSaved()
                } else if (reported == expected) {
                    sftpStatus = "Saved \"${file.name}\"$tag — $reported bytes confirmed on remote"
                    onSaved()
                } else {
                    sftpError = "Save not confirmed: remote shows $reported bytes, expected $expected. " +
                        "Your edits are kept here — try saving again."
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { sftpError = "Save failed: ${e.message}" }
            finally { sftpSaving = false }
            // Refresh sizes/mtimes without clearing the save confirmation (or the error) we just set.
            loadSftp(sftpPath, clearError = false)
        }
    }

    // MULTI-HOST FLEET BROADCAST CODE
    fun updateBroadcastInTmux(on: Boolean) {
        broadcastInTmux = on
        saveSetting("broadcast_in_tmux", on.toString())
    }

    /** Rolling runs: how many hosts start at a time (one of [BROADCAST_BATCH_SIZES]); 0 is all at once. */
    fun updateBroadcastBatchSize(size: Int) {
        broadcastBatchSize = size.takeIf { it in BROADCAST_BATCH_SIZES } ?: 0
        saveSetting("broadcast_batch_size", broadcastBatchSize.toString())
    }

    /** In a rolling run, leave the remaining hosts alone once a host in a batch fails. */
    fun updateBroadcastStopOnFailure(on: Boolean) {
        broadcastStopOnFailure = on
        saveSetting("broadcast_stop_on_failure", on.toString())
    }

    /** Runs Fleet's next command as root on each host, or writes its next push as root. */
    fun updateBroadcastSudo(on: Boolean) {
        broadcastSudo = on
    }

    /** With [broadcastStopOnFailure], the share of the hosts that may fail first (one of [BROADCAST_FAILURE_PERCENTS]). */
    fun updateBroadcastFailurePercent(percent: Int) {
        broadcastFailurePercent = percent.takeIf { it in BROADCAST_FAILURE_PERCENTS } ?: 0
        saveSetting("broadcast_failure_percent", broadcastFailurePercent.toString())
    }

    /** Hosts on the cards that did not succeed: failed, or not run after a failure or a stop. */
    val broadcastRetryableIds: List<Int>
        get() = broadcastResults.filter { it.didNotSucceed }.map { it.serverId }

    /**
     * Runs the cards' run again on [ids] (hosts that did not succeed, as the confirmation listed
     * them: one card's, or every one that failed) as the run's next attempt on each: the same
     * command with the same values, or the same file, and as the run ran ([FleetRunOptions]),
     * whatever Broadcast's switches say now (owner, 2026-12-04). A run with sudo asks again. It
     * stays the same run in the history, which keeps each host's earlier attempts; the other cards
     * keep their results.
     */
    fun retryFailedBroadcastHosts(ids: List<Int> = broadcastRetryableIds) {
        if (ids.isEmpty() || isBroadcastExecuting || lastBroadcastCommand.isBlank()) return
        val cards = broadcastResults.filter { it.serverId in ids && it.didNotSucceed }
        val run = cards.firstNotNullOfOrNull { card -> broadcastCardRun[card.serverId]?.let(historyRuns::get) } ?: return
        // Hosts are named by id: one with auto refresh off, or offline now, is tried as the user asked.
        val attempts = cards.filter { broadcastCardRun[it.serverId] == run.runKey }.associate { it.serverId to it.attempt + 1 }
        if (attempts.isEmpty()) return
        if (!run.options.sudo) {
            startFleetRetry(run, attempts)
            return
        }
        askSudoForFleet(servers.value.filter { it.id in attempts }) { startFleetRetry(run, attempts) }
    }

    /**
     * Retries [serverIds] of [run] from the history: its hosts whose last attempt did not succeed,
     * for a run from any source, Tasker's and an AI assistant's too. The run takes the cards, with
     * each host's last result, and the retry goes on as one made there ([retryFailedBroadcastHosts]),
     * as the run's next attempt in the same run. A run that cannot be run again as it ran
     * ([FleetRetry.problem]) is not.
     */
    fun retryFleetRunHosts(run: FleetRunEntity, serverIds: List<Int>) {
        if (isBroadcastExecuting || serverIds.isEmpty()) return
        // On the cards still: the run's own values and file are known.
        if (isOnBroadcastCards(run.runKey)) {
            retryFailedBroadcastHosts(serverIds)
            return
        }
        if (FleetRetry.problem(run) != null) return
        viewModelScope.launch {
            val results = FleetRetry.latest(fleetRunResults(run.id))
            val known = repository.getAllServers().mapTo(HashSet()) { it.id }
            val ids = serverIds.filter { id -> id in known && results.any { it.serverId == id && it.didNotSucceed } }
            if (ids.isEmpty() || isBroadcastExecuting) return@launch
            broadcastResults.clear()
            broadcastCardRun.clear()
            historyRuns.clear()
            lastBroadcastPush?.let { push -> lastBroadcastPush = null; discardFleetPushFile(push) }
            lastBroadcastCommand = run.command
            // Each placeholder takes its default, as the run that filled them did ([FleetRetry.problem]).
            lastBroadcastParams = emptyMap()
            lastBroadcastRunId = run.runKey
            lastBroadcastScriptName = run.scriptName
            lastBroadcastOptions = FleetRunOptions.of(run)
            historyRuns[run.runKey] = PendingFleetRun(
                run.runKey, run.startedAt, run.command, run.scriptName, run.source, run.pushedFile, lastBroadcastOptions, dirty = false,
            )
            broadcastResults.addAll(results)
            results.forEach { broadcastCardRun[it.serverId] = run.runKey }
            retryFailedBroadcastHosts(ids)
        }
    }

    /** Whether the run [runKey] is the one on Broadcast's cards, so a retry of it is made there. */
    fun isOnBroadcastCards(runKey: String): Boolean = historyRuns.containsKey(runKey)

    /** Asks once, for [hosts], before [then] runs a Fleet command with sudo; the next run asks again. */
    private fun askSudoForFleet(hosts: List<ServerEntity>, then: () -> Unit) {
        val app = getApplication<Application>()
        val named = hosts.take(SUDO_NAMED_HOSTS).joinToString(", ") { it.name } + if (hosts.size > SUDO_NAMED_HOSTS) ", …" else ""
        pendingSudoAction = PendingSudoAction(app.resources.getQuantityString(R.plurals.broadcast_sudo_hosts, hosts.size, hosts.size, named), then)
    }

    /** [run]'s next attempt on each host in [attempts] (by id, the attempt it is), as [run] ran. */
    private fun startFleetRetry(run: PendingFleetRun, attempts: Map<Int, Int>) {
        if (isBroadcastExecuting || historyRuns[run.runKey] !== run) return
        broadcastStopRequested = false
        isBroadcastExecuting = true
        run.dirty = true
        val push = lastBroadcastPush
        broadcastJob = viewModelScope.launch {
            val byId = repository.getAllServers().associateBy { it.id }
            // In the cards' order, which a rolling retry's batches follow.
            val selected = broadcastResults.map { it.serverId }.filter { it in attempts }.mapNotNull(byId::get)
            if (selected.isEmpty()) {
                isBroadcastExecuting = false
                return@launch
            }
            runFleetHosts(run, selected, push, attempts)
        }
    }

    /** The last run as plain text, one section per host, for Share. */
    fun broadcastReport(): String = fleetReport(
        lastBroadcastPush?.let { fleetPushHeading(it.fileName, it.destination) }
            ?: fleetPrompt(lastBroadcastOptions.sudo) + ScriptParams.preview(lastBroadcastCommand, lastBroadcastParams),
        broadcastResults,
        BROADCAST_OUTPUT_MAX_CHARS,
    )

    /** A run from the history as plain text, as [broadcastReport] words the last run. */
    fun fleetRunReport(run: FleetRunEntity, hosts: List<BroadcastResultItem>): String =
        fleetReport(run.pushedFile?.let { fleetPushHeading(it, run.command) } ?: (fleetPrompt(run.sudo) + run.command), hosts, FleetRunHistory.OUTPUT_CHARS)

    /** What a Fleet command is shown after: a shell's `$`, or root's `#` for one run with sudo. */
    fun fleetPrompt(sudo: Boolean): String = if (sudo) "# " else "$ "

    /** What a push run did, in a line: "Push app.conf to /etc/app/". */
    fun fleetPushHeading(fileName: String, destination: String): String =
        getApplication<Application>().getString(R.string.fleet_push_heading, fileName, destination)

    /** One section per result: hosts that ended the same way share theirs, as on the cards. */
    private fun fleetReport(heading: String, hosts: List<BroadcastResultItem>, keptChars: Int): String {
        val app = getApplication<Application>()
        return buildString {
            appendLine(heading)
            FleetOutputGroups.group(hosts).forEach { same ->
                val item = same.first()
                appendLine()
                val attempt = if (item.attempt > 1) " · " + app.getString(R.string.broadcast_attempt, item.attempt) else ""
                appendLine("== ${same.joinToString(", ") { it.serverName }}$attempt · ${app.getString(item.status.label)}" + (item.note?.let { " · $it" } ?: ""))
                if (item.truncated) appendLine(app.getString(R.string.broadcast_output_truncated, keptChars))
                if (item.output.isNotBlank()) appendLine(item.output.trimEnd())
            }
        }.trimEnd() + "\n"
    }

    /** The visible cards go; the history keeps the runs. */
    fun clearBroadcastOutputs() {
        if (isBroadcastExecuting) return
        broadcastResults.clear()
        broadcastCardRun.clear()
        historyRuns.clear()
        // Without the cards there is nothing to retry, so the pushed file's copy can go.
        lastBroadcastPush?.let { push -> lastBroadcastPush = null; discardFleetPushFile(push) }
    }

    /** One run's hosts from the history, as cards. */
    suspend fun fleetRunResults(runId: Int): List<BroadcastResultItem> = repository.fleetRunHosts(runId).map(::fleetRunResult)

    /** [fleetRunResults], following the run as its hosts finish: a run another app started is saved as it runs. */
    fun fleetRunResultsFlow(runId: Int): Flow<List<BroadcastResultItem>> =
        repository.fleetRunHostsFlow(runId).map { hosts -> hosts.map(::fleetRunResult) }

    private fun fleetRunResult(host: FleetRunHostEntity) = BroadcastResultItem(
        serverId = host.serverId,
        serverName = host.serverName,
        output = host.output,
        status = BroadcastStatus.entries.firstOrNull { it.name == host.status } ?: BroadcastStatus.Failure,
        truncated = host.truncated,
        note = host.note,
        attempt = host.attempt,
    )

    /**
     * Ends the hosts of runs other apps or AI assistants started that Android cut off with the
     * process running them, so the history stops showing them as running.
     */
    fun endStaleLiveRuns() {
        val note = getApplication<Application>().getString(R.string.external_run_cut_off)
        viewModelScope.launch { repository.endStaleLiveRuns(System.currentTimeMillis(), note) }
    }

    /** The run Fleet's history should open, by its key: from a run's notification or a token's use. */
    var openFleetRunKey by mutableStateOf<String?>(null)
        private set

    fun openFleetRun(runKey: String) {
        openFleetRunKey = runKey
        // The history is on Fleet's Broadcast tab.
        fleetTabIndex = FleetTab.Broadcast.ordinal
        navigateTo(Screen.Fleet)
    }

    fun consumeOpenFleetRun() {
        openFleetRunKey = null
    }

    fun deleteFleetRun(runId: Int) {
        viewModelScope.launch { repository.deleteFleetRun(runId) }
    }

    fun clearFleetRunHistory() {
        viewModelScope.launch { repository.clearFleetRuns() }
    }

    /**
     * Puts [run]'s command back into Broadcast, with the saved script it came from when that still
     * has the same command, and its hosts that still exist as the targets. It does not run it: Run
     * asks first, and for the `{{placeholder}}` values again, which the history does not keep.
     */
    fun loadFleetRunIntoBroadcast(run: FleetRunEntity, serverIds: List<Int>) {
        // A push's file is not kept, so it cannot be used again.
        if (isBroadcastExecuting || run.pushedFile != null) return
        viewModelScope.launch {
            val known = repository.getAllServers().map { it.id }.toSet()
            val script = run.scriptName?.let { name -> repository.getAllScripts().firstOrNull { it.name == name && it.command.trim() == run.command } }
            broadcastCommandText = run.command
            broadcastPreset = script
            broadcastSudo = run.sudo
            broadcastTargetMode = FleetTargetMode.Servers
            broadcastTargetServerIds.clear()
            broadcastTargetServerIds.addAll(serverIds.filter { it in known })
        }
    }

    /** The last run's command and tmux run id, for a host that installs tmux or reconnects later. */
    var lastBroadcastCommand = ""
        private set
    /** The last run's values for the command's `{{placeholders}}` (see [ScriptParams]). */
    var lastBroadcastParams: Map<String, String> = emptyMap()
        private set
    private var lastBroadcastRunId = ""
    private var lastBroadcastScriptName: String? = null
    /** The file the last run pushed, or null when it ran a command; a retry pushes it again. */
    internal var lastBroadcastPush: FleetPush? = null
        private set
    /** How the cards' run ran ([FleetRunOptions]); a retry runs so too, and with sudo asks again. */
    var lastBroadcastOptions = FleetRunOptions()
        private set
    /** Whether the last run used sudo; a retry does too, and asks again. */
    val lastBroadcastSudo: Boolean get() = lastBroadcastOptions.sudo

    /**
     * A run on the cards, for the history: saved when it ends, and again when a host in it finishes
     * later or a retry adds an attempt.
     */
    private class PendingFleetRun(
        val runKey: String,
        val startedAt: Long,
        val command: String,
        val scriptName: String?,
        val source: String,
        val pushedFile: String? = null,
        val options: FleetRunOptions = FleetRunOptions(),
        var dirty: Boolean = true,
    )

    // ── Fleet file push ──
    /** The file picked to push, as the phone's copy of it; [fleetPushDestination] says where it goes. */
    internal var fleetPushPick by mutableStateOf<FleetPush?>(null)
        private set
    var fleetPushReading by mutableStateOf(false)
        private set
    var fleetPushError by mutableStateOf<String?>(null)
        private set
    /** Where a push puts the file on each host, as typed (see [FleetPush.remotePath]). */
    var fleetPushDestination by mutableStateOf("~/")

    private fun fleetPushDir() = java.io.File(getApplication<Application>().cacheDir, "fleet-push")

    /**
     * Copies the file at [uri] onto the phone, so every host, and a retry later, reads the same
     * bytes. A file over [FleetPush.MAX_BYTES] is refused.
     */
    fun pickFleetPushFile(uri: android.net.Uri) {
        val app = getApplication<Application>()
        fleetPushError = null
        fleetPushReading = true
        viewModelScope.launch {
            val previous = fleetPushPick
            try {
                val name = deviceUploadName(app, uri) ?: UploadName.from(uri.lastPathSegment) ?: "upload_${System.currentTimeMillis()}"
                val (file, size) = withContext(Dispatchers.IO) {
                    val dir = fleetPushDir().apply { mkdirs() }
                    // Copies an earlier process left; the last run's file stays for a retry.
                    dir.listFiles()?.filter { it != lastBroadcastPush?.local && it != previous?.local }?.forEach { it.delete() }
                    val file = java.io.File(dir, UUID.randomUUID().toString())
                    try {
                        val copied = app.contentResolver.openInputStream(uri)?.use { input ->
                            file.outputStream().use { output -> FleetPush.copyAtMost(input, output, FleetPush.MAX_BYTES) }
                        } ?: throw java.io.IOException(app.getString(R.string.fleet_push_unreadable))
                        if (copied < 0) throw java.io.IOException(app.getString(R.string.fleet_push_too_large, FleetPush.MAX_BYTES / (1024 * 1024)))
                        file to copied
                    } catch (e: Exception) {
                        file.delete()
                        throw e
                    }
                }
                fleetPushPick = FleetPush(name, size, file, destination = "")
                discardFleetPushFile(previous)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                fleetPushError = e.message ?: app.getString(R.string.fleet_push_unreadable)
            } finally {
                fleetPushReading = false
            }
        }
    }

    /** Forgets the picked file, as when the push dialog is closed. */
    fun clearFleetPushPick() {
        val pick = fleetPushPick ?: return
        fleetPushPick = null
        fleetPushError = null
        discardFleetPushFile(pick)
    }

    /** Deletes [push]'s copy unless the picked file or the last run (for a retry) still needs it. */
    private fun discardFleetPushFile(push: FleetPush?) {
        val file = push?.local ?: return
        if (file == fleetPushPick?.local || file == lastBroadcastPush?.local) return
        viewModelScope.launch(Dispatchers.IO) { runCatching { file.delete() } }
    }

    /** Pushes the picked file to [serverIds] (as the confirmation listed them), as a Fleet run. */
    fun runFleetPush(serverIds: List<Int>) {
        val pick = fleetPushPick ?: return
        if (!FleetPush.validDestination(fleetPushDestination)) return
        val push = pick.copy(destination = fleetPushDestination.trim().ifEmpty { "~/" })
        runFleetBroadcast(push.destination, serverIds, push = push, sudo = broadcastSudo)
    }
    /** The runs whose cards are on screen, by run id. */
    private val historyRuns = linkedMapOf<String, PendingFleetRun>()
    /** The run each card belongs to: a retry takes over the cards it runs again. */
    private val broadcastCardRun = mutableMapOf<Int, String>()
    /** Hosts the app runs or follows again on their own, after the broadcast itself ended. */
    private val broadcastHostJobs = mutableMapOf<Int, Job>()
    /** Set by Stop, so cancelling ends the tmux runs on the hosts; leaving the app does not. */
    private var broadcastStopRequested = false
    /** "Reconnect now" for a host waiting between automatic reconnects. */
    private val broadcastReconnectNow = java.util.concurrent.ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

    private fun updateBroadcastExecuting() {
        val was = isBroadcastExecuting
        isBroadcastExecuting = broadcastJob?.isActive == true || broadcastHostJobs.values.any { it.isActive }
        if (was && !isBroadcastExecuting) saveFleetRunHistory()
    }

    /**
     * Saves the runs on the cards that changed since they were last saved, now that nothing runs:
     * each with the hosts whose cards it still has. Leaving the app ends a plain run, so a save
     * then goes to the process scope, which outlives this model.
     */
    private fun saveFleetRunHistory() {
        val now = System.currentTimeMillis()
        val saves = historyRuns.values.filter { it.dirty }.map { run ->
            run.dirty = false
            // Each card is its host's last attempt; the earlier ones are saved already, and stay.
            val hosts = broadcastResults.filter { broadcastCardRun[it.serverId] == run.runKey }.map { item ->
                FleetRunHistory.host(item.serverId, item.serverName, item.status.name, item.note, item.output, item.truncated, item.attempt)
            }
            FleetRunEntity(
                runKey = run.runKey,
                startedAt = run.startedAt,
                finishedAt = now,
                command = run.command,
                scriptName = run.scriptName,
                source = run.source,
                pushedFile = run.pushedFile,
                sudo = run.options.sudo,
                inTmux = run.options.inTmux,
                batchSize = run.options.batchSize,
                stopOnFailure = run.options.stopOnFailure,
                failurePercent = run.options.failurePercent,
                timeoutMs = run.options.timeoutMs,
            ) to hosts
        }
        // A run a retry took every card from is saved already and is done with.
        historyRuns.values.removeAll { run -> run.runKey !in broadcastCardRun.values }
        if (saves.isEmpty()) return
        val scope = if (viewModelScope.isActive) viewModelScope else TerminalSessionManager.scope
        scope.launch {
            for ((run, hosts) in saves) {
                try {
                    repository.recordFleetRun(run, hosts)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    android.util.Log.w("OmniTermFleet", "Saving a run to the history failed", e)
                }
            }
        }
    }

    /**
     * Executes [command] on the broadcast targets. When [resolvedIds] is given (the list the user
     * just confirmed in the dialog), exactly those hosts are hit — group/online membership is NOT
     * re-evaluated here, so the set can't drift between confirmation and execution. [paramValues]
     * fill the command's `{{placeholders}}`, quoted for each host's own shell.
     */
    fun runFleetBroadcast(
        command: String,
        resolvedIds: List<Int>? = null,
        paramValues: Map<String, String> = emptyMap(),
        // FleetRunHistory.SOURCE_*, for the run history.
        source: String = FleetRunHistory.SOURCE_FLEET,
        // A file to push instead of a command; [command] is then where it goes.
        push: FleetPush? = null,
        // As root on each host, with that host's saved sudo password. Asks first, every time.
        sudo: Boolean = false,
    ) {
        if (command.isBlank()) return
        if (isBroadcastExecuting) return
        if (!sudo) {
            startFleetBroadcast(command, resolvedIds, paramValues, source, push, sudo = false)
            return
        }
        // One answer covers this run's hosts; the next run with sudo asks again.
        val hosts = resolvedIds?.let { ids -> servers.value.filter { it.id in ids } } ?: servers.value.filter { broadcastTargets.matches(it) }
        askSudoForFleet(hosts) { startFleetBroadcast(command, resolvedIds, paramValues, source, push, sudo = true) }
    }

    private fun startFleetBroadcast(
        command: String,
        resolvedIds: List<Int>?,
        paramValues: Map<String, String>,
        source: String,
        push: FleetPush?,
        sudo: Boolean,
    ) {
        if (command.isBlank()) return
        if (isBroadcastExecuting) return
        val cmd = command.trim()
        val scriptName = if (push != null) null else broadcastPreset?.takeIf { it.command.trim() == cmd }?.name
        val targets = broadcastTargets
        val batchSize = broadcastBatchSize
        val options = FleetRunOptions(
            sudo = sudo,
            // A push is one SFTP transfer per host, with nothing to keep running in tmux. A sudo
            // password cannot be handed to a command inside tmux without leaving it on the host.
            inTmux = broadcastInTmux && push == null && !sudo,
            batchSize = batchSize,
            stopOnFailure = broadcastStopOnFailure && batchSize > 0,
            failurePercent = broadcastFailurePercent,
        )
        val runId = UUID.randomUUID().toString().replace("-", "").take(10)
        lastBroadcastCommand = cmd
        lastBroadcastParams = paramValues
        lastBroadcastRunId = runId
        lastBroadcastScriptName = scriptName
        lastBroadcastPush.takeIf { it != push }?.let { previous -> lastBroadcastPush = push; discardFleetPushFile(previous) }
        lastBroadcastPush = push
        lastBroadcastOptions = options
        broadcastStopRequested = false
        isBroadcastExecuting = true
        broadcastResults.clear()
        broadcastCardRun.clear()
        historyRuns.clear()

        broadcastJob = viewModelScope.launch {
            val allServers = repository.getAllServers()
            val selected = when {
                // The confirmation dialog already resolved the exact target set. Cached reachability
                // can change between confirmation and execution (or simply be stale after resume),
                // so do not silently drop an explicitly confirmed host here; attempt it and surface
                // the real SSH result for that row.
                // In the confirmed order, which a rolling run's batches follow.
                resolvedIds != null -> allServers.associateBy { it.id }.let { byId -> resolvedIds.distinct().mapNotNull(byId::get) }
                // Online hosts, and hosts with auto refresh off only when picked by name.
                else -> fleetRunHosts(targets, allServers)
            }
            if (selected.isEmpty()) {
                isBroadcastExecuting = false
                return@launch
            }
            val run = PendingFleetRun(runId, System.currentTimeMillis(), cmd, scriptName, source, pushedFile = push?.fileName, options = options)
            historyRuns[runId] = run
            runFleetHosts(run, selected, push, attempts = emptyMap())
        }
    }

    /**
     * Runs [run]'s command, or pushes [push], on [selected] as [run]'s options say, each host's
     * card becoming its attempt in [attempts] (1 for a host not in it; a retry's are the next):
     * every host at once, or a rolling run's batches, stopping as its failure limit says, each
     * batch within the run's time limit unless it runs in tmux. Runs in the Broadcast job.
     */
    private suspend fun runFleetHosts(run: PendingFleetRun, selected: List<ServerEntity>, push: FleetPush?, attempts: Map<Int, Int>) {
        val options = run.options
        val cmd = run.command
        selected.forEach { broadcastCardRun[it.id] = run.runKey }
        val operationId = "fleet-broadcast-${UUID.randomUUID()}"
        LongOperationNotifications.start(
            getApplication(),
            operationId,
            push?.let { getApplication<Application>().getString(R.string.fleet_push_running, it.fileName, selected.size) }
                ?: "Running command on ${selected.size} hosts",
            destination = "fleet",
        )
        var succeeded = false
        var cancelled = false
        // A rolling run's later hosts wait their turn; the rest start at once.
        val batches = broadcastBatches(selected, options.batchSize)
        val waiting = if (batches.size > 1) BroadcastStatus.Waiting else BroadcastStatus.Running
        // A retried host's card becomes its new attempt; the other cards keep their results.
        selected.map { BroadcastResultItem(serverId = it.id, serverName = it.name, status = waiting, attempt = attempts[it.id] ?: 1) }.forEach { item ->
            val index = broadcastResults.indexOfFirst { it.serverId == item.serverId }
            if (index >= 0) broadcastResults[index] = item else broadcastResults.add(item)
        }
        val timeoutMs = options.timeoutMs.takeIf { it > 0 } ?: BROADCAST_TIMEOUT_MS
        val app = getApplication<Application>()
        val limiter = Semaphore(BROADCAST_PARALLEL)
        suspend fun runBatch(batch: List<ServerEntity>) = coroutineScope {
            batch.map { srv ->
                async {
                    limiter.withPermit {
                        updateBroadcastResult(srv.id) { it.copy(status = BroadcastStatus.Running) }
                        when {
                            push != null -> pushFileToHost(srv, push, options.sudo)
                            options.inTmux -> broadcastHostInTmux(srv, cmd, FleetRetry.tmuxRunId(run.runKey, attempts[srv.id] ?: 1))
                            else -> broadcastHostPlain(srv, cmd, options.sudo)
                        }
                    }
                }
            }.awaitAll()
        }
        try {
            var failedSoFar = 0
            for ((index, batch) in batches.withIndex()) {
                // A tmux run outlives a dropped connection, so it is not cut off at the plain
                // broadcast's limit; Stop ends it. The limit is per batch, so a long rolling run
                // is not cut off at the total.
                if (options.inTmux) runBatch(batch) else withTimeout(timeoutMs) { runBatch(batch) }
                val failed = batch.filter { host -> broadcastResults.firstOrNull { it.serverId == host.id }?.status != BroadcastStatus.Success }
                failedSoFar += failed.size
                if (options.stopOnFailure && index < batches.lastIndex && broadcastFailuresExceed(failedSoFar, selected.size, options.failurePercent)) {
                    markWaitingBroadcastsNotRun(
                        if (options.failurePercent == 0) {
                            app.getString(R.string.broadcast_not_run_after_failure, failed.first().name)
                        } else {
                            app.getString(R.string.broadcast_not_run_over_threshold, failedSoFar, selected.size, options.failurePercent)
                        },
                    )
                    break
                }
            }
            succeeded = selected.all { host -> broadcastResults.firstOrNull { it.serverId == host.id }?.status == BroadcastStatus.Success }
        } catch (e: TimeoutCancellationException) {
            markRunningBroadcastsFailed(app.getString(R.string.broadcast_timed_out, (timeoutMs / 60_000).coerceAtLeast(1L)))
            markWaitingBroadcastsNotRun(app.getString(R.string.broadcast_not_run_timed_out))
        } catch (e: CancellationException) {
            cancelled = true
            if (options.inTmux && broadcastStopRequested) stopBroadcastTmuxRuns(selected.map { it.id })
            markRunningBroadcastsFailed(app.getString(R.string.broadcast_stopped))
            markWaitingBroadcastsNotRun(app.getString(R.string.broadcast_not_run_stopped))
        } finally {
            broadcastJob = null
            updateBroadcastExecuting()
            LongOperationNotifications.finish(
                getApplication(),
                operationId,
                succeeded,
                cancelled = cancelled,
            )
        }
    }

    fun stopFleetBroadcast() {
        broadcastStopRequested = true
        broadcastJob?.cancel()
        broadcastHostJobs.values.toList().forEach { it.cancel() }
    }

    /**
     * [cmd] as [srv] runs it when it is a built-in Fleet preset the user has not edited: the app's
     * own command, so in sh on a Unix host and as encoded PowerShell on Windows, whatever the login
     * shell. Null for anything else, which the user wrote for their own shell.
     */
    private suspend fun builtInPresetCommand(srv: ServerEntity, cmd: String): String? {
        if (builtInFleetPresets.none { it.command == cmd }) return null
        return builtInPresetCommandFor(cmd, hostOs(srv))
    }

    /**
     * [template] as [srv] runs it: the last run's placeholder values and the host's own details
     * (`{{host.name}}` and the like) quoted for its shell. Throws
     * [ScriptParams.UnsafeValueException] when a value cannot be passed to that shell safely.
     */
    private suspend fun broadcastCommandFor(srv: ServerEntity, template: String): String {
        if (!ScriptParams.needsFill(template)) return template
        val os = hostOs(srv)
        return ScriptParams.fill(template, lastBroadcastParams, ScriptParams.shellFor(os), ScriptParams.HostVars.of(srv, os))
    }

    /**
     * Runs [template] on [srv] and follows its output. With [sudo] the whole command runs as root
     * in `sh`, with the host's saved sudo password on the command's input, never in the command.
     */
    private suspend fun broadcastHostPlain(srv: ServerEntity, template: String, sudo: Boolean = false) {
        var used: SshCredentials? = null
        val result = try {
            val (creds, command) = savedScriptRun(srv, broadcastCommandFor(srv, template))
            used = creds
            when {
                !sudo -> sshTransport.execStream(creds, command) { chunk -> appendBroadcastChunk(srv.id, chunk) }
                !RemoteCommands.hasSudo(hostOs(srv)) -> "SSH Error: " + getApplication<Application>().getString(R.string.broadcast_sudo_windows)
                else -> sshTransport.execStream(
                    creds, RemoteCommands.sudoShWrap(command, srv.sudoPassword), RemoteCommands.sudoStdin(srv.sudoPassword),
                ) { chunk -> appendBroadcastChunk(srv.id, chunk) }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            "SSH Error: ${e.message ?: "unknown error"}"
        }
        used?.let { noteCommandsRoute(srv, it, result) }
        finishBroadcastResult(srv.id, result, sudo)
    }

    /**
     * Pushes [push] to [srv] over SFTP. The file arrives under a hidden name, its size on the host
     * is checked, and only then does it replace the destination, so a cut-off push never leaves
     * half a file. A destination that is a folder on the host gets the file inside it, under its
     * own name.
     */
    private suspend fun pushFileToHost(srv: ServerEntity, push: FleetPush, sudo: Boolean = false) {
        val app = getApplication<Application>()
        var client: RemoteFsClient? = null
        var staged: String? = null
        try {
            if (!push.local.exists()) throw java.io.IOException(app.getString(R.string.fleet_push_file_gone))
            if (sudo && !RemoteCommands.hasSudo(hostOs(srv))) throw java.io.IOException(app.getString(R.string.broadcast_sudo_windows))
            val files = fleetFiles?.invoke(srv) ?: sftpClientFor(srv)
            client = files
            val home = files.home()
            var dest = push.remotePath(home)
            val stage = if (sudo) {
                // The login may not write where the file goes, so it arrives in its own home
                // folder, and root moves it into place (RemoteCommands.sudoInstallFile).
                joinPath(home, ".omniterm-push-${UUID.randomUUID().toString().take(8)}.part")
            } else {
                val parent = dest.substringBeforeLast('/', "").ifEmpty { "/" }
                val inParent = try {
                    files.list(parent)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    throw java.io.IOException(app.getString(R.string.fleet_push_no_folder, parent), e)
                }
                val folder = inParent.any { it.isDirectory && it.name == dest.substringAfterLast('/') }
                if (folder) dest = joinPath(dest, push.fileName)
                transferStagingPath(dest)
            }
            staged = stage
            withContext(Dispatchers.IO) {
                push.local.inputStream().use { input -> files.uploadStream(stage, input, push.size) }
            }
            // Checked before it replaces anything, so a short copy never takes the file's place.
            val stageParent = stage.substringBeforeLast('/', "").ifEmpty { "/" }
            val arrived = files.list(stageParent).firstOrNull { !it.isDirectory && it.name == stage.substringAfterLast('/') }?.size
            if (arrived != null && arrived != push.size) {
                throw java.io.IOException(app.getString(R.string.fleet_push_short, formatBytes(arrived), formatBytes(push.size)))
            }
            if (sudo) {
                val out = executeSshCommand(
                    srv,
                    RemoteCommands.sudoShWrap(RemoteCommands.sudoInstallFile(stage, dest, push.fileName), srv.sudoPassword),
                    stdin = RemoteCommands.sudoStdin(srv.sudoPassword),
                )
                dest = RemoteCommands.sudoPushedPath(out) ?: throw java.io.IOException(
                    RemoteCommands.sudoRefusal(out)?.let { app.getString(R.string.broadcast_sudo_refused, it) }
                        ?: RemoteCommands.sudoPushMissingFolder(out)?.let { app.getString(R.string.fleet_push_no_folder, it) }
                        ?: out.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.removePrefix("SSH Error:")?.trim()
                        ?: app.getString(R.string.fleet_push_failed),
                )
            } else {
                commitStagedRemoteFile(files, stage, dest)
            }
            staged = null
            updateBroadcastResult(srv.id) {
                it.copy(
                    status = BroadcastStatus.Success,
                    output = app.getString(R.string.fleet_push_done, push.fileName, formatBytes(push.size), dest),
                    note = null,
                )
            }
        } catch (e: CancellationException) {
            client?.let { files -> staged?.let { discardStagedFile(files, it) } }
            throw e
        } catch (e: Exception) {
            client?.let { files -> staged?.let { discardStagedFile(files, it) } }
            updateBroadcastResult(srv.id) {
                it.copy(status = BroadcastStatus.Failure, note = e.message?.takeIf { m -> m.isNotBlank() } ?: app.getString(R.string.fleet_push_failed))
            }
        } finally {
            client?.let { files -> withContext(NonCancellable + Dispatchers.IO) { runCatching { files.close() } } }
        }
    }

    /**
     * Starts [template] on [srv] in the run's own tmux session (see [RemoteCommands.broadcastTmuxStart])
     * and follows its output. A host without tmux waits for the user to install it or to run the
     * command without tmux.
     */
    private suspend fun broadcastHostInTmux(srv: ServerEntity, template: String, runId: String) {
        val app = getApplication<Application>()
        val started = try {
            val cmd = broadcastCommandFor(srv, template)
            sshTransport.exec(
                buildCredentials(srv),
                RemoteCommands.broadcastTmuxStart(runId),
                stdin = RemoteCommands.broadcastTmuxRunner(runId, cmd, userShell = builtInPresetCommand(srv, cmd) == null),
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            "SSH Error: ${e.message ?: "unknown error"}"
        }
        when {
            started.lineSequence().any { it.trim() == RemoteCommands.BROADCAST_NO_TMUX } ->
                updateBroadcastResult(srv.id) {
                    it.copy(status = BroadcastStatus.NeedsTmux, note = app.getString(R.string.broadcast_tmux_missing, srv.name))
                }
            started.startsWith("SSH Error") -> finishBroadcastResult(srv.id, started)
            !RemoteCommands.broadcastTmuxStarted(started) ->
                updateBroadcastResult(srv.id) {
                    it.copy(
                        status = BroadcastStatus.Failure,
                        note = app.getString(R.string.broadcast_tmux_failed_to_start, started.trim().ifBlank { "no output" }),
                    )
                }
            else -> followBroadcastTmux(srv, runId)
        }
    }

    /**
     * Follows the run's tmux log on [srv] until its command finishes, then removes the run's files.
     * A dropped connection doesn't stop the command: the card says so and reconnects every
     * [BROADCAST_RECONNECT_EVERY_MS], or at once on "Reconnect now", replaying the log from the
     * start. After [BROADCAST_RECONNECT_FOR_MS] without reaching the host it stops trying and
     * offers Reconnect.
     */
    private suspend fun followBroadcastTmux(srv: ServerEntity, runId: String) {
        val app = getApplication<Application>()
        val creds = buildCredentials(srv)
        var unreachableSince = 0L
        while (true) {
            updateBroadcastResult(srv.id) {
                it.copy(output = "", truncated = false, status = BroadcastStatus.Running, note = null, tmuxRunId = runId)
            }
            val attemptStarted = System.currentTimeMillis()
            val result = try {
                sshTransport.execStream(creds, RemoteCommands.broadcastTmuxFollow(runId)) { chunk -> appendBroadcastChunk(srv.id, chunk) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                "SSH Error: ${e.message ?: "unknown error"}"
            }
            // Chunks are posted to the main thread; let any still queued land before reading the card.
            yield()
            val exit = broadcastExitStatus(result)
            if (exit == 0 && result.trimEnd().endsWith(RemoteCommands.BROADCAST_TMUX_GONE)) {
                updateBroadcastResult(srv.id) {
                    it.copy(
                        output = it.output.replace(RemoteCommands.BROADCAST_TMUX_GONE, "").trimEnd(),
                        status = BroadcastStatus.Failure,
                        note = app.getString(R.string.broadcast_tmux_gone),
                    )
                }
                cleanUpBroadcastTmux(creds, runId)
                return
            }
            if (exit != null) {
                cleanUpBroadcastTmux(creds, runId)
                finishBroadcastResult(srv.id, result)
                return
            }
            // The 30-minute stream limit only ends this read; the command is still running.
            if (result.trimEnd().endsWith("command timed out")) continue
            val now = System.currentTimeMillis()
            // A read that ran for a while reached the host, so this is a new drop.
            if (unreachableSince == 0L || now - attemptStarted > BROADCAST_RECONNECT_EVERY_MS) unreachableSince = now
            if (now - unreachableSince >= BROADCAST_RECONNECT_FOR_MS) {
                updateBroadcastResult(srv.id) {
                    it.copy(
                        status = BroadcastStatus.Detached,
                        note = app.getString(R.string.broadcast_gave_up_reconnecting, BROADCAST_RECONNECT_FOR_MS / 60_000),
                    )
                }
                return
            }
            updateBroadcastResult(srv.id) {
                it.copy(status = BroadcastStatus.Reconnecting, note = app.getString(R.string.broadcast_reconnecting))
            }
            val retryNow = CompletableDeferred<Unit>()
            broadcastReconnectNow[srv.id] = retryNow
            try {
                withTimeoutOrNull(BROADCAST_RECONNECT_EVERY_MS) { retryNow.await() }
            } finally {
                broadcastReconnectNow.remove(srv.id, retryNow)
            }
        }
    }

    /**
     * The exit status a finished broadcast [result] reports: 0 for plain output, the command's for
     * "command failed (N)", null when the connection, not the command, ended it.
     */
    private fun broadcastExitStatus(result: String): Int? = sshCommandExit(result)

    private suspend fun cleanUpBroadcastTmux(creds: SshCredentials, runId: String) {
        runCatching { withTimeoutOrNull(20_000) { sshTransport.exec(creds, RemoteCommands.broadcastTmuxCleanup(runId)) } }
    }

    /** Stop: ends each host's tmux run, and the command in it, wherever the host can be reached. */
    private suspend fun stopBroadcastTmuxRuns(serverIds: List<Int>) = withContext(NonCancellable) {
        broadcastResults.filter { it.serverId in serverIds && it.tmuxRunId != null }.map { item ->
            async {
                val srv = repository.getServerById(item.serverId) ?: return@async
                val runId = item.tmuxRunId ?: return@async
                runCatching { withTimeoutOrNull(20_000) { sshTransport.exec(buildCredentials(srv), RemoteCommands.broadcastTmuxStop(runId)) } }
            }
        }.awaitAll()
    }

    /** "Reconnect now" on a card waiting to reconnect, or "Reconnect" on one that stopped trying. */
    fun reconnectBroadcastHost(serverId: Int) {
        broadcastReconnectNow[serverId]?.let { it.complete(Unit); return }
        val runId = broadcastResults.firstOrNull { it.serverId == serverId }?.tmuxRunId ?: return
        launchBroadcastHostJob(serverId) { srv -> followBroadcastTmux(srv, runId) }
    }

    /** A host that had no tmux: installs it, behind the sudo check, then starts the run there. */
    fun installTmuxForBroadcast(serverId: Int) {
        val cmd = lastBroadcastCommand.takeIf { it.isNotBlank() } ?: return
        val card = broadcastResults.firstOrNull { it.serverId == serverId } ?: return
        // The host's attempt's own tmux run, as it would have started it.
        val runId = FleetRetry.tmuxRunId(broadcastCardRun[serverId] ?: lastBroadcastRunId, card.attempt)
        viewModelScope.launch {
            val srv = repository.getServerById(serverId) ?: return@launch
            installHostTool(srv, HostTool.Tmux) {
                launchBroadcastHostJob(serverId) { host -> broadcastHostInTmux(host, cmd, runId) }
            }
        }
    }

    /** A host that had no tmux: runs the command there as a plain broadcast does. */
    fun runBroadcastHostWithoutTmux(serverId: Int) {
        val cmd = lastBroadcastCommand.takeIf { it.isNotBlank() } ?: return
        launchBroadcastHostJob(serverId) { srv -> broadcastHostPlain(srv, cmd) }
    }

    /** Runs [block] for one host's card on its own, outside the broadcast that created the card. */
    private fun launchBroadcastHostJob(serverId: Int, block: suspend (ServerEntity) -> Unit) {
        if (broadcastHostJobs[serverId]?.isActive == true) return
        if (broadcastResults.none { it.serverId == serverId }) return
        broadcastStopRequested = false
        broadcastCardRun[serverId]?.let { historyRuns[it]?.dirty = true }
        updateBroadcastResult(serverId) { it.copy(output = "", truncated = false, status = BroadcastStatus.Running, note = null) }
        val job = viewModelScope.launch {
            try {
                val srv = repository.getServerById(serverId)
                if (srv == null) {
                    markRunningBroadcastsFailed(getApplication<Application>().getString(R.string.broadcast_host_removed), listOf(serverId))
                    return@launch
                }
                block(srv)
            } catch (e: CancellationException) {
                if (broadcastStopRequested) stopBroadcastTmuxRuns(listOf(serverId))
                markRunningBroadcastsFailed(getApplication<Application>().getString(R.string.broadcast_stopped), listOf(serverId))
                throw e
            } finally {
                broadcastHostJobs.remove(serverId)
                updateBroadcastExecuting()
            }
        }
        broadcastHostJobs[serverId] = job
        updateBroadcastExecuting()
    }

    /** Opens the run's tmux session on [serverId] in Terminal while its command runs. */
    fun attachBroadcastTmux(serverId: Int) {
        val runId = broadcastResults.firstOrNull { it.serverId == serverId }?.tmuxRunId ?: return
        viewModelScope.launch {
            val srv = repository.getServerById(serverId) ?: return@launch
            selectedServerId = srv.id
            attachTmuxSessionOn(srv, RemoteCommands.broadcastTmuxSession(runId), System.currentTimeMillis())
            navigateTo(Screen.Shell)
        }
    }

    /**
     * Adds [chunk] to [serverId]'s card before the transport reads on, as the action stream does.
     * Launched and left to run, a chunk could land after the run had finished: the card showed
     * failed with its last output missing, and its note was worded from that partial output.
     */
    private suspend fun appendBroadcastChunk(serverId: Int, chunk: String) {
        withContext(Dispatchers.Main.immediate) {
            val index = broadcastResults.indexOfFirst { it.serverId == serverId }
            if (index >= 0) {
                val current = broadcastResults[index]
                val appended = current.output + chunk
                val truncated = current.truncated || appended.length > BROADCAST_OUTPUT_MAX_CHARS
                broadcastResults[index] = current.copy(
                    output = if (truncated) appended.takeLast(BROADCAST_OUTPUT_MAX_CHARS) else appended,
                    truncated = truncated,
                )
            }
        }
    }

    private fun updateBroadcastResult(serverId: Int, change: (BroadcastResultItem) -> BroadcastResultItem) {
        val index = broadcastResults.indexOfFirst { it.serverId == serverId }
        if (index >= 0) broadcastResults[index] = change(broadcastResults[index])
    }

    /**
     * Ends [serverId]'s card from the transport's [result]: complete, or failed with a note saying
     * why (its exit status, a dropped connection, an SSH error) unless its output already ends so.
     */
    private fun finishBroadcastResult(serverId: Int, result: String, sudo: Boolean = false) {
        val app = getApplication<Application>()
        val exit = broadcastExitStatus(result)
        // sudo's own refusal says more than the status it exits with.
        val refused = if (sudo && exit != 0) {
            RemoteCommands.sudoRefusal(broadcastResults.firstOrNull { it.serverId == serverId }?.output.orEmpty())
        } else {
            null
        }
        val note = when {
            exit == 0 -> null
            refused != null -> app.getString(R.string.broadcast_sudo_refused, refused)
            exit != null -> app.getString(R.string.broadcast_exited_with, exit)
            result == "SSH Error: $SSH_CONNECTION_LOST" -> app.getString(R.string.broadcast_connection_lost)
            else -> result.removePrefix("SSH Error:").trim()
        }
        updateBroadcastResult(serverId) { current ->
            current.copy(
                status = if (exit == 0) BroadcastStatus.Success else BroadcastStatus.Failure,
                note = note?.takeUnless { current.output.trimEnd().endsWith(it) },
            )
        }
    }

    /** Hosts of a rolling run still waiting for their batch: they will not run now. */
    private fun markWaitingBroadcastsNotRun(message: String) {
        for (i in broadcastResults.indices) {
            val current = broadcastResults[i]
            if (current.status == BroadcastStatus.Waiting) broadcastResults[i] = current.copy(status = BroadcastStatus.NotRun, note = message)
        }
    }

    private fun markRunningBroadcastsFailed(message: String, serverIds: List<Int>? = null) {
        for (i in broadcastResults.indices) {
            val current = broadcastResults[i]
            if (serverIds != null && current.serverId !in serverIds) continue
            if (current.status in listOf(BroadcastStatus.Running, BroadcastStatus.Reconnecting, BroadcastStatus.Detached)) {
                broadcastResults[i] = current.copy(status = BroadcastStatus.Failure, note = message)
            }
        }
    }

    // PORT SCANNER MODULE
    fun runPortScanner() {
        val target = portScannerTarget.trim()
        if (target.isBlank()) return
        val ports = portScannerRange
            .split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..65535 }
            .distinct()
        if (ports.isEmpty()) return
        if (isPortScannerScanning) return
        isPortScannerScanning = true
        portScannerResults.clear()

        viewModelScope.launch {
            val operationId = "port-scan-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Scanning ${ports.size} ports on $target",
                destination = "network",
            )
            var succeeded = false
            try {
                val results = withContext(Dispatchers.IO) {
                    val limiter = Semaphore(32)
                    ports.map { port ->
                        async {
                            limiter.withPermit {
                                val status = try {
                                    probePort(target, port)
                                } catch (_: Exception) {
                                    "Closed"
                                }
                                port to status
                            }
                        }
                    }.awaitAll().sortedBy { it.first }
                }
                portScannerResults.addAll(results)
                succeeded = true
            } finally {
                isPortScannerScanning = false
                LongOperationNotifications.finish(getApplication(), operationId, succeeded)
            }
        }
    }

    // DNS LOOKUP MODULE
    fun runDnsLookup() {
        val target = dnsLookupTarget.trim()
        if (target.isBlank()) return
        if (isDnsLookupRunning) return
        isDnsLookupRunning = true
        dnsLookupError = null
        dnsLookupResults.clear()

        viewModelScope.launch {
            try {
                val type = when (dnsLookupType.uppercase()) {
                    "A" -> 1
                    "NS" -> 2
                    "CNAME" -> 5
                    "MX" -> 15
                    "TXT" -> 16
                    "AAAA" -> 28
                    else -> 1
                }
                val queryBytes = serializeDnsQuery(target, type, java.security.SecureRandom().nextInt(0x10000))
                val response = resolveDnsRaw(queryBytes)
                val results = parseDnsResponse(response, response.size)
                dnsLookupResults.addAll(results)
                if (results.isEmpty()) {
                    dnsLookupError = "No records found."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dnsLookupError = "DNS Lookup failed: ${e.message}"
            } finally {
                isDnsLookupRunning = false
            }
        }
    }

    /**
     * Send a raw DNS query and return the raw response. The system resolver (DnsResolver, API 29+)
     * goes first: it uses whatever DNS the current network actually provides — including Private
     * DNS — so it works on networks that block or intercept third-party resolvers, which is why a
     * hardcoded 8.8.8.8 UDP query "did nothing" on many phone networks. Direct UDP against public
     * resolvers, then TCP 53 (for networks that drop UDP DNS), remain as fallbacks.
     */
    private suspend fun resolveDnsRaw(query: ByteArray): ByteArray {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return systemDnsRawQuery(query)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fall through to direct queries.
            }
        }
        var lastError: Exception? = null
        return withContext(Dispatchers.IO) {
            for (server in listOf("8.8.8.8", "1.1.1.1")) {
                try {
                    return@withContext udpDnsQuery(server, query)
                } catch (e: Exception) {
                    lastError = e
                }
                try {
                    return@withContext tcpDnsQuery(server, query)
                } catch (e: Exception) {
                    lastError = e
                }
            }
            throw lastError ?: java.io.IOException("no resolver reachable")
        }
    }

    /**
     * API 37 deprecated `DnsResolver.getInstance()` in favour of a `Context`/`Looper` constructor —
     * which only exists from 37. This path is reachable from API 29, so the singleton stays as the
     * fallback for everything below that.
     */
    @androidx.annotation.RequiresApi(29)
    private fun dnsResolver(): android.net.DnsResolver =
        if (Build.VERSION.SDK_INT >= 37) {
            android.net.DnsResolver(getApplication(), android.os.Looper.getMainLooper())
        } else {
            @Suppress("DEPRECATION")
            android.net.DnsResolver.getInstance()
        }

    @androidx.annotation.RequiresApi(29)
    private suspend fun systemDnsRawQuery(query: ByteArray): ByteArray =
        suspendCancellableCoroutine { cont ->
            val signal = android.os.CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            dnsResolver().rawQuery(
                null, // default network
                query,
                android.net.DnsResolver.FLAG_EMPTY,
                Dispatchers.IO.asExecutor(),
                signal,
                object : android.net.DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(answer: ByteArray, rcode: Int) {
                        if (cont.isActive) cont.resumeWith(Result.success(answer))
                    }

                    override fun onError(error: android.net.DnsResolver.DnsException) {
                        if (cont.isActive) cont.resumeWith(Result.failure(error))
                    }
                },
            )
        }

    private fun udpDnsQuery(server: String, query: ByteArray): ByteArray =
        java.net.DatagramSocket().use { socket ->
            socket.soTimeout = 4000
            socket.send(java.net.DatagramPacket(query, query.size, java.net.InetAddress.getByName(server), 53))
            val buf = ByteArray(4096)
            val packet = java.net.DatagramPacket(buf, buf.size)
            socket.receive(packet)
            packet.data.copyOf(packet.length)
        }

    private fun tcpDnsQuery(server: String, query: ByteArray): ByteArray =
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress(server, 53), 4000)
            socket.soTimeout = 4000
            val out = java.io.DataOutputStream(socket.getOutputStream())
            out.writeShort(query.size)
            out.write(query)
            out.flush()
            val input = java.io.DataInputStream(socket.getInputStream())
            val len = input.readUnsignedShort()
            val buf = ByteArray(len)
            input.readFully(buf)
            buf
        }

    // WHOIS MODULE
    fun runWhois() {
        val target = whoisTarget.trim()
        if (target.isBlank()) return
        if (isWhoisRunning) return
        isWhoisRunning = true
        whoisError = null
        whoisResult = ""

        viewModelScope.launch {
            try {
                val initialServer = if (isIpAddress(target)) "whois.arin.net" else "whois.iana.org"
                val firstResponse = withContext(Dispatchers.IO) {
                    queryWhoisServer(initialServer, target)
                }
                val referral = extractReferralServer(firstResponse)

                val finalResponse = if (referral != null) {
                    try {
                        withContext(Dispatchers.IO) {
                            queryWhoisServer(referral, target)
                        }
                    } catch (e: Exception) {
                        firstResponse + "\n\n[Warning: Failed to query referred server '$referral': ${e.message}]"
                    }
                } else {
                    firstResponse
                }

                whoisResult = finalResponse
                if (finalResponse.isBlank()) {
                    whoisError = "No registration records returned."
                }
            } catch (e: Exception) {
                whoisError = "WHOIS lookup failed: ${e.message}"
            } finally {
                isWhoisRunning = false
            }
        }
    }

    // SPEED TEST MODULE
    fun cancelSpeedTest() {
        if (!isSpeedTestRunning) return
        activeSpeedTestOperationId?.let(cancelledSpeedTestOperationIds::add)
        speedTestJob?.cancel()
        speedTestJob = null
        isSpeedTestRunning = false
    }

    /**
     * HTTP download throughput test: stream [speedTestUrl] for up to ~15s (or until it ends),
     * reporting live Mbps as bytes arrive. TTFB is captured as a rough latency figure. Runs on IO;
     * cancellable. No SSH host required — this measures the phone's own link to the endpoint.
     */
    fun runSpeedTest() {
        if (isSpeedTestRunning) return
        val url = speedTestUrl.trim()
        if (url.isBlank()) { speedTestError = "Enter a download URL."; return }
        // HTTPS only, checked here: the network policy permits cleartext for WebDAV shares the
        // user sets to plain HTTP, so it no longer refuses an http:// speed-test URL on its own.
        speedTestUrlError(url)?.let { speedTestError = it; return }
        speedTestJob?.cancel()
        isSpeedTestRunning = true
        speedTestError = null
        speedTestMbps = null
        speedTestBytes = 0L
        speedTestLatencyMs = null
        val runGeneration = ++speedTestRunGeneration
        speedTestJob = viewModelScope.launch {
            val operationId = "speed-test-${UUID.randomUUID()}"
            activeSpeedTestOperationId = operationId
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Testing download speed",
                destination = "network",
            )
            var succeeded = false
            try {
                withContext(Dispatchers.IO) {
                    val parsed = java.net.URL(url)
                    val conn = (parsed.openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "OmniTerm-SpeedTest")
                        instanceFollowRedirects = true
                    }
                    val startedAt = System.nanoTime()
                    // A non-2xx response and a cancelled download both leave the socket connected
                    // with its stream unread, which parks it in the keep-alive pool until GC.
                    // Nothing below closes it on those paths, so own the whole connection here.
                    try {
                        conn.connect()
                        val ttfb = (System.nanoTime() - startedAt) / 1_000_000
                        withContext(Dispatchers.Main) {
                            if (runGeneration == speedTestRunGeneration) speedTestLatencyMs = ttfb
                        }
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            throw java.io.IOException("HTTP $code from server")
                        }
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            var total = 0L
                            val downloadStart = System.nanoTime()
                            val deadline = downloadStart + 15_000_000_000L  // 15s cap
                            var lastEmit = downloadStart
                            while (isActive) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                val now = System.nanoTime()
                                // Throttle UI updates to ~10/s.
                                if (now - lastEmit > 100_000_000L) {
                                    lastEmit = now
                                    val secs = (now - downloadStart) / 1e9
                                    val mbps = if (secs > 0) (total * 8.0) / 1e6 / secs else 0.0
                                    val snapshotTotal = total
                                    withContext(Dispatchers.Main) {
                                        if (runGeneration == speedTestRunGeneration) {
                                            speedTestBytes = snapshotTotal
                                            speedTestMbps = mbps
                                        }
                                    }
                                    LongOperationNotifications.update(
                                        getApplication(),
                                        operationId,
                                        "Testing download speed",
                                        snapshotTotal,
                                        conn.contentLengthLong.coerceAtLeast(0L),
                                    )
                                }
                                if (now > deadline) break
                            }
                            val secs = (System.nanoTime() - downloadStart) / 1e9
                            val mbps = if (secs > 0) (total * 8.0) / 1e6 / secs else 0.0
                            val finalTotal = total
                            withContext(Dispatchers.Main) {
                                if (runGeneration == speedTestRunGeneration) {
                                    speedTestBytes = finalTotal
                                    speedTestMbps = mbps
                                }
                            }
                            succeeded = isActive
                        }
                    } finally {
                        conn.disconnect()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (runGeneration == speedTestRunGeneration) {
                    speedTestError = "Speed test failed: ${e.message}"
                }
            } finally {
                if (runGeneration == speedTestRunGeneration) isSpeedTestRunning = false
                LongOperationNotifications.finish(
                    getApplication(),
                    operationId,
                    succeeded,
                    cancelled = cancelledSpeedTestOperationIds.remove(operationId),
                )
                if (activeSpeedTestOperationId == operationId) activeSpeedTestOperationId = null
            }
        }
    }

    fun savePinConfiguration(pin: String) {
        val stored = hashPinForStorage(pin)
        savedPin = stored
        isAppLockEnabled = true
        resetPinThrottle()
        viewModelScope.launch {
            repository.insertSetting("app_pin", stored)
            repository.insertSetting("app_lock_enabled", "true")
        }
    }

    fun saveAppLockToggle(enabled: Boolean) {
        isAppLockEnabled = enabled
        if (!enabled) {
            useBiometrics = false
            isAppLocked = false
            appLockGrace.close()
        }
        viewModelScope.launch {
            repository.insertSetting("app_lock_enabled", enabled.toString())
            if (!enabled) {
                repository.insertSetting("biometrics_enabled", "false")
            }
        }
    }

    fun saveBiometricsToggle(enabled: Boolean) {
        viewModelScope.launch {
            val next = enabled && isAppLockEnabled && !savedPin.isNullOrBlank()
            repository.insertSetting("biometrics_enabled", next.toString())
            useBiometrics = next
        }
    }

    /** Persist and apply the auto-refresh interval (seconds, clamped 5..300). */
    fun saveTelemetryInterval(seconds: Int) {
        val s = seconds.coerceIn(5, 300)
        viewModelScope.launch {
            repository.insertSetting("telemetry_interval", s.toString())
            telemetryIntervalMs = s * 1000L
        }
    }

    fun saveRetentionSetting(days: Int) {
        viewModelScope.launch {
            repository.insertSetting("metrics_retention", days.toString())
            metricsRetentionDays = days
        }
    }

    fun saveAlertHistoryLimit(limit: Int) {
        val next = limit.coerceIn(10, 100)
        viewModelScope.launch {
            repository.insertSetting("alert_history_limit", next.toString())
            alertHistoryLimit = next
            repository.pruneAlertHistoryPerServer(next)
        }
    }

    fun saveAutomationEnabled(enabled: Boolean) {
        automationEnabled = enabled
        viewModelScope.launch { repository.insertSetting(Automation.SETTING_ENABLED, enabled.toString()) }
    }

    /** Why [script] cannot be run by automation, or null when it can: Script Check's own rules. */
    fun automationProblem(script: QuickScriptEntity?): String? =
        UnattendedScripts.problem(script, script?.let { commandDangerHits(it.command) }.orEmpty(), UnattendedScripts.Runner.AUTOMATION)

    /**
     * Makes a token that runs [scriptId] on [serverIds] and hands it to [onCreated], the only time
     * it is ever shown: only its hash is kept.
     */
    fun createAutomationGrant(scriptId: Int, serverIds: List<Int>, label: String, onCreated: (String) -> Unit) {
        val token = Automation.newToken()
        viewModelScope.launch {
            repository.insertAutomationGrant(
                AutomationGrantEntity(
                    scriptId = scriptId,
                    serverIds = Automation.joinServerIds(serverIds),
                    tokenHash = Automation.hash(token),
                    label = label.trim(),
                    createdAt = System.currentTimeMillis(),
                ),
            )
            withContext(Dispatchers.Main) { onCreated(token) }
        }
    }

    fun revokeAutomationGrant(id: Int) {
        viewModelScope.launch { repository.deleteAutomationGrant(id) }
    }

    /** Grant [grantId]'s uses, newest first. */
    fun automationUses(grantId: Int): Flow<List<AutomationUseEntity>> = repository.automationUsesFlow(grantId)

    /** Whether runs with grant [id]'s token show a notification ([RunNotify]). */
    fun saveAutomationNotify(id: Int, notify: String) {
        viewModelScope.launch { repository.setAutomationGrantNotify(id, notify) }
    }

    // ── AI ASSISTANTS (MCP) ──
    /** The MCP server's settings, live from the settings table. */
    val mcpConfig: StateFlow<McpConfig> = repository.settingsFlow
        .map { rows -> McpConfig.from(rows.associate { it.key to it.value }) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, McpConfig())
    val mcpState: StateFlow<McpServerState> = McpService.state
    val mcpCalls = repository.mcpCallsFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val mcpApprovals: StateFlow<List<McpApprovals.Pending>> = McpApprovals.pending

    /** Turns the server on or off. The screen asks for the lock, and makes a token, before turning it on. */
    fun saveMcpEnabled(enabled: Boolean) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            repository.insertSetting(McpSettings.ENABLED, enabled.toString())
            if (enabled) McpService.start(app) else McpService.stop(app)
        }
    }

    /** Makes the server's token and hands it to [onCreated], the only time it is shown: only its hash is kept. */
    fun makeMcpToken(onCreated: (String) -> Unit) {
        val token = Automation.newToken()
        viewModelScope.launch {
            repository.insertSetting(McpSettings.TOKEN_HASH, Automation.hash(token))
            withContext(Dispatchers.Main) { onCreated(token) }
        }
    }

    /** Revokes the token: every assistant is refused until a new one is made. */
    fun revokeMcpToken() {
        viewModelScope.launch { repository.deleteSetting(McpSettings.TOKEN_HASH) }
    }

    fun saveMcpHosts(ids: Collection<Int>) {
        viewModelScope.launch { repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(ids)) }
    }

    fun saveMcpAnyCommand(allowed: Boolean) {
        viewModelScope.launch { repository.insertSetting(McpSettings.ANY_COMMAND, allowed.toString()) }
    }

    fun saveMcpPort(port: Int) {
        viewModelScope.launch { repository.insertSetting(McpSettings.PORT, port.toString()) }
    }

    /** The host a computer reaches the server through, and the port on it; null for this phone only. */
    fun saveMcpTunnel(hostId: Int?, port: Int) {
        viewModelScope.launch {
            repository.insertSetting(McpSettings.TUNNEL_HOST, hostId?.toString().orEmpty())
            repository.insertSetting(McpSettings.TUNNEL_PORT, port.toString())
        }
    }

    fun clearMcpCalls() {
        viewModelScope.launch { repository.clearMcpCalls() }
    }

    /** Whether runs an AI assistant starts show a notification ([RunNotify]). */
    fun saveMcpNotify(notify: String) {
        viewModelScope.launch { repository.insertSetting(McpSettings.NOTIFY, RunNotify.of(notify)) }
    }

    /** The user's answer to an assistant's request; the dialog asks for the lock before approving. */
    fun answerMcpApproval(id: Int, approved: Boolean) = McpApprovals.answer(id, approved)

    // ── TUNNELS ──
    /** The tunnels hosts can go through, without their configurations. */
    val tunnels = repository.tunnelsFlow.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val tunnelStatuses = TunnelManager.statuses
    /** Why a tunnel that last failed to start did, by id. */
    val tunnelProblems = TunnelManager.problems

    /** What is wrong with a pasted configuration, or with Tailscale settings, or null when they can be used. */
    fun checkTunnelConfig(config: String, kind: String = TunnelKinds.WIREGUARD): String? = TunnelManager.check(kind, config)

    /**
     * Saves a new tunnel ([id] null) or renames one, replacing its configuration when [config] is
     * given. A tunnel whose configuration changed stops at once, so nothing keeps going through the
     * old one; its connections reconnect through the new one. [directWifi] is the Wi-Fi networks
     * it is not needed on ([TunnelNetworks]); null keeps the ones it has. [kind] is a new tunnel's.
     */
    fun saveTunnel(
        id: Int?,
        name: String,
        config: String?,
        directWifi: List<String>? = null,
        kind: String = TunnelKinds.WIREGUARD,
        onResult: (String?) -> Unit,
    ) {
        viewModelScope.launch { onResult(storeTunnel(id, name, config, directWifi, kind, newNode = false)) }
    }

    /**
     * Saves a Tailscale tunnel from its editor. An empty auth key keeps the one it has. Moving it to
     * another control server makes it a new device there, which signs in again.
     */
    fun saveTailscaleTunnel(id: Int?, name: String, settings: TailscaleSettings, directWifi: List<String>, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val before = id?.let { withContext(Dispatchers.IO) { repository.getTunnel(it) } }?.let { TailscaleSettings.parse(it.config) }
            val merged = if (before != null && settings.authKey.isBlank()) settings.copy(authKey = before.authKey) else settings
            val config = merged.toConfig()
            val changed = before == null || before.toConfig() != config
            val newNode = before != null && !before.sameServerAs(merged)
            onResult(storeTunnel(id, name, config.takeIf { changed }, directWifi, TunnelKinds.TAILSCALE, newNode))
        }
    }

    /** A Tailscale tunnel's settings for its editor, without the auth key; [hasKey] says whether it has one. */
    fun loadTailscaleSettings(id: Int, onResult: (settings: TailscaleSettings?, hasKey: Boolean) -> Unit) {
        viewModelScope.launch {
            val settings = withContext(Dispatchers.IO) { repository.getTunnel(id) }?.let { TailscaleSettings.parse(it.config) }
            onResult(settings?.copy(authKey = ""), !settings?.authKey.isNullOrBlank())
        }
    }

    /** The saved hostname only; both service-token fields remain off the screen. */
    fun loadAccessSettings(id: Int, onResult: (CloudflareAccessSettings?) -> Unit) {
        viewModelScope.launch {
            val settings = withContext(Dispatchers.IO) { repository.getTunnel(id) }
                ?.let { CloudflareAccessSettings.parse(it.config) }
            onResult(settings?.forEditor())
        }
    }

    /** Used by both Save and Test; empty token fields retain the encrypted saved token. */
    suspend fun accessConfig(id: Int?, settings: CloudflareAccessSettings): String {
        val before = id?.let { withContext(Dispatchers.IO) { repository.getTunnel(it) } }
            ?.let { CloudflareAccessSettings.parse(it.config) }
        return settings.keepingToken(before).toConfig()
    }

    fun saveAccessTunnel(id: Int?, name: String, settings: CloudflareAccessSettings, directWifi: List<String>, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            onResult(storeTunnel(id, name, accessConfig(id, settings), directWifi, TunnelKinds.CLOUDFLARE_ACCESS, newNode = false))
        }
    }

    /** Brings tunnel [id] up now, so a Tailscale tunnel shows its sign-in page; a failure shows on its card. */
    fun connectTunnel(id: Int) {
        viewModelScope.launch(Dispatchers.IO) { runCatching { TunnelManager.start(id) } }
    }

    private suspend fun storeTunnel(id: Int?, name: String, config: String?, directWifi: List<String>?, kind: String, newNode: Boolean): String? {
        val trimmedName = name.trim()
        val problem = when {
            trimmedName.isEmpty() -> "Give the tunnel a name."
            tunnels.value.any { it.id != id && it.name.equals(trimmedName, ignoreCase = true) } -> "Another tunnel is called \"$trimmedName\"."
            id == null && config.isNullOrBlank() -> "Paste or import the tunnel's configuration."
            config != null && config.isNotBlank() -> withContext(Dispatchers.Default) { checkTunnelConfig(config, kind) }
            else -> null
        }
        if (problem != null) return problem
        val result = runCatching {
            if (id == null) {
                repository.insertTunnel(
                    TunnelEntity(name = trimmedName, kind = kind, config = config.orEmpty(), directWifi = TunnelNetworks.stored(directWifi.orEmpty())),
                )
            } else {
                val wifi = CurrentWifi.state.value.name
                val before = repository.tunnelDirectWifi(id).orEmpty()
                val direct = directWifi?.let(TunnelNetworks::stored) ?: before
                val oldName = repository.getTunnel(id)?.name
                repository.updateTunnel(id, trimmedName, config?.takeIf { it.isNotBlank() }, direct, newNode)
                if (!config.isNullOrBlank()) withContext(Dispatchers.IO) { TunnelManager.stop(id) }
                if (newNode) TailscaleNetwork.forget(id)
                // Naming, or no longer naming, the Wi-Fi the phone is on moves its hosts now.
                routesMoved(RouteChanges.onListSaved(id, before, direct, wifi))
                if (oldName != null && oldName != trimmedName) recheckTunnelDownIn(id)
            }
        }
        return result.exceptionOrNull()?.let { it.message ?: "The tunnel could not be saved." }
    }

    /** Deletes tunnel [id], unless a host still goes through it; then says which. */
    fun deleteTunnel(id: Int, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val users = repository.deleteTunnel(id)
            if (users.isNotEmpty()) {
                onResult("Still used by ${users.joinToString(", ")}. Choose another tunnel, or none, for them first.")
                return@launch
            }
            withContext(Dispatchers.IO) { TunnelManager.stop(id) }
            TailscaleNetwork.forget(id)
            onResult(null)
        }
    }

    /**
     * The phone joined or left a Wi-Fi ([was], [now]; null is none, or not known): the hosts of
     * each tunnel that is not needed on one of the two change route.
     */
    private suspend fun followNetwork(was: String?, now: String?) {
        routesMoved(RouteChanges.onNetwork(repository.tunnelsFlow.first(), was, now))
    }

    /**
     * The hosts of the tunnels in [moved] changed route: what they kept open over the old one goes
     * ([leaveRouteOf]), the change is announced ([RouteChanges.moves]), and each is checked again
     * over its new route at once, so none keeps showing what its old route said ("Offline (tunnel
     * down)" on the Wi-Fi it now goes direct on, or "Online" from a direct check once it is behind
     * a tunnel that is down).
     */
    private suspend fun routesMoved(moved: RouteChanges.Moved) {
        if (moved.isEmpty()) return
        if (moved.direct.isNotEmpty()) leaveRouteOf(moved.direct, nowDirect = true)
        if (moved.tunnelled.isNotEmpty()) leaveRouteOf(moved.tunnelled, nowDirect = false)
        RouteChanges.announce(moved)
        viewModelScope.launch(Dispatchers.IO) { recheckHostsOf(moved.tunnels) }
    }

    /**
     * A renamed tunnel's hosts and shares that show why it carries nothing said so in its old name
     * (the reason is the tunnel's own words): checks them again now, so it reads in the new one.
     * Badges need no check: they look the name up as they show ([TunnelManager.names]).
     */
    private suspend fun recheckTunnelDownIn(tunnelId: Int) {
        val hosts = repository.getAllServers().any { it.tunnelId == tunnelId && it.id in tunnelDownReasons }
        if (hosts) viewModelScope.launch(Dispatchers.IO) { recheckHostsOf(setOf(tunnelId)) }
        val shares = repository.getAllNetworkShares().filter { it.tunnelId == tunnelId && it.id in shareTunnelDownReasons }
        for (share in shares) viewModelScope.launch(Dispatchers.IO) { updateNetworkShareAvailability(share) }
    }

    /** Checks the hosts of [tunnelIds] again now, shown as being checked until each answers. */
    private suspend fun recheckHostsOf(tunnelIds: Set<Int>) {
        val hosts = repository.getAllServers().filter { it.tunnelId in tunnelIds && it.autoRefresh }
        if (hosts.isEmpty()) return
        markChecking(hosts)
        coroutineScope {
            for (host in hosts) {
                launch {
                    repository.getServerById(host.id)?.let { probeServer(it) }
                    doneRechecking(listOf(host.id))
                }
            }
        }
    }

    /**
     * Moves the hosts of [tunnelIds] off the route they just left: their kept connections over it
     * close, their terminals reconnect over the route they have now, their SSH forwards stop, and
     * a tunnel its hosts no longer go through ([nowDirect]) comes down.
     */
    private suspend fun leaveRouteOf(tunnelIds: Set<Int>, nowDirect: Boolean) {
        for (server in repository.getAllServers().filter { it.tunnelId in tunnelIds }) {
            runCatching { buildCredentials(server) }.getOrNull()?.let { current ->
                val left = if (nowDirect) {
                    current.copy(tunnelId = server.tunnelId, tunnelHost = server.tunnelHost)
                } else {
                    current.copy(tunnelId = null, tunnelHost = "")
                }
                sshTransport.forgetCredentials(left)
                JschSftp.forgetCredentials(left)
            }
            leaveOldRoute(server.id)
        }
        if (nowDirect) withContext(Dispatchers.IO) { tunnelIds.forEach(TunnelManager::stop) }
    }

    /**
     * Ends what host [serverId] has open over a route it no longer uses: its SSH forwards stop and
     * its terminals reconnect over the route it has now. Returns how many terminals and forwards.
     */
    private suspend fun leaveOldRoute(serverId: Int): Pair<Int, Int> {
        val forwards = repository.getAllPortForwards().filter { it.serverId == serverId && isTunnelActive(it.id) }
        forwards.forEach { stopTunnel(it.id) }
        val shells = activeSessions.filter { it.serverId == serverId && !it.userClosed }
        val reconnect = autoRefreshOn(serverId)
        shells.forEach { shell ->
            runCatching { shell.session.close() }
            if (reconnect) {
                reconnectSession(shell)
            } else {
                // Auto refresh off: closed on the old route, reconnected when the user asks.
                shell.disconnectError = getApplication<Application>().getString(R.string.connection_lost_auto_refresh_off)
            }
        }
        return (if (reconnect) shells.size else 0) to forwards.size
    }

    /** Takes tunnel [id] down now; it starts again when a host next needs it. */
    fun stopTunnelNow(id: Int) {
        viewModelScope.launch(Dispatchers.IO) { TunnelManager.stop(id) }
    }

    /** The server stays on across restarts of the app while the user has it on. */
    private fun resumeMcpServer() {
        viewModelScope.launch {
            if (repository.getSetting(McpSettings.ENABLED) == "true") McpService.start(getApplication())
        }
    }

    fun saveAlertsEnabled(enabled: Boolean) {
        alertsEnabled = enabled
        viewModelScope.launch {
            alertStateMutex.withLock {
                repository.insertSetting("alerts_enabled", enabled.toString())
                val active = repository.getActiveAlerts()
                if (!enabled) {
                    active.forEach { clearAlertNotification(it.ruleId, it.serverId) }
                } else {
                    val now = System.currentTimeMillis()
                    val rules = repository.getAllRules().associateBy { it.id }
                    active.filter { OpenAlerts.isFiring(it, now) }.forEach { alert ->
                        val rule = rules[alert.ruleId]
                        val subject = alertSubject(alert.serverId)
                        if (rule != null && subject != null) postAlertNotification(subject, rule, alert.currentValue)
                    }
                }
            }
        }
    }

    fun saveFlagSecureToggle(enabled: Boolean) {
        viewModelScope.launch {
            repository.insertSetting("flag_secure", enabled.toString())
            isFlagSecureEnabled = enabled
        }
    }

    fun saveHideSensitiveInfo(enabled: Boolean) {
        viewModelScope.launch {
            repository.insertSetting("hide_sensitive_info", enabled.toString())
            hideSensitiveInfo = enabled
            HostDisplay.hideSensitiveInfo = enabled
        }
    }

    fun saveKeepScreenOnToggle(enabled: Boolean) {
        // Apply the user's intent immediately. Keeping these state writes behind the suspended
        // database insert lets an older enable complete after battery saver has released the flag,
        // incorrectly turning the screen lock back on.
        defaultKeepScreenOn = enabled
        isKeepScreenOnEnabled = enabled
        viewModelScope.launch { repository.insertSetting("keep_screen_on", enabled.toString()) }
    }

    // ── Battery saver ─────────────────────────────────────────────────────────
    // When enabled and the battery drains to the threshold while unplugged, shed the app's main
    // battery costs without any new permissions: keep-screen-on released, telemetry polling paused,
    // persistent (tmux) terminals parked in their resumable state. Battery level comes from the
    // sticky ACTION_BATTERY_CHANGED broadcast, which needs no permission.
    // (State vars live above the main init block with the other settings-backed properties —
    // loadSecuritySettings() writes them synchronously during construction.)

    fun saveBatterySaverEnabled(on: Boolean) {
        batterySaverEnabled = on
        if (!on) {
            batterySaverSuppressedUntilRecovery = false
            deactivateBatterySaver()
        } else {
            evaluateCachedBatterySample()
        }
        viewModelScope.launch { repository.insertSetting("battery_saver_enabled", on.toString()) }
    }

    fun saveBatterySaverThreshold(pct: Int) {
        batterySaverThresholdPct = pct.coerceIn(5, 50)
        evaluateCachedBatterySample()
        viewModelScope.launch { repository.insertSetting("battery_saver_threshold", batterySaverThresholdPct.toString()) }
    }

    private val batteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            val level = intent?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: return
            if (level < 0) return
            val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val status = intent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                status == android.os.BatteryManager.BATTERY_STATUS_FULL
            onBatterySample(level * 100 / scale, charging)
        }
    }

    // Registered in a late init block (below the property) so the receiver exists by then;
    // unregistered in onCleared. ACTION_BATTERY_CHANGED is a protected system broadcast, so a
    // NOT_EXPORTED context receiver still gets it.
    init {
        ContextCompat.registerReceiver(
            getApplication<Application>(),
            batteryReceiver,
            android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun onBatterySample(pct: Int, charging: Boolean) {
        lastBatteryPercent = pct
        lastBatteryCharging = charging
        evaluateCachedBatterySample()
    }

    private fun evaluateCachedBatterySample() {
        val pct = lastBatteryPercent ?: return
        if (!batterySettingsLoaded || !batterySaverEnabled) return
        val charging = lastBatteryCharging
        val recovered = charging || pct >= batterySaverThresholdPct + 5
        if (recovered) {
            batterySaverSuppressedUntilRecovery = false
            if (showBatterySaverDialog && !batterySaverActive) {
                showBatterySaverDialog = false
                cancelBatterySaverNotification()
            }
        }
        if (batterySaverActive) {
            // Recover automatically once plugged in or comfortably above the threshold (+5 of
            // hysteresis so the boundary doesn't flap the saver on/off).
            if (recovered) deactivateBatterySaver()
        } else if (
            !showBatterySaverDialog &&
            !batterySaverSuppressedUntilRecovery &&
            !charging &&
            pct <= batterySaverThresholdPct
        ) {
            requestBatterySaver(pct)
        }
    }

    private fun requestBatterySaver(pct: Int) {
        batterySaverEngagedAtPct = pct
        showBatterySaverDialog = true
        postBatterySaverNotification(pct, active = false)
    }

    /** Applies the power-saving actions only after the user accepts the low-battery prompt. */
    fun confirmBatterySaver() {
        if (!showBatterySaverDialog || !batterySaverEnabled) return
        activateBatterySaver(batterySaverEngagedAtPct)
    }

    /** Declines this low-battery episode without repeatedly prompting at the same percentage. */
    fun dismissBatterySaverPrompt() {
        if (!showBatterySaverDialog || batterySaverActive) return
        batterySaverSuppressedUntilRecovery = true
        showBatterySaverDialog = false
        cancelBatterySaverNotification()
    }

    private fun activateBatterySaver(pct: Int) {
        batterySaverActive = true
        batterySaverEngagedAtPct = pct
        showBatterySaverDialog = false
        isKeepScreenOnEnabled = false
        // Pause the auto-refresh loop and any probes in flight.
        pollingJob?.cancel()
        activeProbes.values.forEach { it.cancel() }
        activeProbes.clear()
        // Park persistent (tmux) terminals in their resumable state — the remote session keeps
        // running and reattaches on the next connect. Non-persistent shells are left alone:
        // closing them would kill the remote shell, which is the opposite of resumable.
        persistAndLeaveSessions(activeSessions.filter { it.persistent }.map { it.id })
        postBatterySaverNotification(pct, active = true)
    }

    /** Manual or automatic exit from battery saver: restart the paused auto-refresh loop. */
    fun resumeFromBatterySaver() {
        // A manual override must survive subsequent broadcasts at the same low percentage. Re-arm
        // automatic saving only after charging or the configured hysteresis point is reached.
        batterySaverSuppressedUntilRecovery = true
        deactivateBatterySaver()
    }

    private fun deactivateBatterySaver() {
        batterySaverActive = false
        showBatterySaverDialog = false
        cancelBatterySaverNotification()
        startTelemetryPolling()
        startNetworkShareAvailabilityProbe()
    }

    private fun cancelBatterySaverNotification() {
        getApplication<Application>().getSystemService(NotificationManager::class.java)
            ?.cancel(BATTERY_SAVER_CHANNEL_ID.hashCode())
    }

    /** Surfaces both the opt-in prompt and the accepted state while the app is backgrounded. */
    private fun postBatterySaverNotification(pct: Int, active: Boolean) {
        val app = getApplication<Application>()
        val nm = notificationChannel(BATTERY_SAVER_CHANNEL_ID, "Battery saver", NotificationManager.IMPORTANCE_DEFAULT) ?: return
        val openApp = PendingIntent.getActivity(
            app,
            BATTERY_SAVER_CHANNEL_ID.hashCode(),
            // Explicit by construction; the package is pinned too so the PendingIntent's target
            // cannot be re-resolved, and so CodeQL's implicit-PendingIntent dataflow can see it.
            Intent(app, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }.setPackage(app.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(app, BATTERY_SAVER_CHANNEL_ID)
            .setContentTitle(if (active) "OmniTerm battery saver on" else "Start OmniTerm battery saver?")
            .setContentText(
                if (active) {
                    "Battery at $pct% — keep-screen-on released, auto-refresh paused, tmux terminals parked."
                } else {
                    "Battery at $pct%. Open OmniTerm to start saving; nothing has been interrupted."
                }
            )
            .setSmallIcon(R.drawable.ic_stat_omniterm)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp)
            .setOngoing(active)
            .setAutoCancel(!active)
            .build()
        nm.notify(BATTERY_SAVER_CHANNEL_ID.hashCode(), n)
    }

    fun requestKeepScreenOnToggle() {
        if (isKeepScreenOnEnabled) {
            isKeepScreenOnEnabled = false
        } else {
            showKeepScreenOnBatteryWarning = true
        }
    }

    /**
     * Toggle keep-screen-on for this session without the battery-warning follow-up. Used by the
     * terminal long-press popup, where the user has already chosen the option from an explicit menu
     * and a second confirmation dialog is redundant friction.
     */
    fun toggleKeepScreenOnDirect() {
        isKeepScreenOnEnabled = !isKeepScreenOnEnabled
    }

    fun saveDarkModeToggle(enabled: Boolean?) {
        viewModelScope.launch {
            repository.insertSetting("dark_mode", enabled?.toString() ?: "")
            isDarkModeEnabled = enabled
        }
    }

    fun saveAmoledToggle(enabled: Boolean) {
        viewModelScope.launch {
            repository.insertSetting("amoled", enabled.toString())
            isAmoledEnabled = enabled
        }
    }

    fun saveEditorHighlightLimit(limit: Int) {
        val clamped = clampHighlightLimit(limit)
        editorHighlightLimit = clamped
        viewModelScope.launch { repository.insertSetting("editor_highlight_limit", clamped.toString()) }
    }

    fun saveBackgroundKeepAliveToggle(enabled: Boolean) {
        viewModelScope.launch {
            repository.insertSetting("background_keep_alive", enabled.toString())
            isBackgroundKeepAlive = enabled
            TerminalSessionManager.isBackgroundKeepAlive = enabled
            if (enabled && activeKeepaliveSessionsCount > 0) {
                startKeepAliveService()
            } else if (!enabled) {
                stopKeepAliveService()
            }
        }
    }

    fun saveSftpLargeBatchThresholds(fileCount: Int, bytes: Long) {
        val count = fileCount.coerceIn(1, 10_000)
        val size = bytes.coerceAtLeast(1_000_000_000L)
        viewModelScope.launch {
            repository.insertSetting("sftp_large_batch_file_threshold", count.toString())
            repository.insertSetting("sftp_large_batch_bytes_threshold", size.toString())
            sftpLargeBatchFileThreshold = count
            sftpLargeBatchBytesThreshold = size
        }
    }

    fun removeSecurityPin() {
        viewModelScope.launch {
            repository.deleteSetting("app_pin")
            repository.deleteSetting("app_lock_enabled")
            repository.deleteSetting("biometrics_enabled")
            repository.deleteSetting("pin_failed_attempts")
            repository.deleteSetting("pin_locked_until")
            savedPin = null
            isAppLockEnabled = false
            useBiometrics = false
            isAppLocked = false
            appLockGrace.close()
            failedPinAttempts = 0
            pinLockedUntilMs = 0L
        }
    }

    /** Recent real telemetry samples for live CPU/RAM charts, with their actual poll times. */
    fun fetchCachedSparkline(serverId: Int): List<Float> =
        cpuSparklineCache[serverId] ?: emptyList()

    fun fetchCachedRamSparkline(serverId: Int): List<Float> =
        ramSparklineCache[serverId] ?: emptyList()

    fun fetchCachedSparklineTimestamps(serverId: Int): List<Long> =
        sparklineTimestampCache[serverId] ?: emptyList()

    // ACTIVE ALERTS CONFLICT CORRECTION
    fun acknowledgeAlert(alertId: Int) {
        viewModelScope.launch {
            alertStateMutex.withLock {
                repository.getActiveAlerts().find { it.id == alertId }?.let {
                    recordAlertHistory(it, "acknowledged")
                    clearAlertNotification(it.ruleId, it.serverId)
                }
                repository.setAcknowledged(alertId, true)
            }
        }
    }

    fun acknowledgeAllAlerts() {
        viewModelScope.launch {
            alertStateMutex.withLock {
                val now = System.currentTimeMillis()
                repository.getActiveAlerts()
                    .filter { OpenAlerts.isFiring(it, now) }
                    .forEach {
                        recordAlertHistory(it, "acknowledged")
                        clearAlertNotification(it.ruleId, it.serverId)
                    }
                repository.acknowledgeAll()
            }
        }
    }

    fun muteAlertForOneHour(alertId: Int) {
        viewModelScope.launch {
            alertStateMutex.withLock {
                val mutedUntil = System.currentTimeMillis() + 60 * 60 * 1000
                repository.getActiveAlerts().find { it.id == alertId }?.let {
                    recordAlertHistory(it, "muted")
                    clearAlertNotification(it.ruleId, it.serverId)
                }
                repository.muteAlert(alertId, mutedUntil)
            }
        }
    }

    fun unmuteAlert(alertId: Int) {
        viewModelScope.launch {
            alertStateMutex.withLock {
                val alert = repository.getActiveAlerts().find { it.id == alertId } ?: return@withLock
                repository.muteAlert(alertId, 0L)
                recordAlertHistory(alert.copy(mutedUntil = 0L), "unmuted")
                // A paused alert stays quiet until a check after auto refresh is back on.
                if (alertsEnabled && OpenAlerts.isFiring(alert.copy(mutedUntil = 0L), System.currentTimeMillis())) {
                    val rule = repository.getAllRules().find { it.id == alert.ruleId }
                    val subject = alertSubject(alert.serverId)
                    if (rule != null && subject != null) postAlertNotification(subject, rule, alert.currentValue)
                }
            }
        }
    }

    private suspend fun recordAlertHistory(alert: ActiveAlertEntity, status: String, knownServerName: String? = null) {
        val serverName = knownServerName ?: alertSubject(alert.serverId)?.name ?: "server"
        repository.insertAlertHistory(
            AlertHistoryEntity(
                activeAlertId = alert.id,
                serverId = alert.serverId,
                serverName = serverName,
                metricName = alert.metricName,
                currentValue = alert.currentValue,
                thresholdValue = alert.thresholdValue,
                severity = alert.severity,
                triggeredTime = alert.triggeredTime,
                historyTime = System.currentTimeMillis(),
                status = status,
                pausedAt = alert.pausedAt,
                resumedAt = alert.resumedAt,
            )
        )
        repository.pruneAlertHistoryForServer(alert.serverId, alertHistoryLimit)
    }

    fun clearAlertHistory() {
        viewModelScope.launch {
            repository.clearAlertHistory()
        }
    }

    fun updateAlertRule(rule: AlertRuleEntity) {
        viewModelScope.launch {
            alertStateMutex.withLock {
                val previous = repository.getAllRules().find { it.id == rule.id }
                // Evaluation changes make the old incident stale and must reset its trigger window.
                // A documentation-only notes edit must not silently resolve a live incident.
                val evaluationChanged = previous?.let { alertRuleEvaluationChanged(it, rule) } == true
                if (evaluationChanged) closeAlertsForRule(rule.id)
                repository.insertRule(rule)
                if (evaluationChanged) resetEndpointChecks(rule.id)
            }
            if (EndpointChecks.isEndpointMetric(rule.metricName)) startEndpointChecks()
            if (DeviceChecks.isDeviceCheck(rule.metricName)) checkDeviceNow(rule.serverId)
        }
    }

    fun deleteAlertRule(rule: AlertRuleEntity) {
        viewModelScope.launch {
            alertStateMutex.withLock {
                closeAlertsForRule(rule.id)
                repository.deleteRule(rule)
                resetEndpointChecks(rule.id)
            }
        }
    }

    private suspend fun closeAlertsForRule(ruleId: Int) {
        repository.getActiveAlerts().filter { it.ruleId == ruleId }.forEach { alert ->
            recordAlertHistory(alert, "resolved")
            repository.deleteAlert(alert.id)
            clearAlertNotification(alert.ruleId, alert.serverId)
        }
        // A rule can have a sustained-breach window without having fired an ActiveAlert yet.
        // Reset all such host windows too; otherwise an edited/recreated rule can inherit elapsed
        // time from its old threshold and fire immediately.
        alertBreachTracker.forgetRule(ruleId)
    }

    fun deleteKey(key: SshKeyEntity) {
        viewModelScope.launch {
            repository.deleteKey(key)
        }
    }

    fun deleteProfile(profile: CredentialProfileEntity) {
        viewModelScope.launch {
            repository.deleteProfile(profile)
        }
    }

    // ── ENCRYPTED BACKUP (AES-256-GCM, key derived from passphrase via PBKDF2) ──
    // Wire format (a small JSON envelope written to the chosen file):
    //   { "v":2, "compression":"gzip", "salt":..., "iv":..., "data":<ciphertext> } (all Base64).
    // Restore requires the same passphrase; a wrong passphrase fails the GCM tag check and is
    // reported honestly instead of the old always-"success".

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int = 600_000): javax.crypto.spec.SecretKeySpec {
        val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = javax.crypto.spec.PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        return javax.crypto.spec.SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    private fun buildBackupJson(
        srvs: List<ServerEntity>,
        keys: List<SshKeyEntity>,
        profiles: List<CredentialProfileEntity>,
        scripts: List<QuickScriptEntity>,
        rules: List<AlertRuleEntity>,
        alertHistories: List<AlertHistoryEntity>,
        wolTargets: List<WolTargetEntity>,
        networkShares: List<NetworkShareEntity>,
        portForwards: List<PortForwardEntity>,
        activeAlerts: List<ActiveAlertEntity>,
        settings: List<AppSettingEntity>,
        selection: BackupSelection = BackupSelection(),
        telnetHosts: List<TelnetHostEntity> = emptyList(),
        kubeClusters: List<KubeClusterEntity> = emptyList(),
        snmpDevices: List<SnmpDeviceEntity> = emptyList(),
        proxmoxServers: List<ProxmoxServerEntity> = emptyList(),
        tunnels: List<TunnelEntity> = emptyList(),
        history: BackupHistoryRows = BackupHistoryRows(),
        fleetTargetSets: List<FleetTargetSetEntity> = emptyList(),
    ): String {
        val closedSelection = selection.withReferentialClosure()
        val serverArr = org.json.JSONArray()
        for (s in if (closedSelection.servers) srvs else emptyList()) {
            serverArr.put(org.json.JSONObject().apply {
                // The id is exported so server-scoped records (alert rules) can be
                // re-pointed to the restored server on import.
                put("id", s.id)
                put("name", s.name); put("host", s.host); put("port", s.port)
                put("username", s.username); put("groupName", s.groupName)
                put("serverColor", s.serverColor); put("authType", s.authType)
                put("authKeyAlias", s.authKeyAlias); put("authPassword", s.authPassword)
                put("sudoPassword", s.sudoPassword)
                put("authProfileId", s.authProfileId)
                put("notes", s.notes)
                put("keepAlive", s.keepAlive); put("sshCompression", s.sshCompression)
                put("persistentSession", s.persistentSession)
                put("agentForwarding", s.agentForwarding)
                put("proxyCommand", s.proxyCommand)
                put("proxyType", s.proxyType)
                put("proxyHost", s.proxyHost)
                put("proxyPort", s.proxyPort)
                put("proxyUser", s.proxyUser)
                put("proxyPassword", s.proxyPassword)
                put("proxyKeyAlias", s.proxyKeyAlias ?: "")
                s.tunnelId?.let { put("tunnelId", it) }
                put("tunnelHost", s.tunnelHost)
                put("tags", s.tags)
                s.tmuxControlMode?.let { put("tmuxControlMode", it) }
                put("autoRefresh", s.autoRefresh)
            })
        }
        val keyArr = org.json.JSONArray()
        for (k in if (closedSelection.sshKeys) keys else emptyList()) {
            keyArr.put(org.json.JSONObject().apply {
                put("alias", k.alias)
                put("keyType", k.keyType)
                put("privateKey", k.privateKey)
                put("publicKey", k.publicKey)
                put("fingerprint", k.fingerprint)
                if (k.certificate.isNotBlank()) put("certificate", k.certificate)
            })
        }
        val profileArr = org.json.JSONArray()
        for (p in if (closedSelection.credentialProfiles) profiles else emptyList()) {
            profileArr.put(org.json.JSONObject().apply {
                put("id", p.id)
                put("profileName", p.profileName)
                put("username", p.username)
                put("authType", p.authType)
                put("password", p.password)
                put("keyAlias", p.keyAlias)
                put("groupName", p.groupName)
            })
        }
        val scriptArr = org.json.JSONArray()
        // Back up only user-created or user-edited scripts. Pristine seeded presets (built-in Fleet
        // presets, homelab presets that still match their original command) are skipped — a fresh
        // install re-seeds those on its own, so exporting them would just duplicate defaults on restore.
        val scriptsForBackup = if (closedSelection.scripts) customScriptsOnly(scripts) else emptyList()
        for (q in scriptsForBackup) {
            scriptArr.put(org.json.JSONObject().apply {
                put("emoji", q.emoji); put("name", q.name); put("command", q.command)
                put("color", q.color); put("longRunning", q.longRunning)
                put("category", q.category); put("sortOrder", q.sortOrder)
                put("availableForQuick", q.availableForQuick)
                put("availableForFleet", q.availableForFleet)
                put("targetOs", q.targetOs)
                put("targetSystem", q.targetSystem)
                put("notes", q.notes)
                // Only user-EDITED presets reach a backup; keep their identity so the preset toggle
                // can still remove/reset them after a restore instead of treating them as custom.
                q.presetKey?.let { put("presetKey", it) }
            })
        }
        val ruleArr = org.json.JSONArray()
        // Skip pristine fleet-wide default alert presets (CPU/Mem/Disk/Latency/Temperature); keep custom and
        // edited rules. A pristine default referenced by an exported active alert is the exception:
        // include it so the alert's old rule id can be mapped to the seeded/restored rule on import.
        val customRules = customRulesOnly(rules)
        val exportedServerIds = srvs.mapTo(mutableSetOf()) { it.id }
        // Alert rows are about a host, or a device that goes with the hosts ([AlertSubjects]).
        val exportedSubjectIds = exportedServerIds + if (closedSelection.servers) {
            snmpDevices.map { AlertSubjects.snmp(it.id) } + proxmoxServers.map { AlertSubjects.proxmox(it.id) }
        } else emptyList()
        val ruleIdsForBackup = backupRuleIdsForSelection(
            customRuleIds = customRules.mapTo(mutableSetOf()) { it.id },
            activeAlertRuleIds = activeAlerts
                .filter { it.serverId == 0 || it.serverId in exportedSubjectIds }
                .mapTo(mutableSetOf()) { it.ruleId },
            selection = closedSelection,
        )
        val rulesForBackup = rules.filter {
            it.id in ruleIdsForBackup && (it.serverId == 0 || it.serverId in exportedSubjectIds)
        }
        val exportedRuleIds = rulesForBackup.mapTo(mutableSetOf()) { it.id }
        // Script ids differ from device to device, so a rule names its scripts by category and
        // name, the key a restore matches scripts by.
        val scriptsById = scripts.associateBy { it.id }
        fun scriptRef(id: Int?) = id?.let(scriptsById::get)?.let {
            org.json.JSONObject().put("category", it.category).put("name", it.name)
        }
        for (r in rulesForBackup) {
            ruleArr.put(org.json.JSONObject().apply {
                put("id", r.id); put("serverId", r.serverId); put("metricName", r.metricName)
                put("mountPoint", r.mountPoint); put("thresholdValue", r.thresholdValue.toDouble())
                put("severity", r.severity); put("triggerWindow", r.triggerWindow); put("enabled", r.enabled)
                put("notes", r.notes)
                r.presetKey?.let { put("presetKey", it) }
                if (r.metricName == HostChecks.SCRIPT_CHECK) {
                    scriptRef(ScriptChecks.scriptId(r))?.let { put("targetScript", it) }
                } else if (r.target.isNotEmpty()) {
                    put("target", r.target)
                }
                scriptRef(r.runbookScriptId)?.let { put("runbookScript", it) }
                // Whether it runs on its own is not kept: a restored rule only offers its runbook.
                put("runbookNotify", RunNotify.of(r.runbookNotify))
                // A backup check's repository password; the backup file itself is encrypted.
                if (r.secret.isNotEmpty()) put("secret", r.secret)
                // A ping check's pings per round; one, the default, is left out.
                if (r.pingCount != 1) put("pingCount", r.pingCount)
            })
        }
        val historyArr = org.json.JSONArray()
        val historyForBackup = if (closedSelection.alertHistory) {
            alertHistories.filter { it.serverId == 0 || it.serverId in exportedSubjectIds }
        } else emptyList()
        for (h in historyForBackup) {
            historyArr.put(org.json.JSONObject().apply {
                put("activeAlertId", h.activeAlertId)
                put("serverId", h.serverId)
                put("serverName", h.serverName)
                put("metricName", h.metricName)
                put("currentValue", h.currentValue.toDouble())
                put("thresholdValue", h.thresholdValue.toDouble())
                put("severity", h.severity)
                put("triggeredTime", h.triggeredTime)
                put("historyTime", h.historyTime)
                put("status", h.status)
                put("pausedAt", h.pausedAt); put("resumedAt", h.resumedAt)
            })
        }
        val wolArr = org.json.JSONArray()
        for (w in if (closedSelection.wolTargets) wolTargets else emptyList()) {
            wolArr.put(org.json.JSONObject().apply {
                put("name", w.name); put("macAddress", w.macAddress); put("broadcastIp", w.broadcastIp)
                put("ipAddress", w.ipAddress)
                put("port", w.port); put("notes", w.notes)
                put("lastWokenTime", w.lastWokenTime)
            })
        }
        // Saved Telnet connections travel with the hosts.
        val telnetArr = org.json.JSONArray()
        for (t in if (closedSelection.servers) telnetHosts else emptyList()) {
            telnetArr.put(org.json.JSONObject().apply {
                put("name", t.name); put("host", t.host); put("port", t.port)
            })
        }
        // Saved Kubernetes clusters too; their keys and tokens make the backup one to encrypt.
        val kubeArr = org.json.JSONArray()
        for (c in if (closedSelection.servers) kubeClusters else emptyList()) {
            kubeArr.put(org.json.JSONObject().apply {
                put("name", c.name); put("server", c.server); put("caPem", c.caPem); put("clientCertPem", c.clientCertPem)
                put("clientKeyPem", c.clientKeyPem); put("token", c.token); put("namespace", c.namespace)
            })
        }
        // SNMP devices too: their communities and passwords make the backup one to encrypt.
        val snmpArr = org.json.JSONArray()
        for (d in if (closedSelection.servers) snmpDevices else emptyList()) {
            snmpArr.put(org.json.JSONObject().apply {
                put("id", d.id); put("name", d.name); put("host", d.host); put("port", d.port); put("version", d.version)
                put("community", d.community); put("user", d.user); put("authProtocol", d.authProtocol)
                put("authPassword", d.authPassword); put("privProtocol", d.privProtocol); put("privPassword", d.privPassword)
                put("tunnelId", d.tunnelId ?: 0); put("notes", d.notes)
            })
        }
        // Proxmox servers too, with their API tokens and the certificate fingerprint the user trusted.
        val proxmoxArr = org.json.JSONArray()
        for (p in if (closedSelection.servers) proxmoxServers else emptyList()) {
            proxmoxArr.put(org.json.JSONObject().apply {
                put("id", p.id); put("name", p.name); put("host", p.host); put("port", p.port); put("tokenId", p.tokenId)
                put("tokenSecret", p.tokenSecret); put("fingerprint", p.fingerprint)
                put("tunnelId", p.tunnelId ?: 0); put("tunnelHost", p.tunnelHost); put("notes", p.notes)
            })
        }
        // VPN tunnels travel with the hosts that go through them, and with the network shares that do
        // when the hosts stay behind; their configurations hold private keys and auth keys, which is
        // one more reason a backup with hosts or shares is encrypted. A Tailscale tunnel's node state
        // is not here (getAllTunnels never returns it): a restored one signs in again as a new device
        // instead of cloning this phone's.
        val tunnelArr = org.json.JSONArray()
        val shareTunnelIds = if (closedSelection.networkShares) networkShares.mapNotNullTo(HashSet()) { it.tunnelId } else emptySet()
        for (tunnel in tunnels.filter { closedSelection.servers || it.id in shareTunnelIds }) {
            tunnelArr.put(org.json.JSONObject().apply {
                put("id", tunnel.id); put("name", tunnel.name); put("kind", tunnel.kind); put("config", tunnel.config)
                // The Wi-Fi networks its hosts dial directly on, each name as it is spelled.
                put("directWifi", org.json.JSONArray(TunnelNetworks.names(tunnel.directWifi)))
            })
        }
        val networkShareArr = org.json.JSONArray()
        for (share in if (closedSelection.networkShares) networkShares else emptyList()) {
            networkShareArr.put(org.json.JSONObject().apply {
                // The id is only used at restore time to re-point per-share settings
                // (share_bookmarks_{id}) at the newly inserted row.
                put("id", share.id)
                put("name", share.name)
                put("protocol", share.protocol)
                put("address", share.address)
                put("port", share.port)
                put("sharePath", share.sharePath)
                put("workgroup", share.workgroup)
                put("username", share.username)
                put("password", share.password)
                put("authProfileId", share.authProfileId)
                put("anonymous", share.anonymous)
                put("useHttps", share.useHttps)
                put("notes", share.notes)
                put("lastChecked", share.lastChecked)
                put("lastStatus", share.lastStatus)
                // Its VPN tunnel (0: none) and its address through it, as a host's.
                put("tunnelId", share.tunnelId ?: 0)
                put("tunnelHost", share.tunnelHost)
            })
        }
        val activeAlertArr = org.json.JSONArray()
        val activeAlertsForBackup = if (closedSelection.activeAlerts) {
            activeAlerts.filter { alert ->
                alert.ruleId in exportedRuleIds && (alert.serverId == 0 || alert.serverId in exportedSubjectIds)
            }
        } else emptyList()
        for (a in activeAlertsForBackup) {
            activeAlertArr.put(org.json.JSONObject().apply {
                put("id", a.id)
                put("ruleId", a.ruleId); put("serverId", a.serverId); put("metricName", a.metricName)
                put("currentValue", a.currentValue.toDouble()); put("thresholdValue", a.thresholdValue.toDouble())
                put("severity", a.severity); put("triggeredTime", a.triggeredTime)
                put("acknowledged", a.acknowledged); put("mutedUntil", a.mutedUntil)
                put("pausedAt", a.pausedAt); put("resumedAt", a.resumedAt)
            })
        }
        val portForwardArr = org.json.JSONArray()
        val portForwardsForBackup = if (closedSelection.portForwards) {
            portForwards.filter { it.serverId in exportedServerIds }
        } else emptyList()
        for (tunnel in portForwardsForBackup) {
            portForwardArr.put(org.json.JSONObject().apply {
                put("id", tunnel.id)
                put("serverId", tunnel.serverId)
                put("name", tunnel.name)
                put("kind", tunnel.kind)
                put("bindHost", tunnel.bindHost)
                put("bindPort", tunnel.bindPort)
                put("destHost", tunnel.destHost)
                put("destPort", tunnel.destPort)
                put("autoStart", tunnel.autoStart)
            })
        }
        val settingsObj = org.json.JSONObject()
        // Everything else (theme, retention, scoring, interval, …) is kept.
        if (closedSelection.settings) {
            for (st in settings) {
                if (!settingGoesInBackups(st.key)) continue
                settingsObj.put(st.key, st.value)
            }
        }

        // Pinned SSH host keys ride along with the servers they belong to, so a restored fleet
        // keeps its verified trust store instead of re-prompting TOFU for every host.
        val knownHostsObj = org.json.JSONObject()
        if (closedSelection.servers) {
            SshHostKeyTrust.exportEntries().forEach { (key, value) -> knownHostsObj.put(key, value) }
        }

        // Opt-in crash logs (device/build-specific diagnostics). Preserved across a same-device
        // reinstall when the user explicitly selects them.
        val crashArr = org.json.JSONArray()
        if (closedSelection.crashLogs) {
            CrashLog.all(getApplication()).forEach { entry ->
                crashArr.put(org.json.JSONObject().put("t", entry.timeMs).put("r", entry.report))
            }
        }

        // History and device state. Sessions, stacks and monitoring belong to hosts and go with
        // them; Fleet runs keep their hosts' names, so they read even without the hosts.
        val hostRows = { serverId: Int -> closedSelection.servers && serverId in exportedServerIds }
        val sessionArr = BackupHistory.sessionsJson(history.sessions.filter { hostRows(it.serverId) })
        val stackArr = BackupHistory.stacksJson(history.stacks.filter { hostRows(it.serverId) })
        val monitoringArr = BackupHistory.monitoringJson(
            if (closedSelection.monitoringHistory) history.monitoring.filter { hostRows(it.serverId) } else emptyList(),
            history.monitoringStepMs,
        )
        val fleetArr = BackupHistory.fleetRunsJson(if (closedSelection.fleetHistory) history.fleetRuns else emptyList())
        val assistantArr = BackupHistory.assistantCallsJson(if (closedSelection.assistantLog) history.assistantCalls else emptyList())
        // Automation grants and the AI assistant's settings, by script and host; their switches stay out.
        val automationObj = BackupAccess.automationJson(
            if (closedSelection.automation) history.automationGrants else emptyList(),
            if (closedSelection.automation) settings.associate { it.key to it.value } else emptyMap(),
            { id -> scriptRef(id) },
            exportedServerIds,
            history.automationUses,
        )

        // Saved Fleet targets go with the hosts they name; schedules go with automation, by script and host.
        val fleetTargetSetArr = BackupFleetTargets.json(if (closedSelection.servers) fleetTargetSets else emptyList(), exportedServerIds)
        val fleetScheduleArr = BackupFleetSchedules.json(history.fleetSchedules, { id -> scriptRef(id) }, exportedServerIds)

        return org.json.JSONObject()
            .put("format", "omniterm-backup")
            .put("schema", BACKUP_SCHEMA_VERSION)
            .put("knownHosts", knownHostsObj)
            .put("tmuxSessions", sessionArr)
            .put("composeStacks", stackArr)
            .put("monitoringHistory", monitoringArr)
            .put("fleetRuns", fleetArr)
            .put("assistantCalls", assistantArr)
            .put("automation", automationObj)
            .put("servers", serverArr)
            .put("fleetTargetSets", fleetTargetSetArr)
            .put("fleetSchedules", fleetScheduleArr)
            .put("sshKeys", keyArr)
            .put("credentialProfiles", profileArr)
            .put("quickScripts", scriptArr)
            .put("alertRules", ruleArr)
            .put("activeAlerts", activeAlertArr)
            .put("alertHistory", historyArr)
            .put("wolTargets", wolArr)
            .put("telnetHosts", telnetArr)
            .put("kubeClusters", kubeArr)
            .put("snmpDevices", snmpArr)
            .put("proxmoxServers", proxmoxArr)
            .put("vpnTunnels", tunnelArr)
            .put("networkShares", networkShareArr)
            .put("portForwards", portForwardArr)
            .put("settings", settingsObj)
            .put("crashLogs", crashArr)
            .toString()
    }

    /** The history and device state an export reads, only the sections [selection] includes. */
    private suspend fun backupHistoryRows(selection: BackupSelection): BackupHistoryRows {
        val stepMs = if (selection.monitoringHistory) BackupHistory.monitoringStep(repository::metricHistoryPointsForBackup) else 0L
        return BackupHistoryRows(
            sessions = if (selection.servers) repository.getPersistentSessions() else emptyList(),
            stacks = if (selection.servers) repository.getAllStacks() else emptyList(),
            monitoring = if (selection.monitoringHistory) repository.metricHistoryForBackup(stepMs) else emptyList(),
            monitoringStepMs = stepMs,
            fleetRuns = if (selection.fleetHistory) repository.fleetRunsForBackup() else emptyList(),
            assistantCalls = if (selection.assistantLog) repository.getMcpCalls() else emptyList(),
            automationGrants = if (selection.automation) repository.getAutomationGrants() else emptyList(),
            automationUses = if (selection.automation) repository.automationUsesForBackup() else emptyMap(),
            fleetSchedules = if (selection.automation) repository.fleetSchedules() else emptyList(),
        )
    }

    private fun backupSettingsSnapshot(existing: List<AppSettingEntity>): List<AppSettingEntity> {
        val merged = existing.associateBy { it.key }.toMutableMap()
        fun put(key: String, value: String) {
            merged[key] = AppSettingEntity(key, value)
        }

        put("alerts_enabled", alertsEnabled.toString())
        put("alert_presets", alertPresetsEnabled.toString())
        put("alert_history_limit", alertHistoryLimit.toString())
        put("homelab_presets", homelabPresetsEnabled.toString())
        put("fleet_presets", fleetPresetsEnabled.toString())
        put("backup_export_selection", backupExportSelection.encode())
        put("terminal_font_size", terminalFontSize.toString())
        put("terminal_theme", terminalTheme)
        put("terminal_scrollback_limit", terminalScrollbackLimit.toString())
        put("terminal_smart_swipe", smartSwipeInput.toString())
        put("terminal_link_detection", terminalLinkDetection.toString())
        put("link_open_in_app", linkOpenInApp.toString())
        put("tmux_control_mode", tmuxControlMode.toString())
        put("text_scale", textScale)
        put("accessibility", isAccessibilityEnabled.toString())
        put("amoled", isAmoledEnabled.toString())
        put("sftp_sort", sftpSortOption.name)
        put("editor_highlight_limit", editorHighlightLimit.toString())
        put("health_scoring", healthConfig.encode())
        put("telemetry_interval", (telemetryIntervalMs / 1000L).coerceIn(5L, 300L).toString())
        put("metrics_retention", metricsRetentionDays.toString())
        put("keep_screen_on", defaultKeepScreenOn.toString())
        put("dark_mode", isDarkModeEnabled?.toString() ?: "")
        put("background_keep_alive", isBackgroundKeepAlive.toString())
        put("battery_saver_enabled", batterySaverEnabled.toString())
        put("battery_saver_threshold", batterySaverThresholdPct.toString())
        put("sftp_large_batch_file_threshold", sftpLargeBatchFileThreshold.toString())
        put("sftp_large_batch_bytes_threshold", sftpLargeBatchBytesThreshold.toString())
        put("backup_last_export_time", lastBackupExportTime.toString())

        return merged.values.sortedBy { it.key }
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun gunzip(bytes: ByteArray): ByteArray {
        return gunzipBackupBounded(bytes)
    }

    private fun encryptBackupJson(json: String, passphrase: String): String {
        val plain = gzip(json.toByteArray(Charsets.UTF_8))
        val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt, 600_000), javax.crypto.spec.GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain)
        val b64 = android.util.Base64.NO_WRAP
        return org.json.JSONObject().apply {
            put("v", 2)
            put("compression", "gzip")
            put("kdf", "PBKDF2WithHmacSHA256")
            put("iterations", 600_000)
            put("salt", android.util.Base64.encodeToString(salt, b64))
            put("iv", android.util.Base64.encodeToString(iv, b64))
            put("data", android.util.Base64.encodeToString(ct, b64))
        }.toString()
    }

    private fun decryptBackupToJson(backupText: String, passphrase: String): String {
        require(backupText.length <= BACKUP_MAX_INPUT_CHARS) { "Backup file is too large." }
        validateBackupJsonNesting(backupText)
        val env = org.json.JSONObject(backupText)
        val envelopeFields = listOf("salt", "iv", "data")
        val envelopeFieldCount = envelopeFields.count(env::has)
        if (envelopeFieldCount == 0) return backupText
        require(envelopeFieldCount == envelopeFields.size) { "Encrypted backup envelope is incomplete." }
        require(env.optInt("v", -1) == 2) { "Unsupported encrypted backup version." }
        require(env.optString("kdf") == "PBKDF2WithHmacSHA256") { "Unsupported backup key derivation." }
        require(env.optString("compression") == "gzip") { "Unsupported backup compression." }
        require(env.getString("data").length <= BACKUP_MAX_INPUT_CHARS) { "Encrypted backup data is too large." }
        val b64 = android.util.Base64.NO_WRAP
        val salt = android.util.Base64.decode(env.getString("salt"), b64)
        val iv = android.util.Base64.decode(env.getString("iv"), b64)
        val ct = android.util.Base64.decode(env.getString("data"), b64)
        val iterations = env.optInt("iterations", -1)
        validateBackupCryptoParameters(iterations, salt.size, iv.size, ct.size)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, deriveKey(passphrase, salt, iterations), javax.crypto.spec.GCMParameterSpec(128, iv))
        val decrypted = cipher.doFinal(ct)
        return String(gunzip(decrypted), Charsets.UTF_8).also(::validateBackupJsonNesting)
    }

    private fun validateBackupRoot(root: org.json.JSONObject) {
        normalizeBackupDocument(root)
        require(root.optString("format") == "omniterm-backup") { "Not an OmniTerm backup file." }
        val schema = root.optInt("schema", -1)
        require(schema in 1..BACKUP_SCHEMA_VERSION) {
            if (schema > BACKUP_SCHEMA_VERSION) "Backup schema is newer than this app supports."
            else "Backup schema is missing or invalid."
        }
        val arrays = listOf(
            "servers", "sshKeys", "credentialProfiles", "quickScripts", "alertRules",
            "activeAlerts", "alertHistory", "wolTargets", "networkShares", "portForwards",
            "crashLogs", "telnetHosts", "kubeClusters", "snmpDevices", "proxmoxServers", "vpnTunnels",
            "tmuxSessions", "composeStacks", "monitoringHistory", "fleetRuns", "assistantCalls",
            "fleetTargetSets", "fleetSchedules",
        )
        arrays.forEach { name ->
            require(!root.has(name) || root.opt(name) is org.json.JSONArray) {
                "Backup contains an invalid $name section."
            }
            require((root.optJSONArray(name)?.length() ?: 0) <= BACKUP_MAX_COLLECTION_ITEMS) {
                "Backup contains too many $name entries."
            }
        }
        require(!root.has("settings") || root.opt("settings") is org.json.JSONObject) {
            "Backup contains an invalid settings section."
        }
        require((root.optJSONObject("settings")?.length() ?: 0) <= BACKUP_MAX_COLLECTION_ITEMS) {
            "Backup contains too many settings."
        }
        require(!root.has("automation") || root.opt("automation") is org.json.JSONObject) {
            "Backup contains an invalid automation section."
        }
        require(BackupAccess.grantCount(root.optJSONObject("automation")) <= BACKUP_MAX_COLLECTION_ITEMS) {
            "Backup contains too many automation entries."
        }
        validateBackupJsonValues(root)
    }

    private fun validateBackupJsonValues(value: Any?, depth: Int = 0) {
        require(depth <= BACKUP_MAX_JSON_DEPTH) { "Backup JSON is nested too deeply." }
        when (value) {
            is org.json.JSONObject -> value.keys().forEach { key ->
                require(key.length <= BACKUP_MAX_KEY_CHARS) { "Backup contains an oversized field name." }
                validateBackupJsonValues(value.opt(key), depth + 1)
            }
            is org.json.JSONArray -> {
                require(value.length() <= BACKUP_MAX_COLLECTION_ITEMS) { "Backup contains an oversized array." }
                for (index in 0 until value.length()) validateBackupJsonValues(value.opt(index), depth + 1)
            }
            is String -> require(value.length <= BACKUP_MAX_FIELD_CHARS) { "Backup contains an oversized text field." }
        }
    }

    fun backupNeedsPassword(backupText: String): Boolean = try {
        val root = org.json.JSONObject(backupText)
        root.has("salt") && root.has("iv") && root.has("data")
    } catch (_: Exception) {
        false
    }

    /**
     * Restores a backup's SNMP devices (dedup by name and address). A device whose tunnel was not
     * restored keeps a missing one, so it is never polled directly. Returns how many were added.
     */
    /** How many devices a restore added, and each backed-up device's alert subject → its subject here. */
    private class RestoredDevices(val snmp: Int = 0, val proxmox: Int = 0, val subjects: Map<Int, Int> = emptyMap())

    /** Restores a backup's SNMP devices and Proxmox servers, before the alert rules about them. */
    private suspend fun restoreDevices(root: org.json.JSONObject, tunnelIdMap: Map<Int, Int>): RestoredDevices {
        val subjects = mutableMapOf<Int, Int>()
        val snmp = restoreSnmpDevices(root, tunnelIdMap, subjects)
        val proxmox = restoreProxmoxServers(root, tunnelIdMap, subjects)
        return RestoredDevices(snmp, proxmox, subjects)
    }

    private suspend fun restoreSnmpDevices(root: org.json.JSONObject, tunnelIdMap: Map<Int, Int>, subjects: MutableMap<Int, Int>): Int {
        val existingSnmp = repository.getAllSnmpDevices().associateTo(mutableMapOf()) { "${it.name}|${it.host}|${it.port}" to it.id }
        val snmpArr = root.optJSONArray("snmpDevices") ?: return 0
        var importedSnmp = 0
        for (i in 0 until snmpArr.length()) {
            val o = snmpArr.getJSONObject(i)
            val device = SnmpDeviceEntity(
                name = o.optString("name").trim(),
                host = o.optString("host").trim(),
                port = o.optInt("port", SnmpDevices.DEFAULT_PORT),
                version = o.optInt("version", 2),
                community = o.optString("community"),
                user = o.optString("user"),
                authProtocol = o.optString("authProtocol").takeIf { it in SnmpDevices.AUTH_PROTOCOLS }.orEmpty(),
                authPassword = o.optString("authPassword"),
                privProtocol = o.optString("privProtocol").takeIf { it in SnmpDevices.PRIV_PROTOCOLS }.orEmpty(),
                privPassword = o.optString("privPassword"),
                tunnelId = o.optInt("tunnelId", 0).takeIf { it != 0 }?.let { tunnelIdMap[it] ?: MISSING_TUNNEL_ID },
                notes = o.optString("notes"),
            )
            if (device.name.isEmpty() || SnmpDevices.problem(device.access()) != null) continue
            val oldId = o.optInt("id", 0)
            val key = "${device.name}|${device.host}|${device.port}"
            val id = existingSnmp[key] ?: repository.insertSnmpDevice(device).toInt().also {
                existingSnmp[key] = it
                importedSnmp++
            }
            if (oldId > 0) subjects[AlertSubjects.snmp(oldId)] = AlertSubjects.snmp(id)
        }
        return importedSnmp
    }

    /**
     * Restores a backup's Proxmox servers the same way (dedup by name and address; a tunnel that was
     * not restored stays missing, so the server is never reached directly). Returns how many were added.
     */
    private suspend fun restoreProxmoxServers(root: org.json.JSONObject, tunnelIdMap: Map<Int, Int>, subjects: MutableMap<Int, Int>): Int {
        val existingProxmox = repository.getAllProxmoxServers().associateTo(mutableMapOf()) { "${it.name}|${it.host}|${it.port}" to it.id }
        val proxmoxArr = root.optJSONArray("proxmoxServers") ?: return 0
        var importedProxmox = 0
        for (i in 0 until proxmoxArr.length()) {
            val o = proxmoxArr.getJSONObject(i)
            val server = ProxmoxServerEntity(
                name = o.optString("name").trim(),
                host = o.optString("host").trim(),
                port = o.optInt("port", Proxmox.DEFAULT_PORT),
                tokenId = o.optString("tokenId").trim(),
                tokenSecret = o.optString("tokenSecret"),
                fingerprint = o.optString("fingerprint"),
                tunnelId = o.optInt("tunnelId", 0).takeIf { it != 0 }?.let { tunnelIdMap[it] ?: MISSING_TUNNEL_ID },
                tunnelHost = o.optString("tunnelHost").trim(),
                notes = o.optString("notes"),
            )
            if (Proxmox.problem(server) != null) continue
            val oldId = o.optInt("id", 0)
            val key = "${server.name}|${server.host}|${server.port}"
            val id = existingProxmox[key] ?: repository.insertProxmoxServer(server).toInt().also {
                existingProxmox[key] = it
                importedProxmox++
            }
            if (oldId > 0) subjects[AlertSubjects.proxmox(oldId)] = AlertSubjects.proxmox(id)
        }
        return importedProxmox
    }

    private fun backupContents(root: org.json.JSONObject): BackupContents {
        val settingsObj = root.optJSONObject("settings")
        return BackupContents(
            servers = root.optJSONArray("servers")?.length() ?: 0,
            sshKeys = root.optJSONArray("sshKeys")?.length() ?: 0,
            credentialProfiles = root.optJSONArray("credentialProfiles")?.length() ?: 0,
            scripts = root.optJSONArray("quickScripts")?.length() ?: 0,
            alertRules = root.optJSONArray("alertRules")?.length() ?: 0,
            activeAlerts = root.optJSONArray("activeAlerts")?.length() ?: 0,
            alertHistory = root.optJSONArray("alertHistory")?.length() ?: 0,
            wolTargets = root.optJSONArray("wolTargets")?.length() ?: 0,
            networkShares = root.optJSONArray("networkShares")?.length() ?: 0,
            portForwards = root.optJSONArray("portForwards")?.length() ?: 0,
            settings = settingsObj?.length() ?: 0,
            crashLogs = root.optJSONArray("crashLogs")?.length() ?: 0,
            vpnTunnels = root.optJSONArray("vpnTunnels")?.length() ?: 0,
            telnetHosts = root.optJSONArray("telnetHosts")?.length() ?: 0,
            kubeClusters = root.optJSONArray("kubeClusters")?.length() ?: 0,
            snmpDevices = root.optJSONArray("snmpDevices")?.length() ?: 0,
            proxmoxServers = root.optJSONArray("proxmoxServers")?.length() ?: 0,
            tmuxSessions = root.optJSONArray("tmuxSessions")?.length() ?: 0,
            composeStacks = root.optJSONArray("composeStacks")?.length() ?: 0,
            fleetRuns = root.optJSONArray("fleetRuns")?.length() ?: 0,
            monitoringPoints = BackupHistory.monitoringPointCount(root.optJSONArray("monitoringHistory")),
            assistantCalls = root.optJSONArray("assistantCalls")?.length() ?: 0,
            automationGrants = BackupAccess.grantCount(root.optJSONObject("automation")),
            assistantSettings = if (BackupAccess.hasAssistant(root.optJSONObject("automation"))) 1 else 0,
            fleetSchedules = root.optJSONArray("fleetSchedules")?.length() ?: 0,
        )
    }

    private fun backupHosts(root: org.json.JSONObject): List<BackupHostOption> {
        val arr = root.optJSONArray("servers") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(
                    BackupHostOption(
                        oldId = o.optInt("id", 0).takeIf { it != 0 } ?: (i + 1),
                        name = o.optString("name", "Host ${i + 1}"),
                        host = o.optString("host"),
                        port = o.optInt("port", 22),
                    )
                )
            }
        }
    }

    fun inspectBackupContents(backupText: String, passphrase: String, onResult: (Boolean, BackupContents?, String) -> Unit) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val plain = decryptBackupToJson(backupText, passphrase)
                    val root = org.json.JSONObject(plain)
                    validateBackupRoot(root)
                    Triple(true, backupContents(root), "")
                } catch (e: javax.crypto.AEADBadTagException) {
                    Triple(false, null, "Wrong passphrase or corrupted backup.")
                } catch (e: Exception) {
                    Triple(false, null, e.message ?: "Could not read backup.")
                }
            }
            onResult(result.first, result.second, result.third)
        }
    }

    fun inspectBackupHosts(backupText: String, passphrase: String, onResult: (Boolean, List<BackupHostOption>, String) -> Unit) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val plain = decryptBackupToJson(backupText, passphrase)
                    val root = org.json.JSONObject(plain)
                    validateBackupRoot(root)
                    Triple(true, backupHosts(root), "")
                } catch (e: javax.crypto.AEADBadTagException) {
                    Triple(false, emptyList<BackupHostOption>(), "Wrong passphrase or corrupted backup.")
                } catch (e: Exception) {
                    Triple(false, emptyList<BackupHostOption>(), e.message ?: "Could not read backup.")
                }
            }
            onResult(result.first, result.second, result.third)
        }
    }

    /** Export a selective backup. Sensitive selections are always encrypted. */
    fun exportBackup(uri: android.net.Uri, passphrase: String, context: android.content.Context, selection: BackupSelection, onResult: (Boolean, String) -> Unit) {
        val closedSelection = selection.withReferentialClosure()
        if (closedSelection.hasSensitiveData() && passphrase.length < BACKUP_PASSPHRASE_MIN_LENGTH) {
            onResult(false, "Passphrase must be at least $BACKUP_PASSPHRASE_MIN_LENGTH characters for backups.")
            return
        }
        if (backupExportRunning) return
        backupExportRunning = true
        viewModelScope.launch {
            val operationId = "backup-export-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Exporting OmniTerm backup",
                destination = "backup",
            )
            var operationSucceeded = false
            var outcome = false to "Export failed."
            try {
                val srvs = repository.getAllServers()
                val keys = repository.getAllKeys()
                val profiles = repository.getAllProfiles()
                val scripts = repository.getAllScripts()
                val rules = repository.getAllRules()
                val alertHistories = repository.getAlertHistory()
                val wolTargets = repository.getAllWolTargets()
                val networkShares = repository.getAllNetworkShares()
                val portForwards = repository.getAllPortForwards()
                val activeAlerts = repository.getActiveAlerts()
                val settings = backupSettingsSnapshot(repository.getAllSettings())
                // Counts shown in the result toast must match what buildBackupJson actually writes.
                // Pristine default rules are filtered unless a selected active alert references them.
                val scriptsForCount = customScriptsOnly(scripts)
                val customRules = customRulesOnly(rules)
                val serverIdsForCount = srvs.mapTo(mutableSetOf()) { it.id }
                val ruleIdsForCount = backupRuleIdsForSelection(
                    customRuleIds = customRules.mapTo(mutableSetOf()) { it.id },
                    activeAlertRuleIds = activeAlerts
                        .filter { it.serverId == 0 || it.serverId in serverIdsForCount }
                        .mapTo(mutableSetOf()) { it.ruleId },
                    selection = closedSelection,
                )
                val rulesForCount = rules.count {
                    it.id in ruleIdsForCount && (it.serverId == 0 || it.serverId in serverIdsForCount)
                }
                val historyForCount = alertHistories.count {
                    it.serverId == 0 || it.serverId in serverIdsForCount
                }
                val portForwardsForCount = portForwards.count { it.serverId in serverIdsForCount }
                val encrypted = closedSelection.hasSensitiveData()
                val history = backupHistoryRows(closedSelection)
                var tooLarge: String? = null
                val ok = withContext(Dispatchers.IO) {
                    try {
                        val json = buildBackupJson(
                            srvs, keys, profiles, scripts, rules, alertHistories, wolTargets,
                            networkShares, portForwards, activeAlerts, settings, closedSelection,
                            telnetHosts = repository.getAllTelnetHosts(),
                            kubeClusters = repository.getAllKubeClusters(),
                            snmpDevices = repository.getAllSnmpDevices(),
                            proxmoxServers = repository.getAllProxmoxServers(),
                            tunnels = repository.getAllTunnels(),
                            history = history,
                            fleetTargetSets = repository.fleetTargetSets(),
                        )
                        val payload = if (encrypted) encryptBackupJson(json, passphrase) else json
                        // A file the restore would refuse is no backup: say so instead of writing it.
                        tooLarge = backupTooLargeToRestore(json, payload, encrypted)
                        if (tooLarge != null) return@withContext false
                        context.contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                            ?: return@withContext false
                        true
                    } catch (e: Exception) {
                        android.util.Log.w("AppViewModel", "Backup export failed", e)
                        false
                    }
                }
                val mode = if (encrypted) "Encrypted" else "Plain"
                var timestampWarning = ""
                if (ok) {
                    val now = System.currentTimeMillis()
                    latestBackupWrittenAt = now
                    lastBackupExportTime = now
                    try {
                        repository.insertSetting("backup_last_export_time", now.toString())
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        timestampWarning = " The backup file is saved, but its time could not be recorded. " +
                            "This screen may show the previous export time next time."
                    }
                }
                operationSucceeded = ok
                val historyCounts = listOfNotNull(
                    history.fleetRuns.size.takeIf { it > 0 }?.let { "$it Fleet run(s)" },
                    history.monitoring.count { it.serverId in serverIdsForCount }.takeIf { it > 0 }?.let { "$it monitoring point(s)" },
                    history.assistantCalls.size.takeIf { it > 0 }?.let { "$it AI assistant call(s)" },
                ).joinToString("") { ", $it" }
                outcome = ok to if (ok) "$mode backup written: ${if (closedSelection.servers) srvs.size else 0} servers, ${if (closedSelection.sshKeys) keys.size else 0} keys, ${if (closedSelection.credentialProfiles) profiles.size else 0} profiles, ${if (closedSelection.scripts) scriptsForCount.size else 0} scripts, ${if (closedSelection.alertRules) rulesForCount else 0} rules, ${if (closedSelection.alertHistory) historyForCount else 0} alert history, ${if (closedSelection.wolTargets) wolTargets.size else 0} WoL, ${if (closedSelection.networkShares) networkShares.size else 0} shares, ${if (closedSelection.portForwards) portForwardsForCount else 0} tunnels, ${if (closedSelection.settings) settings.size else 0} settings$historyCounts.$timestampWarning" else tooLarge ?: "Export failed."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                outcome = false to "Could not export backup: ${e.message ?: "The saved configuration could not be read."}"
            } finally {
                backupExportRunning = false
                LongOperationNotifications.finish(getApplication(), operationId, operationSucceeded)
            }
            // Completion callbacks run once, after cleanup; a caller's exception is not a second
            // export failure and must never turn a file already written into a failed result.
            onResult(outcome.first, outcome.second)
        }
    }

    /** Export an encrypted backup to [uri]. [onResult] gets (success, message). */
    fun exportEncryptedBackup(uri: android.net.Uri, passphrase: String, context: android.content.Context, onResult: (Boolean, String) -> Unit) {
        exportBackup(uri, passphrase, context, BackupSelection(), onResult)
    }

    /** Restore from encrypted backup text. [onResult] gets (success, message). */
    fun restoreEncryptedBackup(
        envelopeText: String,
        passphrase: String,
        selection: BackupSelection = BackupSelection(),
        selectedBackupServerIds: Set<Int>? = null,
        onResult: (Boolean, String) -> Unit,
    ) {
        val closedSelection = selection.withReferentialClosure()
        if (backupRestoreRunning) return
        backupRestoreRunning = true
        viewModelScope.launch {
            val operationId = "backup-restore-${UUID.randomUUID()}"
            LongOperationNotifications.start(
                getApplication(),
                operationId,
                "Restoring OmniTerm backup",
                destination = "backup",
            )
            var operationSucceeded = false
            try {
                val result = withContext(Dispatchers.IO) {
                    backupRestoreMutex.withLock {
                    try {
                        val plain = decryptBackupToJson(envelopeText, passphrase)
                        val root = org.json.JSONObject(plain)
                        validateBackupRoot(root)
                        val knownHostsBefore = SshHostKeyTrust.exportEntries()
                        val crashLogsBefore = CrashLog.all(getApplication())
                        try {
                        repository.inTransaction {
                        fun serverSelected(o: org.json.JSONObject, index: Int): Boolean {
                            if (selectedBackupServerIds == null) return true
                            val oldId = o.optInt("id", 0).takeIf { it != 0 } ?: (index + 1)
                            return oldId in selectedBackupServerIds
                        }
                        val backupProfiles = root.optJSONArray("credentialProfiles")?.let { rows ->
                            (0 until rows.length()).map { index ->
                                val row = rows.getJSONObject(index)
                                CredentialProfileEntity(
                                    id = row.optInt("id"), profileName = row.optString("profileName"),
                                    username = row.optString("username"), authType = row.optString("authType", "password"),
                                )
                            }
                        } ?: emptyList()
                        // A backup's tunnel is this phone's own when one here has the same name and
                        // configuration; restoring reuses it. Any other one the restore adds.
                        val localTunnelsAtStart = repository.getAllTunnels()
                        val backupTunnelArr = root.optJSONArray("vpnTunnels") ?: org.json.JSONArray()
                        val backupTunnels = (0 until backupTunnelArr.length()).map { backupTunnelArr.getJSONObject(it) }
                            .associateBy { it.optInt("id", 0) }
                        fun localTunnelLike(backupTunnel: org.json.JSONObject): TunnelEntity? = localTunnelsAtStart.firstOrNull {
                            it.name.equals(backupTunnel.optString("name").trim(), ignoreCase = true) && it.config == backupTunnel.optString("config")
                        }
                        // A backup host's route in this phone's terms, so a host saved here directly is
                        // not mistaken for the backup's copy that goes through a tunnel, or the reverse.
                        fun backupRoute(backup: org.json.JSONObject): String {
                            val oldTunnelId = backup.optInt("tunnelId", 0).takeIf { it != 0 } ?: return serverRoute(null, "")
                            val local = backupTunnels[oldTunnelId]?.let(::localTunnelLike)
                            return if (local != null) serverRoute(local.id, backup.optString("tunnelHost")) else "restored-tunnel:$oldTunnelId"
                        }

                        suspend fun sameServerEndpoint(existing: ServerEntity, backup: org.json.JSONObject): Boolean {
                            val candidate = ServerEntity(
                                name = backup.optString("name"), host = backup.optString("host"),
                                port = backup.optInt("port", 22), username = backup.optString("username"),
                                authType = backup.optString("authType", "password"),
                                authProfileId = backup.optInt("authProfileId", 0),
                            )
                            val incoming = com.jetsetslow.omniterm.data.serverIdentity(candidate, backupProfiles)?.copy(route = backupRoute(backup))
                            return incoming != null && incoming == com.jetsetslow.omniterm.data.serverIdentity(existing, repository.getAllProfiles())
                        }

                        val allowedKeyAliases = mutableSetOf<String>()
                        val allowedProfileOldIds = mutableSetOf<Int>()
                        if (closedSelection.servers) {
                            val arr = root.optJSONArray("servers") ?: org.json.JSONArray()
                            var availableHostSlots = (hostLimit - repository.getAllServers().size).coerceAtLeast(0)
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                if (!serverSelected(o, i)) continue
                                val nm = o.getString("name")
                                val existingNamedServer = repository.getAllServers().firstOrNull { sameServerEndpoint(it, o) }
                                    ?: repository.getServerByName(nm)
                                if (existingNamedServer != null) {
                                    require(sameServerEndpoint(existingNamedServer, o)) {
                                        "Host name '$nm' already belongs to a different endpoint; rename one host before restoring."
                                    }
                                    allowedKeyAliases.add(o.optString("authKeyAlias"))
                                    allowedKeyAliases.add(o.optString("proxyKeyAlias"))
                                    allowedProfileOldIds.add(o.optInt("authProfileId", 0))
                                    continue
                                }
                                if (availableHostSlots > 0) {
                                    availableHostSlots--
                                    allowedKeyAliases.add(o.optString("authKeyAlias"))
                                    allowedKeyAliases.add(o.optString("proxyKeyAlias"))
                                    allowedProfileOldIds.add(o.optInt("authProfileId", 0))
                                }
                            }
                        }
                        if (closedSelection.networkShares) {
                            val shareArr = root.optJSONArray("networkShares") ?: org.json.JSONArray()
                            for (i in 0 until shareArr.length()) {
                                val profileId = shareArr.getJSONObject(i).optInt("authProfileId", 0)
                                if (profileId != 0) allowedProfileOldIds.add(profileId)
                            }
                        }
                        val profileArr = root.optJSONArray("credentialProfiles") ?: org.json.JSONArray()
                        for (i in 0 until profileArr.length()) {
                            val profile = profileArr.getJSONObject(i)
                            val oldId = profile.optInt("id", 0)
                            if ((closedSelection.servers || closedSelection.networkShares) && oldId !in allowedProfileOldIds) continue
                            allowedKeyAliases.add(profile.optString("keyAlias"))
                        }
                        allowedKeyAliases.remove("")

                        val existingKeys = repository.getAllKeys().map { it.alias }.toMutableSet()
                        val existingProfiles = repository.getAllProfiles().associateBy { it.profileName }.toMutableMap()
                        var availableCredSlots = (credentialProfileLimit - existingProfiles.size - existingKeys.size).coerceAtLeast(0)

                        val keyArr = root.optJSONArray("sshKeys") ?: org.json.JSONArray()
                        var importedKeys = 0
                        var skippedKeysByLimit = 0
                        for (i in 0 until if (closedSelection.sshKeys) keyArr.length() else 0) {
                            val o = keyArr.getJSONObject(i)
                            val alias = o.getString("alias")
                            if ((closedSelection.servers || closedSelection.networkShares) && alias !in allowedKeyAliases) continue
                            if (alias in existingKeys) continue
                            if (availableCredSlots <= 0) {
                                skippedKeysByLimit++
                                continue
                            }
                            repository.insertKey(
                                SshKeyEntity(
                                    alias = alias,
                                    keyType = o.optString("keyType", "RSA"),
                                    privateKey = o.optString("privateKey"),
                                    publicKey = o.optString("publicKey"),
                                    fingerprint = o.optString("fingerprint").ifBlank {
                                        SshWire.publicBlob(o.optString("publicKey"))?.let(SshWire::fingerprint)
                                            ?: keyMaterialFingerprint(o.optString("privateKey"))
                                    },
                                    // Only a certificate that still parses and fits the key comes back.
                                    certificate = runCatching {
                                        SshKeyMaterial.checkedCertificate(
                                            o.optString("certificate"),
                                            SshKeyMaterial.publicBlob(o.optString("privateKey"), o.optString("publicKey")),
                                        )
                                    }.getOrDefault(""),
                                )
                            )
                            existingKeys.add(alias)
                            importedKeys++
                            availableCredSlots--
                        }

                        val profileIdMap = mutableMapOf<Int, Int>()
                        var importedProfiles = 0
                        var skippedProfilesByLimit = 0
                        for (i in 0 until if (closedSelection.credentialProfiles) profileArr.length() else 0) {
                            val o = profileArr.getJSONObject(i)
                            val name = o.getString("profileName")
                            val oldId = o.optInt("id", 0)
                            if ((closedSelection.servers || closedSelection.networkShares) && oldId != 0 && !allowedProfileOldIds.contains(oldId)) continue
                            val existing = existingProfiles[name]
                            if (existing != null) {
                                require(
                                    existing.username == o.optString("username") &&
                                        existing.authType == o.optString("authType", "password") &&
                                        existing.keyAlias == jsonNullableString(o, "keyAlias") &&
                                        existing.password == jsonNullableString(o, "password")
                                ) {
                                    "Credential profile '$name' already exists with different credentials."
                                }
                                if (oldId != 0) profileIdMap[oldId] = existing.id
                                continue
                            }
                            if (availableCredSlots <= 0) {
                                skippedProfilesByLimit++
                                continue
                            }
                            val profile = CredentialProfileEntity(
                                profileName = name,
                                username = o.optString("username"),
                                authType = o.optString("authType", "password"),
                                password = jsonNullableString(o, "password"),
                                keyAlias = jsonNullableString(o, "keyAlias"),
                                groupName = o.optString("groupName", "General").ifBlank { "General" },
                            )
                            val newId = repository.insertProfile(
                                profile
                            ).toInt()
                            if (oldId != 0) profileIdMap[oldId] = newId
                            existingProfiles[name] = profile.copy(id = newId)
                            importedProfiles++
                            availableCredSlots--
                        }

                        // VPN tunnels first, so restored hosts and shares point at them. One already here
                        // with the same name and configuration is reused; any other is added. Shares
                        // restored without their hosts bring only the tunnels they go through.
                        val tunnelIdMap = mutableMapOf<Int, Int>()
                        val backupShareArr = root.optJSONArray("networkShares") ?: org.json.JSONArray()
                        val shareTunnelIds = if (closedSelection.networkShares) {
                            (0 until backupShareArr.length()).mapNotNullTo(HashSet()) { backupShareArr.getJSONObject(it).optInt("tunnelId", 0).takeIf { id -> id != 0 } }
                        } else emptySet()
                        if (closedSelection.servers || shareTunnelIds.isNotEmpty()) {
                            val takenNames = localTunnelsAtStart.map { it.name.lowercase() }.toMutableSet()
                            for ((oldTunnelId, o) in backupTunnels) {
                                if (!closedSelection.servers && oldTunnelId !in shareTunnelIds) continue
                                val tunnelName = o.optString("name").trim()
                                val tunnelConfig = o.optString("config")
                                val kind = o.optString("kind", TunnelKinds.WIREGUARD)
                                // A kind this version cannot run is left out: its hosts stay pointed at a
                                // missing tunnel, so they fail closed rather than go direct.
                                if (oldTunnelId == 0 || tunnelName.isEmpty() || tunnelConfig.isBlank() || kind !in TunnelKinds.ALL) continue
                                tunnelIdMap[oldTunnelId] = localTunnelLike(o)?.id ?: run {
                                    val freeName = generateSequence(1) { it + 1 }
                                        .map { n -> if (n == 1) tunnelName else "$tunnelName ($n)" }
                                        .first { it.lowercase() !in takenNames }
                                    takenNames += freeName.lowercase()
                                    // A tunnel the phone already has keeps its own Wi-Fi list; a new one takes the backup's.
                                    val directWifi = o.optJSONArray("directWifi")
                                        ?.let { names -> (0 until names.length()).map { names.optString(it) } }.orEmpty()
                                    repository.insertTunnel(
                                        TunnelEntity(name = freeName, kind = kind, config = tunnelConfig, directWifi = TunnelNetworks.stored(directWifi)),
                                    )
                                }
                            }
                        }

                        val arr = root.optJSONArray("servers") ?: org.json.JSONArray()
                        // Maps backup server ids to restored ids so server-scoped records (alert rules,
                        // backup jobs) can be re-pointed even when the local ids differ.
                        val serverIdMap = mutableMapOf<Int, Int>()
                        // Hosts whose servers were actually restored or already present locally — their
                        // pinned trust keys may be imported. Hosts skipped by the limit are excluded so
                        // restore never leaves orphaned trust entries for servers that don't exist.
                        val restoredHosts = mutableSetOf<Pair<String, Int>>()
                        var imported = 0
                        val skippedExistingServers = mutableListOf<String>()
                        var skippedServersByLimit = 0
                        var availableHostSlots = (hostLimit - repository.getAllServers().size).coerceAtLeast(0)
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            if (!serverSelected(o, i)) continue
                            val nm = o.getString("name")
                            val oldId = o.optInt("id", 0)
                            val existing = repository.getAllServers().firstOrNull { sameServerEndpoint(it, o) }
                                ?: repository.getServerByName(nm)
                            if (existing != null) {
                                require(sameServerEndpoint(existing, o)) {
                                    "Host name '$nm' already belongs to a different endpoint; rename one host before restoring."
                                }
                                if (oldId != 0) serverIdMap[oldId] = existing.id
                                restoredHosts.add(existing.host to existing.port)
                                skippedExistingServers.add(
                                    "Skipped \"$nm\": " + duplicateServerMessage(existing.name).replaceFirstChar { it.lowercase() }
                                )
                                continue
                            }
                            if (!closedSelection.servers) continue
                            if (availableHostSlots <= 0) {
                                skippedServersByLimit++
                                continue
                            }
                            val oldProfileId = if (o.has("authProfileId") && !o.isNull("authProfileId")) o.optInt("authProfileId") else 0
                            val newId = repository.insertServer(
                                ServerEntity(
                                    name = nm, host = o.getString("host"), port = o.optInt("port", 22),
                                    username = o.optString("username"), groupName = o.optString("groupName", "Default"),
                                    serverColor = OmniColors.hostColorName(o.optString("serverColor", "Default")), authType = o.optString("authType", "password"),
                                    authKeyAlias = jsonNullableString(o, "authKeyAlias"),
                                    authPassword = jsonNullableString(o, "authPassword"),
                                    sudoPassword = o.optString("sudoPassword", ""),
                                    authProfileId = profileIdMap[oldProfileId],
                                    notes = o.optString("notes", ""), keepAlive = o.optInt("keepAlive", 30),
                                    sshCompression = o.optBoolean("sshCompression", false),
                                    persistentSession = o.optBoolean("persistentSession", false),
                                    agentForwarding = o.optBoolean("agentForwarding", false),
                                    proxyCommand = o.optString("proxyCommand", ""),
                                    proxyType = o.optString("proxyType", "none"),
                                    proxyHost = o.optString("proxyHost", ""),
                                    proxyPort = o.optInt("proxyPort", 0),
                                    proxyUser = o.optString("proxyUser", ""),
                                    proxyPassword = o.optString("proxyPassword", ""),
                                    proxyKeyAlias = o.optString("proxyKeyAlias", "").takeIf { it.isNotBlank() },
                                    status = "offline",
                                    // A host that went through a tunnel never goes direct after a
                                    // restore: without its tunnel it keeps a reference to none, so
                                    // it fails until the user picks one (or None).
                                    tunnelId = o.optInt("tunnelId", 0).takeIf { it != 0 }?.let { tunnelIdMap[it] ?: MISSING_TUNNEL_ID },
                                    tunnelHost = o.optString("tunnelHost", ""),
                                    tags = HostTags.format(HostTags.parse(o.optString("tags", ""))),
                                    tmuxControlMode = jsonNullableBoolean(o, "tmuxControlMode"),
                                    // Backups from before it was a choice: checked by itself, as then.
                                    autoRefresh = o.optBoolean("autoRefresh", true),
                                )
                            ).toInt()
                            if (oldId != 0) serverIdMap[oldId] = newId
                            restoredHosts.add(o.getString("host") to o.optInt("port", 22))
                            imported++
                            availableHostSlots--
                        }

                        // Saved Fleet targets, on the hosts restored or already here; the phone's
                        // own set of a name wins over the backup's.
                        if (closedSelection.servers) {
                            BackupFleetTargets.restore(
                                root.optJSONArray("fleetTargetSets"),
                                serverIdMap,
                                repository.fleetTargetSets().map { it.name },
                            ).forEach { repository.saveFleetTargetSet(it) }
                        }

                        // Pinned host keys travel with the servers (schema 3+). Only import keys for
                        // hosts actually restored (or already present) so a limited restore doesn't
                        // leave orphaned trust entries for skipped hosts. Existing pins still win, so a
                        // backup can never overwrite a key this device already verified.
                        var skippedHostKeysByLimit = 0
                        if (closedSelection.servers) {
                            root.optJSONObject("knownHosts")?.let { kh ->
                                val entries = mutableMapOf<String, String>()
                                kh.keys().forEach { k -> entries[k] = kh.optString(k) }
                                val kept = SshHostKeyTrust.filterEntriesForHosts(entries, restoredHosts)
                                skippedHostKeysByLimit = entries.size - kept.size
                                SshHostKeyTrust.importEntries(kept)
                            }
                        }

                        // Quick scripts (dedup by category + name).
                        val existingScripts = repository.getAllScripts()
                            .map { it.category to it.name }
                            .toMutableSet()
                        val scriptArr = root.optJSONArray("quickScripts") ?: org.json.JSONArray()
                        var importedScripts = 0
                        for (i in 0 until if (closedSelection.scripts) scriptArr.length() else 0) {
                            val o = scriptArr.getJSONObject(i)
                            val name = o.optString("name")
                            val category = o.optString("category", "General").ifBlank { "General" }
                            val scriptKey = category to name
                            if (name.isBlank() || scriptKey in existingScripts) continue
                            repository.insertScript(
                                QuickScriptEntity(
                                    emoji = o.optString("emoji", "LIN"), name = name, command = o.optString("command"),
                                    color = o.optString("color", "cyan"), longRunning = o.optBoolean("longRunning", false),
                                    category = category, sortOrder = o.optInt("sortOrder", 0),
                                    availableForQuick = o.optBoolean("availableForQuick", category != "Fleet"),
                                    availableForFleet = o.optBoolean("availableForFleet", category == "Fleet"),
                                    targetOs = o.optString("targetOs", "Any").ifBlank { "Any" },
                                    targetSystem = o.optString("targetSystem", "Any").ifBlank { "Any" },
                                    notes = o.optString("notes", ""),
                                    presetKey = o.optString("presetKey", "").ifBlank { null },
                                )
                            )
                            existingScripts.add(scriptKey)
                            importedScripts++
                        }

                        // SNMP devices and Proxmox servers, with the hosts, before the alert rules about
                        // them (in functions of their own: this one is at the JVM's size limit for a method).
                        val restoredDevices = if (closedSelection.servers) restoreDevices(root, tunnelIdMap) else RestoredDevices()

                        // Alert rules (re-point serverId; dedup by server+metric+threshold+window+target).
                        fun sameRule(rule: AlertRuleEntity, serverId: Int, metric: String, threshold: Float, window: String, target: String) =
                            rule.serverId == serverId && rule.metricName == metric && rule.thresholdValue == threshold &&
                                rule.triggerWindow == window && rule.target == target
                        val existingRuleKeys = repository.getAllRules()
                            .map { "${it.serverId}|${it.metricName}|${it.thresholdValue}|${it.triggerWindow}|${it.target}" }.toMutableSet()
                        val ruleArr = root.optJSONArray("alertRules") ?: org.json.JSONArray()
                        val ruleIdMap = mutableMapOf<Int, Int>()
                        // A rule names its scripts by category and name (see buildBackupJson); the
                        // scripts above are restored first, so look them up on this device now.
                        val scriptIdsByKey = repository.getAllScripts()
                            .groupBy { it.category to it.name }.mapValues { (_, same) -> same.minOf { it.id } }
                        fun restoredScriptId(ref: org.json.JSONObject?): Int? = ref?.let {
                            scriptIdsByKey[it.optString("category", "General").ifBlank { "General" } to it.optString("name")]
                        }
                        var importedRules = 0
                        for (i in 0 until if (closedSelection.alertRules) ruleArr.length() else 0) {
                            val o = ruleArr.getJSONObject(i)
                            val oldRuleId = o.optInt("id", 0)
                            val oldServerId = o.optInt("serverId", 0)
                            val mappedServerId = remapBackupServerId(oldServerId, serverIdMap, restoredDevices.subjects) ?: continue
                            val threshold = o.optDouble("thresholdValue", 0.0).toFloat()
                            val window = o.optString("triggerWindow", "5m")
                            val metric = o.optString("metricName")
                            val target = if (metric == HostChecks.SCRIPT_CHECK) {
                                restoredScriptId(o.optJSONObject("targetScript"))?.toString().orEmpty()
                            } else {
                                o.optString("target", "")
                            }
                            val key = "$mappedServerId|$metric|$threshold|$window|$target"
                            if (key in existingRuleKeys) {
                                if (oldRuleId != 0) {
                                    repository.getAllRules().find { sameRule(it, mappedServerId, metric, threshold, window, target) }
                                        ?.let { ruleIdMap[oldRuleId] = it.id }
                                }
                                continue
                            }
                            repository.insertRule(
                                AlertRuleEntity(
                                    serverId = mappedServerId, metricName = metric,
                                    mountPoint = o.optString("mountPoint", "/"), thresholdValue = threshold,
                                    severity = o.optString("severity", "WARNING"), triggerWindow = window,
                                    enabled = restoredRuleEnabled(o.optBoolean("enabled", true), metric, mappedServerId),
                                    secret = o.optString("secret", "").substringBefore('\n'),
                                    notes = o.optString("notes", ""),
                                    presetKey = o.optString("presetKey", "").ifBlank { null },
                                    target = target,
                                    runbookScriptId = restoredScriptId(o.optJSONObject("runbookScript")),
                                    runbookNotify = RunNotify.of(o.optString("runbookNotify")),
                                    // A count a check cannot use (0, more than ten) comes back as one ping.
                                    pingCount = o.optInt("pingCount", 1).takeIf { EndpointChecks.pingCountProblem(it) == null } ?: 1,
                                )
                            )
                            repository.getAllRules().find { sameRule(it, mappedServerId, metric, threshold, window, target) }?.let { restoredRule ->
                                if (oldRuleId != 0) ruleIdMap[oldRuleId] = restoredRule.id
                            }
                            existingRuleKeys.add(key)
                            importedRules++
                        }

                        val existingActiveAlertsByKey = repository.getActiveAlerts()
                            .associateBy { "${it.ruleId}|${it.serverId}|${it.metricName}" }.toMutableMap()
                        val activeAlertIdMap = mutableMapOf<Int, Int>()
                        val activeAlertArr = root.optJSONArray("activeAlerts") ?: org.json.JSONArray()
                        var importedActiveAlerts = 0
                        for (i in 0 until if (closedSelection.activeAlerts) activeAlertArr.length() else 0) {
                            val o = activeAlertArr.getJSONObject(i)
                            val oldActiveAlertId = o.optInt("id", 0)
                            val oldServerId = o.optInt("serverId", 0)
                            val mappedServerId = remapBackupServerId(oldServerId, serverIdMap, restoredDevices.subjects) ?: continue
                            val mappedRuleId = ruleIdMap[o.optInt("ruleId", 0)] ?: continue
                            val metric = o.optString("metricName")
                            val key = "$mappedRuleId|$mappedServerId|$metric"
                            val existingAlert = existingActiveAlertsByKey[key]
                            if (existingAlert != null) {
                                if (oldActiveAlertId > 0) activeAlertIdMap[oldActiveAlertId] = existingAlert.id
                                continue
                            }
                            // Paused in the backup, it waits for a check here too. Not paused there, it
                            // pauses now when its host's auto refresh is off here, as if turned off here.
                            val pausedAt = o.optLong("pausedAt", 0L)
                            val resumedAt = o.optLong("resumedAt", 0L)
                            val hostPaused = mappedServerId > 0 && repository.getServerById(mappedServerId)?.autoRefresh == false
                            val restoredAlert = ActiveAlertEntity(
                                    ruleId = mappedRuleId, serverId = mappedServerId, metricName = metric,
                                    currentValue = o.optDouble("currentValue", 0.0).toFloat(),
                                    thresholdValue = o.optDouble("thresholdValue", 0.0).toFloat(),
                                    severity = o.optString("severity", "WARNING"),
                                    triggeredTime = o.optLong("triggeredTime", System.currentTimeMillis()),
                                    acknowledged = o.optBoolean("acknowledged", false),
                                    mutedUntil = o.optLong("mutedUntil", 0L),
                                    pausedAt = if (hostPaused && pausedAt <= resumedAt) System.currentTimeMillis() else pausedAt,
                                    resumedAt = resumedAt,
                                )
                            val newAlertId = repository.insertAlert(restoredAlert).toInt()
                            if (oldActiveAlertId > 0) activeAlertIdMap[oldActiveAlertId] = newAlertId
                            existingActiveAlertsByKey[key] = restoredAlert.copy(id = newAlertId)
                            importedActiveAlerts++
                        }

                        // Alert history (re-point serverId; keep newest N after import).
                        val historyArr = root.optJSONArray("alertHistory") ?: org.json.JSONArray()
                        val existingHistory = repository.getAlertHistory()
                        val usedHistoryActiveIds = existingHistory.mapTo(mutableSetOf()) { it.activeAlertId }
                        val existingHistoryKeys = existingHistory.mapTo(mutableSetOf()) {
                            "${it.serverId}|${it.metricName}|${it.triggeredTime}|${it.historyTime}|${it.status}"
                        }
                        var nextSyntheticActiveId = -1
                        fun allocateHistoryActiveId(preferred: Int?): Int {
                            if (preferred != null && preferred !in usedHistoryActiveIds) {
                                usedHistoryActiveIds.add(preferred)
                                return preferred
                            }
                            while (nextSyntheticActiveId in usedHistoryActiveIds) nextSyntheticActiveId--
                            return nextSyntheticActiveId.also { usedHistoryActiveIds.add(it); nextSyntheticActiveId-- }
                        }
                        var importedHistory = 0
                        for (i in 0 until if (closedSelection.alertHistory) historyArr.length() else 0) {
                            val o = historyArr.getJSONObject(i)
                            val mappedServerId = remapBackupServerId(o.optInt("serverId", 0), serverIdMap, restoredDevices.subjects) ?: continue
                            val historyTime = o.optLong("historyTime", System.currentTimeMillis())
                            val triggeredTime = o.optLong("triggeredTime", historyTime)
                            val metricName = o.optString("metricName")
                            val status = o.optString("status", "acknowledged")
                            val historyKey = "$mappedServerId|$metricName|$triggeredTime|$historyTime|$status"
                            if (historyKey in existingHistoryKeys) continue
                            val sourceActiveId = o.optInt("activeAlertId", 0)
                            repository.insertAlertHistory(
                                AlertHistoryEntity(
                                    activeAlertId = allocateHistoryActiveId(activeAlertIdMap[sourceActiveId]),
                                    serverId = mappedServerId,
                                    serverName = repository.getServerById(mappedServerId)?.name ?: o.optString("serverName", "server"),
                                    metricName = metricName,
                                    currentValue = o.optDouble("currentValue", 0.0).toFloat(),
                                    thresholdValue = o.optDouble("thresholdValue", 0.0).toFloat(),
                                    severity = o.optString("severity", "WARNING"),
                                    triggeredTime = triggeredTime,
                                    historyTime = historyTime,
                                    status = status,
                                    pausedAt = o.optLong("pausedAt", 0L),
                                    resumedAt = o.optLong("resumedAt", 0L),
                                )
                            )
                            existingHistoryKeys.add(historyKey)
                            importedHistory++
                        }
                        if (closedSelection.alertHistory) repository.pruneAlertHistoryPerServer(alertHistoryLimit)

                        // Wake-on-LAN targets (dedup by MAC).
                        val existingWol = repository.getAllWolTargets().map { it.macAddress.lowercase() }.toMutableSet()
                        val wolArr = root.optJSONArray("wolTargets") ?: org.json.JSONArray()
                        var importedWol = 0
                        for (i in 0 until if (closedSelection.wolTargets) wolArr.length() else 0) {
                            val o = wolArr.getJSONObject(i)
                            val mac = o.optString("macAddress")
                            if (mac.isBlank() || mac.lowercase() in existingWol) continue
                            repository.insertWolTarget(
                                WolTargetEntity(
                                    name = o.optString("name", "Target"), macAddress = mac,
                                    broadcastIp = o.optString("broadcastIp", "192.168.1.255"),
                                    ipAddress = o.optString("ipAddress", ""),
                                    port = o.optInt("port", 9), notes = o.optString("notes", ""),
                                    lastWokenTime = o.optLong("lastWokenTime", 0L),
                                )
                            )
                            existingWol.add(mac.lowercase())
                            importedWol++
                        }

                        // Saved Telnet connections, with the hosts (dedup by address and port).
                        val existingTelnet = repository.getAllTelnetHosts().mapTo(mutableSetOf()) { "${it.host.lowercase(Locale.ROOT)}:${it.port}" }
                        val telnetArr = root.optJSONArray("telnetHosts") ?: org.json.JSONArray()
                        var importedTelnet = 0
                        for (i in 0 until if (closedSelection.servers) telnetArr.length() else 0) {
                            val o = telnetArr.getJSONObject(i)
                            val address = o.optString("host").trim()
                            val port = o.optInt("port", TelnetSession.DEFAULT_PORT)
                            if (address.isEmpty() || port !in 1..65535) continue
                            if (!existingTelnet.add("${address.lowercase(Locale.ROOT)}:$port")) continue
                            repository.insertTelnetHost(TelnetHostEntity(name = o.optString("name").ifBlank { address }, host = address, port = port))
                            importedTelnet++
                        }

                        // Saved Kubernetes clusters, with the hosts (dedup by name and address).
                        val existingKube = repository.getAllKubeClusters().mapTo(mutableSetOf()) { "${it.name}|${it.server}" }
                        val kubeArr = root.optJSONArray("kubeClusters") ?: org.json.JSONArray()
                        var importedKube = 0
                        for (i in 0 until if (closedSelection.servers) kubeArr.length() else 0) {
                            val o = kubeArr.getJSONObject(i)
                            val name = o.optString("name").trim()
                            val server = o.optString("server").trim()
                            if (name.isEmpty() || !server.startsWith("https://")) continue
                            if (!existingKube.add("$name|$server")) continue
                            repository.insertKubeCluster(
                                KubeClusterEntity(
                                    name = name,
                                    server = server,
                                    caPem = o.optString("caPem"),
                                    clientCertPem = o.optString("clientCertPem"),
                                    clientKeyPem = o.optString("clientKeyPem"),
                                    token = o.optString("token"),
                                    namespace = o.optString("namespace"),
                                ),
                            )
                            importedKube++
                        }


                        // Network shares (dedup by endpoint + path; auth profile ids are re-pointed).
                        // shareIdMap tracks old id → restored/existing id so per-share settings
                        // (share_bookmarks_{id}) can follow their share, mirroring serverIdMap.
                        // The route is part of the key, as a host's is: a share saved here directly is not
                        // the backup's copy that goes through a tunnel, or the reverse.
                        val existingSharesByKey = repository.getAllNetworkShares()
                            .associateBy { "${it.protocol.uppercase(Locale.ROOT)}|${it.address.lowercase(Locale.ROOT)}|${it.port}|${it.sharePath.trim('/')}|${serverRoute(it.tunnelId, it.tunnelHost)}" }
                            .toMutableMap()
                        val existingShareKeys = existingSharesByKey.keys.toMutableSet()
                        val shareIdMap = mutableMapOf<Int, Int>()
                        val shareArr = root.optJSONArray("networkShares") ?: org.json.JSONArray()
                        var importedNetworkShares = 0
                        for (i in 0 until if (closedSelection.networkShares) shareArr.length() else 0) {
                            val o = shareArr.getJSONObject(i)
                            val protocol = o.optString("protocol", "SMB").uppercase(Locale.ROOT)
                            val address = o.optString("address")
                            val port = o.optInt("port", defaultNetworkSharePort(protocol))
                            val sharePath = o.optString("sharePath", "").trim('/')
                            if (address.isBlank()) continue
                            val oldShareId = o.optInt("id", 0)
                            val key = "$protocol|${address.lowercase(Locale.ROOT)}|$port|$sharePath|${backupRoute(o)}"
                            // A tunnel the backup has but this phone could not restore stays named, so the
                            // share fails closed ("no longer exists") instead of going direct.
                            val shareTunnelId = o.optInt("tunnelId", 0).takeIf { it != 0 }?.let { tunnelIdMap[it] ?: MISSING_TUNNEL_ID }
                            if (key in existingShareKeys) {
                                // Duplicate of a share we already have — its bookmarks re-point there.
                                existingSharesByKey[key]?.let { if (oldShareId != 0) shareIdMap[oldShareId] = it.id }
                                continue
                            }
                            val oldProfileId = o.optInt("authProfileId", 0)
                            val newShareId = repository.insertNetworkShare(
                                NetworkShareEntity(
                                    name = o.optString("name", "$protocol $address"),
                                    protocol = protocol,
                                    address = address,
                                    port = port,
                                    sharePath = sharePath,
                                    workgroup = o.optString("workgroup", ""),
                                    username = o.optString("username", ""),
                                    password = o.optString("password", ""),
                                    authProfileId = profileIdMap[oldProfileId],
                                    anonymous = o.optBoolean("anonymous", true),
                                    // Old backups predate the flag; default from the same port
                                    // heuristic the DB migration uses so behavior doesn't change.
                                    useHttps = o.optBoolean("useHttps", protocol == "WEBDAV" && (port == 443 || port == 8443)),
                                    notes = o.optString("notes", ""),
                                    lastChecked = o.optLong("lastChecked", 0L),
                                    lastStatus = o.optString("lastStatus", "unknown"),
                                    tunnelId = shareTunnelId,
                                    tunnelHost = if (shareTunnelId != null) o.optString("tunnelHost", "").trim() else "",
                                )
                            )
                            if (oldShareId != 0) shareIdMap[oldShareId] = newShareId.toInt()
                            existingShareKeys.add(key)
                            importedNetworkShares++
                        }

                        // Port-forward definitions follow their restored SSH host. They are never
                        // auto-started as part of restore: importing data must not open listeners or
                        // create remote forwards without a fresh user action on this device.
                        val existingTunnelKeys = repository.getAllPortForwards().mapTo(mutableSetOf()) {
                            "${it.serverId}|${it.kind}|${it.bindHost}|${it.bindPort}|${it.destHost}|${it.destPort}"
                        }
                        val portForwardArr = root.optJSONArray("portForwards") ?: org.json.JSONArray()
                        var importedPortForwards = 0
                        for (i in 0 until if (closedSelection.portForwards) portForwardArr.length() else 0) {
                            val o = portForwardArr.getJSONObject(i)
                            val serverId = serverIdMap[o.optInt("serverId", 0)] ?: continue
                            val kind = o.optString("kind", "local")
                            if (kind !in setOf("local", "remote", "dynamic")) continue
                            val bindHost = o.optString("bindHost", "127.0.0.1").ifBlank { "127.0.0.1" }
                            val bindPort = o.optInt("bindPort", 0)
                            val destHost = o.optString("destHost", "")
                            val destPort = o.optInt("destPort", 0)
                            if (bindPort !in 1..65_535) continue
                            if (kind != "dynamic" && (destHost.isBlank() || destPort !in 1..65_535)) continue
                            val normalizedDestHost = if (kind == "dynamic") "" else destHost
                            val normalizedDestPort = if (kind == "dynamic") 0 else destPort
                            val key = "$serverId|$kind|$bindHost|$bindPort|$normalizedDestHost|$normalizedDestPort"
                            if (key in existingTunnelKeys) continue
                            repository.insertPortForward(
                                PortForwardEntity(
                                    serverId = serverId,
                                    name = o.optString("name", "Restored tunnel").take(120),
                                    kind = kind,
                                    bindHost = bindHost.take(255),
                                    bindPort = bindPort,
                                    destHost = normalizedDestHost.take(255),
                                    destPort = normalizedDestPort,
                                    autoStart = false,
                                )
                            )
                            existingTunnelKeys.add(key)
                            importedPortForwards++
                        }

                        // App settings / config (overwrite by key — full restore of preferences).
                        val settingsObj = root.optJSONObject("settings")
                        var importedSettings = 0
                        if (settingsObj != null && closedSelection.settings) {
                            // Defensive: never restore device-local settings even if an old backup carried them.
                            val it = settingsObj.keys()
                            // Per-endpoint settings are keyed by the OLD server/share id; re-point them
                            // to the restored id. If the owning endpoint wasn't restored, skip the
                            // setting entirely so we don't leave orphaned rows pointing at nothing.
                            val perServerPrefixes = listOf("sftp_bookmarks_")
                            val perSharePrefixes = listOf("share_bookmarks_")
                            while (it.hasNext()) {
                                val originalKey = it.next()
                                if (!settingGoesInBackups(originalKey) || originalKey in BackupAccess.APP_LOCK_SETTINGS) continue
                                var newKey = originalKey
                                val prefix = perServerPrefixes.firstOrNull { p -> originalKey.startsWith(p) }
                                if (prefix != null) {
                                    val oldSrvId = originalKey.removePrefix(prefix).toIntOrNull() ?: 0
                                    val mapped = serverIdMap[oldSrvId]
                                    if (oldSrvId != 0 && mapped == null) continue // owning server not restored
                                    if (mapped != null) newKey = "$prefix$mapped"
                                }
                                val sharePrefix = perSharePrefixes.firstOrNull { p -> originalKey.startsWith(p) }
                                if (sharePrefix != null) {
                                    val oldShareId = originalKey.removePrefix(sharePrefix).toIntOrNull() ?: 0
                                    val mapped = shareIdMap[oldShareId]
                                    if (mapped == null) continue // owning share not restored (or pre-id backup)
                                    newKey = "$sharePrefix$mapped"
                                }
                                repository.insertSetting(newKey, settingsObj.getString(originalKey))
                                importedSettings++
                            }
                        }
                        // App Lock comes back only to lock: a backup without one leaves this phone's lock.
                        val restoredLock = if (closedSelection.settings) BackupAccess.appLockToRestore(settingsObj) else emptyMap()
                        restoredLock.forEach { (key, value) -> repository.insertSetting(key, value) }
                        importedSettings += restoredLock.size

                        // Backups strip pristine default alert rules, so a restored alert_presets=true
                        // needs its preset rows recreated or the toggle shows ON with no rules behind it.
                        if (repository.getSetting("alert_presets") == "true") {
                            seedMissingDefaultAlertRules()
                        }

                        // Crash logs (opt-in). Merge into the on-device history newest-first; deduped by
                        // timestamp so re-importing the same backup doesn't pile up duplicates.
                        val crashArr = root.optJSONArray("crashLogs") ?: org.json.JSONArray()
                        var importedCrashLogs = 0
                        if (closedSelection.crashLogs) {
                            val restored = (0 until crashArr.length()).mapNotNull { i ->
                                val o = crashArr.optJSONObject(i) ?: return@mapNotNull null
                                CrashLog.Entry(o.optLong("t"), o.optString("r"))
                            }
                            importedCrashLogs = CrashLog.merge(getApplication(), restored)
                        }

                        // History and device state. Sessions, stacks and monitoring follow their
                        // hosts. A Fleet run keeps a host that is not on this phone by its name,
                        // under an id no host here has, so "Use again" never picks another host.
                        var importedSessions = 0
                        var importedStacks = 0
                        if (closedSelection.servers) {
                            val namesById = repository.getAllServers().associate { it.id to it.name }
                            importedSessions = repository.restorePersistentSessions(
                                BackupHistory.sessionsFrom(root.optJSONArray("tmuxSessions")).mapNotNull { s ->
                                    val id = serverIdMap[s.serverId] ?: return@mapNotNull null
                                    s.copy(serverId = id, serverName = namesById[id] ?: s.serverName)
                                },
                            )
                            importedStacks = repository.restoreStacks(
                                BackupHistory.stacksFrom(root.optJSONArray("composeStacks"))
                                    .mapNotNull { s -> serverIdMap[s.serverId]?.let { s.copy(serverId = it) } },
                            )
                        }
                        var importedMonitoring = 0
                        if (closedSelection.monitoringHistory) {
                            // Points this phone would prune at once are not worth adding.
                            val retentionDays = repository.getSetting("metrics_retention")?.toIntOrNull() ?: metricsRetentionDays
                            val cutoff = System.currentTimeMillis() - retentionDays * 24L * 60 * 60 * 1000
                            for ((oldId, points) in BackupHistory.monitoringFrom(root.optJSONArray("monitoringHistory"))) {
                                val id = serverIdMap[oldId] ?: continue
                                importedMonitoring += repository.restoreMetricHistory(id, points.filter { it.timestamp >= cutoff })
                            }
                        }
                        val importedFleetRuns = if (!closedSelection.fleetHistory) 0 else repository.restoreFleetRuns(
                            BackupHistory.fleetRunsFrom(root.optJSONArray("fleetRuns")).map { (run, hosts) ->
                                // A host not on this phone matches none of its hosts; its attempts stay one host's.
                                val elsewhere = HashMap<Int, Int>()
                                run to hosts.map { h ->
                                    h.copy(serverId = serverIdMap[h.serverId] ?: elsewhere.getOrPut(h.serverId) { -(elsewhere.size + 1) })
                                }.distinctBy { it.serverId to it.attempt }
                            },
                        )
                        val importedAssistantCalls = if (!closedSelection.assistantLog) 0 else {
                            repository.restoreMcpCalls(BackupHistory.assistantCallsFrom(root.optJSONArray("assistantCalls")))
                        }

                        // Automation grants and the AI assistant's settings, pointed at this phone's
                        // scripts and hosts. Both come back switched off (user, Nov 9), so no other
                        // app or assistant gets in until the user turns them on here.
                        val automationObj = root.optJSONObject("automation")
                        var importedGrants = 0
                        var assistantRestored = false
                        if (closedSelection.automation && automationObj != null) {
                            importedGrants = repository.restoreAutomationGrants(
                                BackupAccess.grantsFrom(automationObj, ::restoredScriptId) { serverIdMap[it] },
                            )
                            if (importedGrants > 0) repository.insertSetting(Automation.SETTING_ENABLED, "false")
                            BackupAccess.assistantFrom(automationObj) { serverIdMap[it] }?.let { assistant ->
                                // An old token or tunnel of this phone's that the backup lacks goes too.
                                repository.deleteSetting(McpSettings.TOKEN_HASH)
                                repository.deleteSetting(McpSettings.TUNNEL_PORT)
                                assistant.forEach { (key, value) -> repository.insertSetting(key, value) }
                                assistantRestored = true
                            }
                        }

                        // Fleet's schedules, paused like automation; the phone's own schedule of a name wins.
                        if (closedSelection.automation) {
                            BackupFleetSchedules.restore(
                                root.optJSONArray("fleetSchedules"),
                                ::restoredScriptId,
                                serverIdMap,
                                repository.fleetSchedules().map { it.name },
                            ).forEach { repository.saveFleetSchedule(it) }
                        }

                        // Report any partial restore explicitly with its reason, so a backup that
                        // exceeds the free Play Store limit never silently drops servers, credentials,
                        // or pinned host keys without telling the user why.
                        val skippedParts = buildList {
                            if (skippedServersByLimit > 0) add("$skippedServersByLimit server(s)")
                            if (skippedKeysByLimit > 0) add("$skippedKeysByLimit key(s)")
                            if (skippedProfilesByLimit > 0) add("$skippedProfilesByLimit profile(s)")
                            if (skippedHostKeysByLimit > 0) add("$skippedHostKeysByLimit pinned host key(s)")
                        }
                        val skippedSuffix = if (skippedParts.isNotEmpty()) {
                            " Skipped ${skippedParts.joinToString(", ")} because the free Play Store build is " +
                                "limited to $freePlayStoreLimit item(s). Unlock OmniTerm to restore everything."
                        } else {
                            ""
                        }
                        Pair(
                            true,
                            "Restored $imported server(s), $importedKeys key(s), $importedProfiles profile(s), " +
                                "$importedScripts script(s), $importedRules rule(s), $importedActiveAlerts active alert(s), $importedHistory alert history, $importedWol WoL, " +
                                (if (importedTelnet > 0) "$importedTelnet Telnet connection(s), " else "") +
                                (if (importedKube > 0) "$importedKube Kubernetes cluster(s), " else "") +
                                (if (restoredDevices.snmp > 0) "${restoredDevices.snmp} SNMP device(s), " else "") +
                                (if (restoredDevices.proxmox > 0) "${restoredDevices.proxmox} Proxmox server(s), " else "") +
                                (if (importedSessions > 0) "$importedSessions tmux session(s), " else "") +
                                (if (importedStacks > 0) "$importedStacks Compose stack(s), " else "") +
                                (if (importedFleetRuns > 0) "$importedFleetRuns Fleet run(s), " else "") +
                                (if (importedMonitoring > 0) "$importedMonitoring monitoring point(s), " else "") +
                                (if (importedAssistantCalls > 0) "$importedAssistantCalls AI assistant call(s), " else "") +
                                (if (importedGrants > 0) "$importedGrants automation token(s), " else "") +
                                (if (assistantRestored) "the AI assistant's settings, " else "") +
                                "$importedNetworkShares share(s), $importedPortForwards tunnel(s), $importedSettings setting(s), $importedCrashLogs crash log(s)." +
                                when {
                                    importedGrants > 0 && assistantRestored -> " Automation and the AI assistant are off until you turn them on in Tools."
                                    importedGrants > 0 -> " Automation is off until you turn it on in Tools."
                                    assistantRestored -> " The AI assistant is off until you turn it on in Tools."
                                    else -> ""
                                } +
                                (if (restoredLock.isNotEmpty()) " App Lock now asks for the backup's PIN." else "") +
                                skippedSuffix +
                                skippedExistingServers.joinToString(separator = "\n", prefix = if (skippedExistingServers.isEmpty()) "" else "\n"),
                        )
                        }
                        } catch (e: Throwable) {
                            // Room rolls its database transaction back. Compensate the two external
                            // stores touched by restore so a reported failure never leaves partial data.
                            SshHostKeyTrust.replaceEntries(knownHostsBefore)
                            CrashLog.replace(getApplication(), crashLogsBefore)
                            throw e
                        }
                    } catch (e: javax.crypto.AEADBadTagException) {
                        Pair(false, "Wrong passphrase or corrupted backup.")
                    } catch (e: org.json.JSONException) {
                        Pair(false, "Not a valid OmniTerm backup file.")
                    } catch (e: Exception) {
                        Pair(false, e.message ?: "Restore failed.")
                    }
                    }
                }
                reconcileHostLimit("Restored data exceeds the free Play Store host limit. Choose the one host to keep.")
                // The ping counts and Host Scan's choices are read when the app starts: read the restored
                // ones now that they are saved, so they show and the next ping does not save the old ones back.
                if (result.first) loadPingCounts()
                // Restored tmux sessions are offered to attach again, as after a restart.
                if (result.first) restorablePersistentSessions = withContext(Dispatchers.IO) { repository.getPersistentSessions() }
                // A restore that brought the assistant's settings left it off; stop a server still running.
                if (result.first && withContext(Dispatchers.IO) { repository.getSetting(McpSettings.ENABLED) } != "true") {
                    McpService.stop(getApplication())
                }
                operationSucceeded = result.first
                onResult(result.first, result.second)
            } finally {
                backupRestoreRunning = false
                LongOperationNotifications.finish(getApplication(), operationId, operationSucceeded)
            }
        }
    }

    private fun jsonNullableString(obj: org.json.JSONObject, key: String): String? =
        if (!obj.has(key) || obj.isNull(key)) null else obj.optString(key)

    private fun jsonNullableBoolean(obj: org.json.JSONObject, key: String): Boolean? = BackupHistory.nullableBoolean(obj, key)
}

internal fun activeHttpProbe(target: String, port: Int): String {
    return try {
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress(target, port), 1000)
            socket.soTimeout = 1500
            val out = socket.getOutputStream()
            val request = "GET / HTTP/1.1\r\nHost: $target\r\nConnection: close\r\n\r\n"
            out.write(request.toByteArray(Charsets.UTF_8))
            out.flush()

            val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            val statusLine = reader.readLine()
            var serverHeader: String? = null
            if (statusLine != null) {
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val l = line ?: break
                    if (l.isBlank()) break
                    if (l.startsWith("Server:", ignoreCase = true)) {
                        serverHeader = l.substring("Server:".length).trim()
                    }
                }
                buildString {
                    append("Open (HTTP: ${statusLine.trim()}")
                    if (serverHeader != null) {
                        append("; Server: $serverHeader")
                    }
                    append(")")
                }
            } else {
                "Open"
            }
        }
    } catch (e: Exception) {
        "Open"
    }
}

internal fun probePort(target: String, port: Int): String {
    val isHttpPort = port in listOf(80, 443, 8080, 3000, 8000)
    if (isHttpPort) {
        return activeHttpProbe(target, port)
    }

    // A successful connect() means the port is open, full stop. The banner grab below is
    // enrichment only — many services stay silent until the client speaks (they send no banner),
    // and a read timeout or reset AFTER connecting must never downgrade the result to "Closed".
    return try {
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress(target, port), 800)
            socket.soTimeout = 1000
            val banner = try {
                socket.getInputStream().bufferedReader(Charsets.UTF_8).readLine()
            } catch (_: Exception) {
                null
            }
            if (!banner.isNullOrBlank()) "Open (Banner: ${banner.trim()})" else "Open"
        }
    } catch (_: Exception) {
        "Closed"
    }
}


data class DnsRecord(val name: String, val type: String, val value: String, val ttl: Long)

internal fun isIpAddress(target: String): Boolean {
    val trimmed = target.trim()
    val ipv4Parts = trimmed.split(".")
    if (ipv4Parts.size == 4 && ipv4Parts.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
        return ipv4Parts.all { it.toIntOrNull() in 0..255 }
    }
    if (!trimmed.contains(":")) return false
    return try {
        java.net.InetAddress.getByName(trimmed) is java.net.Inet6Address
    } catch (_: Exception) {
        false
    }
}

internal fun queryWhoisServer(server: String, target: String): String {
    return java.net.Socket(cleanWhoisServerUri(server), 43).use { socket ->
        socket.soTimeout = 5000
        socket.getOutputStream().write(("$target\r\n").toByteArray(Charsets.US_ASCII))
        socket.getInputStream().bufferedReader().readText()
    }
}

/**
 * True when the last availability probe marked this share unreachable. Probes write
 * "unreachable" (never "offline"); the set matches the Shares list's red states so the
 * Bookmarks tab greys out exactly what the Shares tab calls Unavailable.
 */
internal fun shareUnavailable(share: NetworkShareEntity): Boolean =
    share.lastStatus.lowercase(Locale.ROOT) in setOf("unreachable", "offline", "failed", "error")

internal fun cleanWhoisServerUri(server: String): String =
    server.trim()
        .removePrefix("whois://")
        .substringBefore("/")
        .substringBefore(":")
        .trim()

internal fun extractReferralServer(response: String): String? {
    val keys = listOf("refer", "ReferralServer", "whois", "whois server", "Registrar WHOIS Server")
    for (key in keys) {
        val line = response.lineSequence().firstOrNull {
            val trimmed = it.trim()
            trimmed.startsWith("$key:", ignoreCase = true)
        } ?: continue
        val value = line.substringAfter(":").trim()
        if (value.isNotBlank()) return cleanWhoisServerUri(value)
    }
    return null
}


internal fun readName(data: ByteArray, startOffset: Int, packetLength: Int = data.size): Pair<String, Int> {
    val labels = mutableListOf<String>()
    var offset = startOffset
    var nextOffset = startOffset
    var jumped = false
    var jumps = 0

    while (offset in 0 until packetLength) {
        val len = data[offset].toInt() and 0xFF
        when {
            len == 0 -> {
                if (!jumped) nextOffset = offset + 1
                return labels.joinToString(".") to nextOffset
            }
            (len and 0xC0) == 0xC0 -> {
                if (offset + 1 >= packetLength) throw IllegalArgumentException("Truncated DNS pointer")
                val pointer = ((len and 0x3F) shl 8) or (data[offset + 1].toInt() and 0xFF)
                if (pointer >= packetLength || jumps++ > 16) throw IllegalArgumentException("Invalid DNS pointer")
                if (!jumped) nextOffset = offset + 2
                offset = pointer
                jumped = true
            }
            (len and 0xC0) != 0 -> throw IllegalArgumentException("Unsupported DNS label")
            else -> {
                val labelStart = offset + 1
                val labelEnd = labelStart + len
                if (labelEnd > packetLength) throw IllegalArgumentException("Truncated DNS label")
                labels += String(data, labelStart, len, Charsets.US_ASCII)
                offset = labelEnd
                if (!jumped) nextOffset = offset
            }
        }
    }
    throw IllegalArgumentException("Unterminated DNS name")
}

internal fun parseDnsResponse(data: ByteArray, length: Int): List<DnsRecord> {
    val records = mutableListOf<DnsRecord>()
    try {
        fun u16(offset: Int): Int {
            if (offset + 1 >= length) throw IllegalArgumentException("Truncated DNS field")
            return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        }

        fun u32(offset: Int): Long {
            if (offset + 3 >= length) throw IllegalArgumentException("Truncated DNS field")
            return ((data[offset].toLong() and 0xFF) shl 24) or
                ((data[offset + 1].toLong() and 0xFF) shl 16) or
                ((data[offset + 2].toLong() and 0xFF) shl 8) or
                (data[offset + 3].toLong() and 0xFF)
        }

        if (length < 12) throw IllegalArgumentException("Truncated DNS header")
        val qdcount = u16(4)
        val ancount = u16(6)

        var offset = 12
        repeat(qdcount) {
            offset = readName(data, offset, length).second
            if (offset + 4 > length) throw IllegalArgumentException("Truncated DNS question")
            offset += 4
        }

        repeat(ancount) {
            val (name, afterName) = readName(data, offset, length)
            offset = afterName
            if (offset + 10 > length) throw IllegalArgumentException("Truncated DNS answer")
            val type = u16(offset)
            offset += 2
            offset += 2 // class
            val ttl = u32(offset)
            offset += 4
            val rdlength = u16(offset)
            offset += 2
            val rdataOffset = offset
            val rdataEnd = rdataOffset + rdlength
            if (rdataEnd > length) throw IllegalArgumentException("Truncated DNS record data")

            val typeName = when (type) {
                1 -> "A"
                2 -> "NS"
                5 -> "CNAME"
                15 -> "MX"
                16 -> "TXT"
                28 -> "AAAA"
                else -> "TYPE$type"
            }

            val value = when (type) {
                1 -> if (rdlength == 4) {
                    "${data[rdataOffset].toInt() and 0xFF}.${data[rdataOffset + 1].toInt() and 0xFF}.${data[rdataOffset + 2].toInt() and 0xFF}.${data[rdataOffset + 3].toInt() and 0xFF}"
                } else {
                    "Invalid A record length: $rdlength"
                }
                2, 5 -> readName(data, rdataOffset, length).first
                15 -> {
                    if (rdlength < 3) {
                        "Invalid MX record length: $rdlength"
                    } else {
                        val preference = u16(rdataOffset)
                        val exchange = readName(data, rdataOffset + 2, length).first
                        "$preference $exchange"
                    }
                }
                16 -> {
                    val parts = mutableListOf<String>()
                    var txtOffset = rdataOffset
                    while (txtOffset < rdataEnd) {
                        val txtLength = data[txtOffset].toInt() and 0xFF
                        txtOffset += 1
                        if (txtOffset + txtLength > rdataEnd) throw IllegalArgumentException("Truncated TXT record")
                        parts += String(data, txtOffset, txtLength, Charsets.UTF_8)
                        txtOffset += txtLength
                    }
                    parts.joinToString("")
                }
                28 -> if (rdlength == 16) {
                    java.net.InetAddress.getByAddress(data.copyOfRange(rdataOffset, rdataEnd)).hostAddress ?: ""
                } else {
                    "Invalid AAAA record length: $rdlength"
                }
                else -> "Data length: $rdlength"
            }

            records.add(DnsRecord(name, typeName, value, ttl))
            offset += rdlength
        }
    } catch (e: Exception) {
        records.add(DnsRecord("Error", "ERR", "Parse error: ${e.message}", 0))
    }
    return records
}

/** Why [url] cannot be used for the download speed test, or null. HTTPS only, as in Flutter. */
internal fun speedTestUrlError(url: String): String? {
    val parsed = runCatching { java.net.URI(url) }.getOrNull()
    return if (parsed == null || !parsed.scheme.equals("https", ignoreCase = true) || parsed.host.isNullOrEmpty()) {
        "Enter a valid HTTPS download URL."
    } else {
        null
    }
}

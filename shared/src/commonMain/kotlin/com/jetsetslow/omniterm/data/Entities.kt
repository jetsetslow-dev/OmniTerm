package com.jetsetslow.omniterm.data

import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlin.time.Clock

/**
 * A persistent (tmux-backed) terminal session that should be re-offered after an app restart.
 * One row per live tmux session the app created or attached to; the [tmuxName] is how a reconnect
 * re-attaches the exact session. Backups carry it with its host, so a restored phone offers the
 * same sessions to attach again; nothing connects until the user picks one.
 *
 * Keyed by host and name together: names the app generates are unique, but a session attached
 * from the host's own list is called whatever the user called it, and two hosts can each have a
 * "main" (or tmux's default "0").
 */
@Entity(tableName = "persistent_sessions", primaryKeys = ["serverId", "tmuxName"])
data class PersistentSessionEntity(
    val tmuxName: String,
    val serverId: Int,
    val serverName: String,
    val createdAt: Long = Clock.System.now().toEpochMilliseconds(),
    // When this session was most recently left running in the background. Unlike [createdAt] —
    // which dates the tmux session itself and survives resume/background cycles — this restarts
    // every time the user backgrounds the session again, so "backgrounded since" answers "how long
    // has it been sitting there since I last used it?".
    val backgroundedAt: Long = Clock.System.now().toEpochMilliseconds(),
    /**
     * The session was already running on the host and the user attached to it. OmniTerm leaves
     * its tmux options alone (its own sessions get mouse off and a history limit), because the
     * user's other tmux clients share them.
     */
    val adopted: Boolean = false,
    /**
     * Whether the session was started in tmux control mode, so it resumes the way it was started.
     * Null for a session saved before OmniTerm recorded it: it resumes in its host's mode.
     */
    val controlMode: Boolean? = null,
)

/**
 * App-side registry of compose stacks OmniTerm has seen on a host. `compose down` removes a
 * stack's containers AND networks, leaving the container daemon with no record the project ever
 * existed (`docker compose ls` is container-derived too — Compose keeps no server-side project
 * registry). Rows are upserted every time a stack is visible in `ps -a`, so a downed stack can
 * still be listed and brought back UP from its recorded working dir + config files. Rows leave
 * only via the user's explicit Forget. A stack downed before OmniTerm ever saw it up cannot be
 * listed — there was nothing to record.
 */
@Entity(
    tableName = "stack_registry",
    indices = [Index(value = ["serverId", "runtime", "project"], unique = true)],
)
data class StackRegistryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val serverId: Int,
    val runtime: String,     // "docker" | "podman" — a stack is owned by exactly one runtime
    val project: String,     // compose project name (the -p flag)
    val workingDir: String,  // com.docker.compose.project.working_dir (or first config file's parent)
    val configFiles: String, // com.docker.compose.project.config_files, comma-separated
    val lastSeenAt: Long = Clock.System.now().toEpochMilliseconds(),
)

@Entity(tableName = "servers")
data class ServerEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val groupName: String? = "Default",
    val serverColor: String = "Default", // "Default" or a name in OmniColors.namedColors; older rows' names are read through OmniColors.hostColorName
    val authType: String = "password", // "password", "key", "profile"
    val authKeyAlias: String? = null,
    val authPassword: String? = null,
    // Optional sudo password for privileged actions; encrypted at the repository boundary.
    // When set, it is fed to `sudo -S` via stdin so password-protected sudo works.
    val sudoPassword: String = "",
    val authProfileId: Int? = null,
    val notes: String = "",
    val keepAlive: Int = 30, // seconds
    val sshCompression: Boolean = false,
    // When true, interactive shells launch inside a persistent tmux session so a dropped connection
    // can reconnect and re-attach the SAME session (long-running commands keep running server-side).
    val persistentSession: Boolean = false,
    // Deprecated: no connect path reads this. Kept, with its backup write and restore read, so
    // old backups that contain it still restore.
    val proxyCommand: String = "",
    // Proxy used to reach the host. proxyType: "none", "http", "socks5", "ssh" (jump host).
    val proxyType: String = "none",
    val proxyHost: String = "",
    val proxyPort: Int = 0,
    val proxyUser: String = "",
    val proxyPassword: String = "",
    // Saved SSH key alias for jump-host auth (proxyType == "ssh"); null = password only.
    val proxyKeyAlias: String? = null,
    // The saved host (servers.id) this host jumps through when proxyType == "ssh"; null = the manual
    // proxy fields above. A linked jump is resolved at connect time by HostCredentials from that
    // host's current address, port, user and sign-in, so editing the jump host reaches every host
    // that uses it. While linked, proxyHost/proxyPort/proxyUser keep the address it had when picked
    // (shown if it goes missing) and proxyPassword/proxyKeyAlias stay empty: its secrets are never copied.
    val jumpHostId: Int? = null,
    // Forward the SSH auth agent to this host (ssh -A) so onward hops can use our key.
    val agentForwarding: Boolean = false,
    val healthScore: Int = HEALTH_SCORE_UNKNOWN,
    val lastLatency: Int = 0,
    val status: String = "offline", // "online", "offline", "connecting"
    // Auth state is tracked separately from TCP reachability: a host can be "online"
    // (port reachable) yet "failed" auth (wrong key/password). Metrics are only shown
    // when authStatus == "ok".
    val authStatus: String = "unknown", // "unknown", "ok", "failed"
    val authError: String? = null,
    // The tunnel (tunnels.id) every connection to this host goes through, never falling back to a
    // direct connection; null connects directly. Switching it off and on uses one host both ways.
    val tunnelId: Int? = null,
    // The host's address through the tunnel when it differs from [host] (a Tailscale 100.x or
    // MagicDNS name), so [host] can stay the address for direct use; blank means the same address.
    val tunnelHost: String = "",
    // The user's tags, as HostTags.format writes them ("db, prod"): a host has one group and any
    // number of tags, and Fleet can target hosts by tag.
    val tags: String = "",
    // New tmux sessions on this host start in control mode (true) or as a plain terminal (false),
    // as last chosen on its connect card or session list; null follows Settings' default.
    val tmuxControlMode: Boolean? = null,
    // Whether OmniTerm checks this host by itself: polling, its alert checks and schedules, and
    // reconnecting a dropped terminal. Off, it is only reached when the user asks (connect, refresh
    // it, tap refresh on a widget that shows it, pick it by name in Fleet, or a Tasker or MCP call that names it).
    val autoRefresh: Boolean = true,
    // Whether Fleet includes this host (owner, 2026-12-08: "an option in server config to exclude
    // servers from fleet mode"). Left out, it is in none of Fleet's lists, counts, picks, runs or
    // schedules, nor in Tasker's or AI assistants' runs, and stays fully usable on its own.
    val inFleet: Boolean = true,
) {
    // Not stored: set by AppRepository's decrypt when a stored [authPassword] ciphertext exists
    // but this phone can no longer decrypt it (it then reads blank, like a host with no
    // password). The editor warns from it and HostCredentials.build names it. A body property,
    // not a constructor parameter: Room's KSP matching refuses an @Ignore constructor parameter.
    @Ignore var authPasswordUnreadable: Boolean = false
}

/**
 * Re-carries [ServerEntity.authPasswordUnreadable] from [source] onto this entity after a
 * `copy()`: the generated copy resets body properties, so an edited/bulk-copied host silently
 * lost its "stored password unreadable" flag (and with it the editor warning and
 * HostCredentials' clear refusal). The flag carries only while [ServerEntity.authPassword] is
 * unchanged — a copy carrying a different password is a newly typed one, readable by
 * construction. The data-class copy stays the sole copy owner; sites that copy a flagged
 * entity call this on the result.
 */
fun ServerEntity.carryUnreadableFlagFrom(source: ServerEntity): ServerEntity = apply {
    authPasswordUnreadable = source.authPasswordUnreadable && authPassword == source.authPassword
}

/**
 * A saved set of Fleet targets, picked again with one tap: hosts by id ([serverIds]), whole
 * [groups], or hosts by [tags], all of them when [allTags] or any otherwise. [mode] is the
 * FleetTargetMode's name; the lists are JSON arrays, since a group name may hold a comma.
 */
@Entity(tableName = "fleet_target_sets")
data class FleetTargetSetEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val mode: String,
    val serverIds: String = "[]",
    val groups: String = "[]",
    val tags: String = "[]",
    val allTags: Boolean = false,
)

/**
 * A saved script Fleet runs by itself on a schedule ([FleetScheduleTiming]): every [everyMinutes],
 * or daily or weekly at [minuteOfDay]. Its targets are kept as a saved target set keeps them
 * ([FleetTargetSetEntity]). The last run's outcome is kept for the list; the run itself is in
 * Fleet's history under [lastRunKey].
 *
 * Idea credit: Termix Automations' schedules (docs.termix.site/plugins/automations).
 */
@Entity(tableName = "fleet_schedules")
data class FleetScheduleEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val scriptId: Int,
    val mode: String,
    val serverIds: String = "[]",
    val groups: String = "[]",
    val tags: String = "[]",
    val allTags: Boolean = false,
    // FleetScheduleTiming.EVERY, DAILY or WEEKLY.
    val repeat: String = AutomationDefaults.DAILY,
    val everyMinutes: Int = 60,
    // Minutes after local midnight, for DAILY and WEEKLY.
    val minuteOfDay: Int = 3 * 60,
    // ISO day of the week (1 is Monday), for WEEKLY.
    val dayOfWeek: Int = 1,
    val enabled: Boolean = true,
    // RunNotify: what the run's notification shows.
    val notify: String = RunNotify.FAILURES,
    val createdAt: Long = 0,
    val nextRunAt: Long? = null,
    val lastRunAt: Long? = null,
    // UseOutcome of the last run.
    val lastOutcome: String? = null,
    val lastDetail: String = "",
    val lastRunKey: String? = null,
)

// Indexed on (serverId, timestamp) because every read path groups or filters by exactly that pair:
// getLatestMetricsForAllServers() groups by serverId to find MAX(timestamp), then re-probes the
// table per matched row to break ties. Unindexed those become repeated full scans, and the cost
// grows with retained history (7 days by default) rather than with fleet size. Measured on an
// emulator at 150k rows: 469s before the index, 0.008s after.
@Entity(
    tableName = "metric_history",
    indices = [Index(value = ["serverId", "timestamp"])],
)
data class MetricHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val serverId: Int,
    val timestamp: Long,
    val cpuUsage: Float,
    val ramUsage: Float,
    val diskUsage: Float,
    val latency: Int,
    val networkIn: Float, // KB/s
    val networkOut: Float, // KB/s
    // Null when the host exposes no readable thermal sensor.
    val cpuTemperatureC: Float? = null,
)

/** [this] reading as one stored history row for [serverId], the shape the charts, the widget and Monitor read. */
fun HostMetrics.historyRow(serverId: Int, timestamp: Long, latency: Int): MetricHistoryEntity = MetricHistoryEntity(
    serverId = serverId,
    timestamp = timestamp,
    cpuUsage = UsageShare.clamp(cpuPercent),
    ramUsage = UsageShare.clamp(memPercent),
    diskUsage = UsageShare.clamp(diskPercent),
    latency = latency,
    // The columns are KB/s and the interface rates are bytes/s. These were written as 0f on every
    // sample, so the retained history could only ever draw a flat network chart -- for data the
    // poller had already computed one line earlier.
    networkIn = netInterfaces.sumOf { it.rxPerSec } / 1024f,
    networkOut = netInterfaces.sumOf { it.txPerSec } / 1024f,
    cpuTemperatureC = cpuTempC,
)

@Entity(tableName = "ssh_keys")
data class SshKeyEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val alias: String,
    val keyType: String, // "RSA", "ED25519", "ECDSA", "ED25519-SK", "ECDSA-SK"
    // A key on a security key keeps its key file here: the handle the security key finds it by.
    val privateKey: String,
    val publicKey: String,
    val fingerprint: String,
    // The key's OpenSSH certificate (the -cert.pub line), "" without one.
    val certificate: String = "",
)

@Entity(tableName = "credential_profiles")
data class CredentialProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val profileName: String,
    val username: String,
    val authType: String, // "password", "key"
    val password: String? = null,
    val keyAlias: String? = null,
    val groupName: String = "General",
    // Encrypted like [password]. Used by a linked host that has no sudo password of its own.
    val sudoPassword: String? = null,
) {
    // Not stored: set by AppRepository's decrypt when a stored [password] ciphertext exists
    // but this phone can no longer decrypt it; HostCredentials.build names it. A body
    // property, not a constructor parameter (Room's KSP matching, as on ServerEntity).
    @Ignore var passwordUnreadable: Boolean = false
    @Ignore var sudoPasswordUnreadable: Boolean = false // the same for [sudoPassword]
}

/**
 * Re-carries [CredentialProfileEntity.passwordUnreadable] and its sudo twin from [source] after a `copy()` (see
 * [ServerEntity.carryUnreadableFlagFrom]): the generated copy resets body properties, so a
 * copied profile silently lost its unreadable flag while its password field was unchanged.
 */
fun CredentialProfileEntity.carryUnreadableFlagFrom(source: CredentialProfileEntity): CredentialProfileEntity = apply {
    passwordUnreadable = source.passwordUnreadable && password == source.password
    sudoPasswordUnreadable = source.sudoPasswordUnreadable && sudoPassword == source.sudoPassword
}

@Entity(tableName = "alert_rules")
data class AlertRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val serverId: Int,
    // "CPU Usage", "Memory Usage", "Disk Usage", "Network In", "Network Out", "Latency",
    // "Temperature" (only evaluates on hosts that expose a thermal sensor), and the checks the
    // phone runs itself, "TLS Expiry", "URL Check", "Ping", "TCP Port" and "DNS" (see EndpointChecks),
    // and the host checks (see HostChecks)
    val metricName: String,
    val mountPoint: String = "/",
    val thresholdValue: Float,
    val severity: String, // "WARNING", "CRITICAL"
    val triggerWindow: String = "5m", // "2m", "5m", "10m", "15m"
    val enabled: Boolean = true,
    // Free-text note documenting why this rule exists / what it watches for.
    val notes: String = "",
    // Stable identity of the built-in preset this rule was seeded from (e.g. "alert.cpu"), or null
    // for user-created rules. Survives threshold/severity edits, so the default-rules toggle can
    // delete exactly what it seeded instead of matching on mutable content.
    val presetKey: String? = null,
    // What a TLS or URL check connects to: a URL, or host[:port] for TLS. Blank on a TLS rule
    // means each host's own address on port 443. A Script Check holds its script's id here.
    // Unused by the other metrics.
    val target: String = "",
    // The saved script this rule's notification and incident offer to run, after the usual
    // confirmation, or null for none. Cleared when that script is deleted.
    val runbookScriptId: Int? = null,
    // Opt-in: run the runbook on the host, unattended, when an incident of this rule opens.
    val runbookAuto: Boolean = false,
    // RunNotify: what that run's notification shows.
    val runbookNotify: String = RunNotify.FAILURES,
    // A Backup Age rule's repository password, encrypted here and decrypted by AppRepository;
    // sent to the host on the check's standard input only. Blank for every other rule.
    val secret: String = "",
    // How many pings a Ping check sends each time, 1 to EndpointChecks.MAX_PING_COUNT; one before
    // version 32. Unused by the other metrics.
    val pingCount: Int = 1,
)

@Entity(
    tableName = "active_alerts",
    indices = [Index(value = ["ruleId", "serverId"], unique = true)],
)
data class ActiveAlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val ruleId: Int,
    val serverId: Int,
    val metricName: String,
    val currentValue: Float,
    val thresholdValue: Float,
    val severity: String,
    val triggeredTime: Long,
    val acknowledged: Boolean = false,
    val mutedUntil: Long = 0L, // timestamp, 0 if not muted
    // The run in Fleet's history the rule's runbook made when this incident opened, if it ran one.
    val runbookRunKey: String? = null,
    // When its host's auto refresh was last turned off while it was open (0: never). Paused, it
    // stays listed but sends nothing and counts nowhere, until a check after auto refresh is back
    // on opens it again or resolves it, at [resumedAt]. See [OpenAlerts].
    val pausedAt: Long = 0L,
    val resumedAt: Long = 0L,
)

@Entity(
    tableName = "alert_history",
    indices = [Index(value = ["activeAlertId"], unique = true)]
)
data class AlertHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val activeAlertId: Int,
    val serverId: Int,
    val serverName: String,
    val metricName: String,
    val currentValue: Float,
    val thresholdValue: Float,
    val severity: String,
    val triggeredTime: Long,
    val historyTime: Long,
    val status: String,
    // When the incident was last paused (its host's auto refresh turned off) and resumed (the first
    // check after it came back on), 0 for not; see [ActiveAlertEntity.pausedAt].
    val pausedAt: Long = 0L,
    val resumedAt: Long = 0L,
)

@Entity(tableName = "quick_scripts")
data class QuickScriptEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val emoji: String,
    val name: String,
    val command: String,
    val color: String, // e.g. "cyan", "green", "amber", "red", "purple", "orange"
    val longRunning: Boolean = false,
    val category: String = "General",
    val sortOrder: Int = 0,
    val availableForQuick: Boolean = true,
    val availableForFleet: Boolean = false,
    val targetOs: String = "Any",
    val targetSystem: String = "Any",
    // Free-text note documenting what this script does / caveats.
    val notes: String = "",
    // Stable identity of the built-in preset this row was seeded from (e.g. "fleet.cpu"), or null
    // for user-created scripts. Survives edits to the name/command, so the preset toggles can
    // delete exactly what they seeded instead of matching on mutable content.
    val presetKey: String? = null
)

/**
 * A saved Ansible playbook: [rawYaml] is the source of truth (the visual form in Fleet >
 * Playbooks edits it by regenerating from its fields), [controlHostId] is the saved host the
 * playbook is synced to and run on, [targetGroup] the saved-host group the generated
 * inventory targets (blank = every saved host). Credentials are never stored here; they are
 * resolved from the target hosts at run time into the run's temp dir only.
 */
@Entity(tableName = "ansible_playbooks")
data class AnsiblePlaybookEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val controlHostId: Int,
    val targetGroup: String = "",
    val rawYaml: String,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/**
 * A saved Terraform configuration: [mainTf] is the raw HCL the user edits, [variablesTf] is
 * generated from the variables form. Both sync to [controlHostId] under
 * `omniterm-tf/config-<id>` (state persists there between runs, by design).
 */
@Entity(tableName = "terraform_configs")
data class TerraformConfigEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val controlHostId: Int,
    val mainTf: String,
    val variablesTf: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** When metrics were last recorded for a host; a query result, not a table. */
data class ServerLastSample(val serverId: Int, val lastAt: Long)

/** The first and last time a host's metrics were recorded, null with none; a query result. */
data class MetricHistorySpan(val firstAt: Long?, val lastAt: Long?)

/**
 * A saved Telnet connection: network gear and other hosts reached by Telnet rather than SSH.
 * [tunnelId] works as a host's does: through the tunnel only, never directly, except on a Wi-Fi
 * the tunnel is not needed on.
 */
@Entity(tableName = "telnet_hosts")
data class TelnetHostEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val host: String,
    val port: Int = 23,
    val tunnelId: Int? = null,
)

/**
 * A Kubernetes cluster reached from the phone itself, saved from one context of an imported
 * kubeconfig. [clientKeyPem] and [token] are encrypted at the repository boundary. [tunnelId]
 * works as a host's does: the API is reached through the tunnel only, never directly, except on a
 * Wi-Fi the tunnel is not needed on.
 */
@Entity(tableName = "kube_clusters")
data class KubeClusterEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val server: String,
    val caPem: String = "",
    val clientCertPem: String = "",
    val clientKeyPem: String = "",
    val token: String = "",
    val namespace: String = "",
    val tunnelId: Int? = null,
)

/**
 * A Proxmox VE server reached over its HTTPS API from the phone (Tools → Proxmox VE), with an API
 * token: [tokenId] is `user@realm!name`, [tokenSecret] its secret, encrypted at the repository
 * boundary. [fingerprint] is the SHA-256 of the server certificate the user trusted ("" for none
 * yet): a certificate the phone's own CAs do not trust is accepted only when it has that
 * fingerprint. [tunnelId] and [tunnelHost] work as a host's do: through the tunnel only, never
 * directly, dialled at [tunnelHost] when it is set. [hostId] is the saved host whose address and
 * tunnel it uses instead of its own ([DeviceHostLinks]); the port, token and fingerprint stay its own.
 */
@Entity(tableName = "proxmox_servers")
data class ProxmoxServerEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val host: String,
    val port: Int = 8006,
    val tokenId: String = "",
    val tokenSecret: String = "",
    val fingerprint: String = "",
    val tunnelId: Int? = null,
    val tunnelHost: String = "",
    val notes: String = "",
    val hostId: Int? = null,
)

/**
 * A device polled over SNMP from the phone (Tools → SNMP devices): a switch, router, UPS or printer.
 * [community], [authPassword] and [privPassword] are encrypted at the repository boundary.
 * [tunnelId] works as a host's does: while the tunnel is in use the device is not polled at all,
 * since SNMP is UDP and tunnels carry TCP only, and never directly instead. [hostId] is the saved
 * host whose address and tunnel it uses instead of its own ([DeviceHostLinks]).
 */
@Entity(tableName = "snmp_devices")
data class SnmpDeviceEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val host: String,
    val port: Int = 161,
    val version: Int = 2,
    val community: String = "",
    val user: String = "",
    val authProtocol: String = "",
    val authPassword: String = "",
    val privProtocol: String = "",
    val privPassword: String = "",
    val tunnelId: Int? = null,
    val notes: String = "",
    val hostId: Int? = null,
)

@Entity(tableName = "wol_targets")
data class WolTargetEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val macAddress: String,
    val broadcastIp: String = "192.168.1.255",
    // The host's own IP, used to ping it for live online status on the WoL screen. Optional: empty
    // means "no status check" (older targets created before this field existed).
    val ipAddress: String = "",
    val port: Int = 9,
    val notes: String = "",
    val lastWokenTime: Long = 0L,
    // Optional SecureOn password (AMD SecureOn / password-protected magic packet): six bytes as
    // twelve lowercase hex digits, appended after the 16 MACs when set. Null = plain packet.
    // Stored encrypted ([AppRepository.insertWolTarget]).
    val secureOnPassword: String? = null
)

/**
 * A saved SSH port-forwarding tunnel. [kind] is "local" (-L), "remote" (-R), or "dynamic" (-D SOCKS).
 * For local/remote, [bindPort] is the listening port and [destHost]:[destPort] the far endpoint. For
 * dynamic, only [bindPort] (the local SOCKS port) is used. [serverId] is the SSH host the tunnel
 * runs over. Tunnels are started/stopped at runtime; this row just persists the definition.
 */
@Entity(tableName = "port_forwards")
data class PortForwardEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val serverId: Int,
    val name: String,
    val kind: String = "local",       // "local" | "remote" | "dynamic"
    val bindHost: String = "127.0.0.1",
    val bindPort: Int,
    val destHost: String = "",
    val destPort: Int = 0,
    val autoStart: Boolean = false,
)

@Entity(tableName = "network_shares")
data class NetworkShareEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    // "SMB", "FTP", "SFTP", "NFS", "WEBDAV", "CUSTOM"
    val protocol: String = "SMB",
    val address: String,
    val port: Int = 445,
    val sharePath: String = "",
    val workgroup: String = "",
    val username: String = "",
    val password: String = "",
    val authProfileId: Int? = null,
    val anonymous: Boolean = true,
    // WebDAV only: send requests over TLS. Explicit, not inferred from the port — Basic auth over
    // plain http on a nonstandard TLS port (e.g. Synology 5006) would leak credentials.
    val useHttps: Boolean = false,
    val notes: String = "",
    val lastChecked: Long = 0L,
    val lastStatus: String = "unknown",
    // The tunnel (tunnels.id) the share is reached through, as a host's: through the tunnel only,
    // never directly, except on a Wi-Fi the tunnel is not needed on; null connects directly.
    val tunnelId: Int? = null,
    // The share's address through the tunnel when it differs from [address]; blank means the same.
    val tunnelHost: String = "",
    // SFTP only: the saved host (servers.id) whose address, route and login the share uses as they are now.
    val hostId: Int? = null,
)

@Entity(tableName = "app_settings")
data class AppSettingEntity(
    @PrimaryKey val key: String,
    val value: String
)

/**
 * One Fleet run, kept in its run history: the newest [FleetRunHistory.KEEP_RUNS] are kept, and
 * backups carry them (the Fleet history section). Each host's result is a [FleetRunHostEntity].
 */
@Entity(tableName = "fleet_runs", indices = [Index(value = ["runKey"], unique = true)])
data class FleetRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    // The run's own id, so a host that finishes after the run (a tmux run followed again, a
    // reconnect) updates this row instead of adding another.
    val runKey: String,
    val startedAt: Long,
    val finishedAt: Long,
    // The command as written, `{{placeholders}}` unfilled: the values typed for them are not kept.
    val command: String,
    // The saved script the command came from, if it still matched one.
    val scriptName: String? = null,
    // FleetRunHistory.SOURCE_*: a run from Broadcast, a retry of failed hosts, or an alert's runbook.
    val source: String = FleetRunHistory.SOURCE_FLEET,
    // The file a push sent, by name; [command] is then where it went, as typed. Null for a command.
    val pushedFile: String? = null,
    // Whether it ran as root, with sudo.
    val sudo: Boolean = false,
    // How it ran, so a retry of its failed hosts runs the same way whatever Broadcast's switches
    // say by then: in tmux, how many hosts at a time (0: all at once), whether a failure stops the
    // hosts still waiting and after what share of failures, and how long a batch may take (0:
    // Broadcast's own limit). A run saved before these were kept reads as a plain run at once.
    val inTmux: Boolean = false,
    val batchSize: Int = 0,
    val stopOnFailure: Boolean = false,
    val failurePercent: Int = 0,
    val timeoutMs: Long = 0,
)

/**
 * One host's result in a [FleetRunEntity]: its [attempt]th. A retry of a host that did not succeed
 * is its next attempt in the same run; the earlier ones are kept beside it.
 */
@Entity(tableName = "fleet_run_hosts", primaryKeys = ["runId", "serverId", "attempt"])
data class FleetRunHostEntity(
    val runId: Int,
    val serverId: Int,
    val attempt: Int = 1,
    // As named when it ran, so the history still reads after the host is renamed or deleted.
    val serverName: String,
    // A BroadcastStatus name.
    val status: String,
    val note: String? = null,
    // The end of the host's output, at most FleetRunHistory.OUTPUT_CHARS.
    val output: String = "",
    val truncated: Boolean = false,
)

/**
 * A [FleetRunEntity] with how many of its hosts succeeded, for the history list, each host by its
 * last attempt. [running] counts the hosts still running: a run another app or an AI assistant
 * started is saved when it starts and updated as each host finishes, so it can be watched from the
 * history.
 */
data class FleetRunSummary(
    @androidx.room.Embedded val run: FleetRunEntity,
    val hosts: Int,
    val succeeded: Int,
    val running: Int = 0,
)

object FleetRunHistory {
    const val KEEP_RUNS = 50
    const val OUTPUT_CHARS = 16_000
    const val SOURCE_FLEET = "fleet"
    const val SOURCE_RETRY = "retry"
    const val SOURCE_RUNBOOK = "runbook"
    const val SOURCE_AUTOMATION = "automation"
    const val SOURCE_MCP = "mcp"
    const val SOURCE_SCHEDULE = "schedule"
    /** A rule's runbook, run on its own when an incident opened. */
    const val SOURCE_ALERT = "alert"

    /** The sources whose runs are saved while they run: nobody is watching them on the Broadcast screen. */
    val LIVE_SOURCES = listOf(SOURCE_AUTOMATION, SOURCE_MCP, SOURCE_SCHEDULE, SOURCE_ALERT)

    /** Every source a saved run may have; a backup's run with any other is read as [SOURCE_FLEET]. */
    val SOURCES = setOf(SOURCE_FLEET, SOURCE_RETRY, SOURCE_RUNBOOK, SOURCE_AUTOMATION, SOURCE_MCP, SOURCE_SCHEDULE, SOURCE_ALERT)

    /**
     * A live run still "running" this long after it started was cut off with its process (a run
     * that ends normally, or is stopped, always saves its end): the longest run's limit and a margin.
     */
    const val STALE_RUNNING_MS = AutomationDefaults.RUN_TIMEOUT_MS + 2 * 60_000L

    /** [output]'s end, at most [OUTPUT_CHARS], as one host's row; [runId] is set when the run is saved. */
    fun host(serverId: Int, serverName: String, status: String, note: String?, output: String, truncated: Boolean, attempt: Int = 1) =
        FleetRunHostEntity(
            runId = 0,
            serverId = serverId,
            attempt = attempt,
            serverName = serverName,
            status = status,
            note = note,
            output = output.takeLast(OUTPUT_CHARS),
            truncated = truncated || output.length > OUTPUT_CHARS,
        )
}

/**
 * Lets other apps (Tasker and similar) run one saved script on chosen hosts, when they present the
 * matching token. The token is shown once when the grant is made and never stored: only its
 * SHA-256 is. Deleting the grant revokes it. Backups carry it, restored with automation off.
 * [notify] is the token's [RunNotify] choice; each use is an [AutomationUseEntity].
 */
@Entity(tableName = "automation_grants", indices = [Index(value = ["tokenHash"], unique = true)])
data class AutomationGrantEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val scriptId: Int,
    // The hosts it may run on, as comma-separated server ids.
    val serverIds: String,
    // Lower-case hex SHA-256 of the token.
    val tokenHash: String,
    // Where it is used: "Tasker", or the name the user gave it.
    val label: String,
    val createdAt: Long,
    val lastUsedAt: Long? = null,
    val notify: String = RunNotify.FAILURES,
)

/**
 * One use of an automation token: when, and what came of it ([UseOutcome]). [detail] names the
 * hosts it ran on, why it failed, or why it was refused; [runKey] is the Fleet run it started,
 * when it got that far. The newest [AutomationDefaults.KEEP_USES] per token are kept, and go with it.
 */
@Entity(tableName = "automation_uses", indices = [Index(value = ["grantId", "at"])])
data class AutomationUseEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val grantId: Int,
    val at: Long,
    val outcome: String,
    val detail: String,
    val runKey: String? = null,
)

/**
 * One call an AI assistant made to the MCP server, so the user can see what was asked and what
 * came of it: the AI assistant token's use history. The newest
 * [com.jetsetslow.omniterm.data.mcp.McpSettings.KEEP_CALLS] are kept, and backups carry them (the
 * AI assistant log section). [outcome] is one of [UseOutcome]'s values; [detail] is the first line
 * of the answer, short; [runKey] is the Fleet run a run tool started.
 */
@Entity(tableName = "mcp_calls")
data class McpCallEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val at: Long,
    val client: String,
    val tool: String,
    val outcome: String,
    val detail: String,
    val runKey: String? = null,
)

/** What came of one use of a token: an automation token's ([AutomationUseEntity]) or the AI assistant's ([McpCallEntity]). */
object UseOutcome {
    const val OK = "ok"
    const val FAILED = "failed"
    /**
     * Turned away before anything ran: automation or the assistant off, a script on the danger
     * list, a value missing, a host not shared, a run not approved, or a bad token or origin.
     */
    const val REFUSED = "refused"
    /** Nothing ran and nothing failed: every host it names has auto refresh off (a schedule). */
    const val SKIPPED = "skipped"
    /**
     * A schedule run claimed and in progress, written to the schedule at claim so a run the
     * process does not survive still says it started; the finish overwrites it. Deliberately not
     * in [ALL]: a backup/restore maps it to FAILED, which is what a run nobody saw finish is.
     */
    const val RUNNING = "running"

    val ALL = setOf(OK, FAILED, REFUSED, SKIPPED)
}

/**
 * A tunnel the user set up once and picks per host. [config] is the tunnel's own configuration
 * (for WireGuard, the wg-quick file with its private key; for Tailscale, TailscaleSettings with its
 * auth key), encrypted at the repository boundary. [directWifi] is no longer used: up to
 * version 39 each tunnel had its own list of Wi-Fi networks, now one for all of them (TunnelNetworks),
 * and it is always empty. [nodeState] is what makes a Tailscale tunnel this
 * phone's node in its tailnet (its keys and sign-in), encrypted too; only the tunnel itself reads
 * it (AppRepository.tunnelNodeState), and it never leaves the phone, in a backup or otherwise.
 */
@Entity(tableName = "tunnels")
data class TunnelEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val kind: String = TunnelKinds.WIREGUARD,
    val config: String,
    val createdAt: Long = Clock.System.now().toEpochMilliseconds(),
    val directWifi: String = "",
    val nodeState: String = "",
) {
    /** Never [config] or [nodeState]: they hold private keys and tokens, and this may end up in a log. */
    override fun toString(): String = "TunnelEntity(id=$id, name=$name, kind=$kind)"
}

object TunnelKinds {
    const val WIREGUARD = "wireguard"
    /** Tailscale, or a Headscale server: the same kind with its own control server. */
    const val TAILSCALE = "tailscale"
    const val NEBULA = "nebula"
    const val CLOUDFLARE_ACCESS = "cloudflare-access"

    /** The kinds this version can run; a backup's tunnel of any other kind is not restored. */
    val ALL = setOf(WIREGUARD, TAILSCALE, NEBULA, CLOUDFLARE_ACCESS)
}

package com.jetsetslow.omniterm.data

import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import com.jetsetslow.omniterm.data.shares.ShareHostLinks
import com.jetsetslow.omniterm.data.tunnel.AccessHostInUse
import com.jetsetslow.omniterm.data.tunnel.CloudflareAccessSettings
import com.jetsetslow.omniterm.data.tunnel.TunnelAddress
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** What a grant restore added, and the labels of the tokens this phone already had (kept as they were). */
data class AutomationGrantRestoreResult(val added: Int, val dedupedLabels: List<String>)

/**
 * Decode a stored bookmark list ("sftp_bookmarks_<id>" / "share_bookmarks_<id>" setting). New
 * values are a JSON string array ([encodeBookmarkPaths]), so a path may itself contain "|||" —
 * the historical separator — without splitting into phantom bookmarks. A legacy value (paths
 * joined with "|||") still loads: anything that is not a parseable JSON array is read the old
 * way. Blank entries are dropped either way, as the legacy reader always did.
 */
internal fun decodeBookmarkPaths(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    val trimmed = raw.trim()
    if (trimmed.startsWith("[")) {
        val decoded = runCatching {
            val array = org.json.JSONArray(trimmed)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf { path -> path.isNotBlank() } }
        }.getOrNull()
        if (decoded != null) return decoded
    }
    return raw.split("|||").filter { it.isNotBlank() }
}

/** Encode [paths] for storage as a JSON string array — see [decodeBookmarkPaths]. */
internal fun encodeBookmarkPaths(paths: List<String>): String =
    org.json.JSONArray(paths.filter { it.isNotBlank() }).toString()

/**
 * Memoizes server-secret decrypts by ciphertext (round-2 N10). [AppRepository.serversFlow] emits
 * the whole table on every row change — telemetry rewrites status/health/latency constantly — and
 * re-decrypting every secret on every emission is O(rows) AES work per poll tick. The cache key
 * is the exact ciphertext, so a status-only emission decrypts nothing, a rotated secret decrypts
 * exactly its own field, and semantics (including the unreadable flag) are unchanged: the same
 * ciphertext always has the same plaintext under this phone's key. Bounded: the map is cleared
 * whole past [maxEntries] distinct ciphertexts rather than growing for the process's life.
 * [decrypt] is injectable so the counting regression test runs on the JVM.
 */
internal class ServerSecretDecryptCache(
    private val decrypt: (String?) -> String?,
    private val maxEntries: Int = 4096,
) {
    private val byCiphertext = HashMap<String, String?>()

    private fun decryptCached(ciphertext: String?): String? {
        if (ciphertext.isNullOrEmpty()) return decrypt(ciphertext)
        synchronized(byCiphertext) {
            if (byCiphertext.containsKey(ciphertext)) return byCiphertext[ciphertext]
            val plain = decrypt(ciphertext)
            if (byCiphertext.size >= maxEntries) byCiphertext.clear()
            byCiphertext[ciphertext] = plain
            return plain
        }
    }

    fun decryptServer(server: ServerEntity): ServerEntity {
        val authDecrypted = decryptCached(server.authPassword)
        return server.copy(
            authPassword = authDecrypted,
            sudoPassword = decryptCached(server.sudoPassword) ?: "",
            proxyPassword = decryptCached(server.proxyPassword) ?: "",
        ).apply {
            // A stored ciphertext that no longer decrypts reads blank like "no password":
            // flag it (like AppPinRead.Unreadable) so the editor can warn and retype instead
            // of presenting the host as password-less.
            authPasswordUnreadable = !server.authPassword.isNullOrEmpty() && authDecrypted == null
        }
    }
}

class AppRepository(private val db: AppDatabase) {
    suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction(block)

    // Server functions
    val serversFlow: Flow<List<ServerEntity>> =
        db.serverDao().getAllServersFlow().map { list -> list.map(::decryptServer) }.flowOn(Dispatchers.Default)
    suspend fun getAllServers(): List<ServerEntity> = db.serverDao().getAllServers().map(::decryptServer)
    suspend fun getServerById(id: Int): ServerEntity? = db.serverDao().getServerById(id)?.let(::decryptServer)
    suspend fun getServerByName(name: String): ServerEntity? = db.serverDao().getServerByName(name)?.let(::decryptServer)
    suspend fun findMatchingServer(candidate: ServerEntity): ServerEntity? {
        val profiles = getAllProfiles()
        val identity = serverIdentity(candidate, profiles) ?: return null
        return getAllServers().firstOrNull { it.id != candidate.id && serverIdentity(it, profiles) == identity }
    }

    suspend fun saveUniqueServer(server: ServerEntity, update: Boolean = false): Long = db.withTransaction {
        val servers = getAllServers()
        // The editor's name label says "unique": enforce it here, inside the saving transaction
        // (on adds and on renames alike), case-insensitively and excluding the host itself.
        val nameClash = servers.firstOrNull {
            it.id != server.id && it.name.trim().equals(server.name.trim(), ignoreCase = true)
        }
        require(nameClash == null) {
            "A host named \"${nameClash?.name}\" already exists. Existing server unchanged."
        }
        val profiles = getAllProfiles()
        val identity = serverIdentity(server, profiles)
        val existing = if (identity == null) null else servers.firstOrNull {
            it.id != server.id && serverIdentity(it, profiles) == identity
        }
        if (existing != null) {
            // An update that keeps the saved row's identity creates no new collision (rows
            // sharing an endpoint, e.g. a persistent-session twin, must stay editable).
            val savedIdentity = if (update) db.serverDao().getServerById(server.id)?.let { serverIdentity(it, profiles) } else null
            require(identity == savedIdentity) { duplicateServerMessage(existing.name) }
        }
        if (update) {
            updateServer(server)
            server.id.toLong()
        } else insertServer(server)
    }
    suspend fun insertServer(server: ServerEntity): Long =
        db.serverDao().insertServer(encryptServer(server, if (server.id > 0) db.serverDao().getServerById(server.id) else null))
    suspend fun updateServer(server: ServerEntity) =
        db.serverDao().updateServer(encryptServer(server, db.serverDao().getServerById(server.id)))

    /** The launch reset [startConnectionStateReset] started, or null when it started none. */
    @Volatile private var connectionStateReset: Job? = null

    /**
     * Starts the launch reset: every host offline, its health and sign-in unknown, until this
     * process checks it again. Each connection-state, health and sign-in write through this
     * repository waits for the reset first, so a probe or terminal that reports before the reset
     * has run can never have its result wiped by it. A reset that fails or is cancelled releases
     * the writes as well.
     */
    fun startConnectionStateReset(scope: CoroutineScope, context: CoroutineContext = Dispatchers.IO): Job =
        scope.launch(context) { db.serverDao().resetAllConnectionStates() }.also { connectionStateReset = it }

    private suspend inline fun <T> afterConnectionStateReset(write: () -> T): T {
        connectionStateReset?.join()
        return write()
    }

    suspend fun updateConnectionState(id: Int, status: String, health: Int, latency: Int) =
        afterConnectionStateReset { db.serverDao().updateConnectionState(id, status, health, latency) }
    suspend fun updateReachability(id: Int, status: String, latency: Int) =
        afterConnectionStateReset { db.serverDao().updateReachability(id, status, latency) }
    suspend fun updateHealthScore(id: Int, health: Int) =
        afterConnectionStateReset { db.serverDao().updateHealthScore(id, health) }
    suspend fun updateTmuxControlMode(id: Int, controlMode: Boolean?) = db.serverDao().updateTmuxControlMode(id, controlMode)
    suspend fun updateAutoRefresh(id: Int, on: Boolean) = db.serverDao().updateAutoRefresh(id, on)
    suspend fun updateAuthState(id: Int, authStatus: String, authError: String?) =
        afterConnectionStateReset { db.serverDao().updateAuthState(id, authStatus, authError) }
    suspend fun deleteServer(server: ServerEntity) = db.serverDao().deleteServer(server)
    /**
     * One kind of row stored for a host: how it is deleted, and how it is added to what the delete
     * dialogs list. Rows without a [count] are history, which the dialogs name without a number.
     */
    private class HostOwned(
        val delete: suspend (serverId: Int) -> Unit,
        val count: suspend HostDependentCounts.(serverIds: Set<Int>) -> HostDependentCounts = { this },
    )

    /** Everything a host owns. Both the deletion and the list shown before it walk this, so they cannot differ. */
    private val hostOwned = listOf(
        HostOwned({ db.metricHistoryDao().deleteForServer(it) }),
        HostOwned({ db.alertRuleDao().deleteForServer(it) }) { ids -> copy(alertRules = getAllRules().count { it.serverId in ids }) },
        HostOwned({ db.activeAlertDao().deleteForServer(it) }),
        HostOwned({ db.alertHistoryDao().deleteForServer(it) }),
        HostOwned({ db.portForwardDao().deleteForServer(it) }) { ids -> copy(tunnels = getAllPortForwards().count { it.serverId in ids }) },
        HostOwned({ db.stackRegistryDao().deleteForServer(it) }) { ids -> copy(composeStacks = ids.sumOf { getStacksForServer(it).size }) },
        HostOwned({ db.persistentSessionDao().deleteForServer(it) }) { ids ->
            copy(savedTmuxSessions = getPersistentSessions().count { it.serverId in ids })
        },
        HostOwned({ db.ansiblePlaybookDao().deleteForControlHost(it) }) { ids ->
            copy(ansiblePlaybooks = getAllAnsiblePlaybooks().count { it.controlHostId in ids })
        },
        HostOwned({ db.terraformConfigDao().deleteForControlHost(it) }) { ids ->
            copy(terraformConfigs = getAllTerraformConfigs().count { it.controlHostId in ids })
        },
        HostOwned({ db.appSettingDao().deleteSetting("sftp_bookmarks_$it") }) { ids ->
            copy(bookmarks = ids.sumOf { decodeBookmarkPaths(getSetting("sftp_bookmarks_$it")).size })
        },
    )

    suspend fun deleteServerAndDependents(serverId: Int) = db.withTransaction {
        detachJumpDependents(setOf(serverId))
        // Shares that use this host keep its address without a login, so they say so instead of connecting.
        ShareHostLinks.linkedTo(getAllNetworkShares(), setOf(serverId)).forEach { updateNetworkShare(ShareHostLinks.detached(it)) }
        // Devices and Proxmox servers that use it keep its last address and tunnel as their own.
        getAllSnmpDevices().filter { it.hostId == serverId }.forEach { insertSnmpDevice(it.copy(hostId = null)) }
        getAllProxmoxServers().filter { it.hostId == serverId }.forEach { insertProxmoxServer(it.copy(hostId = null)) }
        hostOwned.forEach { it.delete(serverId) }
        db.serverDao().deleteById(serverId)
    }

    /**
     * Hosts that jump through one of [removedIds] get a manual jump to that host's current address,
     * port, user and key alias ([JumpHostLinks.detached]) before it goes, so none is left with a link
     * to a host that no longer exists. The jump host's password is not copied. Callers run this inside their delete transaction.
     */
    private suspend fun detachJumpDependents(removedIds: Set<Int>) {
        if (removedIds.isEmpty()) return
        val all = getAllServers()
        val dependents = JumpHostLinks.dependentsOf(all, removedIds)
        if (dependents.isEmpty()) return
        val profiles = getAllProfiles()
        dependents.forEach { dependent ->
            val target = all.firstOrNull { it.id == dependent.jumpHostId }
            val manual = JumpHostLinks.detached(dependent, target, profiles)
            db.serverDao().detachJumpHost(manual.id, manual.proxyHost, manual.proxyPort, manual.proxyUser, manual.proxyKeyAlias)
        }
    }

    /** Links [id] to jump host [jumpHostId] alone (a restore links its hosts once all are in). */
    suspend fun linkJumpHost(id: Int, jumpHostId: Int) = db.serverDao().linkJumpHost(id, jumpHostId)

    /** What [deleteServerAndDependents] takes with [serverIds], counted for the delete dialog. */
    suspend fun dependentCounts(serverIds: Set<Int>): HostDependentCounts = hostOwned.fold(
        HostDependentCounts(
            jumpDependentNames = JumpHostLinks.dependentsOf(getAllServers(), serverIds).map { it.name },
            linkedShareNames = ShareHostLinks.linkedTo(getAllNetworkShares(), serverIds).map { it.name },
            linkedDeviceNames = db.snmpDeviceDao().getAllSnmpDevices().filter { it.hostId in serverIds }.map { it.name } +
                db.proxmoxServerDao().getAll().filter { it.hostId in serverIds }.map { it.name },
        ),
    ) { counts, owned -> owned.count(counts, serverIds) }

    // Metric functions
    fun getMetricsForServerFlow(serverId: Int): Flow<List<MetricHistoryEntity>> = db.metricHistoryDao().getMetricsForServerFlow(serverId)
    suspend fun getMetricsForServer(serverId: Int): List<MetricHistoryEntity> = db.metricHistoryDao().getMetricsForServer(serverId)
    suspend fun getMetricsSince(serverId: Int, since: Long): List<MetricHistoryEntity> = db.metricHistoryDao().getMetricsSince(serverId, since)
    suspend fun latestMetric(serverId: Int): MetricHistoryEntity? = db.metricHistoryDao().latestForServer(serverId)
    suspend fun insertMetric(metric: MetricHistoryEntity) = db.metricHistoryDao().insertMetric(metric)
    /**
     * Stores [metrics] for hosts that still exist. The existence check shares the insert's
     * transaction, so a batch taken before a host's delete and stored after it commits never
     * lands as orphan rows for that host.
     */
    suspend fun insertMetrics(metrics: List<MetricHistoryEntity>) = db.withTransaction {
        val live = metrics.map { it.serverId }.distinct().filter { db.serverDao().getServerById(it) != null }.toSet()
        db.metricHistoryDao().insertMetrics(metrics.filter { it.serverId in live })
    }
    suspend fun hourlyMetricsSince(serverId: Int, since: Long): List<HourlyMetricRow> = db.metricHistoryDao().hourlySince(serverId, since)
    suspend fun hasMetricsBefore(cutoff: Long): Boolean = db.metricHistoryDao().hasMetricsBefore(cutoff)
    suspend fun hasAlertHistoryBeyond(limitPerServer: Int): Boolean = db.alertHistoryDao().hasMoreThanPerServer(limitPerServer)
    suspend fun pruneMetrics(cutoff: Long) = db.metricHistoryDao().pruneMetrics(cutoff)

    // SSH Key functions
    val keysFlow: Flow<List<SshKeyEntity>> =
        db.sshKeyDao().getAllKeysFlow().map { list -> list.map(::decryptKey) }.flowOn(Dispatchers.Default)
    suspend fun getAllKeys(): List<SshKeyEntity> = db.sshKeyDao().getAllKeys().map(::decryptKey)
    /** The one key named [alias], decrypted; null when no key has that alias. */
    suspend fun getKeyByAlias(alias: String): SshKeyEntity? = db.sshKeyDao().getByAlias(alias)?.let(::decryptKey)
    suspend fun insertKey(key: SshKeyEntity) =
        db.sshKeyDao().insertKey(encryptKey(key, if (key.id > 0) db.sshKeyDao().getById(key.id)?.privateKey else null))
    /**
     * Deletes [key] unless something still uses it ([ResourceUsage]), and returns those users:
     * empty means it was deleted. Every caller, the UI, restore and tests, goes through this check.
     */
    suspend fun deleteKey(key: SshKeyEntity): List<ResourceUser> = deleteUnlessUsed(SharedResource.Key(key.alias)) {
        db.sshKeyDao().deleteKey(key)
    }

    // Credential Profile functions
    val profilesFlow: Flow<List<CredentialProfileEntity>> =
        db.credentialProfileDao().getAllProfilesFlow().map { list -> list.map(::decryptProfile) }.flowOn(Dispatchers.Default)
    suspend fun getAllProfiles(): List<CredentialProfileEntity> = db.credentialProfileDao().getAllProfiles().map(::decryptProfile)
    suspend fun insertProfile(profile: CredentialProfileEntity): Long = db.withTransaction {
        if (profile.id > 0) {
            // Identity fields are plaintext; do not decrypt unrelated secrets for this check.
            val conflicts = profileServerConflicts(
                db.serverDao().getAllServers(), db.credentialProfileDao().getAllProfiles(), profile,
            )
            if (conflicts.isNotEmpty()) throw ProfileServerConflictException(conflicts)
        }
        val existing = if (profile.id > 0) db.credentialProfileDao().getProfileById(profile.id) else null
        db.credentialProfileDao().insertProfile(encryptProfile(profile, existing))
    }
    /** Deletes [profile] unless a host or share still uses it, and returns those users: empty means deleted. */
    suspend fun deleteProfile(profile: CredentialProfileEntity): List<ResourceUser> =
        deleteUnlessUsed(SharedResource.Profile(profile.id)) { db.credentialProfileDao().deleteProfile(profile) }
    suspend fun getCredentialProfileById(id: Int): CredentialProfileEntity? = db.credentialProfileDao().getProfileById(id)?.let(::decryptProfile)

    // Alert Rule functions
    val rulesFlow: Flow<List<AlertRuleEntity>> =
        db.alertRuleDao().getAllRulesFlow().map { list -> list.map(::decryptRule) }.flowOn(Dispatchers.Default)
    suspend fun getAllRules(): List<AlertRuleEntity> = db.alertRuleDao().getAllRules().map(::decryptRule)
    suspend fun getRulesForServer(serverId: Int): List<AlertRuleEntity> = db.alertRuleDao().getRulesForServer(serverId).map(::decryptRule)
    suspend fun insertRule(rule: AlertRuleEntity) = db.alertRuleDao().insertRule(encryptRule(rule))
    suspend fun deleteRule(rule: AlertRuleEntity) = db.alertRuleDao().deleteRule(rule)

    // Active Alert functions
    val activeAlertsFlow: Flow<List<ActiveAlertEntity>> = db.activeAlertDao().getActiveAlertsFlow()
    suspend fun getActiveAlerts(): List<ActiveAlertEntity> = db.activeAlertDao().getActiveAlerts()
    suspend fun insertAlert(alert: ActiveAlertEntity) = db.activeAlertDao().insertAlert(alert)
    suspend fun deleteAlert(id: Int) = db.activeAlertDao().deleteAlert(id)
    suspend fun setAcknowledged(id: Int, ack: Boolean) = db.activeAlertDao().setAcknowledged(id, ack)
    suspend fun acknowledgeAll() = db.activeAlertDao().acknowledgeAll()
    suspend fun muteAlert(id: Int, mutedUntil: Long) = db.activeAlertDao().muteAlert(id, mutedUntil)
    suspend fun updateAlertCurrentValue(id: Int, currentValue: Float) =
        db.activeAlertDao().updateCurrentValue(id, currentValue)
    suspend fun setAlertRunbookRunKey(id: Int, runKey: String) = db.activeAlertDao().setRunbookRunKey(id, runKey)
    suspend fun pauseAlertsOf(serverId: Int, now: Long) = db.activeAlertDao().pauseForServer(serverId, now)
    suspend fun resumeAlert(id: Int, now: Long) = db.activeAlertDao().resume(id, now)

    // Alert History functions
    val alertHistoryFlow: Flow<List<AlertHistoryEntity>> = db.alertHistoryDao().getAlertHistoryFlow()
    suspend fun getAlertHistory(): List<AlertHistoryEntity> = db.alertHistoryDao().getAlertHistory()
    suspend fun insertAlertHistory(history: AlertHistoryEntity) = db.alertHistoryDao().insertHistory(history)
    suspend fun pruneAlertHistoryForServer(serverId: Int, limit: Int) =
        db.alertHistoryDao().pruneHistoryForServer(serverId, limit.coerceIn(10, 100))
    suspend fun pruneAlertHistoryPerServer(limit: Int) =
        db.alertHistoryDao().pruneHistoryPerServer(limit.coerceIn(10, 100))
    suspend fun clearAlertHistory() = db.alertHistoryDao().clearHistory()

    // Quick Script functions
    val scriptsFlow: Flow<List<QuickScriptEntity>> = db.quickScriptDao().getAllScriptsFlow()
    suspend fun getAllScripts(): List<QuickScriptEntity> = db.quickScriptDao().getAllScripts()

    val mcpCallsFlow: Flow<List<McpCallEntity>> = db.mcpCallDao().callsFlow()
    suspend fun recordMcpCall(call: McpCallEntity, keep: Int = com.jetsetslow.omniterm.data.mcp.McpSettings.KEEP_CALLS) = db.withTransaction {
        db.mcpCallDao().insert(call)
        db.mcpCallDao().prune(keep)
    }
    suspend fun clearMcpCalls() = db.mcpCallDao().clear()

    // Tunnels. Screens get them without their configuration, which holds the private key; only a
    // connection being dialled ([getTunnel]), the tunnel editor and a backup read it. A Tailscale
    // tunnel's node state is read by the tunnel alone ([tunnelNodeState]): nothing else gets it.
    val tunnelsFlow: Flow<List<TunnelEntity>> =
        db.tunnelDao().tunnelsFlow().map { list -> list.map { it.copy(config = "", nodeState = "") } }
    /** Each Cloudflare Access tunnel's hostnames, by id, for the host and share forms: never its token. */
    val accessHostnamesFlow: Flow<Map<Int, List<String>>> = db.tunnelDao().tunnelsFlow().map { list ->
        list.filter { TunnelRules.sshOnly(it.kind) }
            .associate { it.id to CloudflareAccessSettings.parse(decryptTunnel(it).config)?.hostnames.orEmpty() }
    }.flowOn(Dispatchers.IO)
    suspend fun getTunnel(id: Int): TunnelEntity? = db.tunnelDao().get(id)?.let(::decryptTunnel)
    suspend fun getAllTunnels(): List<TunnelEntity> = db.tunnelDao().getAll().map(::decryptTunnel)
    /** The home Wi-Fi list ([TunnelNetworks]) as stored; "" when it names none. */
    val homeWifiFlow: Flow<String> =
        db.appSettingDao().valueFlow(TunnelNetworks.HOME_WIFI_SETTING).map { it.orEmpty() }.distinctUntilChanged()
    suspend fun homeWifi(): String = db.appSettingDao().getSetting(TunnelNetworks.HOME_WIFI_SETTING)?.value.orEmpty()
    /** [homeWifi] for a host that goes through tunnel [id], read on every dial; null when that tunnel no longer exists. */
    suspend fun homeWifiFor(id: Int): String? = db.tunnelDao().settingForTunnel(id, TunnelNetworks.HOME_WIFI_SETTING)
    /** Makes the home Wi-Fi list what [change] makes of the one stored now; returns both, as stored. */
    suspend fun changeHomeWifi(change: (List<String>) -> List<String>): HomeWifiChange = db.withTransaction {
        val before = homeWifi()
        val after = TunnelNetworks.stored(change(TunnelNetworks.names(before)))
        if (after != before) insertSetting(TunnelNetworks.HOME_WIFI_SETTING, after)
        HomeWifiChange(before, after)
    }
    /** Adds [tunnel], always as a new node: a node state given with it is not kept. */
    suspend fun insertTunnel(tunnel: TunnelEntity): Int =
        db.tunnelDao().insert(encryptTunnel(tunnel.copy(nodeState = "", directWifi = ""))).toInt()
    /**
     * Renames [id], and replaces its configuration when [config] is given. [newNode] forgets its
     * node state, so it signs in again as a new device.
     */
    suspend fun updateTunnel(id: Int, name: String, config: String?, newNode: Boolean = false) = db.withTransaction {
        val stored = db.tunnelDao().get(id) ?: return@withTransaction
        db.tunnelDao().update(
            stored.copy(
                name = name,
                config = config?.let { encryptTunnel(stored.copy(config = it)).config } ?: stored.config,
                nodeState = if (newNode) "" else stored.nodeState,
            ),
        )
    }
    /**
     * [updateTunnel] for a Cloudflare Access tunnel: each host and share through it keeps the Access
     * application it uses when hostnames were added or retyped ([renames], [TunnelRules.rehomed]).
     * A host uses the one its connection starts at: a typed proxy or jump host is renamed with it, a
     * linked jump host on this tunnel moves on its own row, for every host behind it. Nothing is
     * saved when a hostname still in use was removed, or retyped where a linked jump host that is not
     * on this tunnel has it as its own address: returns which, with who uses it.
     */
    suspend fun updateAccessTunnel(
        id: Int, name: String, settings: CloudflareAccessSettings, renames: Map<String, String>,
    ): Map<String, List<String>> = db.withTransaction {
        val before = getTunnel(id)?.let { CloudflareAccessSettings.parse(it.config) }?.hostnames.orEmpty()
        val after = CloudflareAccessSettings.cleanHostnames(settings.hostnames)
        val inUse = linkedMapOf<String, MutableList<String>>()
        val moves = mutableListOf<suspend () -> Unit>()
        val dao = db.tunnelDao()
        // [set] is null where no saved field of this tunnel's holds the name, so nothing can follow a rename.
        fun rehome(user: String, address: TunnelAddress, set: (suspend (String) -> Unit)?) = try {
            TunnelRules.rehomed(before, after, renames, address.own, address.through)?.let { now ->
                val follow = set ?: throw AccessHostInUse(TunnelRules.hostname(address.own))
                moves += { follow(now) }
            }
        } catch (e: AccessHostInUse) {
            inUse.getOrPut(e.hostname) { mutableListOf() } += user
        }
        fun tunnelHostOf(server: Int): suspend (String) -> Unit = { dao.setServerTunnelHost(server, it) }
        fun proxyHostOf(server: Int): suspend (String) -> Unit = { dao.setServerProxyHost(server, it) }
        for (host in dao.serversThrough(id)) {
            val linked = host.jumpHostId?.takeIf { host.proxyType == "ssh" }
            // Its linked jump host is gone: it connects nowhere until it is edited, so it uses no hostname.
            if (linked != null && host.jumpAddress == null) continue
            val jump = linked?.let { TunnelRules.linkedJumpAddress(id, host.jumpAddress.orEmpty(), host.jumpTunnelId, host.jumpTunnelHost.orEmpty()) }
            val start = TunnelRules.firstHop(host.proxyType, host.proxyHost, host.address, host.tunnelHost, jump)
            val follow: (suspend (String) -> Unit)? = when {
                !start.viaHop -> tunnelHostOf(host.id)
                linked == null -> proxyHostOf(host.id)
                host.jumpTunnelId == id -> tunnelHostOf(linked)
                else -> null
            }
            rehome(host.name, start.address, follow)
        }
        dao.sharesThrough(id).forEach { share -> rehome(share.name, TunnelAddress(share.address, share.tunnelHost)) { dao.setShareTunnelHost(share.id, it) } }
        if (inUse.isEmpty()) {
            updateTunnel(id, name, settings.toConfig())
            moves.forEach { it() }
        }
        inUse
    }
    /** Tunnel [id]'s node state (a Tailscale node's keys and sign-in), or "" for none. */
    suspend fun tunnelNodeState(id: Int): String = db.tunnelDao().nodeState(id)?.let(SecretStore::decrypt).orEmpty()
    /** Keeps [state] as tunnel [id]'s node state, encrypted; "" forgets it. */
    suspend fun saveTunnelNodeState(id: Int, state: String) = db.tunnelDao().setNodeState(
        id, requireNotNull(SecretStore.encrypt(state)) { "The tunnel's state could not be encrypted on this phone." },
    )
    /**
     * Deletes [id] unless something still goes through it ([ResourceUsage]), and returns those users. One whose tunnel is selected never goes direct, so the user picks another
     * tunnel or None for it first.
     */
    suspend fun deleteTunnel(id: Int): List<ResourceUser> = deleteUnlessUsed(SharedResource.Tunnel(id)) { db.tunnelDao().delete(id) }

    /**
     * Who uses [resource] now ([ResourceUsage.usageOf]), read from the rows as stored: only
     * plaintext reference columns are looked at, so no secret is decrypted for it.
     */
    suspend fun usageOf(resource: SharedResource): List<ResourceUser> = ResourceUsage.usageOf(resource, usageRows())

    /** The rows [usageOf] reads, as a snapshot a screen can count many resources against. */
    val usageRowsFlow: Flow<UsageRows> = combine(
        combine(
            db.serverDao().getAllServersFlow(),
            db.credentialProfileDao().getAllProfilesFlow(),
            db.networkShareDao().getAllNetworkSharesFlow(),
            db.snmpDeviceDao().getAllSnmpDevicesFlow(),
            db.proxmoxServerDao().getAllFlow(),
        ) { servers, profiles, shares, snmp, proxmox -> UsageRows(servers, profiles, shares, snmp, proxmox) },
        db.kubeClusterDao().getAllKubeClustersFlow(),
        db.telnetHostDao().getAllTelnetHostsFlow(),
    ) { rows, kube, telnet -> rows.copy(kubeClusters = kube, telnetHosts = telnet).referencesOnly() }
        .flowOn(Dispatchers.Default)

    private suspend fun usageRows() = UsageRows(
        servers = db.serverDao().getAllServers(),
        profiles = db.credentialProfileDao().getAllProfiles(),
        shares = db.networkShareDao().getAllNetworkShares(),
        snmpDevices = db.snmpDeviceDao().getAllSnmpDevices(),
        proxmoxServers = db.proxmoxServerDao().getAll(),
        kubeClusters = db.kubeClusterDao().getAllKubeClusters(),
        telnetHosts = db.telnetHostDao().getAllTelnetHosts(),
    )

    /** Runs [delete] in one transaction with the check, so nothing can start using [resource] in between. */
    private suspend fun deleteUnlessUsed(resource: SharedResource, delete: suspend () -> Unit): List<ResourceUser> = db.withTransaction {
        val blockers = ResourceUsage.blockers(resource, usageRows())
        if (blockers.isEmpty()) delete()
        blockers
    }
    private fun encryptTunnel(tunnel: TunnelEntity) = tunnel.copy(
        config = requireNotNull(SecretStore.encrypt(tunnel.config)) { "The tunnel could not be encrypted on this phone." },
    )
    private fun decryptTunnel(tunnel: TunnelEntity) = tunnel.copy(config = SecretStore.decrypt(tunnel.config).orEmpty(), nodeState = "")
    // Ansible playbooks and Terraform configs (Fleet > Playbooks / Terraform).
    val ansiblePlaybooksFlow: Flow<List<AnsiblePlaybookEntity>> = db.ansiblePlaybookDao().getAllFlow()
    suspend fun getAllAnsiblePlaybooks(): List<AnsiblePlaybookEntity> = db.ansiblePlaybookDao().getAll()
    suspend fun getAnsiblePlaybook(id: Int): AnsiblePlaybookEntity? = db.ansiblePlaybookDao().getById(id)
    suspend fun insertAnsiblePlaybook(playbook: AnsiblePlaybookEntity): Long = db.ansiblePlaybookDao().insert(playbook)
    suspend fun deleteAnsiblePlaybook(playbook: AnsiblePlaybookEntity) = db.ansiblePlaybookDao().delete(playbook)

    val terraformConfigsFlow: Flow<List<TerraformConfigEntity>> = db.terraformConfigDao().getAllFlow()
    suspend fun getAllTerraformConfigs(): List<TerraformConfigEntity> = db.terraformConfigDao().getAll()
    suspend fun getTerraformConfig(id: Int): TerraformConfigEntity? = db.terraformConfigDao().getById(id)
    suspend fun insertTerraformConfig(config: TerraformConfigEntity): Long = db.terraformConfigDao().insert(config)
    suspend fun deleteTerraformConfig(config: TerraformConfigEntity) = db.terraformConfigDao().delete(config)

    suspend fun insertScript(script: QuickScriptEntity) = db.quickScriptDao().insertScript(script)
    /**
     * Deletes [script] and takes it off every rule that offered it as a runbook. Script Check
     * rules that ran it go with it (with their open incidents): left behind, they would only
     * ever report "unknown" for a script that no longer exists. Fleet schedules that ran it
     * are switched off instead of deleted, keeping the row so its script-gone state explains
     * itself; left on, each would re-fire its refusal notification at every run time. */
    suspend fun deleteScript(script: QuickScriptEntity) = deleteScriptCascade(script, deleteGrants = true)

    /**
     * [deleteScript] without taking the script's automation grants: the preset toggles' OFF
     * removes the row (and its script-check rules and runbook offers, and switches its schedules
     * off) but keeps the tokens, dormant, so turning the presets back on — which re-seeds the
     * script, under its old id where that is free — makes them work again instead of the toggle
     * cycle having revoked every token a built-in script ever had.
     */
    suspend fun deleteScriptKeepingGrants(script: QuickScriptEntity) = deleteScriptCascade(script, deleteGrants = false)

    private suspend fun deleteScriptCascade(script: QuickScriptEntity, deleteGrants: Boolean) = db.withTransaction {
        val doomedRules = db.alertRuleDao().getAllRules()
            .filter { it.metricName == HostChecks.SCRIPT_CHECK && ScriptChecks.scriptId(it) == script.id }
        val doomedRuleIds = doomedRules.map { it.id }.toSet()
        db.activeAlertDao().getActiveAlerts()
            .filter { it.ruleId in doomedRuleIds }
            .forEach { db.activeAlertDao().deleteAlert(it.id) }
        doomedRules.forEach { db.alertRuleDao().deleteRule(it) }
        db.fleetScheduleDao().all()
            .filter { it.scriptId == script.id }
            .forEach {
                db.fleetScheduleDao().setEnabled(it.id, false)
                db.fleetScheduleDao().setNextRun(it.id, null)
            }
        db.quickScriptDao().deleteScript(script)
        db.alertRuleDao().clearRunbook(script.id)
        if (deleteGrants) {
            // A grant for a deleted script could never run; it goes with it, and so does its history.
            db.automationUseDao().deleteForScript(script.id)
            db.automationGrantDao().deleteForScript(script.id)
        }
    }

    // Automation grants
    val automationGrantsFlow: Flow<List<AutomationGrantEntity>> = db.automationGrantDao().grantsFlow()
    suspend fun automationGrantByTokenHash(tokenHash: String): AutomationGrantEntity? = db.automationGrantDao().byTokenHash(tokenHash)
    suspend fun automationGrantById(id: Int): AutomationGrantEntity? = db.automationGrantDao().byId(id)
    suspend fun insertAutomationGrant(grant: AutomationGrantEntity): Int = db.automationGrantDao().insert(grant).toInt()
    /** Revokes grant [id]; its use history goes with it. */
    suspend fun deleteAutomationGrant(id: Int) = db.withTransaction {
        db.automationUseDao().deleteForGrant(id)
        db.automationGrantDao().delete(id)
    }
    suspend fun markAutomationGrantUsed(id: Int, at: Long) = db.automationGrantDao().markUsed(id, at)
    /** Points grant [id] at script [scriptId] (see the DAO); the token itself is unchanged. */
    suspend fun setAutomationGrantScript(id: Int, scriptId: Int) = db.automationGrantDao().setScriptId(id, scriptId)
    suspend fun setAutomationGrantNotify(id: Int, notify: String) = db.automationGrantDao().setNotify(id, RunNotify.of(notify))
    /**
     * Retargets grant [id] (its hosts and name) without revoking it: the token itself and the
     * script it runs are unchanged, only the DAO's scope columns move.
     *
     * The stored grant is re-read inside this transaction, never trusted from a dialog that
     * opened earlier, so a concurrent edit between dialog and save cannot smuggle a widening
     * past the re-authentication check. Widening means [serverIds] names a host the stored
     * grant does not already have; a label change plays no part, so narrowing, an equal host
     * set and a label-only change are not widening. A fresh save
     * ([authenticatedForStoredServerIds] null) applies a non-widening change at once and
     * answers [AutomationGrantScopeSave.NeedsReauthentication] for a widening one without
     * writing. An authenticated save applies only while the stored hosts are still the ones
     * the prompt was staged against, and otherwise answers
     * [AutomationGrantScopeSave.ChangedSinceAuthentication] without writing.
     */
    suspend fun saveAutomationGrantScope(
        id: Int,
        serverIds: List<Int>,
        label: String,
        authenticatedForStoredServerIds: Collection<Int>? = null,
    ): AutomationGrantScopeSave = db.withTransaction {
        val dao = db.automationGrantDao()
        val stored = dao.byId(id) ?: return@withTransaction AutomationGrantScopeSave.Missing
        val storedServerIds = Automation.parseServerIds(stored.serverIds)
        if (authenticatedForStoredServerIds != null) {
            if (storedServerIds.toSet() != authenticatedForStoredServerIds.toSet()) {
                return@withTransaction AutomationGrantScopeSave.ChangedSinceAuthentication
            }
        } else if (automationGrantScopeWidens(storedServerIds, serverIds)) {
            return@withTransaction AutomationGrantScopeSave.NeedsReauthentication(storedServerIds)
        }
        dao.updateScope(id, Automation.joinServerIds(serverIds), label.trim())
        AutomationGrantScopeSave.Applied
    }
    suspend fun getAutomationGrants(): List<AutomationGrantEntity> = db.automationGrantDao().all()

    fun automationUsesFlow(grantId: Int): Flow<List<AutomationUseEntity>> = db.automationUseDao().usesFlow(grantId)

    // Fleet's saved target sets. A host deleted since a set was saved is dropped when it is used.
    val fleetTargetSetsFlow: Flow<List<FleetTargetSetEntity>> get() = db.fleetTargetSetDao().setsFlow()

    suspend fun fleetTargetSets(): List<FleetTargetSetEntity> = db.fleetTargetSetDao().all()

    /** Saves [set], replacing a set with the same name (whatever its case), and returns its id. */
    suspend fun saveFleetTargetSet(set: FleetTargetSetEntity): Int = db.withTransaction {
        val same = db.fleetTargetSetDao().byName(set.name)
        db.fleetTargetSetDao().upsert(set.copy(id = same?.id ?: set.id)).toInt()
    }

    suspend fun deleteFleetTargetSet(id: Int) = db.fleetTargetSetDao().delete(id)

    val fleetSchedulesFlow: Flow<List<FleetScheduleEntity>> get() = db.fleetScheduleDao().schedulesFlow()
    suspend fun fleetSchedules(): List<FleetScheduleEntity> = db.fleetScheduleDao().all()
    suspend fun fleetSchedule(id: Int): FleetScheduleEntity? = db.fleetScheduleDao().byId(id)

    /** Saves [schedule], new or edited, and returns its id. */
    suspend fun saveFleetSchedule(schedule: FleetScheduleEntity): Int = db.fleetScheduleDao().upsert(schedule).toInt()
    suspend fun setFleetScheduleNextRun(id: Int, nextRunAt: Long?) = db.fleetScheduleDao().setNextRun(id, nextRunAt)
    suspend fun setFleetScheduleEnabled(id: Int, enabled: Boolean) = db.fleetScheduleDao().setEnabled(id, enabled)
    suspend fun recordFleetScheduleRun(id: Int, at: Long, outcome: String, detail: String, runKey: String?) =
        db.fleetScheduleDao().recordRun(id, at, outcome, detail.take(Automation.USE_DETAIL_CHARS), runKey)

    /** [recordFleetScheduleRun] only over the RUNNING marker of [expectedRunKey]'s run; rows updated. */
    suspend fun recordFleetScheduleRunIfRunning(id: Int, at: Long, outcome: String, detail: String, runKey: String?, expectedRunKey: String?): Int =
        db.fleetScheduleDao().recordRunIfRunning(id, at, outcome, detail.take(Automation.USE_DETAIL_CHARS), runKey, expectedRunKey)

    /** [recordFleetScheduleRun] only while no live RUNNING marker stands; rows updated. */
    suspend fun recordFleetScheduleRunIfNotRunning(id: Int, at: Long, outcome: String, detail: String, runKey: String?): Int =
        db.fleetScheduleDao().recordRunIfNotRunning(id, at, outcome, detail.take(Automation.USE_DETAIL_CHARS), runKey)

    suspend fun deleteFleetSchedule(id: Int) = db.fleetScheduleDao().delete(id)

    /** Adds [use] to its token's history, keeping the newest [keep]; returns the new row id. */
    suspend fun recordAutomationUse(use: AutomationUseEntity, keep: Int = Automation.KEEP_USES): Long = db.withTransaction {
        val id = db.automationUseDao().insert(use.copy(detail = use.detail.take(Automation.USE_DETAIL_CHARS)))
        db.automationUseDao().prune(use.grantId, keep)
        id
    }

    /** Finishes the RUNNING use [id] in place (see the DAO); rows updated. */
    suspend fun finishAutomationUseIfRunning(id: Long, outcome: String, detail: String, runKey: String?): Int =
        db.automationUseDao().finishRunningUse(id, outcome, detail.take(Automation.USE_DETAIL_CHARS), runKey)

    /** Ends RUNNING uses older than [before] (a dead process's unfinished runs); rows updated. */
    suspend fun finishStaleRunningAutomationUses(before: Long, outcome: String, detail: String): Int =
        db.automationUseDao().finishStaleRunningUses(before, outcome, detail.take(Automation.USE_DETAIL_CHARS))

    /** Every token's uses, by grant id, for a backup. */
    suspend fun automationUsesForBackup(): Map<Int, List<AutomationUseEntity>> = db.automationUseDao().all().groupBy { it.grantId }

    /**
     * Adds the grants whose token this phone does not know yet, and each grant's uses this phone
     * has not logged (a token it knows keeps its own notification choice). Returns how many grants
     * were added, and the labels of the ones this phone already had, whose stored scope is kept.
     */
    suspend fun restoreAutomationGrants(
        grants: List<Pair<AutomationGrantEntity, List<AutomationUseEntity>>>,
        keepUses: Int = Automation.KEEP_USES,
    ): AutomationGrantRestoreResult = db.withTransaction {
        val dao = db.automationGrantDao()
        val uses = db.automationUseDao()
        var added = 0
        val dedupedLabels = mutableListOf<String>()
        for ((grant, used) in grants) {
            val existingId = dao.byTokenHash(grant.tokenHash)?.id
            val id = existingId ?: dao.insert(grant.copy(id = 0)).toInt().also { added++ }
            if (existingId != null) dedupedLabels += grant.label.ifBlank { "unnamed token" }
            val logged = uses.usesOf(id).mapTo(mutableSetOf()) { it.copy(id = 0) }
            used.map { it.copy(id = 0, grantId = id) }.filter(logged::add).forEach { uses.insert(it) }
            uses.prune(id, keepUses)
        }
        AutomationGrantRestoreResult(added, dedupedLabels)
    }

    // Fleet run history
    val fleetRunsFlow: Flow<List<FleetRunSummary>> = db.fleetRunDao().summariesFlow()
    suspend fun fleetRunHosts(runId: Int): List<FleetRunHostEntity> = db.fleetRunDao().hostsFor(runId)
    fun fleetRunHostsFlow(runId: Int): Flow<List<FleetRunHostEntity>> = db.fleetRunDao().hostsFlow(runId)
    suspend fun fleetRunByKey(runKey: String): FleetRunEntity? = db.fleetRunDao().byKey(runKey)

    /**
     * Ends, with [note], the hosts of live runs ([FleetRunHistory.LIVE_SOURCES]) still "running"
     * [FleetRunHistory.STALE_RUNNING_MS] after their run started: Android ended the process
     * running them, so nothing else ever will. Returns how many hosts it ended.
     */
    suspend fun endStaleLiveRuns(now: Long, note: String): Int =
        db.fleetRunDao().endStaleHosts(
            before = now - FleetRunHistory.STALE_RUNNING_MS,
            sources = FleetRunHistory.LIVE_SOURCES,
            status = "Failure",
            note = note,
        )

    /**
     * Saves [run] with [hosts], updating an earlier save of the same run (same runKey): its row,
     * and the hosts given. A host left out keeps what was saved for it, so a retry, which takes
     * over the failed hosts' cards, leaves their first results in the run they failed in. Then
     * drops the runs past the newest [keep].
     */
    suspend fun recordFleetRun(run: FleetRunEntity, hosts: List<FleetRunHostEntity>, keep: Int = FleetRunHistory.KEEP_RUNS) =
        db.withTransaction {
            val dao = db.fleetRunDao()
            val earlier = dao.byKey(run.runKey)
            val id = dao.insertRun(run.copy(id = earlier?.id ?: 0, startedAt = earlier?.startedAt ?: run.startedAt)).toInt()
            dao.insertHosts(hosts.map { it.copy(runId = id) })
            for (old in dao.idsBeyond(keep)) {
                dao.deleteHostsOf(old)
                dao.deleteRunRow(old)
            }
        }

    suspend fun deleteFleetRun(runId: Int) = db.withTransaction {
        db.fleetRunDao().deleteHostsOf(runId)
        db.fleetRunDao().deleteRunRow(runId)
    }

    /**
     * Clears the run history, but keeps runs still going: their runner saves them again as each
     * host finishes, so deleting them only brought them back.
     */
    suspend fun clearFleetRuns() = db.withTransaction {
        val dao = db.fleetRunDao()
        val running = dao.runningRunIds()
        dao.clearHostsExcept(running)
        dao.clearRunsExcept(running)
    }

    // History and device state a backup carries. A restore adds only what this phone does not have
    // yet, so restoring one backup twice changes nothing the second time.

    suspend fun fleetRunsForBackup(): List<Pair<FleetRunEntity, List<FleetRunHostEntity>>> {
        val hosts = db.fleetRunDao().allHosts().groupBy { it.runId }
        return db.fleetRunDao().allRuns().map { it to hosts[it.id].orEmpty() }
    }

    /**
     * Adds the runs this phone has not saved (by runKey), then keeps the newest [keep] as a run
     * does. Returns how many restored runs are kept.
     */
    suspend fun restoreFleetRuns(
        runs: List<Pair<FleetRunEntity, List<FleetRunHostEntity>>>,
        keep: Int = FleetRunHistory.KEEP_RUNS,
    ): Int = db.withTransaction {
        val dao = db.fleetRunDao()
        val added = mutableSetOf<Int>()
        for ((run, hosts) in runs) {
            if (dao.byKey(run.runKey) != null) continue
            val id = dao.insertRun(run.copy(id = 0)).toInt()
            dao.insertHosts(hosts.map { it.copy(runId = id) })
            added += id
        }
        for (old in dao.idsBeyond(keep)) {
            dao.deleteHostsOf(old)
            dao.deleteRunRow(old)
            added -= old
        }
        added.size
    }

    suspend fun metricHistoryForBackup(stepMs: Long): List<MetricHistoryEntity> = db.metricHistoryDao().averagedHistory(stepMs)
    suspend fun metricHistoryPointsForBackup(stepMs: Long): Int = db.metricHistoryDao().averagedHistorySize(stepMs)

    /**
     * Adds a host's restored history except where this phone has its own: between its first and
     * last sample the phone's points stay, and the backup fills in before and after them.
     */
    suspend fun restoreMetricHistory(serverId: Int, points: List<MetricHistoryEntity>): Int {
        val span = db.metricHistoryDao().historySpan(serverId)
        val first = span.firstAt
        val last = span.lastAt
        val added = points
            .filter { first == null || last == null || it.timestamp < first || it.timestamp > last }
            .map { it.copy(id = 0, serverId = serverId) }
        added.chunked(500).forEach { db.metricHistoryDao().insertMetrics(it) }
        return added.size
    }

    suspend fun getAllStacks(): List<StackRegistryEntity> = db.stackRegistryDao().getAll()
    suspend fun restoreStacks(stacks: List<StackRegistryEntity>): Int =
        db.stackRegistryDao().insertAllIfAbsent(stacks.map { it.copy(id = 0) }).count { it != -1L }

    suspend fun restorePersistentSessions(sessions: List<PersistentSessionEntity>): Int =
        db.persistentSessionDao().insertAllIfAbsent(sessions).count { it != -1L }

    suspend fun getMcpCalls(): List<McpCallEntity> = db.mcpCallDao().all()

    /** Adds the calls this phone has not logged, then keeps the newest [keep] as the log does. */
    suspend fun restoreMcpCalls(
        calls: List<McpCallEntity>,
        keep: Int = com.jetsetslow.omniterm.data.mcp.McpSettings.KEEP_CALLS,
    ): Int = db.withTransaction {
        val dao = db.mcpCallDao()
        val logged = dao.all().mapTo(mutableSetOf()) { it.copy(id = 0) }
        val added = calls.map { it.copy(id = 0) }.filter(logged::add).map { dao.insert(it).toInt() }.toMutableSet()
        dao.prune(keep)
        added.retainAll(dao.all().mapTo(mutableSetOf()) { it.id })
        added.size
    }

    // WOL Target functions
    val telnetHostsFlow: Flow<List<TelnetHostEntity>> = db.telnetHostDao().getAllTelnetHostsFlow()
    suspend fun getAllTelnetHosts(): List<TelnetHostEntity> = db.telnetHostDao().getAllTelnetHosts()
    suspend fun insertTelnetHost(host: TelnetHostEntity): Long = db.telnetHostDao().insertTelnetHost(host)
    suspend fun deleteTelnetHost(host: TelnetHostEntity) = db.telnetHostDao().deleteTelnetHost(host)

    val kubeClustersFlow: Flow<List<KubeClusterEntity>> =
        db.kubeClusterDao().getAllKubeClustersFlow().map { list -> list.map(::decryptKubeCluster) }.flowOn(Dispatchers.Default)
    suspend fun getKubeCluster(id: Int): KubeClusterEntity? = db.kubeClusterDao().getById(id)?.let(::decryptKubeCluster)
    suspend fun getAllKubeClusters(): List<KubeClusterEntity> = db.kubeClusterDao().getAllKubeClusters().map(::decryptKubeCluster)
    suspend fun insertKubeCluster(cluster: KubeClusterEntity): Long =
        db.kubeClusterDao().insertKubeCluster(
            encryptKubeCluster(cluster, if (cluster.id > 0) db.kubeClusterDao().getById(cluster.id) else null),
        )
    suspend fun deleteKubeCluster(id: Int) = db.kubeClusterDao().deleteKubeCluster(id)

    // Every device and Proxmox server is read with its linked host's address and tunnel as they are now ([DeviceHostLinks.shown]).
    val snmpDevicesFlow: Flow<List<SnmpDeviceEntity>> =
        withHosts(db.snmpDeviceDao().getAllSnmpDevicesFlow().map { list -> list.map(::decryptSnmpDevice) }, DeviceHostLinks::shown)
    suspend fun getAllSnmpDevices(): List<SnmpDeviceEntity> =
        withHosts(db.snmpDeviceDao().getAllSnmpDevices().map(::decryptSnmpDevice), { it.hostId }, DeviceHostLinks::shown)
    suspend fun insertSnmpDevice(device: SnmpDeviceEntity): Long =
        db.snmpDeviceDao().insertSnmpDevice(encryptSnmpDevice(DeviceHostLinks.stored(device)))

    /** [rows] followed together with the hosts, each row as [shown] makes it of them. */
    private fun <T> withHosts(rows: Flow<List<T>>, shown: (T, List<ServerEntity>) -> T): Flow<List<T>> =
        combine(rows, db.serverDao().getAllServersFlow()) { list, servers -> list.map { shown(it, servers) } }
            .distinctUntilChanged().flowOn(Dispatchers.Default)

    /** [rows] as [shown] makes them of the hosts, which are read only when a row is linked to one ([hostId]). */
    private suspend fun <T> withHosts(rows: List<T>, hostId: (T) -> Int?, shown: (T, List<ServerEntity>) -> T): List<T> {
        if (rows.none { hostId(it) != null }) return rows
        val servers = db.serverDao().getAllServers()
        return rows.map { shown(it, servers) }
    }
    suspend fun deleteSnmpDevice(id: Int) = db.withTransaction {
        deleteAlertRowsOf(AlertSubjects.snmp(id))
        db.snmpDeviceDao().deleteSnmpDevice(id)
    }

    val wolTargetsFlow: Flow<List<WolTargetEntity>> =
        db.wolTargetDao().getAllWolTargetsFlow().map { list -> list.map(::decryptWolTarget) }.flowOn(Dispatchers.Default)
    suspend fun getAllWolTargets(): List<WolTargetEntity> = db.wolTargetDao().getAllWolTargets().map(::decryptWolTarget)
    suspend fun insertWolTarget(target: WolTargetEntity): Long = db.withTransaction {
        val existing = if (target.id > 0) db.wolTargetDao().getSecureOnPassword(target.id) else null
        db.wolTargetDao().insertWolTarget(target.copy(secureOnPassword = encryptPreserving(target.secureOnPassword, existing)))
    }

    /** Encrypts the SecureOn passwords that older versions saved as plain text. */
    suspend fun encryptSavedWolPasswords() = replacingPlainText {
        val plain = db.wolTargetDao().getAllWolTargets().filter { isStoredPlain(it.secureOnPassword) }
        plain.forEach { db.wolTargetDao().updateSecureOnPassword(it.id, SecretStore.encrypt(it.secureOnPassword)) }
        plain.isNotEmpty()
    }

    /** Encrypts the alert forwarding address (a webhook's address is itself a key) older versions saved as plain text. */
    suspend fun encryptSavedAlertAddress() = replacingPlainText {
        val plain = db.appSettingDao().getSetting(AlertForwarding.SETTING_URL)?.takeIf { isStoredPlain(it.value) }
        plain?.let { db.appSettingDao().insertSetting(encryptSetting(it)) }
        plain != null
    }

    /**
     * Runs [update], which says whether it replaced anything. The database file keeps the old text
     * until SQLite's log is written back into it, which on a quiet app can take days: do it now.
     */
    private suspend fun replacingPlainText(update: suspend () -> Boolean) {
        if (!db.withTransaction { update() }) return
        withContext(Dispatchers.IO) {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        }
    }

    private fun isStoredPlain(stored: String?) = !stored.isNullOrEmpty() && !SecretStore.isEncrypted(stored)

    // A password not converted yet ([encryptSavedWolPasswords]) is used as it is.
    private fun decryptWolTarget(target: WolTargetEntity): WolTargetEntity =
        if (isStoredPlain(target.secureOnPassword)) target
        else target.copy(secureOnPassword = SecretStore.decrypt(target.secureOnPassword))
    suspend fun updateLastWoken(id: Int, time: Long) = db.wolTargetDao().updateLastWoken(id, time)
    suspend fun deleteWolTarget(target: WolTargetEntity) = db.wolTargetDao().deleteWolTarget(target)

    // ── Port-forward tunnels ──
    val portForwardsFlow: Flow<List<PortForwardEntity>> = db.portForwardDao().getAllPortForwardsFlow()
    suspend fun getAllPortForwards(): List<PortForwardEntity> = db.portForwardDao().getAllPortForwards()
    suspend fun insertPortForward(pf: PortForwardEntity): Long = db.portForwardDao().insertPortForward(pf)
    suspend fun updatePortForward(pf: PortForwardEntity) = db.portForwardDao().updatePortForward(pf)
    suspend fun deletePortForward(pf: PortForwardEntity) = db.portForwardDao().deletePortForward(pf)

    // ── Compose stack registry (per-host record of stacks seen up, so downed stacks stay listed) ──
    suspend fun getStacksForServer(serverId: Int): List<StackRegistryEntity> = db.stackRegistryDao().getForServer(serverId)
    suspend fun upsertStacks(stacks: List<StackRegistryEntity>) = db.stackRegistryDao().upsertAll(stacks)
    suspend fun deleteStack(serverId: Int, runtime: String, project: String) = db.stackRegistryDao().delete(serverId, runtime, project)
    suspend fun deleteStacksForServer(serverId: Int) = db.stackRegistryDao().deleteForServer(serverId)

    // Network share functions
    val networkSharesFlow: Flow<List<NetworkShareEntity>> =
        combine(
            db.networkShareDao().getAllNetworkSharesFlow().map { list -> list.map(::decryptNetworkShare) },
            db.serverDao().getAllServersFlow(),
            db.credentialProfileDao().getAllProfilesFlow(),
        ) { shares, servers, profiles -> shares.map { ShareHostLinks.shown(it, servers, profiles) } }
            .distinctUntilChanged().flowOn(Dispatchers.Default)

    /** Every share, a linked one with its host's address, port, user and tunnel as they are now ([ShareHostLinks.shown]). */
    suspend fun getAllNetworkShares(): List<NetworkShareEntity> {
        val shares = db.networkShareDao().getAllNetworkShares().map(::decryptNetworkShare)
        if (shares.none { it.hostId != null }) return shares
        val servers = db.serverDao().getAllServers()
        val profiles = db.credentialProfileDao().getAllProfiles()
        return shares.map { ShareHostLinks.shown(it, servers, profiles) }
    }
    suspend fun insertNetworkShare(share: NetworkShareEntity): Long =
        db.networkShareDao().insertNetworkShare(
            encryptNetworkShare(share, if (share.id > 0) db.networkShareDao().getById(share.id)?.password else null),
        )
    suspend fun updateNetworkShare(share: NetworkShareEntity) =
        db.networkShareDao().updateNetworkShare(
            encryptNetworkShare(share, db.networkShareDao().getById(share.id)?.password),
        )
    suspend fun deleteNetworkShare(share: NetworkShareEntity) = db.networkShareDao().deleteNetworkShare(share)

    // App Settings functions
    val settingsFlow: Flow<List<AppSettingEntity>> =
        db.appSettingDao().getAllSettingsFlow().map { list -> list.map(::decryptSetting) }.flowOn(Dispatchers.Default)
    suspend fun getAllSettings(): List<AppSettingEntity> = db.appSettingDao().getAllSettings().map(::decryptSetting)
    suspend fun getSetting(key: String): String? = db.appSettingDao().getSetting(key)?.let(::decryptSetting)?.value

    /**
     * The stored app PIN, keeping three cases apart that the decrypted-settings list cannot: no row
     * ([AppPinRead.Absent]), a row that decrypts ([AppPinRead.Present]), and a row that exists but
     * no longer decrypts ([AppPinRead.Unreadable], e.g. the Keystore key was lost). Other settings
     * keep reading blank on failure; App Lock must not, or a lost key would silently turn it off.
     */
    suspend fun readAppPin(): AppPinRead {
        val row = db.appSettingDao().getSetting("app_pin") ?: return AppPinRead.Absent
        val decrypted = SecretStore.decrypt(row.value)
        return if (decrypted.isNullOrBlank()) AppPinRead.Unreadable else AppPinRead.Present(decrypted)
    }

    /** App Lock is switched on and has a PIN; one this phone can no longer read still locks. */
    suspend fun appLockIsOn(): Boolean =
        getSetting("app_lock_enabled") == "true" && readAppPin() != AppPinRead.Absent

    suspend fun insertSetting(key: String, value: String) =
        db.appSettingDao().insertSetting(encryptSetting(AppSettingEntity(key, value)))
    suspend fun deleteSetting(key: String) = db.appSettingDao().deleteSetting(key)

    // Persistent (tmux) session tracking — runtime/device state, never backed up.
    suspend fun getLastSampleTimes(): List<ServerLastSample> = db.metricHistoryDao().getLastSampleTimes()
    suspend fun getPersistentSessions(): List<PersistentSessionEntity> = db.persistentSessionDao().getAll()
    suspend fun upsertPersistentSession(session: PersistentSessionEntity) = db.persistentSessionDao().upsert(session)
    suspend fun deletePersistentSession(serverId: Int, tmuxName: String) =
        db.persistentSessionDao().delete(serverId, tmuxName)
    suspend fun deletePersistentSessionsForServer(serverId: Int) = db.persistentSessionDao().deleteForServer(serverId)
    suspend fun renamePersistentSessionsForServer(serverId: Int, serverName: String) =
        db.persistentSessionDao().renameServer(serverId, serverName)
    suspend fun renamePersistentSession(serverId: Int, oldName: String, newName: String) =
        db.persistentSessionDao().rename(serverId, oldName, newName)

    /** Ciphertext-keyed memo for [decryptServer] (see [ServerSecretDecryptCache]). */
    private val serverSecretCache = ServerSecretDecryptCache(decrypt = { SecretStore.decrypt(it) })

    private fun decryptServer(server: ServerEntity): ServerEntity = serverSecretCache.decryptServer(server)

    /**
     * Encrypts [incoming] for storage, unless it is blank while [existingCipher] still holds a
     * ciphertext this phone can no longer decrypt — then the existing ciphertext is kept
     * verbatim, so an edit-save round trip through a blank (never-rendered-back) password field
     * cannot destroy a recoverable secret. Typing a new secret (non-blank) always replaces it.
     */
    private fun encryptPreserving(incoming: String?, existingCipher: String?): String? {
        if (incoming.isNullOrEmpty() && !existingCipher.isNullOrEmpty() &&
            SecretStore.isEncrypted(existingCipher) && SecretStore.decrypt(existingCipher) == null
        ) {
            return existingCipher
        }
        return SecretStore.encrypt(incoming)
    }

    private fun encryptServer(server: ServerEntity, existing: ServerEntity? = null): ServerEntity = server.copy(
        // A blank key alias is never meaningful — every reader treats "" as no alias
        // (HostCredentials takeIf-isNotBlank, ServerIdentity does not include the alias at
        // all) — so normalize it to null at the save boundary instead of persisting ""
        // (lean-gate key-install cleanup contract: a restored password host reads null).
        authKeyAlias = server.authKeyAlias?.takeIf { it.isNotBlank() },
        // A host that does not sign in with its own password stores none: a key or profile host
        // must not keep a stale password JSch could offer beside the key. A password host keeps
        // the undecryptable-ciphertext preservation above.
        authPassword = if (server.authType == "password") encryptPreserving(server.authPassword, existing?.authPassword) else null,
        sudoPassword = encryptPreserving(server.sudoPassword, existing?.sudoPassword) ?: "",
        proxyPassword = encryptPreserving(server.proxyPassword, existing?.proxyPassword) ?: "",
    )

    // A rule's password is kept only encrypted: one that cannot be encrypted is not saved.
    private fun encryptRule(rule: AlertRuleEntity): AlertRuleEntity = rule.copy(
        secret = requireNotNull(SecretStore.encrypt(rule.secret)) { "The rule's password could not be encrypted on this phone." },
    )
    private fun decryptRule(rule: AlertRuleEntity): AlertRuleEntity = rule.copy(secret = SecretStore.decrypt(rule.secret).orEmpty())

    private fun decryptKey(key: SshKeyEntity): SshKeyEntity =
        key.copy(privateKey = SecretStore.decrypt(key.privateKey) ?: "")

    private fun encryptKey(key: SshKeyEntity, existingCipher: String? = null): SshKeyEntity =
        key.copy(privateKey = encryptPreserving(key.privateKey, existingCipher) ?: "")

    private fun decryptProfile(profile: CredentialProfileEntity): CredentialProfileEntity {
        val decrypted = SecretStore.decrypt(profile.password)
        val sudoDecrypted = SecretStore.decrypt(profile.sudoPassword)
        return profile.copy(password = decrypted, sudoPassword = sudoDecrypted).apply {
            passwordUnreadable = !profile.password.isNullOrEmpty() && decrypted == null
            sudoPasswordUnreadable = !profile.sudoPassword.isNullOrEmpty() && sudoDecrypted == null
        }
    }

    private fun encryptProfile(profile: CredentialProfileEntity, existing: CredentialProfileEntity? = null): CredentialProfileEntity =
        profile.copy(
            password = encryptPreserving(profile.password, existing?.password),
            sudoPassword = encryptPreserving(profile.sudoPassword, existing?.sudoPassword),
        )

    private fun decryptKubeCluster(cluster: KubeClusterEntity): KubeClusterEntity =
        cluster.copy(clientKeyPem = SecretStore.decrypt(cluster.clientKeyPem) ?: "", token = SecretStore.decrypt(cluster.token) ?: "")

    private fun encryptKubeCluster(cluster: KubeClusterEntity, existing: KubeClusterEntity? = null): KubeClusterEntity =
        cluster.copy(
            clientKeyPem = encryptPreserving(cluster.clientKeyPem, existing?.clientKeyPem) ?: "",
            token = encryptPreserving(cluster.token, existing?.token) ?: "",
        )

    val proxmoxServersFlow: Flow<List<ProxmoxServerEntity>> =
        withHosts(db.proxmoxServerDao().getAllFlow().map { list -> list.map(::decryptProxmoxServer) }, DeviceHostLinks::shown)
    suspend fun getAllProxmoxServers(): List<ProxmoxServerEntity> =
        withHosts(db.proxmoxServerDao().getAll().map(::decryptProxmoxServer), { it.hostId }, DeviceHostLinks::shown)
    suspend fun insertProxmoxServer(server: ProxmoxServerEntity): Long = db.proxmoxServerDao().insert(
        DeviceHostLinks.stored(server).copy(tokenSecret = requireNotNull(SecretStore.encrypt(server.tokenSecret)) { "The token could not be encrypted on this phone." }),
    )
    suspend fun deleteProxmoxServer(id: Int) = db.withTransaction {
        deleteAlertRowsOf(AlertSubjects.proxmox(id))
        db.proxmoxServerDao().delete(id)
    }

    /** A device's alert rules, incidents and history ([AlertSubjects]); callers hold a transaction. */
    private suspend fun deleteAlertRowsOf(subject: Int) {
        db.alertRuleDao().deleteForServer(subject)
        db.activeAlertDao().deleteForServer(subject)
        db.alertHistoryDao().deleteForServer(subject)
    }
    private fun decryptProxmoxServer(server: ProxmoxServerEntity) = server.copy(tokenSecret = SecretStore.decrypt(server.tokenSecret).orEmpty())

    // A device's community and passwords are kept only encrypted: one that cannot be encrypted is not saved.
    private fun encryptSnmpDevice(device: SnmpDeviceEntity): SnmpDeviceEntity {
        fun enc(value: String) = requireNotNull(SecretStore.encrypt(value)) { "The device's community or password could not be encrypted on this phone." }
        return device.copy(community = enc(device.community), authPassword = enc(device.authPassword), privPassword = enc(device.privPassword))
    }

    private fun decryptSnmpDevice(device: SnmpDeviceEntity): SnmpDeviceEntity = device.copy(
        community = SecretStore.decrypt(device.community).orEmpty(),
        authPassword = SecretStore.decrypt(device.authPassword).orEmpty(),
        privPassword = SecretStore.decrypt(device.privPassword).orEmpty(),
    )

    private fun decryptNetworkShare(share: NetworkShareEntity): NetworkShareEntity =
        share.copy(password = SecretStore.decrypt(share.password) ?: "")

    private fun encryptNetworkShare(share: NetworkShareEntity, existingCipher: String? = null): NetworkShareEntity {
        val row = ShareHostLinks.stored(share)
        // A linked share has no login of its own: not even an old stored password this phone cannot read is kept.
        if (row.hostId != null) return row
        return row.copy(password = encryptPreserving(row.password, existingCipher) ?: "")
    }

    private fun decryptSetting(setting: AppSettingEntity): AppSettingEntity = when {
        setting.key !in secureSettingKeys -> setting
        // An address not converted yet ([encryptSavedAlertAddress]) is used as it is.
        setting.key == AlertForwarding.SETTING_URL && isStoredPlain(setting.value) -> setting
        else -> setting.copy(value = SecretStore.decrypt(setting.value) ?: "")
    }

    private fun encryptSetting(setting: AppSettingEntity): AppSettingEntity =
        if (setting.key in secureSettingKeys) setting.copy(value = SecretStore.encrypt(setting.value) ?: "") else setting

    companion object {
        private val secureSettingKeys = setOf("app_pin", AlertForwarding.SETTING_URL, AlertForwarding.SETTING_TOKEN)
    }
}

/** The home Wi-Fi list [before] and [after] a change, both as stored ([AppRepository.changeHomeWifi]). */
data class HomeWifiChange(val before: String, val after: String)

/** What [AppRepository.readAppPin] found for the stored app PIN (see its note). */
sealed interface AppPinRead {
    data object Absent : AppPinRead
    data class Present(val pin: String) : AppPinRead
    data object Unreadable : AppPinRead
}

/**
 * The rows stored for some hosts that go when they are deleted. [trustedHostKeys] is filled in by
 * the caller, which knows which hosts stay.
 */
data class HostDependentCounts(
    val bookmarks: Int = 0,
    val tunnels: Int = 0,
    val alertRules: Int = 0,
    val savedTmuxSessions: Int = 0,
    val composeStacks: Int = 0,
    val ansiblePlaybooks: Int = 0,
    val terraformConfigs: Int = 0,
    val trustedHostKeys: Int = 0,
    // Hosts that jump through it, by name: they keep its plain address as a manual jump (its password is not copied).
    val jumpDependentNames: List<String> = emptyList(),
    /** Network shares that use one of the hosts' address and login: they stay, without a login. */
    val linkedShareNames: List<String> = emptyList(),
    /** SNMP devices and Proxmox servers that use one of the hosts' address and tunnel: they stay, with both as their own. */
    val linkedDeviceNames: List<String> = emptyList(),
)

/**
 * Whether saving [newServerIds] over [storedServerIds] widens an automation grant's scope:
 * the new set names a host the stored set does not have. Duplicates and order do not matter,
 * and a label is not part of a scope's hosts, so a subset, an equal set and a label-only
 * change never widen.
 */
internal fun automationGrantScopeWidens(storedServerIds: Collection<Int>, newServerIds: Collection<Int>): Boolean =
    newServerIds.toSet() - storedServerIds.toSet() != emptySet<Int>()

/** What [AppRepository.saveAutomationGrantScope] did (see its note). */
sealed interface AutomationGrantScopeSave {
    /** The scope was written. */
    data object Applied : AutomationGrantScopeSave

    /** No grant with that id any more; nothing was written. */
    data object Missing : AutomationGrantScopeSave

    /** The stored hosts moved since re-authentication was staged; nothing was written. */
    data object ChangedSinceAuthentication : AutomationGrantScopeSave

    /**
     * The save widens the scope against the stored hosts ([storedServerIds], the baseline an
     * authenticated retry must still match); nothing was written until the user re-authenticates.
     */
    data class NeedsReauthentication(val storedServerIds: List<Int>) : AutomationGrantScopeSave
}

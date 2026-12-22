package com.jetsetslow.omniterm.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerDao {
    @Query("SELECT * FROM servers ORDER BY name ASC")
    fun getAllServersFlow(): Flow<List<ServerEntity>>

    @Query("SELECT * FROM servers ORDER BY name ASC")
    suspend fun getAllServers(): List<ServerEntity>

    @Query("SELECT * FROM servers WHERE id = :id")
    suspend fun getServerById(id: Int): ServerEntity?

    @Query("SELECT * FROM servers WHERE name = :name LIMIT 1")
    suspend fun getServerByName(name: String): ServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertServer(server: ServerEntity): Long

    @Update
    suspend fun updateServer(server: ServerEntity)

    @Query("UPDATE servers SET status = 'offline', healthScore = -1, lastLatency = 0, authStatus = 'unknown', authError = NULL")
    suspend fun resetAllConnectionStates()

    @Query("UPDATE servers SET status = :status, healthScore = :health, lastLatency = :latency WHERE id = :id")
    suspend fun updateConnectionState(id: Int, status: String, health: Int, latency: Int)

    // Reachability checks must not overwrite a score obtained from actual telemetry.
    @Query("UPDATE servers SET status = :status, lastLatency = :latency WHERE id = :id")
    suspend fun updateReachability(id: Int, status: String, latency: Int)

    @Query("UPDATE servers SET healthScore = :health WHERE id = :id")
    suspend fun updateHealthScore(id: Int, health: Int)

    @Query("UPDATE servers SET tmuxControlMode = :controlMode WHERE id = :id")
    suspend fun updateTmuxControlMode(id: Int, controlMode: Boolean?)

    @Query("UPDATE servers SET autoRefresh = :on WHERE id = :id")
    suspend fun updateAutoRefresh(id: Int, on: Boolean)

    @Query("UPDATE servers SET authStatus = :authStatus, authError = :authError WHERE id = :id")
    suspend fun updateAuthState(id: Int, authStatus: String, authError: String?)

    @Delete
    suspend fun deleteServer(server: ServerEntity)

    /** Links [id] to jump host [jumpHostId], dropping its copied jump key (the jump host's own is used). */
    @Query("UPDATE servers SET jumpHostId = :jumpHostId, proxyKeyAlias = NULL WHERE id = :id")
    suspend fun linkJumpHost(id: Int, jumpHostId: Int)

    /** Replaces [id]'s jump host link with a manual jump to those fields; touches no secret column. */
    @Query(
        "UPDATE servers SET jumpHostId = NULL, proxyHost = :host, proxyPort = :port, proxyUser = :user, " +
            "proxyKeyAlias = :keyAlias WHERE id = :id",
    )
    suspend fun detachJumpHost(id: Int, host: String, port: Int, user: String, keyAlias: String?)

    @Query("DELETE FROM servers WHERE id NOT IN (:keepIds)")
    suspend fun deleteServersExcept(keepIds: List<Int>)

    @Query("DELETE FROM servers WHERE id = :serverId")
    suspend fun deleteById(serverId: Int)
}

/** One local-clock hour of averaged history (tier-2 aggregation, computed in SQL). */
data class HourlyMetricRow(
    val bucketStart: Long,
    val avgCpu: Float,
    val avgRam: Float,
    val avgTemp: Float?,
    val samples: Int,
)

@Dao
interface MetricHistoryDao {
    @Query("SELECT serverId, MAX(timestamp) AS lastAt FROM metric_history GROUP BY serverId")
    suspend fun getLastSampleTimes(): List<ServerLastSample>

    @Query("SELECT * FROM metric_history WHERE serverId = :serverId ORDER BY timestamp ASC")
    fun getMetricsForServerFlow(serverId: Int): Flow<List<MetricHistoryEntity>>

    @Query("SELECT * FROM metric_history WHERE serverId = :serverId ORDER BY timestamp ASC")
    suspend fun getMetricsForServer(serverId: Int): List<MetricHistoryEntity>

    @Query("SELECT * FROM metric_history WHERE serverId = :serverId ORDER BY timestamp DESC LIMIT 1")
    suspend fun latestForServer(serverId: Int): MetricHistoryEntity?

    @Query("SELECT * FROM metric_history WHERE serverId = :serverId AND timestamp >= :since ORDER BY timestamp ASC")
    suspend fun getMetricsSince(serverId: Int, since: Long): List<MetricHistoryEntity>

    /**
     * Tier-2 hourly aggregation in SQL: one row per local-clock hour since [since], with the
     * hour's average CPU/RAM/temperature. The bucket is the local hour floor computed with
     * each row's own UTC offset (`off`), matching `localHourStart` in MonitorHistory.kt even
     * on DST transition days (a start-of-day-plus-hour formula drifts by an hour after the
     * jump). Temperature averages ignore null readings (SQL AVG), exactly like the
     * in-Kotlin path. A device parity test covers both DST transitions.
     */
    @Query(
        """
        SELECT ((ts + off) - ((ts + off) % 3600) - off) * 1000 AS bucketStart,
        AVG(cpuUsage) AS avgCpu, AVG(ramUsage) AS avgRam, AVG(cpuTemperatureC) AS avgTemp,
        COUNT(*) AS samples
        FROM (
            SELECT timestamp / 1000 AS ts, cpuUsage, ramUsage, cpuTemperatureC,
            CAST(strftime('%s', datetime(timestamp / 1000, 'unixepoch', 'localtime')) AS INTEGER)
            - timestamp / 1000 AS off
            FROM metric_history
            WHERE serverId = :serverId AND timestamp >= :since
        )
        GROUP BY bucketStart
        ORDER BY bucketStart ASC
        """
    )
    suspend fun hourlySince(serverId: Int, since: Long): List<HourlyMetricRow>

    @Query("SELECT * FROM metric_history WHERE serverId = :serverId ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestMetricForServer(serverId: Int): MetricHistoryEntity?

    @Query(
        """
        SELECT metric.* FROM metric_history AS metric
        INNER JOIN (
            SELECT serverId, MAX(timestamp) AS latestTimestamp
            FROM metric_history
            GROUP BY serverId
        ) AS latest
            ON metric.serverId = latest.serverId
            AND metric.timestamp = latest.latestTimestamp
        WHERE metric.id = (
            SELECT MAX(tie.id) FROM metric_history AS tie
            WHERE tie.serverId = metric.serverId
                AND tie.timestamp = metric.timestamp
        )
        """
    )
    suspend fun getLatestMetricsForAllServers(): List<MetricHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMetric(metric: MetricHistoryEntity)

    @Insert
    suspend fun insertMetrics(metrics: List<MetricHistoryEntity>)

    /**
     * Every host's history averaged into one point per [bucketMs], for a backup. The point's time
     * is its bucket's start; its id is 0, so a restore adds it as a new row.
     */
    @Query(
        """
        SELECT 0 AS id, serverId, (timestamp / :bucketMs) * :bucketMs AS timestamp,
            AVG(cpuUsage) AS cpuUsage, AVG(ramUsage) AS ramUsage, AVG(diskUsage) AS diskUsage,
            CAST(AVG(latency) AS INTEGER) AS latency, AVG(networkIn) AS networkIn,
            AVG(networkOut) AS networkOut, AVG(cpuTemperatureC) AS cpuTemperatureC
        FROM metric_history GROUP BY serverId, timestamp / :bucketMs ORDER BY serverId, timestamp
        """
    )
    suspend fun averagedHistory(bucketMs: Long): List<MetricHistoryEntity>

    /** How many points [averagedHistory] would return for [bucketMs]. */
    @Query("SELECT COUNT(*) FROM (SELECT 1 FROM metric_history GROUP BY serverId, timestamp / :bucketMs)")
    suspend fun averagedHistorySize(bucketMs: Long): Int

    @Query("SELECT MIN(timestamp) AS firstAt, MAX(timestamp) AS lastAt FROM metric_history WHERE serverId = :serverId")
    suspend fun historySpan(serverId: Int): MetricHistorySpan

    @Query("SELECT EXISTS(SELECT 1 FROM metric_history WHERE timestamp < :cutoffTimestamp)")
    suspend fun hasMetricsBefore(cutoffTimestamp: Long): Boolean

    @Query("DELETE FROM metric_history WHERE timestamp < :cutoffTimestamp")
    suspend fun pruneMetrics(cutoffTimestamp: Long)

    @Query("DELETE FROM metric_history WHERE serverId NOT IN (:keepServerIds)")
    suspend fun deleteExceptServers(keepServerIds: List<Int>)

    @Query("DELETE FROM metric_history WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Int)
}

@Dao
interface SshKeyDao {
    @Query("SELECT * FROM ssh_keys ORDER BY alias ASC")
    fun getAllKeysFlow(): Flow<List<SshKeyEntity>>

    @Query("SELECT * FROM ssh_keys ORDER BY alias ASC")
    suspend fun getAllKeys(): List<SshKeyEntity>

    @Query("SELECT * FROM ssh_keys WHERE alias = :alias LIMIT 1")
    suspend fun getByAlias(alias: String): SshKeyEntity?

    @Query("SELECT * FROM ssh_keys WHERE id = :id LIMIT 1")
    suspend fun getById(id: Int): SshKeyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertKey(key: SshKeyEntity)

    @Delete
    suspend fun deleteKey(key: SshKeyEntity)
}

@Dao
interface CredentialProfileDao {
    @Query("SELECT * FROM credential_profiles ORDER BY profileName ASC")
    fun getAllProfilesFlow(): Flow<List<CredentialProfileEntity>>

    @Query("SELECT * FROM credential_profiles ORDER BY profileName ASC")
    suspend fun getAllProfiles(): List<CredentialProfileEntity>

    @Query("SELECT * FROM credential_profiles WHERE id = :id LIMIT 1")
    suspend fun getProfileById(id: Int): CredentialProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProfile(profile: CredentialProfileEntity): Long

    @Delete
    suspend fun deleteProfile(profile: CredentialProfileEntity)
}

@Dao
interface AlertRuleDao {
    @Query("SELECT * FROM alert_rules")
    fun getAllRulesFlow(): Flow<List<AlertRuleEntity>>

    @Query("SELECT * FROM alert_rules")
    suspend fun getAllRules(): List<AlertRuleEntity>

    @Query("SELECT * FROM alert_rules WHERE serverId = :serverId")
    suspend fun getRulesForServer(serverId: Int): List<AlertRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRule(rule: AlertRuleEntity)

    @Delete
    suspend fun deleteRule(rule: AlertRuleEntity)

    @Query("DELETE FROM alert_rules WHERE serverId > 0 AND serverId NOT IN (:keepServerIds)")
    suspend fun deleteExceptServers(keepServerIds: List<Int>)

    @Query("DELETE FROM alert_rules WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Int)

    @Query("UPDATE alert_rules SET runbookScriptId = NULL WHERE runbookScriptId = :scriptId")
    suspend fun clearRunbook(scriptId: Int)
}

@Dao
interface ActiveAlertDao {
    @Query("SELECT * FROM active_alerts ORDER BY triggeredTime DESC")
    fun getActiveAlertsFlow(): Flow<List<ActiveAlertEntity>>

    @Query("SELECT * FROM active_alerts ORDER BY triggeredTime DESC")
    suspend fun getActiveAlerts(): List<ActiveAlertEntity>

    // The unique (ruleId, serverId) incident identity makes concurrent/legacy duplicate firing
    // impossible. IGNORE also preserves an existing incident's acknowledged/muted state.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlert(alert: ActiveAlertEntity): Long

    @Query("DELETE FROM active_alerts WHERE id = :id")
    suspend fun deleteAlert(id: Int)

    @Query("UPDATE active_alerts SET acknowledged = :acknowledged WHERE id = :id")
    suspend fun setAcknowledged(id: Int, acknowledged: Boolean)

    /** Every open incident but a paused one ([OpenAlerts]), which is not shown as firing. */
    @Query("UPDATE active_alerts SET acknowledged = 1 WHERE pausedAt <= resumedAt")
    suspend fun acknowledgeAll()

    @Query("UPDATE active_alerts SET mutedUntil = :mutedUntil WHERE id = :id")
    suspend fun muteAlert(id: Int, mutedUntil: Long)

    @Query("UPDATE active_alerts SET currentValue = :currentValue WHERE id = :id")
    suspend fun updateCurrentValue(id: Int, currentValue: Float)

    @Query("UPDATE active_alerts SET runbookRunKey = :runKey WHERE id = :id")
    suspend fun setRunbookRunKey(id: Int, runKey: String)

    /** Pauses host [serverId]'s open incidents that are not paused already ([OpenAlerts]). */
    @Query("UPDATE active_alerts SET pausedAt = :now WHERE serverId = :serverId AND pausedAt <= resumedAt")
    suspend fun pauseForServer(serverId: Int, now: Long)

    @Query("UPDATE active_alerts SET resumedAt = :now WHERE id = :id")
    suspend fun resume(id: Int, now: Long)

    @Query("DELETE FROM active_alerts WHERE serverId > 0 AND serverId NOT IN (:keepServerIds)")
    suspend fun deleteExceptServers(keepServerIds: List<Int>)

    @Query("DELETE FROM active_alerts WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Int)
}

@Dao
interface AlertHistoryDao {
    /** Whether some host has more than [limit] alert history rows. */
    @Query("SELECT EXISTS(SELECT 1 FROM alert_history GROUP BY serverId HAVING COUNT(*) > :limit)")
    suspend fun hasMoreThanPerServer(limit: Int): Boolean

    @Query("SELECT * FROM alert_history ORDER BY historyTime DESC")
    fun getAlertHistoryFlow(): Flow<List<AlertHistoryEntity>>

    @Query("SELECT * FROM alert_history ORDER BY historyTime DESC")
    suspend fun getAlertHistory(): List<AlertHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistory(history: AlertHistoryEntity)

    @Query(
        """
        DELETE FROM alert_history
        WHERE serverId = :serverId
        AND (
            SELECT COUNT(*) FROM alert_history AS newer
            WHERE newer.serverId = alert_history.serverId
            AND (
                newer.historyTime > alert_history.historyTime
                OR (newer.historyTime = alert_history.historyTime AND newer.id > alert_history.id)
            )
        ) >= :limit
        """
    )
    suspend fun pruneHistoryForServer(serverId: Int, limit: Int)

    @Query(
        """
        DELETE FROM alert_history
        WHERE (
            SELECT COUNT(*) FROM alert_history AS newer
            WHERE newer.serverId = alert_history.serverId
            AND (
                newer.historyTime > alert_history.historyTime
                OR (newer.historyTime = alert_history.historyTime AND newer.id > alert_history.id)
            )
        ) >= :limit
        """
    )
    suspend fun pruneHistoryPerServer(limit: Int)

    @Query("DELETE FROM alert_history")
    suspend fun clearHistory()

    @Query("DELETE FROM alert_history WHERE serverId > 0 AND serverId NOT IN (:keepServerIds)")
    suspend fun deleteExceptServers(keepServerIds: List<Int>)

    @Query("DELETE FROM alert_history WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Int)
}

@Dao
interface QuickScriptDao {
    @Query("SELECT * FROM quick_scripts ORDER BY category ASC, sortOrder ASC, name ASC")
    fun getAllScriptsFlow(): Flow<List<QuickScriptEntity>>

    @Query("SELECT * FROM quick_scripts ORDER BY category ASC, sortOrder ASC, name ASC")
    suspend fun getAllScripts(): List<QuickScriptEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScript(script: QuickScriptEntity)

    @Delete
    suspend fun deleteScript(script: QuickScriptEntity)
}

@Dao
interface AnsiblePlaybookDao {
    @Query("SELECT * FROM ansible_playbooks ORDER BY updatedAt DESC, name ASC")
    fun getAllFlow(): Flow<List<AnsiblePlaybookEntity>>

    @Query("SELECT * FROM ansible_playbooks ORDER BY updatedAt DESC, name ASC")
    suspend fun getAll(): List<AnsiblePlaybookEntity>

    @Query("SELECT * FROM ansible_playbooks WHERE id = :id")
    suspend fun getById(id: Int): AnsiblePlaybookEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(playbook: AnsiblePlaybookEntity): Long

    @Delete
    suspend fun delete(playbook: AnsiblePlaybookEntity)

    @Query("DELETE FROM ansible_playbooks WHERE controlHostId = :serverId")
    suspend fun deleteForControlHost(serverId: Int)

    @Query("DELETE FROM ansible_playbooks WHERE controlHostId NOT IN (:ids)")
    suspend fun deleteExceptControlHosts(ids: List<Int>)
}

@Dao
interface TerraformConfigDao {
    @Query("SELECT * FROM terraform_configs ORDER BY updatedAt DESC, name ASC")
    fun getAllFlow(): Flow<List<TerraformConfigEntity>>

    @Query("SELECT * FROM terraform_configs ORDER BY updatedAt DESC, name ASC")
    suspend fun getAll(): List<TerraformConfigEntity>

    @Query("SELECT * FROM terraform_configs WHERE id = :id")
    suspend fun getById(id: Int): TerraformConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(config: TerraformConfigEntity): Long

    @Delete
    suspend fun delete(config: TerraformConfigEntity)

    @Query("DELETE FROM terraform_configs WHERE controlHostId = :serverId")
    suspend fun deleteForControlHost(serverId: Int)

    @Query("DELETE FROM terraform_configs WHERE controlHostId NOT IN (:ids)")
    suspend fun deleteExceptControlHosts(ids: List<Int>)
}

@Dao
interface PortForwardDao {
    @Query("SELECT * FROM port_forwards ORDER BY name ASC")
    fun getAllPortForwardsFlow(): Flow<List<PortForwardEntity>>

    @Query("SELECT * FROM port_forwards ORDER BY name ASC")
    suspend fun getAllPortForwards(): List<PortForwardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPortForward(pf: PortForwardEntity): Long

    @Update
    suspend fun updatePortForward(pf: PortForwardEntity)

    @Delete
    suspend fun deletePortForward(pf: PortForwardEntity)

    @Query("DELETE FROM port_forwards WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Int)

    @Query("DELETE FROM port_forwards WHERE serverId NOT IN (:keepServerIds)")
    suspend fun deleteExceptServers(keepServerIds: List<Int>)
}

@Dao
interface StackRegistryDao {
    @Query("SELECT * FROM stack_registry WHERE serverId = :serverId ORDER BY project ASC")
    suspend fun getForServer(serverId: Int): List<StackRegistryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(stacks: List<StackRegistryEntity>)

    @Query("SELECT * FROM stack_registry ORDER BY serverId, project")
    suspend fun getAll(): List<StackRegistryEntity>

    /** Adds the stacks this phone has not recorded; one it has keeps what it saw. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIfAbsent(stacks: List<StackRegistryEntity>): List<Long>

    @Query("DELETE FROM stack_registry WHERE serverId = :serverId AND runtime = :runtime AND project = :project")
    suspend fun delete(serverId: Int, runtime: String, project: String)

    @Query("DELETE FROM stack_registry WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Int)

    @Query("DELETE FROM stack_registry WHERE serverId NOT IN (:keepServerIds)")
    suspend fun deleteExceptServers(keepServerIds: List<Int>)
}

@Dao
interface WolTargetDao {
    @Query("SELECT * FROM wol_targets ORDER BY name ASC")
    fun getAllWolTargetsFlow(): Flow<List<WolTargetEntity>>

    @Query("SELECT * FROM wol_targets ORDER BY name ASC")
    suspend fun getAllWolTargets(): List<WolTargetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWolTarget(target: WolTargetEntity): Long

    @Query("UPDATE wol_targets SET lastWokenTime = :time WHERE id = :id")
    suspend fun updateLastWoken(id: Int, time: Long)

    @Delete
    suspend fun deleteWolTarget(target: WolTargetEntity)
}

@Dao
interface KubeClusterDao {
    @Query("SELECT * FROM kube_clusters ORDER BY name COLLATE NOCASE ASC")
    fun getAllKubeClustersFlow(): Flow<List<KubeClusterEntity>>

    @Query("SELECT * FROM kube_clusters ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAllKubeClusters(): List<KubeClusterEntity>

    @Query("SELECT * FROM kube_clusters WHERE id = :id LIMIT 1")
    suspend fun getById(id: Int): KubeClusterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertKubeCluster(cluster: KubeClusterEntity): Long

    @Query("DELETE FROM kube_clusters WHERE id = :id")
    suspend fun deleteKubeCluster(id: Int)
}

@Dao
interface ProxmoxServerDao {
    @Query("SELECT * FROM proxmox_servers ORDER BY name COLLATE NOCASE ASC")
    fun getAllFlow(): Flow<List<ProxmoxServerEntity>>

    @Query("SELECT * FROM proxmox_servers ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAll(): List<ProxmoxServerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(server: ProxmoxServerEntity): Long

    @Query("DELETE FROM proxmox_servers WHERE id = :id")
    suspend fun delete(id: Int)
}

@Dao
interface SnmpDeviceDao {
    @Query("SELECT * FROM snmp_devices ORDER BY name COLLATE NOCASE ASC")
    fun getAllSnmpDevicesFlow(): Flow<List<SnmpDeviceEntity>>

    @Query("SELECT * FROM snmp_devices ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAllSnmpDevices(): List<SnmpDeviceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnmpDevice(device: SnmpDeviceEntity): Long

    @Query("DELETE FROM snmp_devices WHERE id = :id")
    suspend fun deleteSnmpDevice(id: Int)
}

@Dao
interface TelnetHostDao {
    @Query("SELECT * FROM telnet_hosts ORDER BY name COLLATE NOCASE ASC")
    fun getAllTelnetHostsFlow(): Flow<List<TelnetHostEntity>>

    @Query("SELECT * FROM telnet_hosts ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAllTelnetHosts(): List<TelnetHostEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTelnetHost(host: TelnetHostEntity): Long

    @Delete
    suspend fun deleteTelnetHost(host: TelnetHostEntity)
}

@Dao
interface NetworkShareDao {
    @Query("SELECT * FROM network_shares ORDER BY name ASC")
    fun getAllNetworkSharesFlow(): Flow<List<NetworkShareEntity>>

    @Query("SELECT * FROM network_shares ORDER BY name ASC")
    suspend fun getAllNetworkShares(): List<NetworkShareEntity>

    @Query("SELECT * FROM network_shares WHERE id = :id LIMIT 1")
    suspend fun getById(id: Int): NetworkShareEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNetworkShare(share: NetworkShareEntity): Long

    @Update
    suspend fun updateNetworkShare(share: NetworkShareEntity)

    @Delete
    suspend fun deleteNetworkShare(share: NetworkShareEntity)
}

@Dao
interface AppSettingDao {
    @Query("SELECT * FROM app_settings WHERE `key` = :key LIMIT 1")
    suspend fun getSetting(key: String): AppSettingEntity?

    @Query("SELECT * FROM app_settings")
    fun getAllSettingsFlow(): Flow<List<AppSettingEntity>>

    @Query("SELECT * FROM app_settings")
    suspend fun getAllSettings(): List<AppSettingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSetting(setting: AppSettingEntity)

    @Query("DELETE FROM app_settings WHERE `key` = :key")
    suspend fun deleteSetting(key: String)

    @Query("DELETE FROM app_settings WHERE `key` LIKE 'sftp_bookmarks_%' AND `key` NOT IN (:keepKeys)")
    suspend fun deleteSftpBookmarksExcept(keepKeys: List<String>)
}

@Dao
interface PersistentSessionDao {
    @Query("SELECT * FROM persistent_sessions ORDER BY createdAt ASC")
    suspend fun getAll(): List<PersistentSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: PersistentSessionEntity)

    /** Adds the sessions this phone does not know; one it knows keeps its own times. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIfAbsent(sessions: List<PersistentSessionEntity>): List<Long>

    @Query("DELETE FROM persistent_sessions WHERE serverId = :serverId AND tmuxName = :tmuxName")
    suspend fun delete(serverId: Int, tmuxName: String)

    @Query("DELETE FROM persistent_sessions WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Int)

    @Query("UPDATE persistent_sessions SET serverName = :serverName WHERE serverId = :serverId")
    suspend fun renameServer(serverId: Int, serverName: String)

    /** Re-keys one saved session after its tmux session was renamed on the host. */
    @Query("UPDATE persistent_sessions SET tmuxName = :newName WHERE serverId = :serverId AND tmuxName = :oldName")
    suspend fun rename(serverId: Int, oldName: String, newName: String)

    @Query("DELETE FROM persistent_sessions WHERE serverId NOT IN (:keepServerIds)")
    suspend fun deleteExceptServers(keepServerIds: List<Int>)
}

@Dao
interface FleetRunDao {
    @Query(
        "SELECT r.*, COUNT(h.serverId) AS hosts, COALESCE(SUM(h.status = 'Success'), 0) AS succeeded, " +
            "COALESCE(SUM(h.status = 'Running'), 0) AS running " +
            // Each host by its last attempt: a retried host counts once, as its retry ended.
            "FROM fleet_runs r LEFT JOIN fleet_run_hosts h ON h.runId = r.id AND h.attempt = " +
            "(SELECT MAX(l.attempt) FROM fleet_run_hosts l WHERE l.runId = h.runId AND l.serverId = h.serverId) " +
            "GROUP BY r.id ORDER BY r.startedAt DESC, r.id DESC"
    )
    fun summariesFlow(): Flow<List<FleetRunSummary>>

    /** The run's hosts by name, each host's attempts in order. */
    @Query("SELECT * FROM fleet_run_hosts WHERE runId = :runId ORDER BY serverName COLLATE NOCASE, serverId, attempt")
    suspend fun hostsFor(runId: Int): List<FleetRunHostEntity>

    /** [hostsFor], following the run as its hosts finish. */
    @Query("SELECT * FROM fleet_run_hosts WHERE runId = :runId ORDER BY serverName COLLATE NOCASE, serverId, attempt")
    fun hostsFlow(runId: Int): Flow<List<FleetRunHostEntity>>

    /**
     * Ends the hosts still "running" in [sources]' runs that started before [before]: their run
     * was cut off with its process, so it will never save their end itself.
     */
    @Query(
        "UPDATE fleet_run_hosts SET status = :status, note = :note WHERE status = 'Running' AND runId IN " +
            "(SELECT id FROM fleet_runs WHERE source IN (:sources) AND startedAt < :before)"
    )
    suspend fun endStaleHosts(before: Long, sources: List<String>, status: String, note: String): Int

    @Query("SELECT * FROM fleet_runs WHERE runKey = :runKey")
    suspend fun byKey(runKey: String): FleetRunEntity?

    @Query("SELECT * FROM fleet_runs ORDER BY startedAt DESC, id DESC")
    suspend fun allRuns(): List<FleetRunEntity>

    @Query("SELECT * FROM fleet_run_hosts ORDER BY runId, serverName COLLATE NOCASE, serverId, attempt")
    suspend fun allHosts(): List<FleetRunHostEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRun(run: FleetRunEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHosts(hosts: List<FleetRunHostEntity>)

    @Query("DELETE FROM fleet_run_hosts WHERE runId = :runId")
    suspend fun deleteHostsOf(runId: Int)

    @Query("DELETE FROM fleet_runs WHERE id = :runId")
    suspend fun deleteRunRow(runId: Int)

    /** Runs past the newest [keep], oldest last. */
    @Query("SELECT id FROM fleet_runs ORDER BY startedAt DESC, id DESC LIMIT -1 OFFSET :keep")
    suspend fun idsBeyond(keep: Int): List<Int>

    /** Runs with a host still running: clearing the history keeps them, they would save themselves again. */
    @Query("SELECT DISTINCT runId FROM fleet_run_hosts WHERE status = 'Running'")
    suspend fun runningRunIds(): List<Int>

    @Query("DELETE FROM fleet_run_hosts WHERE runId NOT IN (:keepRunIds)")
    suspend fun clearHostsExcept(keepRunIds: List<Int>)

    @Query("DELETE FROM fleet_runs WHERE id NOT IN (:keepRunIds)")
    suspend fun clearRunsExcept(keepRunIds: List<Int>)
}

@Dao
interface AutomationGrantDao {
    @Query("SELECT * FROM automation_grants ORDER BY createdAt DESC, id DESC")
    fun grantsFlow(): Flow<List<AutomationGrantEntity>>

    @Query("SELECT * FROM automation_grants WHERE tokenHash = :tokenHash")
    suspend fun byTokenHash(tokenHash: String): AutomationGrantEntity?

    @Query("SELECT * FROM automation_grants ORDER BY createdAt, id")
    suspend fun all(): List<AutomationGrantEntity>

    @Query("SELECT * FROM automation_grants WHERE id = :id")
    suspend fun byId(id: Int): AutomationGrantEntity?

    @Insert
    suspend fun insert(grant: AutomationGrantEntity): Long

    @Query("DELETE FROM automation_grants WHERE id = :id")
    suspend fun delete(id: Int)

    @Query("DELETE FROM automation_grants WHERE scriptId = :scriptId")
    suspend fun deleteForScript(scriptId: Int)

    @Query("UPDATE automation_grants SET lastUsedAt = :at WHERE id = :id")
    suspend fun markUsed(id: Int, at: Long)

    @Query("UPDATE automation_grants SET notify = :notify WHERE id = :id")
    suspend fun setNotify(id: Int, notify: String)

    /** A token's editable scope: its name and the hosts it may run on. The token and its script stay. */
    @Query("UPDATE automation_grants SET serverIds = :serverIds, label = :label WHERE id = :id")
    suspend fun updateScope(id: Int, serverIds: String, label: String)

    /** Points grant [id] at script [scriptId]; used only to re-point a token whose preset script was re-seeded under a new row id. */
    @Query("UPDATE automation_grants SET scriptId = :scriptId WHERE id = :id")
    suspend fun setScriptId(id: Int, scriptId: Int)
}

@Dao
interface AutomationUseDao {
    @Query("SELECT * FROM automation_uses WHERE grantId = :grantId ORDER BY at DESC, id DESC")
    fun usesFlow(grantId: Int): Flow<List<AutomationUseEntity>>

    @Query("SELECT * FROM automation_uses WHERE grantId = :grantId ORDER BY at DESC, id DESC")
    suspend fun usesOf(grantId: Int): List<AutomationUseEntity>

    @Query("SELECT * FROM automation_uses ORDER BY grantId, at DESC, id DESC")
    suspend fun all(): List<AutomationUseEntity>

    @Insert
    suspend fun insert(use: AutomationUseEntity): Long

    /**
     * Finishes the RUNNING use [id] (recorded when its run started): the final outcome lands
     * on that same row, only while it still says running, so a stale finish cannot overwrite
     * a newer use. Returns rows updated.
     */
    @Query("UPDATE automation_uses SET outcome = :outcome, detail = :detail, runKey = :runKey WHERE id = :id AND outcome = 'running'")
    suspend fun finishRunningUse(id: Long, outcome: String, detail: String, runKey: String?): Int

    /**
     * Ends RUNNING uses started before [before] (their process died mid-run, so their finish
     * never landed): conditional on the row still saying running, like [finishRunningUse].
     * Returns rows updated.
     */
    @Query("UPDATE automation_uses SET outcome = :outcome, detail = :detail WHERE outcome = 'running' AND at < :before")
    suspend fun finishStaleRunningUses(before: Long, outcome: String, detail: String): Int

    /** Keeps [grantId]'s newest [keep] uses. */
    @Query(
        "DELETE FROM automation_uses WHERE grantId = :grantId AND id NOT IN " +
            "(SELECT id FROM automation_uses WHERE grantId = :grantId ORDER BY at DESC, id DESC LIMIT :keep)"
    )
    suspend fun prune(grantId: Int, keep: Int)

    @Query("DELETE FROM automation_uses WHERE grantId = :grantId")
    suspend fun deleteForGrant(grantId: Int)

    /** The uses of [scriptId]'s grants, which go with the script. */
    @Query("DELETE FROM automation_uses WHERE grantId IN (SELECT id FROM automation_grants WHERE scriptId = :scriptId)")
    suspend fun deleteForScript(scriptId: Int)
}

@Dao
interface McpCallDao {
    @Query("SELECT * FROM mcp_calls ORDER BY at DESC, id DESC")
    fun callsFlow(): Flow<List<McpCallEntity>>

    @Insert
    suspend fun insert(call: McpCallEntity): Long

    @Query("SELECT * FROM mcp_calls ORDER BY at DESC, id DESC")
    suspend fun all(): List<McpCallEntity>

    @Query("DELETE FROM mcp_calls WHERE id NOT IN (SELECT id FROM mcp_calls ORDER BY at DESC, id DESC LIMIT :keep)")
    suspend fun prune(keep: Int)

    @Query("DELETE FROM mcp_calls")
    suspend fun clear()
}

@Dao
interface TunnelDao {
    @Query("SELECT * FROM tunnels ORDER BY name COLLATE NOCASE, id")
    fun tunnelsFlow(): Flow<List<TunnelEntity>>

    @Query("SELECT * FROM tunnels ORDER BY name COLLATE NOCASE, id")
    suspend fun getAll(): List<TunnelEntity>

    @Query("SELECT * FROM tunnels WHERE id = :id")
    suspend fun get(id: Int): TunnelEntity?

    /** The Wi-Fi networks tunnel [id]'s hosts dial directly on; null when there is no such tunnel. */
    @Query("SELECT directWifi FROM tunnels WHERE id = :id")
    suspend fun directWifi(id: Int): String?

    /** A Tailscale tunnel's node state, as stored (encrypted); null when there is no such tunnel. */
    @Query("SELECT nodeState FROM tunnels WHERE id = :id")
    suspend fun nodeState(id: Int): String?

    @Query("UPDATE tunnels SET nodeState = :state WHERE id = :id")
    suspend fun setNodeState(id: Int, state: String)

    @Insert
    suspend fun insert(tunnel: TunnelEntity): Long

    @Update
    suspend fun update(tunnel: TunnelEntity)

    @Query("DELETE FROM tunnels WHERE id = :id")
    suspend fun delete(id: Int)

    /** The hosts through tunnel [id], each with its linked jump host's address as it is now. */
    @Query(
        "SELECT s.id, s.name, s.host AS address, s.tunnelHost, s.proxyType, s.proxyHost, s.jumpHostId, " +
            "j.host AS jumpAddress, j.tunnelId AS jumpTunnelId, j.tunnelHost AS jumpTunnelHost " +
            "FROM servers s LEFT JOIN servers j ON j.id = s.jumpHostId WHERE s.tunnelId = :id ORDER BY s.name COLLATE NOCASE",
    )
    suspend fun serversThrough(id: Int): List<TunnelHostRow>

    @Query("SELECT id, name, address, tunnelHost FROM network_shares WHERE tunnelId = :id ORDER BY name COLLATE NOCASE")
    suspend fun sharesThrough(id: Int): List<TunnelUserRow>

    @Query("UPDATE servers SET tunnelHost = :tunnelHost WHERE id = :id")
    suspend fun setServerTunnelHost(id: Int, tunnelHost: String)

    @Query("UPDATE servers SET proxyHost = :proxyHost WHERE id = :id")
    suspend fun setServerProxyHost(id: Int, proxyHost: String)

    @Query("UPDATE network_shares SET tunnelHost = :tunnelHost WHERE id = :id")
    suspend fun setShareTunnelHost(id: Int, tunnelHost: String)
}

/** A host that goes through a tunnel, with what its connection starts at: its proxy or jump host, or itself. */
data class TunnelHostRow(
    val id: Int, val name: String, val address: String, val tunnelHost: String,
    val proxyType: String, val proxyHost: String, val jumpHostId: Int?,
    val jumpAddress: String?, val jumpTunnelId: Int?, val jumpTunnelHost: String?,
)

/** A network share that goes through a tunnel: its own [address] and the one through the tunnel. */
data class TunnelUserRow(val id: Int, val name: String, val address: String, val tunnelHost: String)

@Dao
interface FleetScheduleDao {
    @Query("SELECT * FROM fleet_schedules ORDER BY name COLLATE NOCASE ASC, id ASC")
    fun schedulesFlow(): Flow<List<FleetScheduleEntity>>

    @Query("SELECT * FROM fleet_schedules ORDER BY name COLLATE NOCASE ASC, id ASC")
    suspend fun all(): List<FleetScheduleEntity>

    @Query("SELECT * FROM fleet_schedules WHERE id = :id")
    suspend fun byId(id: Int): FleetScheduleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(schedule: FleetScheduleEntity): Long

    @Query("UPDATE fleet_schedules SET nextRunAt = :nextRunAt WHERE id = :id")
    suspend fun setNextRun(id: Int, nextRunAt: Long?)

    @Query("UPDATE fleet_schedules SET lastRunAt = :at, lastOutcome = :outcome, lastDetail = :detail, lastRunKey = :runKey WHERE id = :id")
    suspend fun recordRun(id: Int, at: Long, outcome: String, detail: String, runKey: String?)

    /**
     * [recordRun] only while the schedule still shows the RUNNING marker of the run identified
     * by [expectedRunKey] (both null counts: a marker written before run keys were recorded):
     * a stale-marker reconcile reading its snapshot then cannot overwrite the outcome the
     * finish already recorded between the snapshot and this write. Returns rows updated.
     */
    @Query(
        "UPDATE fleet_schedules SET lastRunAt = :at, lastOutcome = :outcome, lastDetail = :detail, lastRunKey = :runKey " +
            "WHERE id = :id AND lastOutcome = 'running' AND ((:expectedRunKey IS NULL AND lastRunKey IS NULL) OR lastRunKey = :expectedRunKey)",
    )
    suspend fun recordRunIfRunning(id: Int, at: Long, outcome: String, detail: String, runKey: String?, expectedRunKey: String?): Int

    /**
     * [recordRun] only while the schedule does NOT show a live RUNNING marker: a concurrent
     * attempt that lost the claim records its refusal this way, so it can never overwrite the
     * running run's marker (its own finish lands conditionally over that marker). Returns rows updated.
     */
    @Query(
        "UPDATE fleet_schedules SET lastRunAt = :at, lastOutcome = :outcome, lastDetail = :detail, lastRunKey = :runKey " +
            "WHERE id = :id AND (lastOutcome IS NULL OR lastOutcome != 'running')",
    )
    suspend fun recordRunIfNotRunning(id: Int, at: Long, outcome: String, detail: String, runKey: String?): Int


    @Query("UPDATE fleet_schedules SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Int, enabled: Boolean)

    @Query("DELETE FROM fleet_schedules WHERE id = :id")
    suspend fun delete(id: Int)
}

@Dao
interface FleetTargetSetDao {
    @Query("SELECT * FROM fleet_target_sets ORDER BY name COLLATE NOCASE ASC, id ASC")
    fun setsFlow(): Flow<List<FleetTargetSetEntity>>

    @Query("SELECT * FROM fleet_target_sets ORDER BY name COLLATE NOCASE ASC, id ASC")
    suspend fun all(): List<FleetTargetSetEntity>

    @Query("SELECT * FROM fleet_target_sets WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun byName(name: String): FleetTargetSetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(set: FleetTargetSetEntity): Long

    @Query("DELETE FROM fleet_target_sets WHERE id = :id")
    suspend fun delete(id: Int)
}

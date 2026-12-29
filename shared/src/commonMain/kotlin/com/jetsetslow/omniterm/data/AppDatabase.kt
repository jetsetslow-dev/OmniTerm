package com.jetsetslow.omniterm.data

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

@Database(
    entities = [
        ServerEntity::class,
        MetricHistoryEntity::class,
        SshKeyEntity::class,
        CredentialProfileEntity::class,
        AlertRuleEntity::class,
        ActiveAlertEntity::class,
        AlertHistoryEntity::class,
        QuickScriptEntity::class,
        WolTargetEntity::class,
        NetworkShareEntity::class,
        AppSettingEntity::class,
        PersistentSessionEntity::class,
        PortForwardEntity::class,
        StackRegistryEntity::class,
        TelnetHostEntity::class,
        KubeClusterEntity::class,
        SnmpDeviceEntity::class,
        ProxmoxServerEntity::class,
        FleetRunEntity::class,
        FleetRunHostEntity::class,
        AutomationGrantEntity::class,
        McpCallEntity::class,
        TunnelEntity::class,
        AutomationUseEntity::class,
        FleetTargetSetEntity::class,
        FleetScheduleEntity::class,
        AnsiblePlaybookEntity::class,
        TerraformConfigEntity::class,
    ],
    // NOTE: bump this whenever any @Entity schema changes, and add a real Migration for the bump.
    // Schemas are exported to app/schemas/ (committed) so migrations can be written and tested
    // against the exact prior shape. Versions ≤7 predate schema export (several v5 builds shipped
    // with differing schemas), so upgrades from those still fall back to a destructive wipe — but
    // from v8 on, a version bump without a Migration must fail loudly instead of deleting data.
    version = 41,
    exportSchema = true
)
@ConstructedBy(AppDatabaseConstructor::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun serverDao(): ServerDao
    abstract fun metricHistoryDao(): MetricHistoryDao
    abstract fun sshKeyDao(): SshKeyDao
    abstract fun credentialProfileDao(): CredentialProfileDao
    abstract fun alertRuleDao(): AlertRuleDao
    abstract fun activeAlertDao(): ActiveAlertDao
    abstract fun alertHistoryDao(): AlertHistoryDao
    abstract fun quickScriptDao(): QuickScriptDao
    abstract fun wolTargetDao(): WolTargetDao
    abstract fun networkShareDao(): NetworkShareDao
    abstract fun appSettingDao(): AppSettingDao
    abstract fun persistentSessionDao(): PersistentSessionDao
    abstract fun portForwardDao(): PortForwardDao
    abstract fun stackRegistryDao(): StackRegistryDao
    abstract fun telnetHostDao(): TelnetHostDao
    abstract fun kubeClusterDao(): KubeClusterDao
    abstract fun snmpDeviceDao(): SnmpDeviceDao
    abstract fun proxmoxServerDao(): ProxmoxServerDao
    abstract fun fleetRunDao(): FleetRunDao
    abstract fun automationGrantDao(): AutomationGrantDao
    abstract fun mcpCallDao(): McpCallDao
    abstract fun tunnelDao(): TunnelDao
    abstract fun automationUseDao(): AutomationUseDao
    abstract fun fleetTargetSetDao(): FleetTargetSetDao
    abstract fun fleetScheduleDao(): FleetScheduleDao
    abstract fun ansiblePlaybookDao(): AnsiblePlaybookDao
    abstract fun terraformConfigDao(): TerraformConfigDao

    companion object : OpenDatabase() {
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE servers ADD COLUMN proxyKeyAlias TEXT")
            }
        }

        // The backup-jobs feature was removed before it ever shipped a UI; drop its table.
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("DROP TABLE IF EXISTS backup_jobs")
            }
        }

        // Persistent (tmux-backed) sessions: per-server opt-in flag.
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE servers ADD COLUMN persistentSession INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Track live tmux sessions so they can be re-offered after an app restart.
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS persistent_sessions (" +
                        "tmuxName TEXT NOT NULL PRIMARY KEY, " +
                        "serverId INTEGER NOT NULL, " +
                        "serverName TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)"
                )
            }
        }

        // WoL targets gain an optional host IP, used to ping for live online status.
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE wol_targets ADD COLUMN ipAddress TEXT NOT NULL DEFAULT ''")
            }
        }

        // Scripts and alert rules gain a free-text notes/comment field for documentation.
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE quick_scripts ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE alert_rules ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
            }
        }

        // Saved LAN/network share profiles for SMB/FTP/SFTP/NFS/WebDAV discovery and access metadata.
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE credential_profiles ADD COLUMN groupName TEXT NOT NULL DEFAULT 'General'")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS network_shares (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "protocol TEXT NOT NULL, " +
                        "address TEXT NOT NULL, " +
                        "port INTEGER NOT NULL, " +
                        "sharePath TEXT NOT NULL, " +
                        "workgroup TEXT NOT NULL, " +
                        "username TEXT NOT NULL, " +
                        "password TEXT NOT NULL, " +
                        "authProfileId INTEGER, " +
                        "anonymous INTEGER NOT NULL, " +
                        "notes TEXT NOT NULL, " +
                        "lastChecked INTEGER NOT NULL, " +
                        "lastStatus TEXT NOT NULL)"
                )
            }
        }

        // WebDAV shares gain an explicit TLS flag; backfill from the old port heuristic (443/8443
        // were treated as https) so existing shares keep connecting exactly as before.
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE network_shares ADD COLUMN useHttps INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("UPDATE network_shares SET useHttps = 1 WHERE UPPER(protocol) = 'WEBDAV' AND port IN (443, 8443)")
            }
        }

        // Per-server SSH agent forwarding (ssh -A) opt-in + saved port-forward tunnels.
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE servers ADD COLUMN agentForwarding INTEGER NOT NULL DEFAULT 0")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS port_forwards (" +
                        "id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, " +
                        "serverId INTEGER NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "kind TEXT NOT NULL DEFAULT 'local', " +
                        "bindHost TEXT NOT NULL DEFAULT '127.0.0.1', " +
                        "bindPort INTEGER NOT NULL, " +
                        "destHost TEXT NOT NULL DEFAULT '', " +
                        "destPort INTEGER NOT NULL DEFAULT 0, " +
                        "autoStart INTEGER NOT NULL DEFAULT 0)"
                )
            }
        }

        // App-side registry of compose stacks, so a stack downed via `compose down` (containers
        // and networks removed — the daemon keeps no record) can still be listed and brought up.
        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS stack_registry (" +
                        "id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, " +
                        "serverId INTEGER NOT NULL, " +
                        "runtime TEXT NOT NULL, " +
                        "project TEXT NOT NULL, " +
                        "workingDir TEXT NOT NULL, " +
                        "configFiles TEXT NOT NULL, " +
                        "lastSeenAt INTEGER NOT NULL)"
                )
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_stack_registry_serverId_runtime_project " +
                        "ON stack_registry (serverId, runtime, project)"
                )
            }
        }

        // One rule can have one live incident per concrete host. Keep the newest legacy row before
        // enforcing that identity; older builds could race manual and periodic telemetry probes.
        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "DELETE FROM active_alerts WHERE id NOT IN (" +
                        "SELECT MAX(id) FROM active_alerts GROUP BY ruleId, serverId)"
                )
                connection.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_active_alerts_ruleId_serverId " +
                        "ON active_alerts (ruleId, serverId)"
                )
            }
        }

        // Preset rows get a stable presetKey so the "default presets" toggles can remove exactly
        // what they seeded even after the user edits one. Back-stamping is deliberately gated by
        // the corresponding setting: a matching name/category or fleet-wide metric is not proof
        // that a row belongs to OmniTerm when that preset family was disabled.
        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE quick_scripts ADD COLUMN presetKey TEXT")
                connection.execSQL("ALTER TABLE alert_rules ADD COLUMN presetKey TEXT")
                // "Backgrounded since" for saved tmux sessions. Existing rows have never been
                // observed being backgrounded, so seed them from createdAt rather than "now",
                // which would falsely show every restored session as just-backgrounded.
                connection.execSQL("ALTER TABLE persistent_sessions ADD COLUMN backgroundedAt INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("UPDATE persistent_sessions SET backgroundedAt = createdAt WHERE backgroundedAt = 0")

                // Fleet presets used to be on by default without persisting a setting. Preserve
                // that state only when a recognisable legacy fleet row exists. A stored false
                // value wins because INSERT OR IGNORE never overwrites the user's choice.
                connection.execSQL(
                    "INSERT OR IGNORE INTO app_settings (`key`, value) " +
                        "SELECT 'fleet_presets', 'true' WHERE EXISTS (" +
                        "SELECT 1 FROM quick_scripts WHERE category = 'Fleet' AND name IN (" +
                        LEGACY_SCRIPT_PRESET_KEYS
                            .filter { it.familySetting == "fleet_presets" }
                            .joinToString(",") { "'${it.name.replace("'", "''")}'" } +
                        "))"
                )
                for (preset in LEGACY_SCRIPT_PRESET_KEYS) {
                    connection.execSQL(
                        "UPDATE quick_scripts SET presetKey = ? " +
                            "WHERE presetKey IS NULL AND name = ? AND category = ? " +
                            "AND EXISTS (SELECT 1 FROM app_settings WHERE `key` = ? AND value = 'true')",
                        listOf(preset.key, preset.name, preset.category, preset.familySetting),
                    )
                }
                for (preset in LEGACY_RULE_PRESETS) {
                    connection.execSQL(
                        "UPDATE alert_rules SET presetKey = ? " +
                            "WHERE presetKey IS NULL AND serverId = 0 AND metricName = ? " +
                            "AND mountPoint = '/' AND thresholdValue = ? AND severity = ? " +
                            "AND triggerWindow = '5m' AND enabled = 1 AND notes = '' " +
                            "AND EXISTS (SELECT 1 FROM app_settings " +
                            "WHERE `key` = 'alert_presets' AND value = 'true')",
                        listOf(
                            preset.key,
                            preset.metric,
                            preset.threshold,
                            preset.severity,
                        ),
                    )
                }
            }
        }

        // Temperature is optional because many VMs, containers, and remote OSes expose no sensor.
        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE metric_history ADD COLUMN cpuTemperatureC REAL")
            }
        }

        // metric_history was never indexed, so every widget/monitoring read grouped and re-probed
        // it with full scans whose cost tracks retained history (7 days by default), not fleet
        // size. Past the widget's 8s load budget that turned into a stuck "Saving…" during widget
        // configuration. The index name must match what Room generates for the entity declaration,
        // or the exported-schema validation fails. Measured at 150k rows: 469s -> 0.008s.
        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_metric_history_serverId_timestamp` " +
                        "ON `metric_history` (`serverId`, `timestamp`)"
                )
            }
        }

        // Saved tmux sessions become keyed by host and name: a session attached from a host's own
        // list keeps the user's name, and two hosts can each have a "main". `adopted` marks those
        // attached sessions. SQLite cannot change a primary key in place, so the table is rebuilt.
        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `persistent_sessions_new` (" +
                        "`tmuxName` TEXT NOT NULL, `serverId` INTEGER NOT NULL, `serverName` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `backgroundedAt` INTEGER NOT NULL, " +
                        "`adopted` INTEGER NOT NULL, PRIMARY KEY(`serverId`, `tmuxName`))"
                )
                connection.execSQL(
                    "INSERT INTO `persistent_sessions_new` " +
                        "(tmuxName, serverId, serverName, createdAt, backgroundedAt, adopted) " +
                        "SELECT tmuxName, serverId, serverName, createdAt, backgroundedAt, 0 FROM `persistent_sessions`"
                )
                connection.execSQL("DROP TABLE `persistent_sessions`")
                connection.execSQL("ALTER TABLE `persistent_sessions_new` RENAME TO `persistent_sessions`")
            }
        }

        // TLS expiry and URL check rules name what they connect to, and Telnet connections can be saved.
        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE alert_rules ADD COLUMN target TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE ssh_keys ADD COLUMN certificate TEXT NOT NULL DEFAULT ''")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `telnet_hosts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `host` TEXT NOT NULL, `port` INTEGER NOT NULL)"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `kube_clusters` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `server` TEXT NOT NULL, `caPem` TEXT NOT NULL, `clientCertPem` TEXT NOT NULL, " +
                        "`clientKeyPem` TEXT NOT NULL, `token` TEXT NOT NULL, `namespace` TEXT NOT NULL)"
                )
            }
        }

        // A rule's runbook: the saved script its notification offers to run (null: none).
        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE alert_rules ADD COLUMN runbookScriptId INTEGER DEFAULT NULL")
            }
        }

        // Fleet run history: one row per run and one per host in it.
        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `fleet_runs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`runKey` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `finishedAt` INTEGER NOT NULL, " +
                        "`command` TEXT NOT NULL, `scriptName` TEXT, `source` TEXT NOT NULL)"
                )
                connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_fleet_runs_runKey` ON `fleet_runs` (`runKey`)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `fleet_run_hosts` (`runId` INTEGER NOT NULL, `serverId` INTEGER NOT NULL, " +
                        "`serverName` TEXT NOT NULL, `status` TEXT NOT NULL, `note` TEXT, `output` TEXT NOT NULL, " +
                        "`truncated` INTEGER NOT NULL, PRIMARY KEY(`runId`, `serverId`))"
                )
            }
        }

        // Automation grants: which saved script other apps may run, where, by token hash.
        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `automation_grants` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`scriptId` INTEGER NOT NULL, `serverIds` TEXT NOT NULL, `tokenHash` TEXT NOT NULL, " +
                        "`label` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `lastUsedAt` INTEGER)"
                )
                connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_automation_grants_tokenHash` ON `automation_grants` (`tokenHash`)")
            }
        }

        // The record of calls AI assistants made to the MCP server.
        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `mcp_calls` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`at` INTEGER NOT NULL, `client` TEXT NOT NULL, `tool` TEXT NOT NULL, " +
                        "`outcome` TEXT NOT NULL, `detail` TEXT NOT NULL)"
                )
            }
        }

        // Per-host tunnels: the tunnels the user set up, and which one each host goes through.
        private val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `tunnels` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `kind` TEXT NOT NULL, `config` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                connection.execSQL("ALTER TABLE `servers` ADD COLUMN `tunnelId` INTEGER")
                connection.execSQL("ALTER TABLE `servers` ADD COLUMN `tunnelHost` TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * Hosts can link a saved host as their jump host. A host whose SSH jump fields name exactly
         * one saved host (see [JumpHostLinks.migrationLinks]) is linked to it; any other stays manual.
         */
        private val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `servers` ADD COLUMN `jumpHostId` INTEGER")
                JumpHostLinks.linkExistingJumpHosts(connection)
            }
        }

        /** An SNMP device and a Proxmox server may use a saved host's address and tunnel; rows saved before keep their own. */
        private val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `snmp_devices` ADD COLUMN `hostId` INTEGER")
                connection.execSQL("ALTER TABLE `proxmox_servers` ADD COLUMN `hostId` INTEGER")
            }
        }

        /** A credential profile may hold a sudo password; an SFTP share may use a saved host's address and login. */
        private val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `credential_profiles` ADD COLUMN `sudoPassword` TEXT")
                connection.execSQL("ALTER TABLE `network_shares` ADD COLUMN `hostId` INTEGER")
                HomeWifiMigration.run(connection)
            }
        }

        /** Kubernetes clusters and Telnet hosts can go through a VPN tunnel; rows saved before go direct. */
        private val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `kube_clusters` ADD COLUMN `tunnelId` INTEGER")
                connection.execSQL("ALTER TABLE `telnet_hosts` ADD COLUMN `tunnelId` INTEGER")
            }
        }

        /** Wake-on-LAN targets gain an optional SecureOn password; rows saved before have none. */
        private val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `wol_targets` ADD COLUMN `secureOnPassword` TEXT")
            }
        }

        /** Ansible playbooks and Terraform configs (Fleet automation) start empty. */
        private val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ansible_playbooks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `controlHostId` INTEGER NOT NULL, `targetGroup` TEXT NOT NULL, " +
                        "`rawYaml` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `terraform_configs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `controlHostId` INTEGER NOT NULL, `mainTf` TEXT NOT NULL, " +
                        "`variablesTf` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
            }
        }

        /** Every host saved before is in Fleet, as it was, until the user leaves it out. */
        private val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `servers` ADD COLUMN `inFleet` INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * A Fleet retry is the run's next attempt on the hosts it runs again, kept beside the
         * earlier ones, so a host's results are told apart by their attempt too: every result saved
         * before is the first. A run keeps how it ran, for its retries; a run saved before ran,
         * as far as anything knows, plainly, every host at once.
         */
        private val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `fleet_runs` ADD COLUMN `inTmux` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `fleet_runs` ADD COLUMN `batchSize` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `fleet_runs` ADD COLUMN `stopOnFailure` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `fleet_runs` ADD COLUMN `failurePercent` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `fleet_runs` ADD COLUMN `timeoutMs` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `fleet_run_hosts_new` (`runId` INTEGER NOT NULL, `serverId` INTEGER NOT NULL, " +
                        "`attempt` INTEGER NOT NULL, `serverName` TEXT NOT NULL, `status` TEXT NOT NULL, `note` TEXT, " +
                        "`output` TEXT NOT NULL, `truncated` INTEGER NOT NULL, PRIMARY KEY(`runId`, `serverId`, `attempt`))"
                )
                connection.execSQL(
                    "INSERT INTO `fleet_run_hosts_new` (`runId`, `serverId`, `attempt`, `serverName`, `status`, `note`, `output`, `truncated`) " +
                        "SELECT `runId`, `serverId`, 1, `serverName`, `status`, `note`, `output`, `truncated` FROM `fleet_run_hosts`"
                )
                connection.execSQL("DROP TABLE `fleet_run_hosts`")
                connection.execSQL("ALTER TABLE `fleet_run_hosts_new` RENAME TO `fleet_run_hosts`")
            }
        }

        /**
         * Network shares take a VPN tunnel as hosts do. Every share saved before connects directly,
         * as it did: no tunnel, and no address through one. Every host keeps being checked by
         * itself, as before, until the user turns that off, and an open alert, or one in the
         * history, has never been paused.
         */
        private val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `network_shares` ADD COLUMN `tunnelId` INTEGER")
                connection.execSQL("ALTER TABLE `network_shares` ADD COLUMN `tunnelHost` TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE `servers` ADD COLUMN `autoRefresh` INTEGER NOT NULL DEFAULT 1")
                for (table in listOf("active_alerts", "alert_history")) {
                    connection.execSQL("ALTER TABLE `$table` ADD COLUMN `pausedAt` INTEGER NOT NULL DEFAULT 0")
                    connection.execSQL("ALTER TABLE `$table` ADD COLUMN `resumedAt` INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        /** How many pings each Ping check sends: one, as before, until the user picks more. */
        private val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `alert_rules` ADD COLUMN `pingCount` INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * Each host remembers its tmux control-mode choice, and each saved tmux session the mode it
         * was started in. Both start unknown (NULL): a host follows Settings' default, and a session
         * saved before resumes in its host's mode.
         */
        private val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `servers` ADD COLUMN `tmuxControlMode` INTEGER")
                connection.execSQL("ALTER TABLE `persistent_sessions` ADD COLUMN `controlMode` INTEGER")
            }
        }

        // Runs other apps and AI assistants start, as they run: each automation token's
        // notification choice and use history, and the run each AI assistant call started. Hosts'
        // tags, Fleet's saved target sets and schedules, the file a Fleet push sent, and whether a
        // Fleet run used sudo. Whether an alert rule runs its runbook on its own, and the run an
        // incident's runbook made. The Wi-Fi networks a tunnel is not needed on, and a Tailscale
        // tunnel's node state. A Backup Age rule's repository password, encrypted.
        private val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `automation_grants` ADD COLUMN `notify` TEXT NOT NULL DEFAULT 'failures'")
                connection.execSQL("ALTER TABLE `mcp_calls` ADD COLUMN `runKey` TEXT")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `automation_uses` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`grantId` INTEGER NOT NULL, `at` INTEGER NOT NULL, `outcome` TEXT NOT NULL, " +
                        "`detail` TEXT NOT NULL, `runKey` TEXT)"
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS `index_automation_uses_grantId_at` ON `automation_uses` (`grantId`, `at`)")
                connection.execSQL("ALTER TABLE `servers` ADD COLUMN `tags` TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE `tunnels` ADD COLUMN `directWifi` TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE `tunnels` ADD COLUMN `nodeState` TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE `fleet_runs` ADD COLUMN `pushedFile` TEXT")
                connection.execSQL("ALTER TABLE `fleet_runs` ADD COLUMN `sudo` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `alert_rules` ADD COLUMN `runbookAuto` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `alert_rules` ADD COLUMN `runbookNotify` TEXT NOT NULL DEFAULT 'failures'")
                connection.execSQL("ALTER TABLE `alert_rules` ADD COLUMN `secret` TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE `active_alerts` ADD COLUMN `runbookRunKey` TEXT")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `fleet_schedules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `scriptId` INTEGER NOT NULL, `mode` TEXT NOT NULL, `serverIds` TEXT NOT NULL, " +
                        "`groups` TEXT NOT NULL, `tags` TEXT NOT NULL, `allTags` INTEGER NOT NULL, `repeat` TEXT NOT NULL, " +
                        "`everyMinutes` INTEGER NOT NULL, `minuteOfDay` INTEGER NOT NULL, `dayOfWeek` INTEGER NOT NULL, " +
                        "`enabled` INTEGER NOT NULL, `notify` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `nextRunAt` INTEGER, " +
                        "`lastRunAt` INTEGER, `lastOutcome` TEXT, `lastDetail` TEXT NOT NULL, `lastRunKey` TEXT)"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `fleet_target_sets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `mode` TEXT NOT NULL, `serverIds` TEXT NOT NULL, `groups` TEXT NOT NULL, " +
                        "`tags` TEXT NOT NULL, `allTags` INTEGER NOT NULL)"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `snmp_devices` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `host` TEXT NOT NULL, `port` INTEGER NOT NULL, `version` INTEGER NOT NULL, " +
                        "`community` TEXT NOT NULL, `user` TEXT NOT NULL, `authProtocol` TEXT NOT NULL, " +
                        "`authPassword` TEXT NOT NULL, `privProtocol` TEXT NOT NULL, `privPassword` TEXT NOT NULL, " +
                        "`tunnelId` INTEGER, `notes` TEXT NOT NULL)"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `proxmox_servers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `host` TEXT NOT NULL, `port` INTEGER NOT NULL, `tokenId` TEXT NOT NULL, " +
                        "`tokenSecret` TEXT NOT NULL, `fingerprint` TEXT NOT NULL, `tunnelId` INTEGER, " +
                        "`tunnelHost` TEXT NOT NULL, `notes` TEXT NOT NULL)"
                )
            }
        }

        private data class LegacyScriptPreset(
            val key: String,
            val name: String,
            val category: String,
            val familySetting: String,
        )

        /** Seeded identities for rows created before the presetKey column existed. */
        private val LEGACY_SCRIPT_PRESET_KEYS = listOf(
            LegacyScriptPreset("fleet.cpu", "CPU/RAM", "Fleet", "fleet_presets"),
            LegacyScriptPreset("fleet.disk", "Disk", "Fleet", "fleet_presets"),
            LegacyScriptPreset("fleet.processes", "Processes", "Fleet", "fleet_presets"),
            LegacyScriptPreset("fleet.services", "Failed services", "Fleet", "fleet_presets"),
            LegacyScriptPreset("fleet.syslog", "Syslog errors", "Fleet", "fleet_presets"),
            LegacyScriptPreset("fleet.containers", "Containers", "Fleet", "fleet_presets"),
            LegacyScriptPreset("fleet.ports", "Listening ports", "Fleet", "fleet_presets"),
            LegacyScriptPreset("fleet.kernel", "Kernel", "Fleet", "fleet_presets"),
            LegacyScriptPreset("homelab.pve_vms", "PVE: list VMs", "Proxmox", "homelab_presets"),
            LegacyScriptPreset("homelab.pve_containers", "PVE: list containers", "Proxmox", "homelab_presets"),
            LegacyScriptPreset("homelab.pve_cluster", "PVE: cluster status", "Proxmox", "homelab_presets"),
            LegacyScriptPreset("homelab.pve_storage", "PVE: storage status", "Proxmox", "homelab_presets"),
            LegacyScriptPreset("homelab.pve_start_vm", "PVE: start VM <id>", "Proxmox", "homelab_presets"),
            LegacyScriptPreset("homelab.pve_stop_vm", "PVE: stop VM <id>", "Proxmox", "homelab_presets"),
            LegacyScriptPreset("homelab.casaos_status", "CasaOS: status", "CasaOS", "homelab_presets"),
            LegacyScriptPreset("homelab.casaos_restart", "CasaOS: restart", "CasaOS", "homelab_presets"),
            LegacyScriptPreset("homelab.casaos_version", "CasaOS: version", "CasaOS", "homelab_presets"),
            LegacyScriptPreset("homelab.ha_info", "HA: info", "Home Assistant", "homelab_presets"),
            LegacyScriptPreset("homelab.ha_core_logs", "HA: core logs", "Home Assistant", "homelab_presets"),
            LegacyScriptPreset("homelab.ha_restart_core", "HA: restart core", "Home Assistant", "homelab_presets"),
            LegacyScriptPreset("homelab.ha_supervisor_logs", "HA: supervisor logs", "Home Assistant", "homelab_presets"),
            LegacyScriptPreset("homelab.temperature", "Temperature", "Linux", "homelab_presets"),
            LegacyScriptPreset("homelab.updates", "Updates available", "Homelab", "homelab_presets"),
            LegacyScriptPreset("homelab.reboot_required", "Reboot required?", "Homelab", "homelab_presets"),
            LegacyScriptPreset("homelab.top_cpu", "Top 10 by CPU", "Homelab", "homelab_presets"),
            LegacyScriptPreset("homelab.docker_stats", "Docker stats", "Homelab", "homelab_presets"),
            LegacyScriptPreset("homelab.disk_usage", "Disk usage", "Homelab", "homelab_presets"),
        )

        private data class LegacyRulePreset(
            val key: String,
            val metric: String,
            val threshold: Float,
            val severity: String,
        )

        /** Exact pristine alert identities predating presetKey. */
        private val LEGACY_RULE_PRESETS = listOf(
            LegacyRulePreset("alert.cpu", "CPU Usage", 90f, "CRITICAL"),
            LegacyRulePreset("alert.memory", "Memory Usage", 90f, "CRITICAL"),
            LegacyRulePreset("alert.disk", "Disk Usage", 90f, "WARNING"),
            LegacyRulePreset("alert.latency", "Latency", 250f, "WARNING"),
        )

        /** Complete non-destructive migration chain for builders and schema regression tests. */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
            MIGRATION_29_30,
            MIGRATION_30_31,
            MIGRATION_31_32,
            MIGRATION_32_33,
            MIGRATION_33_34,
            MIGRATION_34_35,
            MIGRATION_35_36,
            MIGRATION_36_37,
            MIGRATION_37_38,
            MIGRATION_38_39,
            MIGRATION_39_40,
            MIGRATION_40_41,
        )
    }
}

/** Room writes the implementation for each platform. */
@Suppress("KotlinNoActualForExpect")
expect object AppDatabaseConstructor : RoomDatabaseConstructor<AppDatabase> {
    override fun initialize(): AppDatabase
}

/** The one open database of the app. How it is opened, and where its file is, differs per platform. */
expect open class OpenDatabase()

/** The settings every platform opens the database with. */
internal fun RoomDatabase.Builder<AppDatabase>.withMigrations(): RoomDatabase.Builder<AppDatabase> =
    // Destructive only for the un-exported legacy versions; never for v8+.
    fallbackToDestructiveMigrationFrom(dropAllTables = true, 1, 2, 3, 4, 5, 6, 7)
        .addMigrations(*AppDatabase.ALL_MIGRATIONS)

package com.jetsetslow.omniterm.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    private companion object {
        /** Keep in step with AppDatabase's @Database(version = …). */
        const val CURRENT_VERSION = 41
    }

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
    )

    @Test
    fun everyExportedSchemaFromVersionEightMigratesToCurrent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (startVersion in 8 until CURRENT_VERSION) {
            val databaseName = "migration-$startVersion-to-$CURRENT_VERSION"
            context.deleteDatabase(databaseName)
            helper.createDatabase(databaseName, startVersion).close()
            helper.runMigrationsAndValidate(
                databaseName,
                CURRENT_VERSION,
                true,
                *AppDatabase.ALL_MIGRATIONS,
            ).close()
            context.deleteDatabase(databaseName)
        }
    }

    /**
     * Presets seeded before the presetKey column existed must be back-stamped, otherwise the
     * "default presets" toggles could no longer recognise (and therefore reset or remove) them.
     * User-created rows must keep a null key so the toggles never delete them.
     */
    @Test
    fun migrationToTwentyBackStampsSeededPresetsAndLeavesUserRowsAlone() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-19-preset-keys"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 19).use { db ->
            // Fleet presets had an implicit-on legacy default. Homelab is explicitly disabled:
            // even an exact homelab identity must remain a user-owned row.
            db.execSQL(
                "INSERT INTO quick_scripts " +
                    "(id, emoji, name, command, color, longRunning, category, sortOrder, " +
                    "availableForQuick, availableForFleet, targetOs, targetSystem, notes) VALUES " +
                    "(1, 'DSK', 'Disk', 'df -h', 'cyan', 0, 'Fleet', 1, 0, 1, 'Any', 'Any', ''), " +
                    "(2, 'CPU', 'CPU/RAM', 'my edited command', 'cyan', 0, 'Fleet', 0, 0, 1, 'Any', 'Any', ''), " +
                    "(3, 'OWN', 'My script', 'echo hi', 'green', 0, 'General', 0, 1, 0, 'Any', 'Any', ''), " +
                    "(4, 'TMP', 'Temperature', 'my own sensor script', 'green', 0, 'General', 0, 1, 0, 'Any', 'Any', ''), " +
                    "(5, 'TMP', 'Temperature', 'legacy preset command', 'red', 0, 'Linux', 0, 1, 0, 'Any', 'Any', '')"
            )
            db.execSQL(
                "INSERT INTO app_settings (`key`, value) VALUES " +
                    "('homelab_presets', 'false'), ('alert_presets', 'true')"
            )
            db.execSQL(
                "INSERT INTO alert_rules " +
                    "(id, serverId, metricName, mountPoint, thresholdValue, severity, triggerWindow, enabled, notes) VALUES " +
                    "(1, 0, 'CPU Usage', '/', 90.0, 'CRITICAL', '5m', 1, ''), " +
                    "(2, 4, 'CPU Usage', '/', 90.0, 'CRITICAL', '5m', 1, ''), " +
                    "(3, 0, 'CPU Usage', '/', 75.0, 'CRITICAL', '5m', 1, '')"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT id, presetKey FROM quick_scripts ORDER BY id").use { cursor ->
                cursor.moveToFirst()
                assertEquals("fleet.disk", cursor.getString(1))
                cursor.moveToNext()
                // Edited command still gets stamped: identity is the seeded name + category.
                assertEquals("fleet.cpu", cursor.getString(1))
                cursor.moveToNext()
                assertEquals(null, cursor.getString(1))
                cursor.moveToNext()
                // Shares the "Temperature" preset name but sits in General, so it stays the user's:
                // stamping it would let a later "disable presets" delete their own script.
                assertEquals(null, cursor.getString(1))
                cursor.moveToNext()
                // The family was off, so even an exact category/name match remains unowned.
                assertEquals(null, cursor.getString(1))
            }
            // Only the exact pristine fleet-wide rule is a preset. A per-host rule and an edited
            // fleet-wide threshold are both user-owned.
            db.query("SELECT id, presetKey FROM alert_rules ORDER BY id").use { cursor ->
                cursor.moveToFirst()
                assertEquals("alert.cpu", cursor.getString(1))
                cursor.moveToNext()
                assertEquals(null, cursor.getString(1))
                cursor.moveToNext()
                assertEquals(null, cursor.getString(1))
            }
            db.query("SELECT value FROM app_settings WHERE `key` = 'fleet_presets'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("true", cursor.getString(0))
            }
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToNineteenDeduplicatesLiveIncidentsBeforeAddingUniqueIdentity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-18-alert-dedup"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 18).use { db ->
            val values = "1, 7, 'CPU Usage', 99.0, 80.0, 'CRITICAL', 1000, 0, 0"
            db.execSQL(
                "INSERT INTO active_alerts " +
                    "(id, ruleId, serverId, metricName, currentValue, thresholdValue, severity, triggeredTime, acknowledged, mutedUntil) " +
                    "VALUES (10, $values)"
            )
            db.execSQL(
                "INSERT INTO active_alerts " +
                    "(id, ruleId, serverId, metricName, currentValue, thresholdValue, severity, triggeredTime, acknowledged, mutedUntil) " +
                    "VALUES (11, $values)"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT COUNT(*), MAX(id) FROM active_alerts WHERE ruleId = 1 AND serverId = 7").use { cursor ->
                cursor.moveToFirst()
                assertEquals(1, cursor.getInt(0))
                assertEquals(11, cursor.getInt(1))
            }
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToTwentyOnePreservesMetricsAndAddsNullableTemperature() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-20-temperature-history"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 20).use { db ->
            db.execSQL(
                "INSERT INTO metric_history " +
                    "(id, serverId, timestamp, cpuUsage, ramUsage, diskUsage, latency, networkIn, networkOut) " +
                    "VALUES (1, 7, 1234, 11.0, 22.0, 33.0, 44, 55.0, 66.0)"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query(
                "SELECT serverId, cpuUsage, ramUsage, cpuTemperatureC FROM metric_history WHERE id = 1"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7, cursor.getInt(0))
                assertEquals(11f, cursor.getFloat(1))
                assertEquals(22f, cursor.getFloat(2))
                assertTrue(cursor.isNull(3))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * Saved tmux sessions are re-keyed by host and name. Existing rows keep every value, are
     * marked as OmniTerm's own, and two hosts may then each save a session with the same name.
     */
    @Test
    fun migrationToTwentyThreeKeysSavedSessionsByHostAndName() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-22-saved-sessions"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 22).use { db ->
            db.execSQL(
                "INSERT INTO persistent_sessions (tmuxName, serverId, serverName, createdAt, backgroundedAt) " +
                    "VALUES ('omniterm-calm-otter', 7, 'nas', 1000, 2000)"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query(
                "SELECT tmuxName, serverId, serverName, createdAt, backgroundedAt, adopted FROM persistent_sessions"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("omniterm-calm-otter", cursor.getString(0))
                assertEquals(7, cursor.getInt(1))
                assertEquals("nas", cursor.getString(2))
                assertEquals(1000L, cursor.getLong(3))
                assertEquals(2000L, cursor.getLong(4))
                assertEquals(0, cursor.getInt(5))
            }
            db.execSQL(
                "INSERT INTO persistent_sessions (tmuxName, serverId, serverName, createdAt, backgroundedAt, adopted) " +
                    "VALUES ('main', 7, 'nas', 1, 1, 1), ('main', 8, 'pi', 1, 1, 1)"
            )
            db.query("SELECT COUNT(*) FROM persistent_sessions WHERE tmuxName = 'main'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * Existing alert rules keep every value and get an empty target, which only TLS and URL checks
     * read; existing SSH keys keep theirs and get no certificate.
     */
    @Test
    fun migrationToTwentyFourGivesExistingRulesAnEmptyTargetAndAddsTelnetHostsAndKubeClusters() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-23-rule-target"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 23).use { db ->
            db.execSQL(
                "INSERT INTO alert_rules (id, serverId, metricName, mountPoint, thresholdValue, severity, triggerWindow, enabled, notes, presetKey) " +
                    "VALUES (4, 7, 'Disk Usage', '/srv', 85.0, 'WARNING', '10m', 1, 'backups', NULL)"
            )
            db.execSQL(
                "INSERT INTO ssh_keys (id, alias, keyType, privateKey, publicKey, fingerprint) " +
                    "VALUES (2, 'laptop', 'ED25519', 'enc:v1:k', 'ssh-ed25519 AAAA laptop', 'SHA256:x')"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT serverId, metricName, mountPoint, thresholdValue, triggerWindow, notes, target FROM alert_rules WHERE id = 4").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7, cursor.getInt(0))
                assertEquals("Disk Usage", cursor.getString(1))
                assertEquals("/srv", cursor.getString(2))
                assertEquals(85.0, cursor.getDouble(3), 0.0)
                assertEquals("10m", cursor.getString(4))
                assertEquals("backups", cursor.getString(5))
                assertEquals("", cursor.getString(6))
            }
            db.query("SELECT alias, privateKey, certificate FROM ssh_keys WHERE id = 2").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("laptop", cursor.getString(0))
                assertEquals("enc:v1:k", cursor.getString(1))
                assertEquals("", cursor.getString(2))
            }
            db.execSQL("INSERT INTO telnet_hosts (name, host, port) VALUES ('core switch', '10.0.0.2', 23)")
            db.query("SELECT name, host, port FROM telnet_hosts").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("core switch", cursor.getString(0))
                assertEquals(23, cursor.getInt(2))
            }
            db.execSQL(
                "INSERT INTO kube_clusters (name, server, caPem, clientCertPem, clientKeyPem, token, namespace) " +
                    "VALUES ('lab', 'https://10.0.0.5:6443', '', '', '', 'enc:v1:x', 'shop')"
            )
            db.query("SELECT name, server, namespace FROM kube_clusters").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("lab", cursor.getString(0))
                assertEquals("https://10.0.0.5:6443", cursor.getString(1))
                assertEquals("shop", cursor.getString(2))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /** Rules from before runbooks keep everything and have none; a runbook id then saves and reads back. */
    @Test
    fun migrationToTwentyFiveGivesExistingRulesNoRunbook() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-24-runbook"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 24).use { db ->
            db.execSQL(
                "INSERT INTO alert_rules (id, serverId, metricName, mountPoint, thresholdValue, severity, triggerWindow, enabled, notes, presetKey, target) " +
                    "VALUES (5, 3, 'TCP Port', '/', 1000.0, 'CRITICAL', '2m', 1, 'db', NULL, 'db.lan:5432')"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT serverId, metricName, triggerWindow, notes, target, runbookScriptId FROM alert_rules WHERE id = 5").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(3, cursor.getInt(0))
                assertEquals("TCP Port", cursor.getString(1))
                assertEquals("2m", cursor.getString(2))
                assertEquals("db", cursor.getString(3))
                assertEquals("db.lan:5432", cursor.getString(4))
                assertTrue(cursor.isNull(5))
            }
            db.execSQL("UPDATE alert_rules SET runbookScriptId = 9 WHERE id = 5")
            db.query("SELECT runbookScriptId FROM alert_rules WHERE id = 5").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(9, cursor.getInt(0))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /** The run history starts empty, keeps the hosts and the rules it migrated alongside, and holds one row per run id. */
    @Test
    fun migrationToTwentySixAddsAnEmptyRunHistory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-25-run-history"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 25).use { db ->
            db.execSQL(
                "INSERT INTO alert_rules (id, serverId, metricName, mountPoint, thresholdValue, severity, triggerWindow, enabled, notes, presetKey, target, runbookScriptId) " +
                    "VALUES (5, 3, 'Script Check', '/', 0.0, 'CRITICAL', '2m', 1, '', NULL, '7', 8)"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT target, runbookScriptId FROM alert_rules WHERE id = 5").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("7", cursor.getString(0))
                assertEquals(8, cursor.getInt(1))
            }
            db.query("SELECT COUNT(*) FROM fleet_runs").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO fleet_runs (runKey, startedAt, finishedAt, command, scriptName, source) VALUES ('abc', 1, 2, 'uptime', NULL, 'fleet')")
            db.execSQL("INSERT INTO fleet_run_hosts (runId, serverId, attempt, serverName, status, note, output, truncated) VALUES (1, 3, 1, 'nas', 'Success', NULL, 'up', 0)")
            db.query("SELECT r.command, h.serverName, h.output FROM fleet_runs r JOIN fleet_run_hosts h ON h.runId = r.id").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("uptime", cursor.getString(0))
                assertEquals("nas", cursor.getString(1))
                assertEquals("up", cursor.getString(2))
            }
            val duplicate = runCatching {
                db.execSQL("INSERT INTO fleet_runs (runKey, startedAt, finishedAt, command, scriptName, source) VALUES ('abc', 3, 4, 'df', NULL, 'fleet')")
            }
            assertTrue(duplicate.isFailure)
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToTwentySevenAddsNoAutomationGrants() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-26-automation"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 26).use { db ->
            db.execSQL("INSERT INTO fleet_runs (runKey, startedAt, finishedAt, command, scriptName, source) VALUES ('abc', 1, 2, 'uptime', NULL, 'fleet')")
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT COUNT(*) FROM fleet_runs").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("the run history is kept", 1, cursor.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM automation_grants").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an upgrade makes no token", 0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO automation_grants (scriptId, serverIds, tokenHash, label, createdAt, lastUsedAt) VALUES (7, '1,2', 'aa', 'Tasker', 1, NULL)")
            val duplicate = runCatching {
                db.execSQL("INSERT INTO automation_grants (scriptId, serverIds, tokenHash, label, createdAt, lastUsedAt) VALUES (8, '3', 'aa', 'Other', 2, NULL)")
            }
            assertTrue("one grant per token", duplicate.isFailure)
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToTwentyEightKeepsGrantsAndStartsAnEmptyRecordOfCalls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-27-mcp"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 27).use { db ->
            db.execSQL("INSERT INTO automation_grants (scriptId, serverIds, tokenHash, label, createdAt, lastUsedAt) VALUES (7, '1,2', 'aa', 'Tasker', 1, NULL)")
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT COUNT(*) FROM automation_grants").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("the automation grants are kept", 1, cursor.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM mcp_calls").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an upgrade records no call", 0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO mcp_calls (at, client, tool, outcome, detail) VALUES (1, 'Claude Code', 'list_hosts', 'ok', '')")
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToTwentyNineLeavesEveryHostDirectAndAddsNoTunnel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-28-tunnels"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 28).use { db ->
            db.execSQL(
                "INSERT INTO servers (name, host, port, username, serverColor, authType, sudoPassword, notes, keepAlive, " +
                    "sshCompression, persistentSession, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, " +
                    "agentForwarding, healthScore, lastLatency, status, authStatus) VALUES ('nas', '192.168.1.5', 22, 'u', " +
                    "'Default', 'password', '', '', 30, 0, 0, '', 'none', '', 0, '', '', 0, -1, 0, 'offline', 'unknown')"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT tunnelId, tunnelHost FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue("an upgraded host still connects directly", cursor.isNull(0))
                assertEquals("", cursor.getString(1))
            }
            db.query("SELECT COUNT(*) FROM tunnels").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO tunnels (name, kind, config, createdAt) VALUES ('Home', 'wireguard', 'enc:v1:x', 1)")
            db.execSQL("UPDATE servers SET tunnelId = 1, tunnelHost = '100.64.0.5' WHERE name = 'nas'")
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToThirtyGivesTokensTheDefaultNotificationAndAnEmptyHistory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-29-run-visibility"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 29).use { db ->
            db.execSQL("INSERT INTO automation_grants (scriptId, serverIds, tokenHash, label, createdAt, lastUsedAt) VALUES (7, '1,2', 'aa', 'Tasker', 1, 5)")
            db.execSQL("INSERT INTO mcp_calls (at, client, tool, outcome, detail) VALUES (1, 'Claude Code', 'run_script', 'ok', 'nas')")
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT notify, lastUsedAt FROM automation_grants").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an existing token shows progress and failures", "failures", cursor.getString(0))
                assertEquals("and keeps when it was last used", 5L, cursor.getLong(1))
            }
            db.query("SELECT runKey FROM mcp_calls").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue("an earlier call links no run", cursor.isNull(0))
            }
            db.query("SELECT COUNT(*) FROM automation_uses").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an upgrade invents no use", 0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO automation_uses (grantId, at, outcome, detail, runKey) VALUES (1, 9, 'refused', 'Automation is off', NULL)")
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToThirtyGivesHostsNoTagsAddsNoSavedTargetsOrSchedulesAndKeepsRunsAsCommands() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-29-host-tags"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 29).use { db ->
            db.execSQL(
                "INSERT INTO servers (name, host, port, username, serverColor, authType, sudoPassword, notes, keepAlive, " +
                    "sshCompression, persistentSession, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, " +
                    "agentForwarding, healthScore, lastLatency, status, authStatus, tunnelHost) VALUES ('nas', '192.168.1.5', 22, 'u', " +
                    "'Default', 'password', '', '', 30, 0, 0, '', 'none', '', 0, '', '', 0, -1, 0, 'offline', 'unknown', '')"
            )
            db.execSQL("INSERT INTO fleet_runs (runKey, startedAt, finishedAt, command, scriptName, source) VALUES ('r1', 1, 2, 'uptime', NULL, 'fleet')")
            db.execSQL("INSERT INTO tunnels (name, kind, config, createdAt) VALUES ('Home', 'wireguard', 'enc:v1:x', 1)")
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT tags FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an upgraded host has no tags", "", cursor.getString(0))
            }
            db.query("SELECT directWifi, nodeState, kind FROM tunnels WHERE name = 'Home'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an upgraded tunnel is needed on every network, as before", "", cursor.getString(0))
                assertEquals("an upgraded tunnel has no node state", "", cursor.getString(1))
                assertEquals("and stays a WireGuard tunnel", "wireguard", cursor.getString(2))
            }
            db.query("SELECT COUNT(*) FROM fleet_target_sets").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an upgrade saves no targets", 0, cursor.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM fleet_schedules").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("an upgrade schedules nothing", 0, cursor.getInt(0))
            }
            db.query("SELECT command, pushedFile, sudo FROM fleet_runs WHERE runKey = 'r1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("uptime", cursor.getString(0))
                assertTrue("an earlier run ran a command, not a push", cursor.isNull(1))
                assertEquals("and not with sudo", 0, cursor.getInt(2))
            }
            db.execSQL("UPDATE servers SET tags = 'nas, prod' WHERE name = 'nas'")
            db.execSQL("INSERT INTO fleet_target_sets (name, mode, serverIds, groups, tags, allTags) VALUES ('Prod', 'Tags', '[]', '[]', '[\"prod\"]', 0)")
            db.execSQL(
                "INSERT INTO fleet_schedules (name, scriptId, mode, serverIds, groups, tags, allTags, repeat, everyMinutes, minuteOfDay, " +
                    "dayOfWeek, enabled, notify, createdAt, lastDetail) VALUES ('Nightly', 1, 'Tags', '[]', '[]', '[\"prod\"]', 0, 'daily', 60, 180, 1, 1, 'failures', 1, '')"
            )
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * Homelab checks: a rule from before keeps everything and holds no password; a Backup Age
     * rule's (encrypted) password then saves and reads back.
     */
    @Test
    fun migrationToThirtyGivesExistingRulesNoPassword() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-29-homelab-checks"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 29).use { db ->
            db.execSQL(
                "INSERT INTO alert_rules (id, serverId, metricName, mountPoint, thresholdValue, severity, triggerWindow, enabled, notes, presetKey, target) " +
                    "VALUES (7, 2, 'Script Check', '/', 0.0, 'WARNING', '2m', 1, 'backups', NULL, '4')"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT serverId, metricName, target, enabled, secret FROM alert_rules WHERE id = 7").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
                assertEquals("Script Check", cursor.getString(1))
                assertEquals("4", cursor.getString(2))
                assertEquals(1, cursor.getInt(3))
                assertEquals("an upgraded rule holds no password", "", cursor.getString(4))
            }
            db.execSQL(
                "INSERT INTO alert_rules (serverId, metricName, mountPoint, thresholdValue, severity, triggerWindow, enabled, notes, target, " +
                    "runbookAuto, runbookNotify, secret) VALUES (2, 'Backup Age', '/', 26.0, 'WARNING', '0m', 1, '', 'restic\n/srv/restic', 0, 'failures', 'enc:v1:x')"
            )
            db.query("SELECT secret FROM alert_rules WHERE metricName = 'Backup Age'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("enc:v1:x", cursor.getString(0))
            }
            // SNMP devices start empty, and take a device with its tunnel.
            db.query("SELECT COUNT(*) FROM snmp_devices").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO snmp_devices (name, host, port, version, community, user, authProtocol, authPassword, privProtocol, privPassword, tunnelId, notes) " +
                    "VALUES ('Core switch', '192.0.2.10', 161, 3, '', 'monitor', 'SHA-256', 'enc:v1:a', 'AES', 'enc:v1:p', 4, '')"
            )
            db.query("SELECT version, user, tunnelId FROM snmp_devices").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(3, cursor.getInt(0))
                assertEquals("monitor", cursor.getString(1))
                assertEquals(4, cursor.getInt(2))
            }
            // Proxmox servers start empty too, and take a server with its token and tunnel.
            db.query("SELECT COUNT(*) FROM proxmox_servers").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO proxmox_servers (name, host, port, tokenId, tokenSecret, fingerprint, tunnelId, tunnelHost, notes) " +
                    "VALUES ('Lab', '192.0.2.20', 8006, 'monitor@pve!phone', 'enc:v1:t', 'AB:CD', 4, '100.64.0.9', '')"
            )
            db.query("SELECT port, tokenId, tunnelId, tunnelHost FROM proxmox_servers").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(8006, cursor.getInt(0))
                assertEquals("monitor@pve!phone", cursor.getString(1))
                assertEquals(4, cursor.getInt(2))
                assertEquals("100.64.0.9", cursor.getString(3))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * Hosts and saved tmux sessions from before have no tmux mode: a host follows Settings'
     * default, and a session resumes in its host's mode. Each then keeps one.
     */
    @Test
    fun migrationToThirtyOneGivesHostsAndSavedSessionsNoTmuxMode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-30-tmux-mode"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 30).use { db ->
            db.execSQL(
                "INSERT INTO servers (name, host, port, username, serverColor, authType, sudoPassword, notes, keepAlive, " +
                    "sshCompression, persistentSession, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, " +
                    "agentForwarding, healthScore, lastLatency, status, authStatus, tunnelHost, tags) VALUES ('nas', '192.168.1.5', 22, 'u', " +
                    "'Default', 'password', '', '', 30, 0, 1, '', 'none', '', 0, '', '', 0, -1, 0, 'offline', 'unknown', '', 'prod')"
            )
            db.execSQL(
                "INSERT INTO persistent_sessions (tmuxName, serverId, serverName, createdAt, backgroundedAt, adopted) " +
                    "VALUES ('omniterm-calm-otter', 1, 'nas', 1000, 2000, 0)"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT persistentSession, tags, tmuxControlMode FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
                assertEquals("prod", cursor.getString(1))
                assertTrue("an upgraded host follows Settings' default", cursor.isNull(2))
            }
            db.query("SELECT tmuxName, createdAt, backgroundedAt, controlMode FROM persistent_sessions").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("omniterm-calm-otter", cursor.getString(0))
                assertEquals(1000L, cursor.getLong(1))
                assertEquals(2000L, cursor.getLong(2))
                assertTrue("an upgraded session's mode is unknown", cursor.isNull(3))
            }
            db.execSQL("UPDATE servers SET tmuxControlMode = 1 WHERE name = 'nas'")
            db.execSQL(
                "INSERT INTO persistent_sessions (tmuxName, serverId, serverName, createdAt, backgroundedAt, adopted, controlMode) " +
                    "VALUES ('omniterm-brave-heron', 1, 'nas', 1, 1, 0, 0)"
            )
            db.query("SELECT controlMode FROM persistent_sessions WHERE tmuxName = 'omniterm-brave-heron'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.query("SELECT tmuxControlMode FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /** A ping check from before sends one ping, as it did; a rule then keeps the count it is given. */
    @Test
    fun migrationToThirtyTwoGivesPingChecksOnePing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-31-ping-count"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 31).use { db ->
            db.execSQL(
                "INSERT INTO alert_rules (id, serverId, metricName, mountPoint, thresholdValue, severity, triggerWindow, enabled, notes, target, " +
                    "runbookAuto, runbookNotify, secret) VALUES (9, 0, 'Ping', '/', 200.0, 'WARNING', '5m', 1, 'router', '192.0.2.1', 0, 'failures', '')"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT metricName, target, thresholdValue, pingCount FROM alert_rules WHERE id = 9").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Ping", cursor.getString(0))
                assertEquals("192.0.2.1", cursor.getString(1))
                assertEquals(200f, cursor.getFloat(2))
                assertEquals("an upgraded ping check sends one ping", 1, cursor.getInt(3))
            }
            db.execSQL("UPDATE alert_rules SET pingCount = 5 WHERE id = 9")
            db.query("SELECT pingCount FROM alert_rules WHERE id = 9").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(5, cursor.getInt(0))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * One upgrade to 34, with a Fleet run saved before: each host's result is its first attempt, the
     * run ran plainly with every host at once, and a retry can then add a host's second attempt
     * beside its first (owner, 2026-12-04).
     */
    @Test
    fun migrationToThirtyFourMakesEverySavedResultTheFirstAttempt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-33-fleet-attempts"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 33).use { db ->
            db.execSQL(
                "INSERT INTO fleet_runs (id, runKey, startedAt, finishedAt, command, scriptName, source, pushedFile, sudo) " +
                    "VALUES (3, 'run-a', 1000, 2000, 'uptime', NULL, 'automation', NULL, 0)"
            )
            db.execSQL(
                "INSERT INTO fleet_run_hosts (runId, serverId, serverName, status, note, output, truncated) VALUES " +
                    "(3, 7, 'nas', 'Success', NULL, 'up', 0), (3, 8, 'pi', 'Failure', 'Exited with status 1.', '', 0)"
            )
        }
        helper.runMigrationsAndValidate(databaseName, 34, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT serverId, attempt, status, note, output FROM fleet_run_hosts WHERE runId = 3 ORDER BY serverId").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(listOf("7", "1", "Success", null, "up"), (0..4).map { cursor.getString(it) })
                assertTrue(cursor.moveToNext())
                assertEquals(listOf("8", "1", "Failure", "Exited with status 1.", ""), (0..4).map { cursor.getString(it) })
            }
            db.query("SELECT source, inTmux, batchSize, stopOnFailure, failurePercent, timeoutMs FROM fleet_runs WHERE id = 3").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("automation", cursor.getString(0))
                assertEquals("a saved run ran plainly, every host at once", listOf(0L, 0L, 0L, 0L, 0L), (1..5).map { cursor.getLong(it) })
            }
            db.execSQL(
                "INSERT INTO fleet_run_hosts (runId, serverId, attempt, serverName, status, note, output, truncated) " +
                    "VALUES (3, 8, 2, 'pi', 'Success', NULL, 'ok', 0)"
            )
            db.query("SELECT attempt, status FROM fleet_run_hosts WHERE runId = 3 AND serverId = 8 ORDER BY attempt").use { cursor ->
                assertEquals("the retry is kept beside the first attempt", 2, cursor.count)
            }
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * One upgrade to 33, with a share, a host and an open alert with its history saved before: the
     * share still connects directly and can then be given a tunnel, as a host can; the host is still
     * checked by itself and can then be left alone; the alert and its history were never paused, and
     * the alert can then be.
     */
    @Test
    fun migrationToThirtyThreeLeavesEveryShareDirectAndEveryHostCheckedByItself() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-32-shares-and-hosts"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 32).use { db ->
            db.execSQL(
                "INSERT INTO network_shares (id, name, protocol, address, port, sharePath, workgroup, username, password, " +
                    "authProfileId, anonymous, useHttps, notes, lastChecked, lastStatus) VALUES (4, 'media', 'SMB', " +
                    "'192.0.2.20', 445, 'media', '', 'u', 'enc:v1:x', NULL, 0, 0, '', 0, 'available')"
            )
            db.execSQL(
                "INSERT INTO servers (name, host, port, username, serverColor, authType, sudoPassword, notes, keepAlive, " +
                    "sshCompression, persistentSession, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, " +
                    "agentForwarding, healthScore, lastLatency, status, authStatus, tunnelHost, tags, tmuxControlMode) VALUES ('nas', " +
                    "'192.168.1.5', 22, 'u', 'Default', 'password', '', '', 30, 0, 1, '', 'none', '', 0, '', '', 0, -1, 0, 'offline', " +
                    "'unknown', '', 'prod', 1)"
            )
            db.execSQL(
                "INSERT INTO active_alerts (id, ruleId, serverId, metricName, currentValue, thresholdValue, severity, " +
                    "triggeredTime, acknowledged, mutedUntil, runbookRunKey) VALUES (9, 3, 1, 'CPU Usage', 97.0, 90.0, " +
                    "'CRITICAL', 1000, 1, 0, NULL)"
            )
            db.execSQL(
                "INSERT INTO alert_history (activeAlertId, serverId, serverName, metricName, currentValue, thresholdValue, " +
                    "severity, triggeredTime, historyTime, status) VALUES (9, 1, 'nas', 'CPU Usage', 97.0, 90.0, 'CRITICAL', " +
                    "1000, 2000, 'acknowledged')"
            )
        }

        helper.runMigrationsAndValidate(
            databaseName,
            CURRENT_VERSION,
            true,
            *AppDatabase.ALL_MIGRATIONS,
        ).use { db ->
            db.query("SELECT name, address, password, lastStatus, tunnelId, tunnelHost FROM network_shares WHERE id = 4").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("media", cursor.getString(0))
                assertEquals("192.0.2.20", cursor.getString(1))
                assertEquals("enc:v1:x", cursor.getString(2))
                assertEquals("available", cursor.getString(3))
                assertTrue("an upgraded share still connects directly", cursor.isNull(4))
                assertEquals("", cursor.getString(5))
            }
            db.query("SELECT tags, tmuxControlMode, autoRefresh, inFleet FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("prod", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
                assertEquals("an upgraded host is still checked by itself", 1, cursor.getInt(2))
                assertEquals("and still in Fleet (database 35)", 1, cursor.getInt(3))
            }
            db.execSQL(
                "INSERT INTO tunnels (id, name, kind, config, createdAt, directWifi, nodeState) " +
                    "VALUES (2, 'Home', 'wireguard', 'enc:v1:x', 1, '', '')"
            )
            db.execSQL("UPDATE network_shares SET tunnelId = 2, tunnelHost = '10.77.0.1' WHERE id = 4")
            db.query("SELECT tunnelId, tunnelHost FROM network_shares WHERE id = 4").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
                assertEquals("10.77.0.1", cursor.getString(1))
            }
            db.execSQL("UPDATE servers SET autoRefresh = 0 WHERE name = 'nas'")
            db.query("SELECT autoRefresh FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.query("SELECT acknowledged, pausedAt, resumedAt FROM active_alerts WHERE id = 9").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("the alert keeps its state", 1, cursor.getInt(0))
                assertEquals("an upgraded alert was never paused", listOf(0L, 0L), listOf(cursor.getLong(1), cursor.getLong(2)))
            }
            db.query("SELECT status, pausedAt, resumedAt FROM alert_history WHERE activeAlertId = 9").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("acknowledged", cursor.getString(0))
                assertEquals("nor its history", listOf(0L, 0L), listOf(cursor.getLong(1), cursor.getLong(2)))
            }
            db.execSQL("UPDATE active_alerts SET pausedAt = 3000 WHERE id = 9")
            db.query("SELECT pausedAt FROM active_alerts WHERE id = 9").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(3000L, cursor.getLong(0))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /** Database 35: every host saved before is in Fleet, as it was, and can be left out. */
    @Test
    fun migrationToThirtyFiveKeepsEveryHostInFleet() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-34-in-fleet"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 34).use { db ->
            db.execSQL(
                "INSERT INTO servers (name, host, port, username, serverColor, authType, sudoPassword, notes, keepAlive, " +
                    "sshCompression, persistentSession, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, " +
                    "agentForwarding, healthScore, lastLatency, status, authStatus, tunnelHost, tags, tmuxControlMode, autoRefresh) VALUES ('nas', " +
                    "'192.168.1.5', 22, 'u', 'Default', 'password', '', '', 30, 0, 1, '', 'none', '', 0, '', '', 0, -1, 0, 'offline', " +
                    "'unknown', '', 'prod', 1, 0)"
            )
        }
        helper.runMigrationsAndValidate(databaseName, 35, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT tags, autoRefresh, inFleet FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("prod", cursor.getString(0))
                assertEquals("auto refresh as it was", 0, cursor.getInt(1))
                assertEquals("in Fleet, as before", 1, cursor.getInt(2))
            }
            db.execSQL("UPDATE servers SET inFleet = 0 WHERE name = 'nas'")
            db.query("SELECT inFleet FROM servers WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * Database 38: a manual SSH jump that names exactly one saved host by address, port and user
     * (and has no jump password of its own) is linked to it; an ambiguous, partial or
     * password-carrying one stays manual, its fields untouched.
     */
    @Test
    fun migrationToThirtyEightLinksOnlyExactUniqueJumpHosts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-37-jump-links"
        context.deleteDatabase(databaseName)
        fun insert(db: androidx.sqlite.db.SupportSQLiteDatabase, id: Int, name: String, host: String, port: Int, user: String, jump: String = "none", jumpHost: String = "", jumpPort: Int = 0, jumpUser: String = "", jumpPassword: String = "", more: String = "") {
            db.execSQL(
                "INSERT INTO servers (id, name, host, port, username, serverColor, authType, sudoPassword, notes, keepAlive, " +
                    "sshCompression, persistentSession, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, " +
                    "agentForwarding, healthScore, lastLatency, status, authStatus, tunnelHost, tags, autoRefresh, inFleet) VALUES " +
                    "(?, ?, ?, ?, ?, 'Default', 'password', '', '', 30, 0, 0, '', ?, ?, ?, ?, ?, 0, -1, 0, 'offline', 'unknown', '', '', 1, 1)",
                arrayOf<Any>(id, name, host, port, user, jump, jumpHost, jumpPort, jumpUser, jumpPassword),
            )
            if (more.isNotEmpty()) db.execSQL("UPDATE servers SET $more WHERE id = $id")
        }
        helper.createDatabase(databaseName, 37).use { db ->
            insert(db, 1, "bastion", "bastion.lan", 2203, "jump")
            insert(db, 2, "exact", "a.lan", 22, "u", "ssh", "Bastion.lan", 2203, "jump")
            insert(db, 3, "own password", "b.lan", 22, "u", "ssh", "bastion.lan", 2203, "jump", "stored-ciphertext")
            insert(db, 4, "twin one", "twin.lan", 22, "t")
            insert(db, 5, "twin two", "twin.lan", 22, "t")
            insert(db, 6, "ambiguous", "c.lan", 22, "u", "ssh", "twin.lan", 22, "t")
            insert(db, 7, "partial", "d.lan", 22, "u", "ssh", "bastion.lan", 2203, "other")
            insert(db, 8, "socks", "e.lan", 22, "u", "socks5", "bastion.lan", 2203, "jump")
            db.execSQL("INSERT INTO ssh_keys (id, alias, keyType, privateKey, publicKey, fingerprint, certificate) VALUES (1, 'k1', 'ED25519', 'p', 'p', 'f', '')")
            db.execSQL("INSERT INTO credential_profiles (id, profileName, username, authType, password, keyAlias, groupName) VALUES (3, 'P', 'from-profile', 'password', 'c', NULL, '')")
            insert(db, 10, "key bastion", "key.lan", 22, "k", more = "authType = 'key', authKeyAlias = 'k1'")
            insert(db, 11, "same key", "f.lan", 22, "u", "ssh", "key.lan", 22, "k", more = "proxyKeyAlias = 'k1'")
            insert(db, 12, "other key", "g.lan", 22, "u", "ssh", "key.lan", 22, "k", more = "proxyKeyAlias = 'k2'")
            insert(db, 13, "profile bastion", "prof.lan", 22, "", more = "authType = 'profile', authProfileId = 3")
            insert(db, 14, "profile user", "h.lan", 22, "u", "ssh", "prof.lan", 22, "from-profile")
            insert(db, 15, "bastion without its key", "gone.lan", 22, "x", more = "authType = 'key', authKeyAlias = 'deleted'")
            insert(db, 16, "typed", "i.lan", 22, "u", "ssh", "gone.lan", 22, "x")
            // The same private address behind a VPN tunnel can be another machine.
            insert(db, 17, "behind a tunnel", "j.lan", 22, "u", "ssh", "bastion.lan", 2203, "jump", more = "tunnelId = 5")
            // Typed jumps through each other: only one can be a link.
            insert(db, 18, "ring a", "ra.lan", 22, "r", "ssh", "rb.lan", 22, "r")
            insert(db, 19, "ring b", "rb.lan", 22, "r", "ssh", "ra.lan", 22, "r")
            // No jump user: the host's own is used, as when connecting.
            insert(db, 20, "blank user", "l.lan", 22, "jump", "ssh", "bastion.lan", 2203, "")
        }
        helper.runMigrationsAndValidate(databaseName, 38, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            val links = mutableMapOf<Int, Int?>()
            db.query("SELECT id, jumpHostId FROM servers ORDER BY id").use { c ->
                while (c.moveToNext()) links[c.getInt(0)] = if (c.isNull(1)) null else c.getInt(1)
            }
            assertEquals(
                mapOf(
                    1 to null, 2 to 1, 3 to null, 4 to null, 5 to null, 6 to null, 7 to null, 8 to null, 10 to null, 11 to 10, 12 to null,
                    13 to null, 14 to 13, 15 to null, 16 to null, 17 to null, 18 to 19, 19 to null, 20 to 1,
                ),
                links,
            )
            db.query("SELECT proxyKeyAlias FROM servers WHERE id = 12").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("a jump key of its own stays", "k2", c.getString(0))
            }
            // Every host still names the jump it had, linked or not.
            db.query("SELECT COUNT(*) FROM servers WHERE proxyType = 'ssh' AND (proxyHost = '' OR proxyPort = 0)").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("no jump address is lost", 0, c.getInt(0))
            }
            db.query("SELECT proxyHost, proxyPort, proxyUser, proxyPassword FROM servers WHERE id = 3").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("a manual jump keeps its fields", listOf("bastion.lan", "2203", "jump", "stored-ciphertext"), listOf(c.getString(0), c.getInt(1).toString(), c.getString(2), c.getString(3)))
            }
            db.query("SELECT proxyHost, proxyPort, proxyUser FROM servers WHERE id = 2").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("the linked host keeps its copy beside the link", listOf("Bastion.lan", "2203", "jump"), listOf(c.getString(0), c.getInt(1).toString(), c.getString(2)))
            }
        }
        context.deleteDatabase(databaseName)
    }

    /**
     * The whole chain with real rows: hosts saved by the oldest supported database (8), with typed
     * jump details, arrive at the current one with every detail kept, and the exact match linked.
     */
    @Test
    fun typedJumpHostsFromDatabaseEightSurviveTheWholeChain() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-8-jump-hosts"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 8).use { db ->
            fun insert(id: Int, name: String, host: String, port: Int, user: String, type: String, jump: String, jumpPort: Int, jumpUser: String, jumpPassword: String) = db.execSQL(
                "INSERT INTO servers (id, name, host, port, username, serverColor, authType, authPassword, sudoPassword, notes, keepAlive, " +
                    "sshCompression, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, healthScore, lastLatency, " +
                    "status, authStatus) VALUES (?, ?, ?, ?, ?, 'Default', 'password', 'own-cipher', '', '', 30, 0, '', ?, ?, ?, ?, ?, -1, 0, 'offline', 'unknown')",
                arrayOf<Any>(id, name, host, port, user, type, jump, jumpPort, jumpUser, jumpPassword),
            )
            insert(1, "bastion", "bastion.lan", 2203, "jump", "none", "", 0, "", "")
            insert(2, "exact", "a.lan", 22, "u", "ssh", "bastion.lan", 2203, "jump", "")
            insert(3, "own password", "b.lan", 2222, "u", "ssh", "bastion.lan", 2203, "jump", "jump-cipher")
            insert(4, "unsaved jump", "c.lan", 22, "u", "ssh", "elsewhere.lan", 2200, "other", "jump-cipher-2")
        }
        helper.runMigrationsAndValidate(databaseName, CURRENT_VERSION, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            val rows = mutableListOf<String>()
            db.query("SELECT id, name, host, port, authPassword, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, jumpHostId FROM servers ORDER BY id").use { c ->
                while (c.moveToNext()) rows += (0 until c.columnCount).joinToString("|") { c.getString(it) ?: "null" }
            }
            assertEquals(
                listOf(
                    "1|bastion|bastion.lan|2203|own-cipher|none||0|||null",
                    "2|exact|a.lan|22|own-cipher|ssh|bastion.lan|2203|jump||1",
                    "3|own password|b.lan|2222|own-cipher|ssh|bastion.lan|2203|jump|jump-cipher|null",
                    "4|unsaved jump|c.lan|22|own-cipher|ssh|elsewhere.lan|2200|other|jump-cipher-2|null",
                ),
                rows,
            )
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToThirtyNineLeavesEveryClusterAndTelnetHostDirect() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-38-kube-telnet"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 38).use { db ->
            db.execSQL("INSERT INTO telnet_hosts (name, host, port) VALUES ('switch', '192.0.2.10', 23)")
            db.execSQL(
                "INSERT INTO kube_clusters (name, server, caPem, clientCertPem, clientKeyPem, token, namespace) " +
                    "VALUES ('lab', 'https://192.0.2.20:6443', '', '', '', '', 'default')"
            )
        }
        helper.runMigrationsAndValidate(databaseName, 39, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT host, port, tunnelId FROM telnet_hosts WHERE name = 'switch'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("192.0.2.10", cursor.getString(0))
                assertEquals(23, cursor.getInt(1))
                assertTrue("a Telnet host saved before goes direct", cursor.isNull(2))
            }
            db.query("SELECT server, namespace, tunnelId FROM kube_clusters WHERE name = 'lab'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("https://192.0.2.20:6443", cursor.getString(0))
                assertEquals("default", cursor.getString(1))
                assertTrue("a cluster saved before goes direct", cursor.isNull(2))
            }
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToFortyKeepsProfilesAndSharesAndSetsNeitherNewColumn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-39-profile-share"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 39).use { db ->
            db.execSQL("INSERT INTO credential_profiles (profileName, username, authType, password, groupName) VALUES ('lab', 'root', 'password', 'cipher', 'General')")
            db.execSQL(
                "INSERT INTO network_shares (name, protocol, address, port, sharePath, workgroup, username, password, anonymous, useHttps, notes, lastChecked, lastStatus, tunnelHost) " +
                    "VALUES ('nas', 'SFTP', '192.0.2.10', 22, '/srv', '', 'root', 'cipher-2', 0, 0, '', 0, 'unknown', '')"
            )
        }
        helper.runMigrationsAndValidate(databaseName, 40, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT username, password, sudoPassword FROM credential_profiles WHERE profileName = 'lab'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("root", cursor.getString(0))
                assertEquals("cipher", cursor.getString(1))
                assertTrue("a profile saved before has no sudo password", cursor.isNull(2))
            }
            db.query("SELECT address, password, hostId FROM network_shares WHERE name = 'nas'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("192.0.2.10", cursor.getString(0))
                assertEquals("cipher-2", cursor.getString(1))
                assertTrue("a share saved before keeps its own login", cursor.isNull(2))
            }
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToFortyMergesEachTunnelsWifiListIntoTheOneHomeList() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-39-home-wifi"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 39).use { db ->
            listOf("Home\nOffice", "", "Office\nCafé, upstairs").forEachIndexed { at, wifi ->
                db.execSQL(
                    "INSERT INTO tunnels (name, kind, config, createdAt, directWifi, nodeState) VALUES (?, 'wireguard', 'enc:v1:x', 1, ?, '')",
                    arrayOf<Any>("tunnel $at", wifi),
                )
            }
        }
        helper.runMigrationsAndValidate(databaseName, 40, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            db.query("SELECT value FROM app_settings WHERE `key` = 'home_wifi_networks'").use { cursor ->
                assertTrue("the one list is there", cursor.moveToFirst())
                assertEquals("Home\nOffice\nCafé, upstairs", cursor.getString(0))
            }
            db.query("SELECT COUNT(*), SUM(directWifi = ''), SUM(config = 'enc:v1:x') FROM tunnels").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("every tunnel is kept, without a list of its own", listOf(3, 3, 3), (0..2).map(cursor::getInt))
            }
        }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToFortyOneKeepsSnmpDevicesAndProxmoxServersWithTheirOwnAddress() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-40-device-host"
        context.deleteDatabase(databaseName)
        helper.createDatabase(databaseName, 40).use { db ->
            db.execSQL("INSERT INTO snmp_devices (name, host, port, version, community, user, authProtocol, authPassword, privProtocol, privPassword, notes) VALUES ('switch', '192.0.2.10', 1, 1, 'cipher', '', '', '', '', '', '')")
            db.execSQL("INSERT INTO proxmox_servers (name, host, port, tokenId, tokenSecret, fingerprint, tunnelHost, notes) VALUES ('pve', '192.0.2.10', 1, '', 'cipher', '', '', '')")
        }
        helper.runMigrationsAndValidate(databaseName, 41, true, *AppDatabase.ALL_MIGRATIONS).use { db ->
            for ((table, secret) in listOf("snmp_devices" to "community", "proxmox_servers" to "tokenSecret")) {
                db.query("SELECT host, $secret, hostId FROM $table").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("192.0.2.10", cursor.getString(0))
                    assertEquals("cipher", cursor.getString(1))
                    assertTrue("$table: one saved before keeps its own address", cursor.isNull(2))
                }
            }
        }
        context.deleteDatabase(databaseName)
    }
}

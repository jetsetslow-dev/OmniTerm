package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.BackupAccess
import com.jetsetslow.omniterm.ui.settingGoesInBackups
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Nothing the user sets up is left out of a backup by accident (owner, 2026-11-30: "don't forget
 * backup and restore to save these config [for] the hosts"). Every column of every table in the
 * current database schema is written by its backup section and read back by a restore, or is named
 * here with why not; every setting the app saves goes into backups, or is named here with why not;
 * and every store outside the database is named with how it travels. A new column, setting or
 * store fails here, by name, until it is backed up or given its reason.
 *
 * The round trips themselves are in the backup tests (`HistoryBackupRobolectricTest` and the
 * others); this test makes sure nothing new goes unnoticed.
 */
class BackupCoverageTest {
    private val app = listOf(File("."), File("app")).first { File(it, "src/main/java").isDirectory }
    private val code = File(app, "src/main/java/com/jetsetslow/omniterm")
    private val model = File(code, "ui/AppViewModel.kt").readText()
    private val history = File(code, "ui/BackupHistory.kt").readText()
    private val fleet = File(code, "ui/FleetTargets.kt").readText()

    /** Each table and its columns, from the newest exported schema. */
    private val schema: Map<String, List<String>> by lazy {
        val dir = File(app, "schemas/com.jetsetslow.omniterm.data.AppDatabase")
        val newest = dir.listFiles { f -> f.name.matches(Regex("\\d+\\.json")) }!!.maxBy { it.nameWithoutExtension.toInt() }
        val database = Json.parseToJsonElement(newest.readText()).jsonObject.getValue("database").jsonObject
        database.getValue("entities").jsonArray.associate { entity ->
            val e = entity.jsonObject
            e.getValue("tableName").jsonPrimitive.content to
                e.getValue("fields").jsonArray.map { it.jsonObject.getValue("columnName").jsonPrimitive.content }
        }
    }

    /** One of the backup writer's sections: from `val <name> =` to the next section or the backup's root. */
    private fun section(name: String): String {
        val start = model.indexOf("val $name =", model.indexOf("    private fun buildBackupJson("))
        check(start > 0) { "the backup has no section $name: update this test" }
        val end = Regex("""\n\s*val \w+Arr\s*=|\n        return org\.json\.JSONObject\(\)""").find(model, start + 5)!!.range.first
        return model.substring(start, end)
    }

    /** Function [name] in [text], to the next function at the same depth. */
    private fun function(text: String, name: String): String {
        val start = text.indexOf("fun $name(")
        check(start > 0) { "no function $name: update this test" }
        val end = Regex("""\n    (?:private |internal )?fun """).find(text, start + 5)?.range?.first ?: text.length
        return text.substring(start, end)
    }

    /** The code that writes each table into a backup. */
    private val writers: Map<String, String> by lazy {
        val targets = function(fleet, "targetsJson")
        mapOf(
            "servers" to section("serverArr"), "ssh_keys" to section("keyArr"), "credential_profiles" to section("profileArr"),
            "quick_scripts" to section("scriptArr"), "alert_rules" to section("ruleArr"), "alert_history" to section("historyArr"),
            "wol_targets" to section("wolArr"), "telnet_hosts" to section("telnetArr"), "kube_clusters" to section("kubeArr"),
            "snmp_devices" to section("snmpArr"), "proxmox_servers" to section("proxmoxArr"), "tunnels" to section("tunnelArr"),
            "network_shares" to section("networkShareArr"), "active_alerts" to section("activeAlertArr"),
            "port_forwards" to section("portForwardArr"),
            "persistent_sessions" to function(history, "sessionsJson"), "stack_registry" to function(history, "stacksJson"),
            "metric_history" to function(history, "monitoringJson"), "fleet_runs" to function(history, "fleetRunsJson"),
            "fleet_run_hosts" to function(history, "fleetRunsJson"), "mcp_calls" to function(history, "assistantCallsJson"),
            "automation_grants" to function(history, "automationJson"), "automation_uses" to function(history, "usesJson"),
            "fleet_target_sets" to function(fleet, "json") + targets,
            "fleet_schedules" to fleet.substring(fleet.indexOf("internal object BackupFleetSchedules")) + targets,
            "ansible_playbooks" to section("playbookArr"), "terraform_configs" to section("terraformArr"),
            "app_settings" to section("settingsObj"),
        )
    }

    /** The restore's code, and the section helpers' readers. */
    private val readers: String by lazy {
        val start = model.indexOf("    private suspend fun restoreAutomationConfigs(")
        val end = model.indexOf("    private fun jsonNullableBoolean(")
        check(start in 1 until end) { "the restore moved: update this test" }
        model.substring(start, end) + history + fleet
    }

    @Test
    fun everyColumnIsBackedUpAndRestoredOrNamedWithWhyNot() {
        val problems = mutableListOf<String>()
        for ((table, columns) in schema) {
            val writer = writers[table]
            if (writer == null) {
                problems += "$table: a table no backup section writes; add its section here, or a reason"
                continue
            }
            for (column in columns) {
                val name = "$table.$column"
                if (column == "id" || name in EXCLUDED || name in BY_PLACE) continue
                val key = BY_OTHER_NAME[name] ?: column
                if (!Regex("""put\("${Regex.escape(key)}"""").containsMatchIn(writer)) {
                    problems += "$name: not written into backups (as \"$key\"), and no reason given"
                } else if (!Regex("""(?<!put\()"${Regex.escape(key)}"""").containsMatchIn(readers)) {
                    problems += "$name: written into backups (as \"$key\") but never read back, and no reason given"
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** Each name this test lists is still a column, so the lists cannot hide a renamed one. */
    @Test
    fun everyColumnNamedHereStillExists() {
        val columns = schema.flatMap { (table, cs) -> cs.map { "$table.$it" } }.toSet()
        assertEquals(emptySet<String>(), (EXCLUDED.keys + BY_PLACE.keys + BY_OTHER_NAME.keys) - columns)
    }

    /**
     * Every setting the app saves or reads goes into backups ([settingGoesInBackups]) or is named
     * in [SETTINGS_KEPT_ON_THE_PHONE] with why not. App Lock's go in and come back only to lock.
     */
    @Test
    fun everySettingGoesInBackupsOrIsNamedWithWhyNot() {
        val keys = settingKeys()
        // The scan finds the settings: a few the backup must carry, the fix round's among them.
        assertTrue(
            "settings found: $keys",
            keys.containsAll(listOf("host_sort", "host_sort_direction", "term_session_scope", "ping_count_tools", "ping_count_host", "host_scan_pings", "host_scan_ports", "background_keep_alive_prompt", "tmux_control_mode", "host_density", "background_checks")),
        )
        val problems = mutableListOf<String>()
        for (key in keys.sorted()) {
            val goes = settingGoesInBackups(key)
            val reason = SETTINGS_KEPT_ON_THE_PHONE[key]
            if (!goes && reason == null) problems += "$key: left out of backups, and no reason given"
            if (goes && reason != null) problems += "$key: named as kept on the phone, but backups carry it"
        }
        for (key in BackupAccess.APP_LOCK_SETTINGS) {
            if (!settingGoesInBackups(key)) problems += "$key: App Lock's settings go into backups, to turn a lock on"
        }
        if (!settingGoesInBackups("sftp_bookmarks_7")) problems += "sftp_bookmarks_*: a host's Files bookmarks go with it"
        if (settingGoesInBackups("sftp_last_path_7")) problems += "sftp_last_path_*: the last folder per host is this phone's"
        problems += (SETTINGS_KEPT_ON_THE_PHONE.keys - keys).map { "$it: named here, but the app no longer saves it" }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** Settings and other state kept outside the database: each store, and how it travels. */
    @Test
    fun everyStoreOutsideTheDatabaseIsNamedWithHowItTravels() {
        val stores = code.walkTopDown().filter { it.extension == "kt" && "getSharedPreferences(" in it.readText() }
            .map { it.relativeTo(code).invariantSeparatorsPath }.toSet()
        assertEquals("files that keep their own preferences; say here how each travels", OTHER_STORES.keys, stores)
    }

    /** The keys the app's code saves or reads as settings, by literal or by a constant's value. */
    private fun settingKeys(): Set<String> {
        val sources = code.walkTopDown().filter { it.extension == "kt" }.associate { it.nameWithoutExtension to it.readText() }
        // Name to (the file it is in, its value): two owners may use one name, `HostListDensity.SETTING_KEY`
        // and `BackgroundChecks.SETTING_KEY`, so such a constant is looked up in its owner's file.
        val constants = sources.flatMap { (file, text) ->
            Regex("""const val (\w+)\s*=\s*"([\w.]+)"""").findAll(text).map { m -> m.groupValues[1] to (file to m.groupValues[2]) }
        }.groupBy({ it.first }, { it.second })
        fun valueOf(arg: String, file: String): String? {
            val found = constants[arg.substringAfterLast('.')].orEmpty()
            found.map { it.second }.distinct().let { if (it.size <= 1) return it.singleOrNull() }
            val owner = arg.substringBeforeLast('.', file).substringAfterLast('.')
            return found.singleOrNull { it.first == owner }?.second
                ?: error("$arg in $file.kt names several constants: $found")
        }
        val uses = Regex("""(?:insertSetting|getSetting|saveSetting|persistSettingNow)\(\s*([\w."]+)\s*[,)]|\bit\.key == ([\w."]+)""")
        // Settings saved together, as `McpOptions.toSettings()`: each entry of its map is one.
        val savedTogether = Regex("""fun toSettings\(\): Map<String, String> = mapOf\((.*?)\n    \)""", RegexOption.DOT_MATCHES_ALL)
        val entry = Regex("""(?m)^\s*([\w."]+) to ()""")
        return sources.flatMap { (file, text) ->
            (uses.findAll(text) + savedTogether.findAll(text).flatMap { entry.findAll(it.groupValues[1]) }).mapNotNull { m ->
                val arg = m.groupValues[1].ifEmpty { m.groupValues[2] }
                when {
                    arg.startsWith("\"") -> arg.trim('"')
                    else -> valueOf(arg, file)
                }
            }
        }.toSet()
    }

    private companion object {
        /** Columns a backup carries under another key: a reference that means the same on another phone. */
        val BY_OTHER_NAME = mapOf(
            "alert_rules.runbookScriptId" to "runbookScript",
            "automation_grants.scriptId" to "script",
            "fleet_schedules.scriptId" to "script",
        )

        private const val SETTINGS_OBJECT = "the settings section is one object of each setting's key and value"
        private const val READINGS =
            "a day's readings are arrays in a fixed order: time, CPU, memory, disk, latency, network in, network out, CPU temperature"

        /** Columns a backup carries by their place, not by name. */
        val BY_PLACE = mapOf(
            "app_settings.key" to SETTINGS_OBJECT,
            "app_settings.value" to SETTINGS_OBJECT,
            "fleet_run_hosts.runId" to "each run's hosts are inside that run",
            "automation_uses.grantId" to "each token's uses are inside that token",
        ) + listOf("timestamp", "cpuUsage", "ramUsage", "diskUsage", "latency", "networkIn", "networkOut", "cpuTemperatureC")
            .associate { "metric_history.$it" to READINGS }

        private const val READING = "a reading this phone takes; the next check takes it again"
        private const val THIS_PHONES_RUNS = "this phone's record of running the schedule; a restored one starts its own"

        /**
         * Columns a backup leaves out, or brings back reset, and why. Every table's own `id` is left
         * out too: a restore gives each row a new one and points what refers to it there.
         */
        val EXCLUDED = mapOf(
            "servers.healthScore" to READING,
            "servers.lastLatency" to READING,
            "servers.status" to READING,
            "servers.authStatus" to "how this phone's last login went; the next login says again",
            "servers.authError" to "how this phone's last login went; the next login says again",
            "alert_rules.runbookAuto" to "a restored rule only offers its runbook: no script runs by itself until the user says so on this phone",
            "active_alerts.runbookRunKey" to "the run a runbook made on the phone the backup came from",
            "port_forwards.autoStart" to "written, but a restored port forward never starts by itself: no port opens on this phone until the user turns Auto-start on",
            "tunnels.createdAt" to "when the tunnel was added to this phone; a restored one is added now",
            "tunnels.nodeState" to "a Tailscale tunnel's sign-in as this phone; on another phone it would be the same tailnet device, so the tunnel signs in again",
            "fleet_schedules.enabled" to "a restored schedule is paused, like automation, until the user turns it on here",
            "fleet_schedules.nextRunAt" to THIS_PHONES_RUNS,
            "fleet_schedules.lastRunAt" to THIS_PHONES_RUNS,
            "fleet_schedules.lastOutcome" to THIS_PHONES_RUNS,
            "fleet_schedules.lastDetail" to THIS_PHONES_RUNS,
            "fleet_schedules.lastRunKey" to THIS_PHONES_RUNS,
        )

        private const val AUTOMATION = "travels in the Automation section and comes back switched off (Automation and the AI assistant)"

        /** Settings that stay on this phone, and why (DEVICE_LOCAL_SETTINGS). */
        val SETTINGS_KEPT_ON_THE_PHONE = mapOf(
            "biometrics_enabled" to "a fingerprint or face belongs to each phone",
            "pin_failed_attempts" to "this phone's count of wrong PINs",
            "pin_locked_until" to "this phone's lockout after wrong PINs",
            "pin_locked_until_elapsed_ms" to "this phone's lockout deadline in elapsed time",
            "pin_lockout_boot_count" to "the boot this phone's lockout deadline belongs to",
            "home_wifi_networks" to "travels with the VPN tunnels, in each one's directWifi, and joins the phone's own list; a restore without tunnels leaves the list as it is",
            "alert_runbook_cooldowns" to "when this phone last ran each alert runbook; a restored phone starts its own cooldown",
            "alert_forward_pending" to "this phone's in-flight alert-forwarding retry; a restored phone does not resume another phone's delivery",
            "hosts_shut_down_here" to "the hosts just shut down from this phone, by this phone's ids; it only holds this phone's alerts and reconnects until they are back",
            "automation_enabled" to AUTOMATION,
            "background_checks" to "uses this phone's battery in the background, confirmed on each phone; a restore never turns it on without the warning",
            "mcp_enabled" to AUTOMATION,
            "mcp_token_hash" to AUTOMATION,
            "mcp_hosts" to AUTOMATION,
            "mcp_any_command" to AUTOMATION,
            "mcp_port" to AUTOMATION,
            "mcp_tunnel_host" to AUTOMATION,
            "mcp_tunnel_port" to AUTOMATION,
            "mcp_notify" to AUTOMATION,
        )

        private const val WIDGETS = "the hosts each home screen widget shows: widgets belong to this phone's home screen, and are set up again there"

        /** Files that keep their own preferences, and how each travels. */
        val OTHER_STORES = mapOf(
            "MainActivity.kt" to "the last crash, shown once at the next start; this phone's",
            "OmniTermApplication.kt" to "the crash recorder writes MainActivity's last crash (this phone's) and Crash history (CrashLog)",
            "automation/AutomationJobs.kt" to "the next automation job id counter: this phone's allocation counter, persisted so a waiting job is never replaced by a new run; a restored phone starts its own",
            "background/HostCheckTimes.kt" to "when this phone last checked each host, for the widget; cleared at the app's start",
            "data/CrashLog.kt" to "crash logs: the backup's opt-in Crash logs section",
            "data/ssh/SshHostKeyTrust.kt" to "trusted host keys: the backup's knownHosts, with the hosts",
            "data/tunnel/CurrentWifi.kt" to "the Wi-Fi this phone is on, for background checks; never sent anywhere (PRIVACY.md)",
            "incoming/LaunchProof.kt" to "the random value OmniTerm knows its own shortcuts and widgets by; made on each phone, never sent or backed up",
            "ui/AppLockGrace.kt" to "when OmniTerm was last left on this phone, for App Lock's grace time",
            "ui/widget/OmniTermWidget.kt" to WIDGETS,
            "ui/widget/OmniTermWidgetConfigActivity.kt" to WIDGETS,
        )
    }
}

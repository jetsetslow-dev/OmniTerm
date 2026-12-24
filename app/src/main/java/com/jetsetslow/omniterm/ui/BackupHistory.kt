package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.UsageShare
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.AutomationGrantEntity
import com.jetsetslow.omniterm.data.AutomationUseEntity
import com.jetsetslow.omniterm.data.FleetRunEntity
import com.jetsetslow.omniterm.data.FleetRunHistory
import com.jetsetslow.omniterm.data.FleetRunHostEntity
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.McpCallEntity
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.data.UploadName
import com.jetsetslow.omniterm.data.UseOutcome
import com.jetsetslow.omniterm.data.mcp.McpSettings
import org.json.JSONArray
import org.json.JSONObject

/** What an export read for [BackupHistory]'s sections; empty for a section left out. */
internal data class BackupHistoryRows(
    val sessions: List<PersistentSessionEntity> = emptyList(),
    val stacks: List<StackRegistryEntity> = emptyList(),
    val monitoring: List<MetricHistoryEntity> = emptyList(),
    val monitoringStepMs: Long = 0L,
    val fleetRuns: List<Pair<FleetRunEntity, List<FleetRunHostEntity>>> = emptyList(),
    val assistantCalls: List<McpCallEntity> = emptyList(),
    val automationGrants: List<AutomationGrantEntity> = emptyList(),
    /** Each automation token's uses, by grant id. */
    val automationUses: Map<Int, List<AutomationUseEntity>> = emptyMap(),
    val fleetSchedules: List<FleetScheduleEntity> = emptyList(),
    val ansiblePlaybooks: List<com.jetsetslow.omniterm.data.AnsiblePlaybookEntity> = emptyList(),
    val terraformConfigs: List<com.jetsetslow.omniterm.data.TerraformConfigEntity> = emptyList(),
)

/**
 * The backup sections that are history and device state rather than settings: Fleet runs,
 * monitoring history, tmux sessions, Compose stacks and the AI assistant log. Each reads back with
 * the host ids the backup saved; the restore points them at this phone's hosts. A row that does
 * not make sense is skipped rather than failing the restore.
 */
internal object BackupHistory {
    /** Finest first: a backup keeps a point a minute when that fits, and coarser points when not. */
    val MONITORING_STEPS_MS = listOf(60_000L, 5 * 60_000L, 15 * 60_000L, 60 * 60_000L)

    /** About 8 MB of points, a quarter of what a restore reads, so the rest of a backup still fits. */
    const val MONITORING_MAX_POINTS = 160_000

    private const val DAY_MS = 24 * 60 * 60_000L

    /** The finest step whose points fit, or the coarsest: hourly, what the history charts show. */
    suspend fun monitoringStep(pointsAt: suspend (Long) -> Int): Long =
        MONITORING_STEPS_MS.firstOrNull { pointsAt(it) <= MONITORING_MAX_POINTS } ?: MONITORING_STEPS_MS.last()

    /**
     * One entry per host and day, each with its points as [time, cpu, ram, disk, latency, in, out,
     * temperature]: compact, and no array long enough for an older app's limits to refuse it.
     */
    fun monitoringJson(points: List<MetricHistoryEntity>, stepMs: Long): JSONArray {
        val out = JSONArray()
        points.groupBy { it.serverId to Math.floorDiv(it.timestamp, DAY_MS) }.forEach { (key, rows) ->
            val day = JSONArray()
            for (p in rows) {
                day.put(
                    JSONArray().put(p.timestamp).put(tenths(p.cpuUsage)).put(tenths(p.ramUsage)).put(tenths(p.diskUsage))
                        .put(p.latency).put(tenths(p.networkIn)).put(tenths(p.networkOut))
                        .put(p.cpuTemperatureC?.let(::tenths) ?: JSONObject.NULL),
                )
            }
            out.put(JSONObject().put("serverId", key.first).put("stepMs", stepMs).put("points", day))
        }
        return out
    }

    fun monitoringPointCount(arr: JSONArray?): Int =
        objects(arr).sumOf { it.optJSONArray("points")?.length() ?: 0 }

    /** The backup's points by the host id it saved them under. */
    fun monitoringFrom(arr: JSONArray?): Map<Int, List<MetricHistoryEntity>> {
        val byHost = mutableMapOf<Int, MutableList<MetricHistoryEntity>>()
        for (o in objects(arr)) {
            val serverId = o.optInt("serverId", 0).takeIf { it > 0 } ?: continue
            val points = o.optJSONArray("points") ?: continue
            for (i in 0 until points.length()) {
                val p = points.optJSONArray(i) ?: continue
                val time = p.optLong(0, 0L).takeIf { it > 0 } ?: continue
                val values = (1..6).map { p.optDouble(it, Double.NaN) }
                if (values.any { !it.isFinite() }) continue
                byHost.getOrPut(serverId) { mutableListOf() } += MetricHistoryEntity(
                    serverId = serverId,
                    timestamp = time,
                    cpuUsage = UsageShare.clamp(values[0].toFloat()),
                    ramUsage = UsageShare.clamp(values[1].toFloat()),
                    diskUsage = UsageShare.clamp(values[2].toFloat()),
                    latency = values[3].toInt(),
                    networkIn = values[4].toFloat(),
                    networkOut = values[5].toFloat(),
                    cpuTemperatureC = p.optDouble(7, Double.NaN).takeIf { it.isFinite() }?.toFloat(),
                )
            }
        }
        return byHost
    }

    fun fleetRunsJson(runs: List<Pair<FleetRunEntity, List<FleetRunHostEntity>>>): JSONArray = JSONArray().apply {
        for ((run, hosts) in runs) {
            put(
                JSONObject().put("runKey", run.runKey).put("startedAt", run.startedAt).put("finishedAt", run.finishedAt)
                    .put("command", run.command).put("scriptName", run.scriptName ?: JSONObject.NULL).put("source", run.source)
                    .put("pushedFile", run.pushedFile ?: JSONObject.NULL)
                    .put("sudo", run.sudo)
                    .put("inTmux", run.inTmux).put("batchSize", run.batchSize).put("stopOnFailure", run.stopOnFailure)
                    .put("failurePercent", run.failurePercent).put("timeoutMs", run.timeoutMs)
                    .put(
                        "hosts",
                        JSONArray().apply {
                            for (h in hosts) {
                                put(
                                    JSONObject().put("serverId", h.serverId).put("attempt", h.attempt).put("serverName", h.serverName).put("status", h.status)
                                        .put("note", h.note ?: JSONObject.NULL).put("output", h.output).put("truncated", h.truncated),
                                )
                            }
                        },
                    ),
            )
        }
    }

    /** Runs with their hosts, the hosts still under the ids the backup saved. */
    fun fleetRunsFrom(arr: JSONArray?): List<Pair<FleetRunEntity, List<FleetRunHostEntity>>> = objects(arr).mapNotNull { o ->
        val runKey = o.optString("runKey").trim().takeIf { it.isNotEmpty() && it.length <= 200 } ?: return@mapNotNull null
        val startedAt = o.optLong("startedAt", 0L).takeIf { it > 0 } ?: return@mapNotNull null
        val run = FleetRunEntity(
            runKey = runKey,
            startedAt = startedAt,
            finishedAt = o.optLong("finishedAt", startedAt).coerceAtLeast(startedAt),
            command = o.optString("command"),
            scriptName = nullableString(o, "scriptName"),
            source = o.optString("source").takeIf { it in FleetRunHistory.SOURCES } ?: FleetRunHistory.SOURCE_FLEET,
            pushedFile = UploadName.from(nullableString(o, "pushedFile")),
            sudo = o.optBoolean("sudo", false),
            inTmux = o.optBoolean("inTmux", false),
            batchSize = o.optInt("batchSize", 0).coerceIn(0, 1_000),
            stopOnFailure = o.optBoolean("stopOnFailure", false),
            failurePercent = o.optInt("failurePercent", 0).coerceIn(0, 100),
            timeoutMs = o.optLong("timeoutMs", 0L).coerceIn(0L, 24 * 60 * 60_000L),
        )
        val statuses = BroadcastStatus.entries.mapTo(mutableSetOf()) { it.name }
        val hosts = objects(o.optJSONArray("hosts")).mapNotNull { h ->
            val serverId = h.optInt("serverId", 0).takeIf { it != 0 } ?: return@mapNotNull null
            FleetRunHistory.host(
                serverId = serverId,
                serverName = h.optString("serverName"),
                status = h.optString("status").takeIf { it in statuses } ?: BroadcastStatus.Failure.name,
                note = nullableString(h, "note"),
                output = h.optString("output"),
                truncated = h.optBoolean("truncated", false),
                // A backup made before retries were attempts has one result per host: its first.
                attempt = h.optInt("attempt", 1).coerceIn(1, 1_000),
            )
        }.distinctBy { it.serverId to it.attempt }
        run to hosts
    }

    fun sessionsJson(sessions: List<PersistentSessionEntity>): JSONArray = JSONArray().apply {
        for (s in sessions) {
            put(
                JSONObject().put("serverId", s.serverId).put("serverName", s.serverName).put("tmuxName", s.tmuxName)
                    .put("createdAt", s.createdAt).put("backgroundedAt", s.backgroundedAt).put("adopted", s.adopted)
                    .apply { s.controlMode?.let { put("controlMode", it) } },
            )
        }
    }

    fun sessionsFrom(arr: JSONArray?): List<PersistentSessionEntity> = objects(arr).mapNotNull { o ->
        val tmuxName = o.optString("tmuxName").takeIf { it.isNotBlank() && it.length <= 200 } ?: return@mapNotNull null
        val serverId = o.optInt("serverId", 0).takeIf { it > 0 } ?: return@mapNotNull null
        val createdAt = o.optLong("createdAt", 0L).takeIf { it > 0 } ?: return@mapNotNull null
        PersistentSessionEntity(
            tmuxName = tmuxName,
            serverId = serverId,
            serverName = o.optString("serverName"),
            createdAt = createdAt,
            backgroundedAt = o.optLong("backgroundedAt", createdAt),
            adopted = o.optBoolean("adopted", false),
            controlMode = nullableBoolean(o, "controlMode"),
        )
    }

    /** [key]'s true or false; null when absent, null, or not a boolean (an older backup). */
    fun nullableBoolean(o: JSONObject, key: String): Boolean? = when (val value = o.opt(key)) {
        is Boolean -> value
        else -> null
    }

    fun stacksJson(stacks: List<StackRegistryEntity>): JSONArray = JSONArray().apply {
        for (s in stacks) {
            put(
                JSONObject().put("serverId", s.serverId).put("runtime", s.runtime).put("project", s.project)
                    .put("workingDir", s.workingDir).put("configFiles", s.configFiles).put("lastSeenAt", s.lastSeenAt),
            )
        }
    }

    fun stacksFrom(arr: JSONArray?): List<StackRegistryEntity> = objects(arr).mapNotNull { o ->
        val serverId = o.optInt("serverId", 0).takeIf { it > 0 } ?: return@mapNotNull null
        val runtime = o.optString("runtime").takeIf { it == "docker" || it == "podman" } ?: return@mapNotNull null
        val project = o.optString("project").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        StackRegistryEntity(
            serverId = serverId,
            runtime = runtime,
            project = project,
            workingDir = o.optString("workingDir"),
            configFiles = o.optString("configFiles"),
            lastSeenAt = o.optLong("lastSeenAt", 0L),
        )
    }

    fun assistantCallsJson(calls: List<McpCallEntity>): JSONArray = JSONArray().apply {
        for (c in calls) {
            put(
                JSONObject().put("at", c.at).put("client", c.client).put("tool", c.tool)
                    .put("outcome", c.outcome).put("detail", c.detail).put("runKey", c.runKey ?: JSONObject.NULL),
            )
        }
    }

    fun assistantCallsFrom(arr: JSONArray?): List<McpCallEntity> = objects(arr).mapNotNull { o ->
        val at = o.optLong("at", 0L).takeIf { it > 0 } ?: return@mapNotNull null
        McpCallEntity(
            at = at,
            client = o.optString("client"),
            tool = o.optString("tool"),
            outcome = outcome(o),
            detail = o.optString("detail"),
            runKey = runKey(o),
        )
    }

    /** One automation token's uses, for its grant in the Automation section. */
    fun usesJson(uses: List<AutomationUseEntity>): JSONArray = JSONArray().apply {
        for (u in uses) {
            put(
                JSONObject().put("at", u.at).put("outcome", u.outcome).put("detail", u.detail)
                    .put("runKey", u.runKey ?: JSONObject.NULL),
            )
        }
    }

    /** A grant's uses, not yet pointed at a grant on this phone (grantId 0). */
    fun usesFrom(arr: JSONArray?): List<AutomationUseEntity> = objects(arr).mapNotNull { o ->
        val at = o.optLong("at", 0L).takeIf { it > 0 } ?: return@mapNotNull null
        AutomationUseEntity(grantId = 0, at = at, outcome = outcome(o), detail = o.optString("detail").take(Automation.USE_DETAIL_CHARS), runKey = runKey(o))
    }

    private fun outcome(o: JSONObject): String = o.optString("outcome").takeIf { it in UseOutcome.ALL } ?: UseOutcome.FAILED

    /** A run link of the shape runs are given, or none: it only ever opens a run in the history. */
    private fun runKey(o: JSONObject): String? =
        nullableString(o, "runKey")?.takeIf { NotificationLinks.parseFleetRun(listOf("fleet-run", it)) != null }

    private fun objects(arr: JSONArray?): List<JSONObject> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull(arr::optJSONObject)

    private fun nullableString(o: JSONObject, key: String): String? =
        if (!o.has(key) || o.isNull(key)) null else o.optString(key)

    private fun tenths(value: Float): Double = Math.round(value * 10.0) / 10.0
}

/** The grants a backup carries that can be added here, and each one it could not, named with why. */
internal data class RestoredGrants(
    val grants: List<Pair<AutomationGrantEntity, List<AutomationUseEntity>>>,
    /** A dropped grant's label and the reason it was dropped, for the restore's report. */
    val dropped: List<String>,
)

/** An assistant's settings to write, and how many of its hosts this phone has none of. */
internal data class RestoredAssistant(
    val settings: Map<String, String>,
    /** Hosts (and a tunnel host) the backup named that no restored or existing host matches. */
    val unmappedHosts: Int,
)

/**
 * Automation, the AI assistant and App Lock: what lets other apps, assistants or a person in. A
 * backup carries them, so a restored phone works as the old one did (user, Nov 9), but a restore
 * never switches automation or the assistant on, and never takes a lock away.
 */
internal object BackupAccess {
    /** App Lock's settings, restored only to turn a lock on (see [appLockToRestore]). */
    val APP_LOCK_SETTINGS = setOf("app_pin", "app_lock_enabled", "app_lock_grace_ms")

    private val SHA256_HEX = Regex("[0-9a-f]{64}")

    /**
     * The Automation section: each grant with its script by category and name, as alert rules
     * name theirs, and the hosts the backup has; and the assistant's settings, without its switch.
     */
    fun automationJson(
        grants: List<AutomationGrantEntity>,
        settings: Map<String, String>,
        scriptRef: (Int) -> JSONObject?,
        exportedServerIds: Set<Int>,
        uses: Map<Int, List<AutomationUseEntity>> = emptyMap(),
    ): JSONObject {
        val grantArr = JSONArray()
        for (g in grants) {
            val script = scriptRef(g.scriptId) ?: continue
            val hosts = Automation.parseServerIds(g.serverIds).filter { it in exportedServerIds }
            if (hosts.isEmpty()) continue
            grantArr.put(
                JSONObject().put("script", script).put("serverIds", JSONArray(hosts)).put("tokenHash", g.tokenHash)
                    .put("label", g.label).put("createdAt", g.createdAt).put("lastUsedAt", g.lastUsedAt ?: JSONObject.NULL)
                    .put("notify", RunNotify.of(g.notify)).put("uses", BackupHistory.usesJson(uses[g.id].orEmpty())),
            )
        }
        val out = JSONObject().put("grants", grantArr)
        if (settings[McpSettings.TOKEN_HASH] != null || settings[McpSettings.HOSTS] != null) {
            val tunnelHost = settings[McpSettings.TUNNEL_HOST]?.toIntOrNull()?.takeIf { it in exportedServerIds }
            out.put(
                "assistant",
                JSONObject()
                    .put("tokenHash", settings[McpSettings.TOKEN_HASH] ?: JSONObject.NULL)
                    .put("hosts", JSONArray(Automation.parseServerIds(settings[McpSettings.HOSTS].orEmpty()).filter { it in exportedServerIds }))
                    .put("anyCommand", settings[McpSettings.ANY_COMMAND] == "true")
                    .put("port", McpSettings.port(settings[McpSettings.PORT]) ?: JSONObject.NULL)
                    .put("tunnelHost", tunnelHost ?: JSONObject.NULL)
                    .put("tunnelPort", tunnelHost?.let { McpSettings.port(settings[McpSettings.TUNNEL_PORT]) } ?: JSONObject.NULL)
                    .put("notify", RunNotify.of(settings[McpSettings.NOTIFY])),
            )
        }
        return out
    }

    fun grantCount(obj: JSONObject?): Int = obj?.optJSONArray("grants")?.length() ?: 0

    fun hasAssistant(obj: JSONObject?): Boolean = obj?.optJSONObject("assistant") != null

    /**
     * The grants to add, pointed at this phone's scripts and hosts by [scriptId] and [serverId],
     * each with its uses. A grant whose script, or every host, is not here is skipped; so is one
     * with a malformed token.
     */
    fun grantsFrom(
        obj: JSONObject?,
        scriptId: (JSONObject?) -> Int?,
        serverId: (Int) -> Int?,
    ): RestoredGrants {
        val arr = obj?.optJSONArray("grants") ?: return RestoredGrants(emptyList(), emptyList())
        val grants = mutableListOf<Pair<AutomationGrantEntity, List<AutomationUseEntity>>>()
        val dropped = mutableListOf<String>()
        val seenTokenHashes = mutableSetOf<String>()
        fun recordDropped(label: String, reason: String) {
            dropped += "${label.ifBlank { "unnamed token" }} ($reason)"
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = o.optString("label").take(200)
            val tokenHash = o.optString("tokenHash").takeIf { SHA256_HEX.matches(it) }
                ?: run { recordDropped(label, "malformed token"); continue }
            if (tokenHash in seenTokenHashes) {
                recordDropped(label, "duplicate token in the backup")
                continue
            }
            val script = scriptId(o.optJSONObject("script"))
                ?: run { recordDropped(label, "its script was not restored"); continue }
            val ids = o.optJSONArray("serverIds")
            val rawHosts = (0 until (ids?.length() ?: 0)).mapNotNull { ids!!.optInt(it, 0).takeIf { id -> id > 0 } }
            val hosts = rawHosts.mapNotNull(serverId)
            if (hosts.isEmpty()) {
                recordDropped(label, if (rawHosts.isEmpty()) "no hosts in the backup" else "none of its hosts were restored")
                continue
            }
            seenTokenHashes.add(tokenHash)
            grants += AutomationGrantEntity(
                scriptId = script,
                serverIds = Automation.joinServerIds(hosts),
                tokenHash = tokenHash,
                label = label,
                createdAt = o.optLong("createdAt", 0L).takeIf { it > 0 } ?: System.currentTimeMillis(),
                lastUsedAt = o.optLong("lastUsedAt", 0L).takeIf { it > 0 },
                notify = RunNotify.of(o.optString("notify")),
            ) to BackupHistory.usesFrom(o.optJSONArray("uses"))
        }
        return RestoredGrants(grants, dropped)
    }

    /**
     * The assistant's settings to write, its hosts pointed at this phone's by [serverId], and its
     * switch off; null when the backup has none.
     */
    fun assistantFrom(obj: JSONObject?, serverId: (Int) -> Int?): RestoredAssistant? {
        val o = obj?.optJSONObject("assistant") ?: return null
        val ids = o.optJSONArray("hosts")
        val rawHosts = (0 until (ids?.length() ?: 0)).mapNotNull { ids!!.optInt(it, 0).takeIf { id -> id > 0 } }
        val hosts = rawHosts.mapNotNull(serverId)
        val rawTunnelHost = o.optInt("tunnelHost", 0)
        val tunnelHost = rawTunnelHost.takeIf { it > 0 }?.let(serverId)
        val unmappedHosts = rawHosts.size - hosts.size + if (rawTunnelHost > 0 && tunnelHost == null) 1 else 0
        val out = mutableMapOf(
            McpSettings.ENABLED to "false",
            McpSettings.HOSTS to Automation.joinServerIds(hosts),
            McpSettings.ANY_COMMAND to o.optBoolean("anyCommand", false).toString(),
            McpSettings.TUNNEL_HOST to tunnelHost?.toString().orEmpty(),
            McpSettings.NOTIFY to RunNotify.of(o.optString("notify")),
        )
        o.optString("tokenHash").takeIf { SHA256_HEX.matches(it) }?.let { out[McpSettings.TOKEN_HASH] = it }
        McpSettings.port(o.opt("port")?.toString())?.let { out[McpSettings.PORT] = it.toString() }
        if (tunnelHost != null) McpSettings.port(o.opt("tunnelPort")?.toString())?.let { out[McpSettings.TUNNEL_PORT] = it.toString() }
        return RestoredAssistant(out, unmappedHosts)
    }

    /**
     * App Lock's settings to write from a backup's [settings]: all of them when the backup's lock
     * is on with a PIN, and none otherwise, so restoring an unlocked phone's backup never turns
     * this phone's lock off. Biometrics and the failed-attempt lockout stay with each phone.
     */
    fun appLockToRestore(settings: JSONObject?): Map<String, String> {
        val pin = settings?.optString("app_pin").orEmpty()
        if (pin.isBlank() || settings?.optString("app_lock_enabled") != "true") return emptyMap()
        val out = mutableMapOf("app_pin" to pin, "app_lock_enabled" to "true")
        settings.optString("app_lock_grace_ms").toLongOrNull()?.takeIf { it >= 0 }?.let { out["app_lock_grace_ms"] = it.toString() }
        return out
    }
}

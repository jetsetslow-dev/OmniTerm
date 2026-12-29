package com.jetsetslow.omniterm.data.mcp

import com.jetsetslow.omniterm.data.UsageShare
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.ScriptParams
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SimContainer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** An alert that is firing on a host, as `host_status` reports it. */
data class McpAlert(val metric: String, val mount: String?, val value: Float, val threshold: Float, val severity: String, val since: Long, val acknowledged: Boolean)

/** What the phone is asked to approve before a tool runs anything on a host. */
data class McpApprovalRequest(
    val clientName: String,
    val action: String,
    val hosts: List<String>,
    val command: String,
    val dangerHits: List<String>,
)

/** A host's containers, and in [missing] which runtime did not list its own, and why. */
data class McpContainers(val rows: List<SimContainer>, val missing: String? = null)

/**
 * What the tools need from the app. Only the hosts the user picked for AI assistants are ever
 * passed in or out; the tools never see an address, a user name, a password, a key or a note.
 */
interface McpBackend {
    /** The hosts the user lets AI assistants see, in the app's order. */
    suspend fun exposedHosts(): List<ServerEntity>
    suspend fun latestMetric(serverId: Int): MetricHistoryEntity?
    suspend fun activeAlerts(serverId: Int): List<McpAlert>
    suspend fun scripts(): List<QuickScriptEntity>
    /** Whether the user lets assistants ask for any command, not only saved scripts. */
    suspend fun anyCommandAllowed(): Boolean
    /**
     * The SHA-256 (hex) of the token assistants must present now, or null when the token was
     * revoked or the server is off. Only the hash is ever asked for, never the token. A run that
     * authenticated with a different hash is refused, so rotating the token while it waits for
     * approval still stops it.
     */
    suspend fun currentTokenHash(): String?
    /** The host's containers, or the reason they could not be listed. */
    suspend fun containers(server: ServerEntity): Result<McpContainers>
    /** Asks on the phone; false when the user says no or does not answer in time. */
    suspend fun approve(request: McpApprovalRequest): Boolean
    /** The danger list's hits for [command], shown when approving. */
    fun dangerHits(command: String): List<String>
    /** Runs [script] on [servers]; [values] fill its `{{values}}`, and null runs the command exactly as typed. */
    suspend fun run(
        script: QuickScriptEntity,
        servers: List<ServerEntity>,
        values: Map<String, String>?,
        by: String,
        notRun: List<Automation.HostResult> = emptyList(),
    ): Automation.RunResult
}

/**
 * OmniTerm's MCP tools. Reading is free; running anything is approved on the phone each time,
 * whatever the client's own settings say. The tool names and descriptions stay fixed, so a client
 * that pinned them sees no change (tufantunc/ssh-mcp#214).
 */
class McpTools(private val backend: McpBackend) {
    suspend fun all(): List<McpTool> = buildList {
        add(listHosts)
        add(hostStatus)
        add(listContainers)
        add(listScripts)
        add(runScript)
        if (backend.anyCommandAllowed()) add(runCommand)
    }

    private val listHosts = McpTool(
        name = "list_hosts",
        title = "List hosts",
        description = "Lists the servers the OmniTerm user has shared with AI assistants: id, name, group, " +
            "whether OmniTerm last saw it online, its health score (0-100, or null when unknown) and its " +
            "latency. Addresses and sign-in details are never shared. Use the id with the other tools.",
        inputSchema = schema(),
        readOnly = true, destructive = false, idempotent = true, openWorld = false,
    ) { _, _ ->
        val hosts = backend.exposedHosts()
        val rows = buildJsonArray { hosts.forEach { add(hostJson(it)) } }
        structured(buildJsonObject { put("hosts", rows) }, if (hosts.isEmpty()) NO_HOSTS else null)
    }

    private val hostStatus = McpTool(
        name = "host_status",
        title = "Host status",
        description = "Gives a shared host's latest metrics as OmniTerm last measured them (CPU, memory and disk " +
            "use in percent, CPU temperature, network in and out in KB/s, latency) and the alerts firing on it " +
            "(not those paused while its auto refresh is off). " +
            "Without host_id, gives every shared host. Reads OmniTerm's own records; nothing runs on the host.",
        inputSchema = schema(optional = mapOf("host_id" to intProp("A host id from list_hosts"))),
        readOnly = true, destructive = false, idempotent = true, openWorld = false,
    ) { args, _ ->
        val hosts = args.optionalInt("host_id")?.let { listOf(host(it)) } ?: backend.exposedHosts()
        val rows = buildJsonArray {
            hosts.forEach { srv ->
                add(
                    buildJsonObject {
                        put("host", hostJson(srv))
                        val m = backend.latestMetric(srv.id)
                        if (m == null) put("metrics", null as String?) else putJsonObject("metrics") {
                            put("measured_at_ms", m.timestamp)
                            put("cpu_percent", UsageShare.clamp(m.cpuUsage))
                            put("memory_percent", UsageShare.clamp(m.ramUsage))
                            put("disk_percent", UsageShare.clamp(m.diskUsage))
                            put("cpu_temperature_c", m.cpuTemperatureC)
                            put("network_in_kbps", m.networkIn)
                            put("network_out_kbps", m.networkOut)
                            put("latency_ms", m.latency)
                        }
                        putJsonArray("alerts") {
                            backend.activeAlerts(srv.id).forEach { a ->
                                add(
                                    buildJsonObject {
                                        put("metric", a.metric)
                                        put("mount", a.mount)
                                        put("value", a.value)
                                        put("threshold", a.threshold)
                                        put("severity", a.severity)
                                        put("since_ms", a.since)
                                        put("acknowledged", a.acknowledged)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        }
        structured(buildJsonObject { put("hosts", rows) }, if (hosts.isEmpty()) NO_HOSTS else null)
    }

    private val listContainers = McpTool(
        name = "list_containers",
        title = "List containers",
        description = "Lists the Docker or Podman containers on a shared host: name, image, state, health, " +
            "published ports and Compose project. Signs in to the host to read them; changes nothing.",
        inputSchema = schema(required = mapOf("host_id" to intProp("A host id from list_hosts"))),
        readOnly = true, destructive = false, idempotent = true, openWorld = true,
    ) { args, _ ->
        val srv = host(args.requiredInt("host_id"))
        val listed = backend.containers(srv).getOrElse {
            throw McpToolError(it.message ?: "Could not list containers on ${srv.name}", refused = false)
        }
        val rows = buildJsonArray {
            listed.rows.forEach { c ->
                add(
                    buildJsonObject {
                        put("name", c.name)
                        put("image", c.image)
                        put("state", c.status)
                        put("health", c.health.takeUnless { it.isBlank() || it == "none" })
                        put("ports", c.ports.ifBlank { null })
                        put("compose_project", c.group.takeUnless { it == "standalone" })
                    },
                )
            }
        }
        structured(buildJsonObject { put("host", hostJson(srv)); put("containers", rows); listed.missing?.let { put("incomplete", it) } })
    }

    private val listScripts = McpTool(
        name = "list_scripts",
        title = "List saved scripts",
        description = "Lists the scripts saved in OmniTerm that run_script can run: id, name, category, the OS " +
            "it is for, and the {{values}} it takes with whether each has a default. The commands themselves " +
            "are not shared; the user sees each one when approving it.",
        inputSchema = schema(),
        readOnly = true, destructive = false, idempotent = true, openWorld = false,
    ) { _, _ ->
        val rows = buildJsonArray {
            backend.scripts().forEach { s ->
                add(
                    buildJsonObject {
                        put("id", s.id)
                        put("name", s.name)
                        put("category", s.category)
                        put("target_os", s.targetOs)
                        putJsonArray("values") {
                            ScriptParams.parse(s.command).forEach { p ->
                                add(buildJsonObject { put("name", p.name); put("has_default", p.default.isNotEmpty()) })
                            }
                        }
                    },
                )
            }
        }
        structured(buildJsonObject { put("scripts", rows) })
    }

    private val runScript = McpTool(
        name = "run_script",
        title = "Run a saved script",
        description = "Runs a saved script (an id from list_scripts) on one or more shared hosts and returns each " +
            "host's exit status and output. The OmniTerm user must approve every run on their phone; a run " +
            "they refuse, or do not answer within two minutes, does not happen. values fills the script's " +
            "{{values}}; a value left out uses its default.",
        inputSchema = schema(
            required = mapOf(
                "script_id" to intProp("A script id from list_scripts"),
                "host_ids" to hostIdsProp(),
            ),
            optional = mapOf(
                "values" to buildJsonObject {
                    put("type", "object")
                    put("description", "The script's {{values}} by name")
                    putJsonObject("additionalProperties") { put("type", "string") }
                },
            ),
        ),
        readOnly = false, destructive = true, idempotent = false, openWorld = true,
    ) { args, caller ->
        val script = backend.scripts().find { it.id == args.requiredInt("script_id") }
            ?: throw McpToolError("No saved script has that id; call list_scripts")
        val values = (args["values"] as? JsonObject).orEmpty().mapValues { (name, v) ->
            (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw McpToolError("The value $name must be a string")
        }
        val known = ScriptParams.parse(script.command)
        values.keys.firstOrNull { name -> known.none { it.name == name } }?.let { throw McpToolError("${script.name} has no value called $it") }
        known.firstOrNull { it.default.isEmpty() && values[it.name].isNullOrEmpty() }?.let {
            throw McpToolError("${script.name} needs a value for ${it.name}")
        }
        execute(
            script, hostsFor(args), values, caller, script.name,
            shown = ScriptParams.preview(script.command, values), requiresAnyCommand = false, savedScriptId = script.id,
        )
    }

    private val runCommand = McpTool(
        name = "run_command",
        title = "Run a command",
        description = "Runs one shell command on one or more shared hosts and returns each host's exit status and " +
            "output. Offered only when the OmniTerm user allows any command. The user must approve every run on " +
            "their phone, where the command is shown in full; a run they refuse, or do not answer within two " +
            "minutes, does not happen.",
        inputSchema = schema(
            required = mapOf(
                "command" to buildJsonObject { put("type", "string"); put("description", "The command, as typed into the host's shell") },
                "host_ids" to hostIdsProp(),
            ),
        ),
        readOnly = false, destructive = true, idempotent = false, openWorld = true,
    ) { args, caller ->
        if (!backend.anyCommandAllowed()) throw McpToolError("The OmniTerm user has not allowed any command; use run_script")
        val command = (args["command"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.takeIf { it.isNotEmpty() } ?: throw McpToolError("command must be a non-empty string")
        if (command.length > MAX_COMMAND_CHARS) throw McpToolError("command is longer than $MAX_COMMAND_CHARS characters")
        val script = QuickScriptEntity(emoji = "", name = "Command from ${caller.clientName}", command = command, color = "cyan")
        // A typed command is not a template: braces in it are the shell's, not values to fill.
        execute(script, hostsFor(args), values = null, caller, command, shown = command, requiresAnyCommand = true)
    }

    private suspend fun execute(
        script: QuickScriptEntity,
        hosts: List<ServerEntity>,
        values: Map<String, String>?,
        caller: McpCaller,
        action: String,
        shown: String,
        requiresAnyCommand: Boolean,
        savedScriptId: Int? = null,
    ): McpToolResult {
        val approved = backend.approve(
            McpApprovalRequest(
                VisibleText.of(caller.clientName), VisibleText.of(action), hosts.map { VisibleText.of(it.name) },
                VisibleText.of(shown), backend.dangerHits(shown),
            ),
        )
        if (!approved) throw McpToolError("The OmniTerm user did not approve this run, so nothing ran")
        // The user may have changed the settings while deciding (the wait is up to two minutes):
        // re-resolve this call's authorization now, before anything runs. The token must still be
        // the one the call authenticated with (null here only for a direct caller with no auth
        // context threaded through), a typed command must still be allowed, and each approved host
        // must still be shared; the fresh host rows are the ones that run.
        val authenticated = caller.tokenHash
        if (authenticated != null && backend.currentTokenHash() != authenticated) {
            throw McpToolError("OmniTerm's AI access changed while this run waited for approval, so nothing ran")
        }
        if (requiresAnyCommand && !backend.anyCommandAllowed()) {
            throw McpToolError("The OmniTerm user has not allowed any command; use run_script")
        }
        val sharedNow = backend.exposedHosts().associateBy { it.id }
        val stillShared = hosts.mapNotNull { sharedNow[it.id] }
        val dropped = hosts.filter { it.id !in sharedNow }
        if (stillShared.isEmpty()) {
            throw McpToolError(
                "Nothing ran: ${dropped.joinToString(", ") { it.name }} " +
                    "${if (dropped.size == 1) "is" else "are"} no longer shared with AI assistants",
            )
        }
        // The approval preview showed this saved script's command; the wait for the answer can
        // outlast an edit or a delete on the phone, so the row is re-read by id now and only
        // the exact command that was approved may run. A typed command (no saved id) was shown
        // verbatim and needs no re-read.
        val scriptToRun = if (savedScriptId != null) {
            val current = backend.scripts().find { it.id == savedScriptId }
                ?: throw McpToolError("The saved script was deleted while this run waited for approval, so nothing ran")
            if (current.command != script.command) {
                throw McpToolError("The saved script changed while this run waited for approval, so nothing ran")
            }
            current
        } else {
            script
        }
        val result = backend.run(
            scriptToRun, stillShared, values, caller.clientName,
            dropped.map { Automation.HostResult(it.id, it.name, exit = null, output = "", note = NOT_SHARED_NOTE, skipped = true) },
        )
        result.error?.let { throw McpToolError(it) }
        val droppedNote = dropped.takeIf { it.isNotEmpty() }?.let {
            "Not run (no longer shared with AI assistants): ${it.joinToString(", ") { srv -> srv.name }}"
        }
        val rows = buildJsonArray {
            result.hosts.forEach { h -> add(runHostRow(h.serverId, h.name, h.exit != null, h.exit, tail(h.output), h.note)) }
            // The run already carries the hosts dropped before it started as skipped rows: only
            // add one here if a backend left it out, never a second copy.
            dropped.filter { srv -> result.hosts.none { it.serverId == srv.id } }
                .forEach { srv -> add(runHostRow(srv.id, srv.name, false, null, "", NOT_SHARED_NOTE)) }
        }
        val baseText = result.combinedOutput().ifBlank { result.errorMessage ?: "Done; no output." }
        return McpToolResult(
            text = droppedNote?.let { "$baseText\n$it" } ?: baseText,
            structured = buildJsonObject {
                put("succeeded", result.succeeded)
                put("hosts", rows)
            },
            isError = !result.succeeded,
            runKey = result.runKey,
            // The record's detail is capped, so the note goes in first: a long ran-detail is cut
            // instead of the dropped hosts' note.
            detail = droppedNote?.let { note ->
                val room = (Automation.USE_DETAIL_CHARS - note.length - 2).coerceAtLeast(0)
                listOf(result.useDetail().take(room).trimEnd(), note).filter { it.isNotEmpty() }.joinToString("; ")
            } ?: result.useDetail(),
        )
    }

    private fun runHostRow(hostId: Int, name: String, ran: Boolean, exit: Int?, output: String, note: String?) =
        buildJsonObject {
            put("host_id", hostId)
            put("name", name)
            put("ran", ran)
            put("exit", exit)
            put("output", output)
            put("note", note)
        }

    private suspend fun host(id: Int): ServerEntity =
        backend.exposedHosts().find { it.id == id } ?: throw McpToolError("No shared host has id $id; call list_hosts")

    private suspend fun hostsFor(args: JsonObject): List<ServerEntity> {
        val ids = (args["host_ids"] as? JsonArray)?.map { (it as? JsonPrimitive)?.wholeNumber() ?: throw McpToolError("host_ids must be numbers") }
            ?: throw McpToolError("host_ids is required")
        if (ids.isEmpty()) throw McpToolError("host_ids must name at least one host")
        if (ids.size > MAX_HOSTS) throw McpToolError("At most $MAX_HOSTS hosts at once")
        val shared = backend.exposedHosts().associateBy { it.id }
        return ids.distinct().map { shared[it] ?: throw McpToolError("No shared host has id $it; call list_hosts") }
    }

    private fun hostJson(srv: ServerEntity) = buildJsonObject {
        put("id", srv.id)
        put("name", srv.name)
        put("group", srv.groupName)
        put("online", srv.status == "online")
        put("health_score", srv.healthScore.takeIf { it in 0..100 })
        put("latency_ms", srv.lastLatency.takeIf { it > 0 })
    }

    private fun structured(data: JsonObject, text: String? = null) = McpToolResult(text ?: data.toString(), data)

    private fun tail(text: String) = if (text.length > HOST_OUTPUT_CHARS) text.takeLast(HOST_OUTPUT_CHARS) else text

    companion object {
        const val MAX_HOSTS = 20
        const val MAX_COMMAND_CHARS = 8_000
        const val HOST_OUTPUT_CHARS = 16_000
        private const val NO_HOSTS = "The OmniTerm user has not shared any hosts with AI assistants."
        private const val NOT_SHARED_NOTE = "Not run: no longer shared with AI assistants"

        private fun JsonObject.optionalInt(key: String): Int? = when (val v = this[key]) {
            null -> null
            is JsonPrimitive -> v.wholeNumber() ?: throw McpToolError("$key must be a number")
            else -> throw McpToolError("$key must be a number")
        }

        /** A JSON number with no fraction; "1" in quotes is a string, as the schema says. */
        private fun JsonPrimitive.wholeNumber(): Int? = if (isString) null else intOrNull

        private fun JsonObject.requiredInt(key: String): Int = optionalInt(key) ?: throw McpToolError("$key is required")

        private fun intProp(description: String) = buildJsonObject { put("type", "integer"); put("description", description) }

        private fun hostIdsProp() = buildJsonObject {
            put("type", "array")
            put("description", "Host ids from list_hosts")
            putJsonObject("items") { put("type", "integer") }
            put("minItems", 1)
            put("maxItems", MAX_HOSTS)
        }

        private fun schema(required: Map<String, JsonObject> = emptyMap(), optional: Map<String, JsonObject> = emptyMap()) = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { (required + optional).forEach { (k, v) -> put(k, v) } }
            if (required.isNotEmpty()) putJsonArray("required") { required.keys.forEach { add(JsonPrimitive(it)) } }
            put("additionalProperties", false)
        }
    }
}

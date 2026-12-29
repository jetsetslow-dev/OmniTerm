package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.StackRegistryEntity

/** The group `docker ps` is parsed into for containers no Compose project owns. */
const val STANDALONE_GROUP = "standalone"

/** What a stack, or one service of it, is doing as a whole. [UNHEALTHY] wins over everything else. */
enum class StackState { RUNNING, PARTLY, UNHEALTHY, RESTARTING, PAUSED, STOPPED, DOWN }

fun stackState(containers: List<SimContainer>): StackState = when {
    containers.isEmpty() -> StackState.DOWN
    containers.any { it.health == "unhealthy" } -> StackState.UNHEALTHY
    containers.any { it.status == "restarting" } -> StackState.RESTARTING
    containers.all { it.status == "running" } -> StackState.RUNNING
    containers.any { it.status == "running" } -> StackState.PARTLY
    containers.any { it.status == "paused" } -> StackState.PAUSED
    else -> StackState.STOPPED
}

/** One service of a stack, or one container of the standalone group. */
data class StackService(val name: String, val containers: List<SimContainer>) {
    val state = stackState(containers)
    val running = containers.count { it.status == "running" }
    val needsAttention = containers.any { HostChecks.containerProblem(it) != null }
    /** The container a shell opens in. */
    val shellContainer = containers.firstOrNull { it.status == "running" }
    val ports = containers.flatMap { publishedPorts(it.ports) }.distinct()

    /** Whether [query] is in the service's, a container's or an image's name. */
    fun matches(query: String): Boolean {
        val text = query.trim()
        return text.isEmpty() || name.contains(text, ignoreCase = true) ||
            containers.any { it.name.contains(text, ignoreCase = true) || it.image.contains(text, ignoreCase = true) }
    }
}

/** One published port row of [PendingStackPorts]: its service, its container and its ports text. */
data class PendingStackPortRow(val service: String, val container: String, val ports: String)

/** A stack on the list: one with containers, or one taken [down] that OmniTerm remembers. */
data class StackSummary(
    val name: String,
    val runtime: String,
    val workingDir: String,
    val configFiles: String,
    val services: List<StackService>,
    val down: StackRegistryEntity? = null,
) {
    val key = "$runtime:$name"
    val containers = services.flatMap { it.containers }
    val state = stackState(containers)
    val running = containers.count { it.status == "running" }
    val restarts = containers.sumOf { it.restartCount }
    val isStandalone = name == STANDALONE_GROUP && down == null
    /** Compose needs the project's folder; without it (or for the standalone group) nothing can run. */
    val canCompose = !isStandalone && workingDir.isNotBlank()
    val needsAttention = services.any { it.needsAttention }
    val createdOn = containers.mapNotNull { it.createdAt.takeIf(String::isNotBlank) }.minOrNull()?.take(10)
    val portRows = services.flatMap { service ->
        service.containers.filter { it.ports.isNotBlank() && it.ports != "—" }
            .map { PendingStackPortRow(service.name, it.name, it.ports) }
    }
    val ports = services.flatMap { it.ports }.distinct().sortedBy { it.substringBefore('-').toIntOrNull() ?: Int.MAX_VALUE }
}

/** The host ports in [ports] as `docker ps` prints them: `0.0.0.0:8080->80/tcp, :::8080->80/tcp` is `8080`. */
fun publishedPorts(ports: String): List<String> =
    ports.split(',').filter { "->" in it }.map { it.substringBefore("->").substringAfterLast(':').trim() }
        .filter { it.isNotEmpty() }.distinct()

/**
 * The stacks of [containers] and the [downed] ones, by name: the order never depends on state or on
 * `docker ps`, which lists the newest container first, so a card stays where it was after an
 * action. Containers of no stack come last, each as a service of its own.
 */
fun stackSummaries(containers: List<SimContainer>, downed: List<StackRegistryEntity>): List<StackSummary> {
    val live = containers.groupBy { it.runtime to it.group }.map { (key, list) ->
        val (runtime, name) = key
        val configFiles = list.firstOrNull { it.composeConfigFiles.isNotBlank() }?.composeConfigFiles.orEmpty()
        StackSummary(
            name = name,
            runtime = runtime,
            // Podman/podman-compose frequently sets the config_files label but not working_dir; the
            // helper falls back to the first absolute config file's directory, where `compose` runs.
            workingDir = RemoteParsers.composeStackWorkingDir(
                list.firstOrNull { it.composeWorkingDir.isNotBlank() }?.composeWorkingDir.orEmpty(), configFiles,
            ),
            configFiles = configFiles,
            services = if (name == STANDALONE_GROUP) {
                // `app_web` and `app_db` started by hand are two containers, not a service "app".
                list.map { StackService(it.name, listOf(it)) }.sortedBy { it.name }
            } else {
                list.groupBy { it.composeService.ifBlank { it.name.substringBefore('_') } }
                    .map { (service, its) -> StackService(service.ifBlank { "service" }, its.sortedBy { it.name }) }
                    .sortedBy { it.name }
            },
        )
    }
    val gone = downed.filter { d -> live.none { it.runtime == d.runtime && it.name == d.project } }
        .map { StackSummary(it.project, it.runtime, it.workingDir, it.configFiles, emptyList(), down = it) }
    return (live + gone).sortedWith(compareBy({ it.isStandalone }, { it.name.lowercase() }, { it.name }, { it.runtime }))
}

/** [services] with the ones that need attention first, each part keeping its order. */
fun problemsFirst(services: List<StackService>): List<StackService> = services.sortedByDescending { it.needsAttention }

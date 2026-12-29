package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.FleetScheduleTiming
import com.jetsetslow.omniterm.data.FleetTargetSetEntity
import com.jetsetslow.omniterm.data.HostTags
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.ServerEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * The hosts Fleet works on: all but those left out of Fleet in their server form (owner,
 * 2026-12-08). Fleet's screen, its schedules, its runs and Tasker's and AI assistants' runs start
 * from this list. An alert's runbook is its own host's, not Fleet's, so it reaches a host left out.
 */
fun fleetHosts(hosts: List<ServerEntity>): List<ServerEntity> = hosts.filter { it.inFleet }

/**
 * Every tag a Fleet picker offers: the hosts' tags plus the already-picked ones (so a
 * picked tag whose hosts left can still be unpicked), once each, first spelling kept,
 * sorted. Folding is root-locale (`lowercase()`), the same identity [HostTags] dedupes by — a
 * default-locale fold would split or merge tags differently (Turkish dotted/dotless i)
 * between the picker and the hosts it targets.
 */
fun fleetTagChoices(hostTags: List<String>, pickedTags: List<String>): List<String> =
    (hostTags + pickedTags).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

/**
 * What a Fleet run is for: picked hosts, every host in the picked groups, or the hosts with the
 * picked tags (all of them when [allTags], any otherwise). Whether a host is online is decided
 * where the targets are used; [matches] only says whether it is one of them.
 *
 * Idea credit: Termix Fleets' tag rules and Termius' saved targets.
 */
data class FleetTargets(
    val mode: FleetTargetMode,
    val serverIds: Set<Int> = emptySet(),
    val groups: Set<String> = emptySet(),
    val tags: List<String> = emptyList(),
    val allTags: Boolean = false,
) {
    /** Whether a run on these targets reaches [host], of the [fleetHosts] it is given. */
    fun matches(host: ServerEntity): Boolean = when (mode) {
        FleetTargetMode.Servers -> host.id in serverIds
        FleetTargetMode.Groups -> host.groupName.orEmpty() in groups
        FleetTargetMode.Tags -> tags.isNotEmpty() &&
            if (allTags) tags.all { HostTags.has(host, it) } else tags.any { HostTags.has(host, it) }
    }

    /** Nothing is picked in this mode. */
    val isEmpty: Boolean
        get() = when (mode) {
            FleetTargetMode.Servers -> serverIds.isEmpty()
            FleetTargetMode.Groups -> groups.isEmpty()
            FleetTargetMode.Tags -> tags.isEmpty()
        }

    /** These targets saved as [name]; only this mode's picks are kept. */
    fun toSet(name: String, id: Int = 0) = FleetTargetSetEntity(
        id = id,
        name = name.trim().take(MAX_NAME),
        mode = mode.name,
        serverIds = if (mode == FleetTargetMode.Servers) jsonOf(serverIds.sorted().map(::JsonPrimitive)) else "[]",
        groups = if (mode == FleetTargetMode.Groups) jsonOf(groups.sorted().map(::JsonPrimitive)) else "[]",
        tags = if (mode == FleetTargetMode.Tags) jsonOf(tags.map(::JsonPrimitive)) else "[]",
        allTags = mode == FleetTargetMode.Tags && allTags,
    )

    companion object {
        /** The longest name a saved set takes. */
        const val MAX_NAME = 60

        /** A saved set's targets; an unknown mode reads as hosts, and unreadable lists as empty. */
        fun of(set: FleetTargetSetEntity) = of(set.mode, set.serverIds, set.groups, set.tags, set.allTags)

        /** A schedule's targets, kept as a saved set keeps them. */
        fun of(schedule: FleetScheduleEntity) =
            of(schedule.mode, schedule.serverIds, schedule.groups, schedule.tags, schedule.allTags)

        private fun of(mode: String, serverIds: String, groups: String, tags: String, allTags: Boolean) = FleetTargets(
            mode = FleetTargetMode.entries.firstOrNull { it.name == mode } ?: FleetTargetMode.Servers,
            serverIds = list(serverIds).mapNotNull { it.intOrNull }.toSet(),
            groups = list(groups).mapNotNull { it.contentOrNull }.toSet(),
            tags = HostTags.parse(list(tags).mapNotNull { it.contentOrNull }.joinToString(",")),
            allTags = allTags,
        )

        private fun jsonOf(items: List<JsonPrimitive>) = JsonArray(items).toString()

        private fun list(json: String): List<JsonPrimitive> =
            runCatching { Json.parseToJsonElement(json).jsonArray.map { it.jsonPrimitive } }.getOrDefault(emptyList())
    }
}

/** How Broadcast picks its hosts: one by one, by group, or by tag ([FleetTargets]). */
enum class FleetTargetMode { Servers, Groups, Tags }

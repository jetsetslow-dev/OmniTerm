package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import java.util.Locale

val quickScriptOsOptions = listOf("Any", "Linux", "FreeBSD", "Darwin", "Windows")
/** Systems a script can target; each matches the platform key the metrics probe reports ([systemPlatformKey]). */
val quickScriptSystemOptions = listOf(
    "Any", "Proxmox", "CasaOS", "Home Assistant", "Raspberry Pi", "Docker", "Podman", "Kubernetes",
    "Synology", "TrueNAS", "Unraid", "OpenWrt", "pfSense", "OPNsense",
)

fun quickScriptMatchesHost(script: QuickScriptEntity, metrics: HostMetrics?): Boolean =
    script.availableForQuick && scriptTargetsHost(script, metrics) &&
        !scriptSkippedOnWindows(script, metrics?.os.orEmpty())

/**
 * The built-in scripts Windows cannot run at all: sh scripts, or commands only a Proxmox VE or
 * CasaOS host has. No target OS can say "every OS but Windows". The Home Assistant and Docker ones
 * whose fallback is a plain docker or podman command are not here.
 */
private val unixOnlyPresetKeys = setOf(
    "homelab.pve_vms", "homelab.pve_containers", "homelab.pve_cluster", "homelab.pve_storage",
    "homelab.pve_start_vm", "homelab.pve_stop_vm",
    "homelab.casaos_status", "homelab.casaos_restart", "homelab.casaos_version",
    "homelab.ha_supervisor_logs", "homelab.temperature", "homelab.updates", "homelab.reboot_required",
    "homelab.top_cpu", "homelab.disk_usage",
)

/** Whether [script] is one of them as built in: the user's own script, or a preset with a rewritten command, never is. */
private fun isUnixOnlyPreset(script: QuickScriptEntity): Boolean =
    script.presetKey in unixOnlyPresetKeys &&
        homelabPresetScripts.any { it.presetKey == script.presetKey && it.command == script.command }

/** Whether [script] is a built-in preset a Windows host cannot run, [os] as known for it; an unknown OS never skips. */
internal fun scriptSkippedOnWindows(script: QuickScriptEntity, os: String): Boolean =
    isUnixOnlyPreset(script) && !RemoteCommands.hasUnixShell(os)

/**
 * [metrics] as the quick-script list reads them: the live reading, or else the OS the last probe
 * knew ([knownOs]), so a host between probes keeps the scripts that fit it.
 */
fun quickScriptFilterMetrics(metrics: HostMetrics?, knownOs: String): HostMetrics? =
    metrics ?: knownOs.takeIf { it.isNotBlank() }?.let { HostMetrics.EMPTY.copy(os = it) }

/** True when an OS-targeted quick script of [scripts] cannot show because the host's OS is unknown. */
fun quickScriptsHiddenByUnknownOs(scripts: List<QuickScriptEntity>, knownOs: String): Boolean =
    knownOs.isBlank() && scripts.any {
        it.availableForQuick && !it.targetOs.isBlank() && !it.targetOs.equals("Any", ignoreCase = true)
    }

/** True when [script] has no target OS or system at all, so it suits every host. */
fun scriptTargetsAnyHost(script: QuickScriptEntity): Boolean =
    (script.targetOs.isBlank() || script.targetOs.equals("Any", ignoreCase = true)) &&
        (script.targetSystem.isBlank() || script.targetSystem.equals("Any", ignoreCase = true)) &&
        legacyCategoryPlatformKey(script.category) == null

/**
 * The hosts a Fleet run of [script] leaves out: those whose detected OS or system its target rules
 * out, or a known Windows host when [script] is a built-in preset it cannot run. A host not probed
 * yet ([metricsById] has nothing for it) is kept, so the run tries it and shows the real result
 * rather than skipping it on a guess.
 */
fun fleetHostsScriptSkips(
    script: QuickScriptEntity?,
    hosts: List<ServerEntity>,
    metricsById: Map<Int, HostMetrics>,
): List<ServerEntity> {
    if (script == null) return emptyList()
    return hosts.filter { host ->
        metricsById[host.id]?.let { metrics ->
            !scriptTargetsHost(script, metrics) || scriptSkippedOnWindows(script, metrics.os)
        } ?: false
    }
}

/** The target a script names, such as "Linux · Proxmox", for a skipped-hosts note; [unixOnly] names a preset that only runs on those systems. */
fun scriptTargetLabel(script: QuickScriptEntity, unixOnly: String): String {
    val label = listOfNotNull(
        script.targetOs.takeUnless { it.isBlank() || it.equals("Any", ignoreCase = true) },
        script.targetSystem.takeUnless { it.isBlank() || it.equals("Any", ignoreCase = true) },
        script.category.takeIf { legacyCategoryPlatformKey(it) != null },
    ).distinct().joinToString(" · ")
    return label.ifEmpty { if (isUnixOnlyPreset(script)) unixOnly else label }
}

/** Whether [script]'s target OS and system allow a host with [metrics], whatever screen runs it. */
fun scriptTargetsHost(script: QuickScriptEntity, metrics: HostMetrics?): Boolean {
    val os = metrics?.os.orEmpty()
    val platforms = metrics?.platforms.orEmpty()
    val osMatches = script.targetOs.equals("Any", ignoreCase = true) ||
        script.targetOs.isBlank() ||
        os.equals(script.targetOs, ignoreCase = true) ||
        platforms.contains(script.targetOs.lowercase(Locale.ROOT))
    val systemMatches = script.targetSystem.equals("Any", ignoreCase = true) ||
        script.targetSystem.isBlank() ||
        platforms.contains(systemPlatformKey(script.targetSystem))
    val legacyMatches = legacyCategoryPlatformKey(script.category)?.let { it in platforms } ?: true
    return osMatches && systemMatches && legacyMatches
}

fun legacyCategoryPlatformKey(category: String): String? = when (category) {
    "Linux" -> "linux"
    "FreeBSD" -> "freebsd"
    "Darwin" -> "darwin"
    "Windows" -> "windows"
    "Proxmox" -> "proxmox"
    "CasaOS" -> "casaos"
    "Home Assistant" -> "homeassistant"
    "Raspberry Pi" -> "raspberry"
    else -> null
}

fun systemPlatformKey(system: String): String = when (system) {
    "Home Assistant" -> "homeassistant"
    "Raspberry Pi" -> "raspberry"
    else -> system.lowercase(Locale.ROOT).replace(" ", "")
}

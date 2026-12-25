package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.ScriptParams
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.FLEET_SYSLOG_COMMAND
import com.jetsetslow.omniterm.ui.HOMELAB_UPDATES_COMMAND
import com.jetsetslow.omniterm.ui.builtInFleetPresetCommands
import com.jetsetslow.omniterm.ui.fleetHostsScriptSkips
import com.jetsetslow.omniterm.ui.homelabPresetScripts
import com.jetsetslow.omniterm.ui.quickScriptFilterMetrics
import com.jetsetslow.omniterm.ui.quickScriptMatchesHost
import com.jetsetslow.omniterm.ui.quickScriptSystemOptions
import com.jetsetslow.omniterm.ui.scriptTargetsHost
import com.jetsetslow.omniterm.ui.systemPlatformKey
import com.jetsetslow.omniterm.ui.retiredPresetScripts
import com.jetsetslow.omniterm.ui.scriptTargetLabel
import com.jetsetslow.omniterm.ui.scriptTargetsAnyHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Fleet runs follow a saved script's target OS and system, and the built-in scripts are sound. */
class ScriptTargetsTest {

    private fun metrics(os: String, vararg platforms: String) =
        HostMetrics(0f, 0, 0, 0, 0, 0f, 0f, 0f, 0, 0, os = os, platforms = platforms.toSet())

    private fun host(id: Int) = ServerEntity(id = id, name = "h$id", host = "10.0.0.$id", username = "u")

    private fun script(os: String = "Any", system: String = "Any", category: String = "General") =
        QuickScriptEntity(emoji = "X", name = "s", command = "true", color = "cyan", category = category, targetOs = os, targetSystem = system, availableForFleet = true)

    @Test
    fun fleetSkipsOnlyHostsKnownNotToMatch() {
        val hosts = listOf(host(1), host(2), host(3), host(4))
        val metricsById = mapOf(
            1 to metrics("Linux", "linux", "proxmox"),
            2 to metrics("Windows", "windows"),
            3 to metrics("FreeBSD", "freebsd"),
            // Host 4 has not been probed yet: it is tried, not skipped on a guess.
        )
        assertEquals(listOf(2, 3), fleetHostsScriptSkips(script(os = "Linux"), hosts, metricsById).map { it.id })
        assertEquals(listOf(2, 3), fleetHostsScriptSkips(script(system = "Proxmox"), hosts, metricsById).map { it.id })
        // The older category-only targeting counts too.
        assertEquals(listOf(2, 3), fleetHostsScriptSkips(script(category = "Proxmox"), hosts, metricsById).map { it.id })
        assertTrue(fleetHostsScriptSkips(script(), hosts, metricsById).isEmpty())
        assertTrue(fleetHostsScriptSkips(null, hosts, metricsById).isEmpty())
    }

    @Test
    fun theTargetLabelNamesWhatTheScriptIsFor() {
        assertEquals("Linux · Proxmox", scriptTargetLabel(script(os = "Linux", system = "Proxmox"), "Unix"))
        assertEquals("Proxmox", scriptTargetLabel(script(category = "Proxmox"), "Unix"))
        assertTrue(scriptTargetsAnyHost(script()))
        assertFalse(scriptTargetsAnyHost(script(os = "Windows")))
    }

    /** The built-in update check runs on every OS but Windows; a copy the user rewrote is theirs. */
    @Test
    fun theUpdatesPresetIsOfferedOnEveryOsButWindows() {
        val updates = homelabPresetScripts.single { it.presetKey == "homelab.updates" }
        // Darwin is macOS.
        val offered = listOf("Linux", "Darwin", "FreeBSD", "Windows").associateWith { os ->
            quickScriptMatchesHost(updates, metrics(os, os.lowercase()))
        }
        assertEquals(mapOf("Linux" to true, "Darwin" to true, "FreeBSD" to true, "Windows" to false), offered)
        assertTrue("a host not read yet", quickScriptMatchesHost(updates, null))
        assertFalse("the last known OS counts", quickScriptMatchesHost(updates, quickScriptFilterMetrics(null, "Windows")))
        assertTrue(quickScriptMatchesHost(updates.copy(command = "winget upgrade"), metrics("Windows", "windows")))
    }

    /** A Fleet run leaves a known Windows host out of the POSIX updates preset, naming why. */
    @Test
    fun theUpdatesPresetIsSkippedOnKnownWindowsHostsInFleetToo() {
        val updates = homelabPresetScripts.single { it.presetKey == "homelab.updates" }
        val hosts = listOf(host(1), host(2), host(3))
        val metricsById = mapOf(
            1 to metrics("Linux", "linux"),
            2 to metrics("Windows", "windows"),
            // Host 3 has not been probed yet: it is tried, not skipped on a guess.
        )
        assertEquals(listOf(2), fleetHostsScriptSkips(updates, hosts, metricsById).map { it.id })
        assertEquals("Unix", scriptTargetLabel(updates, "Unix"))
        assertTrue(fleetHostsScriptSkips(updates.copy(command = "winget upgrade"), hosts, metricsById).isEmpty())
    }

    /** What is left is a plain docker or podman command, or falls back to one. */
    @Test
    fun onlyTheBuiltInScriptsWindowsCanRunAreOfferedThere() {
        val windows = metrics("Windows", "windows", "docker", "homeassistant", "proxmox", "casaos")
        assertEquals(
            listOf("homelab.docker_stats", "homelab.ha_core_logs", "homelab.ha_info", "homelab.ha_restart_core"),
            homelabPresetScripts.filter { quickScriptMatchesHost(it, windows) }.mapNotNull { it.presetKey }.sorted(),
        )
    }

    /** The user's own script is never hidden, not even one with a built-in script's command. */
    @Test
    fun theUsersOwnScriptsAreOfferedOnWindows() {
        val windows = metrics("Windows", "windows")
        val topCpu = homelabPresetScripts.single { it.presetKey == "homelab.top_cpu" }
        assertTrue(quickScriptMatchesHost(topCpu.copy(presetKey = null), windows))
        assertTrue("a rewritten one is theirs", quickScriptMatchesHost(topCpu.copy(command = "Get-Process"), windows))
    }

    @Test
    fun quickScriptsStillNeedTheQuickFlag() {
        val linux = metrics("Linux", "linux")
        assertTrue(quickScriptMatchesHost(script().copy(availableForQuick = true), linux))
        assertFalse(quickScriptMatchesHost(script().copy(availableForQuick = false), linux))
        assertFalse(quickScriptMatchesHost(script(os = "Windows").copy(availableForQuick = true), linux))
    }

    @Test
    fun proxmoxVmPresetsAskWhichVm() {
        val start = homelabPresetScripts.single { it.presetKey == "homelab.pve_start_vm" }
        val stop = homelabPresetScripts.single { it.presetKey == "homelab.pve_stop_vm" }
        // They used to act on VM 100 whatever the user meant.
        assertEquals(listOf("vmid"), ScriptParams.parse(start.command).map { it.name })
        assertEquals(listOf("vmid"), ScriptParams.parse(stop.command).map { it.name })
        assertFalse(start.command.contains("100"))
        assertEquals("qm shutdown 105", ScriptParams.fill(stop.command, mapOf("vmid" to "105"), ScriptParams.Shell.Posix))
    }

    @Test
    fun everyRetiredPresetHasACurrentReplacementThatDiffers() {
        val current = (homelabPresetScripts + builtInFleetPresetCommands.keys.map { key ->
            QuickScriptEntity(emoji = "", name = "", command = builtInFleetPresetCommands.getValue(key), color = "", presetKey = key)
        }).associateBy { it.presetKey }
        retiredPresetScripts.forEach { retired ->
            val replacement = current[retired.presetKey]
            assertTrue("${retired.presetKey} has no current preset", replacement != null)
            assertNotEquals(retired.presetKey, retired.command, replacement!!.command)
        }
        // A preset can be replaced more than once; each earlier row is listed once.
        assertEquals(retiredPresetScripts.size, retiredPresetScripts.map { it.presetKey to it.command }.distinct().size)
    }

    /** A stored row moves to the new preset only when the released row is listed, so a changed preset lists it. */
    @Test
    fun theReplacedUpdateAndRebootPresetsAreListedAsRetired() {
        val updates = retiredPresetScripts.filter { it.presetKey == "homelab.updates" }.map { it.command }
        assertTrue(updates.toString(), updates.any { it.endsWith("else echo 'No supported package manager found.'; fi") })
        val reboot = retiredPresetScripts.filter { it.presetKey == "homelab.reboot_required" }.map { it.command }
        assertEquals(listOf("test -f /var/run/reboot-required && echo 'reboot required' || echo 'no reboot needed'"), reboot)
    }

    @Test
    fun builtInPresetsKeepPlaceholdersOutOfDockerTemplates() {
        builtInFleetPresetCommands.values.forEach { assertFalse(it, ScriptParams.hasParams(it)) }
    }

    /** The rewritten fallback chains are valid sh, and each branch is reached by testing for its tool. */
    @Test
    fun rewrittenFallbacksParseInSh() {
        assumeTrue("needs sh", TestShell.sh != null)
        listOf(FLEET_SYSLOG_COMMAND, HOMELAB_UPDATES_COMMAND).forEach { command ->
            val error = TestShell.syntaxError(command)
            assertTrue(command + "\n" + error, error == null)
        }
    }

    /** `dnf check-update` exits 100 when there are updates: that is a result, not a failure. */
    @Test
    fun dnfUpdatesAvailableIsSuccess() {
        assumeTrue("needs sh", TestShell.sh != null)
        val dir = kotlin.io.path.createTempDirectory("omniterm-dnf").toFile()
        try {
            // A PATH holding only a fake dnf, so the apt branch is not taken on this machine.
            File(dir, "dnf").apply { writeText("#!/bin/sh\necho 'bash.x86_64 5.2 updates'\nexit 100\n"); setExecutable(true) }
            val (output, exit) = TestShell.run(HOMELAB_UPDATES_COMMAND, env = mapOf("PATH" to dir.path), timeoutSeconds = 10)
            assertTrue(output, output.contains("bash.x86_64"))
            assertEquals(output, 0, exit)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The update preset checks Homebrew too (the app's own install helper knows it), and says so where it cannot check. */
    @Test
    fun updatesPresetChecksBrewAndSaysWhenItCannot() {
        assumeTrue("needs sh", TestShell.sh != null)
        val brew = kotlin.io.path.createTempDirectory("omniterm-updates").toFile()
        val empty = kotlin.io.path.createTempDirectory("omniterm-updates-none").toFile()
        try {
            File(brew, "brew").apply { writeText("#!/bin/sh\necho 'wget 1.21 -> 1.22'\n"); setExecutable(true) }
            val withBrew = TestShell.run(HOMELAB_UPDATES_COMMAND, env = mapOf("PATH" to brew.path), timeoutSeconds = 10)
            assertTrue(withBrew.output, withBrew.output.contains("wget 1.21"))
            assertEquals(withBrew.output, 0, withBrew.exit)

            val none = TestShell.run(HOMELAB_UPDATES_COMMAND, env = mapOf("PATH" to empty.path), timeoutSeconds = 10)
            assertTrue(none.output, none.output.contains("not supported on this host"))
        } finally {
            brew.deleteRecursively()
            empty.deleteRecursively()
        }
    }

    /** Every system a script can target is one the metrics probe can report. */
    @Test
    fun everyTargetSystemIsDetected() {
        val probes = RemoteCommands.METRICS + RemoteCommands.METRICS_BSD
        quickScriptSystemOptions.filterNot { it == "Any" }.forEach { system ->
            assertTrue("$system is never reported", probes.contains("echo ${systemPlatformKey(system)};"))
        }
    }

    @Test
    fun appliancesAndRuntimesAreTargetable() {
        val linux = RemoteParsers.parseMetrics("@OS\nLinux\n@PLATFORM\npodman\nkubernetes\ntruenas\n")
        assertEquals(setOf("linux", "podman", "kubernetes", "truenas"), linux.platforms)
        assertTrue(scriptTargetsHost(script(system = "TrueNAS"), linux))
        assertTrue(scriptTargetsHost(script(os = "Linux", system = "Podman"), linux))
        assertFalse(scriptTargetsHost(script(system = "Synology"), linux))

        val bsd = RemoteParsers.parseMetrics("@OS\nFreeBSD\n@PLATFORM\npfsense\n")
        assertEquals(setOf("freebsd", "pfsense"), bsd.platforms)
        assertTrue(scriptTargetsHost(script(os = "FreeBSD", system = "pfSense"), bsd))
        assertFalse(scriptTargetsHost(script(system = "OPNsense"), bsd))
        assertFalse(scriptTargetsHost(script(system = "pfSense"), linux))
    }

    /** The Linux probe's platform lines, run in sh against a PATH holding only stand-in tools. */
    @Test
    fun linuxPlatformProbeReportsTheToolsItFinds() {
        assumeTrue("needs sh", TestShell.sh != null)
        val start = RemoteCommands.METRICS.indexOf("echo '@PLATFORM'; ")
        val end = RemoteCommands.METRICS.indexOf("echo '@CPU'", start)
        assertTrue(start >= 0 && end > start)
        val block = RemoteCommands.METRICS.substring(start, end)
        val dir = kotlin.io.path.createTempDirectory("omniterm-platform").toFile()
        try {
            listOf("podman", "k3s", "midclt").forEach { tool ->
                File(dir, tool).apply { writeText("#!/bin/sh\nexit 0\n"); setExecutable(true) }
            }
            val run = TestShell.run(block, env = mapOf("PATH" to dir.path), timeoutSeconds = 10)
            val lines = run.output.lines().map { it.trim() }
            assertEquals(lines.toString(), 0, run.exit)
            assertTrue(lines.toString(), lines.containsAll(listOf("@PLATFORM", "podman", "kubernetes", "truenas")))
            assertFalse("no docker on this PATH", "docker" in lines)
        } finally {
            dir.deleteRecursively()
        }
    }
}

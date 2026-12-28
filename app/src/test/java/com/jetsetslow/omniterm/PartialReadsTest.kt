package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.BackupChecks
import com.jetsetslow.omniterm.data.DeviceChecks
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.PartialReads
import com.jetsetslow.omniterm.data.Proxmox
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.SystemSpecsCommands
import com.jetsetslow.omniterm.data.SystemSpecsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The real scripts, run by this machine's `sh` with stand-ins for the tools they call: one that
 * hangs must cost only its own rows, and must be named. Every time limit is cut to a second by the
 * stand-in for `timeout`, which ends a hanging tool exactly as the real one does.
 */
class PartialReadsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var bin: File

    @Before
    fun tools() {
        assumeTrue("needs sh", TestShell.sh != null)
        val timeout = TestShell.find("timeout")
        assumeTrue("needs timeout", timeout != null)
        bin = tmp.newFolder("bin")
        tool("timeout", "shift; exec ${timeout!!.absolutePath} 1 \"\$@\"")
    }

    private fun tool(name: String, body: String) {
        File(bin, name).apply { writeText("#!/bin/sh\n$body\n"); assertTrue(setExecutable(true)) }
    }

    private fun hang(name: String) = tool(name, HANG)

    private fun run(script: String) = TestShell.run(script, env = mapOf("PATH" to "$bin:/usr/bin:/bin"), timeoutSeconds = 60)

    private fun hasMounts() = assumeTrue("needs /proc/mounts and stat", File("/proc/mounts").canRead() && TestShell.find("stat") != null)

    // ── Storage ──

    @Test
    fun aHangingDfStillShowsLocalStorageAndTheReason() {
        hasMounts()
        hang("df")
        hang("smartctl")
        val m = RemoteParsers.parseMetrics(run(RemoteCommands.metricsFor("Linux")).output)
        assertTrue("the root filesystem has a size", m.diskTotalBytes > 0)
        assertTrue("/ is listed: ${m.disks}", m.disks.any { it.mount == "/" && it.totalBytes > 0 })
        val why = m.partial["DISKS"]
        assertNotNull("the reason is kept", why)
        assertTrue(why, why!!.startsWith("df did not answer within 5s - an unreachable network mount (NFS/SMB) blocks it. Only local storage is shown"))
        assertNull("storage that is shown is not unavailable", m.unavailable["DISKS"])
    }

    @Test
    fun aStaleMountIsNamedBesideTheRestOfTheMounts() {
        tool("df", "echo 'df: /mnt/a: Stale file handle' >&2; echo 'Filesystem 1B-blocks Used Available Capacity Mounted on'; echo '/dev/sda1 2000 500 1500 25% /'; exit 1")
        val m = RemoteParsers.parseMetrics(run(RemoteCommands.metricsFor("Linux")).output)
        assertEquals(listOf("/"), m.disks.map { it.mount })
        assertEquals("df could not read /mnt/a (Stale file handle).", m.partial["DISKS"])
    }

    @Test
    fun healthyStorageSaysNothingIsMissing() {
        tool("df", "echo 'Filesystem 1B-blocks Used Available Capacity Mounted on'; echo '/dev/sda1 2000 500 1500 25% /'")
        val m = RemoteParsers.parseMetrics(run(RemoteCommands.metricsFor("Linux")).output)
        assertEquals(listOf("/"), m.disks.map { it.mount })
        assertNull(m.partial["DISKS"])
    }

    @Test
    fun theFleetDiskCheckFallsBackToLocalStorageToo() {
        hasMounts()
        hang("df")
        val shown = run(RemoteCommands.quickCheck(RemoteCommands.QuickCheck.Disk, "Linux"))
        assertEquals(shown.output, 0, shown.exit)
        assertTrue(shown.output, shown.output.startsWith("Filesystem"))
        assertTrue(shown.output, shown.output.lines().any { it.endsWith("% /") })
        assertTrue(shown.output, "df did not answer within 5s" in shown.output)
        tool("df", "echo 'Filesystem Size Used Avail Use% Mounted on'; echo '/dev/sda1 2G 1G 1G 50% /'")
        assertEquals("a healthy host sees df's own text", "/dev/sda1 2G 1G 1G 50% /",
            run(RemoteCommands.quickCheck(RemoteCommands.QuickCheck.Disk, "Linux")).output.trim().lines().last())
    }

    @Test
    fun systemSpecsKeepTheStorageSectionAndSayWhatIsMissing() {
        hasMounts()
        listOf("df", "lsblk", "lspci", "systemd-detect-virt").forEach(::hang)
        val out = run(SystemSpecsCommands.forOs("Linux")).output
        val specs = SystemSpecsParser.parse("Linux", out)
        val storage = specs.sections.filter { it.problem != null }
        assertEquals("one section says it: $storage", 1, storage.size)
        assertTrue(storage.single().problem!!.startsWith("df did not answer within 5s"))
        assertTrue("the copied text says it as well", "df did not answer within 5s" in specs.asText { it.name })
    }

    // ── Containers ──

    private fun runtime(name: String, ps: String = "", rows: String) =
        tool(name, "case \"\$1 \$2\" in 'ps ') $ps;; 'ps -a') $rows;; esac".replace(") ;;", ") :;;"))

    private val podmanRow = "printf 'podman\\ta1\\tweb\\tnginx\\tUp 2 hours\\t80/tcp\\n'"

    @Test
    fun aHangingRuntimeDoesNotHideTheOthersContainers() {
        hang("docker")
        runtime("podman", rows = podmanRow)
        val ran = run(RemoteCommands.DOCKER_PS)
        assertEquals(ran.output, 0, ran.exit)
        assertEquals(listOf("web"), RemoteParsers.parseDockerPs(ran.output).map { it.name })
        assertEquals("docker did not answer within 10s", PartialReads.reason(ran.output))
    }

    @Test
    fun aRuntimeThatAnswersButCannotListIsNamed() {
        runtime("docker", rows = "exit 1")
        runtime("podman", rows = podmanRow)
        val ran = run(RemoteCommands.DOCKER_PS)
        assertEquals(listOf("web"), RemoteParsers.parseDockerPs(ran.output).map { it.name })
        assertEquals("docker: failed (exit 1)", PartialReads.reason(ran.output))
    }

    @Test
    fun aHangingRuntimeAloneIsAnErrorNotAnEmptyList() {
        hang("docker")
        tool("podman", "exit 125")
        val ran = run(RemoteCommands.DOCKER_PS)
        assertFalse(ran.output, ran.exit == 0)
        assertTrue(ran.output, "docker did not answer within 10s" in ran.output)
    }

    @Test
    fun theImageCheckNamesTheRuntimeItCouldNotAsk() {
        hang("docker")
        runtime("podman", rows = ":")
        val listing = ImageUpdates.parseListing(run(ImageUpdates.LIST).output)
        assertEquals(setOf("podman"), listing.runtimes)
        assertEquals("docker did not answer within 10s", listing.partial)
        assertEquals(listing.partial, ImageUpdates.report(listing, emptyMap(), 0L).partial)
    }

    // ── Processes and alert checks ──

    @Test
    fun aHangingGpuToolCostsOnlyTheGpuColumn() {
        hang("nvidia-smi")
        val ran = run(RemoteCommands.processesFor("Linux"))
        assertTrue(RemoteParsers.parseProcesses(ran.output).isNotEmpty())
        assertEquals("nvidia-smi did not answer within 10s, so GPU use is not shown.", PartialReads.reason(ran.output))
    }

    @Test
    fun alertChecksThatHangAreUnknownAndTheOthersStillRead() {
        listOf("docker", "podman", "upsc").forEach(::hang)
        tool("zpool", "case \"\$1\" in list) printf 'tank\\tDEGRADED\\n';; *) $HANG;; esac")
        val reading = HostChecks.parse(run(HostChecks.PROBE).output)
        assertNull("no answer is not zero containers in trouble", reading.containerProblems)
        assertTrue(reading.missing[HostChecks.CONTAINER_PROBLEMS].orEmpty(), "did not answer" in reading.missing[HostChecks.CONTAINER_PROBLEMS].orEmpty())
        assertNull("no answer is not on mains", reading.upsOnBattery)
        assertEquals("upsc did not answer within 5s", reading.missing[HostChecks.UPS_ON_BATTERY])
        assertTrue("the pool list still counts", reading.arrayProblems.orEmpty().contains("tank (degraded)"))
        assertEquals("zpool status did not answer within 10s for tank", reading.missing[HostChecks.SCRUB_AGE])
        assertNull("the pool list itself answered", reading.missing[HostChecks.STORAGE_HEALTH])
    }

    @Test
    fun aPartialReadCountsOnlyWhenItAlertsByItself() {
        val metric = HostChecks.CONTAINER_PROBLEMS
        fun reading(problems: List<String>, missing: Boolean) =
            HostChecks.Reading(containerProblems = problems, missing = if (missing) mapOf(metric to "docker did not answer within 10s") else emptyMap())
        fun sample(reading: HostChecks.Reading) = HostChecks.sample(metric, reading, emptyList(), 0L, 0f)?.first
        assertEquals("everything answered: fine", 0f, sample(reading(emptyList(), missing = false)))
        assertNull("a part is missing: not proven fine", sample(reading(emptyList(), missing = true)))
        assertEquals("a problem seen is a problem", 1f, sample(reading(listOf("web (unhealthy)"), missing = true)))
    }

    @Test
    fun aProxmoxNodeWhoseBackupsAreUnreadProvesNothingFine() {
        fun task(status: String) = Proxmox.Task("UPID:pve1:100:1", "pve1", "vzdump", "100", "root@pam", 1, 61, status)
        fun overview(partial: String?, vararg runs: Proxmox.BackupRun) =
            Proxmox.Overview("8.4", emptyList(), emptyList(), emptyList(), runs.toList(), partial)
        val failed = DeviceChecks.PROXMOX_BACKUP_FAILED
        assertEquals(0f, DeviceChecks.proxmoxReading(failed, "", overview(null))?.value)
        assertNull(DeviceChecks.proxmoxReading(failed, "", overview("pve2: timeout")))
        val broken = Proxmox.BackupRun(task("ERROR: no space"), mapOf(100 to "ERROR: no space"))
        assertEquals(1f, DeviceChecks.proxmoxReading(failed, "", overview("pve2: timeout", broken))?.value)
        val rule = BackupChecks.Target(tool = BackupChecks.Tool.VZDUMP, repository = "", filter = "100")
        assertEquals(BackupChecks.Outcome(null, "pve2: timeout"), BackupChecks.fromProxmox(rule, overview("pve2: timeout"), 100L))
    }

    private companion object {
        const val HANG = "exec sleep 60"
    }
}

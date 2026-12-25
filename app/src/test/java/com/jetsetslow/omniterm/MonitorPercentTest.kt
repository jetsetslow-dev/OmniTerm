package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.UsageShare
import com.jetsetslow.omniterm.data.historyRow
import com.jetsetslow.omniterm.ui.ProcessSort
import com.jetsetslow.omniterm.ui.sortProcesses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one shared percentage function ([UsageShare]) and everything that now goes through it. */
class MonitorPercentTest {
    private val cores = RemoteCommands.PROCESS_CORES_MARKER

    @Test
    fun cpuShareDividesPerCoreReadingByCoreCountAndClamps() {
        val s = UsageShare.cpuShare(350f, 4)
        assertEquals(87.5f, s.percent, 0.001f)
        assertEquals(3.5f, s.cores, 0.001f)
        assertTrue(s.normalised)
        assertEquals(100f, UsageShare.cpuShare(900f, 4).percent, 0f)
        assertEquals(0f, UsageShare.cpuShare(-3f, 4).percent, 0f)
        assertEquals(0f, UsageShare.cpuShare(Float.NaN, 4).percent, 0f)
    }

    @Test
    fun unknownCoreCountKeepsTheRawFigureAndSaysSo() {
        val s = UsageShare.cpuShare(350f, null)
        assertFalse(s.normalised)
        assertEquals(350f, s.percent, 0f)
        assertFalse(UsageShare.cpuShare(350f, 0).normalised)
    }

    @Test
    fun clampRatioFractionAndFormat() {
        assertEquals(100f, UsageShare.clamp(130f), 0f)
        assertEquals(0f, UsageShare.clamp(-1f), 0f)
        assertEquals(100f, UsageShare.ratio(130, 100), 0f)
        assertEquals(0f, UsageShare.ratio(5, 0), 0f)
        assertEquals(100f, UsageShare.fraction(1.7f), 0f)  // Proxmox cpu: 0..1
        assertEquals(42f, UsageShare.fraction(0.42f), 0.001f)
        assertEquals("0.5", UsageShare.formatTenths(0.5f))
        assertEquals("3.5", UsageShare.formatTenths(3.5f))
        assertEquals("4", UsageShare.formatTenths(4.02f))
        assertEquals("12.3", UsageShare.formatTenths(12.34f))
    }

    @Test
    fun processCommandsAskTheHostForItsCoreCount() {
        assertTrue(RemoteCommands.PROCESSES.contains(cores) && RemoteCommands.PROCESSES.contains("nproc"))
        assertTrue(RemoteCommands.PROCESSES_BSD.contains(cores) && RemoteCommands.PROCESSES_BSD.contains("hw.ncpu"))
        val win = RemoteCommands.PROCESSES_WINDOWS.substringAfter("-EncodedCommand ").let { String(java.util.Base64.getDecoder().decode(it), Charsets.UTF_16LE) }
        assertTrue(win.contains(cores) && win.contains("NUMBER_OF_PROCESSORS"))
        assertTrue(RemoteCommands.dockerStats("abc").contains(cores) && RemoteCommands.dockerStats("abc", "podman").contains("nproc"))
    }

    @Test
    fun coreCountIsReadFromEachOsOutput() {
        assertEquals(4, RemoteParsers.parseProcessCores("1 root 0 0 1 1 S init\n$cores\n4\n${RemoteCommands.PROCESS_SAMPLE_MARKER} 1\n"))
        assertEquals(8, RemoteParsers.parseProcessCores("1 root 0 0 1 1 S init\n$cores\n8\n"))
        assertEquals(2, RemoteParsers.parseProcessCores("1 NA 0 0 1 00:00:00 R x\n$cores\r\n2\r\n${RemoteCommands.PROCESS_RATES_MARKER}\n"))
        assertNull(RemoteParsers.parseProcessCores("1 root 0 0 1 1 S init\n"))
        assertNull(RemoteParsers.parseProcessCores("1 root 0 0 1 1 S init\n$cores\nnot a number\n"))
    }

    @Test
    fun processShowsShareAndCoresWorthOnAFourCoreHost() {
        val out = "4101 media 350.0 12.5 2048000 03:10 Sl ffmpeg\n4102 alice 12.0 0.1 5424 00:42 R yes\n$cores\n4\n"
        val procs = RemoteParsers.parseProcesses(out)
        val ffmpeg = procs.first { it.name == "ffmpeg" }
        assertEquals(87.5f, ffmpeg.cpu, 0.001f)
        assertEquals(3.5f, ffmpeg.cpuCores, 0.001f)
        assertTrue(ffmpeg.cpuNormalised)
        val yes = procs.first { it.name == "yes" }
        assertEquals(3f, yes.cpu, 0.001f)
        assertEquals(0.12f, yes.cpuCores, 0.001f)
    }

    @Test
    fun processWithoutACoreCountIsMarkedPerCore() {
        val procs = RemoteParsers.parseProcesses("4101 media 350.0 12.5 2048000 03:10 Sl ffmpeg\n")
        assertFalse(procs.single().cpuNormalised)
        assertEquals(350f, procs.single().cpu, 0f)
        assertEquals(3.5f, procs.single().cpuCores, 0.001f)
    }

    @Test
    fun sortingUsesTheNormalisedShare() {
        val out = "1 a 10.0 1 1 01:00 S small\n2 b 350.0 1 1 01:00 S big\n3 c 120.0 1 1 01:00 S mid\n$cores\n4\n"
        val sorted = sortProcesses(RemoteParsers.parseProcesses(out), ProcessSort.Cpu)
        assertEquals(listOf("big", "mid", "small"), sorted.map { it.name })
        assertEquals(listOf(87.5f, 30f, 2.5f), sorted.map { it.cpu })
    }

    @Test
    fun dockerStatsCpuIsAShareOfTheMachine() {
        val out = "350.12%\t1.2GiB / 2GiB\t60.00%\t1.1kB / 2.2kB\t4.1MB / 0B\t23\n$cores\n4\n"
        val text = RemoteParsers.formatContainerStats(out)
        assertTrue(text, text.lines().first() == "CPU: 87.5% of the machine (3.5 of 4 cores)")
        assertTrue(text, text.contains("Memory: 1.2GiB / 2GiB (60%)"))
        assertTrue(text, text.contains("Processes: 23"))
        assertFalse(text, text.contains("350"))
    }

    @Test
    fun podmanStatsWithMemoryAboveALimitIsClamped() {
        val out = "1200.00%\t3GiB / 2GiB\t150.00%\t0B / 0B\t0B / 0B\t7\n$cores\n8\n"
        val text = RemoteParsers.formatContainerStats(out)
        assertTrue(text, text.lines().first() == "CPU: 100% of the machine (12 of 8 cores)")
        assertTrue(text, text.contains("Memory: 3GiB / 2GiB (100%)"))
    }

    @Test
    fun dockerStatsWithoutACoreCountSaysOfOneCore() {
        val text = RemoteParsers.formatContainerStats("350.12%\t1GiB / 2GiB\t50.00%\t0B / 0B\t0B / 0B\t3\n")
        assertEquals("CPU: 350.1% of one core", text.lines().first())
    }

    @Test
    fun dockerStatsErrorPassesThrough() {
        val err = "Error response from daemon: No such container: abc"
        assertEquals(err, RemoteParsers.formatContainerStats("$err\n$cores\n4\n"))
    }

    /** The Monitor poller and the background check both store this row. */
    @Test
    fun storedSampleIsHeldToOneHundred() {
        val row = HostMetrics(
            cpuPercent = 365f, memUsedBytes = 9, memTotalBytes = 8, diskUsedBytes = 13, diskTotalBytes = 10,
            load1 = 0f, load5 = 0f, load15 = 0f, uptimeSeconds = 1, procCount = 1,
        ).historyRow(serverId = 1, timestamp = 2L, latency = 3)
        assertEquals(listOf(100f, 100f, 100f), listOf(row.cpuUsage, row.ramUsage, row.diskUsage))
    }
}

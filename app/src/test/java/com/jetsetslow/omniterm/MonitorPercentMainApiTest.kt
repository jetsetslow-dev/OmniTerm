package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.data.MetricHistoryEntity
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.ui.BackupHistory
import com.jetsetslow.omniterm.ui.buildHourlyMetricSeries
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Owner report: "in monitor the percentage values are over 100". Every percentage under Monitor must
 * stay within 0 to 100 and, for CPU, mean a share of the whole machine. These tests use only the
 * parsers' original signatures, so they run unchanged against the code before the fix and show which
 * sources broke; the ones that already held are kept as guards.
 */
class MonitorPercentMainApiTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val cores = RemoteCommands.PROCESS_CORES_MARKER

    // ps -eo pid,user,%cpu,%mem,vsz,etime,stat,comm on a 4-core host: a 4-thread encoder at 350%, two
    // `yes` loops at 99% each, and one process whose shared memory pushes %mem past 100.
    private val linuxPs = """
        PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
        4101 media 350.0 12.5 2048000 03:10 Sl ffmpeg
        4102 alice 99.8 0.1 5424 00:42 R yes
        4103 alice 99.7 0.1 5424 00:42 R yes
        1 root 0.1 130.4 168000 12-01:00:00 Ss systemd
    """.trimIndent() + "\n$cores\n4\n"

    @Test
    fun linuxProcessCpuIsAShareOfTheWholeMachine() {
        val procs = RemoteParsers.parseProcesses(linuxPs)
        assertTrue("every CPU reading within 0..100: ${procs.map { it.cpu }}", procs.all { it.cpu in 0f..100f })
        assertEquals(87.5f, procs.first { it.name == "ffmpeg" }.cpu, 0.01f)
    }

    @Test
    fun processMemoryIsHeldToOneHundred() {
        val procs = RemoteParsers.parseProcesses(linuxPs)
        assertTrue("every MEM reading within 0..100: ${procs.map { it.mem }}", procs.all { it.mem in 0f..100f })
    }

    @Test
    fun bsdAndMacProcessCpuIsAShareOfTheWholeMachine() {
        // macOS ps pcpu on an 8-core Mac: a process on six threads reads 480%.
        val out = """
            PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
            512 sam 480.0 4.0 9000000 05:00 R Xcode
            513 sam 3.0 1.0 100000 05:00 S Finder
        """.trimIndent() + "\n$cores\n8\n"
        val procs = RemoteParsers.parseProcesses(out)
        assertTrue(procs.map { it.cpu }.toString(), procs.all { it.cpu in 0f..100f })
        assertEquals(60f, procs.first { it.name == "Xcode" }.cpu, 0.01f)
    }

    @Test
    fun windowsProcessCpuIsAShareOfTheWholeMachine() {
        // PercentProcessorTime sums every core: 4 cores fully busy for one process is 400.
        val out = "4321 NA 400 0 51200 00:00:00 R sqlservr\n812 NA 12 0 2048 00:00:00 R svchost\n$cores\n4\n" +
            "${RemoteCommands.PROCESS_RATES_MARKER}\n4321 10 20\n"
        val procs = RemoteParsers.parseProcesses(out)
        assertTrue(procs.map { it.cpu }.toString(), procs.all { it.cpu in 0f..100f })
        assertEquals(100f, procs.first { it.name == "sqlservr" }.cpu, 0.01f)
        assertEquals(3f, procs.first { it.name == "svchost" }.cpu, 0.01f)
    }

    @Test
    fun hostMemoryAndDiskPercentAreHeldToOneHundred() {
        val m = HostMetrics(
            cpuPercent = 10f, memUsedBytes = 9_000, memTotalBytes = 8_000,
            diskUsedBytes = 120_000, diskTotalBytes = 100_000, load1 = 0f, load5 = 0f, load15 = 0f,
            uptimeSeconds = 1, procCount = 1,
        )
        assertEquals(100f, m.memPercent, 0f)
        assertEquals(100f, m.diskPercent, 0f)
    }

    @Test
    fun diskMountPercentIsHeldToOneHundred() {
        // df on btrfs and on a filesystem with reserved blocks can report used above size.
        val d = com.jetsetslow.omniterm.data.DiskUsage("/data", "btrfs", totalBytes = 1_000, usedBytes = 1_300)
        assertEquals(100f, d.percent, 0f)
    }

    @Test
    fun historyChartAveragesStayWithinOneHundred() {
        // Rows written by an older build, or restored from a backup, may hold readings above 100.
        val rows = listOf(
            MetricHistoryEntity(serverId = 1, timestamp = 1_000, cpuUsage = 350f, ramUsage = 140f, diskUsage = 0f, latency = 0, networkIn = 0f, networkOut = 0f),
            MetricHistoryEntity(serverId = 1, timestamp = 2_000, cpuUsage = 380f, ramUsage = 120f, diskUsage = 0f, latency = 0, networkIn = 0f, networkOut = 0f),
        )
        val series = buildHourlyMetricSeries(rows, utc)
        assertTrue(series.cpu.map { it.value }.toString(), series.cpu.all { it.value in 0f..100f })
        assertTrue(series.ram.map { it.value }.toString(), series.ram.all { it.value in 0f..100f })
    }

    @Test
    fun restoredBackupHistoryIsHeldToZeroToOneHundred() {
        val point = JSONArray().put(1_700_000_000_000L).put(350.0).put(140.0).put(-5.0).put(4).put(0.0).put(0.0).put(JSONObject.NULL)
        val backup = JSONArray().put(JSONObject().put("serverId", 1).put("stepMs", 60_000L).put("points", JSONArray().put(point)))
        val row = BackupHistory.monitoringFrom(backup).getValue(1).single()
        assertEquals(100f, row.cpuUsage, 0f)
        assertEquals(100f, row.ramUsage, 0f)
        assertEquals(0f, row.diskUsage, 0f)
    }

    // ---- Guards: these held before the fix and must keep holding. ----

    @Test
    fun firstPollFallbackCpuStaysWithinRangeOnEveryOs() {
        val linux = RemoteParsers.parseMetrics("@OS\nLinux\n@CPU\n%Cpu(s):  1.0 us,  1.0 sy,  0.0 ni, -3.0 id\n@MEM\nMem: 100 20 0 0 0 80\n@DISK\n/dev/root 100 10 90 10% /\n")
        val busybox = RemoteParsers.parseMetrics("@OS\nLinux\n@CPU\nCPU: 1% usr 0% sys 0% nic 250% idle\n@MEM\nMem: 100 20 0 0 0 80\n")
        val bsd = RemoteParsers.parseMetrics("@OS\nFreeBSD\n@CPU\nCPU: 5.0% user, 5.0% sys, -20.0% idle\n")
        val mac = RemoteParsers.parseMetrics("@OS\nDarwin\n@CPU\nCPU usage: 20% user, 10% sys, -5% idle\n")
        val win = RemoteParsers.parseMetrics("@OS\nWindows\n@WINCPU\n240\n@WINMEM\n100 50\n")
        listOf(linux, busybox, bsd, mac, win).forEach { assertTrue(it.os + " " + it.cpuPercent, it.cpuPercent in 0f..100f) }
    }

    @Test
    fun aggregateAndPerCoreDeltasStayWithinRangeWhenCountersMoveBackwards() {
        val prev = RemoteParsers.parseProcStat("cpu  1000 0 500 8000 100 0 0 0\ncpu0 500 0 250 4000 50 0 0 0\ncpu1 500 0 250 4000 50 0 0 0\n")
        // A reboot between polls: every counter restarted lower, idle fell more than the total grew.
        val cur = RemoteParsers.parseProcStat("cpu  9000 0 500 100 0 0 0 0\ncpu0 5000 0 250 40 0 0 0 0\ncpu1 4000 0 250 60 0 0 0 0\n")
        val all = listOfNotNull(RemoteParsers.computeCpuUsageDelta(prev, cur, "cpu")) + RemoteParsers.computePerCoreCpuDeltas(prev, cur)
        assertTrue(all.toString(), all.isNotEmpty() && all.all { it in 0f..100f })
    }

    @Test
    fun processGpuShareIsHeldToOneHundred() {
        val out = "4321 NA 4 0 51200 00:00:00 R game\n${RemoteCommands.PROCESS_GPU_MARKER}\nengtype_3D 180\n"
        // pid:engine lines are "<pid> <busiest>"; Windows reports the engine group's maximum, which can pass 100.
        val usage = RemoteParsers.parseProcessUsage("${RemoteCommands.PROCESS_GPU_MARKER}\n4321 180\n")
        assertTrue(out.isNotEmpty())
        assertEquals(100f, usage.gpu.getValue(4321), 0f)
    }
}

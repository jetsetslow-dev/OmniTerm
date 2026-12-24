package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.DiskRate
import com.jetsetslow.omniterm.data.HostTool
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.SimProcess
import com.jetsetslow.omniterm.ui.ProcessSort
import com.jetsetslow.omniterm.ui.SortDirection
import com.jetsetslow.omniterm.ui.sortProcesses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-process disk and GPU use from what the Linux and Windows process commands append. */
class ProcessUsageParserTest {

    private val ps = """
        PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
        101 root 12.0 1.5 2048 01:00 S rsync
        202 alice 40.0 9.0 4096 02:00 R blender
        303 root 0.5 0.1 1024 03:00 S sshd
    """.trimIndent()

    // 2 s between samples: rsync read 4 MiB and wrote 2 MiB; blender's render engine was busy
    // 1.5 s through one client that sits behind two descriptors; sshd's io was unreadable.
    private val output = ps + "\n" + """
        ${RemoteCommands.PROCESS_SAMPLE_MARKER} 1000000000
        /proc/101/io:read_bytes: 1000
        /proc/101/io:write_bytes: 500
        /proc/202/io:read_bytes: 0
        /proc/202/io:write_bytes: 0
        /proc/202/fdinfo/7:drm-pdev:	0000:03:00.0
        /proc/202/fdinfo/7:drm-client-id:	42
        /proc/202/fdinfo/7:drm-engine-gfx:	1000000000 ns
        /proc/202/fdinfo/7:drm-engine-dec:	0 ns
        /proc/202/fdinfo/9:drm-pdev:	0000:03:00.0
        /proc/202/fdinfo/9:drm-client-id:	42
        /proc/202/fdinfo/9:drm-engine-gfx:	1000000000 ns
        ${RemoteCommands.PROCESS_SAMPLE_MARKER} 3000000000
        /proc/101/io:read_bytes: 4195304
        /proc/101/io:write_bytes: 2097652
        /proc/202/io:read_bytes: 0
        /proc/202/io:write_bytes: 0
        /proc/202/fdinfo/7:drm-pdev:	0000:03:00.0
        /proc/202/fdinfo/7:drm-client-id:	42
        /proc/202/fdinfo/7:drm-engine-gfx:	2500000000 ns
        /proc/202/fdinfo/7:drm-engine-dec:	0 ns
        /proc/202/fdinfo/9:drm-pdev:	0000:03:00.0
        /proc/202/fdinfo/9:drm-client-id:	42
        /proc/202/fdinfo/9:drm-engine-gfx:	2500000000 ns
    """.trimIndent()

    @Test
    fun `an nvidia driver without nvidia-smi is named as the tool to install, not as a gpu source`() {
        val usage = RemoteParsers.parseProcessUsage(ps + "\n" + """
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 1000000000
            /proc/101/io:read_bytes: 1000
            /proc/101/io:write_bytes: 500
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 2000000000
            /proc/101/io:read_bytes: 2000
            /proc/101/io:write_bytes: 500
            ${RemoteCommands.PROCESS_NVIDIA_SMI_MISSING_MARKER}
        """.trimIndent())
        assertEquals(HostTool.NvidiaSmi, usage.missingTool)
        assertFalse("no GPU use was reported, so no GPU column", usage.gpuReported)
        assertEquals("the samples before the marker still count", DiskRate(1000, 0), usage.disk[101])
        assertFalse(
            "the parser finds pmon output by its marker's prefix, so this one must not share it",
            RemoteCommands.PROCESS_NVIDIA_SMI_MISSING_MARKER.startsWith(RemoteCommands.PROCESS_NVIDIA_MARKER),
        )
        assertNull(RemoteParsers.parseProcessUsage(output).missingTool)
        assertTrue(RemoteCommands.PROCESSES.contains("elif [ -e /proc/driver/nvidia/version ] && [ -e /dev/nvidiactl ]; then echo '${RemoteCommands.PROCESS_NVIDIA_SMI_MISSING_MARKER}'"))
    }

    @Test
    fun `disk rates are the difference over the time between samples`() {
        val usage = RemoteParsers.parseProcessUsage(output)
        assertEquals(DiskRate(readBytesPerSecond = 2_097_152, writeBytesPerSecond = 1_048_576), usage.disk[101])
        assertEquals(DiskRate(0, 0), usage.disk[202])
        assertNull("Unreadable counters are unknown, not zero", usage.disk[303])
    }

    @Test
    fun `gpu use is the busiest engine with a shared client counted once`() {
        val usage = RemoteParsers.parseProcessUsage(output)
        assertTrue(usage.gpuReported)
        // 1.5 s of gfx time over 2 s; counting both descriptors would make it 150%.
        assertEquals(75f, usage.gpu.getValue(202), 0.01f)
        assertNull(usage.gpu[101])
    }

    @Test
    fun `an engine class with several engines is divided by their number`() {
        val twoEngines = output.replace(
            "/proc/202/fdinfo/7:drm-engine-gfx:\t2500000000 ns",
            "/proc/202/fdinfo/7:drm-engine-gfx:\t2500000000 ns\n/proc/202/fdinfo/7:drm-engine-capacity-gfx:\t2",
        )
        assertEquals(37.5f, RemoteParsers.parseProcessUsage(twoEngines).gpu.getValue(202), 0.01f)
    }

    @Test
    fun `intel xe cycles are a share of the gpu's total cycles`() {
        val xe = ps + "\n" + """
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 1000000000
            /proc/202/fdinfo/5:drm-pdev:	0000:00:02.0
            /proc/202/fdinfo/5:drm-client-id:	7
            /proc/202/fdinfo/5:drm-cycles-rcs:	1000
            /proc/202/fdinfo/5:drm-total-cycles-rcs:	50000
            /proc/202/fdinfo/5:drm-cycles-vcs:	0
            /proc/202/fdinfo/5:drm-total-cycles-vcs:	50000
            ${RemoteCommands.PROCESS_SAMPLE_MARKER} 2000000000
            /proc/202/fdinfo/5:drm-pdev:	0000:00:02.0
            /proc/202/fdinfo/5:drm-client-id:	7
            /proc/202/fdinfo/5:drm-cycles-rcs:	21000
            /proc/202/fdinfo/5:drm-total-cycles-rcs:	130000
            /proc/202/fdinfo/5:drm-cycles-vcs:	0
            /proc/202/fdinfo/5:drm-total-cycles-vcs:	130000
        """.trimIndent()
        val usage = RemoteParsers.parseProcessUsage(xe)
        assertTrue(usage.gpuReported)
        // 20 000 of 80 000 cycles.
        assertEquals(25f, usage.gpu.getValue(202), 0.01f)
    }

    @Test
    fun `a clock without nanoseconds counts the samples a second apart`() {
        // BusyBox date prints "%N" literally.
        val busybox = output
            .replace("${RemoteCommands.PROCESS_SAMPLE_MARKER} 1000000000", "${RemoteCommands.PROCESS_SAMPLE_MARKER} 1%N")
            .replace("${RemoteCommands.PROCESS_SAMPLE_MARKER} 3000000000", "${RemoteCommands.PROCESS_SAMPLE_MARKER} 3%N")
        assertEquals(4_194_304L, RemoteParsers.parseProcessUsage(busybox).disk.getValue(101).readBytesPerSecond)
    }

    @Test
    fun `nvidia pmon reports sm use and marks the gpu as present`() {
        val nvidia = ps + "\n" + """
            ${RemoteCommands.PROCESS_NVIDIA_MARKER}
            # gpu         pid   type     sm    mem    enc    dec    command
            # Idx           #    C/G      %      %      %      %    name
                0        202     C     64     20      -      -    blender
                0          -     -      -      -      -      -    -
        """.trimIndent()
        val usage = RemoteParsers.parseProcessUsage(nvidia)
        assertTrue(usage.gpuReported)
        assertEquals(64f, usage.gpu.getValue(202), 0.01f)
    }

    @Test
    fun `nvidia-smi without a working driver does not add a gpu column`() {
        val usage = RemoteParsers.parseProcessUsage(ps + "\n" + RemoteCommands.PROCESS_NVIDIA_MARKER + "\n")
        assertFalse(usage.gpuReported)
    }

    @Test
    fun `the process list ignores the samples after it`() {
        val nvidia = output + "\n" + RemoteCommands.PROCESS_NVIDIA_MARKER + "\n    0  202  C  64  20  -  -  blender"
        assertEquals(listOf(101, 202, 303), RemoteParsers.parseProcesses(nvidia).map { it.pid })
    }

    // What PROCESSES_WINDOWS prints, CRLF and all: the list, then the I/O rates the counters give
    // per second, then each process's busiest GPU engine.
    private val windows = listOf(
        "4120 NA 35 0 512000 00:00:00 R blender",
        "880 NA 2 0 20480 00:00:00 R svchost",
        RemoteCommands.PROCESS_RATES_MARKER,
        "4120 1048576 2048",
        "880 0 0",
        RemoteCommands.PROCESS_GPU_MARKER,
        "4120 87",
        "1999 3",
    ).joinToString("\r\n", postfix = "\r\n")

    @Test
    fun `windows sends its own rates and busiest gpu engine`() {
        val usage = RemoteParsers.parseProcessUsage(windows)
        assertEquals(DiskRate(readBytesPerSecond = 1_048_576, writeBytesPerSecond = 2048), usage.disk[4120])
        assertEquals(DiskRate(0, 0), usage.disk[880])
        assertTrue(usage.gpuReported)
        assertEquals(87f, usage.gpu.getValue(4120), 0.01f)
        assertNull("no GPU engine of its own", usage.gpu[880])
        assertEquals(listOf(4120, 880), RemoteParsers.parseProcesses(windows).map { it.pid })
    }

    @Test
    fun `windows without gpu counters shows no gpu column`() {
        val older = windows.substringBefore(RemoteCommands.PROCESS_GPU_MARKER)
        val usage = RemoteParsers.parseProcessUsage(older)
        assertFalse(usage.gpuReported)
        assertEquals(DiskRate(1_048_576, 2048), usage.disk[4120])
    }

    @Test
    fun `busybox ps has no cpu reading`() {
        // BusyBox's ps w has no CPU column (PID USER TIME COMMAND); a filled 0 read as idle.
        val busybox = """
            PID USER TIME COMMAND
            201 root 00:00:05 sshd
            202 root 00:00:01 init
        """.trimIndent()
        assertTrue("no CPU was reported", RemoteParsers.parseProcesses(busybox).all { it.cpu.isNaN() })
    }

    @Test
    fun `busybox ps w time format is not read as eight columns`() {
        // Alpine's BusyBox (DESKTOP and FEATURE_PS_TIME) prints PID USER TIME COMMAND. A command
        // of five or more words used to fill the eight-column format.
        val busybox = """
            PID   USER     TIME  COMMAND
                1 root      0:04 sshd -D -p 2222 -o PasswordAuthentication=yes
              201 root      0:00 ps w
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(busybox)
        assertEquals("sshd -D -p 2222 -o PasswordAuthentication=yes", procs[0].name)
        assertEquals("0:04", procs[0].uptime)
        assertEquals("", procs[0].state)
        assertTrue("no CPU column, so no reading: ${procs[0].cpu}", procs[0].cpu.isNaN())
    }

    @Test
    fun `busybox ps w vsz stat format is not read as eight columns`() {
        // BusyBox without DESKTOP prints PID USER VSZ STAT COMMAND (from this machine's
        // busybox ps -o pid,user,vsz,stat,args). Column 3 is a size, which can be a plain
        // number, so only column 4 (STAT, never a number) tells it from the eight-column ps.
        val busybox = """
            PID   USER     VSZ  STAT COMMAND
             1597 root      2888 S    {chronyd-starter} /bin/sh /usr/lib/systemd/scripts/chronyd-starter.sh -n -F 1
        """.trimIndent()
        val proc = RemoteParsers.parseProcesses(busybox).single()
        assertEquals(1597, proc.pid)
        assertTrue("no CPU column, so no reading: ${proc.cpu}", proc.cpu.isNaN())
        assertEquals("—", proc.vms)
    }

    @Test
    fun `busybox ps w on the alpine fixture is not read as eight columns`() {
        // What `ps w` really prints on the Alpine (BusyBox) fixture host, verbatim: PID USER
        // TIME COMMAND, where TIME is a clock reading, never a number.
        val busybox = """
            PID   USER     TIME  COMMAND
                1 root      0:08 sshd: /usr/sbin/sshd -D -e -p 2222 -o PasswordAuthentication=yes -o PermitRootLogin=no -o AllowTcpForwarding=yes -o UsePAM=no -o PerSourcePenalties=no [listener] 0 of 10-100 startups
            30539 omniterm  0:00 -sh
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(busybox)
        assertEquals(2, procs.size)
        assertEquals(
            "sshd: /usr/sbin/sshd -D -e -p 2222 -o PasswordAuthentication=yes -o PermitRootLogin=no -o " +
                "AllowTcpForwarding=yes -o UsePAM=no -o PerSourcePenalties=no [listener] 0 of 10-100 startups",
            procs[0].name,
        )
        assertEquals("0:08", procs[0].uptime)
        assertEquals("", procs[0].state)
        assertTrue("no CPU column, so no reading: ${procs[0].cpu}", procs[0].cpu.isNaN())
        assertEquals("-sh", procs[1].name)
    }

    @Test
    fun `procps ps eo keeps its eight columns exactly`() {
        // What `ps -eo pid,user,%cpu,%mem,vsz,etime,stat,comm` really prints on a procps host,
        // verbatim: numbers in %CPU and %MEM, a size in VSZ, an elapsed clock, then STAT.
        val procps = """
            PID USER     %CPU %MEM    VSZ     ELAPSED STAT COMMAND
                1 root      0.0  0.0  26984  1-12:58:48 Ss   systemd
                4 root      0.0  0.0      0  1-12:58:48 I<   kworker/R-rcu_gp
              101 root     12.0  1.5   2048       01:00 S    rsync
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(procps)
        val systemd = procs.single { it.pid == 1 }
        assertEquals("systemd", systemd.name)
        assertEquals("1-12:58:48", systemd.uptime)
        assertEquals("S", systemd.state)
        assertEquals(0f, systemd.cpu, 0.001f)
        assertEquals(0f, systemd.mem, 0.001f)
        assertEquals("26.4 MB", systemd.vms)
        val kworker = procs.single { it.pid == 4 }
        assertEquals("kworker/R-rcu_gp", kworker.name)
        assertEquals("I", kworker.state)
        val rsync = procs.single { it.pid == 101 }
        assertEquals("rsync", rsync.name)
        assertEquals("01:00", rsync.uptime)
        assertEquals("S", rsync.state)
        assertEquals(12f, rsync.cpu, 0.001f)
        assertEquals(1.5f, rsync.mem, 0.001f)
        assertEquals("2.0 MB", rsync.vms)
    }

    @Test
    fun `macos and freebsd states keep their eight columns`() {
        // ps(1) on macOS has U (uninterruptible wait), on FreeBSD L (waiting for a lock); Linux has neither.
        val bsd = """
              PID USER      %CPU %MEM      VSZ     ELAPSED STAT COMM
              310 root       2.0  0.5  4096000    02:10:05 U    mds_stores
              311 root       1.0  0.2     2048       01:00 L+   nfsd
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(bsd)
        assertEquals(listOf("mds_stores", "nfsd"), procs.map { it.name })
        assertEquals(listOf("U", "L"), procs.map { it.state })
        assertEquals(listOf("02:10:05", "01:00"), procs.map { it.uptime })
    }

    @Test
    fun `numbers in the cpu and mem columns alone do not make eight columns`() {
        // BusyBox without a TIME column prints PID USER COMMAND (verbatim header from a
        // BusyBox ps w). A command beginning with numbers fills the %CPU and %MEM slots with
        // numbers, so the other fixed columns have to fit too: VSZ a size, ELAPSED a clock,
        // STAT a state. Each line below breaks one of them.
        val busybox = """
            PID   USER     COMMAND
             7373 root      2 5 sshd -D -p 2222 -o PasswordAuthentication=yes
             7374 root      2 5 4096 sshd -D -p 2222 -o PasswordAuthentication=yes
             7375 root      2 5 4096 01:00 sshd -D -p 2222 -o PasswordAuthentication=yes
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(busybox)
        assertEquals(listOf(7373, 7374, 7375), procs.map { it.pid })
        procs.forEach { proc ->
            assertTrue("no CPU column, so no reading: ${proc.cpu}", proc.cpu.isNaN())
            assertEquals("", proc.state)
        }
    }

    @Test
    fun `a cpu sort puts an unreported process last both ways`() {
        // The old 0 put it first when the sort was turned round, claiming it was idler than all.
        val mixed = """
            PID USER %CPU %MEM VSZ ELAPSED STAT COMMAND
            201 root 50.0 1.0 2048 01:00 S normal
            202 root 00:00:05 busybox-ps
            ${RemoteCommands.PROCESS_CORES_MARKER}
            4
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(mixed)
        assertEquals(listOf(201, 202), sortProcesses(procs, ProcessSort.Cpu).map { it.pid })
        assertEquals(listOf(201, 202), sortProcesses(procs, ProcessSort.Cpu, SortDirection.Reversed).map { it.pid })
    }

    @Test
    fun `sorting by disk or gpu puts processes without a reading last`() {
        val procs = listOf(
            SimProcess(1, "a", "u", 1f, 1f, "S", "1K", disk = null, gpu = null),
            SimProcess(2, "b", "u", 1f, 1f, "S", "1K", disk = DiskRate(10, 0), gpu = 5f),
            SimProcess(3, "c", "u", 1f, 1f, "S", "1K", disk = DiskRate(0, 50), gpu = 0f),
        )
        assertEquals(listOf(3, 2, 1), sortProcesses(procs, ProcessSort.Disk).map { it.pid })
        assertEquals(listOf(2, 3, 1), sortProcesses(procs, ProcessSort.Gpu).map { it.pid })
    }
}

package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands.TmuxSessionNameProblem
import com.jetsetslow.omniterm.data.RemoteCommands.TmuxSessionNameValidation
import com.jetsetslow.omniterm.data.RemoteParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/** Deterministic tests for the SSH output parsers, using captured sample command output. */
class RemoteParsersTest {

    @Test
    fun healthRequiresValidSourceReadingsBeforeParserClamping() {
        val valid = "@OS\nLinux\n@CPU\n100.0 id\n@MEM\nMem: 100 20 0 0 0 80\n" +
            "@DISK\n/dev/root 100 10 90 10% /\n"
        assertTrue(RemoteParsers.hasReliableHealthMetrics(valid))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(valid.replace("100.0 id", "-100.0 id")))
        assertFalse(RemoteParsers.hasReliableHealthMetrics(valid.replace("0 80", "0 180")))
    }

    @Test
    fun parsesPsOutput() {
        // Columns: pid user %cpu %mem vsz etime stat comm
        val out = """
            1234 root      2.5  1.2 123456 01:02:03 S    nginx
            5678 deploy   10.0  4.0 654321 10-00:00 Rl   node
        """.trimIndent()
        val procs = RemoteParsers.parseProcesses(out)
        assertEquals(2, procs.size)
        assertEquals(1234, procs[0].pid)
        assertEquals("root", procs[0].owner)
        assertEquals(2.5f, procs[0].cpu, 0.001f)
        assertEquals("01:02:03", procs[0].uptime)
        assertEquals("nginx", procs[0].name)
        assertEquals("R", procs[1].state) // first char of "Rl"
    }

    @Test
    fun parsesSystemctlServices() {
        val out = """
            ssh.service     loaded active running OpenBSD Secure Shell server
            cron.service    loaded active running Regular background program processing daemon
            broke.service   loaded failed failed  A broken unit
        """.trimIndent()
        val svcs = RemoteParsers.parseServices(out)
        assertEquals(3, svcs.size)
        assertEquals("ssh", svcs[0].name)
        assertEquals("running", svcs[0].status)
        assertEquals("active", svcs[0].subState)
        assertEquals("failed", svcs[2].status)
        assertEquals("failed", svcs[2].subState)
    }

    @Test
    fun parsesJournalWithLevelInference() {
        val out = """
            2026-05-30T10:41:22+0000 host sshd[123]: Accepted publickey for deploy
            2026-05-30T10:42:00+0000 host nginx[9]: connect() failed (111: Connection refused)
        """.trimIndent()
        val logs = RemoteParsers.parseJournal(out)
        assertEquals(2, logs.size)
        assertEquals("10:41:22", logs[0].time)
        assertEquals("sshd", logs[0].source)
        assertEquals("INFO", logs[0].level)
        assertEquals("nginx", logs[1].source)
        assertEquals("ERROR", logs[1].level)
    }

    @Test
    fun parsesRuntimeList() {
        assertEquals(setOf("docker", "podman"), RemoteParsers.parseRuntimeList("docker\npodman\n"))
        assertEquals(setOf("podman"), RemoteParsers.parseRuntimeList("  podman  \n"))
        assertEquals(emptySet<String>(), RemoteParsers.parseRuntimeList(""))
        // Noise (motd banners, errors) must not register as a runtime.
        assertEquals(setOf("docker"), RemoteParsers.parseRuntimeList("Welcome to host\ndocker\nbash: podman: command not found"))
    }

    @Test
    fun parsesDockerPs() {
        val out =
            "podman\tabc123\tweb\tnginx:1.25\tUp 3 hours (healthy)\t80/tcp\tmyproj\tweb\t/opt/app\tcompose.yml\t2026-05-01 00:00:00 +0000 UTC\n" +
            "docker\tdef456\tdb\tpostgres:16\tExited (0) 2 hours ago\t\t\t\t\t\t2026-05-02 00:00:00 +0000 UTC"
        val containers = RemoteParsers.parseDockerPs(out)
        assertEquals(2, containers.size)
        assertEquals("web", containers[0].name)
        assertEquals("podman", containers[0].runtime)
        assertEquals("running", containers[0].status)
        assertEquals("myproj", containers[0].group)
        assertEquals("web", containers[0].composeService)
        assertEquals("healthy", containers[0].health)
        assertEquals("exited", containers[1].status)
        assertEquals("docker", containers[1].runtime)
        assertEquals("standalone", containers[1].group)
    }

    @Test
    fun parsesDockerComposeLabels() {
        val out = "docker\tabc123\tweb\tnginx:1.25\tUp 3 hours\t80/tcp\tmyproj\tweb\t/opt/app\tcompose.yml,compose.prod.yml\t2026-05-01 00:00:00 +0000 UTC"
        val container = RemoteParsers.parseDockerPs(out).single()
        assertEquals("myproj", container.group)
        assertEquals("web", container.composeService)
        assertEquals("/opt/app", container.composeWorkingDir)
        assertEquals("compose.yml,compose.prod.yml", container.composeConfigFiles)
    }

    /** What a FreeBSD host without Docker or Podman once answered, read as a volume with no name. */
    @Test
    fun containerListsReadOnlyRuntimeRows() {
        val noise = "sh: : Permission denied\nawk: syntax error at source line 1\n context is\n" +
            "\t/^Local Volumes/ { f=1; seen=0; next } f && >>>  \\ <<< \$1==\"VOLUME\"\n" +
            "NETWORK ID\tNAME\tDRIVER\n"
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerVolumes(noise))
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerNetworks(noise))
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerImages(noise))
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerPs(noise))
        // A row cut short is skipped, not thrown on.
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerVolumes("docker\tdata"))
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerNetworks("podman\tid\tname"))
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerImages("docker\tsha256:1\tnginx\tlatest\t1MB"))
        assertEquals(emptyList<Any>(), RemoteParsers.parseDockerPs("docker\tabc\tweb\tnginx"))
    }

    @Test
    fun parsesDockerRestartCounts() {
        val counts = RemoteParsers.parseDockerRestartCounts("podman\tabc1234567890\t2\nabc1234567890\t2\ndef4567890000\t0")
        assertEquals(2, counts["podman:abc123456789"])
        assertEquals(2, counts["abc123456789"])
        assertEquals(0, counts["def456789000"])
    }

    @Test
    fun parsesContainerResourcesWithRuntimePrefixes() {
        val images = RemoteParsers.parseDockerImages("podman\tsha256:abc1234567890\tnginx\tlatest\t187MB\t2 days ago")
        assertEquals("podman", images.single().runtime)
        val volumes = RemoteParsers.parseDockerVolumes("podman\tpgdata\tlocal\t/var/lib/containers/storage/volumes/pgdata\t1GB\t1")
        assertEquals("podman", volumes.single().runtime)
        assertTrue(volumes.single().inUse)
        val networks = RemoteParsers.parseDockerNetworks("podman\tnet1234567890\tpodman\tbridge")
        assertEquals("podman", networks.single().runtime)
    }

    /**
     * The default bridge network as Docker documents `docker network inspect bridge`: the
     * 172.17.0.0/16 subnet, gateway 172.17.0.1 and the containers attached to it. Written from
     * the documented fields, never captured from a host: the listing row, then the inspect's
     * detail row.
     */
    @Test
    fun networkInspectFillsSubnetGatewayAndContainerCount() {
        val out = "docker\t2f259bab93aa\tbridge\tbridge\n" +
            "netinspect\tdocker\tbridge\t2\t172.17.0.0/16\t172.17.0.1\n"
        val bridge = RemoteParsers.parseDockerNetworks(out).single()
        assertEquals("172.17.0.0/16", bridge.subnet)
        assertEquals("172.17.0.1", bridge.gateway)
        assertEquals(2, bridge.containerCount)
        assertEquals("a real zero is kept", 0, RemoteParsers.parseDockerNetworks(out.replace("\t2\t", "\t0\t")).single().containerCount)
    }

    /** A failed inspect prints no detail rows: every network is still listed, just without them. */
    @Test
    fun aFailedNetworkInspectStillListsTheNetworks() {
        val listed = RemoteParsers.parseDockerNetworks("docker\t2f259bab93aa\tbridge\tbridge\n")
        assertEquals(listOf("bridge"), listed.map { it.name })
        assertEquals("", listed.single().subnet)
        assertEquals("", listed.single().gateway)
        assertNull(listed.single().containerCount)
    }

    /** Details belong to one runtime's network of that name; a missing field stays empty, never filled in. */
    @Test
    fun networkInspectDetailsMatchTheirRuntimeAndNeverInventFields() {
        val out = "docker\taaaaaaaaaaaa\tbridge\tbridge\n" +
            "podman\tbbbbbbbbbbbb\tbridge\tbridge\n" +
            "netinspect\tpodman\tbridge\t\t10.88.0.0/16\t10.88.0.1\n"
        val (docker, podman) = RemoteParsers.parseDockerNetworks(out)
        assertEquals("", docker.subnet)
        assertEquals("", docker.gateway)
        assertNull(docker.containerCount)
        assertEquals("10.88.0.0/16", podman.subnet)
        assertEquals("10.88.0.1", podman.gateway)
        assertNull("a blank count is unknown, not zero", podman.containerCount)
        // A detail row is never a network of its own.
        assertEquals(
            emptyList<Any>(),
            RemoteParsers.parseDockerNetworks("netinspect\tdocker\tbridge\t2\t172.17.0.0/16\t172.17.0.1"),
        )
    }

    @Test
    fun parsesMetrics() {
        val out = """
            @CPU
            %Cpu(s):  3.4 us,  1.0 sy,  0.0 ni, 95.6 id,  0.0 wa
            @MEM
            Mem:  8000000000 2000000000 1000000000 0 5000000000 6000000000
            @DISK
            /dev/sda1 100000000000 18000000000 82000000000 18% /
            @LOAD
            0.08 0.11 0.09 2/297 1234
            @UP
            123456.78 100000.0
            @PROC
            297
        """.trimIndent()
        val m = RemoteParsers.parseMetrics(out)
        assertEquals(4.4f, m.cpuPercent, 0.05f)        // 100 - 95.6
        assertEquals(8_000_000_000L, m.memTotalBytes)
        assertEquals(2_000_000_000L, m.memUsedBytes)   // total - available
        assertEquals(100_000_000_000L, m.diskTotalBytes)
        assertEquals(18_000_000_000L, m.diskUsedBytes)
        assertEquals(0.08f, m.load1, 0.001f)
        assertEquals(123456L, m.uptimeSeconds)
        assertEquals(297, m.procCount)
        assertTrue(m.diskPercent in 17f..19f)
    }

    @Test
    fun tempIoErrorSentinelIsMissing() {
        fun metrics(tempLines: String) = RemoteParsers.parseMetrics(
            """
            @CPU
            %Cpu(s):  3.4 us,  1.0 sy,  0.0 ni, 95.6 id,  0.0 wa
            @MEM
            Mem:  8000000000 2000000000 1000000000 0 5000000000 6000000000
            @DISK
            /dev/sda1 100000000000 18000000000 82000000000 18% /
            @LOAD
            0.08 0.11 0.09 2/297 1234
            @UP
            123456.78 100000.0
            @PROC
            297
            @TEMP
            $tempLines
            """.trimIndent(),
        )
        // Each sentinel alone (millidegrees and degrees), and together: missing, and not
        // reported unavailable (that is the missing-file path, asserted separately below).
        for (lines in listOf("-100000", "-100", "-100000\n            -100")) {
            val m = metrics(lines)
            assertNull("sentinel $lines", m.cpuTempC)
            assertNull("sentinel $lines is not the unavailable path", m.unavailable["TEMP"])
        }
        val unavailable = metrics("!UNAVAILABLE this host exposes no thermal sensors")
        assertNull(unavailable.cpuTempC)
        assertEquals("this host exposes no thermal sensors", unavailable.unavailable["TEMP"])
    }

    @Test
    fun humanBytesFormatsReadably() {
        assertEquals("0 B", RemoteParsers.humanBytes(0))
        assertEquals("1.0 KB", RemoteParsers.humanBytes(1024))
        assertEquals("1.0 GB", RemoteParsers.humanBytes(1024L * 1024 * 1024))
    }

    @Test
    fun parsesBusyBoxCpuAndMeminfoFallback() {
        // BusyBox `top` uses "CPU: ... 98% idle" (no GNU "id"), and `free -b` may be absent so the
        // MEM section is empty — parseMetrics should fall back to /proc/meminfo (kB).
        val out = """
            @CPU
            CPU:   1% usr   0% sys   0% nic  98% idle   0% io   0% irq   0% sirq
            @MEM
            @MEMINFO
            MemTotal:        2000000 kB
            MemFree:          500000 kB
            MemAvailable:    1600000 kB
            @DISK
            /dev/sda1 100000000000 18000000000 82000000000 18% /
            @LOAD
            0.10 0.20 0.30 1/100 555
            @UP
            5000.00 4000.0
            @PROC
            100
        """.trimIndent()
        val m = RemoteParsers.parseMetrics(out)
        assertEquals(2f, m.cpuPercent, 0.05f)                 // 100 - 98
        assertEquals(2_000_000L * 1024, m.memTotalBytes)
        assertEquals(400_000L * 1024, m.memUsedBytes)         // (total - available) * 1024
    }

    @Test
    fun procStatAggregateCpuMatchesSameDeltaModelAsPerCore() {
        val prev = RemoteParsers.parseProcStat(
            """
            cpu  100 0 0 900 0 0 0 0
            cpu0 50 0 0 450 0 0 0 0
            cpu1 50 0 0 450 0 0 0 0
            """.trimIndent()
        )
        val cur = RemoteParsers.parseProcStat(
            """
            cpu  160 0 0 940 0 0 0 0
            cpu0 80 0 0 470 0 0 0 0
            cpu1 80 0 0 470 0 0 0 0
            """.trimIndent()
        )

        val aggregate = RemoteParsers.computeCpuUsageDelta(prev, cur, "cpu")
        val perCore = RemoteParsers.computePerCoreCpuDeltas(prev, cur)

        assertEquals(60f, aggregate ?: 0f, 0.001f)
        assertEquals(2, perCore.size)
        assertEquals(60f, perCore[0], 0.001f)
        assertEquals(60f, perCore[1], 0.001f)
    }

    @Test
    fun parsesServicesWithLeadingBullet() {
        // Some systemd builds emit a leading "●" status marker even with --plain; the unit must
        // still parse rather than being dropped.
        val out = "● nginx.service loaded active running A high performance web server"
        val svcs = RemoteParsers.parseServices(out)
        assertEquals(1, svcs.size)
        assertEquals("nginx", svcs[0].name)
        assertEquals("running", svcs[0].status)
        assertEquals("active", svcs[0].subState)
    }

    @Test
    fun tmuxAttachCommandDisablesMouseAndSetsHistory() {
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxCreateAttachCommand("omniterm-test-name", 12_000)
        // Touch scrolling stays local to the app; history-limit still caps tmux's own buffer.
        assertTrue("expected mouse off", cmd.contains("set-option -t omniterm-test-name mouse off"))
        assertTrue("expected history-limit", cmd.contains("history-limit 12000"))
        assertTrue("expected exec attach", cmd.contains("exec tmux attach-session -t omniterm-test-name"))
    }

    @Test
    fun tmuxAttachCommandSanitisesSessionName() {
        // Only [a-z0-9-] survives into the shell command; anything else is stripped (injection guard).
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxAttachCommand("bad; rm -rf /", 5_000)
        assertTrue(cmd.contains("badrm-rf"))
        assertTrue("no raw semicolon from the name", !cmd.contains("bad; rm"))
    }

    @Test
    fun tmuxAttachCommandClampsHistoryLimit() {
        val low = com.jetsetslow.omniterm.data.RemoteCommands.tmuxAttachCommand("x", 10)
        val high = com.jetsetslow.omniterm.data.RemoteCommands.tmuxAttachCommand("x", 999_999)
        assertTrue(low.contains("history-limit 1000"))   // floor
        assertTrue(high.contains("history-limit 50000"))  // ceiling
    }

    @Test
    fun tmuxAttachCommandSetsGlobalHistoryLimitBeforeSessionCreation() {
        // history-limit only applies to panes created after it is set, so the global option must
        // appear before new-session in the command — otherwise the first pane keeps tmux's
        // 2000-line default and back-scroll is silently capped regardless of the app setting.
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxCreateAttachCommand("omniterm-test-name", 12_000)
        val globalSet = cmd.indexOf("set-option -g history-limit 12000")
        val newSession = cmd.indexOf("new-session")
        assertTrue("expected a global history-limit", globalSet >= 0)
        assertTrue("global history-limit must precede new-session", globalSet < newSession)
    }

    @Test
    fun tmuxAttachCommandBootstrapsHistoryLimitOnFreshServer() {
        // A standalone `tmux set-option -g` ERRORS when no tmux server is running yet (the very
        // first session on a host), so the option must be chained after start-server inside one
        // tmux invocation — otherwise the first pane silently keeps the 2000-line default.
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxCreateAttachCommand("omniterm-test-name", 12_000)
        assertTrue(
            "history-limit must be set in a single start-server \\; set-option \\; new-session chain",
            cmd.contains("start-server \\; set-option -g history-limit 12000 \\; new-session"),
        )
    }

    @Test
    fun tmuxControlAttachSharesBootstrapAndUsesSingleC() {
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxControlCreateAttachCommand("omniterm-test-name", 12_000)
        // Same fresh-server-safe bootstrap as the regular attach…
        assertTrue(cmd.contains("start-server \\; set-option -g history-limit 12000 \\; new-session"))
        assertTrue(cmd.contains("set-option -t omniterm-test-name mouse off"))
        // …but ending in control mode. Single -C: -CC adds a DCS envelope we must not parse.
        assertTrue(cmd.trimEnd().endsWith("exec tmux -C attach-session -t omniterm-test-name"))
        assertTrue(!cmd.contains("-CC"))
    }

    @Test
    fun tmuxReconnectRequiresExistingSessionAndNeverCreatesReplacement() {
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxAttachCommand("omniterm-test-name", 12_000)
        assertTrue(cmd.contains("grep -qxF -- 'omniterm-test-name'"))
        // The resumed session itself is never created here — only the keepalive may be.
        assertFalse("reconnect must not recreate its own session: $cmd", cmd.contains("new-session -d -s omniterm-test-name"))
        assertTrue(
            "the keepalive ensure segment runs on reconnect: $cmd",
            cmd.contains("(tmux has-session -t omniterm-keepalive 2>/dev/null || tmux new-session -d -s omniterm-keepalive >/dev/null 2>&1 || true)"),
        )
    }

    @Test
    fun tmuxControlSideChannelCommandsSanitiseSessionNames() {
        val hostile = "bad; rm -rf /"
        for (cmd in listOf(
            com.jetsetslow.omniterm.data.RemoteCommands.tmuxActivePaneQuery(hostile),
            com.jetsetslow.omniterm.data.RemoteCommands.tmuxCursorQuery(hostile),
            com.jetsetslow.omniterm.data.RemoteCommands.tmuxCaptureScreenCommand(hostile),
        )) {
            assertTrue("expected sanitised name in: $cmd", cmd.contains("-t badrm-rf"))
            // The only statement before tmux is the shared PATH line; the name adds none.
            val tmux = cmd.removePrefix(com.jetsetslow.omniterm.data.RemoteCommands.TMUX_PATH)
            assertTrue("semicolon must not survive: $cmd", !tmux.contains(";"))
        }
    }

    @Test
    fun composeStackWorkingDirPrefersLabelThenConfigFileParent() {
        val p = com.jetsetslow.omniterm.data.RemoteParsers
        assertEquals("/srv/app", p.composeStackWorkingDir("/srv/app", "/elsewhere/docker-compose.yml"))
        // podman-compose case: config_files label set, working_dir absent.
        assertEquals("/srv/stacks/app", p.composeStackWorkingDir("", "/srv/stacks/app/docker-compose.yml,/srv/stacks/app/override.yml"))
        // A relative config file gives no usable directory.
        assertEquals("", p.composeStackWorkingDir("", "relative/compose.yml"))
        assertEquals("", p.composeStackWorkingDir("", ""))
    }

    @Test
    fun composeConfigPresentRequiresAllRecordedFiles() {
        // The -f chain fails if ANY file is missing, so the probe must AND them; relative
        // entries resolve against the working dir.
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.composeConfigPresent("/srv/app", "/srv/app/a.yml, b.yml")
        assertTrue(cmd.contains("[ -f '/srv/app/a.yml' ] && [ -f '/srv/app/b.yml' ]"))
        assertTrue(cmd.contains("OMNITERM_COMPOSE_OK"))
        assertTrue(cmd.contains("OMNITERM_COMPOSE_MISSING"))
    }

    @Test
    fun composeConfigPresentFallsBackToConventionalComposeNames() {
        // With no recorded config files, any conventional compose file in the working dir will do
        // (that's what compose itself would pick up there).
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.composeConfigPresent("/srv/app/", "")
        assertTrue(cmd.contains("[ -f '/srv/app/compose.yaml' ] || [ -f '/srv/app/compose.yml' ]"))
        assertTrue(cmd.contains("'/srv/app/docker-compose.yml'"))
    }

    @Test
    fun tmuxCaptureHistoryCommandTargetsHistoryOnlyAndSanitises() {
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxCaptureHistoryCommand("bad; rm -rf /", 12_000)
        assertTrue("expected joined wrapped lines", cmd.contains("-J"))
        assertTrue("expected colours preserved", cmd.contains("-e"))
        assertTrue("expected capture depth", cmd.contains("-S -12000"))
        assertTrue("expected to stop above the visible screen", cmd.contains("-E -1"))
        assertTrue("no raw semicolon from the name", !cmd.contains("bad; rm"))
        assertTrue(
            "expected inner-TUI guard: capture must emit nothing while the pane's alternate screen is on",
            cmd.contains("#{alternate_on}"),
        )
    }

    /**
     * The regular-attach pre-paint must not capture a full-screen TUI's frame. Painting Claude
     * Code's alt-screen frame into our normal screen stranded it under the shell after exit —
     * tmux's per-row ESC[K only erases from the cursor column rightward, so longer stale rows kept
     * a visible tail ("screen doesn't clear after exiting Claude").
     */
    @Test
    fun tmuxCaptureScreenIfNoTuiCommandGuardsOnAlternateScreen() {
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxCaptureScreenIfNoTuiCommand("bad; rm -rf /")
        assertTrue(
            "expected inner-TUI guard so the pre-paint emits nothing while a TUI owns the pane",
            cmd.contains("#{alternate_on}"),
        )
        assertTrue("expected the visible-screen capture", cmd.contains("capture-pane -p -e"))
        assertTrue("visible screen only — history would duplicate rows", !cmd.contains("-S -"))
        assertTrue("no raw semicolon from the name", !cmd.contains("bad; rm"))
    }

    @Test
    fun tmuxClearHistoryCommandTargetsSanitisedSession() {
        val cmd = com.jetsetslow.omniterm.data.RemoteCommands.tmuxClearHistoryCommand("bad; rm -rf /")
        assertEquals(
            com.jetsetslow.omniterm.data.RemoteCommands.TMUX_PATH + "tmux clear-history -t badrm-rf: 2>/dev/null || true",
            cmd,
        )
    }

    /**
     * `-t name` also matches a session whose name only starts with it, so once "0" has ended a check
     * or kill would reach "01". Session checks list the names and match exactly; pane commands name
     * the session explicitly, since a bare "0" means pane 0 of whichever session tmux picks.
     */
    @Test
    fun tmuxCommandsTargetExactlyTheNamedSession() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        assertEquals(c.TMUX_PATH + "tmux list-sessions -F '#{session_name}' 2>/dev/null | grep -qxF -- '0' && echo yes || echo no", c.tmuxHasSessionCommand("0"))
        assertTrue(c.tmuxKillCommand("0").contains("grep -qxF -- '0' && tmux kill-session -t ='0' "))
        for (cmd in listOf(c.tmuxCaptureScreenCommand("0"), c.tmuxCursorQuery("0"), c.tmuxExitCopyModeCommand("0"), c.tmuxCaptureHistoryCommand("0", 5_000))) {
            assertTrue("bare pane target in: $cmd", cmd.contains("-t 0: ") || cmd.contains("-t 0:'"))
            assertFalse("bare pane target in: $cmd", Regex("-t 0( |$)").containsMatchIn(cmd))
        }
    }

    @Test
    fun anAdoptedSessionKeepsItsOwnOptions() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        for (cmd in listOf(c.tmuxAttachCommand("main", adopted = true), c.tmuxControlAttachCommand("main", adopted = true))) {
            assertFalse("the user's other clients share these: $cmd", cmd.contains("set-option"))
            // Adopted reconnects skip configure (history/mouse/remain-on-exit) but still run the
            // always-true keepalive ensure, between the exact-name gate and the exec.
            assertTrue(
                cmd,
                cmd.contains(
                    "grep -qxF -- 'main' && (tmux has-session -t omniterm-keepalive 2>/dev/null || " +
                        "tmux new-session -d -s omniterm-keepalive >/dev/null 2>&1 || true) && exec tmux",
                ),
            )
            assertFalse("adopted sessions gain no remain-on-exit: $cmd", cmd.contains("remain-on-exit"))
        }
        val own = c.tmuxAttachCommand("omniterm-own")
        assertTrue(own.contains("mouse off"))
        assertTrue(
            "an OmniTerm-owned resume gains remain-on-exit failed (off on older tmux): $own",
            own.contains(remainOnExitSegment("omniterm-own")),
        )
    }

    @Test
    fun onlyNamesThatPassThroughUnchangedCanBeAttached() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        listOf("0", "main", "my_project", "web-1").forEach { assertTrue(it, c.isAttachableTmuxName(it)) }
        listOf("", "-x", "two words", "a;b", "it's", "x\$y").forEach { assertFalse(it, c.isAttachableTmuxName(it)) }
    }

    /**
     * A typed name is refused, never silently rewritten: tmuxSafeName would strip `.`/`:`/spaces
     * out of it, so those (and anything else it would alter) must be reported, not renamed to.
     */
    @Test
    fun typedTmuxNamesAreValidatedNotSanitised() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        fun valid(name: String) = TmuxSessionNameValidation.Valid(name)
        fun invalid(p: TmuxSessionNameProblem) = TmuxSessionNameValidation.Invalid(p)
        assertEquals(valid("work"), c.validateTmuxSessionName("work"))
        assertEquals(valid("my-work_2"), c.validateTmuxSessionName("my-work_2"))
        assertEquals(valid("work"), c.validateTmuxSessionName("  work  "))
        assertEquals(valid("0"), c.validateTmuxSessionName("0"))
        assertEquals(invalid(TmuxSessionNameProblem.Blank), c.validateTmuxSessionName(""))
        assertEquals(invalid(TmuxSessionNameProblem.Blank), c.validateTmuxSessionName("   "))
        assertEquals(invalid(TmuxSessionNameProblem.LeadingDash), c.validateTmuxSessionName("-x"))
        listOf("a.b", "a:b", "a/b", "a\\b", "a b", "a\tb", "a\u0007b", "a;b", "x\$y", "it's").forEach {
            assertEquals("name: $it", invalid(TmuxSessionNameProblem.InvalidCharacter), c.validateTmuxSessionName(it))
        }
    }

    @Test
    fun reservedKeepaliveNameIsRefusedForTypedNames() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        // parseTmuxSessions drops this name from every listing, so a user session
        // created or renamed under it would vanish from the pickers for good.
        assertTrue(
            c.validateTmuxSessionName(c.TMUX_KEEPALIVE_SESSION) is TmuxSessionNameValidation.Invalid,
        )
        assertTrue(
            c.validateTmuxSessionName("  ${c.TMUX_KEEPALIVE_SESSION}  ") is TmuxSessionNameValidation.Invalid,
        )
    }

    @Test
    fun tmuxRenameCommandTargetsExactlyTheOldSession() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        assertEquals(
            c.TMUX_PATH + "tmux list-sessions -F '#{session_name}' 2>/dev/null | grep -qxF -- 'main' && tmux rename-session -t ='main' 'job1'",
            c.tmuxRenameSessionCommand("main", "job1"),
        )
        // Hostile-looking raw names are quoted exactly, never sanitised into a different name.
        assertTrue(c.tmuxRenameSessionCommand("a;b", "c d").contains("grep -qxF -- 'a;b' && tmux rename-session -t ='a;b' 'c d'"))
    }

    @Test
    fun tmuxCreateSessionCommandCreatesDetachedAndProvesItWithTheMarker() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        assertEquals(
            c.TMUX_PATH + "command -v tmux >/dev/null 2>&1 && " +
                "tmux start-server \\; set-option -g history-limit 5000 \\; new-session -d -s work && " +
                "(tmux set-option -t work mouse off >/dev/null 2>&1 || true) && " +
                remainOnExitSegment("work") +
                "(tmux has-session -t omniterm-keepalive 2>/dev/null || tmux new-session -d -s omniterm-keepalive >/dev/null 2>&1 || true) && " +
                "echo ${c.TMUX_SESSION_CREATED_MARKER}",
            c.tmuxCreateSessionCommand("work", 5_000),
        )
        // The create-attach compound shares the same core: mouse off, failed-else-off
        // remain-on-exit on the new session only (never on the keepalive pane), keepalive
        // ensured, then exec.
        assertTrue(
            c.tmuxCreateAttachCommand("work", 5_000).endsWith(
                "&& (tmux set-option -t work mouse off >/dev/null 2>&1 || true) && " +
                    remainOnExitSegment("work") +
                    "(tmux has-session -t omniterm-keepalive 2>/dev/null || tmux new-session -d -s omniterm-keepalive >/dev/null 2>&1 || true) && " +
                    "exec tmux attach-session -t work\n",
            ),
        )
        assertFalse(
            "remain-on-exit must not be set on the keepalive pane",
            c.tmuxCreateAttachCommand("work", 5_000).contains("set-window-option -t omniterm-keepalive"),
        )
        assertFalse(
            "remain-on-exit is per-session, never global: other clients' panes must not change",
            c.tmuxCreateAttachCommand("work", 5_000).contains("set-window-option -g"),
        )
    }

    /** The exact U1-1 segment [RemoteCommands] must emit for a safe session name: try `failed`, else `off`. */
    private fun remainOnExitSegment(safe: String): String =
        "(tmux set-window-option -t $safe remain-on-exit failed >/dev/null 2>&1 || " +
            "tmux set-window-option -t $safe remain-on-exit off >/dev/null 2>&1 || true) && "

    /**
     * U1-1: `remain-on-exit on` meant a clean `exit` never ended an app session. The bootstrap
     * must instead try `remain-on-exit failed` and fall back to `off` where tmux rejects that
     * value (before 3.2), in the same command. No version parsing: `set -- $v` does not split
     * words in zsh (macOS's default shell), so every zsh host took the `off` branch.
     */
    @Test
    fun remainOnExitTriesFailedThenFallsBackToOff() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        val owned = listOf(
            c.tmuxAttachCommand("work", 5_000),
            c.tmuxControlAttachCommand("work", 5_000),
            c.tmuxCreateSessionCommand("work", 5_000),
            c.tmuxCreateAttachCommand("work", 5_000),
            c.tmuxControlCreateAttachCommand("work", 5_000),
        )
        for (cmd in owned) {
            assertTrue("failed first, off as the fallback: $cmd", cmd.contains(remainOnExitSegment("work")))
            assertFalse("no version parsing: $cmd", cmd.contains("tmux -V"))
            assertFalse("no word splitting: $cmd", cmd.contains("set --"))
            assertFalse("a clean exit must end the session: $cmd", cmd.contains("remain-on-exit on"))
            assertFalse("never global: $cmd", cmd.contains("set-window-option -g"))
        }
    }

    /**
     * U1-1: the dead-pane query reads every pane of the session, and the session counts as
     * dead only when all of them are: one dead pane next to a live split or window is not
     * the end of the session. Unreadable replies read as alive.
     */
    @Test
    fun tmuxPaneDeadQueryAndParser() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        assertEquals(
            c.TMUX_PATH + "tmux list-panes -s -t ='main' -F '#{pane_dead} #{pane_dead_status}' 2>/dev/null || true",
            c.tmuxPaneDeadQuery("main"),
        )
        assertNull("one live pane keeps the session", RemoteParsers.parseTmuxPaneDead("1 3\n0 \n"))
        assertNull(RemoteParsers.parseTmuxPaneDead("0 \n1 3\n"))
        assertEquals("all dead: the first pane's status", 3, RemoteParsers.parseTmuxPaneDead("1 3\n1 0\n"))
        assertEquals(1, RemoteParsers.parseTmuxPaneDead("1 \n"))
        assertEquals(2, RemoteParsers.parseTmuxPaneDead("1 2\r\n1 5\r\n"))
        assertEquals(3, RemoteParsers.parseTmuxPaneDead("1 3"))
        assertEquals(1, RemoteParsers.parseTmuxPaneDead("1 "))
        assertEquals(137, RemoteParsers.parseTmuxPaneDead("1 137\n"))
        assertNull(RemoteParsers.parseTmuxPaneDead("0 "))
        assertNull(RemoteParsers.parseTmuxPaneDead(""))
        assertNull(RemoteParsers.parseTmuxPaneDead("SSH Error: boom"))
    }

    /**
     * U1-3: a host's existing name is targeted raw and exactly — shell-quoted, never put
     * through tmuxSafeName, which would turn `my session` into the different session
     * `mysession` and rename or kill that one instead.
     */
    @Test
    fun existingTmuxNamesAreTargetedRawAndExactly() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        assertEquals(
            c.TMUX_PATH + "tmux list-sessions -F '#{session_name}' 2>/dev/null | grep -qxF -- 'foo.bar' && echo yes || echo no",
            c.tmuxHasSessionCommand("foo.bar"),
        )
        assertTrue(c.tmuxHasSessionCommand("my session").contains("grep -qxF -- 'my session'"))
        assertFalse(c.tmuxHasSessionCommand("my session").contains("mysession"))

        val rename = c.tmuxRenameSessionCommand("my session", "work")
        assertTrue(
            rename,
            rename.contains("grep -qxF -- 'my session' && tmux rename-session -t ='my session' 'work'"),
        )
        assertFalse("the sanitised name must never be targeted: $rename", rename.contains("mysession"))
        assertTrue(c.tmuxRenameSessionCommand("foo.bar", "work").contains("-t ='foo.bar' 'work'"))
        assertTrue(c.tmuxRenameSessionCommand("it's", "work").contains("-t ='it'\\''s' 'work'"))

        val kill = c.tmuxKillCommand("my session")
        assertTrue(
            kill,
            kill.contains("grep -qxF -- 'my session' && tmux kill-session -t ='my session'"),
        )
    }

    /** The keepalive name is plain letters and a dash, so the sanitiser passes it through unchanged. */
    @Test
    fun tmuxKeepaliveNamePassesTheSanitiserUnchanged() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        assertEquals("omniterm-keepalive", c.TMUX_KEEPALIVE_SESSION)
        assertTrue(c.isAttachableTmuxName(c.TMUX_KEEPALIVE_SESSION))
        // ...but a typed name may not take it: listings drop that name centrally.
        assertEquals(
            TmuxSessionNameValidation.Invalid(TmuxSessionNameProblem.Reserved),
            c.validateTmuxSessionName(c.TMUX_KEEPALIVE_SESSION),
        )
    }

    /** Exact existing-session bootstrap: keepalive always, configure segments only when owned. */
    @Test
    fun tmuxExistingBootstrapPinsKeepaliveAndConfigureSegments() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        val keepalive = "(tmux has-session -t omniterm-keepalive 2>/dev/null || " +
            "tmux new-session -d -s omniterm-keepalive >/dev/null 2>&1 || true)"
        val prefix = c.TMUX_PATH + "command -v tmux >/dev/null 2>&1 && " +
            "tmux list-sessions -F '#{session_name}' 2>/dev/null | grep -qxF -- 'work' && $keepalive && "
        assertEquals(
            prefix + "(tmux set-option -t work history-limit 5000 >/dev/null 2>&1 || true) && " +
                "(tmux set-option -t work mouse off >/dev/null 2>&1 || true) && " +
                remainOnExitSegment("work") +
                "exec tmux attach-session -t work\n",
            c.tmuxAttachCommand("work", 5_000),
        )
        assertEquals(prefix + "exec tmux attach-session -t work\n", c.tmuxAttachCommand("work", 5_000, adopted = true))
        assertTrue(
            c.tmuxControlAttachCommand("work", 5_000, adopted = true)
                .endsWith("$keepalive && exec tmux -C attach-session -t work\n"),
        )
    }

    /**
     * No bootstrap moves the tmux server between cgroups. systemd delegates the user manager's
     * tree to it alone; a server moved there was killed with that tree once the last login on a
     * host without lingering ended (Dec 13).
     */
    @Test
    fun noTmuxBootstrapMovesTheServerBetweenCgroups() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        listOf(
            c.tmuxCreateSessionCommand("work", 5_000),
            c.tmuxCreateAttachCommand("work", 5_000),
            c.tmuxControlCreateAttachCommand("work", 5_000),
            c.tmuxAttachCommand("work", 5_000),
            c.tmuxControlAttachCommand("work", 5_000),
            c.tmuxAttachCommand("work", 5_000, adopted = true),
            c.tmuxControlAttachCommand("work", 5_000, adopted = true),
        ).forEach { assertFalse(it, it.contains("cgroup")) }
    }

    @Test
    fun tmuxSessionsAreListedOldestFirstWithNamesThatMayHaveSpaces() {
        val p = com.jetsetslow.omniterm.data.RemoteParsers
        val sessions = checkNotNull(p.parseTmuxSessions("1700000100 0 3 main\r\n1700000000 2 1 two words\r\n\r\n"))
        assertEquals(listOf("two words", "main"), sessions.map { it.name })
        assertEquals(2, sessions[0].attachedClients)
        assertEquals(3, sessions[1].windows)
        assertEquals(1_700_000_100_000L, sessions[1].createdAtMs)
        assertEquals(emptyList<Any>(), p.parseTmuxSessions(""))
        assertEquals(null, p.parseTmuxSessions(com.jetsetslow.omniterm.data.RemoteCommands.TMUX_MISSING_MARKER + "\n"))
    }

    /**
     * The keepalive session is hidden from every list the user picks from, but a server whose
     * only session is the keepalive is still alive — the raw liveness check must count it.
     */
    @Test
    fun tmuxKeepaliveIsHiddenFromListingsButCountsAsAlive() {
        val p = com.jetsetslow.omniterm.data.RemoteParsers
        val keepaliveLine = "1700000200 0 1 ${com.jetsetslow.omniterm.data.RemoteCommands.TMUX_KEEPALIVE_SESSION}\n"
        val sessions = checkNotNull(p.parseTmuxSessions(keepaliveLine + "1700000100 0 1 main\n"))
        assertEquals(listOf("main"), sessions.map { it.name })
        assertEquals(emptyList<Any>(), p.parseTmuxSessions(keepaliveLine))
        assertTrue("keepalive alone still proves a live server", p.hasAnyTmuxSession(keepaliveLine))
        assertTrue(p.hasAnyTmuxSession("1700000100 0 1 main\n"))
        assertFalse(p.hasAnyTmuxSession(""))
        assertFalse(p.hasAnyTmuxSession(com.jetsetslow.omniterm.data.RemoteCommands.TMUX_MISSING_MARKER + "\n"))
    }

    /**
     * Over a side channel a Mac's shell PATH is /usr/bin:/bin:/usr/sbin:/sbin, without Homebrew's
     * directory, so every tmux command must look there itself.
     */
    @Test
    fun everyTmuxCommandFindsHomebrewTmuxOnAMac() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        val commands = listOf(
            c.TMUX_CHECK, c.tmuxInstallCommand(),
            c.tmuxCreateAttachCommand("x"), c.tmuxControlCreateAttachCommand("x"),
            c.tmuxAttachCommand("x"), c.tmuxControlAttachCommand("x"),
            c.tmuxActivePaneQuery("x"), c.tmuxCursorQuery("x"), c.tmuxAlternateOnQuery("x"),
            c.tmuxPaneCursorQuery("%1"), c.tmuxCaptureScreenCommand("x"), c.tmuxCaptureScreenIfNoTuiCommand("x"),
            c.tmuxCapturePaneScreenCommand("%1"), c.tmuxHasSessionCommand("x"), c.tmuxKillCommand("x"),
            c.tmuxPaneDeadQuery("x"),
            c.tmuxRenameSessionCommand("x", "y"), c.tmuxCreateSessionCommand("x"),
            c.tmuxClearHistoryCommand("x"), c.tmuxCaptureHistoryCommand("x", 5_000), c.tmuxExitCopyModeCommand("x"),
        )
        commands.forEach { assertTrue("no Homebrew PATH in: $it", it.startsWith(c.TMUX_PATH)) }
        assertTrue(c.TMUX_PATH.contains("/opt/homebrew/bin") && c.TMUX_PATH.contains("/usr/local/bin"))
        assertTrue("a Mac without another package manager installs with Homebrew", c.tmuxInstallCommand().contains("brew install tmux"))
    }

    @Test
    fun shellQuoteNeutralisesSpecialCharacters() {
        val q = com.jetsetslow.omniterm.data.RemoteCommands::shellQuote
        // Plain text is wrapped in single quotes.
        assertEquals("'file.txt'", q.invoke("file.txt"))
        // Spaces survive intact inside the quotes (one argument, not split).
        assertEquals("'my file'", q.invoke("my file"))
        // A single quote is closed, escaped, and reopened: ' -> '\'' .
        assertEquals("'it'\\''s'", q.invoke("it's"))
        // Shell metacharacters are inert inside single quotes — no expansion, no command execution.
        assertEquals("'\$(rm -rf /)'", q.invoke("\$(rm -rf /)"))
        assertEquals("'`whoami`'", q.invoke("`whoami`"))
        assertEquals("'a;b|c&d'", q.invoke("a;b|c&d"))
        // Newlines stay literal (a path with a newline is still a single argument).
        assertEquals("'line1\nline2'", q.invoke("line1\nline2"))
        // Unicode passes through untouched.
        assertEquals("'café_日本'", q.invoke("café_日本"))
    }

    @Test
    fun parsesOpenRcServices() {
        val svcs = RemoteParsers.parseServices("---OPENRC---\n  sshd  [  started  ]\n  cron  [  crashed  ]\n* runlevel headers do not match\n")
        assertEquals(listOf("sshd", "cron"), svcs.map { it.name })
        assertEquals("running", svcs[0].status)
        assertEquals("failed", svcs[1].status)
    }

    @Test
    fun mdArrayProblemsReadBracketedMemberState() {
        val problems = com.jetsetslow.omniterm.data.HostChecks.mdArrayProblems(
            listOf("md0 : active raid1 sda[0] sdb[1]", "      [2/2] [U_]"))
        assertEquals(listOf("md0 (degraded)"), problems)
    }

    @Test
    fun proxmoxAcceptsBracketedIpv6Host() {
        val base = com.jetsetslow.omniterm.data.ProxmoxServerEntity(
            name = "pve", host = "[2001:db8::1]", tokenId = "root@pam!phone", tokenSecret = "secret")
        assertNull(com.jetsetslow.omniterm.data.Proxmox.problem(base))
        assertNull(com.jetsetslow.omniterm.data.Proxmox.problem(base.copy(host = "2001:db8::1")))
    }

    @Test
    fun parsesRfc3164Journal() {
        val logs = RemoteParsers.parseJournal("May 30 10:41:22 myhost sshd[123]: Accepted publickey for deploy")
        assertEquals(1, logs.size)
        assertEquals("10:41:22", logs[0].time)
        assertEquals("sshd", logs[0].source)
        assertContainsMsg(logs[0].message, "Accepted publickey")
    }

    @Test
    fun parsesLogreadCtimeJournal() {
        val logs = RemoteParsers.parseJournal("Wed May 30 10:41:22 2026 daemon.err nginx[9]: connect() failed (111: refused)")
        assertEquals(1, logs.size)
        assertEquals("10:41:22", logs[0].time)
        assertEquals("nginx", logs[0].source)
        assertEquals("ERROR", logs[0].level)
    }

    @Test
    fun parsesWindowsTwoTokenJournal() {
        val logs = RemoteParsers.parseJournal("2026-05-30T10:41:22.0000000+01:00 Microsoft-Windows-DNS-Client: Something failed")
        assertEquals(1, logs.size)
        assertEquals("10:41:22", logs[0].time)
        assertEquals("Microsoft-Windows-DNS-Client", logs[0].source)
        assertContainsMsg(logs[0].message, "Something failed")
    }

    private fun assertContainsMsg(message: String, needle: String) =
        assertTrue("expected '$needle' in '$message'", message.contains(needle))

    @Test
    fun bsdLoadavgWithDotsDoesNotThrow() {
        val out = """
            @OS
            FreeBSD
            @CPU
            CPU:  5.0% user,  5.0% sys, 90.0% idle
            @SYSMEM
            phys 8000000000
            pagesize 4096
            free 100000
            inactive 0
            cache 0
            @DISKS
            /dev/gpt/root 100000000 50000000 50000000 50% /
            @LOADAVG
            { .. 1.50 2.50 3.50 }
            @BOOT
            { sec = 1000, usec = 0 }
            @NOW
            2000
            @NETSTAT
            Name Mtu Network Address Ipkts Ierrs Idrop Ibytes Opkts Oerrs Obytes
            em0 1500 eth0 aa:bb:cc:dd:ee:ff 10 0 0 777000 20 0 888000
            @TCP
            3
            @PROC
            42
        """.trimIndent()
        val m = RemoteParsers.parseMetrics(out)
        assertEquals(1.5f, m.load1, 0.001f)
        assertEquals(2.5f, m.load5, 0.001f)
        assertEquals(3.5f, m.load15, 0.001f)
        // FreeBSD's Idrop column puts Ibytes at 7 and Obytes at 10.
        assertEquals(777000L, m.netInterfaces.single().rxBytes)
        assertEquals(888000L, m.netInterfaces.single().txBytes)
    }

    @Test
    fun darwinNetstatReadsBytesFromHeaderRow() {
        val out = """
            @OS
            Darwin
            @CPU
            CPU usage: 20% user, 10% sys, 70% idle
            @MEMSIZE
            8000000000
            @VMSTAT
            Mach Virtual Memory Statistics: (page size of 4096 bytes)
            Pages free:                              100000.
            Pages inactive:                            0.
            Pages speculative:                         0.
            @DISKS
            /dev/disk3s1 100000000 50000000 50000000 50% /
            @LOADAVG
            { 1.00 2.00 3.00 }
            @BOOT
            { sec = 1000, usec = 0 }
            @NOW
            2000
            @NETSTAT
            Name Mtu Network Address Ipkts Ierrs Ibytes Opkts Oerrs Obytes Coll
            en0 1500 <Link#6> aa:bb:cc:dd:ee:ff 111 2 123456 222 3 654321 4
            @TCP
            5
            @PROC
            42
        """.trimIndent()
        val m = RemoteParsers.parseMetrics(out)
        // macOS omits Idrop: Ibytes is column 6 and Obytes column 9, not the FreeBSD 7 and 10
        // (which would read Opkts 222 and Coll 4 here).
        assertEquals(123456L, m.netInterfaces.single().rxBytes)
        assertEquals(654321L, m.netInterfaces.single().txBytes)
    }

    @Test
    fun windowsCpuAcceptsCommaDecimal() {
        val out = """
            @OS
            Windows
            @WINCPU
            12,5
            @WINMEM
            8000000000 6000000000
            @WINDISK
            C: 100000000000 40000000000
            @WINUP
            3600
            @WINPROC
            123
        """.trimIndent()
        val m = RemoteParsers.parseMetrics(out)
        assertEquals(12.5f, m.cpuPercent, 0.001f)
        assertTrue(RemoteParsers.hasReliableHealthMetrics(out))
    }

    @Test
    fun remoteCommandsGateSystemdBoundFallbacksAndLocaliseProbes() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        // timeout, then gtimeout, then a perl alarm: a wedged command is bounded on every host.
        assertTrue(c.OT_HELPER.contains("command -v gtimeout"))
        assertTrue(c.OT_HELPER.contains("perl -e 'alarm shift; exec @ARGV'"))
        // systemctl only where systemd is PID 1; an OpenRC host with the binary falls through.
        assertTrue(c.SERVICES.contains("[ -d /run/systemd/system ] && command -v systemctl"))
        assertTrue(c.serviceAction("nginx", "restart", "", "Linux").contains("[ -d /run/systemd/system ] && command -v systemctl"))
        // ps/top in C locale so decimal separators parse on localized hosts.
        assertTrue(c.PROCESSES.contains("LANG=C ps -eo"))
        assertTrue(c.PROCESSES_BSD.contains("LANG=C ps -axo"))
        assertTrue(c.METRICS_BSD.contains("LANG=C top"))
        assertTrue(c.METRICS_DARWIN.contains("LANG=C top"))
        // BSD/macOS df bounded too, and the ps header is not counted as a process.
        assertTrue(c.METRICS_BSD.contains("ot 5 df \"\$1\""))
        assertTrue(c.METRICS_DARWIN.contains("ot 5 df \"\$1\""))
        assertTrue(c.METRICS_BSD.contains("ps -ax 2>/dev/null | tail -n +2 | wc -l"))
        assertTrue(c.METRICS_DARWIN.contains("ps -ax 2>/dev/null | tail -n +2 | wc -l"))
        // The ss count is tested, so the /proc fallback can actually run.
        assertTrue(c.METRICS.contains("[ \"\$c\" -gt 0 ]"))
        assertTrue(c.METRICS.contains("/proc/net/tcp /proc/net/tcp6"))
        // No runtime: prune says so and fails instead of an empty success.
        for (prune in listOf(c.dockerPruneImages(), c.dockerPruneVolumes(), c.dockerPruneNetworks())) {
            assertTrue(prune, prune.contains(c.NO_CONTAINER_RUNTIME))
            assertTrue(prune, prune.contains("exit 1"))
            assertTrue(prune, prune.contains("found=0"))
        }
        assertTrue(c.dockerPruneImages().contains("docker image prune -a -f"))
        assertTrue(c.dockerPruneVolumes().contains("docker volume prune -a -f"))
        assertTrue(c.dockerPruneNetworks().contains("docker network prune -f"))
    }

    @Test
    fun framedTmuxShowBufferRoundTripsPayloadAndRefusesUnframed() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        fun framed(payload: String) = "${c.TMUX_BUFFER_BEGIN_MARKER}\n$payload\n${c.TMUX_BUFFER_END_MARKER}\n"
        // Ordinary payload, including its own leading/trailing newlines, survives byte-exact.
        assertEquals("hello\n", RemoteParsers.parseTmuxShowBuffer(framed("hello\n")))
        assertEquals("\nhello", RemoteParsers.parseTmuxShowBuffer(framed("\nhello")))
        assertEquals("", RemoteParsers.parseTmuxShowBuffer(framed("")))
        // A payload containing the end marker text is not cut short (last marker wins).
        assertEquals("a${c.TMUX_BUFFER_END_MARKER}b", RemoteParsers.parseTmuxShowBuffer(framed("a${c.TMUX_BUFFER_END_MARKER}b")))
        // Unframed output — a failure, or a reply truncated from the front — is refused, not empty.
        assertEquals(null, RemoteParsers.parseTmuxShowBuffer(""))
        assertEquals(null, RemoteParsers.parseTmuxShowBuffer("SSH Error: command failed (1): no buffer"))
        assertEquals(null, RemoteParsers.parseTmuxShowBuffer("payload\n${c.TMUX_BUFFER_END_MARKER}\n"))
        // The command caps at one byte past the caller's limit and targets no pane (show-buffer
        // has no -t); the session name is still the exact-session gate.
        val show = c.tmuxShowBufferCommand("omniterm-1")
        assertTrue(show, show.contains("tmux show-buffer"))
        assertTrue(show, show.contains("head -c 900001"))
        assertFalse(show, show.contains("show-buffer -t"))
        assertTrue(show, show.contains("omniterm-1"))
    }

    @Test
    fun framedHostClipboardDistinguishesNoToolFromEmptyClipboard() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        fun framed(payload: String) = "${c.HOST_CLIPBOARD_BEGIN_MARKER}\n$payload\n${c.HOST_CLIPBOARD_END_MARKER}\n"
        val none = "${c.HOST_CLIPBOARD_BEGIN_MARKER}\n${c.HOST_CLIPBOARD_NONE_MARKER}\n"
        assertEquals(RemoteParsers.HostClipboardRead(true, "clip text"), RemoteParsers.parseHostClipboard(framed("clip text")))
        // A working tool with an empty clipboard is available-but-empty, a valid honest result.
        assertEquals(RemoteParsers.HostClipboardRead(true, ""), RemoteParsers.parseHostClipboard(framed("")))
        // Every tool missing/failing is unavailable — never confused with empty above.
        assertEquals(RemoteParsers.HostClipboardRead(false, ""), RemoteParsers.parseHostClipboard(none))
        assertEquals(RemoteParsers.HostClipboardRead(false, ""), RemoteParsers.parseHostClipboard(""))
        // Fallback order in the one chain: wl-paste, xclip, xsel, pbpaste; capped output.
        val chain = c.hostClipboardReadCommand()
        val order = listOf("wl-paste --no-newline", "xclip -selection clipboard -o", "xsel --clipboard --output", "pbpaste")
        val positions = order.map { chain.indexOf(it) }
        assertTrue(chain, positions.all { it >= 0 } && positions.zipWithNext().all { (a, b) -> a < b })
        assertTrue(chain, chain.contains("head -c 900001"))
        assertTrue(chain, chain.contains(c.HOST_CLIPBOARD_NONE_MARKER))
    }

    @Test
    fun tmuxBufferWriteCommandsKeepTextOutOfTheCommandString() {
        val c = com.jetsetslow.omniterm.data.RemoteCommands
        // Stdin form: the command is only the loader (gated on the exact session); the text is
        // the exec channel's stdin, supplied by the caller, so it cannot appear here.
        val stdin = c.tmuxSetBufferCommand("omniterm-1")
        assertTrue(stdin, stdin.contains("tmux load-buffer -"))
        assertTrue(stdin, stdin.contains("omniterm-1"))
        assertTrue(c.tmuxSetBufferCommand().endsWith("tmux load-buffer -"))
        // Base64 fallback: only the encoded text rides in the command, quoted, through base64 -d.
        val b64 = java.util.Base64.getEncoder().encodeToString("héllo\n".toByteArray(Charsets.UTF_8))
        val fallback = c.tmuxSetBufferFromBase64Command(b64, "omniterm-1")
        assertTrue(fallback, fallback.contains("printf %s '$b64' | base64 -d | tmux load-buffer -"))
        assertFalse(fallback, fallback.contains("héllo"))
        // The named-buffer load and paste are exact-session gated; the paste deletes
        // its buffer, targets the session's active pane exactly, and neither swallows
        // errors (user actions).
        val load = c.tmuxLoadNamedBufferCommand("omniterm-1", "omniterm-paste-x")
        assertTrue(load, load.contains("grep -qxF -- 'omniterm-1'"))
        assertTrue(load, load.contains("tmux load-buffer -b omniterm-paste-x -"))
        val paste = c.tmuxPasteNamedBufferCommand("omniterm-1", "omniterm-paste-x")
        assertTrue(paste, paste.contains("grep -qxF -- 'omniterm-1'"))
        assertTrue(paste, paste.contains("tmux paste-buffer -d -p -b omniterm-paste-x -t '=omniterm-1:'"))
        assertFalse(paste, paste.contains("|| true"))
    }

    /** The touch-scroll query's answer: TUI on the pane, and a nested multiplexer as its program. */
    @Test
    fun paneAltStateReadsTheTuiFlagAndANestedMultiplexer() {
        val parse = com.jetsetslow.omniterm.data.PaneAltState::parse
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(true, true), parse("1 screen\n"))
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(true, true), parse("1 SCREEN"))
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(true, true), parse("1 tmux: client"))
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(false, true), parse("0 zellij"))
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(true, false), parse("1 vim"))
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(false, false), parse("0 bash"))
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(true, false), parse("1"))
        assertEquals(com.jetsetslow.omniterm.data.PaneAltState(false, false), parse(null))
    }
}

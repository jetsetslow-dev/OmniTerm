package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.HostTool
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.SimDockerNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Every generated remote command must be valid POSIX `sh`.
 *
 * These strings are assembled by concatenation, so an edit can easily leave a shell construct
 * unbalanced — an `else`/`fi` bolted onto what was actually an `&&` chain, an unclosed quote, a
 * missing `done`. The Kotlin compiler cannot see any of that: it is a syntactically fine Kotlin
 * string that happens to be broken shell.
 *
 * The failure mode is severe and silent. `sh` aborts the whole script at the syntax error, so a
 * single bad section takes out *every* section after it: the metrics probe returns nothing, the host
 * reports no memory or disk at all, and alerts that depend on those values simply never fire. That
 * exact bug shipped into a device run and cost a full emulator cycle to find, when `sh -n` would
 * have caught it in milliseconds.
 *
 * `sh -n` parses without executing, so this is safe to run anywhere and touches no remote host.
 */
class RemoteCommandShellSyntaxTest {

    private val shell: File? = TestShell.sh ?: TestShell.find("dash")

    private fun assertParses(label: String, script: String) {
        val sh = shell ?: return
        val error = TestShell.syntaxError(script, sh)
        check(error == null) { "$label is not valid POSIX sh (sh -n):\n${error?.trim()}\n\n--- script ---\n$script" }
    }

    @Test
    fun everyGeneratedRemoteCommandIsValidPosixShell() {
        assumeTrue("POSIX sh is required to parse the generated commands", shell != null)

        val commands = linkedMapOf(
            "METRICS" to RemoteCommands.METRICS,
            "DOCKER_PS" to RemoteCommands.DOCKER_PS,
            "DOCKER_RUNTIMES" to RemoteCommands.DOCKER_RUNTIMES,
            "DOCKER_RESTARTS" to RemoteCommands.DOCKER_RESTARTS,
            "DOCKER_IMAGES" to RemoteCommands.DOCKER_IMAGES,
            "DOCKER_VOLUMES" to RemoteCommands.DOCKER_VOLUMES,
            "DOCKER_NETWORKS" to RemoteCommands.DOCKER_NETWORKS,
            "dockerNetworkInspect" to RemoteCommands.dockerNetworkInspect(
                listOf(
                    SimDockerNetwork(id = "abc123456789", name = "bridge", driver = "bridge", runtime = "docker"),
                    SimDockerNetwork(id = "def123456789", name = "it's a name", driver = "bridge", runtime = "podman"),
                ),
            ),
            "SERVICES" to RemoteCommands.SERVICES,
            "SERVICES_BSD" to RemoteCommands.SERVICES_BSD,
            "SERVICES_DARWIN" to RemoteCommands.SERVICES_DARWIN,
            "serviceAction(FreeBSD)" to RemoteCommands.serviceAction("sshd", "enable", "", "FreeBSD"),
            "serviceAction(Darwin)" to RemoteCommands.serviceAction("com.example.web", "stop", "", "Darwin"),
            "reboot(FreeBSD)" to RemoteCommands.reboot("", "FreeBSD"),
            "powerOff(FreeBSD)" to RemoteCommands.powerOff("", "FreeBSD"),
            "powerOff(Darwin)" to RemoteCommands.powerOff("", "Darwin"),
            "PROCESSES" to RemoteCommands.PROCESSES,
            "OS_PROBE" to RemoteCommands.OS_PROBE,
            "broadcastTmuxStart" to RemoteCommands.broadcastTmuxStart("run1"),
            "broadcastTmuxRunner" to RemoteCommands.broadcastTmuxRunner("run1", "echo 'hi' \"there\""),
            "broadcastTmuxFollow" to RemoteCommands.broadcastTmuxFollow("run1"),
            "broadcastTmuxCleanup" to RemoteCommands.broadcastTmuxCleanup("run1"),
            "broadcastTmuxStop" to RemoteCommands.broadcastTmuxStop("run1"),
            "TMUX_CHECK" to RemoteCommands.TMUX_CHECK,
            "CRON_READ_COMMAND" to RemoteCommands.CRON_READ_COMMAND,
            "journal(Linux)" to RemoteCommands.journal(200, "Linux"),
            "dockerPruneImages" to RemoteCommands.dockerPruneImages(),
            "dockerPruneVolumes" to RemoteCommands.dockerPruneVolumes(),
            "dockerPruneNetworks" to RemoteCommands.dockerPruneNetworks(),
            "tmuxHasSessionCommand" to RemoteCommands.tmuxHasSessionCommand("omniterm-1"),
            "tmuxCaptureHistoryCommand" to RemoteCommands.tmuxCaptureHistoryCommand("omniterm-1", 5_000),
            "tmuxInstallCommand" to RemoteCommands.tmuxInstallCommand(),
            "tmuxKillCommand" to RemoteCommands.tmuxKillCommand("0"),
            "tmuxRenameSessionCommand" to RemoteCommands.tmuxRenameSessionCommand("main", "job1"),
            "tmuxCreateSessionCommand" to RemoteCommands.tmuxCreateSessionCommand("work", 5_000),
            "tmuxCreateAttachCommand" to RemoteCommands.tmuxCreateAttachCommand("work", 5_000),
            "tmuxControlCreateAttachCommand" to RemoteCommands.tmuxControlCreateAttachCommand("work", 5_000),
            "tmuxAttachCommand" to RemoteCommands.tmuxAttachCommand("work", 5_000),
            "tmuxControlAttachCommand" to RemoteCommands.tmuxControlAttachCommand("work", 5_000),
            "tmuxShowBufferCommand" to RemoteCommands.tmuxShowBufferCommand("omniterm-1"),
            "tmuxLoadNamedBufferCommand" to RemoteCommands.tmuxLoadNamedBufferCommand("omniterm-1", "omniterm-paste-x"),
            "tmuxPasteNamedBufferCommand" to RemoteCommands.tmuxPasteNamedBufferCommand("omniterm-1", "omniterm-paste-x"),
            "tmuxSetBufferCommand" to RemoteCommands.tmuxSetBufferCommand(),
            "tmuxSetBufferCommand(name)" to RemoteCommands.tmuxSetBufferCommand("omniterm-1"),
            "tmuxSetBufferFromBase64Command" to RemoteCommands.tmuxSetBufferFromBase64Command("aMOpbGxvCg==", "omniterm-1"),
            "hostClipboardReadCommand" to RemoteCommands.hostClipboardReadCommand(),
            "tmuxAttachCommand(adopted)" to RemoteCommands.tmuxAttachCommand("main", adopted = true),
            "TMUX_LIST_SESSIONS" to RemoteCommands.TMUX_LIST_SESSIONS,
            "staleAnsibleRunDirs(space in path)" to RemoteCommands.staleAnsibleRunDirs("/home/o'clock/.omniterm-ansible"),
        )

        HostTool.entries.forEach { tool ->
            commands["installCommand(${tool.name})"] = tool.installCommand(withSudoPassword = true)
            commands["installCommand(${tool.name}, no password)"] = tool.installCommand(withSudoPassword = false)
            commands["checkCommand(${tool.name})"] = tool.checkCommand()
        }

        commands.forEach { (label, script) -> assertParses(label, script) }
    }

    /**
     * The bound helper must be *defined* in every command that calls `ot`.
     *
     * A command that uses `ot` without [RemoteCommands.OT_HELPER] parses fine — `ot 5 df` is a valid
     * command invocation — and then fails at runtime with "ot: not found", losing that section on
     * every host. `sh -n` cannot catch it, so it is checked explicitly.
     */
    @Test
    fun everyCommandThatCallsOtAlsoDefinesIt() {
        val usesOt = Regex("""\bot \d+ """)
        val commands = mapOf(
            "METRICS" to RemoteCommands.METRICS,
            "DOCKER_PS" to RemoteCommands.DOCKER_PS,
            "DOCKER_RUNTIMES" to RemoteCommands.DOCKER_RUNTIMES,
            "DOCKER_RESTARTS" to RemoteCommands.DOCKER_RESTARTS,
            "DOCKER_IMAGES" to RemoteCommands.DOCKER_IMAGES,
            "DOCKER_VOLUMES" to RemoteCommands.DOCKER_VOLUMES,
            "DOCKER_NETWORKS" to RemoteCommands.DOCKER_NETWORKS,
            "dockerNetworkInspect" to RemoteCommands.dockerNetworkInspect(
                listOf(SimDockerNetwork(id = "abc123456789", name = "bridge", driver = "bridge", runtime = "docker")),
            ),
            "SERVICES" to RemoteCommands.SERVICES,
            "SERVICES_BSD" to RemoteCommands.SERVICES_BSD,
            "SERVICES_DARWIN" to RemoteCommands.SERVICES_DARWIN,
            "PROCESSES" to RemoteCommands.PROCESSES,
            "host checks" to HostChecks.PROBE,
            "image updates" to ImageUpdates.LIST,
            "journal(Linux)" to RemoteCommands.journal(200, "Linux"),
            "dockerPruneImages" to RemoteCommands.dockerPruneImages(),
            "dockerPruneVolumes" to RemoteCommands.dockerPruneVolumes(),
            "dockerPruneNetworks" to RemoteCommands.dockerPruneNetworks(),
        )
        commands.forEach { (label, script) ->
            if (usesOt.containsMatchIn(script)) {
                check(script.contains("ot(){")) { "$label calls `ot` but never defines it (missing OT_HELPER)" }
            }
        }
    }

    /**
     * Every tool install must bound every package-manager step through its own `pm` helper.
     *
     * Same class of trap as [everyCommandThatCallsOtAlsoDefinesIt]: `pm 600 apt-get install` parses
     * happily and then dies with "pm: not found", turning a bounded install back into the unbounded
     * one this guards against. Unbounded is the real regression -- an apt lock held by
     * unattended-upgrades hangs until the transport cuts the stream half an hour later, and the user
     * is told only "command timed out", with no hint that a lock was the cause.
     */
    @Test
    fun everyToolInstallBoundsEachPackageManagerStep() {
        HostTool.entries.forEach { tool ->
            val script = tool.installCommand()
            check(script.contains("pm(){")) { "${tool.name}'s install calls `pm` but never defines it" }
            val all = Regex("(pm \\d+ )?(apt-get update|apt-get install|dnf install|yum install|pacman -Sy|apk add|zypper install|pkg install|brew install)")
                .findAll(script).toList()
            check(all.isNotEmpty()) { "${tool.name}'s install runs no package manager:\n$script" }
            all.forEach { match ->
                check(match.groupValues[1].isNotEmpty()) {
                    "${tool.name}: `" + match.groupValues[2] + "` is not wrapped in a `pm <seconds>` bound:\n" + script
                }
            }
            check(script.contains("set -- sudo \"\$SUDO\" -p '' \"\$@\"")) { "${tool.name}'s `pm` does not elevate:\n$script" }
        }
    }

    /**
     * The host-clipboard chain executed, not just parsed: stub tools on PATH prove the first
     * success wins (a failing `wl-paste` falls through to `xclip`), an empty success is an
     * available empty clipboard, and every tool failing frames the none marker — never empty.
     */
    @Test
    fun hostClipboardChainFallsThroughToTheFirstWorkingTool() {
        val sh = TestShell.sh ?: return assumeTrue("POSIX sh is required", false)
        assumeTrue("head is required to run the chain", TestShell.find("head") != null)
        val dir = Files.createTempDirectory("omniterm-clip-stubs").toFile()
        try {
            fun stub(name: String, body: String) {
                val file = File(dir, name)
                file.writeText("#!/bin/sh\n$body\n")
                check(file.setExecutable(true)) { "could not make stub $name executable" }
            }
            val env = mapOf("PATH" to "${dir.absolutePath}:/usr/bin:/bin:/usr/local/bin")
            fun runChain(): RemoteParsers.HostClipboardRead {
                val result = TestShell.run(RemoteCommands.hostClipboardReadCommand(), env = env, shell = sh)
                assertEquals(result.output, 0, result.exit)
                return RemoteParsers.parseHostClipboard(result.output)
            }

            // wl-paste fails (no Wayland), xclip answers: xclip's text wins, xsel/pbpaste unused.
            stub("wl-paste", "exit 1")
            stub("xclip", "printf %s from-xclip")
            stub("xsel", "printf %s wrong-xsel; exit 1")
            stub("pbpaste", "printf %s wrong-pbpaste")
            assertEquals(RemoteParsers.HostClipboardRead(true, "from-xclip"), runChain())

            // wl-paste answers empty: a valid empty clipboard, and later tools are not consulted.
            stub("wl-paste", "exit 0")
            assertEquals(RemoteParsers.HostClipboardRead(true, ""), runChain())

            // Every tool fails: unavailable, told apart from the empty clipboard above.
            stub("wl-paste", "exit 1")
            stub("xclip", "exit 1")
            stub("xsel", "exit 1")
            stub("pbpaste", "exit 1")
            assertEquals(RemoteParsers.HostClipboardRead(false, ""), runChain())
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Both set-buffer forms executed against a throwaway tmux server on a socket in a temporary
     * folder: the stdin form the ViewModel uses, and the base64 fallback. Skipped where tmux is
     * not installed. Every tmux call, the closing kill-server included, goes to that socket only.
     */
    @Test
    fun tmuxSetBufferFormsLoadTheBuffer() {
        val sh = TestShell.sh ?: return assumeTrue("POSIX sh is required", false)
        val tmux = TestShell.find("tmux") ?: return assumeTrue("tmux is required", false)
        assumeTrue(tmux.canExecute())
        val dir = Files.createTempDirectory("omniterm-tmux").toFile()
        val socket = File(dir, "sock")
        try {
            fun run(script: String, stdin: String = ""): TestShell.Result =
                TestShell.run(script, stdin = stdin, shell = sh, tmuxSocket = socket)

            // A plain sh in the pane: not this machine's login shell, its rc files or its prompt.
            assertEquals(0, run("tmux new-session -d -s clipprobe sh").exit)
            val text = "héllo tmux\nsecond line"
            assertEquals(0, run(RemoteCommands.tmuxSetBufferCommand("clipprobe"), stdin = text).exit)
            var shown = run(RemoteCommands.tmuxShowBufferCommand("clipprobe"))
            assertEquals(text, RemoteParsers.parseTmuxShowBuffer(shown.output))

            val b64 = java.util.Base64.getEncoder().encodeToString("via base64".toByteArray(Charsets.UTF_8))
            assertEquals(0, run(RemoteCommands.tmuxSetBufferFromBase64Command(b64, "clipprobe")).exit)
            shown = run(RemoteCommands.tmuxShowBufferCommand("clipprobe"))
            assertEquals("via base64", RemoteParsers.parseTmuxShowBuffer(shown.output))

            // The fetched text goes into a private named buffer and is pasted from it:
            // changing the default buffer in between cannot alter what lands in the pane.
            val fetched = checkNotNull(RemoteParsers.parseTmuxShowBuffer(shown.output))
            assertEquals(
                0,
                run(RemoteCommands.tmuxLoadNamedBufferCommand("clipprobe", "omniterm-paste-probe"), stdin = fetched).exit,
            )
            assertEquals(0, run(RemoteCommands.tmuxSetBufferCommand("clipprobe"), stdin = "changed default").exit)
            assertEquals(
                0,
                run(RemoteCommands.tmuxPasteNamedBufferCommand("clipprobe", "omniterm-paste-probe")).exit,
            )
            // The pane echoes the paste on its own time, so read the screen until it shows,
            // bounded; -J joins a line the pane wrapped, which split the text after a long prompt.
            val deadline = System.nanoTime() + 5_000L * 1_000_000
            var screen = run("tmux capture-pane -p -J -t clipprobe:").output
            while (!screen.contains("via base64") && System.nanoTime() < deadline) {
                Thread.sleep(20)
                screen = run("tmux capture-pane -p -J -t clipprobe:").output
            }
            assertTrue(screen, screen.contains("via base64"))
            assertFalse(screen, screen.contains("changed default"))
        } finally {
            runCatching { TestShell.run("tmux kill-server", shell = sh, tmuxSocket = socket) }
            dir.deleteRecursively()
        }
    }

    private fun awaitTmux(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        fail("timed out waiting for: $description")
    }

    /** Skips unless the test socket's real tmux is >= 3.2, the first with `remain-on-exit failed`. */
    private fun assumeTmuxAcceptsFailed(versionOutput: String) {
        val version = versionOutput.trim()
        val parts = Regex("""(\d+)\.(\d+)""").find(version)
        assumeTrue("tmux >= 3.2 required, was $version", parts != null &&
            (parts.groupValues[1].toInt() > 3 ||
                (parts.groupValues[1].toInt() == 3 && parts.groupValues[2].toInt() >= 2)))
    }

    /**
     * U1-1 against a real tmux on a throwaway socket: the generated create command must set
     * `remain-on-exit failed` (tmux >= 3.2), so a clean `exit` ends the session while a
     * non-zero exit leaves a dead pane reporting its status.
     */
    @Test
    fun tmuxRemainOnExitFailedEndsCleanExitButKeepsCrashedPane() {
        val sh = TestShell.sh ?: return assumeTrue("POSIX sh is required", false)
        val tmux = TestShell.find("tmux") ?: return assumeTrue("tmux is required", false)
        assumeTrue(tmux.canExecute())
        val dir = Files.createTempDirectory("omniterm-tmux-remain").toFile()
        val socket = File(dir, "sock")
        try {
            fun run(script: String): TestShell.Result =
                TestShell.run(script, shell = sh, tmuxSocket = socket)

            assumeTmuxAcceptsFailed(run("tmux -V").output)

            fun sessionNames(): List<String> =
                run("tmux list-sessions -F '#{session_name}' 2>/dev/null").output.lines().map { it.trim() }

            val created = run(RemoteCommands.tmuxCreateSessionCommand("probeclean", 5_000))
            assertEquals(created.output, 0, created.exit)
            assertTrue(created.output, created.output.contains(RemoteCommands.TMUX_SESSION_CREATED_MARKER))
            assertEquals(
                "remain-on-exit value",
                "remain-on-exit failed",
                run("tmux show-window-options -t probeclean remain-on-exit").output.trim(),
            )
            assertEquals(0, run("tmux send-keys -t probeclean: exit Enter").exit)
            awaitTmux("clean exit ends probeclean") { "probeclean" !in sessionNames() }

            val crashed = run(RemoteCommands.tmuxCreateSessionCommand("probefail", 5_000))
            assertEquals(crashed.output, 0, crashed.exit)
            assertTrue(crashed.output, crashed.output.contains(RemoteCommands.TMUX_SESSION_CREATED_MARKER))
            assertEquals(0, run("tmux send-keys -t probefail: 'exit 3' Enter").exit)
            awaitTmux("exit 3 leaves probefail dead with status 3") {
                run("tmux display-message -p -t probefail: '#{pane_dead} #{pane_dead_status}'").output.trim() == "1 3"
            }
            assertTrue("probefail", "probefail" in sessionNames())
            assertEquals(
                "its only pane is dead: the session ended with 3",
                3,
                RemoteParsers.parseTmuxPaneDead(run(RemoteCommands.tmuxPaneDeadQuery("probefail")).output),
            )
        } finally {
            runCatching { TestShell.run("tmux kill-server", shell = sh, tmuxSocket = socket) }
            dir.deleteRecursively()
        }
    }

    /**
     * U1-1 against a real tmux on a throwaway socket: in a session the user split, the pane
     * that ends with `exit 3` is dead but the other still runs, so the session is not ended.
     * The query must read every pane, not only the active one (the dead new pane stays active).
     */
    @Test
    fun tmuxPaneDeadQueryIgnoresOneDeadPaneNextToALiveOne() {
        val sh = TestShell.sh ?: return assumeTrue("POSIX sh is required", false)
        val tmux = TestShell.find("tmux") ?: return assumeTrue("tmux is required", false)
        assumeTrue(tmux.canExecute())
        val dir = Files.createTempDirectory("omniterm-tmux-split").toFile()
        val socket = File(dir, "sock")
        try {
            fun run(script: String): TestShell.Result =
                TestShell.run(script, shell = sh, tmuxSocket = socket)

            assumeTmuxAcceptsFailed(run("tmux -V").output)
            val created = run(RemoteCommands.tmuxCreateSessionCommand("probesplit", 5_000))
            assertEquals(created.output, 0, created.exit)
            assertTrue(created.output, created.output.contains(RemoteCommands.TMUX_SESSION_CREATED_MARKER))
            val split = run("tmux split-window -t probesplit: -P -F '#{pane_id}'")
            assertEquals(split.output, 0, split.exit)
            val pane = split.output.trim()
            assertTrue("new pane id: $pane", pane.matches(Regex("%\\d+")))
            assertEquals(0, run("tmux send-keys -t '$pane' 'exit 3' Enter").exit)
            awaitTmux("the split pane $pane dies with status 3") {
                run("tmux display-message -p -t '$pane' '#{pane_dead} #{pane_dead_status}'").output.trim() == "1 3"
            }

            val reply = run(RemoteCommands.tmuxPaneDeadQuery("probesplit")).output
            assertEquals("one dead pane next to a live one: $reply", null, RemoteParsers.parseTmuxPaneDead(reply))
        } finally {
            runCatching { TestShell.run("tmux kill-server", shell = sh, tmuxSocket = socket) }
            dir.deleteRecursively()
        }
    }

    /**
     * U1-3 against a real tmux on a throwaway socket: renaming `my session` while a different
     * session `mysession` exists must rename `my session` only. (A dot name cannot be used
     * here: tmux itself turns `.`/`:` into `_` when a session is created.)
     */
    @Test
    fun tmuxRenameCommandRenamesExactlyTheRawHostName() {
        val sh = TestShell.sh ?: return assumeTrue("POSIX sh is required", false)
        val tmux = TestShell.find("tmux") ?: return assumeTrue("tmux is required", false)
        assumeTrue(tmux.canExecute())
        val dir = Files.createTempDirectory("omniterm-tmux-rename").toFile()
        val socket = File(dir, "sock")
        try {
            fun run(script: String): TestShell.Result =
                TestShell.run(script, shell = sh, tmuxSocket = socket)

            assertEquals(0, run("tmux new-session -d -s 'my session'").exit)
            assertEquals(0, run("tmux new-session -d -s mysession").exit)
            assertTrue(
                run("tmux list-sessions -F '#{session_name}'").output,
                run("tmux list-sessions -F '#{session_name}'").output.lines().map { it.trim() }
                    .containsAll(listOf("my session", "mysession")),
            )

            val renamed = run(RemoteCommands.tmuxRenameSessionCommand("my session", "renamedjob"))
            assertEquals(renamed.output, 0, renamed.exit)
            val names = run("tmux list-sessions -F '#{session_name}'").output.lines()
                .map { it.trim() }.filter { it.isNotEmpty() }
            assertEquals("sessions after renaming 'my session': $names", setOf("mysession", "renamedjob"), names.toSet())
        } finally {
            runCatching { TestShell.run("tmux kill-server", shell = sh, tmuxSocket = socket) }
            dir.deleteRecursively()
        }
    }

    /**
     * U1-1 older-tmux fallback: a stub `tmux` that rejects `remain-on-exit failed` as tmux 3.1
     * does ("bad value", exit 1) and delegates everything else to the real tmux on the test
     * socket must leave `remain-on-exit off`, so even a failed exit ends the session instead of
     * stranding a dead pane. Like TestShell's guard, the stub refuses without a test socket.
     */
    @Test
    fun tmuxRemainOnExitFallsBackToOffWhenTmuxRejectsFailed() {
        val sh = TestShell.sh ?: return assumeTrue("POSIX sh is required", false)
        val tmux = TestShell.find("tmux") ?: return assumeTrue("tmux is required", false)
        assumeTrue(tmux.canExecute())
        val dir = Files.createTempDirectory("omniterm-tmux-remain-old").toFile()
        val socket = File(dir, "sock")
        val stubDir = File(dir, "stub").apply { mkdirs() }
        try {
            // Delegates to real tmux on the TestShell socket (its env var name, see TestShell).
            File(stubDir, "tmux").apply {
                writeText(
                    "#!/bin/sh\n" +
                        "if [ -z \"\${OMNITERM_TEST_TMUX_SOCKET:-}\" ]; then echo '${TestShell.TMUX_REFUSED}' >&2; exit 97; fi\n" +
                        "case \" \$* \" in *' remain-on-exit failed '*) echo 'bad value: failed' >&2; exit 1 ;; esac\n" +
                        "exec '${tmux.absolutePath}' -S \"\$OMNITERM_TEST_TMUX_SOCKET\" \"\$@\"\n",
                )
                setExecutable(true)
            }
            val env = mapOf("PATH" to "${stubDir.absolutePath}:/usr/bin:/bin:/usr/local/bin")
            fun run(script: String): TestShell.Result =
                TestShell.run(script, shell = sh, tmuxSocket = socket, env = env)

            val created = run(RemoteCommands.tmuxCreateSessionCommand("probeold", 5_000))
            assertEquals(created.output, 0, created.exit)
            assertTrue(created.output, created.output.contains(RemoteCommands.TMUX_SESSION_CREATED_MARKER))
            assertEquals(
                "remain-on-exit value",
                "remain-on-exit off",
                run("tmux show-window-options -t probeold remain-on-exit").output.trim(),
            )
            assertEquals(0, run("tmux send-keys -t probeold: 'exit 3' Enter").exit)
            awaitTmux("exit 3 ends probeold on the older-tmux fallback") {
                "probeold" !in run("tmux list-sessions -F '#{session_name}' 2>/dev/null").output.lines()
                    .map { it.trim() }
            }
        } finally {
            runCatching { TestShell.run("tmux kill-server", shell = sh, tmuxSocket = socket) }
            dir.deleteRecursively()
        }
    }

    /**
     * U1-1 under zsh, macOS's default login shell, which gets the bootstrap typed in as written:
     * zsh does not split an unquoted `$v` into words, so a version check built on `set -- $v`
     * fell to `off` on every zsh host. The create command run through zsh on a test socket must
     * set `remain-on-exit failed`. Skipped where zsh is not installed.
     */
    @Test
    fun tmuxRemainOnExitIsFailedUnderZsh() {
        val zsh = TestShell.find("zsh") ?: return assumeTrue("zsh is required", false)
        val tmux = TestShell.find("tmux") ?: return assumeTrue("tmux is required", false)
        assumeTrue(tmux.canExecute())
        val dir = Files.createTempDirectory("omniterm-tmux-remain-zsh").toFile()
        val socket = File(dir, "sock")
        try {
            fun run(script: String): TestShell.Result =
                TestShell.run(script, shell = zsh, tmuxSocket = socket)

            assumeTmuxAcceptsFailed(run("tmux -V").output)
            val created = run(RemoteCommands.tmuxCreateSessionCommand("probezsh", 5_000))
            assertEquals(created.output, 0, created.exit)
            assertTrue(created.output, created.output.contains(RemoteCommands.TMUX_SESSION_CREATED_MARKER))
            assertEquals(
                "remain-on-exit value under zsh",
                "remain-on-exit failed",
                run("tmux show-window-options -t probezsh remain-on-exit").output.trim(),
            )
        } finally {
            runCatching { TestShell.run("tmux kill-server", shell = zsh, tmuxSocket = socket) }
            dir.deleteRecursively()
        }
    }
}

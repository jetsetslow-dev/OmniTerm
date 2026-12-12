package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.HostTool
import com.jetsetslow.omniterm.data.RemoteCommands
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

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
            "SERVICES" to RemoteCommands.SERVICES,
            "SERVICES_BSD" to RemoteCommands.SERVICES_BSD,
            "SERVICES_DARWIN" to RemoteCommands.SERVICES_DARWIN,
            "serviceAction(FreeBSD)" to RemoteCommands.serviceAction("sshd", "enable", "", "FreeBSD"),
            "serviceAction(Darwin)" to RemoteCommands.serviceAction("com.example.web", "stop", "", "Darwin"),
            "reboot(FreeBSD)" to RemoteCommands.reboot("", "FreeBSD"),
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
            "tmuxAttachCommand(adopted)" to RemoteCommands.tmuxAttachCommand("main", adopted = true),
            "TMUX_LIST_SESSIONS" to RemoteCommands.TMUX_LIST_SESSIONS,
            "staleAnsibleRunDirs(space in path)" to RemoteCommands.staleAnsibleRunDirs("/home/o'clock/.omniterm-ansible"),
            "staleTerraformDirs(space in path)" to RemoteCommands.staleTerraformDirs("/home/o'clock/.omniterm-tf", listOf(7, 42)),
            "staleTerraformDirs(no live configs)" to RemoteCommands.staleTerraformDirs("/home/tester/.omniterm-tf", emptyList()),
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
            "SERVICES" to RemoteCommands.SERVICES,
            "SERVICES_BSD" to RemoteCommands.SERVICES_BSD,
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
}

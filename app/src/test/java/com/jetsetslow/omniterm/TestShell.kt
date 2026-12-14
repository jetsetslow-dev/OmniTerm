package com.jetsetslow.omniterm

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs scripts in this machine's POSIX `sh`, for tests of the shell code OmniTerm sends to hosts.
 * One copy for every such test: each used to start its own process, wait and read its output.
 */
internal object TestShell {
    /** This machine's `sh`, or null where there is none: tests then skip themselves. */
    val sh: File? = find("sh")

    /** The first of [names] found as a program in the usual places, or null. */
    fun find(vararg names: String): File? = names.asSequence()
        .flatMap { name -> listOf("/bin", "/usr/bin", "/usr/local/bin").asSequence().map { File(it, name) } }
        .firstOrNull { it.canExecute() }

    data class Result(val output: String, val exit: Int)

    /**
     * Runs [script] with `[shell] [flags] -c`, writing [stdin] to it. The environment is the test's
     * own plus [env], or only [env] when [clean]. Output and errors are merged. A script that does
     * not read its input still runs; one still running after [timeoutSeconds] is killed and fails
     * the test.
     *
     * The script never reaches this machine's own tmux server. `TMUX` and `TMUX_PANE` are always
     * removed (tmux follows `TMUX` ahead of `TMUX_TMPDIR`, so a run from inside a tmux pane used to
     * create sessions in the user's server, and one test's `kill-server` ended it), and the
     * `tmux` the script finds runs only on [tmuxSocket], an explicit `-S` socket the test owns.
     * Without one it refuses ([TMUX_REFUSED]).
     */
    fun run(
        script: String,
        stdin: String = "",
        env: Map<String, String> = emptyMap(),
        clean: Boolean = false,
        shell: File = requireNotNull(sh) { "no POSIX sh on this machine" },
        timeoutSeconds: Long = 30,
        flags: List<String> = emptyList(),
        tmuxSocket: File? = null,
    ): Result {
        val process = ProcessBuilder(listOf(shell.absolutePath) + flags + listOf("-c", script))
            .redirectErrorStream(true)
            .apply {
                val environment = environment()
                if (clean) environment.clear()
                environment.putAll(env)
                environment.remove("TMUX")
                environment.remove("TMUX_PANE")
                if (tmuxSocket != null) environment[TMUX_SOCKET_VARIABLE] = tmuxSocket.absolutePath else environment.remove(TMUX_SOCKET_VARIABLE)
                environment["PATH"] = withTmuxGuard(environment["PATH"])
            }
            .start()
        // Read while the script runs, so neither side waits on a full pipe and the timeout holds.
        var output = ""
        val reader = thread(isDaemon = true) { output = process.inputStream.bufferedReader(Charsets.UTF_8).readText() }
        try {
            process.outputStream.use { it.write(stdin.toByteArray(Charsets.UTF_8)) }
        } catch (_: IOException) {
            // The script finished, or closed its input, without reading it.
        }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            reader.join(5_000)
            error("script did not finish in $timeoutSeconds s:\n$output")
        }
        // A background child can hold the output open after the script exits.
        reader.join(5_000)
        return Result(output, process.exitValue())
    }

    /** What a script's `tmux` prints when it runs without [run]'s tmuxSocket. */
    const val TMUX_REFUSED = "TestShell refused tmux: pass tmuxSocket so it cannot reach the tmux server of this machine"

    private const val TMUX_SOCKET_VARIABLE = "OMNITERM_TEST_TMUX_SOCKET"

    private val SYSTEM_PATHS = setOf("/usr/local/sbin", "/usr/local/bin", "/usr/sbin", "/usr/bin", "/sbin", "/bin", "/snap/bin", "/opt/homebrew/bin")

    /** A folder holding the `tmux` every script finds first among the system's programs. */
    private val tmuxGuard: File by lazy {
        val dir = Files.createTempDirectory("omniterm-testshell-guard").toFile().apply { deleteOnExit() }
        val real = find("tmux")?.absolutePath
        val body = if (real == null) {
            "echo 'tmux is not installed' >&2\nexit 127\n"
        } else {
            "if [ -n \"\${$TMUX_SOCKET_VARIABLE:-}\" ]; then exec '$real' -S \"\$$TMUX_SOCKET_VARIABLE\" \"\$@\"; fi\n" +
                "echo '$TMUX_REFUSED' >&2\nexit 97\n"
        }
        File(dir, "tmux").apply {
            writeText("#!/bin/sh\n$body")
            setExecutable(true)
            deleteOnExit()
        }
        dir
    }

    /**
     * [path] with the guard folder ahead of its first system folder, so a test's own stubs still
     * come first; at the end when it names none, ahead of any a script appends.
     */
    private fun withTmuxGuard(path: String?): String {
        val parts = path?.split(':')?.filter { it.isNotEmpty() }.orEmpty().toMutableList()
        val at = parts.indexOfFirst { it.trimEnd('/') in SYSTEM_PATHS }
        parts.add(if (at < 0) parts.size else at, tmuxGuard.absolutePath)
        return parts.joinToString(":")
    }

    /** What `[shell] -n` says is wrong with [script]'s syntax, or null when it parses. */
    fun syntaxError(script: String, shell: File = requireNotNull(sh) { "no POSIX sh on this machine" }): String? =
        run(script, shell = shell, timeoutSeconds = 10, flags = listOf("-n")).takeIf { it.exit != 0 }?.output
}

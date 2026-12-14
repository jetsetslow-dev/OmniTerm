package com.jetsetslow.omniterm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Tests run tmux, but never the tmux server of the machine running them. One used to isolate it
 * with `TMUX_TMPDIR` alone while inheriting `TMUX`, which tmux follows first: run from inside a
 * tmux pane, it made its session in the user's own server and its closing `kill-server` ended it
 * (Dec 13). Every test tmux call now names a socket of its own with `-S`.
 */
class TestHostIsolationTest {
    @Test
    fun testShellNeverPassesTheTmuxClientVariablesOn() {
        assumeTrue("needs sh", TestShell.sh != null)
        val run = TestShell.run(
            "printf '%s|%s' \"\${TMUX-unset}\" \"\${TMUX_PANE-unset}\"",
            env = mapOf("TMUX" to "/tmp/tmux-1000/default,1,0", "TMUX_PANE" to "%1"),
        )
        assertEquals("unset|unset", run.output)
    }

    @Test
    fun aScriptsTmuxWithoutTheTestsOwnSocketRefuses() {
        assumeTrue("needs sh", TestShell.sh != null)
        val run = TestShell.run("tmux list-sessions")
        assertNotEquals(run.output, 0, run.exit)
        if (TestShell.find("tmux") != null) assertTrue(run.output, run.output.contains(TestShell.TMUX_REFUSED))
    }

    @Test
    fun noTestSourceRunsTmuxOutsideASocketOfItsOwn() {
        val root = listOf(File("src/test"), File("app/src/test")).first { it.isDirectory }
        // TestShell holds the guard itself, which the first two tests check at run time.
        val sources = root.walkTopDown().filter { it.extension == "kt" && it.name !in setOf("TestHostIsolationTest.kt", "TestShell.kt") }.toList()
        val offenders = sources.flatMap { file ->
            val text = file.readText()
            val runsTmux = TMUX_PROGRAM.any { text.contains(it) }
            buildList {
                if (text.contains("TMUX_TMPDIR")) add("${file.relativeTo(root)}: TMUX_TMPDIR alone does not isolate tmux; use -S")
                if (runsTmux && text.contains("\"-L\"")) add("${file.relativeTo(root)}: -L names a socket in the shared tmux folder; use -S")
                if (runsTmux && text.contains("ProcessBuilder(") && !text.contains("\"-S\"")) {
                    add("${file.relativeTo(root)}: starts tmux without -S")
                }
            }
        }
        assertTrue(
            "Run tmux in tests through TestShell.run(tmuxSocket = ...) or with -S <temporary folder>/sock:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    private companion object {
        /** How a test finds the real tmux program to start it itself. */
        val TMUX_PROGRAM = listOf("find(\"tmux\")", "/usr/bin/tmux", "/usr/local/bin/tmux")
    }
}

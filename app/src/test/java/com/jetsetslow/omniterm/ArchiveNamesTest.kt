package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** A file's name is only ever a name to the archive tools, whatever it looks like. */
class ArchiveNamesTest {
    private lateinit var top: File
    private lateinit var dir: File

    @Before
    fun setUp() {
        assumeTrue("needs sh", TestShell.sh != null)
        top = Files.createTempDirectory("archivenames").toFile()
        dir = File(top, "in").apply { mkdir() }
    }

    @After
    fun tearDown() {
        if (::top.isInitialized) top.deleteRecursively()
    }

    private fun run(script: String) = TestShell.run(script, timeoutSeconds = 20).output

    private fun needs(tool: String) = assumeTrue("needs $tool", run("command -v $tool").isNotBlank())

    @Test
    fun aFileNamedLikeATarOptionIsArchivedAndRunsNothing() {
        needs("tar")
        File(dir, "x.sh").writeText("touch ran\n")
        val names = listOf("--checkpoint=1", "--checkpoint-action=exec=sh x.sh", "x.sh")
        names.dropLast(1).forEach { File(dir, it).writeText("data") }
        val out = run(RemoteCommands.archiveCreate(dir.path, "all.tar", names, "tar"))
        assertFalse("the file name ran a command: $out", File(dir, "ran").exists())
        assertEquals("", out.trim())
        assertEquals(names.toSet(), run("tar -tf '${dir.path}/all.tar'").lines().filter { it.isNotBlank() }.map { it.removePrefix("./") }.toSet())
    }

    @Test
    fun everyToolIsGivenNamesItCannotTakeForOptions() {
        listOf("tar", "tar.gz", "zip", "7z").forEach { format ->
            val command = RemoteCommands.archiveCreate("/srv", "-o.x", listOf("-TT", "@list", "plain"), format)
            listOf("'./-o.x'", "'./-TT'", "'./@list'", " 'plain'").forEach { assertTrue("$format: $command", it in command) }
        }
        assertTrue("'./host:cmd.tar'" in RemoteCommands.archiveListCommand("/srv", "host:cmd.tar"))
        assertTrue("'./host:cmd.tar'" in RemoteCommands.archiveExtract("/srv", "host:cmd.tar"))
    }

    @Test
    fun anArchiveNamedLikeTheFolderAboveExtractsIntoAFolderOfItsOwn() {
        needs("tar")
        File(dir, "f.txt").writeText("data")
        listOf("...tar", "..tar", ".tar", "--x.tar", "UP.TAR").forEach { name ->
            run("cd '${dir.path}' && tar -cf './$name' f.txt")
            val out = run(RemoteCommands.archiveExtract(dir.path, name))
            assertEquals("$name: $out", listOf("in"), top.list()!!.toList())
            val folder = if (name == "--x.tar") "--x" else "${name}_extracted"
            assertTrue("$name: $out ${dir.list()!!.toList()}", File(dir, "$folder/f.txt").isFile)
        }
    }
}

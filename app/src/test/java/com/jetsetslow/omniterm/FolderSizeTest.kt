package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.FolderSizeReader
import com.jetsetslow.omniterm.data.FolderSizes
import com.jetsetslow.omniterm.data.MeasuredFolder
import com.jetsetslow.omniterm.data.RemoteCommands
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sizes of folders in Files. A listing shows a folder's index size, so these are the numbers people
 * actually want: read from the host's `du` one folder at a time, and never a guess shown as a fact.
 */
class FolderSizeTest {

    private fun read(vararg chunks: String): List<IndexedValue<MeasuredFolder>> =
        FolderSizeReader().let { reader -> chunks.flatMap { reader.read(it) } }

    @Test
    fun `a real shell measures every folder, whatever its name`() {
        val root = Files.createTempDirectory("sizes").toFile()
        try {
            // Names come from someone else's machine; every one of these is legal.
            val names = listOf("plain", "it's; touch owned", "\$(touch owned)", "-s", "two\nlines")
            names.forEach { File(root, it).mkdir() }
            File(root, "plain/inner").mkdir()
            File(root, "plain/inner/data").writeBytes(ByteArray(300_000) { 1 })
            val script = RemoteCommands.folderSizes(names.map { "${root.path}/$it" } + "${root.path}/gone", 20).single()

            val process = ProcessBuilder("/bin/sh", "-c", script).directory(root).start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))

            val sizes = read(output)
            assertEquals(listOf(0, 1, 2, 3, 4, 5), sizes.map { it.index })
            assertTrue("$output", sizes[0].value.bytes!! >= 300_000 && sizes[0].value.complete)
            assertTrue(output, sizes.subList(1, 5).all { it.value.complete })
            // A folder that is gone has no size, and that is not zero.
            assertEquals(MeasuredFolder(null, complete = false), sizes[5].value)
            assertFalse(File(root, "owned").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a very long listing is split and keeps its numbering`() {
        val paths = List(400) { "/srv/" + "x".repeat(100) + it }
        val scripts = RemoteCommands.folderSizes(paths, 20)
        assertTrue(scripts.size > 1)
        assertTrue(scripts.all { it.length < 20_000 })
        paths.forEachIndexed { index, path -> assertEquals(1, scripts.count { "; sz $index '$path'" in it }) }
    }

    @Test
    fun `sizes are read as they arrive, cut anywhere, past whatever else is printed`() {
        val sizes = read("Welcome!\nomniterm_si", "ze 0 12 0\r\nomniterm_size 1 4", " 1\nomniterm_size 2  124\nomniterm_size 3 9 0")
        assertEquals(
            listOf(
                IndexedValue(0, MeasuredFolder(12 * 1024L, complete = true)),
                // A folder it could not read all of: `du` prints a total and exits non-zero.
                IndexedValue(1, MeasuredFolder(4 * 1024L, complete = false)),
                IndexedValue(2, MeasuredFolder(null, complete = false, timedOut = true)),
                // The last line has not ended yet.
            ),
            sizes,
        )
    }

    @Test
    fun `timeout exit codes include 124 142 and 143`() {
        val sizes = read("omniterm_size 0  124\nomniterm_size 1  142\nomniterm_size 2  143\n")
        assertTrue(sizes[0].value.timedOut)
        assertTrue(sizes[1].value.timedOut)
        assertTrue(sizes[2].value.timedOut)
    }

    @Test
    fun `the total is a minimum until every folder is measured in full`() {
        val start = FolderSizes(1, "/srv", listOf("a", "b"))
        assertEquals("a", start.current)
        val half = start.with(listOf(IndexedValue(0, MeasuredFolder(100, complete = true))))
        assertEquals("b", half.current)
        assertEquals(107L, half.total(7))
        assertFalse(half.exact)

        assertTrue(half.with(listOf(IndexedValue(1, MeasuredFolder(1, complete = true)))).exact)
        assertFalse(half.with(listOf(IndexedValue(1, MeasuredFolder(1, complete = false)))).exact)
        assertNull(half.copy(state = FolderSizes.State.STOPPED).current)

        // Measuring again keeps the sizes on screen until the new ones arrive.
        val again = half.again(listOf("a", "c"))
        assertEquals(100L, again.of("a")?.bytes)
        assertEquals("a", again.current)
        assertNull(again.of("c"))
    }
}

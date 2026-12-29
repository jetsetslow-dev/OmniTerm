package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.ui.FilePicks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class FilePicksTest {
    private val small = file("report.txt", size = 10)
    private val other = file("other.txt", size = 1)
    private val big = file("report.txt", size = 20)
    private val picks = FilePicks(listOf(small, other, big), "/srv")

    @Test
    fun twoEntriesWithOneNameHaveTheirOwnKeys() {
        assertNotEquals(picks.keyOf(small), picks.keyOf(big))
        assertSame(big, picks.entriesOf(listOf(picks.keyOf(big))).single())
        assertEquals(listOf(small, other, big).map(picks::keyOf), picks.all)
    }

    @Test
    fun sortingAndRefreshingKeepThePick() {
        val picked = picks.keyOf(big)
        val sorted = FilePicks(listOf(big, small, other), "/srv")
        assertSame(big, sorted.entriesOf(listOf(picked)).single())
        val fresh = FilePicks(listOf(big.copy(), other.copy(), small.copy()), "/srv")
        assertEquals(20L, fresh.entriesOf(listOf(picked)).single().size)
    }

    @Test
    fun aPickIsGoneWhenItsEntryIsGoneOrTheFolderIsAnother() {
        assertEquals(emptyList<SftpFile>(), FilePicks(listOf(small), "/srv").entriesOf(listOf(picks.keyOf(other))))
        assertEquals(emptyList<SftpFile>(), FilePicks(listOf(small, other), "/tmp").entriesOf(listOf(picks.keyOf(other))))
    }

    @Test
    fun onlyAPathTwoEntriesShareIsReported() {
        assertSame(big, picks.firstSharingItsPath(listOf(other, big)))
        assertNull(picks.firstSharingItsPath(listOf(other)))
        // One shown name, two paths on the server: nothing to mix up.
        val flat = file("a/b.txt", encoded = "a%2Fb.txt")
        val upper = file("a/b.txt", encoded = "a%2fb.txt")
        assertNull(FilePicks(listOf(flat, upper), "/").firstSharingItsPath(listOf(flat, upper)))
    }

    private fun file(name: String, size: Long = 0, encoded: String? = null) =
        SftpFile(name = name, isDirectory = false, size = size, modDate = "", encodedName = encoded)
}

package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.ui.ambiguousPickPaths
import com.jetsetslow.omniterm.ui.filePickKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SftpPickKeyTest {
    @Test
    fun sameNameEntriesGetDifferentPickKeys() {
        val entries = listOf(
            SftpFile(name = "report.txt", isDirectory = false, size = 10, modDate = "a"),
            SftpFile(name = "report.txt", isDirectory = false, size = 20, modDate = "b"),
        )
        val keys = filePickKeys(entries, "/srv")
        assertEquals(2, keys.size)
        assertNotEquals(keys[0], keys[1])
    }

    @Test
    fun pickKeyUsesPathAndPositionAmongEquals() {
        val entries = listOf(
            SftpFile(name = "report.txt", isDirectory = false, size = 10, modDate = "a"),
            SftpFile(name = "other.txt", isDirectory = false, size = 1, modDate = "c"),
            SftpFile(name = "report.txt", isDirectory = false, size = 20, modDate = "b"),
        )
        val keys = filePickKeys(entries, "/srv")
        assertEquals("/srv/report.txt\u00000", keys[0])
        assertEquals("/srv/other.txt\u00000", keys[1])
        assertEquals("/srv/report.txt\u00001", keys[2])
    }

    @Test
    fun selectionByKeyPicksOnlyOneOfEqualNameEntries() {
        val entries = listOf(
            SftpFile(name = "report.txt", isDirectory = false, size = 10, modDate = "a"),
            SftpFile(name = "report.txt", isDirectory = false, size = 20, modDate = "b"),
        )
        val keys = filePickKeys(entries, "/srv")
        val selected = mutableListOf<String>()
        val tapped = keys[0]
        if (tapped in selected) selected.remove(tapped) else selected.add(tapped)
        assertEquals(listOf(keys[0]), selected)
        assertFalse(keys[1] in selected)
    }

    @Test
    fun ambiguousPickPathsReportsDuplicatePath() {
        val entries = listOf(
            SftpFile(name = "report.txt", isDirectory = false, size = 10, modDate = "a"),
            SftpFile(name = "other.txt", isDirectory = false, size = 1, modDate = "c"),
            SftpFile(name = "report.txt", isDirectory = false, size = 20, modDate = "b"),
        )
        val ambiguous = ambiguousPickPaths(entries, "/srv")
        assertEquals(setOf("/srv/report.txt"), ambiguous)
    }
}

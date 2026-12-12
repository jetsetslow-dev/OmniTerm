package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.shares.CommitBackupDispositionKind
import com.jetsetslow.omniterm.data.shares.SUDO_SAVE_B64_BEGIN
import com.jetsetslow.omniterm.data.shares.SUDO_SAVE_B64_END
import com.jetsetslow.omniterm.data.shares.commitBackupDisposition
import com.jetsetslow.omniterm.data.shares.commitBackupSiblingName
import com.jetsetslow.omniterm.data.shares.orphanCommitBackupPaths
import com.jetsetslow.omniterm.data.shares.sudoSaveReadbackBytes
import com.jetsetslow.omniterm.ui.RemoteFileRef
import com.jetsetslow.omniterm.ui.decodedEntryNameEscapesFolder
import com.jetsetslow.omniterm.ui.openWithCacheFileName
import com.jetsetslow.omniterm.ui.pruneOpenWithCache
import com.jetsetslow.omniterm.ui.remoteRefDestPath
import com.jetsetslow.omniterm.ui.remoteRefSourcePath
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Round-2 Files/Shares/Network audit fixes at the pure seams: long-name commit-backup recovery
 * dispositions (N1), decoded-name escape detection (N2/N3), clipboard segment forms (N3),
 * archive destination symlink refusal (N8), sudo save read-back parsing (N18) and open-with
 * cache naming/pruning (N21).
 */
class Round2FilesFixesTest {

    // ── N1: a truncated embedded backup name is never a rename target ──

    private fun backupFor(dest: String): String =
        commitBackupSiblingName(dest, "u".repeat(36))

    @Test
    fun longCjkDestinationStandingBesideItsBackupIsPresentNotRenamedToTruncated() {
        // 198-byte CJK destination: embedded in the backup truncated to 192 bytes. The present
        // longer name is the destination standing (orphan-eligible), never a rename target.
        val dest = "界".repeat(66)
        assertEquals(198, dest.toByteArray(Charsets.UTF_8).size)
        val backup = backupFor(dest)
        val disposition = commitBackupDisposition(backup, listOf(dest))
        assertEquals(CommitBackupDispositionKind.DEST_PRESENT, disposition?.kind)
        assertEquals(dest, disposition?.destName)
        // And the aged orphan sweep takes that backup (its dest full name drives the guard).
        val nowSeconds = 1_800_000_000L
        fun entry(name: String, ageSeconds: Long) =
            SftpFile(name, false, 3L, "", nowSeconds - ageSeconds)
        assertEquals(
            listOf("/f/$backup"),
            orphanCommitBackupPaths(
                "/f",
                listOf(entry(dest, 7_200L), entry(backup, 7_200L)),
                nowSeconds * 1000L,
                activeDestPaths = emptySet(),
            ),
        )
        // A fresh such backup is kept (may belong to a settling commit), still never renamed.
        assertEquals(
            emptyList<String>(),
            orphanCommitBackupPaths(
                "/f",
                listOf(entry(dest, 7_200L), entry(backup, 30L)),
                nowSeconds * 1000L,
                activeDestPaths = emptySet(),
            ),
        )
    }

    @Test
    fun maxLengthDestinationStandingBesideItsBackupIsPresent() {
        val dest = "a".repeat(255)
        val disposition = commitBackupDisposition(backupFor(dest), listOf(dest))
        assertEquals(CommitBackupDispositionKind.DEST_PRESENT, disposition?.kind)
        assertEquals(dest, disposition?.destName)
    }

    @Test
    fun ambiguousPrefixMatchesAndTruncatedWithoutMatchAreLeftAlone() {
        val dest = "界".repeat(66)
        val backup = backupFor(dest)
        val otherLong = "界".repeat(65) + "亩"
        // Two present names share the truncated embedded prefix: ambiguous, leave + surface.
        val ambiguous = commitBackupDisposition(backup, listOf(dest, otherLong))
        assertEquals(CommitBackupDispositionKind.AMBIGUOUS_PREFIX, ambiguous?.kind)
        // No present match for a truncated embedded name: true name unknowable, leave it.
        val unmatched = commitBackupDisposition(backup, listOf("unrelated.txt"))
        assertEquals(CommitBackupDispositionKind.TRUNCATED_WITHOUT_MATCH, unmatched?.kind)
        // A short (whole) embedded name with its destination missing restores exactly.
        val short = commitBackupDisposition(backupFor("note.txt"), listOf("other.txt"))
        assertEquals(CommitBackupDispositionKind.RESTORE_TO_EMBEDDED, short?.kind)
        assertEquals("note.txt", short?.destName)
        // A short embedded name is NOT orphaned by an unrelated longer prefixed neighbour:
        // truncation cannot have happened, so the missing destination still restores.
        val shortWithNeighbour = commitBackupDisposition(backupFor("note.txt"), listOf("note.txt.bak"))
        assertEquals(CommitBackupDispositionKind.RESTORE_TO_EMBEDDED, shortWithNeighbour?.kind)
    }

    // ── N2/N3: decoded names that would escape their folder ──

    @Test
    fun decodedNamesEscapingTheirFolderAreDetected() {
        assertTrue(decodedEntryNameEscapesFolder("../evil"))
        assertTrue(decodedEntryNameEscapesFolder(".."))
        assertTrue(decodedEntryNameEscapesFolder("."))
        assertTrue(decodedEntryNameEscapesFolder("a/../evil"))
        assertTrue(decodedEntryNameEscapesFolder("..\\evil"))
        // A flat WebDAV name's decoded slash does not escape: it stays inside the folder.
        assertFalse(decodedEntryNameEscapesFolder("a/b.txt"))
        assertFalse(decodedEntryNameEscapesFolder("normal.txt"))
        assertFalse(decodedEntryNameEscapesFolder("...dots"))
    }

    // ── N3: clipboard refs rebuild source encoded, destination decoded unless encoded ──

    @Test
    fun clipboardRefPathsUseEncodedSourceAndEncodedOnlyDest() {
        val ref = RemoteFileRef(
            shareId = 7,
            sourceLabel = "dav (WEBDAV)",
            dir = "/dav",
            name = "a/b.txt",
            isDirectory = false,
            encodedName = "a%2Fb.txt",
        )
        assertEquals("/dav/a%2Fb.txt", remoteRefSourcePath(ref))
        assertEquals("/dest/a%2Fb.txt", remoteRefDestPath(ref, "/dest", destSegmentsEncoded = true))
        assertEquals("/dest/a/b.txt", remoteRefDestPath(ref, "/dest", destSegmentsEncoded = false))
        // No encoded form recorded: both sides use the plain name, as before.
        val plain = ref.copy(encodedName = null, name = "plain.txt")
        assertEquals("/dav/plain.txt", remoteRefSourcePath(plain))
        assertEquals("/dest/plain.txt", remoteRefDestPath(plain, "/dest", destSegmentsEncoded = true))
    }

    // ── N18: sudo save read-back framing ──

    @Test
    fun sudoSaveReadbackParsesFramedBase64AndRefusesTheRest() {
        val bytes = "saved content 界\n".toByteArray(Charsets.UTF_8)
        val encoded = java.util.Base64.getEncoder().encodeToString(bytes)
        val out = "sudo lecture\nomniterm_pushed /etc/x.conf\n1234\n" +
            "$SUDO_SAVE_B64_BEGIN\n$encoded\n$SUDO_SAVE_B64_END\n"
        assertArrayEquals(bytes, sudoSaveReadbackBytes(out))
        // No framing (base64 tool missing on the host) is unconfirmed, never a match.
        assertNull(sudoSaveReadbackBytes("omniterm_pushed /etc/x.conf\n1234\n"))
        // Garbage inside the framing does not decode.
        assertNull(sudoSaveReadbackBytes("$SUDO_SAVE_B64_BEGIN\n!!!not-base64!!!\n$SUDO_SAVE_B64_END\n"))
        // End before begin is not a read-back.
        assertNull(sudoSaveReadbackBytes("$SUDO_SAVE_B64_END\n$encoded\n$SUDO_SAVE_B64_BEGIN\n"))
    }

    // ── N21: open-with cache names are unique; pruning keeps the newest ──

    @Test
    fun openWithCacheNamesAreUniquePerOpenAndKeepExtension() {
        val first = openWithCacheFileName("clip.mp4", "id-one")
        val second = openWithCacheFileName("clip.mp4", "id-two")
        assertNotEquals(first, second)
        assertTrue(first.endsWith(".mp4"))
        assertFalse(first.contains('/'))
        assertFalse(first.contains('\\'))
        // Path-carrying remote names are sanitized to their last segment.
        val nested = openWithCacheFileName("/a/b/c/photo.jpg", "u1")
        assertTrue(nested.startsWith("photo-u1"))
        assertTrue(nested.endsWith(".jpg"))
        assertEquals("file-u2", openWithCacheFileName("///", "u2"))
        assertEquals("noext-u3", openWithCacheFileName("noext", "u3"))
    }

    @Test
    fun pruneOpenWithCacheKeepsOnlyTheNewestFiles() {
        val dir = Files.createTempDirectory("openwith").toFile()
        try {
            val base = System.currentTimeMillis() - 100_000L
            val files = (1..8).map { i ->
                File(dir, "f$i.bin").apply {
                    writeBytes(byteArrayOf(1))
                    assertTrue(setLastModified(base + i * 1_000L))
                }
            }
            pruneOpenWithCache(dir, maxFiles = 3)
            assertEquals(setOf("f6.bin", "f7.bin", "f8.bin"), dir.listFiles()!!.map { it.name }.toSet())
            assertTrue(files[7].exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── N8: a pre-planted destination symlink is refused fail-closed ──

    private fun shAvailable(): Boolean =
        runCatching { ProcessBuilder("sh", "-c", "true").start().waitFor() == 0 }.getOrDefault(false)

    private fun runSh(script: String, cwd: File): Pair<Int, String> {
        val process = ProcessBuilder("sh", "-c", script).directory(cwd).redirectErrorStream(true).start()
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        return process.waitFor() to out
    }

    @Test
    fun archiveExtractRefusesAPrePlantedDestinationSymlink() {
        assumeTrue("needs sh and tar", shAvailable() &&
            runCatching { ProcessBuilder("tar", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val dir = Files.createTempDirectory("archivegate").toFile()
        val outside = Files.createTempDirectory("outside").toFile()
        try {
            File(dir, "payload.txt").writeText("kept")
            // Build a real .tar of payload.txt, then plant dest "a" as a symlink outside.
            val tarRun = ProcessBuilder("tar", "-cf", "a.tar", "payload.txt")
                .directory(dir).redirectErrorStream(true).start()
            tarRun.inputStream.readBytes()
            assertEquals(0, tarRun.waitFor())
            Files.createSymbolicLink(File(dir, "a").toPath(), outside.toPath())

            val script = RemoteCommands.archiveExtract(dir.absolutePath, "a.tar")
            val (exit, out) = runSh(script, dir)
            assertTrue("refusal expected, got exit=$exit out=$out", exit != 0 && out.contains("symbolic link"))
            assertFalse("nothing may land through the symlink", File(outside, "payload.txt").exists())
        } finally {
            dir.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    /**
     * The find reader is embedded in a single-quoted `python3 -c '...'` shell string: any
     * apostrophe inside the python (comments included) silently breaks dash quoting. The
     * generated script must pass a whole-script `sh -n` syntax check.
     */
    @Test
    fun generatedFindScriptPassesDashSyntaxCheck() {
        assumeTrue("needs sh", shAvailable())
        val script = com.jetsetslow.omniterm.ui.sftpFindSearchScript("/tmp/x", "*.txt")
        val process = ProcessBuilder("sh", "-n").redirectErrorStream(true).start()
        process.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) }
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertEquals("sh -n rejected the generated script: $out", 0, process.waitFor())
    }

    @Test
    fun archiveExtractStillWorksIntoARealDestinationFolder() {
        assumeTrue("needs sh and tar", shAvailable() &&
            runCatching { ProcessBuilder("tar", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val dir = Files.createTempDirectory("archiveok").toFile()
        try {
            File(dir, "payload.txt").writeText("kept")
            val tarRun = ProcessBuilder("tar", "-cf", "a.tar", "payload.txt")
                .directory(dir).redirectErrorStream(true).start()
            tarRun.inputStream.readBytes()
            assertEquals(0, tarRun.waitFor())

            val script = RemoteCommands.archiveExtract(dir.absolutePath, "a.tar")
            val (exit, out) = runSh(script, dir)
            assertEquals("extract failed: $out", 0, exit)
            assertEquals("kept", File(dir, "a/payload.txt").readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}

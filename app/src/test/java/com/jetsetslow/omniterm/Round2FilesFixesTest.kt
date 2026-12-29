package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.PhoneEndpointChecks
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
import java.nio.file.attribute.PosixFilePermissions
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

    /**
     * Round-3 N24: a single longer-prefixed present name is NOT proof the destination stands
     * (it may be an unrelated neighbour), so it is listed-and-left — never orphan-swept.
     * Only the EXACT embedded name standing beside the backup is orphan-deletable.
     */
    @Test
    fun longCjkDestinationBesideItsBackupIsLeftListedNotOrphanSwept() {
        // 198-byte CJK destination: embedded in the backup truncated to 192 bytes.
        val dest = "界".repeat(66)
        assertEquals(198, dest.toByteArray(Charsets.UTF_8).size)
        val backup = backupFor(dest)
        val disposition = commitBackupDisposition(backup, listOf(dest))
        assertEquals(CommitBackupDispositionKind.PREFIX_PRESENT_LEFT, disposition?.kind)
        assertEquals(dest, disposition?.destName)
        // Even aged past the orphan sweep guard, the backup survives: prefix != proof.
        val nowSeconds = 1_800_000_000L
        fun entry(name: String, ageSeconds: Long) =
            SftpFile(name, false, 3L, "", nowSeconds - ageSeconds)
        assertEquals(
            emptyList<String>(),
            orphanCommitBackupPaths(
                "/f",
                listOf(entry(dest, 7_200L), entry(backup, 7_200L)),
                nowSeconds * 1000L,
                activeDestPaths = emptySet(),
            ),
        )
        // Control: an EXACT embedded-name destination standing beside an aged backup IS swept.
        val exactDest = "a".repeat(193)
        val exactBackup = backupFor(exactDest)
        val exactDisposition = commitBackupDisposition(exactBackup, listOf(exactDest))
        assertEquals(CommitBackupDispositionKind.DEST_PRESENT, exactDisposition?.kind)
        assertEquals(
            listOf("/f/$exactBackup"),
            orphanCommitBackupPaths(
                "/f",
                listOf(entry(exactDest, 7_200L), entry(exactBackup, 7_200L)),
                nowSeconds * 1000L,
                activeDestPaths = emptySet(),
            ),
        )
    }

    @Test
    fun maxLengthDestinationBesideItsBackupIsLeftListed() {
        val dest = "a".repeat(255)
        val disposition = commitBackupDisposition(backupFor(dest), listOf(dest))
        assertEquals(CommitBackupDispositionKind.PREFIX_PRESENT_LEFT, disposition?.kind)
        assertEquals(dest, disposition?.destName)
    }

    /**
     * Round-3 N25: with no prefix present, an embedded name shorter than the budget is
     * provably whole and restores (covering whole 191–193-byte names); one filling the
     * budget stays left (whole-max-length vs truncated is indistinguishable). Ambiguous
     * prefix matches stay left. A prefix neighbour blocks restore for any length.
     */
    @Test
    fun lonelyBackupsRestoreWhenWholeAndStayLeftWhenAmbiguousOrBudgetFull() {
        val dest = "界".repeat(66)
        val backup = backupFor(dest)
        val otherLong = "界".repeat(65) + "亩"
        // Two present names share the truncated embedded prefix: ambiguous, leave + surface.
        val ambiguous = commitBackupDisposition(backup, listOf(dest, otherLong))
        assertEquals(CommitBackupDispositionKind.AMBIGUOUS_PREFIX, ambiguous?.kind)
        // Lonely truncated-embedded backup (192 bytes < budget, no prefix present): restores
        // to the embedded name, resurfacing the file visibly instead of a mystery hidden file.
        val lonely = commitBackupDisposition(backup, listOf("unrelated.txt"))
        assertEquals(CommitBackupDispositionKind.RESTORE_TO_EMBEDDED, lonely?.kind)
        assertEquals("界".repeat(64), lonely?.destName)
        // Whole 193-byte ASCII destination missing: embedded is the whole name — restored.
        val whole193 = "a".repeat(193)
        val restored193 = commitBackupDisposition(backupFor(whole193), listOf("unrelated.txt"))
        assertEquals(CommitBackupDispositionKind.RESTORE_TO_EMBEDDED, restored193?.kind)
        assertEquals(whole193, restored193?.destName)
        // Whole 194-byte (budget-filling) name: indistinguishable from truncated — left.
        val whole194 = "a".repeat(194)
        val left194 = commitBackupDisposition(backupFor(whole194), listOf("unrelated.txt"))
        assertEquals(CommitBackupDispositionKind.TRUNCATED_WITHOUT_MATCH, left194?.kind)
        // A short (whole) embedded name with its destination missing restores exactly.
        val short = commitBackupDisposition(backupFor("note.txt"), listOf("other.txt"))
        assertEquals(CommitBackupDispositionKind.RESTORE_TO_EMBEDDED, short?.kind)
        assertEquals("note.txt", short?.destName)
        // ANY present strict-prefix neighbour blocks restore (never guess), whatever the length.
        val shortWithNeighbour = commitBackupDisposition(backupFor("note.txt"), listOf("note.txt.bak"))
        assertEquals(CommitBackupDispositionKind.PREFIX_PRESENT_LEFT, shortWithNeighbour?.kind)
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

    // ── Round-3 N27: plain % names escape for encoded destinations ──

    @Test
    fun plainPercentNamesAreEscapedForEncodedDestinationsOnly() {
        val ref = RemoteFileRef(
            shareId = 7,
            sourceLabel = "nas (SMB)",
            dir = "/nas",
            name = "discount%20sale.txt",
            isDirectory = false,
            encodedName = null,
        )
        // Encoded destination: literal % escaped so the wire object stays discount%20sale.txt.
        assertEquals("/dest/discount%2520sale.txt", remoteRefDestPath(ref, "/dest", destSegmentsEncoded = true))
        // Plain destination: name untouched.
        assertEquals("/dest/discount%20sale.txt", remoteRefDestPath(ref, "/dest", destSegmentsEncoded = false))
    }

    // ── Round-3 N26: sudo save confirmation without a base64 read-back ──

    @Test
    fun sudoSaveConfirmsOnSizeWhenBase64ToolIsAbsentButNotWhenReadbackIsUnreadable() {
        val expected = "saved-bytes".toByteArray(Charsets.UTF_8)
        // wc matches, no framing markers (no base64 tool on the host): confirm on size.
        assertEquals(
            true,
            com.jetsetslow.omniterm.data.shares.sudoSaveConfirmed(
                readBack = null, wcSize = expected.size.toLong(),
                expectedBytes = expected, readbackMarkersPresent = false,
            ),
        )
        // wc disagrees: still unconfirmed.
        assertNull(
            com.jetsetslow.omniterm.data.shares.sudoSaveConfirmed(
                readBack = null, wcSize = 3L,
                expectedBytes = expected, readbackMarkersPresent = false,
            ),
        )
        // Markers present but read-back unreadable: unconfirmed even when wc matches.
        assertNull(
            com.jetsetslow.omniterm.data.shares.sudoSaveConfirmed(
                readBack = null, wcSize = expected.size.toLong(),
                expectedBytes = expected, readbackMarkersPresent = true,
            ),
        )
        // A present read-back decides byte-exactly, whatever wc says.
        assertEquals(
            true,
            com.jetsetslow.omniterm.data.shares.sudoSaveConfirmed(
                readBack = expected.copyOf(), wcSize = 999L,
                expectedBytes = expected, readbackMarkersPresent = true,
            ),
        )
        assertEquals(
            false,
            com.jetsetslow.omniterm.data.shares.sudoSaveConfirmed(
                readBack = "different!!".toByteArray(Charsets.UTF_8), wcSize = expected.size.toLong(),
                expectedBytes = expected, readbackMarkersPresent = true,
            ),
        )
    }

    // ── Round-3 N29: speed-test location following is manual and bounded ──

    @Test
    fun speedTestRedirectToAnUnresolvableHostFailsInsideTheDeadline() {
        val server = com.sun.net.httpserver.HttpServer.create(
            java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0,
        )
        server.createContext("/redir") { ex ->
            ex.responseHeaders.add("Location", "http://blackhole.invalid/big.bin")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/a") { ex ->
            ex.responseHeaders.add("Location", "/b")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/b") { ex -> ex.sendResponseHeaders(200, -1); ex.close() }
        server.start()
        val originalLookup = com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup
        com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup = { host ->
            if (host == "blackhole.invalid") {
                Thread.sleep(30_000)
                java.net.InetAddress.getByName("127.0.0.1")
            } else {
                java.net.InetAddress.getByName(host)
            }
        }
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val started = System.nanoTime()
            val failure = runCatching {
                com.jetsetslow.omniterm.ui.openSpeedTestLocation(
                    "$base/redir",
                    System.nanoTime() + 400_000_000L,
                )
            }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("bounded resolve failure: $failure", failure is java.io.IOException)
            assertTrue("said to resolve: ${failure?.message}", failure?.message.orEmpty().contains("resolve"))
            assertTrue("failed inside the deadline (${elapsedMs}ms)", elapsedMs < 3_000)
            // A short in-budget chain still lands on the final 200 connection.
            val conn = com.jetsetslow.omniterm.ui.openSpeedTestLocation(
                "$base/a",
                System.nanoTime() + 5_000_000_000L,
            )
            try {
                assertEquals(200, conn.responseCode)
            } finally {
                conn.disconnect()
            }
        } finally {
            com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup = originalLookup
            server.stop(0)
        }
    }

    @Test
    fun speedTestLocationResolvesAnUnderscoreHostInsideTheDeadline() {
        val lookedUp = java.util.concurrent.CopyOnWriteArrayList<String>()
        val originalLookup = com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup
        com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup = { host -> lookedUp.add(host); null }
        try {
            val failure = runCatching {
                com.jetsetslow.omniterm.ui.openSpeedTestLocation(
                    "http://my_server.example.com:8080/big.bin",
                    System.nanoTime() + 2_000_000_000L,
                )
            }.exceptionOrNull()
            assertTrue("resolve failure: $failure", failure is java.io.IOException)
            assertEquals("Could not resolve my_server.example.com", failure?.message)
            assertEquals(listOf("my_server.example.com"), lookedUp.toList())
        } finally {
            com.jetsetslow.omniterm.data.PhoneEndpointChecks.addressLookup = originalLookup
        }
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

    private val tar: File? = TestShell.find("tar")

    private fun runSh(script: String, cwd: File): Pair<Int, String> {
        val process = ProcessBuilder(TestShell.sh!!.absolutePath, "-c", script).directory(cwd).redirectErrorStream(true).start()
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        return process.waitFor() to out
    }

    @Test
    fun archiveExtractRefusesAPrePlantedDestinationSymlink() {
        assumeTrue("needs sh and tar", TestShell.sh != null && tar != null)
        val dir = Files.createTempDirectory("archivegate").toFile()
        val outside = Files.createTempDirectory("outside").toFile()
        try {
            File(dir, "payload.txt").writeText("kept")
            // Build a real .tar of payload.txt, then plant dest "a" as a symlink outside.
            val tarRun = ProcessBuilder(tar!!.absolutePath, "-cf", "a.tar", "payload.txt")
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
        assumeTrue("needs sh", TestShell.sh != null)
        val script = com.jetsetslow.omniterm.ui.sftpFindSearchScript("/tmp/x", "*.txt")
        val process = ProcessBuilder(TestShell.sh!!.absolutePath, "-n").redirectErrorStream(true).start()
        process.outputStream.use { it.write(script.toByteArray(Charsets.UTF_8)) }
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertEquals("sh -n rejected the generated script: $out", 0, process.waitFor())
    }

    @Test
    fun archiveExtractStillWorksIntoARealDestinationFolder() {
        assumeTrue("needs sh and tar", TestShell.sh != null && tar != null)
        val dir = Files.createTempDirectory("archiveok").toFile()
        try {
            File(dir, "payload.txt").writeText("kept")
            val tarRun = ProcessBuilder(tar!!.absolutePath, "-cf", "a.tar", "payload.txt")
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

    @Test
    fun sudoInstallThroughASymlinkReplacesTheTargetNotTheLink() {
        assumeTrue("needs sh", TestShell.sh != null)
        val dir = Files.createTempDirectory("sudoinstall").toFile()
        try {
            val real = File(dir, "real.conf")
            real.writeText("old\n")
            Files.setPosixFilePermissions(real.toPath(), PosixFilePermissions.fromString("rw-------"))
            val link = File(dir, "link.conf")
            Files.createSymbolicLink(link.toPath(), real.toPath())
            val stage = File(dir, "stage.txt")
            stage.writeText("new\n")

            val script = RemoteCommands.sudoInstallFile(stage.absolutePath, link.absolutePath, "link.conf")
            val (exit, out) = runSh(script, dir)
            assertEquals("install failed: $out", 0, exit)
            assertTrue("the link itself stays a link", Files.isSymbolicLink(link.toPath()))
            assertEquals("the target received the new content", "new\n", real.readText())
            assertEquals(
                "the target keeps its 0600 mode",
                "rw-------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(real.toPath())),
            )
            assertFalse("the uploaded stage is removed either way", stage.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sudoInstallRefusesASymlinkItCannotResolve() {
        // A host whose readlink cannot follow links (macOS before 12.3, minimal hosts) must not
        // get its link replaced by a regular file: the install refuses and changes nothing.
        assumeTrue("needs sh", TestShell.sh != null)
        val dir = Files.createTempDirectory("sudounresolved").toFile()
        val shim = Files.createTempDirectory("readlinkshim").toFile()
        try {
            val fakeReadlink = File(shim, "readlink")
            fakeReadlink.writeText("#!/bin/sh\nexit 1\n")
            assertTrue(fakeReadlink.setExecutable(true))
            val real = File(dir, "real.conf")
            real.writeText("old\n")
            val link = File(dir, "link.conf")
            Files.createSymbolicLink(link.toPath(), real.toPath())
            val stage = File(dir, "stage.txt")
            stage.writeText("new\n")

            val script = "PATH='${shim.absolutePath}':\"\$PATH\"; " +
                RemoteCommands.sudoInstallFile(stage.absolutePath, link.absolutePath, "link.conf")
            val (exit, out) = runSh(script, dir)
            assertTrue("the install must refuse: $out", exit != 0)
            assertEquals(link.absolutePath, RemoteCommands.sudoPushUnresolvedLink(out))
            assertTrue("the link itself stays a link", Files.isSymbolicLink(link.toPath()))
            assertEquals("the target keeps its content", "old\n", real.readText())
            assertEquals(
                "no staging file is left behind",
                emptyList<String>(),
                dir.list().orEmpty().filter { it.contains(".omniterm-part-") },
            )
        } finally {
            dir.deleteRecursively()
            shim.deleteRecursively()
        }
    }
}

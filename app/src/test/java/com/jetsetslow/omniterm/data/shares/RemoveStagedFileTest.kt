package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.SftpFile
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An unfinished upload's staging file is removed even while the server still holds the aborted
 * upload open, as the shares fixture's WebDAV server (rclone) does: it answers 423 Locked to a
 * delete that arrives before it has seen the upload end, then keeps the partial file.
 */
class RemoveStagedFileTest {
    private val path = "/fixture/.cancel.bin.omniterm-part-1"

    /** A folder holding the staging file; each delete fails while [refusals] lasts. */
    private class Server(var refusals: Int, val listing: () -> List<String>) : RemoteFsClient {
        var present = true
        /** Deletes that "succeed" as calls but leave the file listed (SMB delete-on-close deferral). */
        var deferredUnlinks: Int = 0
        val calls = mutableListOf<String>()
        override suspend fun home() = "/"
        override suspend fun list(path: String): List<SftpFile> {
            calls += "list $path"
            return (listing() + if (present) listOf(".cancel.bin.omniterm-part-1") else emptyList())
                .map { SftpFile(it, false, 1, "") }
        }
        override suspend fun mkdir(path: String) = Unit
        override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) = Unit
        override suspend fun delete(path: String, isDirectory: Boolean) {
            calls += "delete"
            if (refusals-- > 0) throw IOException("WebDAV delete failed: HTTP 423 Locked")
            if (!present) throw IOException("WebDAV delete failed: HTTP 404 Not Found")
            if (deferredUnlinks > 0) {
                // The delete disposition is set but the unlink defers (another handle is open):
                // the call succeeds yet the file stays listed.
                deferredUnlinks--
                return
            }
            present = false
        }
        override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?) = 0L
        override suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)?) = Unit
    }

    @Test
    fun `a delete refused while the server holds the upload is tried again until it goes`() = runTest {
        val server = Server(refusals = 2) { listOf("other.bin") }
        assertEquals(true, server.removeStagedFile(path))
        assertEquals(false, server.present)
        assertEquals(listOf("delete", "list /fixture", "delete", "list /fixture", "delete", "list /fixture"), server.calls)
        assertEquals("waited 250 ms, then 500 ms", 750L, currentTime)
    }

    @Test
    fun `one delete is enough when the server takes it`() = runTest {
        val server = Server(refusals = 0) { emptyList() }
        assertEquals(true, server.removeStagedFile(path))
        // The delete plus the confirming listing that proves it actually went.
        assertEquals(listOf("delete", "list /fixture"), server.calls)
        assertEquals(0L, currentTime)
    }

    /**
     * The SMB network-loss shape: the delete call succeeds (delete-on-close disposition set)
     * but the unlink defers while the aborted upload's handle is still open server-side, so
     * the file stays listed. Success is only confirmed once a listing shows it absent —
     * never on the delete call alone (that left such files orphaned forever, unpending).
     */
    @Test
    fun `a deferred unlink is retried until a listing confirms the file is gone`() = runTest {
        val server = Server(refusals = 0) { emptyList() }.apply { deferredUnlinks = 1 }
        assertEquals(true, server.removeStagedFile(path))
        assertEquals(false, server.present)
        assertEquals(listOf("delete", "list /fixture", "delete", "list /fixture"), server.calls)
        assertEquals(250L, currentTime)
    }

    @Test
    fun `a file that never unlinks inside the window reports unconfirmed, not success`() = runTest {
        val server = Server(refusals = 0) { emptyList() }.apply { deferredUnlinks = 99 }
        assertEquals(false, server.removeStagedFile(path))
        assertEquals(true, server.present)
        assertEquals(5, server.calls.count { it == "delete" })
        assertEquals(STAGED_FILE_RETRY_MS.sum(), currentTime)
    }

    @Test
    fun `a staging file that is not there ends it at once`() = runTest {
        val server = Server(refusals = 0) { emptyList() }.apply { present = false }
        assertEquals(true, server.removeStagedFile(path))
        assertEquals(listOf("delete", "list /fixture"), server.calls)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a folder that cannot be listed is retried, not abandoned, and reports unconfirmed`() = runTest {
        // The network-loss case: the old code returned at the first unlistable folder and the
        // staging file was forgotten. Now the delete is retried through the outage; if the
        // folder never answers within the retry window the result is false (unconfirmed), so
        // the caller can keep the path pending instead of dropping it.
        val server = Server(refusals = 99) { throw IOException("network is unreachable") }
        assertEquals(false, server.removeStagedFile(path))
        assertEquals(true, server.present)
        assertEquals(5, server.calls.count { it == "delete" })
        assertEquals(5, server.calls.count { it == "list /fixture" })
        assertEquals(STAGED_FILE_RETRY_MS.sum(), currentTime)
    }

    @Test
    fun `the delete lands on the retry after the network returns`() = runTest {
        // Offline for the first two rounds (deletes refused, listings unreachable), back for
        // the third: the staging file must go on that retry, inside this same discard.
        var listAttempts = 0
        val server = Server(refusals = 2) {
            listAttempts++
            if (listAttempts <= 2) throw IOException("network is unreachable") else emptyList()
        }
        assertEquals(true, server.removeStagedFile(path))
        assertEquals(false, server.present)
        assertEquals(listOf("delete", "list /fixture", "delete", "list /fixture", "delete", "list /fixture"), server.calls)
        assertEquals(750L, currentTime)
    }

    @Test
    fun `a server that never lets go is left after the last try, without an error`() = runTest {
        val server = Server(refusals = 99) { emptyList() }
        assertEquals(false, server.removeStagedFile(path))
        assertEquals(true, server.present)
        assertEquals(5, server.calls.count { it == "delete" })
        assertEquals(STAGED_FILE_RETRY_MS.sum(), currentTime)
    }

    // ── Listing janitor: staging files a dead process left behind ──

    private fun staged(
        name: String,
        ageSeconds: Long,
        isDirectory: Boolean = false,
        nowSeconds: Long,
        encodedName: String? = null,
    ): SftpFile =
        SftpFile(
            name = name,
            isDirectory = isDirectory,
            size = 1,
            modDate = "",
            modTimeSeconds = if (ageSeconds < 0L) 0L else nowSeconds - ageSeconds,
            encodedName = encodedName,
        )

    @Test
    fun `only stale staging files are swept, never fresh, plain, directory or undated entries`() {
        val nowSeconds = 1_800_000_000L
        val nowMs = nowSeconds * 1000L
        val entries = listOf(
            staged(".old.bin.omniterm-part-aaa", 7_200L, nowSeconds = nowSeconds),
            staged(".new.bin.omniterm-part-bbb", 60L, nowSeconds = nowSeconds),
            staged("plain-old.bin", 7_200L, nowSeconds = nowSeconds),
            staged(".dir.omniterm-part-ccc", 7_200L, isDirectory = true, nowSeconds = nowSeconds),
            staged(".exact.bin.omniterm-part-ddd", 3_600L, nowSeconds = nowSeconds),
            staged(".unknown.omniterm-part-eee", -1L, nowSeconds = nowSeconds),
            // Commit backups are never swept, however old: after a death between the commit
            // renames, one may be the only copy of the file. Both backup name shapes excluded.
            staged(".old.bin.previous.omniterm-part-fff", 7_200L, nowSeconds = nowSeconds),
            staged(".other.bin.omniterm-part-ggg.previous", 7_200L, nowSeconds = nowSeconds),
        )
        assertEquals(
            listOf("/fixture/.old.bin.omniterm-part-aaa"),
            staleStagedFilePaths("/fixture", entries, nowMs),
        )
        assertEquals(
            listOf("/.old.bin.omniterm-part-aaa"),
            staleStagedFilePaths("/", entries, nowMs),
        )
    }

    @Test
    fun `the sweep deletes what it can and ignores every failure`() = runTest {
        val nowSeconds = 1_800_000_000L
        val entries = listOf(
            staged(".old.bin.omniterm-part-aaa", 7_200L, nowSeconds = nowSeconds),
            staged(".old2.bin.omniterm-part-bbb", 7_200L, nowSeconds = nowSeconds),
        )
        // First delete is refused (423-style), the second goes: the sweep must not throw, and
        // must still try the second file after the first failure.
        val server = Server(refusals = 1) { emptyList() }
        server.sweepStaleStagedFiles("/fixture", entries, nowSeconds * 1000L)
        assertEquals(2, server.calls.count { it == "delete" })
        assertEquals(false, server.present)
    }

    // ── Known-pending staging: this session's own undeleted staging, swept regardless of age ──

    @Test
    fun `only this session's known staging names are swept, however fresh, never backups`() {
        val nowSeconds = 1_800_000_000L
        val entries = listOf(
            // Known and seconds old: swept now — the transfer that made it is already over.
            staged(".loss.bin.omniterm-part-known", 5L, nowSeconds = nowSeconds),
            // Equally fresh but not ours: the one-hour janitor's business, not this sweep's.
            staged(".loss.bin.omniterm-part-other", 5L, nowSeconds = nowSeconds),
            // A known-named backup is still a backup: never swept by name.
            staged(".loss.bin.previous.omniterm-part-known", 7_200L, nowSeconds = nowSeconds),
            staged(".dir.omniterm-part-known", 7_200L, isDirectory = true, nowSeconds = nowSeconds),
        )
        assertEquals(
            listOf("/fixture/.loss.bin.omniterm-part-known"),
            knownStagedFilePaths("/fixture", entries, setOf(".loss.bin.omniterm-part-known", ".loss.bin.previous.omniterm-part-known", ".dir.omniterm-part-known")),
        )
        assertEquals(
            emptyList<String>(),
            knownStagedFilePaths("/fixture", entries, emptySet()),
        )
    }

    /**
     * U2-5: pending cleanup paths carry the operation (encoded) segment, while a WebDAV
     * listing entry's name is decoded — the known-name match must see through both forms or
     * the pending staging file is never swept (and then dropped as "gone").
     */
    @Test
    fun `known staging names match a webdav-shaped entry in encoded form`() {
        val nowSeconds = 1_800_000_000L
        val entries = listOf(
            staged(
                ".my notes.bin.omniterm-part-known", 5L, nowSeconds = nowSeconds,
                encodedName = ".my%20notes.bin.omniterm-part-known",
            ),
            staged(
                ".other bin.omniterm-part-other", 5L, nowSeconds = nowSeconds,
                encodedName = ".other%20bin.omniterm-part-other",
            ),
        )
        assertEquals(
            listOf("/fixture/.my%20notes.bin.omniterm-part-known"),
            knownStagedFilePaths("/fixture", entries, setOf(".my%20notes.bin.omniterm-part-known")),
        )
        // The decoded pending form matches too: one consistent comparison, either spelling.
        assertEquals(
            listOf("/fixture/.my%20notes.bin.omniterm-part-known"),
            knownStagedFilePaths("/fixture", entries, setOf(".my notes.bin.omniterm-part-known")),
        )
    }

    /**
     * U2-5: an operation segment matches an entry by its DECODED name, in whatever spelling
     * the listing used — another percent case or a %25 for a literal % must still match (the
     * merge into the existing folder failed without it), and a literal % must never match a
     * segment that decodes to a different name.
     */
    @Test
    fun `a segment matches a webdav entry compared decoded with decoded`() {
        // (name, encodedName, operation segment, expected). Every case is checked, so a failure
        // lists each mismatch rather than stopping at the first.
        val cases = listOf(
            // SFTP->WebDAV: the dest segment escapes the plain % as %25, the listing spells %25%20.
            listOf("50% off.txt", "50%25%20off.txt", "50%25 off.txt", true),
            // The same name hex-escaped in different case by the other server.
            listOf("Ü.md", "%c3%9c.md", "%C3%9C.md", true),
            // The literal file a%20b (encoded a%2520b) is not the segment a%20b, which means "a b".
            listOf("a%20b", "a%2520b", "a%20b", false),
            // No encoded form recorded: the plain name is compared as before.
            listOf("a%20b", null, "a%20b", true),
        )
        val mismatches = cases.filter { (name, encodedName, segment, expected) ->
            SftpFile(name as String, false, 1, "", encodedName = encodedName as String?)
                .matchesSegment(segment as String) != expected
        }
        assertEquals("cases that disagree: $mismatches", emptyList<List<Any?>>(), mismatches)
    }

    // ── Orphaned commit backups whose destination stands ──

    @Test
    fun `an aged orphan backup with its destination present is sweepable, a fresh or owned one is not`() {
        val nowSeconds = 1_800_000_000L
        val nowMs = nowSeconds * 1000L
        fun entry(name: String, ageSeconds: Long) = staged(name, ageSeconds, nowSeconds = nowSeconds)
        val backup = ".note.txt.previous.omniterm-part-fff"
        val withDest = listOf(
            entry("note.txt", 7_200L),
            entry(backup, 7_200L),
        )
        // Destination stands, backup aged, no commit active: the leak the listener-time sweep closes.
        assertEquals(
            listOf("/fixture/$backup"),
            orphanCommitBackupPaths("/fixture", withDest, nowMs, activeDestPaths = emptySet()),
        )
        // The other backup name shape is recognised too.
        val otherShape = ".other.txt.omniterm-part-ggg.previous"
        assertEquals(
            listOf("/fixture/$otherShape"),
            orphanCommitBackupPaths(
                "/fixture",
                listOf(entry("other.txt", 7_200L), entry(otherShape, 7_200L)),
                nowMs,
                activeDestPaths = emptySet(),
            ),
        )
        // Fresh backup: may belong to a commit still settling — kept.
        assertEquals(
            emptyList<String>(),
            orphanCommitBackupPaths(
                "/fixture",
                listOf(entry("note.txt", 7_200L), entry(backup, 30L)),
                nowMs,
                activeDestPaths = emptySet(),
            ),
        )
        // A commit for this destination is active in this process: kept whatever its age.
        assertEquals(
            emptyList<String>(),
            orphanCommitBackupPaths("/fixture", withDest, nowMs, activeDestPaths = setOf("/fixture/note.txt")),
        )
        // Destination missing: never sweep — that backup is the only copy and recovery's job.
        assertEquals(
            emptyList<String>(),
            orphanCommitBackupPaths("/fixture", listOf(entry(backup, 7_200L)), nowMs, activeDestPaths = emptySet()),
        )
        // Undated backup: age unprovable, kept.
        assertEquals(
            emptyList<String>(),
            orphanCommitBackupPaths(
                "/fixture",
                listOf(entry("note.txt", 7_200L), entry(backup, -1L)),
                nowMs,
                activeDestPaths = emptySet(),
            ),
        )
    }

    // ── Staging sibling names: the 255-byte entry limit, counted in bytes ──

    @Test
    fun `staging names fit the 255 byte limit at a character boundary`() {
        // Short names keep their whole form.
        assertEquals(".note.txt.omniterm-part-u1", stagedSiblingName("note.txt", "u1"))
        // 100 CJK chars = 300 bytes: character-count truncation left 100 chars (300 bytes) +
        // the 51-byte suffix far over the limit; byte-budget truncation must fit, whole chars.
        val cjkName = "你好世界".repeat(25)
        val stagedCjk = stagedSiblingName(cjkName)
        assertEquals(true, stagedCjk.startsWith("."))
        assertEquals(true, stagedCjk.contains(STAGED_FILE_MARKER))
        assertEquals(true, stagedCjk.toByteArray(Charsets.UTF_8).size <= MAX_ENTRY_NAME_BYTES)
        // No split code point: the truncated core is a prefix of the original name.
        val core = stagedCjk.substringBefore(STAGED_FILE_MARKER).removePrefix(".")
        assertEquals(true, cjkName.startsWith(core))
        assertEquals(true, core.isNotEmpty())
        // ASCII at the limit lands exactly on it.
        val stagedAscii = stagedSiblingName("a".repeat(400), "u".repeat(36))
        assertEquals(MAX_ENTRY_NAME_BYTES, stagedAscii.toByteArray(Charsets.UTF_8).size)
        // A name of exactly the budget is kept whole.
        val exact = stagedSiblingName("b".repeat(203), "u".repeat(36))
        assertEquals(255, exact.toByteArray(Charsets.UTF_8).size)
        assertEquals(true, exact.startsWith(".${"b".repeat(203)}."))
    }
}

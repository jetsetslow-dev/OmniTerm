package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.SftpFile
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The text-editor open guards shared by the SFTP and share browsers: refusal is decided by the
 * bytes actually read (size past the one editor limit, or a NUL in the first chunk), a capped
 * download aborts past the limit instead of buffering the whole file, and commit-backup names
 * are recognised in both shapes they have been written in.
 */
class EditorOpenGuardTest {
    @Test
    fun `the one editor limit is the share editor's five mebibytes`() {
        assertEquals(5L * 1024 * 1024, TEXT_EDITOR_MAX_BYTES)
    }

    @Test
    fun `bytes over the limit are refused, bytes at the limit are not`() {
        assertNull(editorOpenRefusal(ByteArray(16) { 'a'.code.toByte() }, limit = 16))
        val refusal = editorOpenRefusal(ByteArray(17) { 'a'.code.toByte() }, limit = 16)
        assertTrue("refusal: $refusal", refusal.orEmpty().contains("too large"))
    }

    @Test
    fun `a nul in the first chunk is binary, a nul past it is not the guard's concern`() {
        val earlyNul = ByteArray(32) { 'x'.code.toByte() }.also { it[3] = 0 }
        assertTrue(editorOpenRefusal(earlyNul, limit = 1024).orEmpty().contains("binary"))
        val lateNul = ByteArray(EDITOR_BINARY_SCAN_BYTES + 16) { 'x'.code.toByte() }.also { it[EDITOR_BINARY_SCAN_BYTES + 1] = 0 }
        assertNull(editorOpenRefusal(lateNul, limit = 1024 * 1024))
    }

    @Test
    fun `decoded text is judged on its utf-8 bytes`() {
        assertNull(textEditorOpenRefusal("héllo", limit = 1024))
        assertTrue(textEditorOpenRefusal("a".repeat(9), limit = 8).orEmpty().contains("too large"))
        assertTrue(textEditorOpenRefusal("a\u0000b", limit = 1024).orEmpty().contains("binary"))
    }

    @Test
    fun `invalid utf-8 past the nul scan window is refused as binary`() {
        // Latin-1: a lone 0xE9 far past the 8 KiB NUL scan. The scan alone waved this through
        // and String(bytes, UTF_8) substituted U+FFFD, corrupting the file on save.
        val latin1 = ByteArray(EDITOR_BINARY_SCAN_BYTES + 64) { 'a'.code.toByte() }
            .also { it[it.lastIndex] = 0xE9.toByte() }
        assertTrue(editorOpenRefusal(latin1, limit = 1024 * 1024).orEmpty().contains("binary"))
        assertTrue(runCatching { decodeUtf8Strict(latin1) }.exceptionOrNull() is IOException)

        // UTF-16BE: BOM form refuses outright; a code unit past the scan window is caught by
        // the strict decode (0xE9 is a truncated UTF-8 lead there) even though its NUL half
        // sits outside the scanned prefix.
        val utf16Bom = byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x00, 'a'.code.toByte())
        assertTrue(editorOpenRefusal(utf16Bom, limit = 1024).orEmpty().contains("binary"))
        val utf16bePastScan = ByteArray(EDITOR_BINARY_SCAN_BYTES + 16) { 'a'.code.toByte() }
            .also { it[it.lastIndex - 1] = 0x00; it[it.lastIndex] = 0xE9.toByte() }
        assertTrue(editorOpenRefusal(utf16bePastScan, limit = 1024 * 1024).orEmpty().contains("binary"))

        // A truncated multi-byte sequence is malformed too, not a replacement character.
        val truncated = "euro: €".toByteArray(Charsets.UTF_8).copyOfRange(0, 8)
        assertTrue(editorOpenRefusal(truncated, limit = 1024).orEmpty().contains("binary"))
    }

    @Test
    fun `valid utf-8 including cjk round-trips through the strict decode`() {
        val text = "你好，世界\n第二行 — café €\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        assertNull(editorOpenRefusal(bytes, limit = 1024 * 1024))
        assertEquals(text, decodeUtf8Strict(bytes))
        assertNull(textEditorOpenRefusal(text, limit = 1024 * 1024))
    }

    @Test
    fun `the capped sink aborts the writer past the limit`() {
        val capped = CappedByteArrayOutputStream(limit = 4)
        capped.write(byteArrayOf(1, 2, 3))
        try {
            capped.write(byteArrayOf(4, 5))
            fail("expected the capped sink to abort past the limit")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("too large"))
        }
        assertEquals(3, capped.toByteArray().size)
    }

    /** Serves [payload] for [servedPath] in small chunks; other operations are inert. */
    private class ServingClient(private val servedPath: String, private val payload: ByteArray) : RemoteFsClient {
        override suspend fun home() = "/"
        override suspend fun list(path: String): List<SftpFile> = emptyList()
        override suspend fun mkdir(path: String) = Unit
        override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) = Unit
        override suspend fun delete(path: String, isDirectory: Boolean) = Unit
        override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?): Long {
            if (path != servedPath) throw IOException("no such file: $path")
            var offset = 0
            while (offset < payload.size) {
                val chunk = minOf(3, payload.size - offset)
                output.write(payload, offset, chunk)
                offset += chunk
            }
            output.flush()
            return payload.size.toLong()
        }
        override suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)?) = Unit
    }

    @Test
    fun `editor download streams under the limit and refuses over it or binary content`() = runTest {
        val text = "line one\nline two\n".toByteArray()
        val ok = ServingClient("/f/note.txt", text)
        assertEquals(text.toList(), ok.downloadTextForEditor("/f/note.txt", limit = 1024).toList())

        val big = ServingClient("/f/big.txt", ByteArray(64) { 'a'.code.toByte() })
        val tooLarge = runCatching { big.downloadTextForEditor("/f/big.txt", limit = 16) }.exceptionOrNull()
        assertTrue("expected too-large refusal, got $tooLarge", tooLarge is IOException)
        assertTrue(tooLarge?.message.orEmpty().contains("too large"))

        val binary = ServingClient("/f/blob.bin", byteArrayOf(1, 2, 0, 4))
        val binaryRefusal = runCatching { binary.downloadTextForEditor("/f/blob.bin", limit = 1024) }.exceptionOrNull()
        assertTrue("expected binary refusal, got $binaryRefusal", binaryRefusal is IOException)
        assertTrue(binaryRefusal?.message.orEmpty().contains("binary"))

        // Latin-1 past the scan window and a CJK text file, through the same download path:
        // the first is refused as binary, the second round-trips byte for byte.
        val latin1 = ByteArray(EDITOR_BINARY_SCAN_BYTES + 32) { 'a'.code.toByte() }
            .also { it[it.lastIndex] = 0xE9.toByte() }
        val latin1Refusal = runCatching {
            ServingClient("/f/latin1.txt", latin1).downloadTextForEditor("/f/latin1.txt", limit = 1024 * 1024)
        }.exceptionOrNull()
        assertTrue("expected binary refusal for Latin-1, got $latin1Refusal", latin1Refusal is IOException)
        assertTrue(latin1Refusal?.message.orEmpty().contains("binary"))

        val cjk = "你好，世界\n这是第二行。\n".toByteArray(Charsets.UTF_8)
        val roundTripped = ServingClient("/f/cjk.txt", cjk).downloadTextForEditor("/f/cjk.txt", limit = 1024)
        assertEquals(cjk.toList(), roundTripped.toList())
        assertEquals("你好，世界\n这是第二行。\n", decodeUtf8Strict(roundTripped))
    }

    @Test
    fun `both commit-backup name shapes resolve to their destination`() {
        assertEquals("note.txt", commitBackupDestName(".note.txt.previous.omniterm-part-uuid-1"))
        assertEquals("note.txt", commitBackupDestName(".note.txt.omniterm-part-uuid-1.previous"))
        assertEquals("old.bin", commitBackupDestName(".old.bin.previous.omniterm-part-fff"))
        assertTrue(isCommitBackupFor(".note.txt.previous.omniterm-part-x", "note.txt"))
        assertTrue(isCommitBackupFor(".note.txt.omniterm-part-x.previous", "note.txt"))
        // Plain staging files and user files are not backups for anything.
        assertNull(commitBackupDestName(".note.txt.omniterm-part-uuid-1"))
        assertNull(commitBackupDestName("note.txt.previous"))
        assertNull(commitBackupDestName("note.txt"))
        assertEquals(false, isCommitBackupFor(".other.txt.previous.omniterm-part-x", "note.txt"))
    }
}

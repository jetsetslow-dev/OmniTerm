package com.jetsetslow.omniterm.data.shares

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Only a dead transport may burn the warm SMB session (teardown + the once-only retry);
 * SMB status answers must surface as-is with the session kept.
 */
class SmbTransportDeadTest {
    @Test
    fun `a socket failure is a dead transport even while the share still reports connected`() {
        assertTrue(isSmbTransportDead(SocketException("Connection reset"), shareConnected = true))
        assertTrue(isSmbTransportDead(TransportException("Connection reset"), shareConnected = true))
    }

    @Test
    fun `cancel marks a live SMB transfer cancelled without closing its stream off-thread`() = runBlocking {
        val readEntered = CountDownLatch(1)
        val readMayReturn = CountDownLatch(1)
        val firstRead = AtomicBoolean(true)
        val closed = AtomicBoolean(false)
        val closeThreads = CopyOnWriteArrayList<Thread>()
        val input = object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) > 0) one[0].toInt() and 0xff else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (firstRead.compareAndSet(true, false)) {
                    readEntered.countDown()
                    readMayReturn.await(10, TimeUnit.SECONDS)
                }
                if (closed.get()) return -1
                b[off] = 7
                return 1
            }

            override fun close() {
                closeThreads += Thread.currentThread()
                closed.set(true)
            }
        }

        mockkConstructor(SMBClient::class)
        try {
            val connection = mockk<Connection>(relaxed = true)
            val session = mockk<Session>(relaxed = true)
            val share = mockk<DiskShare>(relaxed = true)
            val smbFile = mockk<com.hierynomus.smbj.share.File>(relaxed = true)
            val allInfo = mockk<FileAllInformation>()
            val stdInfo = mockk<FileStandardInformation>()
            every { anyConstructed<SMBClient>().connect(any<String>(), any<Int>()) } returns connection
            every { connection.authenticate(any()) } returns session
            every { session.connectShare(any<String>()) } returns share
            every { share.isConnected } returns true
            every { share.getFileInformation(any<String>()) } returns allInfo
            every { allInfo.standardInformation } returns stdInfo
            every { stdInfo.endOfFile } returns 0L
            every {
                share.openFile(
                    any<String>(), any<Set<AccessMask>>(), isNull(),
                    any<Set<SMB2ShareAccess>>(), any<SMB2CreateDisposition>(), isNull(),
                )
            } returns smbFile
            every { smbFile.inputStream } returns input

            val client = SmbFsClient("192.0.2.10", 445, "media", "", "lab", "pw", anonymous = false)
            val output = ByteArrayOutputStream()
            val copied = AtomicLong(-1L)
            val failure = AtomicReference<Throwable?>(null)
            val done = CountDownLatch(1)
            val worker = Thread({
                try {
                    copied.set(runBlocking { client.downloadTo("/clip.bin", output) })
                } catch (t: Throwable) {
                    failure.set(t)
                } finally {
                    done.countDown()
                }
            }, "smb-copy")
            worker.start()
            assertTrue("copy entered read", readEntered.await(10, TimeUnit.SECONDS))
            val cancelThread = Thread.currentThread()
            client.cancelActiveTransfers()
            readMayReturn.countDown()
            assertTrue("download finished", done.await(10, TimeUnit.SECONDS))
            assertTrue(
                "cancelled transfer must fail: ${failure.get()}",
                failure.get() is IOException && failure.get()?.message == "Transfer cancelled",
            )
            assertEquals("a cancelled transfer writes no chunk read after cancel", 0, output.size())
            assertEquals(-1L, copied.get())
            assertTrue(
                "stream must not be closed by the cancel thread: $closeThreads",
                closeThreads.none { it === cancelThread },
            )
            assertEquals("the owning copy closes its stream once: $closeThreads", 1, closeThreads.size)
            verify(exactly = 0) { connection.close(any<Boolean>()) }
        } finally {
            unmockkConstructor(SMBClient::class)
        }
    }

    @Test
    fun `a caller-side IO failure is not a dead transport`() {
        // U2-10: a bare IOException from the caller's own sink/source (the capped-output
        // "too large" refusal, a pipe the caller closed, smbj's "Stream is closed" after a
        // cancel closed the stream from another thread) proves nothing about the transport,
        // so it must not burn the warm session.
        assertFalse(isSmbTransportDead(IOException("Too large to open here"), shareConnected = true))
        assertFalse(isSmbTransportDead(IOException("Stream is closed"), shareConnected = true))
    }

    @Test
    fun `a status error on a connected share is not a dead transport`() {
        // smbj status answers (access denied, not found) are RuntimeExceptions, not IOExceptions.
        assertFalse(isSmbTransportDead(RuntimeException("STATUS_ACCESS_DENIED"), shareConnected = true))
        assertFalse(
            isSmbTransportDead(
                RuntimeException("STATUS_OBJECT_NAME_NOT_FOUND", IllegalStateException("no io here")),
                shareConnected = true,
            ),
        )
    }

    @Test
    fun `a wrapped IO failure is a dead transport even while the share still reports connected`() {
        // smbj surfaces a dead socket as its runtime exception wrapping the IOException; after
        // a network loss the share object can still report connected, so the chain is unwrapped
        // instead of spinning every retry on the zombie session.
        assertTrue(
            isSmbTransportDead(
                RuntimeException("Failed to send packet", SocketException("Connection reset by peer")),
                shareConnected = true,
            ),
        )
        assertTrue(
            isSmbTransportDead(
                RuntimeException("Failed to send packet", TransportException("Connection reset by peer")),
                shareConnected = true,
            ),
        )
        assertTrue(
            isSmbTransportDead(
                RuntimeException("outer", RuntimeException("middle", java.net.SocketTimeoutException("read timed out"))),
                shareConnected = true,
            ),
        )
    }

    @Test
    fun `any failure on a disconnected share is a dead transport`() {
        assertTrue(isSmbTransportDead(RuntimeException("STATUS_NETWORK_NAME_DELETED"), shareConnected = false))
        assertTrue(isSmbTransportDead(IOException("broken pipe"), shareConnected = false))
    }
}

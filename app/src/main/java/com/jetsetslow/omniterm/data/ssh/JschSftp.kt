package com.jetsetslow.omniterm.data.ssh

import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.shares.RemoteFsClient
import com.jetsetslow.omniterm.data.shares.decodeUtf8Strict
import com.jetsetslow.omniterm.data.shares.formatFsDate
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SftpProgressMonitor
import com.jcraft.jsch.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Real SFTP operations over JSch's `sftp` channel (Android / JVM only).
 *
 * Performance: authenticating an SSH session (RSA/ed25519 + multiple round-trips) is the expensive
 * part of every SFTP call, and it dominates on high-latency links. We therefore keep the
 * authenticated [Session] warm in a shared [SshSessionPool] and open only a lightweight `sftp`
 * channel per operation (one round-trip on an already-open connection). Navigating between folders
 * then costs a single channel open + `ls`, not a full handshake — the difference between "instant"
 * and "several seconds" on a remote host.
 *
 * Each operation gets its own short-lived channel so a long transfer never blocks a folder listing
 * on the same connection. Jump-host sessions are not pooled (see [buildJumpedJschSession]).
 */
class JschSftp(
    private val creds: SshCredentials,
    // Answers the host's sign-in questions (a one-time code) when a browse needs a new connection.
    private val interactiveAuth: InteractiveAuth? = null,
) : RemoteFsClient {

    private val activeChannels = java.util.concurrent.ConcurrentHashMap.newKeySet<ChannelSftp>()
    private val activeStreams = java.util.concurrent.ConcurrentHashMap.newKeySet<Closeable>()

    private val isJump: Boolean =
        creds.proxyType == "ssh" && creds.proxyHost.isNotBlank() && creds.proxyPort > 0

    private suspend fun <T> withChannel(
        retryBlockOnStaleSession: Boolean = false,
        timeoutMs: Long = METADATA_OPERATION_TIMEOUT_MS,
        block: (ChannelSftp) -> T,
    ): T = withTimeout(timeoutMs) {
        if (isJump) withContext(Dispatchers.IO) { withJumpedChannel(block) }
        else withPooledChannel(retryBlockOnStaleSession, block)
    }

    /**
     * Reuse a warm authenticated session from the pool; open a fresh channel per call. Both the
     * (potential) session handshake and the channel work run on [Dispatchers.IO] — never the caller's
     * (UI) thread — since [SshSessionPool.acquire] may dial+authenticate a brand-new connection.
     *
     * A stale pooled session usually fails at channel open — before [block] has done anything — and
     * a reused one that fails there is always evicted and retried once, even while JSch still calls
     * it connected. Failures *inside* [block] retry only when
     * [retryBlockOnStaleSession] allows it: streaming transfers must pass false, because their
     * caller-owned streams are already partially written/consumed, and re-running the block would
     * silently duplicate downloaded bytes or upload only the leftover tail.
     */
    private suspend fun <T> withPooledChannel(retryBlockOnStaleSession: Boolean, block: (ChannelSftp) -> T): T = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            val lease = pool.acquire(creds, interactiveAuth)
            val session = lease.session
            val channel: ChannelSftp = try {
                // A warm connection opens a channel in one round trip. One whose network went away
                // without a word (a NAT that forgot it, a change of Wi-Fi) still says it is
                // connected, and its channels never open, so it gets less time than a new one.
                val openTimeout = if (lease.reused) WARM_CHANNEL_OPEN_TIMEOUT_MS else CONNECT_TIMEOUT_MS
                openChannel(session, openTimeout)
            } catch (e: CancellationException) {
                lease.close()
                throw e
            } catch (e: Exception) {
                // A reused connection that cannot open a channel is replaced, whatever it says. A new
                // one that cannot is the server's answer (no SFTP there), and replacing it could ask
                // the user for another one-time code.
                if (lease.reused || !session.isConnected) {
                    pool.evict(creds, session)
                    if (lease.reused && attempt++ < 1) {
                        lease.close()
                        continue
                    }
                }
                lease.close()
                throw e
            }
            val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) runCatching { channel.disconnect() }
            }
            activeChannels += channel
            try {
                return@withContext block(channel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only a dropped/stale session warrants eviction + one reconnect; a logical error
                // (e.g. "No such file") must NOT throw away the warm session — rethrow it as-is.
                if (!session.isConnected) {
                    pool.evict(creds, session)
                    if (retryBlockOnStaleSession && attempt++ < 1) continue
                }
                throw e
            } finally {
                activeChannels -= channel
                cancellationHandle?.dispose()
                channel.disconnect()
                lease.close()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("withPooledChannel loop exited unexpectedly")
    }

    private fun openChannel(session: Session, timeoutMs: Int): ChannelSftp {
        val channel = session.openChannel("sftp") as ChannelSftp
        try {
            channel.connect(timeoutMs)
            return channel
        } catch (failure: Throwable) {
            runCatching { channel.disconnect() }
            throw failure
        }
    }

    /** Jump hosts can't be pooled: build a dedicated tunnelled session per call and tear it down. */
    private suspend fun <T> withJumpedChannel(block: (ChannelSftp) -> T): T {
        var jumped: JumpedSession? = null
        var channel: ChannelSftp? = null
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { channel?.disconnect() }
                jumped?.disconnect()
            }
        }
        try {
            val ask = interactiveAuth?.askingForCaller()
            val session = askingHostKeysAsCaller { buildJumpedJschSession(creds, CONNECT_TIMEOUT_MS, ask) }.also { jumped = it }.target
            session.connectAsCaller(CONNECT_TIMEOUT_MS)
            channel = openChannel(session, CONNECT_TIMEOUT_MS)
            activeChannels += channel
            return block(channel)
        } finally {
            cancellationHandle?.dispose()
            channel?.let { activeChannels -= it; it.disconnect() }
            jumped?.disconnect()
        }
    }

    override suspend fun list(path: String): List<SftpFile> = withChannel(retryBlockOnStaleSession = true) { ch ->
        val target = path.ifBlank { ch.pwd() ?: "/" }
        @Suppress("UNCHECKED_CAST")
        val entries = ch.ls(target) as java.util.Vector<ChannelSftp.LsEntry>
        entries
            .filter { it.filename != "." && it.filename != ".." }
            .map { e ->
                val attrs = e.attrs
                val modSeconds = attrs.mTime.toLong()
                SftpFile(
                    name = e.filename,
                    // A symlink's attrs describe the link (S_IFLNK): isDir is false even for a
                    // link to a folder, and size is the target path's length, not its size.
                    isDirectory = attrs.isDir,
                    size = attrs.size,
                    // As every other file browser shows it. JSch's mtimeString is Date.toString(),
                    // which Android 15 formats in the root locale: "Mon M11 02 14:50:41 GMT+05:30".
                    modDate = formatFsDate(modSeconds * 1000L),
                    modTimeSeconds = modSeconds,
                    isSymbolicLink = attrs.isLink,
                )
            }
    }

    /** Resolve the absolute home/working directory to start the browser at. */
    override suspend fun home(): String = withChannel(retryBlockOnStaleSession = true) { ch -> ch.pwd() ?: "/" }

    override suspend fun mkdir(path: String) { withChannel { ch -> ch.mkdir(path) } }

    suspend fun createFile(path: String): Unit = withChannel { ch -> createEmptyFile(ch, path) }

    override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) { withChannel { ch -> ch.rename(oldPath, newPath) } }

    override suspend fun delete(path: String, isDirectory: Boolean): Unit = withChannel { ch ->
        if (isDirectory) ch.rmdir(path) else ch.rm(path)
    }

    /** The followed stat's size (JSch `stat`, unlike `lstat`, follows links); null on any failure. */
    override suspend fun followedSize(path: String): Long? = withChannel { ch ->
        runCatching { ch.stat(path).size }.getOrNull()
    }

    /** Whether the followed stat is a directory; null on any failure (dangling link, no answer). */
    override suspend fun followedIsDirectory(path: String): Boolean? = withChannel { ch ->
        runCatching { ch.stat(path).isDir }.getOrNull()
    }

    /** The link's own attributes, or null when [path] does not exist. */
    suspend fun lstatAttrs(path: String): SftpAttrsInfo? = attrsOrNull(path)

    private suspend fun attrsOrNull(path: String): SftpAttrsInfo? = withChannel { ch ->
        try {
            val attrs = ch.lstat(path)
            SftpAttrsInfo(attrs.permissions, attrs.getUId(), attrs.getGId(), attrs.isLink, attrs.isDir, attrs.isReg)
        } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null else throw e
        }
    }

    suspend fun chmod(path: String, permissions: Int) {
        withChannel { ch -> ch.chmod(permissions and 0xFFF, path) }
    }

    suspend fun chown(path: String, uid: Int) {
        withChannel { ch -> ch.chown(uid, path) }
    }

    suspend fun chgrp(path: String, gid: Int) {
        withChannel { ch -> ch.chgrp(gid, path) }
    }

    /** The target stored in the symlink at [path], or null on any failure. */
    suspend fun readLinkTarget(path: String): String? = withChannel { ch ->
        runCatching { ch.readlink(path) }.getOrNull()
    }

    /**
     * Read [path] as UTF-8 text, failing rather than truncating when it exceeds [maxBytes].
     * Callers that edit the result write it back over the original, so returning a silent prefix
     * would destroy the tail of the file on save. Reading one byte past the cap proves the file
     * is over it while still costing at most maxBytes + 1 bytes of memory, not the file size.
     * Throws [IOException] when the file is larger than [maxBytes], and when the bytes are not
     * valid UTF-8 (strict decode — a lossy one would corrupt binary content on a later save).
     */
    suspend fun readText(path: String, maxBytes: Int = 512 * 1024): String = withChannel(retryBlockOnStaleSession = true) { ch ->
        ch.get(path).use { input ->
            val cap = maxBytes.coerceAtLeast(0)
            val out = java.io.ByteArrayOutputStream(minOf(cap, 64 * 1024))
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (out.size() <= cap) {
                val remaining = cap + 1 - out.size()
                if (remaining <= 0) break
                val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            if (out.size() > cap) {
                throw IOException("File is too large to read as text (over $cap bytes).")
            }
            // Strict: a lossy decode here would open binary/Latin-1/UTF-16 content in the editor
            // and write it back corrupted on save. Invalid UTF-8 refuses as binary instead.
            decodeUtf8Strict(out.toByteArray())
        }
    }

    /**
     * Write [content] to [path] and confirm persistence by reading back the remote size. Returns the
     * number of bytes the remote reports for the file after the write; callers compare it against the
     * expected length to prove the edit actually landed. Throws on a transport/permission failure.
     */
    suspend fun writeText(path: String, content: String): Long = withChannel { ch ->
        val bytes = content.toByteArray(Charsets.UTF_8)
        ByteArrayInputStream(bytes).use { input ->
            ch.put(input, path, ChannelSftp.OVERWRITE)
        }
        runCatching { ch.lstat(path).size }.getOrDefault(-1L)
    }

    /** Upload a stream without buffering the whole local file in memory. */
    override suspend fun uploadStream(
        path: String,
        input: InputStream,
        totalBytes: Long,
        onProgress: ((Long, Long) -> Unit)?,
    ) {
        val job = currentCoroutineContext()[Job]
        activeStreams += input
        try {
            withChannel(retryBlockOnStaleSession = false, timeoutMs = TRANSFER_TIMEOUT_MS) { ch ->
                ch.put(input, path, progressMonitor(totalBytes, onProgress, job), ChannelSftp.OVERWRITE)
            }
        } finally {
            activeStreams -= input
        }
    }

    // Deliberately no whole-file ByteArray download/upload helpers: every transfer path must
    // stream, so a multi-GB file can never be pulled into the heap by accident.

    /** Stream a remote file into [output] without closing the caller-owned output stream. */
    override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?): Long {
        val job = currentCoroutineContext()[Job]
        return withChannel(retryBlockOnStaleSession = false, timeoutMs = TRANSFER_TIMEOUT_MS) { ch ->
        val total = runCatching { ch.lstat(path).size }.getOrDefault(0L)
        var copied = 0L
        val input = ch.get(path, progressMonitor(total, onProgress, job))
        activeStreams += input
        try {
            input.use {
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = it.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    copied += read
                }
            }
        } finally {
            activeStreams -= input
        }
        copied
        }
    }

    private fun progressMonitor(
        totalBytes: Long,
        onProgress: ((Long, Long) -> Unit)?,
        job: Job?,
    ): SftpProgressMonitor? {
        if (onProgress == null) return null
        return object : SftpProgressMonitor {
            private var transferred = 0L
            private var lastReportedBytes = 0L
            private var lastReportedAt = 0L
            override fun init(op: Int, src: String?, dest: String?, max: Long) {
                transferred = 0L
                lastReportedBytes = 0L
                lastReportedAt = System.currentTimeMillis()
                onProgress(0L, if (totalBytes > 0) totalBytes else max)
            }
            override fun count(count: Long): Boolean {
                if (job?.isCancelled == true) return false
                transferred += count
                val now = System.currentTimeMillis()
                if (transferred - lastReportedBytes >= PROGRESS_REPORT_BYTES || now - lastReportedAt >= PROGRESS_REPORT_MS) {
                    lastReportedBytes = transferred
                    lastReportedAt = now
                    onProgress(transferred, totalBytes)
                }
                return true
            }
            override fun end() {
                onProgress(if (totalBytes > 0) totalBytes else transferred, totalBytes)
            }
        }
    }

    override fun cancelActiveTransfers() {
        // JSch can remain blocked inside put()/get() after a channel disconnect, especially when
        // the caller side is a pipe-backed SAF provider. Close the active stream first so the
        // blocking read/write unwinds, then tear down the transport channel.
        activeStreams.toList().forEach { stream -> runCatching { stream.close() } }
        activeChannels.toList().forEach { channel -> runCatching { channel.disconnect() } }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000

        /** How long a pooled connection gets to open a channel before it counts as gone. */
        private const val WARM_CHANNEL_OPEN_TIMEOUT_MS = 5_000
        private const val METADATA_OPERATION_TIMEOUT_MS = 2 * 60_000L
        private const val TRANSFER_TIMEOUT_MS = 6 * 60 * 60_000L
        private const val PROGRESS_REPORT_BYTES = 64 * 1024L
        private const val PROGRESS_REPORT_MS = 150L

        /**
         * Sessions are keyed by full credentials, so this pool is safely shared across every
         * [JschSftp] instance for the lifetime of the process. Browsing one host keeps that host's
         * session warm; the editor, transfers and folder listings all reuse it.
         */
        private val pool = SshSessionPool(CONNECT_TIMEOUT_MS)

        /** Disconnect and forget every pooled SFTP session. Call when the owning ViewModel is cleared. */
        fun shutdownPool() = pool.closeAll()

        /** Drop one host's cached SFTP transport after its host or credentials are removed. */
        fun forgetCredentials(creds: SshCredentials) = pool.evict(creds)
    }
}

/** The mode, owner, group and kind bits of one SFTP entry that a save must preserve. */
data class SftpAttrsInfo(
    val permissions: Int,
    val uid: Int,
    val gid: Int,
    val isLink: Boolean,
    val isDir: Boolean,
    val isReg: Boolean,
)

/**
 * Create the empty file [path] over [ch]. Anything already there is refused, never truncated: SFTP
 * offers no exclusive create here, so a file that appears after the check is opened to append nothing.
 */
internal fun createEmptyFile(ch: ChannelSftp, path: String) {
    val exists = try {
        ch.lstat(path)
        true
    } catch (e: SftpException) {
        if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e
        false
    }
    if (exists) throw IOException("\"${path.substringAfterLast('/')}\" already exists here.")
    ByteArrayInputStream(ByteArray(0)).use { ch.put(it, path, ChannelSftp.APPEND) }
}

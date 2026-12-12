package com.jetsetslow.omniterm.data.shares

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskEntry
import com.hierynomus.smbj.share.DiskShare
import com.jetsetslow.omniterm.data.SftpFile
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * SMB2/3 client over smbj, scoped to a single share ([shareName]). Paths are "/"-separated from
 * the share root and converted to the backslash form SMB expects.
 *
 * The authenticated connection + tree connect is cached across calls (it's the expensive part —
 * negotiate, session setup, tree connect are several round-trips), guarded by a [Mutex] because
 * one instance serves one browsing session or one transfer at a time. A dropped connection is
 * evicted and rebuilt once per call, mirroring JschSftp's pooled-channel retry.
 *
 * [route] is the way to the share now ([ShareRoute.now]): through its tunnel, every connection goes
 * through it ([ShareTunnelSockets.smb]).
 */
class SmbFsClient(
    private val host: String,
    private val port: Int,
    private val shareName: String,
    private val domain: String,
    private val username: String,
    private val password: String,
    private val anonymous: Boolean,
    route: ShareRoute = ShareRoute.DIRECT,
) : RemoteFsClient {

    private val config = ShareTunnelSockets.smb(
        SmbConfig.builder()
            .withTimeout(15, TimeUnit.SECONDS)
            .withSoTimeout(30, TimeUnit.SECONDS),
        host,
        route,
    ).build()

    private val lock = Mutex()

    // Volatile: close()/cancelActiveTransfers() run off the Mutex (on a cancel thread) while an
    // operation holds it, and must see — and not race — the cached transport.
    @Volatile private var client: SMBClient? = null
    @Volatile private var connection: Connection? = null
    @Volatile private var session: Session? = null
    @Volatile private var share: DiskShare? = null

    /** Streams/files of transfers in flight, so a cancel can close just those (see below). */
    private val activeTransferStreams = ConcurrentHashMap.newKeySet<Closeable>()
    private val activeTransferFiles = ConcurrentHashMap.newKeySet<DiskEntry>()

    private fun auth(): AuthenticationContext =
        if (anonymous || (username.isBlank() && password.isBlank())) AuthenticationContext.guest()
        else AuthenticationContext(username, password.toCharArray(), domain.ifBlank { null })

    private fun connectLocked(): DiskShare {
        share?.takeIf { it.isConnected }?.let { return it }
        teardownLocked()
        val c = SMBClient(config).also { client = it }
        val conn = c.connect(host, if (port > 0) port else SMBClient.DEFAULT_PORT).also { connection = it }
        val sess = conn.authenticate(auth()).also { session = it }
        val s = sess.connectShare(shareName) as? DiskShare
            ?: throw IOException("\\\\$host\\$shareName is not a disk share.")
        share = s
        return s
    }

    private fun teardownLocked() {
        runCatching { share?.close() }
        runCatching { session?.close() }
        runCatching { connection?.close() }
        runCatching { client?.close() }
        share = null; session = null; connection = null; client = null
    }

    /**
     * [retryOnDeadTransport] must be false for streaming transfers: their caller-owned streams are
     * already partially written/consumed when the transport dies, so re-running [block] would
     * silently duplicate downloaded bytes or upload only the leftover tail. It is likewise false
     * for mkdir/rename/delete: an ambiguous failure (the server acted, then the transport died
     * before the reply) must surface as-is instead of being retried into a misleading
     * already-exists / not-found error. Only idempotent reads (list) retry once, on a dead
     * transport only.
     */
    private suspend fun <T> withShare(retryOnDeadTransport: Boolean = true, block: (DiskShare) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            var attempt = 0
            while (true) {
                val s = connectLocked()
                try {
                    return@withLock block(s)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Only a dead transport warrants teardown (and, where allowed, rebuild+retry);
                    // SMB status errors (access denied, not found) must surface as-is without
                    // burning the warm session — tearing down here used to do exactly that.
                    if (!isSmbTransportDead(e, s.isConnected)) throw e
                    teardownLocked()
                    if (retryOnDeadTransport && attempt++ < 1) continue
                    throw e
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IllegalStateException("unreachable")
        }
    }

    private fun smbPath(path: String): String = path.trim('/').replace('/', '\\')

    override suspend fun home(): String = "/"

    override suspend fun list(path: String): List<SftpFile> = withShare { s ->
        s.list(smbPath(path))
            .filter { it.fileName != "." && it.fileName != ".." }
            .map { info ->
                val isDir = info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                val modMillis = info.lastWriteTime?.toEpochMillis() ?: 0L
                SftpFile(
                    name = info.fileName,
                    isDirectory = isDir,
                    size = if (isDir) 0L else info.endOfFile,
                    modDate = formatFsDate(modMillis),
                    modTimeSeconds = modMillis / 1000,
                    // Any reparse point (symlink, junction, mount point) is treated as a link:
                    // tree walks never descend into it and deletes remove the reparse point
                    // itself, never the target's contents.
                    isSymbolicLink = info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value != 0L,
                )
            }
    }

    // No retry: a mkdir whose reply was lost to a dead transport may already have happened
    // server-side; retrying would report a misleading already-exists error. Surface it instead.
    override suspend fun mkdir(path: String) { withShare(retryOnDeadTransport = false) { it.mkdir(smbPath(path)) } }

    override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) {
        // No retry: a rename that landed server-side before the transport died would fail a
        // second attempt with a misleading not-found. Surface the ambiguous failure instead.
        withShare(retryOnDeadTransport = false) { s ->
            val old = smbPath(oldPath)
            val access = EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ)
            val entry = if (isDirectory) {
                s.openDirectory(old, access, null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            } else {
                s.openFile(old, access, null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            }
            entry.use { it.rename(smbPath(newPath), true) }
        }
    }

    /**
     * Delete a file or a reparse point itself. Opening with FILE_OPEN_REPARSE_POINT makes the
     * handle refer to the link, not its target, so marking it delete-on-close removes the link
     * and can never delete through it; for an ordinary file the option changes nothing.
     */
    private fun deleteFileOrLink(s: DiskShare, smbPath: String) {
        s.open(
            smbPath, EnumSet.of(AccessMask.DELETE), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(com.hierynomus.mssmb2.SMB2CreateOptions.FILE_OPEN_REPARSE_POINT),
        ).use { it.deleteOnClose() }
    }

    override suspend fun delete(path: String, isDirectory: Boolean) {
        // No retry: if the delete landed before the transport died, a retry would surface a
        // misleading not-found. Surface the ambiguous failure instead.
        withShare(retryOnDeadTransport = false) { s ->
            if (!isDirectory) {
                deleteFileOrLink(s, smbPath(path))
                return@withShare
            }
            // Recursive folder delete: SMB's rmdir refuses a non-empty directory, so walk the
            // tree depth-first (files and links first, then the folders themselves). A reparse
            // point child is deleted as a link only — its target's contents stay untouched.
            fun deleteTree(smbPath: String, depth: Int) {
                if (depth > 40) throw IOException("Folder nesting too deep (>$40) — aborting delete of \"$path\".")
                for (info in s.list(smbPath)) {
                    if (info.fileName == "." || info.fileName == "..") continue
                    val child = if (smbPath.isEmpty()) info.fileName else "$smbPath\\${info.fileName}"
                    val attrs = info.fileAttributes
                    when {
                        attrs and FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value != 0L -> deleteFileOrLink(s, child)
                        attrs and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L -> deleteTree(child, depth + 1)
                        else -> s.rm(child)
                    }
                }
                s.rmdir(smbPath, false)
            }
            deleteTree(smbPath(path), 0)
        }
    }

    /** The followed stat's size: getFileInformation opens through reparse points by default. */
    override suspend fun followedSize(path: String): Long? = withShare { s ->
        runCatching { s.getFileInformation(smbPath(path)).standardInformation.endOfFile }.getOrNull()
    }

    /** Whether the followed stat carries the directory attribute; null on any failure. */
    override suspend fun followedIsDirectory(path: String): Boolean? = withShare { s ->
        runCatching {
            s.getFileInformation(smbPath(path)).basicInformation.fileAttributes and
                FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
        }.getOrNull()
    }

    override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?): Long =
        withShare(retryOnDeadTransport = false) { s ->
            val p = smbPath(path)
            val total = runCatching { s.getFileInformation(p).standardInformation.endOfFile }.getOrDefault(0L)
            s.openFile(
                p, EnumSet.of(AccessMask.GENERIC_READ), null,
                SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
            ).use { file ->
                activeTransferFiles += file
                try {
                    file.inputStream.use { input ->
                        activeTransferStreams += input
                        try {
                            copyWithProgress(input, output, total, onProgress)
                        } finally {
                            activeTransferStreams -= input
                        }
                    }
                } finally {
                    activeTransferFiles -= file
                }
            }
        }

    override suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)?) {
        withShare(retryOnDeadTransport = false) { s ->
            s.openFile(
                smbPath(path), EnumSet.of(AccessMask.GENERIC_WRITE), null,
                SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, null,
            ).use { file ->
                activeTransferFiles += file
                try {
                    file.outputStream.use { out ->
                        activeTransferStreams += out
                        try {
                            copyWithProgress(input, out, totalBytes, onProgress)
                        } finally {
                            activeTransferStreams -= out
                        }
                    }
                } finally {
                    activeTransferFiles -= file
                }
            }
        }
    }

    /**
     * Unblock a transfer without tearing the client down under its IO thread (the old default:
     * [close] raced the [Mutex]-holding copy, and its blocking SMB closes could stall for the
     * request timeout). Closing the active stream makes the blocked read/write fail or end at
     * once; [DiskEntry.closeNoWait] then asks the server to drop the handle without waiting for
     * the reply. The warm connection/tree-connect stay usable for the next operation, which
     * rebuilds only if the transport itself died. Runs on whatever thread the caller dispatches
     * it to (the ViewModel launches it on IO); the sets are concurrent and the streams' own
     * close is idempotent, so racing the copy thread is safe here.
     */
    override fun cancelActiveTransfers() {
        activeTransferStreams.toList().forEach { stream -> runCatching { stream.close() } }
        activeTransferFiles.toList().forEach { file -> runCatching { file.closeNoWait() } }
    }

    override fun close() {
        // Genuine shutdown (not a transfer cancel — see cancelActiveTransfers): unblock any
        // in-flight copy first, then tear the transport down. Best-effort, without suspending.
        activeTransferStreams.toList().forEach { stream -> runCatching { stream.close() } }
        teardownLocked()
    }
}

/**
 * Whether [error] means the transport itself died (so the warm session must be rebuilt), as
 * opposed to an SMB status answer (access denied, not found) that leaves it healthy. Status
 * errors arrive as [com.hierynomus.smbj.common.SMBRuntimeException]s, transport failures as
 * [IOException]s — and a disconnect shows up either way as the share reporting not connected.
 */
internal fun isSmbTransportDead(error: Throwable, shareConnected: Boolean): Boolean =
    !shareConnected || error is IOException
